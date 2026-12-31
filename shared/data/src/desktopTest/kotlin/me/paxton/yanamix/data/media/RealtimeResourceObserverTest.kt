package me.paxton.yanamix.data.media

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.data.cache.CacheRead
import me.paxton.yanamix.data.cache.SqlCacheLifecycle
import me.paxton.yanamix.data.cache.YanamixCache
import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.datasource.api.DatasourceAuthState
import me.paxton.yanamix.datasource.api.DatasourceUser
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.media.CachePolicy
import me.paxton.yanamix.domain.repository.CachedContentKind
import me.paxton.yanamix.domain.repository.Resource

class RealtimeResourceObserverTest {
    private val serverId = ServerId("server-1")
    private val userId = UserId("user-1")

    private fun testSession(): DatasourceAuthSession = DatasourceAuthSession(
        sessionId = "session-user-1",
        serverId = serverId,
        serverUrl = "https://example.test",
        user = DatasourceUser(userId, "User"),
        authState = DatasourceAuthState.Authenticated,
        accessToken = "token-1",
    )

    private fun newObserver(
        scope: kotlinx.coroutines.CoroutineScope,
        clock: () -> Long,
        cacheMaxAgeMs: Long = 10_000L,
        readSession: suspend (ServerId) -> DatasourceAuthSession? = { testSession() },
    ): RealtimeResourceObserver {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(driver)
        val lifecycle = SqlCacheLifecycle(YanamixCache(driver))
        val commits = MediaCacheCommitPipeline(
            sqlCacheLifecycle = lifecycle,
            inFlightCoordinator = CacheInFlightCoordinator(),
            monotonicClock = clock,
            logger = null,
            readSession = readSession,
        )
        return RealtimeResourceObserver(
            sqlCacheLifecycle = lifecycle,
            commits = commits,
            refreshLogger = MediaRefreshLogger(logger = null, readSession = readSession),
            refreshScope = scope,
            clock = clock,
            cacheMaxAgeMs = cacheMaxAgeMs,
            storageContext = EmptyCoroutineContext,
            logger = null,
            readSession = readSession,
        )
    }

    @Test
    fun isStaleRespectsMaxAgeBoundaryAndZeroMaxAge() = runTest {
        var now = 10_000L
        val observer = newObserver(backgroundScope, clock = { now }, cacheMaxAgeMs = 5_000L)

        assertFalse(observer.isStale(lastLoadedAtEpochMs = 6_000L))
        assertTrue(observer.isStale(lastLoadedAtEpochMs = 5_000L))
        assertTrue(observer.isStale(lastLoadedAtEpochMs = 10_000L, maxAgeMs = 0L))
    }

    @Test
    fun cachedLoadHandlesFreshHitStaleRevalidateForceRefreshAndCacheOnlyMiss() = runTest {
        var now = 20_000L
        var refreshCalls = 0
        val backgroundDone = CompletableDeferred<Unit>()
        val observer = newObserver(backgroundScope, clock = { now }, cacheMaxAgeMs = 10_000L)

        // Fresh hit: returns cached value without calling refresh.
        val fresh = assertIs<DomainResult.Success<String>>(
            observer.cachedLoad(
                operation = "op",
                kind = CachedContentKind.Browse,
                serverId = serverId,
                cachePolicy = CachePolicy.Default,
                cacheKey = { "k1" },
                readCached = { _, _ -> CacheRead.Hit("cached-fresh", lastLoadedAtEpochMs = 15_000L) },
                refresh = {
                    refreshCalls += 1
                    DomainResult.Success("remote")
                },
            ),
        )
        assertEquals("cached-fresh", fresh.value)
        assertEquals(0, refreshCalls)

        // Stale hit: returns stale value immediately and launches background refresh.
        val stale = assertIs<DomainResult.Success<String>>(
            observer.cachedLoad(
                operation = "op",
                kind = CachedContentKind.Browse,
                serverId = serverId,
                cachePolicy = CachePolicy.Default,
                cacheKey = { "k2" },
                readCached = { _, _ -> CacheRead.Hit("cached-stale", lastLoadedAtEpochMs = 5_000L) },
                refresh = {
                    refreshCalls += 1
                    backgroundDone.complete(Unit)
                    DomainResult.Success("remote-revalidated")
                },
            ),
        )
        assertEquals("cached-stale", stale.value)
        backgroundDone.await()
        assertEquals(1, refreshCalls)

        // ForceRefresh: bypasses cache and calls refresh synchronously.
        val forced = assertIs<DomainResult.Success<String>>(
            observer.cachedLoad(
                operation = "op",
                kind = CachedContentKind.Browse,
                serverId = serverId,
                cachePolicy = CachePolicy.ForceRefresh,
                cacheKey = { "k1" },
                readCached = { _, _ -> CacheRead.Hit("cached-fresh", lastLoadedAtEpochMs = 19_000L) },
                refresh = {
                    refreshCalls += 1
                    DomainResult.Success("forced-remote")
                },
            ),
        )
        assertEquals("forced-remote", forced.value)
        assertEquals(2, refreshCalls)

        // CacheOnly miss returns NotFound without calling refresh.
        val cacheOnlyMiss = assertIs<DomainResult.Failure>(
            observer.cachedLoad(
                operation = "op",
                kind = CachedContentKind.Browse,
                serverId = serverId,
                cachePolicy = CachePolicy.CacheOnly,
                cacheKey = { "k3" },
                readCached = { _, _ -> CacheRead.Miss },
                refresh = {
                    refreshCalls += 1
                    DomainResult.Success("should-not-call")
                },
            ),
        )
        assertIs<DomainError.NotFound>(cacheOnlyMiss.error)
        assertEquals(2, refreshCalls)
    }

    @Test
    fun observeRealtimeResourceEmitsCachedValueWhileRevalidatingThenRefreshedValue() = runTest {
        val observer = newObserver(backgroundScope, clock = { 2_000L })
        val cachedFlow = MutableStateFlow<CacheRead<String>>(CacheRead.Hit("cached-v1", lastLoadedAtEpochMs = 1_000L))
        val gate = CompletableDeferred<RealtimeRefresh<String>>()

        val emissions = mutableListOf<Resource<String>>()
        val collector = launch {
            observer.observeRealtimeResource(
                serverId = serverId,
                observeCached = { cachedFlow },
                readCached = { cachedFlow.value },
                refresh = { _, _ ->
                    val refreshed = gate.await()
                    if (refreshed.result is DomainResult.Success && refreshed.committedAtEpochMs != null) {
                        cachedFlow.value = CacheRead.Hit(refreshed.result.value, refreshed.committedAtEpochMs)
                    }
                    refreshed
                },
            ).take(2).toList(emissions)
        }
        runCurrent()

        assertEquals(1, emissions.size)
        assertEquals("cached-v1", emissions[0].value)
        assertEquals(Resource.Origin.Cache, emissions[0].origin)
        assertTrue(emissions[0].isRevalidating)

        gate.complete(RealtimeRefresh(DomainResult.Success("network-v2"), committedAtEpochMs = 2_000L))
        collector.join()

        assertEquals(2, emissions.size)
        assertEquals("network-v2", emissions[1].value)
        assertEquals(Resource.Origin.Server, emissions[1].origin)
        assertFalse(emissions[1].isRevalidating)
        assertNull(emissions[1].lastFailure)
    }

    @Test
    fun observeRealtimeResourceEmitsUnauthorizedWhenSessionMissing() = runTest {
        val observer = newObserver(backgroundScope, clock = { 1_000L }, readSession = { null })
        val first = observer.observeRealtimeResource<String>(
            serverId = serverId,
            observeCached = { MutableStateFlow(CacheRead.Miss) },
            readCached = { CacheRead.Miss },
            refresh = { _, _ -> RealtimeRefresh(DomainResult.Success("unused")) },
        ).first()

        assertNull(first.value)
        assertEquals(Resource.Origin.None, first.origin)
        assertFalse(first.isRevalidating)
        assertIs<DomainError.Unauthorized>(first.lastFailure)
    }
}
