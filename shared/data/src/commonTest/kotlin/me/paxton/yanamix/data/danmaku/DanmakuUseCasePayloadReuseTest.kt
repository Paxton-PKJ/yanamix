package me.paxton.yanamix.data.danmaku

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import me.paxton.yanamix.danmaku.api.Danmaku
import me.paxton.yanamix.danmaku.api.DanmakuConfig
import me.paxton.yanamix.danmaku.api.DanmakuLocation
import me.paxton.yanamix.danmaku.api.DanmakuMatch
import me.paxton.yanamix.danmaku.api.DanmakuProvider
import me.paxton.yanamix.danmaku.api.DanmakuProviderCapabilities
import me.paxton.yanamix.danmaku.api.DanmakuProviderErrorCode
import me.paxton.yanamix.danmaku.api.DanmakuProviderResult
import me.paxton.yanamix.danmaku.api.DanmakuSearchQuery
import me.paxton.yanamix.danmaku.testing.FakeDanmakuProvider
import me.paxton.yanamix.danmaku.testing.danmakuFixture
import me.paxton.yanamix.danmaku.testing.rollingDanmakuList
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogLevel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class DanmakuUseCasePayloadReuseTest {

    private fun defaultSource(providerId: String, name: String = providerId) = DanmakuSourceEntry(
        providerId = providerId,
        name = name,
        enabled = true,
    )

    @Test
    fun countThenManualFetch_reusesCachedRawPayloadWithoutExtraProviderFetch() = runTest {
        val provider = FakeDanmakuProvider(id = "dandanplay")
        val rawPayload = listOf(
            danmakuFixture(id = "d1", text = "top", location = DanmakuLocation.TOP, playTimeMs = 1_000),
            danmakuFixture(id = "d2", text = "roll", location = DanmakuLocation.ROLLING, playTimeMs = 2_000),
            danmakuFixture(id = "d3", text = "bottom", location = DanmakuLocation.BOTTOM, playTimeMs = 3_000),
        )
        provider.givenFetchResults("ep-100", rawPayload)

        val operations = mutableListOf<String?>()
        val logger = object : AppLogger {
            override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?, context: LogContext?) {
                operations += context?.operation
            }
        }
        val useCase = RealDanmakuUseCase(
            providers = listOf(provider),
            settingsRepository = FakeDanmakuSettingsRepository(
                initialSources = listOf(defaultSource("dandanplay", "弹弹play")),
            ),
            logger = logger,
        )

        val countResult = useCase.countDanmaku("dandanplay", "ep-100")
        assertIs<DomainResult.Success<Int>>(countResult)
        assertEquals(3, countResult.value)
        assertEquals(listOf("ep-100"), provider.fetchCalls)

        val manualResult = useCase.manualFetch("dandanplay", "ep-100")
        assertIs<DomainResult.Success<DanmakuResolveOutcome>>(manualResult)
        assertEquals(3, manualResult.value.danmaku.size)
        assertEquals("弹弹play", manualResult.value.sourceName)
        assertEquals(1, provider.fetchCalls.size, "manualFetch after countDanmaku must execute zero extra provider.fetch calls")
        assertTrue("查询弹幕数量" in operations)
        assertTrue("加载弹幕" in operations)
    }

    @Test
    fun concurrentCountAndManualFetch_coalesceIntoSingleProviderFetch() = runTest {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var fetchInvocations = 0
        val payload = rollingDanmakuList(count = 7)
        val provider = gatedProvider(
            id = "dandanplay",
            onFetch = {
                fetchInvocations += 1
                started.complete(Unit)
                release.await()
                DanmakuProviderResult.Success(payload)
            },
        )
        val useCase = RealDanmakuUseCase(
            providers = listOf(provider),
            settingsRepository = FakeDanmakuSettingsRepository(
                initialSources = listOf(defaultSource("dandanplay", "弹弹play")),
            ),
        )

        val countDeferred = async { useCase.countDanmaku("dandanplay", "ep-coalesce") }
        runCurrent()
        started.await()

        val manualDeferred = async { useCase.manualFetch("dandanplay", "ep-coalesce") }
        runCurrent()

        assertEquals(1, fetchInvocations, "concurrent countDanmaku and manualFetch must share one provider.fetch")

        release.complete(Unit)
        val countResult = countDeferred.await()
        val manualResult = manualDeferred.await()

        assertIs<DomainResult.Success<Int>>(countResult)
        assertEquals(7, countResult.value)
        assertIs<DomainResult.Success<DanmakuResolveOutcome>>(manualResult)
        assertEquals(7, manualResult.value.danmaku.size)
        assertEquals(1, fetchInvocations)
    }

    @Test
    fun cancellingCountDanmaku_doesNotCorruptOrStallConcurrentManualFetch() = runTest {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var fetchInvocations = 0
        var underlyingCancelled = false
        val payload = rollingDanmakuList(count = 5)
        val provider = gatedProvider(
            id = "dandanplay",
            onFetch = {
                fetchInvocations += 1
                started.complete(Unit)
                try {
                    release.await()
                } catch (e: CancellationException) {
                    underlyingCancelled = true
                    throw e
                }
                DanmakuProviderResult.Success(payload)
            },
        )
        val useCase = RealDanmakuUseCase(
            providers = listOf(provider),
            settingsRepository = FakeDanmakuSettingsRepository(
                initialSources = listOf(defaultSource("dandanplay")),
            ),
        )

        var countCancelled = false
        val countJob = launch {
            try {
                useCase.countDanmaku("dandanplay", "ep-shared")
            } catch (e: CancellationException) {
                countCancelled = true
                throw e
            }
        }
        runCurrent()
        started.await()

        val manualDeferred = async { useCase.manualFetch("dandanplay", "ep-shared") }
        runCurrent()

        // Cancel countDanmaku while manualFetch is awaiting the same episode.
        countJob.cancel()
        runCurrent()

        assertTrue(countCancelled, "countDanmaku caller must observe CancellationException")
        assertTrue(!underlyingCancelled, "underlying provider.fetch must stay alive for concurrent manualFetch")

        release.complete(Unit)
        val manualResult = manualDeferred.await()
        assertIs<DomainResult.Success<DanmakuResolveOutcome>>(manualResult)
        assertEquals(5, manualResult.value.danmaku.size)
        assertEquals(1, fetchInvocations)
    }

    @Test
    fun cancellingSoleCountDanmaku_cancelsUnderlyingProviderFetch() = runTest {
        val started = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        val releaseSecond = CompletableDeferred<Unit>()
        var fetchInvocations = 0
        val provider = gatedProvider(
            id = "dandanplay",
            onFetch = {
                val attempt = ++fetchInvocations
                if (attempt == 1) {
                    started.complete(Unit)
                    try {
                        CompletableDeferred<Unit>().await()
                    } catch (e: CancellationException) {
                        cancelled.complete(Unit)
                        throw e
                    }
                    DanmakuProviderResult.Success(emptyList())
                } else {
                    releaseSecond.await()
                    DanmakuProviderResult.Success(rollingDanmakuList(count = 4))
                }
            },
        )
        val useCase = RealDanmakuUseCase(
            providers = listOf(provider),
            settingsRepository = FakeDanmakuSettingsRepository(
                initialSources = listOf(defaultSource("dandanplay")),
            ),
        )

        val countJob = launch {
            useCase.countDanmaku("dandanplay", "ep-cancel-sole")
        }
        runCurrent()
        started.await()

        countJob.cancel()
        runCurrent()
        cancelled.await()

        val secondDeferred = async { useCase.countDanmaku("dandanplay", "ep-cancel-sole") }
        runCurrent()
        releaseSecond.complete(Unit)
        val secondResult = secondDeferred.await()
        assertIs<DomainResult.Success<Int>>(secondResult)
        assertEquals(4, secondResult.value)
        assertEquals(2, fetchInvocations)
    }

    @Test
    fun configChangeBetweenCountAndManualFetch_appliesUpdatedFiltersWithoutRefetch() = runTest {
        val provider = FakeDanmakuProvider(id = "dandanplay")
        provider.givenFetchResults(
            "ep-filter",
            listOf(
                danmakuFixture(id = "top-1", text = "Top comment", location = DanmakuLocation.TOP, playTimeMs = 1_000),
                danmakuFixture(id = "dup-1", text = "Same", location = DanmakuLocation.ROLLING, playTimeMs = 2_100),
                danmakuFixture(id = "dup-2", text = "Same", location = DanmakuLocation.ROLLING, playTimeMs = 2_500),
                danmakuFixture(id = "unique-1", text = "Unique", location = DanmakuLocation.ROLLING, playTimeMs = 5_000),
            ),
        )
        val settingsRepo = FakeDanmakuSettingsRepository(
            initialSources = listOf(defaultSource("dandanplay")),
            initialConfig = DanmakuConfig(allowTop = true, mergeDuplicates = false),
        )
        val useCase = RealDanmakuUseCase(
            providers = listOf(provider),
            settingsRepository = settingsRepo,
        )

        val countResult = useCase.countDanmaku("dandanplay", "ep-filter")
        assertIs<DomainResult.Success<Int>>(countResult)
        assertEquals(4, countResult.value)
        assertEquals(1, provider.fetchCalls.size)

        // Update DanmakuConfig before manualFetch: disallow TOP and enable mergeDuplicates.
        settingsRepo.setConfig(DanmakuConfig(allowTop = false, mergeDuplicates = true))

        val manualResult = useCase.manualFetch("dandanplay", "ep-filter")
        assertIs<DomainResult.Success<DanmakuResolveOutcome>>(manualResult)
        assertEquals(1, provider.fetchCalls.size, "must reuse cached raw payload without refetching")
        assertEquals(listOf("dup-1", "unique-1"), manualResult.value.danmaku.map { it.id })
    }

    @Test
    fun errorResponse_isNotCached_andSubsequentCallRetries() = runTest {
        var attempts = 0
        val provider = gatedProvider(
            id = "dandanplay",
            onFetch = {
                attempts += 1
                if (attempts == 1) {
                    DanmakuProviderResult.Error(
                        message = "HTTP 429",
                        code = DanmakuProviderErrorCode.HttpFailure,
                        httpStatusCode = 429,
                    )
                } else {
                    DanmakuProviderResult.Success(rollingDanmakuList(count = 3))
                }
            },
        )
        val useCase = RealDanmakuUseCase(
            providers = listOf(provider),
            settingsRepository = FakeDanmakuSettingsRepository(
                initialSources = listOf(defaultSource("dandanplay")),
            ),
        )

        val first = useCase.countDanmaku("dandanplay", "ep-err")
        assertIs<DomainResult.Failure>(first)

        val second = useCase.manualFetch("dandanplay", "ep-err")
        assertIs<DomainResult.Success<DanmakuResolveOutcome>>(second)
        assertEquals(3, second.value.danmaku.size)
        assertEquals(2, attempts)
    }

    @Test
    fun settingsReadFailureAndCancellation_propagateWithoutCachingBrokenState() = runTest {
        val provider = FakeDanmakuProvider(id = "dandanplay")
        provider.givenFetchResults("ep-settings", rollingDanmakuList(count = 6))

        var failSources = false
        var failConfig = false
        val delegate = FakeDanmakuSettingsRepository(
            initialSources = listOf(defaultSource("dandanplay")),
        )
        val repo = object : DanmakuSettingsRepository by delegate {
            override suspend fun getSources(): List<DanmakuSourceEntry> {
                if (failSources) throw IllegalStateException("corrupt sources")
                return delegate.getSources()
            }

            override suspend fun getConfig(): DanmakuConfig {
                if (failConfig) throw IllegalStateException("corrupt config")
                return delegate.getConfig()
            }
        }
        val useCase = RealDanmakuUseCase(
            providers = listOf(provider),
            settingsRepository = repo,
        )

        // Config read failure during countDanmaku must propagate as StorageFailure.
        failConfig = true
        val countFailure = useCase.countDanmaku("dandanplay", "ep-settings")
        assertIs<DomainResult.Failure>(countFailure)
        assertIs<DomainError.StorageFailure>(countFailure.error)

        // Recover config: count succeeds and caches raw payload.
        failConfig = false
        val countOk = useCase.countDanmaku("dandanplay", "ep-settings")
        assertIs<DomainResult.Success<Int>>(countOk)
        assertEquals(6, countOk.value)

        // Even with cached payload, getSources() failure on manualFetch MUST propagate.
        failSources = true
        val sourcesFailure = useCase.manualFetch("dandanplay", "ep-settings")
        assertIs<DomainResult.Failure>(sourcesFailure)
        assertIs<DomainError.StorageFailure>(sourcesFailure.error)

        // Even with cached payload, getConfig() failure on manualFetch MUST propagate.
        failSources = false
        failConfig = true
        val configFailure = useCase.manualFetch("dandanplay", "ep-settings")
        assertIs<DomainResult.Failure>(configFailure)
        assertIs<DomainError.StorageFailure>(configFailure.error)

        // Recover both: manualFetch succeeds from cache with zero additional fetches.
        failConfig = false
        val manualOk = useCase.manualFetch("dandanplay", "ep-settings")
        assertIs<DomainResult.Success<DanmakuResolveOutcome>>(manualOk)
        assertEquals(6, manualOk.value.danmaku.size)
        assertEquals(1, provider.fetchCalls.size)

        // CancellationException from provider propagates unchanged.
        val cancellingProvider = gatedProvider(
            id = "cancelling",
            onFetch = { throw CancellationException("cancelled fetch") },
        )
        val cancellingUseCase = RealDanmakuUseCase(
            providers = listOf(cancellingProvider),
            settingsRepository = delegate,
        )
        assertFailsWith<CancellationException> {
            cancellingUseCase.countDanmaku("cancelling", "ep-c")
        }
        assertFailsWith<CancellationException> {
            cancellingUseCase.manualFetch("cancelling", "ep-c")
        }
    }

    @Test
    fun lruCache_evictsLeastRecentlyUsedWhenCapacityExceeded() = runTest {
        val provider = FakeDanmakuProvider(id = "dandanplay")
        provider.givenFetchResults("ep-1", rollingDanmakuList(count = 1))
        provider.givenFetchResults("ep-2", rollingDanmakuList(count = 2))
        provider.givenFetchResults("ep-3", rollingDanmakuList(count = 3))

        val useCase = RealDanmakuUseCase(
            providers = listOf(provider),
            settingsRepository = FakeDanmakuSettingsRepository(
                initialSources = listOf(defaultSource("dandanplay")),
            ),
            maxCachedEpisodes = 2,
        )

        assertIs<DomainResult.Success<Int>>(useCase.countDanmaku("dandanplay", "ep-1"))
        assertIs<DomainResult.Success<Int>>(useCase.countDanmaku("dandanplay", "ep-2"))
        // Touch ep-1 via manualFetch so ep-2 becomes LRU.
        assertIs<DomainResult.Success<DanmakuResolveOutcome>>(useCase.manualFetch("dandanplay", "ep-1"))
        // Insert ep-3: should evict ep-2.
        assertIs<DomainResult.Success<Int>>(useCase.countDanmaku("dandanplay", "ep-3"))
        assertEquals(listOf("ep-1", "ep-2", "ep-3"), provider.fetchCalls)

        // ep-1 and ep-3 remain cached; ep-2 must refetch.
        assertIs<DomainResult.Success<DanmakuResolveOutcome>>(useCase.manualFetch("dandanplay", "ep-1"))
        assertIs<DomainResult.Success<DanmakuResolveOutcome>>(useCase.manualFetch("dandanplay", "ep-3"))
        assertEquals(3, provider.fetchCalls.size)

        assertIs<DomainResult.Success<DanmakuResolveOutcome>>(useCase.manualFetch("dandanplay", "ep-2"))
        assertEquals(4, provider.fetchCalls.size)
    }

    @Test
    fun providerFailure_isContainedWithoutUncaughtExceptionOrLeakedParentJob() = runTest {
        val parentJob = SupervisorJob()
        val uncaught = mutableListOf<Throwable>()
        val handler = CoroutineExceptionHandler { _, error -> uncaught += error }
        val fetchScope = CoroutineScope(parentJob + Dispatchers.IO + handler)

        var attempts = 0
        val provider = gatedProvider(
            id = "dandanplay",
            onFetch = {
                attempts += 1
                if (attempts == 1) {
                    throw IllegalStateException("unexpected provider boom")
                }
                DanmakuProviderResult.Success(rollingDanmakuList(count = 2))
            },
        )
        val useCase = RealDanmakuUseCase(
            providers = listOf(provider),
            settingsRepository = FakeDanmakuSettingsRepository(
                initialSources = listOf(defaultSource("dandanplay")),
            ),
            fetchScope = fetchScope,
        )

        val first = useCase.countDanmaku("dandanplay", "ep-fail-contained")
        assertIs<DomainResult.Failure>(first)
        assertTrue(uncaught.isEmpty(), "non-cancellation provider failure must not escape to CoroutineExceptionHandler")
        assertTrue(parentJob.children.toList().isEmpty(), "completed fetch must not leak child jobs on fetchScope")

        val second = useCase.manualFetch("dandanplay", "ep-fail-contained")
        assertIs<DomainResult.Success<DanmakuResolveOutcome>>(second)
        assertEquals(2, second.value.danmaku.size)
        assertEquals(2, attempts)
        assertTrue(parentJob.children.toList().isEmpty(), "successful fetch must not leak child jobs on fetchScope")

        parentJob.cancelAndJoin()
        assertTrue(uncaught.isEmpty())
    }

    @Test
    fun concurrentLastCallerCancellationWithProviderFailure_doesNotEscapeToExceptionHandler() = runTest {
        val parentJob = SupervisorJob()
        val uncaught = mutableListOf<Throwable>()
        val handler = CoroutineExceptionHandler { _, error -> uncaught += error }
        val fetchScope = CoroutineScope(parentJob + Dispatchers.IO + handler)

        val started = CompletableDeferred<Unit>()
        var attempts = 0
        val provider = gatedProvider(
            id = "dandanplay",
            onFetch = {
                attempts += 1
                if (attempts == 1) {
                    started.complete(Unit)
                    try {
                        CompletableDeferred<Unit>().await()
                    } finally {
                        throw IllegalStateException("failure during cancellation cleanup")
                    }
                }
                DanmakuProviderResult.Success(rollingDanmakuList(count = 3))
            },
        )
        val useCase = RealDanmakuUseCase(
            providers = listOf(provider),
            settingsRepository = FakeDanmakuSettingsRepository(
                initialSources = listOf(defaultSource("dandanplay")),
            ),
            fetchScope = fetchScope,
        )

        val callerJob = launch {
            useCase.countDanmaku("dandanplay", "ep-cancel-fail")
        }
        runCurrent()
        started.await()

        callerJob.cancelAndJoin()
        runCurrent()

        assertTrue(uncaught.isEmpty(), "failure during concurrent cancellation must not escape to CoroutineExceptionHandler")
        assertTrue(parentJob.children.toList().isEmpty(), "cancelled fetch must not leave leaked child jobs")

        val retry = useCase.countDanmaku("dandanplay", "ep-cancel-fail")
        assertIs<DomainResult.Success<Int>>(retry)
        assertEquals(3, retry.value)
        assertEquals(2, attempts)

        parentJob.cancelAndJoin()
        assertTrue(uncaught.isEmpty())
    }

    @Test
    fun fetchScopeShutdown_cancelsAndJoinsInFlightFetchWhilePreservingCallerDispatcher() = runTest {
        val parentJob = SupervisorJob()
        val uncaught = mutableListOf<Throwable>()
        val handler = CoroutineExceptionHandler { _, error -> uncaught += error }
        val fetchScope = CoroutineScope(parentJob + Dispatchers.IO + handler)

        val started = CompletableDeferred<Unit>()
        val cleanupStarted = CompletableDeferred<Unit>()
        val releaseCleanup = CompletableDeferred<Unit>()
        val provider = gatedProvider(
            id = "dandanplay",
            onFetch = {
                started.complete(Unit)
                try {
                    CompletableDeferred<Unit>().await()
                } finally {
                    withContext(NonCancellable) {
                        cleanupStarted.complete(Unit)
                        releaseCleanup.await()
                    }
                }
                DanmakuProviderResult.Success(emptyList())
            },
        )
        val useCase = RealDanmakuUseCase(
            providers = listOf(provider),
            settingsRepository = FakeDanmakuSettingsRepository(
                initialSources = listOf(defaultSource("dandanplay")),
            ),
            fetchScope = fetchScope,
        )

        var callerFailure: Throwable? = null
        val callerJob = launch {
            try {
                useCase.countDanmaku("dandanplay", "ep-shutdown")
            } catch (t: Throwable) {
                callerFailure = t
                throw t
            }
        }
        runCurrent()
        assertTrue(started.isCompleted, "fetch must start on caller TestDispatcher via runCurrent()")

        val shutdownJob = launch {
            parentJob.cancelAndJoin()
        }
        runCurrent()
        cleanupStarted.await()
        assertTrue(!shutdownJob.isCompleted, "parentScope cancelAndJoin must wait for in-flight fetch cleanup")

        releaseCleanup.complete(Unit)
        shutdownJob.join()
        callerJob.join()

        assertIs<CancellationException>(callerFailure)
        assertTrue(uncaught.isEmpty(), "parentScope shutdown must not trigger CoroutineExceptionHandler")
    }

    @Test
    fun cancelledFetchScope_failsFastWithCancellationException() = runTest {
        val parentJob = SupervisorJob()
        parentJob.cancel()
        val fetchScope = CoroutineScope(parentJob + Dispatchers.IO)

        val provider = FakeDanmakuProvider(id = "dandanplay")
        provider.givenFetchResults("ep-closed", rollingDanmakuList(count = 1))
        val useCase = RealDanmakuUseCase(
            providers = listOf(provider),
            settingsRepository = FakeDanmakuSettingsRepository(
                initialSources = listOf(defaultSource("dandanplay")),
            ),
            fetchScope = fetchScope,
        )

        assertFailsWith<CancellationException> {
            useCase.countDanmaku("dandanplay", "ep-closed")
        }
        assertTrue(provider.fetchCalls.isEmpty(), "cancelled fetchScope must not start provider.fetch")
    }

    private fun gatedProvider(
        id: String,
        onFetch: suspend (String) -> DanmakuProviderResult<List<Danmaku>>,
    ): DanmakuProvider = object : DanmakuProvider {
        override val id: String = id
        override val capabilities = DanmakuProviderCapabilities()
        override suspend fun search(
            query: DanmakuSearchQuery,
            address: String?,
        ): DanmakuProviderResult<List<DanmakuMatch>> = DanmakuProviderResult.Success(emptyList())

        override suspend fun fetch(episodeId: String): DanmakuProviderResult<List<Danmaku>> = onFetch(episodeId)
    }
}
