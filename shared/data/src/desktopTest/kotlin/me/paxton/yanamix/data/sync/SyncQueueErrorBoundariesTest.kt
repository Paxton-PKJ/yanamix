package me.paxton.yanamix.data.sync

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.data.cache.YanamixCache
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainErrorCode
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.platform.api.network.NetworkState

@OptIn(ExperimentalCoroutinesApi::class)
class SyncQueueErrorBoundariesTest {

    @Test
    fun pendingOperationStoreRecoveryMethodsReturnTypedStorageFailureWhenSqliteThrows() = runTest {
        val driver = FaultInjectingSqlDriver(newInMemoryDriver())
        val db = YanamixCache(driver)
        val store = PendingOperationStore(db)
        val op = store.enqueue(sampleInput(entityId = "media-1"))

        driver.onSql = { sql ->
            if (sql.contains("PendingOperation")) {
                RuntimeException("SQLITE_BUSY: database is locked at /private/var/yanamix.db")
            } else {
                null
            }
        }

        val failedRead = assertIs<DomainResult.Failure>(store.failedOperations())
        val readError = assertIs<DomainError.StorageFailure>(failedRead.error)
        assertEquals(DomainErrorCode.SyncQueueReadFailed, readError.code)

        val retryResult = assertIs<DomainResult.Failure>(store.retryFailed(op.id))
        assertEquals(DomainErrorCode.SyncQueueActionFailed, assertIs<DomainError.StorageFailure>(retryResult.error).code)

        val discardResult = assertIs<DomainResult.Failure>(store.discardFailed(op.id))
        assertEquals(DomainErrorCode.SyncQueueActionFailed, assertIs<DomainError.StorageFailure>(discardResult.error).code)

        val cancelResult = assertIs<DomainResult.Failure>(store.cancelPending(op.id))
        assertEquals(DomainErrorCode.SyncQueueActionFailed, assertIs<DomainError.StorageFailure>(cancelResult.error).code)

        val clearResult = assertIs<DomainResult.Failure>(store.clearQueue())
        assertEquals(DomainErrorCode.SyncQueueActionFailed, assertIs<DomainError.StorageFailure>(clearResult.error).code)
    }

    @Test
    fun pendingOperationStoreRethrowsCancellationException() = runTest {
        val driver = FaultInjectingSqlDriver(newInMemoryDriver())
        val db = YanamixCache(driver)
        val store = PendingOperationStore(db)

        driver.onSql = { sql ->
            if (sql.contains("PendingOperation")) CancellationException("cancelled") else null
        }

        assertFailsWith<CancellationException> {
            store.failedOperations()
        }
        assertFailsWith<CancellationException> {
            store.clearQueue()
        }
    }

    @Test
    fun pendingOperationStoreIsolatesCorruptEnumRowsInFailedOperations() = runTest {
        val driver = newInMemoryDriver()
        val db = YanamixCache(driver)
        val store = PendingOperationStore(db)

        val valid = store.enqueue(sampleInput(entityId = "media-1"))
        store.markInFlight(valid.id)
        store.markFailed(valid.id, errorKind = "StorageFailure", errorDetail = "disk full")

        driver.execute(
            identifier = null,
            sql = """
                INSERT INTO PendingOperation (
                    server_id, user_id, entity_id, op_kind, payload, coalesce_key, state,
                    created_at_epoch_ms, updated_at_epoch_ms, attempt_count,
                    last_error_kind, last_error_detail
                ) VALUES (
                    'server-1', 'user-1', 'media-1', 'UNKNOWN_OP_KIND', '{}', 'ck-bad', 'Failed',
                    1000, 1000, 1, 'StorageFailure', 'corrupt'
                )
            """.trimIndent(),
            parameters = 0,
        )

        val result = assertIs<DomainResult.Success<List<PendingOperationRecord>>>(store.failedOperations())
        assertEquals(listOf(valid.id), result.value.map { it.id })
        assertEquals(PendingOperationKind.SetFavorite, result.value.single().kind)
    }

    @Test
    fun syncQueueObserverRecoversFromTransientSqliteFailureViaBoundedRetry() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val driver = FaultInjectingSqlDriver(newInMemoryDriver())
        val db = YanamixCache(driver)
        val store = PendingOperationStore(db)
        store.enqueue(sampleInput(entityId = "media-1"))

        var remainingFailures = 2
        driver.onSql = { sql ->
            if (sql.contains("PendingOperation") && remainingFailures > 0) {
                remainingFailures -= 1
                RuntimeException("SQLITE_BUSY: transient lock")
            } else {
                null
            }
        }

        val observerScope = TestScope(dispatcher)
        val observer = SyncQueueObserver(
            cache = db,
            blockedServers = MutableStateFlow(emptySet()),
            networkState = MutableStateFlow(NetworkState(isOnline = false)),
            scope = observerScope.backgroundScope,
            context = EmptyCoroutineContext,
        )

        observerScope.runCurrent()
        assertIs<SyncQueueObservation.Loading>(observer.observation.value)

        // Advance past the first two retry delays (100ms + 300ms).
        observerScope.advanceTimeBy(500L)
        observerScope.runCurrent()

        val ready = assertIs<SyncQueueObservation.Ready>(observer.observation.value)
        assertEquals(1, ready.snapshot.rows.size)
        assertEquals("media-1", ready.snapshot.rows.single().entityId)
        assertEquals(listOf(ready.snapshot), observer.state.replayCache)
    }

    @Test
    fun syncQueueObserverEmitsErrorOnPersistentSqliteFailureAndRecoversOnRefresh() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val driver = FaultInjectingSqlDriver(newInMemoryDriver())
        val db = YanamixCache(driver)
        val store = PendingOperationStore(db)
        store.enqueue(sampleInput(entityId = "media-1"))

        var failReads = true
        driver.onSql = { sql ->
            if (failReads && sql.contains("PendingOperation")) {
                RuntimeException("SQLITE_CORRUPT: database disk image is malformed")
            } else {
                null
            }
        }

        val observerScope = TestScope(dispatcher)
        val observer = SyncQueueObserver(
            cache = db,
            blockedServers = MutableStateFlow(emptySet()),
            networkState = MutableStateFlow(NetworkState(isOnline = false)),
            scope = observerScope.backgroundScope,
            context = EmptyCoroutineContext,
        )

        // Exhaust all 3 retries (100 + 300 + 900 = 1300ms).
        observerScope.advanceTimeBy(2_000L)
        observerScope.runCurrent()

        val errorObs = assertIs<SyncQueueObservation.Error>(observer.observation.value)
        assertEquals(DomainErrorCode.SyncQueueReadFailed, errorObs.error.code)
        // Must NOT fabricate an empty SyncQueueSnapshot on observer.state (ADR-0072 Decision C).
        assertTrue(observer.state.replayCache.isEmpty())

        // Clear the fault and manually trigger refresh().
        failReads = false
        observer.refresh()
        observerScope.runCurrent()

        val ready = assertIs<SyncQueueObservation.Ready>(observer.observation.value)
        assertEquals(1, ready.snapshot.rows.size)
        assertEquals("media-1", ready.snapshot.rows.single().entityId)
        assertEquals(listOf(ready.snapshot), observer.state.replayCache)
    }

    @Test
    fun syncQueueObserverIsolatesCorruptEnumRowsWithoutDroppingValidRows() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val driver = newInMemoryDriver()
        val db = YanamixCache(driver)
        val store = PendingOperationStore(db)
        val valid = store.enqueue(sampleInput(entityId = "media-valid"))

        // Insert one row with unknown op_kind and one with unknown state directly into SQLite.
        driver.execute(
            identifier = null,
            sql = """
                INSERT INTO PendingOperation (
                    server_id, user_id, entity_id, op_kind, payload, coalesce_key, state,
                    created_at_epoch_ms, updated_at_epoch_ms, attempt_count
                ) VALUES
                    ('server-1', 'user-1', 'media-bad-kind', 'FUTURE_OP_KIND', '{}', 'ck-bad-1', 'Pending', 1000, 1000, 0),
                    ('server-1', 'user-1', 'media-bad-state', 'SetFavorite', '{}', 'ck-bad-2', 'CORRUPT_STATE', 1000, 1000, 0)
            """.trimIndent(),
            parameters = 0,
        )

        val observerScope = TestScope(dispatcher)
        val observer = SyncQueueObserver(
            cache = db,
            blockedServers = MutableStateFlow(emptySet()),
            networkState = MutableStateFlow(NetworkState(isOnline = false)),
            scope = observerScope.backgroundScope,
            context = EmptyCoroutineContext,
        )

        observerScope.runCurrent()

        val ready = assertIs<SyncQueueObservation.Ready>(observer.observation.value)
        assertEquals(listOf(valid.id), ready.snapshot.rows.map { it.id })
        assertEquals("media-valid", ready.snapshot.rows.single().entityId)
        assertEquals(SyncAttention.Backlog, ready.snapshot.attention)
    }

    private fun newInMemoryDriver(): SqlDriver =
        JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { YanamixCache.Schema.create(it) }

    private fun sampleInput(entityId: String): PendingOperationInput = PendingOperationInput(
        serverId = "server-1",
        userId = "user-1",
        kind = PendingOperationKind.SetFavorite,
        entityId = entityId,
        payload = "{}",
    )

    private class FaultInjectingSqlDriver(
        private val delegate: SqlDriver,
    ) : SqlDriver by delegate {
        var onSql: ((String) -> Throwable?)? = null

        override fun execute(
            identifier: Int?,
            sql: String,
            parameters: Int,
            binders: (SqlPreparedStatement.() -> Unit)?,
        ): QueryResult<Long> {
            onSql?.invoke(sql)?.let { throw it }
            return delegate.execute(identifier, sql, parameters, binders)
        }

        override fun <R> executeQuery(
            identifier: Int?,
            sql: String,
            mapper: (SqlCursor) -> QueryResult<R>,
            parameters: Int,
            binders: (SqlPreparedStatement.() -> Unit)?,
        ): QueryResult<R> {
            onSql?.invoke(sql)?.let { throw it }
            return delegate.executeQuery(identifier, sql, mapper, parameters, binders)
        }
    }
}
