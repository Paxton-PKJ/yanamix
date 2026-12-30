package me.paxton.yanamix.data.sync

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.assertNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.time.Duration.Companion.seconds
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import me.paxton.yanamix.data.cache.YanamixCache
import me.paxton.yanamix.data.cache.selectEffectiveUserStates
import me.paxton.yanamix.data.server.RealServerRepository
import me.paxton.yanamix.datasource.api.DatasourceAuthRequest
import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.datasource.api.DatasourceCapabilities
import me.paxton.yanamix.datasource.api.DatasourceConnectionRequest
import me.paxton.yanamix.datasource.api.DatasourceError
import me.paxton.yanamix.datasource.api.DatasourceIdentity
import me.paxton.yanamix.datasource.api.DatasourceId
import me.paxton.yanamix.datasource.api.DatasourceKind
import me.paxton.yanamix.datasource.api.DatasourcePlayback
import me.paxton.yanamix.datasource.api.DatasourcePlaybackRequest
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.api.DatasourceServerNameRequest
import me.paxton.yanamix.datasource.api.MediaDatasource
import me.paxton.yanamix.datasource.api.PagedResult
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.Genre
import me.paxton.yanamix.domain.media.GenreQuery
import me.paxton.yanamix.domain.media.LibraryQuery
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.media.SearchFilterOptions
import me.paxton.yanamix.domain.media.SearchFilterOptionsQuery
import me.paxton.yanamix.domain.media.SearchQuery
import me.paxton.yanamix.domain.media.SearchResult
import me.paxton.yanamix.domain.media.SearchSuggestion
import me.paxton.yanamix.domain.media.SearchSuggestionQuery
import me.paxton.yanamix.domain.media.Tag
import me.paxton.yanamix.domain.media.TagQuery
import me.paxton.yanamix.domain.playback.WatchStatus
import me.paxton.yanamix.playback.testing.FakePlaybackReporter
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogEntry
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.logging.currentPageScope
import me.paxton.yanamix.platform.api.logging.currentTraceId
import me.paxton.yanamix.platform.api.network.NetworkMonitor
import me.paxton.yanamix.platform.api.network.NetworkState
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore

class PendingOperationSynchronizerTest {
    @Test
    fun queueObservabilityExplainsOfflineSkipAndPreservesRequestFailureDetail() = runTest {
        val database = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(database)
        val store = PendingOperationStore(YanamixCache(database), clock = { 1_000L })
        val settings = MemorySettingsStore()
        val tokens = MemoryTokenStore()
        seedSessions(settings, tokens, onlyServer1 = true)
        val failureMarker = "queue-request-detail-6b4f1d"
        val datasource = MultiServerDatasource().apply {
            favoriteFailures["server-1"] = DatasourceError.NetworkFailure(
                message = "request failed",
                cause = failureMarker,
            )
        }
        val monitor = ControlledNetworkMonitor(online = false)
        val logger = RecordingLogger()
        val syncScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val synchronizer = synchronizerWithOptionalLogger(
            store = store,
            datasource = datasource,
            settings = settings,
            tokens = tokens,
            monitor = monitor,
            scope = syncScope,
            logger = logger,
        )
        store.enqueue(
            PendingOperationInput(
                "server-1",
                "user-1",
                "media-observability",
                PendingOperationKind.SetFavorite,
                "true",
            ),
        )

        synchronizer.drainOnce()

        assertEquals(0, datasource.favoriteCalls["server-1"] ?: 0)
        assertTrue(
            logger.entries.any { entry ->
                entry.tag == "PendingOperationSynchronizer" &&
                    entry.context?.domain?.name == "Favorites" &&
                    entry.context.extras?.get("pending_operation.sync.status") == "skipped_offline" &&
                    entry.context.extras?.get("pending_operation.network_online") == "false" &&
                    (entry.message.contains("offline", ignoreCase = true) || entry.message.contains("离线"))
            },
            "An offline drain must leave a readable synchronizer log with the observed network verdict.",
        )

        monitor.setOnline(true)
        synchronizer.drainOnce()

        assertEquals(1, datasource.favoriteCalls["server-1"])
        assertTrue(
            logger.entries.any { entry ->
                entry.tag == "PendingOperationSynchronizer" &&
                    entry.context?.domain?.name == "Favorites" &&
                    entry.context.extras?.get("pending_operation.kind") == PendingOperationKind.SetFavorite.name &&
                    entry.context.extras?.get("pending_operation.sync.result") == "Retry" &&
                    entry.context.extras?.get("pending_operation.error_kind") == "NetworkFailure" &&
                    entry.context.extras?.get("pending_operation.error_detail")?.contains(failureMarker) == true
            },
            "A failed request must log its kind, disposition, error kind, and original error detail.",
        )
        syncScope.cancel()
    }

    /**
     * P5o.5b 主判据（ADR-0069 §4.8.5b）：进程重启后，行里持久化的未来 next_attempt_at 必须
     * 重新排上退避唤醒——退避唤醒原本是 scope.launch 的内存协程，进程退出即丢；重启落在退避
     * 窗口内时 drainBucket 对未到期桶头整桶静默 return，队列躺平到下一次 enqueue/网络翻转。
     */
    @Test
    fun startReschedulesPersistedFutureRetryAndDrainsWhenItElapses() = runTest {
        val database = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(database)
        var now = 1_000L
        val store = PendingOperationStore(YanamixCache(database), clock = { now })
        val settings = MemorySettingsStore()
        val tokens = MemoryTokenStore()
        seedSessions(settings, tokens, onlyServer1 = true)
        // 种一行未来退避：enqueue → markInFlight → markRetry(next_attempt_at = 31_000)，模拟
        // 上个进程在 30s 退避窗口内被关闭（内存唤醒协程随进程消失，行里只剩持久化时刻）。
        store.enqueue(PendingOperationInput("server-1", "user-1", "media-deferred", PendingOperationKind.SetFavorite, "true"))
        val id = store.pendingOperations().single().id
        store.markInFlight(id)
        store.markRetry(id, nextAttemptAtEpochMs = 31_000L, errorKind = "NetworkFailure", errorDetail = "fixture")

        val datasource = MultiServerDatasource()
        val recordedDelays = mutableListOf<kotlin.time.Duration>()
        val gate = CompletableDeferred<Unit>()
        val syncScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val synchronizer = PendingOperationSynchronizer(
            store = store,
            datasource = datasource,
            settingsStore = settings,
            tokenStore = tokens,
            networkMonitor = ControlledNetworkMonitor(online = true),
            scope = syncScope,
            clock = { now },
            backoffDelay = { duration -> recordedDelays += duration; gate.await() },
        )
        synchronizer.start()
        testScheduler.advanceUntilIdle()

        // 桶头未到期：启动那一发 wakeup 不得发出请求。
        assertNull(datasource.favoriteCalls["server-1"], "未到期的桶头不得在启动时发请求")
        // 重启必须按持久化的 next_attempt_at 重排退避唤醒（31_000 - 1_000 = 30s）。
        assertEquals(listOf(30.seconds), recordedDelays, "重启必须按持久化的 next_attempt_at 重排退避唤醒")

        now = 31_000L
        gate.complete(Unit)
        testScheduler.advanceUntilIdle()

        assertEquals(1, datasource.favoriteCalls["server-1"])
        assertTrue(store.pendingOperations().isEmpty(), "唤醒到期后队列必须排空")
        synchronizer.stop()
        syncScope.cancel()
    }

    @Test
    fun startEntersWakeupsLoopWhenRecoverInFlightThrows() = runTest {
        val delegate = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(delegate)
        var failNextExecute = false
        val driver = object : SqlDriver by delegate {
            override fun execute(
                identifier: Int?,
                sql: String,
                parameters: Int,
                binders: (SqlPreparedStatement.() -> Unit)?,
            ): QueryResult<Long> {
                if (failNextExecute) {
                    failNextExecute = false
                    throw IllegalStateException("transient recoverInFlight failure")
                }
                return delegate.execute(identifier, sql, parameters, binders)
            }
        }
        val store = PendingOperationStore(YanamixCache(driver), clock = { 1_000L })
        val settings = MemorySettingsStore()
        val tokens = MemoryTokenStore()
        seedSessions(settings, tokens, onlyServer1 = true)
        store.enqueue(PendingOperationInput("server-1", "user-1", "media-1", PendingOperationKind.SetFavorite, "true"))

        val datasource = MultiServerDatasource()
        val logger = RecordingLogger()
        val syncScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val synchronizer = PendingOperationSynchronizer(
            store = store,
            datasource = datasource,
            settingsStore = settings,
            tokenStore = tokens,
            networkMonitor = ControlledNetworkMonitor(online = true),
            scope = syncScope,
            logger = logger,
        )

        failNextExecute = true
        synchronizer.start()
        testScheduler.advanceUntilIdle()

        assertTrue(
            logger.entries.any { entry ->
                entry.level == LogLevel.Warning &&
                    entry.tag == "PendingOperationSynchronizer" &&
                    entry.message.contains("recoverInFlight")
            },
            "Startup recovery failure in recoverInFlight must be logged.",
        )
        assertEquals(1, datasource.favoriteCalls["server-1"], "Consumer loop must start and drain persisted operations.")
        assertTrue(store.pendingOperations().isEmpty())

        store.enqueue(PendingOperationInput("server-1", "user-1", "media-2", PendingOperationKind.SetFavorite, "false"))
        testScheduler.advanceUntilIdle()
        assertEquals(2, datasource.favoriteCalls["server-1"], "Consumer loop must keep processing new enqueues.")

        synchronizer.stop()
        syncScope.cancel()
        delegate.close()
    }

    @Test
    fun startEntersWakeupsLoopWhenRestoreBlockedServersAndRescheduleDeferredRetriesThrow() = runTest {
        val delegate = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(delegate)
        var remainingQueryFailures = 0
        val driver = object : SqlDriver by delegate {
            override fun <R> executeQuery(
                identifier: Int?,
                sql: String,
                mapper: (SqlCursor) -> QueryResult<R>,
                parameters: Int,
                binders: (SqlPreparedStatement.() -> Unit)?,
            ): QueryResult<R> {
                if (remainingQueryFailures > 0) {
                    remainingQueryFailures--
                    throw IllegalStateException("transient startup query failure")
                }
                return delegate.executeQuery(identifier, sql, mapper, parameters, binders)
            }
        }
        val store = PendingOperationStore(YanamixCache(driver), clock = { 1_000L })
        val settings = MemorySettingsStore()
        val tokens = MemoryTokenStore()
        seedSessions(settings, tokens, onlyServer1 = true)
        store.enqueue(PendingOperationInput("server-1", "user-1", "media-3", PendingOperationKind.SetFavorite, "true"))

        val datasource = MultiServerDatasource()
        val logger = RecordingLogger()
        val syncScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val synchronizer = PendingOperationSynchronizer(
            store = store,
            datasource = datasource,
            settingsStore = settings,
            tokenStore = tokens,
            networkMonitor = ControlledNetworkMonitor(online = true),
            scope = syncScope,
            logger = logger,
        )

        remainingQueryFailures = 3
        synchronizer.start()
        testScheduler.advanceUntilIdle()

        assertTrue(
            logger.entries.any { it.level == LogLevel.Warning && it.message.contains("recoverInFlight") },
            "Startup recovery failure in recoverInFlight must be logged.",
        )
        assertTrue(
            logger.entries.any { it.level == LogLevel.Warning && it.message.contains("restoreBlockedServers") },
            "Startup recovery failure in restoreBlockedServers must be logged.",
        )
        assertTrue(
            logger.entries.any { it.level == LogLevel.Warning && it.message.contains("rescheduleDeferredRetries") },
            "Startup recovery failure in rescheduleDeferredRetries must be logged.",
        )
        assertEquals(1, datasource.favoriteCalls["server-1"], "Consumer loop must still start and drain operations.")
        assertTrue(store.pendingOperations().isEmpty())

        synchronizer.stop()
        syncScope.cancel()
        delegate.close()
    }

    @Test
    fun startReschedulesDeferredRetriesOnInitialWakeupWhenStartupStepFails() = runTest {
        val delegate = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(delegate)
        var failOnQueryNumber = -1
        var queryCount = 0
        val driver = object : SqlDriver by delegate {
            override fun <R> executeQuery(
                identifier: Int?,
                sql: String,
                mapper: (SqlCursor) -> QueryResult<R>,
                parameters: Int,
                binders: (SqlPreparedStatement.() -> Unit)?,
            ): QueryResult<R> {
                queryCount++
                if (queryCount == failOnQueryNumber) {
                    throw IllegalStateException("transient rescheduleDeferredRetries failure")
                }
                return delegate.executeQuery(identifier, sql, mapper, parameters, binders)
            }
        }
        var now = 1_000L
        val store = PendingOperationStore(YanamixCache(driver), clock = { now })
        val settings = MemorySettingsStore()
        val tokens = MemoryTokenStore()
        seedSessions(settings, tokens, onlyServer1 = true)
        store.enqueue(PendingOperationInput("server-1", "user-1", "media-deferred-1", PendingOperationKind.SetFavorite, "true"))
        val id = store.pendingOperations().single().id
        store.markInFlight(id)
        store.markRetry(id, nextAttemptAtEpochMs = 31_000L, errorKind = "NetworkFailure", errorDetail = "fixture")

        val datasource = MultiServerDatasource()
        val logger = RecordingLogger()
        val recordedDelays = mutableListOf<kotlin.time.Duration>()
        val gate = CompletableDeferred<Unit>()
        val syncScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val synchronizer = PendingOperationSynchronizer(
            store = store,
            datasource = datasource,
            settingsStore = settings,
            tokenStore = tokens,
            networkMonitor = ControlledNetworkMonitor(online = true),
            scope = syncScope,
            clock = { now },
            backoffDelay = { duration -> recordedDelays += duration; gate.await() },
            logger = logger,
        )

        // During start(): query 1 = recoverInFlight (selectInFlight), query 2 = countPending,
        // query 3 = restoreBlockedServers (selectPending), query 4 = rescheduleDeferredRetries (selectPending).
        queryCount = 0
        failOnQueryNumber = 4
        synchronizer.start()
        testScheduler.advanceUntilIdle()

        assertTrue(
            logger.entries.any { it.level == LogLevel.Warning && it.message.contains("rescheduleDeferredRetries") },
            "Startup failure in rescheduleDeferredRetries must be logged.",
        )
        assertNull(datasource.favoriteCalls["server-1"], "Deferred row must not be sent before nextAttemptAtEpochMs.")
        assertEquals(
            listOf(30.seconds),
            recordedDelays,
            "Initial wakeup must recover and reschedule the persisted 30s deferred retry.",
        )

        now = 31_000L
        gate.complete(Unit)
        testScheduler.advanceUntilIdle()

        assertEquals(1, datasource.favoriteCalls["server-1"], "Rescheduled deferred retry must drain once due.")
        assertTrue(store.pendingOperations().isEmpty())

        synchronizer.stop()
        syncScope.cancel()
        delegate.close()
    }

    @Test
    fun rescheduleDeferredRetriesBacksOffAndRecoversAcrossConsecutiveFailuresWithoutStalling() = runTest {
        val delegate = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(delegate)
        var failPendingQueries = false
        val driver = object : SqlDriver by delegate {
            override fun <R> executeQuery(
                identifier: Int?,
                sql: String,
                mapper: (SqlCursor) -> QueryResult<R>,
                parameters: Int,
                binders: (SqlPreparedStatement.() -> Unit)?,
            ): QueryResult<R> {
                if (failPendingQueries && sql.contains("state = 'Pending'")) {
                    throw IllegalStateException("persistent transient storage failure")
                }
                return delegate.executeQuery(identifier, sql, mapper, parameters, binders)
            }
        }
        var now = 1_000L
        val store = PendingOperationStore(YanamixCache(driver), clock = { now })
        val settings = MemorySettingsStore()
        val tokens = MemoryTokenStore()
        seedSessions(settings, tokens, onlyServer1 = true)
        store.enqueue(PendingOperationInput("server-1", "user-1", "media-deferred-backoff", PendingOperationKind.SetFavorite, "true"))
        val id = store.pendingOperations().single().id
        store.markInFlight(id)
        store.markRetry(id, nextAttemptAtEpochMs = 31_000L, errorKind = "NetworkFailure", errorDetail = "fixture")

        val datasource = MultiServerDatasource()
        val logger = RecordingLogger()
        val recordedDelays = mutableListOf<kotlin.time.Duration>()
        val gates = mutableListOf<CompletableDeferred<Unit>>()
        val syncScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val synchronizer = PendingOperationSynchronizer(
            store = store,
            datasource = datasource,
            settingsStore = settings,
            tokenStore = tokens,
            networkMonitor = ControlledNetworkMonitor(online = true),
            scope = syncScope,
            clock = { now },
            backoffDelay = { duration ->
                recordedDelays += duration
                val gate = CompletableDeferred<Unit>()
                gates += gate
                gate.await()
            },
            logger = logger,
        )

        // Storage fails throughout startup and initial wakeups; recovery must deduplicate into a single
        // attempt-1 backoff (2s) without stalling.
        failPendingQueries = true
        synchronizer.start()
        testScheduler.advanceUntilIdle()

        assertEquals(
            listOf(2.seconds),
            recordedDelays,
            "Failed delayed-retry recovery on initial wakeups must schedule a single attempt 1 backoff (2s).",
        )
        assertNull(datasource.favoriteCalls["server-1"])

        // Storage is still failing when attempt 1 wakes up: wakeup immediately fails again on
        // UnconfinedTestDispatcher, verifying recoveryWakeupScheduled was cleared before wakeups.send(Unit)
        // and attempt 2 (4s) is scheduled.
        now = 3_000L
        gates[0].complete(Unit)
        testScheduler.advanceUntilIdle()

        assertEquals(
            listOf(2.seconds, 4.seconds),
            recordedDelays,
            "Consecutive recovery failure must schedule attempt 2 backoff (4s) without dropping the timer.",
        )
        assertNull(datasource.favoriteCalls["server-1"])

        // Storage recovers before attempt 2 wakes up: remaining delay is 31_000 - 7_000 = 24s.
        failPendingQueries = false
        now = 7_000L
        gates[1].complete(Unit)
        testScheduler.advanceUntilIdle()

        assertEquals(
            listOf(2.seconds, 4.seconds, 24.seconds),
            recordedDelays,
            "Recovered wakeup must reschedule the persisted operation for its remaining 24s backoff.",
        )
        assertNull(datasource.favoriteCalls["server-1"], "Operation must still wait until nextAttemptAtEpochMs.")

        // Complete the rescheduled 24s gate at 31_000L: operation must drain and queue must empty.
        now = 31_000L
        gates[2].complete(Unit)
        testScheduler.advanceUntilIdle()

        assertEquals(1, datasource.favoriteCalls["server-1"], "Queue must not stall after delayed-retry recovery failures.")
        assertTrue(store.pendingOperations().isEmpty())
        assertTrue(
            logger.entries.any { it.level == LogLevel.Warning && it.message.contains("rescheduleDeferredRetries") },
            "Startup rescheduleDeferredRetries failure must be logged.",
        )
        assertTrue(
            logger.entries.any { it.level == LogLevel.Warning && it.message.contains("attempt=1") },
            "Scheduled recovery wakeup must be logged.",
        )

        synchronizer.stop()
        syncScope.cancel()
        delegate.close()
    }

    @Test
    fun rescheduleDeferredRetriesCancelsPendingRecoveryWakeupWhenEarlyWakeupSucceeds() = runTest {
        val delegate = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(delegate)
        var failPendingQueries = false
        val driver = object : SqlDriver by delegate {
            override fun <R> executeQuery(
                identifier: Int?,
                sql: String,
                mapper: (SqlCursor) -> QueryResult<R>,
                parameters: Int,
                binders: (SqlPreparedStatement.() -> Unit)?,
            ): QueryResult<R> {
                if (failPendingQueries && sql.contains("state = 'Pending'")) {
                    throw IllegalStateException("transient storage failure")
                }
                return delegate.executeQuery(identifier, sql, mapper, parameters, binders)
            }
        }
        var now = 1_000L
        val store = PendingOperationStore(YanamixCache(driver), clock = { now })
        val settings = MemorySettingsStore()
        val tokens = MemoryTokenStore()
        seedSessions(settings, tokens, onlyServer1 = true)
        store.enqueue(PendingOperationInput("server-1", "user-1", "media-deferred-early", PendingOperationKind.SetFavorite, "true"))
        val id = store.pendingOperations().single().id
        store.markInFlight(id)
        store.markRetry(id, nextAttemptAtEpochMs = 31_000L, errorKind = "NetworkFailure", errorDetail = "fixture")

        val datasource = MultiServerDatasource()
        val recordedDelays = mutableListOf<kotlin.time.Duration>()
        val gates = mutableListOf<CompletableDeferred<Unit>>()
        var recoveryTimerCancelled = false
        val syncScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val synchronizer = PendingOperationSynchronizer(
            store = store,
            datasource = datasource,
            settingsStore = settings,
            tokenStore = tokens,
            networkMonitor = ControlledNetworkMonitor(online = true),
            scope = syncScope,
            clock = { now },
            backoffDelay = { duration ->
                recordedDelays += duration
                val index = gates.size
                val gate = CompletableDeferred<Unit>()
                gates += gate
                try {
                    gate.await()
                } catch (e: kotlinx.coroutines.CancellationException) {
                    if (index == 0) recoveryTimerCancelled = true
                    throw e
                }
            },
        )

        // Storage fails during startup and initial wakeups, scheduling the 2s recovery wakeup.
        failPendingQueries = true
        synchronizer.start()
        testScheduler.advanceUntilIdle()

        assertEquals(listOf(2.seconds), recordedDelays, "Pending recovery wakeup (2s) must be scheduled.")

        // Storage recovers and an unrelated enqueue arrives early while the recovery timer is still waiting.
        failPendingQueries = false
        store.enqueue(PendingOperationInput("server-1", "user-1", "media-immediate", PendingOperationKind.SetFavorite, "false"))
        testScheduler.advanceUntilIdle()

        assertTrue(recoveryTimerCancelled, "Pending recovery wakeup must be cancelled once an early wakeup succeeds.")
        assertEquals(1, datasource.favoriteCalls["server-1"], "Immediate enqueued operation must drain right away.")
        assertEquals(
            listOf(2.seconds, 30.seconds),
            recordedDelays,
            "Early wakeup must reschedule the deferred retry once without duplicating timers.",
        )

        now = 31_000L
        gates[1].complete(Unit)
        testScheduler.advanceUntilIdle()

        assertEquals(2, datasource.favoriteCalls["server-1"], "Deferred operation must drain once due.")
        assertTrue(store.pendingOperations().isEmpty())

        synchronizer.stop()
        syncScope.cancel()
        delegate.close()
    }

    /** P5o.5b 护栏 a：已到期的行不排唤醒——启动那一发 wakeup 直接排空它们。 */
    @Test
    fun startDoesNotScheduleBackoffForAlreadyDueRetries() = runTest {
        val database = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(database)
        val store = PendingOperationStore(YanamixCache(database), clock = { 1_000L })
        val settings = MemorySettingsStore()
        val tokens = MemoryTokenStore()
        seedSessions(settings, tokens, onlyServer1 = true)
        store.enqueue(PendingOperationInput("server-1", "user-1", "media-due", PendingOperationKind.SetFavorite, "true"))
        val id = store.pendingOperations().single().id
        store.markInFlight(id)
        store.markRetry(id, nextAttemptAtEpochMs = 500L, errorKind = "NetworkFailure", errorDetail = "fixture")

        val datasource = MultiServerDatasource()
        val recordedDelays = mutableListOf<kotlin.time.Duration>()
        val syncScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val synchronizer = PendingOperationSynchronizer(
            store = store,
            datasource = datasource,
            settingsStore = settings,
            tokenStore = tokens,
            networkMonitor = ControlledNetworkMonitor(online = true),
            scope = syncScope,
            clock = { 1_000L },
            backoffDelay = { duration -> recordedDelays += duration },
        )
        synchronizer.start()
        testScheduler.advanceUntilIdle()

        assertTrue(recordedDelays.isEmpty(), "已到期的行不得再排退避唤醒")
        assertEquals(1, datasource.favoriteCalls["server-1"], "启动一发即排空已到期行")
        assertTrue(store.pendingOperations().isEmpty())
        synchronizer.stop()
        syncScope.cancel()
    }

    /** P5o.5b 护栏 b：重排的唤醒到期后仍走 drainIfOnline 的网络门，不绕过。 */
    @Test
    fun rescheduledRetryStillWaitsForNetworkGate() = runTest {
        val database = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(database)
        var now = 1_000L
        val store = PendingOperationStore(YanamixCache(database), clock = { now })
        val settings = MemorySettingsStore()
        val tokens = MemoryTokenStore()
        seedSessions(settings, tokens, onlyServer1 = true)
        store.enqueue(PendingOperationInput("server-1", "user-1", "media-offline-deferred", PendingOperationKind.SetFavorite, "true"))
        val id = store.pendingOperations().single().id
        store.markInFlight(id)
        store.markRetry(id, nextAttemptAtEpochMs = 31_000L, errorKind = "NetworkFailure", errorDetail = "fixture")

        val datasource = MultiServerDatasource()
        val monitor = ControlledNetworkMonitor(online = false)
        val syncScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val synchronizer = PendingOperationSynchronizer(
            store = store,
            datasource = datasource,
            settingsStore = settings,
            tokenStore = tokens,
            networkMonitor = monitor,
            scope = syncScope,
            clock = { now },
            backoffDelay = { _ -> },
        )
        synchronizer.start()
        testScheduler.advanceUntilIdle()

        now = 31_000L
        testScheduler.advanceUntilIdle()
        assertNull(datasource.favoriteCalls["server-1"], "离线时唤醒到期也不得发请求")

        monitor.setOnline(true)
        testScheduler.advanceUntilIdle()
        assertEquals(1, datasource.favoriteCalls["server-1"], "网络恢复后必须排空")
        assertTrue(store.pendingOperations().isEmpty())
        synchronizer.stop()
        syncScope.cancel()
    }

    /** P5o.5b 护栏 c：同一时刻只排一次唤醒（distinct），不得每个桶各起一个协程。 */
    @Test
    fun startSchedulesOneWakeupPerDistinctNextAttemptTime() = runTest {
        val database = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(database)
        var now = 1_000L
        val store = PendingOperationStore(YanamixCache(database), clock = { now })
        val settings = MemorySettingsStore()
        val tokens = MemoryTokenStore()
        seedSessions(settings, tokens, onlyServer1 = true)
        // 两桶各一行同 31_000；第三行 45_000。
        listOf(
            Triple("media-a", "user-1", 31_000L),
            Triple("media-b", "user-2", 31_000L),
            Triple("media-c", "user-1", 45_000L),
        ).forEach { (entityId, userId, nextAttempt) ->
            store.enqueue(PendingOperationInput("server-1", userId, entityId, PendingOperationKind.SetFavorite, "true"))
            val id = store.pendingOperations().single { it.entityId == entityId }.id
            store.markInFlight(id)
            store.markRetry(id, nextAttemptAtEpochMs = nextAttempt, errorKind = "NetworkFailure", errorDetail = "fixture")
        }

        val datasource = MultiServerDatasource()
        val recordedDelays = mutableListOf<kotlin.time.Duration>()
        val syncScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val synchronizer = PendingOperationSynchronizer(
            store = store,
            datasource = datasource,
            settingsStore = settings,
            tokenStore = tokens,
            networkMonitor = ControlledNetworkMonitor(online = true),
            scope = syncScope,
            clock = { now },
            backoffDelay = { duration -> recordedDelays += duration },
        )
        synchronizer.start()
        testScheduler.advanceUntilIdle()

        assertEquals(
            listOf(30.seconds, 44.seconds),
            recordedDelays.sorted(),
            "同一时刻只排一次唤醒：distinct 时刻各一条，不是每行一条",
        )
        synchronizer.stop()
        syncScope.cancel()
    }

    @Test
    fun authenticationFailureBlocksWholeServerKeepsRowsAndSessionUpdateResumesOnlyThatServer() = runTest {
        val database = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(database)
        val cache = YanamixCache(database)
        val store = PendingOperationStore(cache, clock = { 1_000L })
        val settings = MemorySettingsStore()
        val tokens = MemoryTokenStore()
        seedSessions(settings, tokens)

        val datasource = MultiServerDatasource().apply {
            favoriteFailures["server-1"] = DatasourceError.InvalidSession("expired")
            favoriteFailures["server-2"] = null
            reporter("server-1").watchStateResult = DatasourceResult.Success(Unit)
        }
        val monitor = ControlledNetworkMonitor(online = true)
        val syncScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val synchronizer = PendingOperationSynchronizer(
            store = store,
            datasource = datasource,
            settingsStore = settings,
            tokenStore = tokens,
            networkMonitor = monitor,
            scope = syncScope,
            clock = { 1_000L },
            backoffDelay = { _ -> },
        )
        synchronizer.start()

        store.enqueue(PendingOperationInput("server-1", "user-1", "media-favorite", PendingOperationKind.SetFavorite, "true"))
        store.enqueue(PendingOperationInput("server-2", "user-2", "media-other", PendingOperationKind.SetFavorite, "true"))
        testScheduler.advanceUntilIdle()

        assertTrue(synchronizer.isBlocked(ServerId("server-1")))
        assertEquals(1, datasource.favoriteCalls["server-1"])
        assertEquals(1, datasource.favoriteCalls["server-2"])
        assertEquals(1, store.pendingOperations().count { it.serverId == "server-1" })
        assertTrue(store.failedByBucket("server-1", "user-1", "media-favorite").isEmpty())

        store.enqueue(PendingOperationInput("server-1", "user-1", "media-watched", PendingOperationKind.SetWatched, WatchStatus.Watched.name))
        testScheduler.advanceUntilIdle()
        assertEquals(0, datasource.reporter("server-1").watchStates.size)
        assertEquals(2, store.pendingOperations().count { it.serverId == "server-1" })

        datasource.favoriteFailures["server-1"] = null
        synchronizer.onSessionUpdated(ServerId("server-1"))
        testScheduler.advanceUntilIdle()

        assertFalse(synchronizer.isBlocked(ServerId("server-1")))
        assertEquals(2, datasource.favoriteCalls["server-1"])
        assertEquals(1, datasource.reporter("server-1").watchStates.size)
        assertEquals(WatchStatus.Watched, datasource.reporter("server-1").watchStates.single().status)
        assertTrue(store.pendingOperations().none { it.serverId == "server-1" })
        assertTrue(store.failedByBucket("server-1", "user-1", "media-favorite").isEmpty())
        assertTrue(store.failedByBucket("server-1", "user-1", "media-watched").isEmpty())

        synchronizer.stop()
        syncScope.cancel()
    }

    // 分支 2 第 8 项（替代 legacy ADR-0068 §8 的 401/403 同一服务器级 Blocked）：权限不足靠重新登录解决不了，
    // 403 只让该操作失败（可见、可重试/丢弃），不暂停服务器上的其它写入。修复前本用例断言的是相反契约，
    // 改为现状后在 isBlocked 处红。
    @Test
    fun permissionDeniedFailsOnlyThatOperationWithoutBlockingTheServer() = runTest {
        val database = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(database)
        val cache = YanamixCache(database)
        val store = PendingOperationStore(cache, clock = { 1_000L })
        val settings = MemorySettingsStore()
        val tokens = MemoryTokenStore()
        seedSessions(settings, tokens, onlyServer1 = true)
        val datasource = MultiServerDatasource().apply {
            favoriteFailures["server-1"] = DatasourceError.PermissionDenied("forbidden")
        }
        val synchronizer = PendingOperationSynchronizer(
            store = store,
            datasource = datasource,
            settingsStore = settings,
            tokenStore = tokens,
            networkMonitor = ControlledNetworkMonitor(online = true),
            scope = backgroundScope,
            clock = { 1_000L },
            backoffDelay = { _ -> },
        )
        store.enqueue(PendingOperationInput("server-1", "user-1", "media-1", PendingOperationKind.SetFavorite, "true"))
        store.enqueue(PendingOperationInput("server-1", "user-1", "media-2", PendingOperationKind.SetWatched, WatchStatus.Watched.name))

        synchronizer.drainOnce()

        assertFalse(synchronizer.isBlocked(ServerId("server-1")), "403 不得阻塞服务器")
        val failed = store.failedByBucket("server-1", "user-1", "media-1").single()
        assertEquals("PermissionDenied", failed.lastErrorKind)
        assertTrue(store.pendingOperations().isEmpty(), "同服务器的其它操作继续发送")
        assertEquals(1, datasource.reporter("server-1").watchStates.size)
    }

    // 分支 2 第 2 项：同一服务器上旧用户 A 留有队列行、用户 B 已登录。修复前 A 的行以 user mismatch 把整台服务器
    // 加入阻塞集，B 的桶在分桶过滤或 process 入口被跳过（favoriteCalls 为 null），isBlocked 为 true；
    // 每次会话更新清除后 A 的行又会把整台服务器重新阻塞。
    @Test
    fun residualRowsOfAnotherUserBlockOnlyThatUserAndNotTheLoggedInUser() = runTest {
        val database = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(database)
        val store = PendingOperationStore(YanamixCache(database), clock = { 1_000L })
        val settings = MemorySettingsStore()
        val tokens = MemoryTokenStore()
        // server-1 当前登录的是 user-2（B）。
        settings.writeString(
            "emby.servers",
            "{\"servers\":[{\"id\":\"server-1\",\"name\":\"server-1\",\"type\":\"Emby\",\"baseUrl\":\"https://one.example.test\"," +
                "\"session\":{\"sessionId\":\"session-b\",\"userId\":\"user-2\",\"userName\":\"B\"}}]}",
        )
        tokens.write(RealServerRepository.tokenKey(ServerId("server-1")), "token-b")
        val datasource = MultiServerDatasource()
        val synchronizer = PendingOperationSynchronizer(
            store, datasource, settings, tokens, ControlledNetworkMonitor(true), backgroundScope,
            clock = { 1_000L }, backoffDelay = { _ -> },
        )
        store.enqueue(PendingOperationInput("server-1", "user-1", "media-a", PendingOperationKind.SetFavorite, "true"))
        store.enqueue(PendingOperationInput("server-1", "user-2", "media-b", PendingOperationKind.SetFavorite, "true"))

        synchronizer.drainOnce()

        assertEquals(1, datasource.favoriteCalls["server-1"], "B 的收藏必须发出")
        assertFalse(synchronizer.isBlocked(ServerId("server-1")), "A 的残留行不得让当前登录的 B 被拦")
        val remaining = store.pendingOperations().single()
        assertEquals("user-1", remaining.userId)
        assertEquals("Blocked", remaining.lastErrorKind)

        // B 之后的新写入同样不被 A 的残留行阻塞；会话更新后 A 的行再次判为 mismatch 也只阻塞 A 自己。
        synchronizer.onSessionUpdated(ServerId("server-1"))
        store.enqueue(PendingOperationInput("server-1", "user-2", "media-c", PendingOperationKind.SetFavorite, "true"))
        synchronizer.drainOnce()
        assertEquals(2, datasource.favoriteCalls["server-1"])
        assertFalse(synchronizer.isBlocked(ServerId("server-1")))
        assertEquals(listOf("user-1"), store.pendingOperations().map { it.userId })
    }

    // 分支 2 第 2 项：对外阻塞集按当前持久会话重算。重启时持久 Blocked 行属于另一用户 → 首次排空后不再算作
    // 当前登录受阻；当前用户随后登出（无会话）→ 该服务器重新进入对外阻塞集，主动操作会被引向登录。
    @Test
    fun blockedServerProjectionFollowsTheStoredSessionAcrossRestartAndLogout() = runTest {
        val database = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(database)
        val store = PendingOperationStore(YanamixCache(database), clock = { 1_000L })
        val settings = MemorySettingsStore()
        val tokens = MemoryTokenStore()
        settings.writeString(
            "emby.servers",
            "{\"servers\":[{\"id\":\"server-1\",\"name\":\"server-1\",\"type\":\"Emby\",\"baseUrl\":\"https://one.example.test\"," +
                "\"session\":{\"sessionId\":\"session-b\",\"userId\":\"user-2\",\"userName\":\"B\"}}]}",
        )
        tokens.write(RealServerRepository.tokenKey(ServerId("server-1")), "token-b")
        val residual = store.enqueue(PendingOperationInput("server-1", "user-1", "media-a", PendingOperationKind.SetFavorite, "true"))
        store.markInFlight(residual.id)
        store.markBlocked(residual.id, errorKind = "Blocked", errorDetail = "previous user")
        val synchronizer = PendingOperationSynchronizer(
            store, MultiServerDatasource(), settings, tokens, ControlledNetworkMonitor(true), backgroundScope,
            clock = { 1_000L }, backoffDelay = { _ -> },
        )

        synchronizer.drainOnce()
        assertFalse(synchronizer.isBlocked(ServerId("server-1")), "另一用户的持久 Blocked 行不得让当前登录的 B 受阻")

        // B 登出：记录保留、session 清空（RealServerRepository.logout 的本地形态）。
        settings.writeString(
            "emby.servers",
            "{\"servers\":[{\"id\":\"server-1\",\"name\":\"server-1\",\"type\":\"Emby\",\"baseUrl\":\"https://one.example.test\"}]}",
        )
        tokens.write(RealServerRepository.tokenKey(ServerId("server-1")), null)
        synchronizer.drainOnce()
        assertTrue(synchronizer.isBlocked(ServerId("server-1")), "无会话时服务器上仍有受阻意图，必须对外可见")
    }

    // 分支 2 第 4 项补充：删除服务器时已在途的请求随后返回 401，不得把已删除服务器重新加入阻塞集。
    @Test
    fun lateAuthenticationFailureAfterServerDiscardDoesNotReblock() = runTest {
        val database = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(database)
        val store = PendingOperationStore(YanamixCache(database), clock = { 1_000L })
        val settings = MemorySettingsStore()
        val tokens = MemoryTokenStore()
        seedSessions(settings, tokens, onlyServer1 = true)
        val requestEntered = CompletableDeferred<Unit>()
        val releaseResponse = CompletableDeferred<Unit>()
        val datasource = object : MultiServerDatasource() {
            override suspend fun setFavorite(session: DatasourceAuthSession, ref: MediaRef, favorite: Boolean): DatasourceResult<Unit> {
                favoriteCalls[session.serverId.value] = (favoriteCalls[session.serverId.value] ?: 0) + 1
                requestEntered.complete(Unit)
                releaseResponse.await()
                return DatasourceResult.Failure(DatasourceError.InvalidSession("expired"))
            }
        }
        val synchronizer = PendingOperationSynchronizer(
            store, datasource, settings, tokens, ControlledNetworkMonitor(true), backgroundScope,
            clock = { 1_000L }, backoffDelay = { _ -> },
        )
        store.enqueue(PendingOperationInput("server-1", "user-1", "media-1", PendingOperationKind.SetFavorite, "true"))
        val drain = backgroundScope.launch { synchronizer.drainOnce() }
        requestEntered.await()

        synchronizer.discardServer(ServerId("server-1"))
        releaseResponse.complete(Unit)
        drain.join()

        assertFalse(synchronizer.isBlocked(ServerId("server-1")))
        assertEquals(emptySet(), synchronizer.blockedServers.value)
        assertTrue(store.pendingOperations().isEmpty())
    }

    // 分支 2 第 4 项补充：读会话期间服务器被删除（记录已移除 → 读到缺会话），旧判定不得阻塞已删除服务器。
    // 依赖「代际在读会话之前捕获」；捕获移到读会话之后时本测试红。
    @Test
    fun sessionMissingObservedDuringServerDiscardDoesNotReblock() = runTest {
        val database = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(database)
        val store = PendingOperationStore(YanamixCache(database), clock = { 1_000L })
        val settings = GatedSettingsStore()
        val tokens = MemoryTokenStore()
        seedSessions(settings.delegate, tokens, onlyServer1 = true)
        val datasource = MultiServerDatasource()
        val synchronizer = PendingOperationSynchronizer(
            store, datasource, settings, tokens, ControlledNetworkMonitor(true), backgroundScope,
            clock = { 1_000L }, backoffDelay = { _ -> },
        )
        store.enqueue(PendingOperationInput("server-1", "user-1", "media-1", PendingOperationKind.SetFavorite, "true"))
        settings.armServersGate()
        val drain = backgroundScope.launch { synchronizer.drainOnce() }
        settings.entered.await()

        synchronizer.discardServer(ServerId("server-1"))
        settings.delegate.writeString("emby.servers", "{\"servers\":[]}")
        settings.release.complete(Unit)
        drain.join()

        assertNull(datasource.favoriteCalls["server-1"])
        assertEquals(emptySet(), synchronizer.blockedServers.value)
        assertTrue(store.pendingOperations().isEmpty())
    }

    @Test
    fun blockedMarkerSurvivesReplacementAndRestartUntilSessionUpdateClearsIt() = runTest {
        val database = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(database)
        val store = PendingOperationStore(YanamixCache(database), clock = { 1_000L })
        val settings = MemorySettingsStore()
        val tokens = MemoryTokenStore()
        seedSessions(settings, tokens, onlyServer1 = true)
        val input = PendingOperationInput("server-1", "user-1", "media-1", PendingOperationKind.SetFavorite, "true")
        val failing = MultiServerDatasource().apply {
            favoriteFailures["server-1"] = DatasourceError.InvalidSession("expired")
        }
        val first = PendingOperationSynchronizer(
            store, failing, settings, tokens, ControlledNetworkMonitor(true), backgroundScope,
            clock = { 1_000L }, backoffDelay = { _ -> },
        )
        store.enqueue(input)
        first.drainOnce()
        assertEquals("Blocked", store.pendingOperations().single().lastErrorKind)

        // A newer local value for the same coalesce key must not erase the only durable server-block marker.
        store.enqueue(input.copy(payload = "false"))
        assertEquals("Blocked", store.pendingOperations().single().lastErrorKind)

        val succeeding = MultiServerDatasource()
        val syncScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val restarted = PendingOperationSynchronizer(
            store, succeeding, settings, tokens, ControlledNetworkMonitor(true), syncScope,
            clock = { 2_000L }, backoffDelay = { _ -> },
        )
        restarted.drainOnce()
        assertTrue(restarted.isBlocked(ServerId("server-1")))
        assertEquals(null, succeeding.favoriteCalls["server-1"])

        restarted.onSessionUpdated(ServerId("server-1"))
        testScheduler.advanceUntilIdle()
        restarted.drainOnce()
        assertEquals(1, succeeding.favoriteCalls["server-1"])
        assertTrue(store.pendingOperations().isEmpty())
        syncScope.cancel()
    }

    @Test
    fun sessionUpdateAtBlockNotificationCannotLeaveAStaleMarkerForRestart() = runTest {
        val database = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            YanamixCache.Schema.create(database)
            val store = PendingOperationStore(YanamixCache(database), clock = { 1_000L })
            val settings = MemorySettingsStore()
            val tokens = MemoryTokenStore()
            seedSessions(settings, tokens, onlyServer1 = true)
            val server = ServerId("server-1")
            val failing = MultiServerDatasource().apply {
                favoriteFailures[server.value] = DatasourceError.InvalidSession("old session")
            }
            lateinit var synchronizer: PendingOperationSynchronizer
            val loginFinished = CompletableDeferred<Unit>()
            val logger = object : AppLogger {
                override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?, context: LogContext?) {
                    val status = context?.extras?.get(LogContext.EXTRA_PENDING_OPERATION_SYNC_STATUS)
                    if (status != LogContext.PENDING_OPERATION_STATUS_BLOCKED) return
                    // 旧实现此时已发布内存阻塞，drainBucket 却还未提交 SQL。用同步入口精确插入登录，
                    // 随后模拟在下一轮唤醒前退出，避免定时器或调度运气决定是否复现。
                    backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) {
                        synchronizer.onSessionUpdated(server)
                        loginFinished.complete(Unit)
                    }
                }
            }
            synchronizer = PendingOperationSynchronizer(
                store, failing, settings, tokens, ControlledNetworkMonitor(true), backgroundScope, logger = logger,
            )
            store.enqueue(PendingOperationInput(server.value, "user-1", "media-1", PendingOperationKind.SetFavorite, "true"))
            synchronizer.drainOnce()
            assertTrue(loginFinished.isCompleted)
            assertFalse(synchronizer.isBlocked(server))
            assertNull(store.pendingOperations().single().lastErrorKind)

            val succeeding = MultiServerDatasource()
            val restarted = PendingOperationSynchronizer(
                store, succeeding, settings, tokens, ControlledNetworkMonitor(true), backgroundScope,
            )
            restarted.drainOnce()
            assertEquals(1, succeeding.favoriteCalls[server.value])
            assertTrue(store.pendingOperations().isEmpty())
        } finally {
            database.close()
        }
    }

    @Test
    fun oldSessionAuthenticationResponseCannotReblockAfterSessionUpdate() = runTest {
        val database = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(database)
        val store = PendingOperationStore(YanamixCache(database), clock = { 1_000L })
        val settings = MemorySettingsStore()
        val tokens = MemoryTokenStore()
        seedSessions(settings, tokens, onlyServer1 = true)
        val requestEntered = CompletableDeferred<Unit>()
        val releaseOldResponse = CompletableDeferred<Unit>()
        val datasource = object : MultiServerDatasource() {
            override suspend fun setFavorite(
                session: DatasourceAuthSession,
                ref: MediaRef,
                favorite: Boolean,
            ): DatasourceResult<Unit> {
                val call = (favoriteCalls[session.serverId.value] ?: 0) + 1
                favoriteCalls[session.serverId.value] = call
                if (call == 1) {
                    requestEntered.complete(Unit)
                    releaseOldResponse.await()
                    return DatasourceResult.Failure(DatasourceError.InvalidSession("old session"))
                }
                return DatasourceResult.Success(Unit)
            }
        }
        val syncScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val synchronizer = PendingOperationSynchronizer(
            store, datasource, settings, tokens, ControlledNetworkMonitor(true), syncScope,
            clock = { 1_000L }, backoffDelay = { _ -> },
        )
        synchronizer.start()
        store.enqueue(PendingOperationInput("server-1", "user-1", "media-1", PendingOperationKind.SetFavorite, "true"))
        requestEntered.await()

        synchronizer.onSessionUpdated(ServerId("server-1"))
        releaseOldResponse.complete(Unit)
        testScheduler.advanceUntilIdle()

        assertFalse(synchronizer.isBlocked(ServerId("server-1")))
        assertEquals(2, datasource.favoriteCalls["server-1"])
        assertTrue(store.pendingOperations().isEmpty())
        synchronizer.stop()
        syncScope.cancel()
    }

    @Test
    fun manualRetryUsesNetworkGateAndEventuallyDrainsAfterReturningOnline() = runTest {
        val database = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(database)
        val store = PendingOperationStore(YanamixCache(database), clock = { 1_000L })
        val settings = MemorySettingsStore()
        val tokens = MemoryTokenStore()
        seedSessions(settings, tokens, onlyServer1 = true)
        val datasource = MultiServerDatasource().also {
            it.favoriteFailures["server-1"] = DatasourceError.ResponseFailure("gone", 404)
        }
        val monitor = ControlledNetworkMonitor(online = true)
        val syncScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val synchronizer = PendingOperationSynchronizer(
            store, datasource, settings, tokens, monitor, syncScope,
            clock = { 1_000L }, backoffDelay = { _ -> },
        )
        synchronizer.start()
        val operation = store.enqueue(PendingOperationInput("server-1", "user-1", "media-retry", PendingOperationKind.SetFavorite, "true"))
        testScheduler.advanceUntilIdle()
        assertEquals(1, datasource.favoriteCalls["server-1"])
        assertEquals(PendingOperationState.Failed, store.failedByBucket("server-1", "user-1", "media-retry").single().state)

        datasource.favoriteFailures["server-1"] = null
        monitor.setOnline(false)
        assertTrue(store.retryFailed(operation.id) is PendingOperationStore.FailedRetryResult.Requeued)
        testScheduler.advanceUntilIdle()
        assertEquals(1, datasource.favoriteCalls["server-1"], "offline retry must not send a request")
        assertEquals(1L, store.countByBucket("server-1", "user-1", "media-retry"))

        monitor.setOnline(true)
        testScheduler.advanceUntilIdle()
        assertEquals(2, datasource.favoriteCalls["server-1"])
        assertEquals(0L, store.countByBucket("server-1", "user-1", "media-retry"))
        synchronizer.stop()
        syncScope.cancel()
    }

    @Test
    fun progressReplaysAfterWatchedAndConfirmationMatchesLatestOverlayIntent() = runTest {
        val database = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(database)
        val cache = YanamixCache(database)
        val store = PendingOperationStore(cache, clock = { 1_000L })
        val settings = MemorySettingsStore()
        val tokens = MemoryTokenStore()
        seedSessions(settings, tokens, onlyServer1 = true)
        val datasource = MultiServerDatasource()
        val synchronizer = PendingOperationSynchronizer(
            store = store,
            datasource = datasource,
            settingsStore = settings,
            tokenStore = tokens,
            networkMonitor = ControlledNetworkMonitor(online = true),
            scope = backgroundScope,
            clock = { 1_000L },
            backoffDelay = { _ -> },
        )

        store.enqueue(
            PendingOperationInput(
                "server-1", "user-1", "media-1", PendingOperationKind.SetWatched, WatchStatus.Watched.name,
            ),
        )
        store.enqueue(
            PendingOperationInput(
                "server-1", "user-1", "media-1", PendingOperationKind.SetProgress,
                progressPayload(positionMs = 20_000L, durationMs = 60_000L, lastPlayedEpochMs = 2_000L),
            ),
        )

        val effectiveBeforeSync = cache.cachedMediaUserStateQueries
            .selectEffectiveUserStates("server-1", "user-1", listOf("media-1"))
            .executeAsOne()
        assertEquals(20_000L, effectiveBeforeSync.playback_position_ms)

        synchronizer.drainOnce()

        val reporter = datasource.reporter("server-1")
        assertEquals(listOf(20_000L), reporter.progresses.map { it.position.inWholeMilliseconds })
        assertEquals(listOf(WatchStatus.Watched), reporter.watchStates.map { it.status })
        assertTrue(store.pendingOperations().isEmpty())
        val confirmed = cache.cachedMediaUserStateQueries
            .selectByMediaIds("server-1", "user-1", listOf("media-1"))
            .executeAsOne()
        assertEquals(20_000L, confirmed.playback_position_ms)
        assertEquals(60_000L, confirmed.playback_duration_ms)
        assertEquals(2_000L, confirmed.last_played_epoch_ms)

        val secondDatabase = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(secondDatabase)
        val secondCache = YanamixCache(secondDatabase)
        val secondStore = PendingOperationStore(secondCache, clock = { 1_000L })
        val secondDatasource = MultiServerDatasource()
        val secondSynchronizer = PendingOperationSynchronizer(
            secondStore, secondDatasource, settings, tokens, ControlledNetworkMonitor(true), backgroundScope,
            clock = { 1_000L }, backoffDelay = { _ -> },
        )
        secondStore.enqueue(
            PendingOperationInput(
                "server-1", "user-1", "media-2", PendingOperationKind.SetProgress,
                progressPayload(positionMs = 10_000L, durationMs = 60_000L, lastPlayedEpochMs = 2_000L),
            ),
        )
        secondStore.enqueue(
            PendingOperationInput(
                "server-1", "user-1", "media-2", PendingOperationKind.SetWatched, WatchStatus.Watched.name,
            ),
        )
        val watchedBeforeSync = secondCache.cachedMediaUserStateQueries
            .selectEffectiveUserStates("server-1", "user-1", listOf("media-2"))
            .executeAsOne()
        assertNull(watchedBeforeSync.playback_position_ms)
        secondSynchronizer.drainOnce()
        val watchedConfirmed = secondCache.cachedMediaUserStateQueries
            .selectByMediaIds("server-1", "user-1", listOf("media-2"))
            .executeAsOne()
        assertNull(watchedConfirmed.playback_position_ms)
        assertEquals(WatchStatus.Watched.name, watchedConfirmed.watched_status)
    }

    @Test
    fun offlineProgressMakesNoRequestAndConvergesWhenNetworkReturns() = runTest {
        val database = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(database)
        val store = PendingOperationStore(YanamixCache(database), clock = { 1_000L })
        val settings = MemorySettingsStore()
        val tokens = MemoryTokenStore()
        seedSessions(settings, tokens, onlyServer1 = true)
        val datasource = MultiServerDatasource()
        val monitor = ControlledNetworkMonitor(online = false)
        val syncScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val synchronizer = PendingOperationSynchronizer(
            store = store,
            datasource = datasource,
            settingsStore = settings,
            tokenStore = tokens,
            networkMonitor = monitor,
            scope = syncScope,
            clock = { 1_000L },
            backoffDelay = { _ -> },
        )
        synchronizer.start()
        store.enqueue(
            PendingOperationInput(
                "server-1", "user-1", "media-offline", PendingOperationKind.SetProgress,
                progressPayload(positionMs = 15_000L, durationMs = 60_000L, lastPlayedEpochMs = 2_000L),
            ),
        )
        testScheduler.advanceUntilIdle()

        assertEquals(0, datasource.reporter("server-1").progresses.size)
        assertEquals(1L, store.countByBucket("server-1", "user-1", "media-offline"))

        monitor.setOnline(true)
        testScheduler.advanceUntilIdle()

        assertEquals(1, datasource.reporter("server-1").progresses.size)
        assertEquals(0L, store.countByBucket("server-1", "user-1", "media-offline"))
        synchronizer.stop()
        syncScope.cancel()
    }

    /**
     * P5p.5a 主判据（ADR-0068 v1.13）：任何一次操作的**落库**异常不得杀死消费协程——
     * 请求已成功、completeX 落库失败时：留 commit_failed 日志（含异常原文）、行保持 InFlight、
     * 下一次唤醒（入队/网络翻转/退避）经 recoverInFlight 重置后重发（HTTP 幂等）。
     * 红：HEAD 无任何 catch ⇒ 工作协程死亡，第二条永不发送。
     */
    @Test
    fun commitFailureAfterSuccessfulRequestKeepsWorkerAliveAndRetriesOnNextWakeup() = runTest {
        val database = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(database)
        val logger = RecordingLogger()
        // 入队留证日志在 store 侧（.5a #4），logger 必须传给 store。
        val store = PendingOperationStore(YanamixCache(database), clock = { 1_000L }, logger = logger)
        val settings = MemorySettingsStore()
        val tokens = MemoryTokenStore()
        seedSessions(settings, tokens, onlyServer1 = true)
        val datasource = MultiServerDatasource()
        val workerFailures = mutableListOf<Throwable>()
        val syncScope = CoroutineScope(
            SupervisorJob() + UnconfinedTestDispatcher(testScheduler) +
                CoroutineExceptionHandler { _, throwable -> workerFailures += throwable },
        )
        val synchronizer = PendingOperationSynchronizer(
            store, datasource, settings, tokens, ControlledNetworkMonitor(online = true), syncScope,
            clock = { 1_000L }, backoffDelay = { _ -> }, logger = logger,
        )
        synchronizer.start()
        // 让第一次 completeFavorite（is_favorite=1 的 userState 写入）落库失败：请求已成功、确认失败。
        database.execute(
            null,
            "CREATE TRIGGER p5p5a_commit_fail BEFORE INSERT ON CachedMediaUserState " +
                "WHEN NEW.is_favorite = 1 BEGIN SELECT RAISE(ABORT, 'fixture commit failure'); END;",
            0, null,
        )
        store.enqueue(PendingOperationInput("server-1", "user-1", "media-commit-fail", PendingOperationKind.SetFavorite, "true"))
        testScheduler.advanceUntilIdle()
        assertEquals(1, datasource.favoriteCalls["server-1"], "失败点在确认落库，请求必须已发出")

        database.execute(null, "DROP TRIGGER p5p5a_commit_fail", 0, null)
        store.enqueue(PendingOperationInput("server-1", "user-1", "media-after-retry", PendingOperationKind.SetFavorite, "true"))
        testScheduler.advanceUntilIdle()

        // (b) 两条都完成：失败条经下次唤醒重发（HTTP 幂等，工单写 2，实际含重发共 3——照实登记）。
        assertEquals(
            3, datasource.favoriteCalls["server-1"],
            "commit 失败不得杀死工作协程：失败条重发一次 + 新条目一次",
        )
        assertTrue(store.pendingOperations().isEmpty(), "两条操作都完成后队列必须排空")
        // (a) commit_failed 日志 + 异常原文（不截断）。
        assertTrue(
            logger.entries.any { entry ->
                entry.tag == "PendingOperationSynchronizer" &&
                    entry.context?.extras?.get("pending_operation.sync.status") == "commit_failed" &&
                    entry.context?.extras?.get("pending_operation.error_detail")?.contains("fixture commit failure") == true
            },
            "commit 失败必须留 commit_failed 日志与异常原文",
        )
        // 入队留证日志（.5a #4）：两条入队各一条 enqueued。
        assertEquals(
            2,
            logger.entries.count { entry ->
                entry.tag == "PendingOperationStore" &&
                    entry.context?.extras?.get("pending_operation.sync.status") == "enqueued"
            },
            "每次入队成功必须留 enqueued 日志（kind/entityId/coalesced 留证）",
        )
        synchronizer.stop()
        syncScope.cancel()
    }

    /** P5p.5a 护栏：同桶第一条 commit 失败 ⇒ 停桶（第二条本轮不发送）；下轮唤醒按 id 顺序补发（ADR-0068 §3 FIFO）。 */
    @Test
    fun commitFailureDoesNotSkipBucketOrderInvariant() = runTest {
        val database = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(database)
        val store = PendingOperationStore(YanamixCache(database), clock = { 1_000L })
        val settings = MemorySettingsStore()
        val tokens = MemoryTokenStore()
        seedSessions(settings, tokens, onlyServer1 = true)
        val events = mutableListOf<String>()
        // 自建替身（不用 MultiServerDatasource：其 playbackReporter 已收窄返回 FakePlaybackReporter，
        // 包装对象非其子类型）；收藏与已看都进同一 events 列表以观察桶内发送顺序。
        val datasource = object : BaseDatasource() {
            override suspend fun setFavorite(
                session: DatasourceAuthSession,
                ref: MediaRef,
                favorite: Boolean,
            ): DatasourceResult<Unit> {
                events += "favorite:${ref.mediaId.value}"
                return DatasourceResult.Success(Unit)
            }

            override fun playbackReporter(session: DatasourceAuthSession) =
                object : me.paxton.yanamix.datasource.api.DatasourcePlaybackReporter {
                    override suspend fun reportStart(report: me.paxton.yanamix.datasource.api.PlaybackStartReport) = DatasourceResult.Success(Unit)
                    override suspend fun reportProgress(report: me.paxton.yanamix.datasource.api.PlaybackProgressReport) = DatasourceResult.Success(Unit)
                    override suspend fun reportStop(report: me.paxton.yanamix.datasource.api.PlaybackStopReport) = DatasourceResult.Success(Unit)
                    override suspend fun reportWatchState(report: me.paxton.yanamix.datasource.api.WatchStateReport): DatasourceResult<Unit> {
                        events += "watched:${report.mediaId.value}"
                        return DatasourceResult.Success(Unit)
                    }
                }
        }
        val workerFailures = mutableListOf<Throwable>()
        val syncScope = CoroutineScope(
            SupervisorJob() + UnconfinedTestDispatcher(testScheduler) +
                CoroutineExceptionHandler { _, throwable -> workerFailures += throwable },
        )
        val synchronizer = PendingOperationSynchronizer(
            store, datasource, settings, tokens, ControlledNetworkMonitor(online = true), syncScope,
            clock = { 1_000L }, backoffDelay = { _ -> },
        )
        synchronizer.start()
        database.execute(
            null,
            "CREATE TRIGGER p5p5a_commit_fail BEFORE INSERT ON CachedMediaUserState " +
                "WHEN NEW.is_favorite = 1 BEGIN SELECT RAISE(ABORT, 'fixture commit failure'); END;",
            0, null,
        )
        // 同桶两条（同 server/user/entity，不同 kind）：SetFavorite(id 小) + SetWatched(id 大)。
        store.enqueue(PendingOperationInput("server-1", "user-1", "media-bucket", PendingOperationKind.SetFavorite, "true"))
        store.enqueue(PendingOperationInput("server-1", "user-1", "media-bucket", PendingOperationKind.SetWatched, WatchStatus.Watched.name))
        testScheduler.advanceUntilIdle()

        // 第一条发送后 commit 失败 ⇒ 停桶：第二条（SetWatched）不得发送。favorite 在本轮
        // 可能被每次唤醒重发（触发器仍失败，事件驱动唤醒每次都重试——设计行为），不钉次数。
        assertTrue(events.isNotEmpty() && events.all { it.startsWith("favorite") }, "停桶后本轮只可能重发 favorite")
        assertTrue(events.none { it.startsWith("watched") }, "commit 失败必须停桶：同桶第二条本轮不得发送")

        database.execute(null, "DROP TRIGGER p5p5a_commit_fail", 0, null)
        // 下轮唤醒：用入队触发（与生产唤醒源一致），按 id 顺序补发——favorite(id=1) 先重发，watched(id=2) 后发。
        store.enqueue(PendingOperationInput("server-1", "user-1", "media-wake", PendingOperationKind.SetFavorite, "true"))
        testScheduler.advanceUntilIdle()

        // 下轮唤醒按 id 顺序补发同桶两条（favorite 先完成，watched 后发——ADR-0068 §3 FIFO），再发新桶。
        val watchedIndex = events.indexOfFirst { it.startsWith("watched") }
        assertTrue(watchedIndex > 0, "watched 必须已发送")
        assertTrue(
            events.subList(0, watchedIndex).any { it == "favorite:media-bucket" },
            "同桶 FIFO：watched 只能在 favorite 完成之后发送",
        )
        assertEquals(1, events.count { it.startsWith("watched") }, "watched 恰好发送一次")
        assertTrue(events.last() == "favorite:media-wake", "新桶最后发送")
        assertTrue(store.pendingOperations().isEmpty())
        synchronizer.stop()
        syncScope.cancel()
    }

    /** P5p.5a 护栏：drain 层异常（网络门读取）⇒ drain_failed 日志，消费循环存活，下次 wakeup 正常排空。 */
    @Test
    fun drainLevelFailureIsLoggedAndLoopContinues() = runTest {
        val database = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(database)
        val store = PendingOperationStore(YanamixCache(database), clock = { 1_000L })
        val settings = MemorySettingsStore()
        val tokens = MemoryTokenStore()
        seedSessions(settings, tokens, onlyServer1 = true)
        val datasource = MultiServerDatasource()
        val logger = RecordingLogger()
        // 直接实现 NetworkMonitor（ControlledNetworkMonitor 非 open）：首次 currentState 读取抛一次。
        val monitor = object : NetworkMonitor {
            var failedOnce = false
            private val flow = MutableStateFlow(NetworkState(isOnline = true))
            override val state: StateFlow<NetworkState> = flow.asStateFlow()
            override val currentState: NetworkState
                get() {
                    if (!failedOnce) {
                        failedOnce = true
                        error("fixture drain failure")
                    }
                    return flow.value
                }
        }
        val workerFailures = mutableListOf<Throwable>()
        val syncScope = CoroutineScope(
            SupervisorJob() + UnconfinedTestDispatcher(testScheduler) +
                CoroutineExceptionHandler { _, throwable -> workerFailures += throwable },
        )
        val synchronizer = PendingOperationSynchronizer(
            store, datasource, settings, tokens, monitor, syncScope,
            clock = { 1_000L }, backoffDelay = { _ -> }, logger = logger,
        )
        synchronizer.start()
        // 启动首发 wakeup 触发第一次 drain：currentState 抛 ⇒ drain_failed 日志，循环存活。
        testScheduler.advanceUntilIdle()

        assertTrue(
            logger.entries.any { entry ->
                entry.tag == "PendingOperationSynchronizer" &&
                    entry.context?.extras?.get("pending_operation.sync.status") == "drain_failed" &&
                    entry.context?.extras?.get("pending_operation.error_detail")?.contains("fixture drain failure") == true
            },
            "drain 层异常必须留 drain_failed 日志且不杀死消费循环",
        )

        store.enqueue(PendingOperationInput("server-1", "user-1", "media-after-drain-fail", PendingOperationKind.SetFavorite, "true"))
        testScheduler.advanceUntilIdle()
        assertEquals(1, datasource.favoriteCalls["server-1"], "下次 wakeup 必须正常排空")
        assertTrue(store.pendingOperations().isEmpty())
        synchronizer.stop()
        syncScope.cancel()
    }

    /**
     * `.3` 主判据：一次队列补发的「开始发送 → 数据源调用 → 发送结果」必须共享同一 traceId。
     *
     * 在此之前整条补发路径没有 trace 作用域，实测一次收藏补发在查看器里裂成 4 个互不相干的顶层条目
     * （入队素行 / 开始发送素行 / 数据源+HTTP 另成一个节点 / 发送结果素行）。三处日志同 trace 后，
     * 它们并入同一个操作节点。
     *
     * fake 数据源不写业务日志，故「数据源调用是否继承 trace」由 [MultiServerDatasource.favoriteTraceIds]
     * 就地观察，而不是断言它的日志。
     */
    @Test
    fun queuedSendSharesOneTraceAcrossStatusLogsAndDatasourceCall() = runTest {
        val database = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(database)
        val store = PendingOperationStore(YanamixCache(database), clock = { 1_000L })
        val settings = MemorySettingsStore()
        val tokens = MemoryTokenStore()
        seedSessions(settings, tokens, onlyServer1 = true)
        val datasource = MultiServerDatasource()
        val logger = RecordingLogger()
        val syncScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val synchronizer = synchronizerWithOptionalLogger(
            store = store,
            datasource = datasource,
            settings = settings,
            tokens = tokens,
            monitor = ControlledNetworkMonitor(online = true),
            scope = syncScope,
            logger = logger,
        )
        store.enqueue(
            PendingOperationInput("server-1", "user-1", "media-trace", PendingOperationKind.SetFavorite, "true"),
        )

        synchronizer.drainOnce()

        val startedTraceId = logger.entries
            .single {
                it.context?.extras?.get(LogContext.EXTRA_PENDING_OPERATION_SYNC_STATUS) ==
                    LogContext.PENDING_OPERATION_STATUS_REQUEST_STARTED
            }
            .traceId
        val finishedTraceId = logger.entries
            .single {
                it.context?.extras?.get(LogContext.EXTRA_PENDING_OPERATION_SYNC_STATUS) ==
                    LogContext.PENDING_OPERATION_STATUS_REQUEST_FINISHED
            }
            .traceId
        val datasourceTraceId = datasource.favoriteTraceIds["server-1"]

        val traceIds = listOf(startedTraceId, datasourceTraceId, finishedTraceId)
        assertTrue(
            traceIds.all { it != null },
            "开始发送 / 数据源调用 / 发送结果三处都必须带 traceId，为 null 时它们在查看器里裂成互不相干的散落条目：$traceIds",
        )
        assertEquals(
            1,
            traceIds.toSet().size,
            "一次补发的三处日志必须共享同一 traceId：$traceIds",
        )
        syncScope.cancel()
    }

    /**
     * `.3` 护栏：trace 的粒度必须是**单次发送**，而不是「一轮排空」。若把 withNewTrace 提到
     * drainReadyBuckets 层（一轮排空共用一个 trace），并发排空的多个桶会并进同一个操作节点，
     * 查看器里糊成一个大节点、桶与桶之间失去边界。
     */
    @Test
    fun concurrentBucketsDoNotShareATrace() = runTest {
        val database = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(database)
        val store = PendingOperationStore(YanamixCache(database), clock = { 1_000L })
        val settings = MemorySettingsStore()
        val tokens = MemoryTokenStore()
        seedSessions(settings, tokens, onlyServer1 = false)
        val datasource = MultiServerDatasource()
        val logger = RecordingLogger()
        val syncScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val synchronizer = synchronizerWithOptionalLogger(
            store = store,
            datasource = datasource,
            settings = settings,
            tokens = tokens,
            monitor = ControlledNetworkMonitor(online = true),
            scope = syncScope,
            logger = logger,
        )
        store.enqueue(
            PendingOperationInput("server-1", "user-1", "media-bucket-a", PendingOperationKind.SetFavorite, "true"),
        )
        store.enqueue(
            PendingOperationInput("server-2", "user-2", "media-bucket-b", PendingOperationKind.SetFavorite, "true"),
        )

        synchronizer.drainOnce()

        val traceIds = listOf(
            datasource.favoriteTraceIds["server-1"],
            datasource.favoriteTraceIds["server-2"],
        )
        assertTrue(traceIds.all { it != null }, "两个桶的发送都必须带 traceId：$traceIds")
        assertNotEquals(traceIds[0], traceIds[1], "两个桶的发送必须各自持有独立 trace：$traceIds")
        syncScope.cancel()
    }

    /**
     * `.3` 反向护栏（守 ADR-0048 决策 27d）：离线跳过只产生这一条日志、不发起任何请求，包 trace 只会
     * 生成一个仅含单条子项的可展开操作节点——散日志素行本就是「一条独立日志」的正确形态。
     * 同理不得标记来源为后台同步：它不是一次发送。
     */
    @Test
    fun offlineSkipStaysAStandaloneEntry() = runTest {
        val database = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(database)
        val store = PendingOperationStore(YanamixCache(database), clock = { 1_000L })
        val settings = MemorySettingsStore()
        val tokens = MemoryTokenStore()
        seedSessions(settings, tokens, onlyServer1 = true)
        val datasource = MultiServerDatasource()
        val logger = RecordingLogger()
        val syncScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val synchronizer = synchronizerWithOptionalLogger(
            store = store,
            datasource = datasource,
            settings = settings,
            tokens = tokens,
            monitor = ControlledNetworkMonitor(online = false),
            scope = syncScope,
            logger = logger,
        )
        store.enqueue(
            PendingOperationInput("server-1", "user-1", "media-offline", PendingOperationKind.SetFavorite, "true"),
        )

        synchronizer.drainOnce()

        val offlineEntry = logger.entries.single {
            it.context?.extras?.get(LogContext.EXTRA_PENDING_OPERATION_SYNC_STATUS) ==
                LogContext.PENDING_OPERATION_STATUS_SKIPPED_OFFLINE
        }
        assertNull(offlineEntry.traceId, "离线跳过不发起请求，必须保持素行，不得被包进 trace")
        assertNull(offlineEntry.pageScope, "离线跳过不是一次发送，不得标为后台同步来源")
        assertEquals(0, datasource.favoriteCalls["server-1"] ?: 0, "离线态不得发起请求")
        syncScope.cancel()
    }

    /**
     * `.3`：发送路径的日志必须标注来源为「后台同步」（[LogEntry.PAGE_SCOPE_SYNC]）。否则它在查看器里
     * 与「从收藏页发起」显示完全一样（都退回业务域标签），用户无从区分「我刚点的」与「它自己在跑」。
     */
    @Test
    fun queuedSendCarriesSyncOrigin() = runTest {
        val database = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(database)
        val store = PendingOperationStore(YanamixCache(database), clock = { 1_000L })
        val settings = MemorySettingsStore()
        val tokens = MemoryTokenStore()
        seedSessions(settings, tokens, onlyServer1 = true)
        val datasource = MultiServerDatasource()
        val logger = RecordingLogger()
        val syncScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val synchronizer = synchronizerWithOptionalLogger(
            store = store,
            datasource = datasource,
            settings = settings,
            tokens = tokens,
            monitor = ControlledNetworkMonitor(online = true),
            scope = syncScope,
            logger = logger,
        )
        store.enqueue(
            PendingOperationInput("server-1", "user-1", "media-origin", PendingOperationKind.SetFavorite, "true"),
        )

        synchronizer.drainOnce()

        val statusEntries = logger.entries.filter {
            it.context?.extras?.get(LogContext.EXTRA_PENDING_OPERATION_SYNC_STATUS) in setOf(
                LogContext.PENDING_OPERATION_STATUS_REQUEST_STARTED,
                LogContext.PENDING_OPERATION_STATUS_REQUEST_FINISHED,
            )
        }
        assertEquals(2, statusEntries.size, "一次补发应有开始发送与发送结果两条状态日志")
        assertTrue(
            statusEntries.all { it.pageScope == LogEntry.PAGE_SCOPE_SYNC },
            "两条状态日志的来源都必须是后台同步：${statusEntries.map { it.pageScope }}",
        )
        syncScope.cancel()
    }

    @Test
    fun cancellingLastBlockedPendingRowClearsBlockedScopeWhileKeepingOtherBlockedServers() = runTest {
        val database = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(database)
        val store = PendingOperationStore(YanamixCache(database), clock = { 1_000L })
        val settings = MemorySettingsStore()
        val tokens = MemoryTokenStore()
        seedSessions(settings, tokens)
        val datasource = MultiServerDatasource().apply {
            favoriteFailures["server-1"] = DatasourceError.InvalidSession("expired-1")
            favoriteFailures["server-2"] = DatasourceError.InvalidSession("expired-2")
        }
        val syncScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val synchronizer = PendingOperationSynchronizer(
            store = store,
            datasource = datasource,
            settingsStore = settings,
            tokenStore = tokens,
            networkMonitor = ControlledNetworkMonitor(online = true),
            scope = syncScope,
            clock = { 1_000L },
            backoffDelay = { _ -> },
        )
        synchronizer.start()

        val firstServer1Op = store.enqueue(
            PendingOperationInput("server-1", "user-1", "media-1", PendingOperationKind.SetFavorite, "true"),
        )
        val secondServer1Op = store.enqueue(
            PendingOperationInput("server-1", "user-1", "media-2", PendingOperationKind.SetFavorite, "true"),
        )
        store.enqueue(
            PendingOperationInput("server-2", "user-2", "media-3", PendingOperationKind.SetFavorite, "true"),
        )
        testScheduler.advanceUntilIdle()
        assertEquals(setOf("server-1", "server-2"), synchronizer.blockedServers.value)

        // Cancelling only one of two blocked rows on server-1 must keep server-1 blocked.
        assertTrue(store.cancelPending(firstServer1Op.id))
        testScheduler.advanceUntilIdle()
        assertEquals(setOf("server-1", "server-2"), synchronizer.blockedServers.value)

        // Cancelling the last remaining Pending row on server-1 prunes its BlockedScope while leaving server-2 blocked.
        assertTrue(store.cancelPending(secondServer1Op.id))
        testScheduler.advanceUntilIdle()
        assertFalse(synchronizer.isBlocked(ServerId("server-1")))
        assertEquals(setOf("server-2"), synchronizer.blockedServers.value)

        // Verify blockedScopes itself was pruned: a new operation for (server-1, user-1) drains without onSessionUpdated.
        datasource.favoriteFailures["server-1"] = null
        val callsBeforeNewEnqueue = datasource.favoriteCalls["server-1"] ?: 0
        store.enqueue(
            PendingOperationInput("server-1", "user-1", "media-4", PendingOperationKind.SetFavorite, "true"),
        )
        testScheduler.advanceUntilIdle()
        assertEquals(callsBeforeNewEnqueue + 1, datasource.favoriteCalls["server-1"])
        assertTrue(store.pendingOperations().none { it.serverId == "server-1" })
        assertEquals(setOf("server-2"), synchronizer.blockedServers.value)

        synchronizer.stop()
        syncScope.cancel()
    }

    @Test
    fun clearQueueClearsBlockedServersForClearedScopeOnly() = runTest {
        val database = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(database)
        val store = PendingOperationStore(YanamixCache(database), clock = { 1_000L })
        val settings = MemorySettingsStore()
        val tokens = MemoryTokenStore()
        seedSessions(settings, tokens)
        val datasource = MultiServerDatasource().apply {
            favoriteFailures["server-1"] = DatasourceError.InvalidSession("expired-1")
            favoriteFailures["server-2"] = DatasourceError.InvalidSession("expired-2")
        }
        val syncScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val synchronizer = PendingOperationSynchronizer(
            store = store,
            datasource = datasource,
            settingsStore = settings,
            tokenStore = tokens,
            networkMonitor = ControlledNetworkMonitor(online = true),
            scope = syncScope,
            clock = { 1_000L },
            backoffDelay = { _ -> },
        )
        synchronizer.start()

        store.enqueue(PendingOperationInput("server-1", "user-1", "media-1", PendingOperationKind.SetFavorite, "true"))
        store.enqueue(PendingOperationInput("server-2", "user-2", "media-2", PendingOperationKind.SetFavorite, "true"))
        testScheduler.advanceUntilIdle()
        assertEquals(setOf("server-1", "server-2"), synchronizer.blockedServers.value)

        assertEquals(1, store.clearQueue(serverId = "server-1"))
        testScheduler.advanceUntilIdle()
        assertEquals(setOf("server-2"), synchronizer.blockedServers.value)

        assertEquals(1, store.clearQueue())
        testScheduler.advanceUntilIdle()
        assertEquals(emptySet(), synchronizer.blockedServers.value)

        // Verify blockedScopes was pruned for server-2 as well.
        datasource.favoriteFailures["server-2"] = null
        val callsBeforeNewEnqueue = datasource.favoriteCalls["server-2"] ?: 0
        store.enqueue(PendingOperationInput("server-2", "user-2", "media-3", PendingOperationKind.SetFavorite, "true"))
        testScheduler.advanceUntilIdle()
        assertEquals(callsBeforeNewEnqueue + 1, datasource.favoriteCalls["server-2"])
        assertTrue(store.pendingOperations().isEmpty())

        synchronizer.stop()
        syncScope.cancel()
    }

    @Test
    fun cancellingLoggedInUserBlockedRowUnblocksServerWhileKeepingOtherUserScopeBlocked() = runTest {
        val database = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(database)
        val store = PendingOperationStore(YanamixCache(database), clock = { 1_000L })
        val settings = MemorySettingsStore()
        val tokens = MemoryTokenStore()
        seedSessions(settings, tokens, onlyServer1 = true)
        val datasource = MultiServerDatasource().apply {
            favoriteFailures["server-1"] = DatasourceError.InvalidSession("expired")
        }
        val syncScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val synchronizer = PendingOperationSynchronizer(
            store = store,
            datasource = datasource,
            settingsStore = settings,
            tokenStore = tokens,
            networkMonitor = ControlledNetworkMonitor(online = true),
            scope = syncScope,
            clock = { 1_000L },
            backoffDelay = { _ -> },
        )
        synchronizer.start()

        val loggedInOp = store.enqueue(
            PendingOperationInput("server-1", "user-1", "media-user-1", PendingOperationKind.SetFavorite, "true"),
        )
        store.enqueue(
            PendingOperationInput("server-1", "user-2", "media-user-2", PendingOperationKind.SetFavorite, "true"),
        )
        testScheduler.advanceUntilIdle()
        assertEquals(setOf("server-1"), synchronizer.blockedServers.value)

        // Cancelling user-1's row prunes (server-1, user-1); user-2's residual scope stays blocked without blocking user-1.
        assertTrue(store.cancelPending(loggedInOp.id))
        testScheduler.advanceUntilIdle()
        assertFalse(synchronizer.isBlocked(ServerId("server-1")))
        assertEquals(listOf("user-2"), store.pendingOperations().map { it.userId })

        // Logging out user-1 makes the remaining blocked scope (user-2) visible on server-1 again.
        settings.writeString(
            "emby.servers",
            "{\"servers\":[{\"id\":\"server-1\",\"name\":\"server-1\",\"type\":\"Emby\",\"baseUrl\":\"https://one.example.test\"}]}",
        )
        tokens.write(RealServerRepository.tokenKey(ServerId("server-1")), null)
        synchronizer.drainOnce()
        assertTrue(synchronizer.isBlocked(ServerId("server-1")))

        synchronizer.stop()
        syncScope.cancel()
    }

    private suspend fun seedSessions(
        settings: MemorySettingsStore,
        tokens: MemoryTokenStore,
        onlyServer1: Boolean = false,
    ) {
        val server1 = "{\"id\":\"server-1\",\"name\":\"server-1\",\"type\":\"Emby\",\"baseUrl\":\"https://one.example.test\",\"session\":{\"sessionId\":\"session-server-1\",\"userId\":\"user-1\",\"userName\":\"Demo\"}}"
        val server2 = "{\"id\":\"server-2\",\"name\":\"server-2\",\"type\":\"Emby\",\"baseUrl\":\"https://two.example.test\",\"session\":{\"sessionId\":\"session-server-2\",\"userId\":\"user-2\",\"userName\":\"Demo\"}}"
        settings.writeString("emby.servers", "{\"servers\":[${if (onlyServer1) server1 else "$server1,$server2"}]}")
        tokens.write(RealServerRepository.tokenKey(ServerId("server-1")), "token-server-1")
        if (!onlyServer1) tokens.write(RealServerRepository.tokenKey(ServerId("server-2")), "token-server-2")
    }

    private fun progressPayload(positionMs: Long, durationMs: Long?, lastPlayedEpochMs: Long): String =
        Json.encodeToString(PendingProgressPayload(positionMs, durationMs, lastPlayedEpochMs))

    /**
     * The red baseline has no logger constructor parameter. Reflection keeps this exact test source
     * executable on both sides: red constructs the old public interface, green supplies the newly
     * added optional logger. Assertions still exercise only the public drain behavior.
     */
    private fun synchronizerWithOptionalLogger(
        store: PendingOperationStore,
        datasource: MediaDatasource,
        settings: SettingsStore,
        tokens: TokenStore,
        monitor: NetworkMonitor,
        scope: CoroutineScope,
        logger: AppLogger,
    ): PendingOperationSynchronizer {
        val clock: () -> Long = { 1_000L }
        val backoffDelay: suspend (kotlin.time.Duration) -> Unit = { _ -> }
        val baseArguments = arrayOf<Any?>(
            store,
            datasource,
            settings,
            tokens,
            monitor,
            scope,
            clock,
            backoffDelay,
        )
        val constructor = PendingOperationSynchronizer::class.java.declaredConstructors.single {
            it.parameterCount == baseArguments.size || it.parameterCount == baseArguments.size + 1
        }
        constructor.isAccessible = true
        val arguments = if (constructor.parameterCount == baseArguments.size) {
            baseArguments
        } else {
            baseArguments + logger
        }
        return constructor.newInstance(*arguments) as PendingOperationSynchronizer
    }

    private class RecordingLogger : AppLogger {
        val entries = mutableListOf<Entry>()

        override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?, context: LogContext?) {
            // traceId / pageScope **不在** `AppLogger.log()` 签名里——生产链路由 StorageBackedLogger 在
            // log() 同步段调 currentTraceId() / currentPageScope() 捕获并写入 LogEntry。替身必须自己捕获，
            // 否则「这条日志是否带 trace / 来源」这个契约对测试完全不可见（正是本单要修的缺陷所在）。
            entries += Entry(level, tag, message, cause, context, currentTraceId(), currentPageScope())
        }

        data class Entry(
            val level: LogLevel,
            val tag: String,
            val message: String,
            val cause: Throwable?,
            val context: LogContext?,
            val traceId: String?,
            val pageScope: String?,
        )
    }

    private open class MultiServerDatasource : BaseDatasource() {
        val favoriteFailures = mutableMapOf<String, DatasourceError?>()
        val favoriteCalls = mutableMapOf<String, Int>()

        /**
         * 每次 `setFavorite` 调用时协程上下文的 traceId。fake 数据源不写业务日志，故「数据源调用是否
         * 继承发送协程的 trace」只能在此就地观察（范式见 CachingMediaRepositoryTest 的
         * `lastLibrariesTraceId = currentTraceId()`）。
         */
        val favoriteTraceIds = mutableMapOf<String, String?>()
        private val reporters = mutableMapOf<String, FakePlaybackReporter>()

        fun reporter(serverId: String): FakePlaybackReporter = reporters.getOrPut(serverId) { FakePlaybackReporter() }

        override suspend fun setFavorite(
            session: DatasourceAuthSession,
            ref: MediaRef,
            favorite: Boolean,
        ): DatasourceResult<Unit> {
            favoriteCalls[session.serverId.value] = (favoriteCalls[session.serverId.value] ?: 0) + 1
            favoriteTraceIds[session.serverId.value] = currentTraceId()
            return favoriteFailures[session.serverId.value]?.let { DatasourceResult.Failure(it) }
                ?: DatasourceResult.Success(Unit)
        }

        override fun playbackReporter(session: DatasourceAuthSession) = reporter(session.serverId.value)
    }

    private open class BaseDatasource : MediaDatasource {
        override val identity = DatasourceIdentity(DatasourceId("test"), DatasourceKind.MediaServer, "Test")
        override val capabilities = DatasourceCapabilities()

        protected fun <T> unsupported(): DatasourceResult<T> =
            DatasourceResult.Failure(DatasourceError.Unsupported("not used"))

        override suspend fun testConnection(request: DatasourceConnectionRequest) = unsupported<Unit>()
        override suspend fun authenticate(request: DatasourceAuthRequest) = unsupported<DatasourceAuthSession>()
        override suspend fun restoreSession(session: DatasourceAuthSession) = DatasourceResult.Success(session)
        override suspend fun logout(session: DatasourceAuthSession) = DatasourceResult.Success(Unit)
        override suspend fun libraries(session: DatasourceAuthSession, query: LibraryQuery) = unsupported<List<LibrarySummary>>()
        override suspend fun latest(session: DatasourceAuthSession, query: MediaQuery) = unsupported<PagedResult<MediaItem>>()
        override suspend fun browse(session: DatasourceAuthSession, query: MediaQuery) = unsupported<PagedResult<MediaItem>>()
        override suspend fun genres(session: DatasourceAuthSession, query: GenreQuery) = unsupported<List<Genre>>()
        override suspend fun search(session: DatasourceAuthSession, query: SearchQuery) = unsupported<PagedResult<MediaItem>>()
        override suspend fun details(session: DatasourceAuthSession, ref: MediaRef) = unsupported<MediaDetail>()
        override suspend fun personDetails(session: DatasourceAuthSession, ref: PersonRef) = unsupported<me.paxton.yanamix.domain.media.PersonDetail>()
        override suspend fun setFavorite(session: DatasourceAuthSession, ref: MediaRef, favorite: Boolean) = unsupported<Unit>()
        override suspend fun playback(session: DatasourceAuthSession, request: DatasourcePlaybackRequest) = unsupported<DatasourcePlayback>()
        override fun playbackReporter(session: DatasourceAuthSession): me.paxton.yanamix.datasource.api.DatasourcePlaybackReporter? = null
    }

    private class ControlledNetworkMonitor(online: Boolean) : NetworkMonitor {
        private val mutableState = MutableStateFlow(NetworkState(isOnline = online))
        override val state: StateFlow<NetworkState> = mutableState.asStateFlow()

        fun setOnline(online: Boolean) {
            mutableState.value = NetworkState(isOnline = online)
        }
    }

    private class MemoryTokenStore : TokenStore {
        private val values = mutableMapOf<String, String>()
        override suspend fun read(key: String): String? = values[key]
        override suspend fun write(key: String, value: String?) {
            if (value == null) values.remove(key) else values[key] = value
        }
    }

    private class MemorySettingsStore : SettingsStore {
        private val values = mutableMapOf<String, String>()
        override suspend fun readString(key: String): String? = values[key]
        override suspend fun writeString(key: String, value: String?) {
            if (value == null) values.remove(key) else values[key] = value
        }
        override suspend fun readBoolean(key: String): Boolean? = null
        override suspend fun writeBoolean(key: String, value: Boolean?) = Unit
    }

    /** 武装后，下一次读取 `emby.servers` 在返回前挂起，直到 [release]；读到的是放行那一刻的值。 */
    private class GatedSettingsStore : SettingsStore {
        val delegate = MemorySettingsStore()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        private var armed = false

        fun armServersGate() {
            armed = true
        }

        override suspend fun readString(key: String): String? {
            if (armed && key == "emby.servers") {
                armed = false
                entered.complete(Unit)
                release.await()
            }
            return delegate.readString(key)
        }
        override suspend fun writeString(key: String, value: String?) = delegate.writeString(key, value)
        override suspend fun readBoolean(key: String): Boolean? = delegate.readBoolean(key)
        override suspend fun writeBoolean(key: String, value: Boolean?) = delegate.writeBoolean(key, value)
    }
}
