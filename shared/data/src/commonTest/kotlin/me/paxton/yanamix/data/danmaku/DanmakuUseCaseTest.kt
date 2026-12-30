package me.paxton.yanamix.data.danmaku

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.danmaku.api.Danmaku
import me.paxton.yanamix.danmaku.api.DanmakuMatch
import me.paxton.yanamix.danmaku.api.DanmakuProvider
import me.paxton.yanamix.danmaku.api.DanmakuProviderCapabilities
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
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes

class DanmakuUseCaseTest {

    private fun createUseCase(
        vararg providers: FakeDanmakuProvider,
        sources: List<DanmakuSourceEntry> = providers.map { defaultSource(it.id) },
        blocklist: List<BlocklistEntry> = emptyList(),
        logger: AppLogger? = null,
    ): RealDanmakuUseCase = RealDanmakuUseCase(
        providers = providers.toList(),
        settingsRepository = FakeDanmakuSettingsRepository(
            initialSources = sources,
            initialBlocklist = blocklist,
        ),
        logger = logger,
    )

    private fun defaultSource(providerId: String) = DanmakuSourceEntry(
        providerId = providerId,
        name = providerId,
        enabled = true,
    )

    // 命中候选构造：标题/季/集与 query 一致，确保综合分超过接受阈值。
    private fun strongMatch(
        episodeId: String,
        animeTitle: String = "Test Anime",
        episode: Int? = 1,
        providerId: String,
    ) = DanmakuMatch(
        episodeId = episodeId,
        title = "$animeTitle 0$episode",
        score = 0.0,
        providerId = providerId,
        animeTitle = animeTitle,
        episodeNumber = episode,
    )

    @Test
    fun resolve_singleSource_returnsMatchedDanmaku() = runTest {
        val provider = FakeDanmakuProvider(id = "dandanplay")
        provider.givenSearchResults("Test Anime", listOf(strongMatch("ep-100", providerId = "dandanplay")))
        provider.givenFetchResults("ep-100", rollingDanmakuList(count = 5))

        val useCase = createUseCase(provider)
        val query = DanmakuSearchQuery(title = "Test Anime", episode = 1, duration = 24.minutes)
        val result = useCase.resolve(query)

        assertIs<DomainResult.Success<DanmakuResolveOutcome>>(result)
        assertEquals(5, result.value.danmaku.size)
        assertEquals("dandanplay", result.value.providerId)
        assertEquals("Test Anime", result.value.animeTitle)
    }

    @Test
    fun resolve_picksFirstSourceWithAcceptableMatch() = runTest {
        // 第一个有「达到阈值」候选的源胜出，只从该源 fetch，不合并多源。
        val providerA = FakeDanmakuProvider(id = "source-a")
        providerA.givenSearchResults("Test Anime", listOf(strongMatch("a-100", providerId = "source-a")))
        providerA.givenFetchResults("a-100", listOf(danmakuFixture(id = "a-1", providerId = "source-a")))

        val providerB = FakeDanmakuProvider(id = "source-b")
        providerB.givenSearchResults("Test Anime", listOf(strongMatch("b-100", providerId = "source-b")))
        providerB.givenFetchResults("b-100", listOf(danmakuFixture(id = "b-1", providerId = "source-b")))

        val useCase = createUseCase(providerA, providerB, sources = listOf(defaultSource("source-a"), defaultSource("source-b")))
        val query = DanmakuSearchQuery(title = "Test Anime", episode = 1)
        val result = useCase.resolve(query)

        assertIs<DomainResult.Success<DanmakuResolveOutcome>>(result)
        assertEquals(1, result.value.danmaku.size)
        assertEquals("source-a", result.value.danmaku[0].providerId)
        assertTrue(providerB.fetchCalls.isEmpty())
    }

    @Test
    fun resolve_skipsEmptySourceFallsToNext() = runTest {
        val emptyProvider = FakeDanmakuProvider(id = "empty-source")
        val goodProvider = FakeDanmakuProvider(id = "good-source")
        goodProvider.givenSearchResults("Test Anime", listOf(strongMatch("g-100", providerId = "good-source")))
        goodProvider.givenFetchResults("g-100", listOf(danmakuFixture(id = "g-1", providerId = "good-source")))

        val useCase = createUseCase(emptyProvider, goodProvider,
            sources = listOf(defaultSource("empty-source"), defaultSource("good-source")))
        val result = useCase.resolve(DanmakuSearchQuery(title = "Test Anime", episode = 1))

        assertIs<DomainResult.Success<DanmakuResolveOutcome>>(result)
        assertEquals("good-source", result.value.danmaku[0].providerId)
    }

    @Test
    fun resolve_skipsSourceWhoseBestMatchBelowThreshold() = runTest {
        // 该源有候选但都不像（番剧完全不同）→ 综合分低于阈值，跳过该源，用下一个源命中。
        val weakProvider = FakeDanmakuProvider(id = "weak")
        weakProvider.givenSearchResults("Test Anime", listOf(
            DanmakuMatch(
                episodeId = "w-1",
                title = "Totally Different Show 01",
                score = 0.0,
                providerId = "weak",
                animeTitle = "Totally Different Show",
                episodeNumber = 1,
            )
        ))
        weakProvider.givenFetchResults("w-1", listOf(danmakuFixture(id = "w-1", providerId = "weak")))
        val goodProvider = FakeDanmakuProvider(id = "good")
        goodProvider.givenSearchResults("Test Anime", listOf(strongMatch("g-1", providerId = "good")))
        goodProvider.givenFetchResults("g-1", listOf(danmakuFixture(id = "g-1", providerId = "good")))

        val useCase = createUseCase(weakProvider, goodProvider,
            sources = listOf(defaultSource("weak"), defaultSource("good")))
        val result = useCase.resolve(DanmakuSearchQuery(title = "Test Anime", episode = 1))

        assertIs<DomainResult.Success<DanmakuResolveOutcome>>(result)
        assertEquals("good", result.value.danmaku[0].providerId)
        assertTrue(weakProvider.fetchCalls.isEmpty())
    }

    @Test
    fun resolve_providerSearchFails_isolatesFailure() = runTest {
        val goodProvider = FakeDanmakuProvider(id = "good")
        goodProvider.givenSearchResults("Test Anime", listOf(strongMatch("ep-100", providerId = "good")))
        goodProvider.givenFetchResults("ep-100", listOf(danmakuFixture(id = "g-1", providerId = "good")))

        val badProvider = FakeDanmakuProvider(id = "bad")
        badProvider.givenSearchError("Network timeout")

        val useCase = createUseCase(badProvider, goodProvider,
            sources = listOf(defaultSource("bad"), defaultSource("good")))
        val result = useCase.resolve(DanmakuSearchQuery(title = "Test Anime", episode = 1))

        assertIs<DomainResult.Success<DanmakuResolveOutcome>>(result)
        assertEquals(1, result.value.danmaku.size)
        assertEquals("good", result.value.danmaku[0].providerId)
    }

    @Test
    fun resolve_allSourcesFail_returnsFailure() = runTest {
        val badProvider = FakeDanmakuProvider(id = "bad")
        badProvider.givenSearchError("Network timeout")

        val useCase = createUseCase(badProvider)
        val result = useCase.resolve(DanmakuSearchQuery(title = "Test Anime", episode = 1))

        assertIs<DomainResult.Failure>(result)
        assertIs<DomainError.ExternalFailure>(result.error)
    }

    @Test
    fun resolve_doesNotFilterBlockedKeywords_blocklistIsRenderLayerConcern() = runTest {
        // 屏蔽词过滤已下移到渲染层（DanmakuHostState 按注入谓词即时跳过），使 overlay 面板增删屏蔽词
        // 能即时作用于已显示弹幕、删词可恢复（原始弹幕仍在渲染层）。故 resolve 不再在拉取时扣除 blocklist，
        // 全量返回；applyFilters 只保留类型开关与合并。此测试锁定该新契约（防回归到「拉取时过滤」）。
        val provider = FakeDanmakuProvider(id = "dandanplay")
        provider.givenSearchResults("Test Anime", listOf(strongMatch("ep-100", providerId = "dandanplay")))
        provider.givenFetchResults("ep-100", listOf(
            danmakuFixture(id = "ok", text = "Hello world"),
            danmakuFixture(id = "blocked", text = "This has badword in it"),
            danmakuFixture(id = "also-ok", text = "Normal comment"),
        ))

        val useCase = createUseCase(provider, blocklist = listOf(BlocklistEntry(pattern = "badword")))
        val result = useCase.resolve(DanmakuSearchQuery(title = "Test Anime", episode = 1))

        assertIs<DomainResult.Success<DanmakuResolveOutcome>>(result)
        // 全量返回：屏蔽词命中项不在此层被扣除。
        assertEquals(3, result.value.danmaku.size)
        assertTrue(result.value.danmaku.any { it.text.contains("badword") })
    }

    @Test
    fun resolve_noMatchFound_returnsEmpty() = runTest {
        val provider = FakeDanmakuProvider(id = "dandanplay")
        // 无 search 结果

        val useCase = createUseCase(provider)
        val result = useCase.resolve(DanmakuSearchQuery(title = "Unknown Anime", episode = 1))

        assertIs<DomainResult.Success<DanmakuResolveOutcome>>(result)
        assertTrue(result.value.danmaku.isEmpty())
    }

    @Test
    fun search_returnsGroupedBySource() = runTest {
        val providerA = FakeDanmakuProvider(id = "source-a")
        providerA.givenSearchResults("Test", listOf(
            DanmakuMatch(episodeId = "a-1", title = "A1", score = 0.9, providerId = "source-a")
        ))
        val providerB = FakeDanmakuProvider(id = "source-b")
        providerB.givenSearchResults("Test", listOf(
            DanmakuMatch(episodeId = "b-1", title = "B1", score = 0.8, providerId = "source-b")
        ))

        val useCase = createUseCase(providerA, providerB,
            sources = listOf(defaultSource("source-a"), defaultSource("source-b")))
        val result = useCase.search(DanmakuSearchQuery(title = "Test"))

        assertIs<DomainResult.Success<List<DanmakuSourceSearchResult>>>(result)
        assertEquals(2, result.value.size)
        assertEquals("source-a", result.value[0].providerId)
        assertEquals(1, result.value[0].matches.size)
        assertEquals("source-b", result.value[1].providerId)
    }

    @Test
    fun search_sourceErrorRecordedInResult() = runTest {
        val goodProvider = FakeDanmakuProvider(id = "good")
        goodProvider.givenSearchResults("Test", listOf(
            DanmakuMatch(episodeId = "g-1", title = "G1", score = 0.9, providerId = "good")
        ))
        val badProvider = FakeDanmakuProvider(id = "bad")
        badProvider.givenSearchError("HTTP 403")

        val useCase = createUseCase(goodProvider, badProvider,
            sources = listOf(defaultSource("good"), defaultSource("bad")))
        val result = useCase.search(DanmakuSearchQuery(title = "Test"))

        assertIs<DomainResult.Success<List<DanmakuSourceSearchResult>>>(result)
        val badResult = result.value.find { it.providerId == "bad" }!!
        assertEquals("HTTP 403", badResult.error)
        assertTrue(badResult.matches.isEmpty())
        val goodResult = result.value.find { it.providerId == "good" }!!
        assertTrue(goodResult.error == null)
    }

    @Test
    fun manualFetch_routesByProviderId() = runTest {
        val danmakuList = rollingDanmakuList(count = 8)
        val provider = FakeDanmakuProvider(id = "dandanplay")
        provider.givenFetchResults("ep-200", danmakuList)

        val useCase = createUseCase(provider)
        val result = useCase.manualFetch(providerId = "dandanplay", episodeId = "ep-200")

        assertIs<DomainResult.Success<DanmakuResolveOutcome>>(result)
        assertEquals(8, result.value.danmaku.size)
        assertEquals("dandanplay", result.value.providerId)
    }

    @Test
    fun manualFetch_unknownProvider_returnsFailure() = runTest {
        val useCase = createUseCase(FakeDanmakuProvider(id = "dandanplay"))

        val result = useCase.manualFetch(providerId = "nonexistent", episodeId = "ep-1")

        assertIs<DomainResult.Failure>(result)
        assertIs<DomainError.NotFound>(result.error)
    }

    // ---- 日志标签（ADR-0048）：手动路径的操作名必须由用例层提供 ----
    //
    // 手动选集/数量查询原先在用例层一条日志都不写，节点标题只能取到弹幕源 client 写的「获取弹幕」——
    // 多条并发时全部同名、无法区分，也看不到条数与源名。且 client 与用例层都写 operation 时，节点标题
    // 取「组内首个非空」，谁先写入不确定，标题会在两者间漂移。故约定：**client 一律不写 operation，
    // 操作名唯一来源是用例层**。以下三例锁定这一约定。

    @Test
    fun manualFetch_logsLoadOperationForNodeTitle() = runTest {
        val recorder = RecordingLogger()
        val provider = FakeDanmakuProvider(id = "dandanplay")
        provider.givenFetchResults("ep-200", rollingDanmakuList(count = 8))
        val useCase = createUseCase(provider, logger = recorder)

        useCase.manualFetch(providerId = "dandanplay", episodeId = "ep-200")

        assertTrue(
            recorder.operations().contains("加载弹幕"),
            "手动选集成功须写「加载弹幕」操作名（与自动匹配同名），实际：${recorder.operations()}",
        )
    }

    @Test
    fun countDanmaku_logsCountOperationDistinctFromLoad() = runTest {
        val recorder = RecordingLogger()
        val provider = FakeDanmakuProvider(id = "dandanplay")
        provider.givenFetchResults("ep-300", rollingDanmakuList(count = 3))
        val useCase = createUseCase(provider, logger = recorder)

        useCase.countDanmaku(providerId = "dandanplay", episodeId = "ep-300")

        // 与「加载弹幕」分列：切到某源 Tab 会对全部条目并发触发数量查询，同名会与用户真正选中的
        // 那一集混作一片同名节点。
        assertEquals(listOf("查询弹幕数量"), recorder.operations())
    }

    @Test
    fun manualFetch_unknownProvider_stillLogsWithOperation() = runTest {
        val recorder = RecordingLogger()
        val useCase = createUseCase(FakeDanmakuProvider(id = "dandanplay"), logger = recorder)

        useCase.manualFetch(providerId = "nonexistent", episodeId = "ep-1")

        // 早退分支也须带操作名，否则该失败在查看器里成为无标签素行、看不出属于哪次操作。
        assertEquals(listOf("加载弹幕"), recorder.operations())
    }

    // ---- 并发 fan-out 与优先级取消回归测试 ----

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun search_runsThreeDelayedSourcesInParallel_andPreservesSourceOrder() = runTest {
        val providerA = DelayedDanmakuProvider(
            id = "source-a",
            searchDelayMs = 100L,
            searchResult = DanmakuProviderResult.Success(
                listOf(strongMatch("a-1", animeTitle = "Test Anime", episode = 1, providerId = "source-a"))
            ),
        )
        val providerB = DelayedDanmakuProvider(
            id = "source-b",
            searchDelayMs = 100L,
            searchResult = DanmakuProviderResult.Success(
                listOf(strongMatch("b-1", animeTitle = "Test Anime", episode = 1, providerId = "source-b"))
            ),
        )
        val providerC = DelayedDanmakuProvider(
            id = "source-c",
            searchDelayMs = 100L,
            searchResult = DanmakuProviderResult.Success(
                listOf(strongMatch("c-1", animeTitle = "Test Anime", episode = 1, providerId = "source-c"))
            ),
        )
        val useCase = RealDanmakuUseCase(
            providers = listOf(providerA, providerB, providerC),
            settingsRepository = FakeDanmakuSettingsRepository(
                initialSources = listOf(
                    defaultSource("source-a"),
                    defaultSource("source-b"),
                    defaultSource("source-c"),
                ),
            ),
        )

        val startTime = currentTime
        val result = useCase.search(DanmakuSearchQuery(title = "Test Anime", episode = 1))
        val elapsed = currentTime - startTime

        assertIs<DomainResult.Success<List<DanmakuSourceSearchResult>>>(result)
        assertEquals(listOf("source-a", "source-b", "source-c"), result.value.map { it.providerId })
        assertEquals(100L, elapsed, "3 个 100ms 延迟源并发搜索总耗时应约为 100ms 而非 300ms")
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun search_slowestSourceDeterminesDuration_andErrorIsIsolatedInParallel() = runTest {
        val fastOk = DelayedDanmakuProvider(
            id = "fast-ok",
            searchDelayMs = 50L,
            searchResult = DanmakuProviderResult.Success(
                listOf(strongMatch("f-1", providerId = "fast-ok"))
            ),
        )
        val failProvider = DelayedDanmakuProvider(
            id = "fail-src",
            searchDelayMs = 80L,
            searchResult = DanmakuProviderResult.Error("HTTP 502"),
        )
        val slowOk = DelayedDanmakuProvider(
            id = "slow-ok",
            searchDelayMs = 150L,
            searchResult = DanmakuProviderResult.Success(
                listOf(strongMatch("s-1", providerId = "slow-ok"))
            ),
        )
        val useCase = RealDanmakuUseCase(
            providers = listOf(fastOk, failProvider, slowOk),
            settingsRepository = FakeDanmakuSettingsRepository(
                initialSources = listOf(
                    defaultSource("slow-ok"),
                    defaultSource("fail-src"),
                    defaultSource("fast-ok"),
                ),
            ),
        )

        val startTime = currentTime
        val result = useCase.search(DanmakuSearchQuery(title = "Test Anime", episode = 1))
        val elapsed = currentTime - startTime

        assertIs<DomainResult.Success<List<DanmakuSourceSearchResult>>>(result)
        assertEquals(listOf("slow-ok", "fail-src", "fast-ok"), result.value.map { it.providerId })
        assertEquals(null, result.value[0].error)
        assertEquals(1, result.value[0].matches.size)
        assertEquals("HTTP 502", result.value[1].error)
        assertTrue(result.value[1].matches.isEmpty())
        assertEquals(null, result.value[2].error)
        assertEquals(1, result.value[2].matches.size)
        assertEquals(150L, elapsed, "总耗时应等于最慢源（150ms），而非各源之和（280ms）")
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun resolve_source1FailsSource2Matches_runsInParallelAndCancelsSource3() = runTest {
        val source1 = DelayedDanmakuProvider(
            id = "source-1",
            searchDelayMs = 100L,
            searchResult = DanmakuProviderResult.Error("timeout"),
        )
        val source2 = DelayedDanmakuProvider(
            id = "source-2",
            searchDelayMs = 150L,
            searchResult = DanmakuProviderResult.Success(
                listOf(strongMatch("s2-1", providerId = "source-2"))
            ),
            fetchResult = DanmakuProviderResult.Success(
                listOf(danmakuFixture(id = "d-2", providerId = "source-2"))
            ),
        )
        val source3 = DelayedDanmakuProvider(
            id = "source-3",
            searchDelayMs = 500L,
            searchResult = DanmakuProviderResult.Success(
                listOf(strongMatch("s3-1", providerId = "source-3"))
            ),
        )
        val useCase = RealDanmakuUseCase(
            providers = listOf(source1, source2, source3),
            settingsRepository = FakeDanmakuSettingsRepository(
                initialSources = listOf(
                    defaultSource("source-1"),
                    defaultSource("source-2"),
                    defaultSource("source-3"),
                ),
            ),
        )

        val startTime = currentTime
        val result = useCase.resolve(DanmakuSearchQuery(title = "Test Anime", episode = 1))
        val elapsed = currentTime - startTime

        assertIs<DomainResult.Success<DanmakuResolveOutcome>>(result)
        assertEquals("source-2", result.value.providerId)
        assertEquals(150L, elapsed, "source1(100ms) 失败后回退 source2(150ms) 应耗时 max(100,150)=150ms 而非 250ms")
        assertTrue(source3.wasCancelled, "source2 胜出后应立即取消低优先级的 source3")
        assertTrue(source3.fetchCalls.isEmpty())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun resolve_preservesPriorityOrderWhenFasterLowerPriorityFinishesFirst_andCancelsSlowerLowerPriority() = runTest {
        val source1 = DelayedDanmakuProvider(
            id = "source-1",
            searchDelayMs = 120L,
            searchResult = DanmakuProviderResult.Success(
                listOf(strongMatch("s1-1", providerId = "source-1"))
            ),
            fetchResult = DanmakuProviderResult.Success(
                listOf(danmakuFixture(id = "d-1", providerId = "source-1"))
            ),
        )
        val source2 = DelayedDanmakuProvider(
            id = "source-2",
            searchDelayMs = 40L,
            searchResult = DanmakuProviderResult.Success(
                listOf(strongMatch("s2-1", providerId = "source-2"))
            ),
            fetchResult = DanmakuProviderResult.Success(
                listOf(danmakuFixture(id = "d-2", providerId = "source-2"))
            ),
        )
        val source3 = DelayedDanmakuProvider(
            id = "source-3",
            searchDelayMs = 500L,
            searchResult = DanmakuProviderResult.Success(
                listOf(strongMatch("s3-1", providerId = "source-3"))
            ),
        )
        val useCase = RealDanmakuUseCase(
            providers = listOf(source1, source2, source3),
            settingsRepository = FakeDanmakuSettingsRepository(
                initialSources = listOf(
                    defaultSource("source-1"),
                    defaultSource("source-2"),
                    defaultSource("source-3"),
                ),
            ),
        )

        val startTime = currentTime
        val result = useCase.resolve(DanmakuSearchQuery(title = "Test Anime", episode = 1))
        val elapsed = currentTime - startTime

        assertIs<DomainResult.Success<DanmakuResolveOutcome>>(result)
        assertEquals("source-1", result.value.providerId)
        assertEquals(120L, elapsed)
        assertTrue(source2.fetchCalls.isEmpty(), "仅应对胜出的 source-1 调用 fetch")
        assertTrue(source3.wasCancelled, "source-1 胜出后应立即取消未完成的 source-3")
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun resolve_parentCancellationCancelsAllInFlightProviders() = runTest {
        val started1 = CompletableDeferred<Unit>()
        val started2 = CompletableDeferred<Unit>()
        val source1 = DelayedDanmakuProvider(
            id = "source-1",
            searchDelayMs = 1_000L,
            searchResult = DanmakuProviderResult.Success(emptyList()),
            onSearchStarted = { started1.complete(Unit) },
        )
        val source2 = DelayedDanmakuProvider(
            id = "source-2",
            searchDelayMs = 1_000L,
            searchResult = DanmakuProviderResult.Success(emptyList()),
            onSearchStarted = { started2.complete(Unit) },
        )
        val useCase = RealDanmakuUseCase(
            providers = listOf(source1, source2),
            settingsRepository = FakeDanmakuSettingsRepository(
                initialSources = listOf(defaultSource("source-1"), defaultSource("source-2")),
            ),
        )

        val job = launch {
            useCase.resolve(DanmakuSearchQuery(title = "Test Anime", episode = 1))
        }
        started1.await()
        started2.await()
        advanceTimeBy(50L)
        runCurrent()

        job.cancel()
        job.join()

        assertTrue(source1.wasCancelled, "父协程取消时应取消在途的 source-1")
        assertTrue(source2.wasCancelled, "父协程取消时应取消在途的 source-2")
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun search_parentCancellationCancelsAllInFlightProviders() = runTest {
        val started1 = CompletableDeferred<Unit>()
        val started2 = CompletableDeferred<Unit>()
        val source1 = DelayedDanmakuProvider(
            id = "source-1",
            searchDelayMs = 1_000L,
            searchResult = DanmakuProviderResult.Success(emptyList()),
            onSearchStarted = { started1.complete(Unit) },
        )
        val source2 = DelayedDanmakuProvider(
            id = "source-2",
            searchDelayMs = 1_000L,
            searchResult = DanmakuProviderResult.Success(emptyList()),
            onSearchStarted = { started2.complete(Unit) },
        )
        val useCase = RealDanmakuUseCase(
            providers = listOf(source1, source2),
            settingsRepository = FakeDanmakuSettingsRepository(
                initialSources = listOf(defaultSource("source-1"), defaultSource("source-2")),
            ),
        )

        val job = launch {
            useCase.search(DanmakuSearchQuery(title = "Test Anime", episode = 1))
        }
        started1.await()
        started2.await()
        advanceTimeBy(50L)
        runCurrent()

        job.cancel()
        job.join()

        assertTrue(source1.wasCancelled, "父协程取消时应取消在途的 source-1")
        assertTrue(source2.wasCancelled, "父协程取消时应取消在途的 source-2")
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun resolve_higherPrioritySourceThrowsDirectException_siblingContinuesAndReturnsBestMatch() = runTest {
        val boom = IllegalStateException("source-1 crashed")
        val recorder = RecordingLogger()
        val source1 = DelayedDanmakuProvider(
            id = "source-1",
            searchDelayMs = 50L,
            searchResult = DanmakuProviderResult.Success(emptyList()),
            searchException = boom,
        )
        val source2 = DelayedDanmakuProvider(
            id = "source-2",
            searchDelayMs = 150L,
            searchResult = DanmakuProviderResult.Success(
                listOf(strongMatch("s2-1", providerId = "source-2"))
            ),
            fetchResult = DanmakuProviderResult.Success(
                listOf(danmakuFixture(id = "d-2", providerId = "source-2"))
            ),
        )
        val source3 = DelayedDanmakuProvider(
            id = "source-3",
            searchDelayMs = 500L,
            searchResult = DanmakuProviderResult.Success(
                listOf(strongMatch("s3-1", providerId = "source-3"))
            ),
        )
        val useCase = RealDanmakuUseCase(
            providers = listOf(source1, source2, source3),
            settingsRepository = FakeDanmakuSettingsRepository(
                initialSources = listOf(
                    defaultSource("source-1"),
                    defaultSource("source-2"),
                    defaultSource("source-3"),
                ),
            ),
            logger = recorder,
        )

        val startTime = currentTime
        val result = useCase.resolve(DanmakuSearchQuery(title = "Test Anime", episode = 1))
        val elapsed = currentTime - startTime

        assertIs<DomainResult.Success<DanmakuResolveOutcome>>(result)
        assertEquals("source-2", result.value.providerId)
        assertEquals(listOf("d-2"), result.value.danmaku.map { it.id })
        assertEquals(150L, elapsed, "高优先级源直接抛异常后兄弟源应继续并发完成，总耗时应为 150ms")
        assertFalse(source2.wasCancelled, "source-1 直接抛异常不得取消兄弟源 source-2")
        assertTrue(source3.wasCancelled, "source-2 胜出后应取消更低优先级的 source-3")
        assertTrue(source3.fetchCalls.isEmpty())
        assertTrue(recorder.causes().contains(boom), "直接抛出的异常应以 Warning 日志保留 cause，不得静默吞掉")
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun resolve_allSourcesThrowDirectExceptions_doesNotCancelSiblingsAndReturnsFailure() = runTest {
        val source1 = DelayedDanmakuProvider(
            id = "source-1",
            searchDelayMs = 40L,
            searchResult = DanmakuProviderResult.Success(emptyList()),
            searchException = IllegalStateException("boom-1"),
        )
        val source2 = DelayedDanmakuProvider(
            id = "source-2",
            searchDelayMs = 100L,
            searchResult = DanmakuProviderResult.Success(emptyList()),
            searchException = RuntimeException("boom-2"),
        )
        val useCase = RealDanmakuUseCase(
            providers = listOf(source1, source2),
            settingsRepository = FakeDanmakuSettingsRepository(
                initialSources = listOf(defaultSource("source-1"), defaultSource("source-2")),
            ),
        )

        val startTime = currentTime
        val result = useCase.resolve(DanmakuSearchQuery(title = "Test Anime", episode = 1))
        val elapsed = currentTime - startTime

        assertIs<DomainResult.Failure>(result)
        assertIs<DomainError.ExternalFailure>(result.error)
        assertFalse(source2.wasCancelled, "source-1 在 40ms 抛异常不得取消在途的 source-2")
        assertEquals(100L, elapsed)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun search_siblingSourceThrowsDirectException_otherSourcesContinueAndReturnMatches() = runTest {
        val boom = IllegalStateException("source-1 crashed")
        val recorder = RecordingLogger()
        val source1 = DelayedDanmakuProvider(
            id = "source-1",
            searchDelayMs = 50L,
            searchResult = DanmakuProviderResult.Success(emptyList()),
            searchException = boom,
        )
        val source2 = DelayedDanmakuProvider(
            id = "source-2",
            searchDelayMs = 150L,
            searchResult = DanmakuProviderResult.Success(
                listOf(strongMatch("s2-1", providerId = "source-2"))
            ),
        )
        val source3 = DelayedDanmakuProvider(
            id = "source-3",
            searchDelayMs = 80L,
            searchResult = DanmakuProviderResult.Success(
                listOf(strongMatch("s3-1", providerId = "source-3"))
            ),
        )
        val useCase = RealDanmakuUseCase(
            providers = listOf(source1, source2, source3),
            settingsRepository = FakeDanmakuSettingsRepository(
                initialSources = listOf(
                    defaultSource("source-1"),
                    defaultSource("source-2"),
                    defaultSource("source-3"),
                ),
            ),
            logger = recorder,
        )

        val startTime = currentTime
        val result = useCase.search(DanmakuSearchQuery(title = "Test Anime", episode = 1))
        val elapsed = currentTime - startTime

        assertIs<DomainResult.Success<List<DanmakuSourceSearchResult>>>(result)
        assertEquals(listOf("source-1", "source-2", "source-3"), result.value.map { it.providerId })
        assertEquals("source-1 crashed", result.value[0].error)
        assertTrue(result.value[0].matches.isEmpty())
        assertEquals(null, result.value[1].error)
        assertEquals(listOf("s2-1"), result.value[1].matches.map { it.episodeId })
        assertEquals(null, result.value[2].error)
        assertEquals(listOf("s3-1"), result.value[2].matches.map { it.episodeId })
        assertFalse(source2.wasCancelled, "source-1 抛异常不得取消兄弟源 source-2")
        assertFalse(source3.wasCancelled, "source-1 抛异常不得取消兄弟源 source-3")
        assertEquals(150L, elapsed)
        assertTrue(recorder.causes().contains(boom))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun resolve_afterSiblingThrowsDirectException_externalCancellationStillCancelsRemainingInFlightSources() = runTest {
        val started2 = CompletableDeferred<Unit>()
        val started3 = CompletableDeferred<Unit>()
        val source1 = DelayedDanmakuProvider(
            id = "source-1",
            searchDelayMs = 30L,
            searchResult = DanmakuProviderResult.Success(emptyList()),
            searchException = IllegalStateException("source-1 boom"),
        )
        val source2 = DelayedDanmakuProvider(
            id = "source-2",
            searchDelayMs = 1_000L,
            searchResult = DanmakuProviderResult.Success(emptyList()),
            onSearchStarted = { started2.complete(Unit) },
        )
        val source3 = DelayedDanmakuProvider(
            id = "source-3",
            searchDelayMs = 1_000L,
            searchResult = DanmakuProviderResult.Success(emptyList()),
            onSearchStarted = { started3.complete(Unit) },
        )
        val useCase = RealDanmakuUseCase(
            providers = listOf(source1, source2, source3),
            settingsRepository = FakeDanmakuSettingsRepository(
                initialSources = listOf(
                    defaultSource("source-1"),
                    defaultSource("source-2"),
                    defaultSource("source-3"),
                ),
            ),
        )

        val job = launch {
            useCase.resolve(DanmakuSearchQuery(title = "Test Anime", episode = 1))
        }
        started2.await()
        started3.await()
        advanceTimeBy(50L)
        runCurrent()

        assertFalse(source2.wasCancelled, "source-1 抛异常后、外部取消前，source-2 应仍在运行")
        assertFalse(source3.wasCancelled, "source-1 抛异常后、外部取消前，source-3 应仍在运行")

        job.cancel()
        job.join()

        assertTrue(source2.wasCancelled, "外部取消应取消仍在运行的 source-2")
        assertTrue(source3.wasCancelled, "外部取消应取消仍在运行的 source-3")
    }

    private class DelayedDanmakuProvider(
        override val id: String,
        private val searchDelayMs: Long,
        private val searchResult: DanmakuProviderResult<List<DanmakuMatch>>,
        private val fetchResult: DanmakuProviderResult<List<Danmaku>> = DanmakuProviderResult.Success(emptyList()),
        private val onSearchStarted: () -> Unit = {},
        private val searchException: Throwable? = null,
    ) : DanmakuProvider {
        override val capabilities: DanmakuProviderCapabilities = DanmakuProviderCapabilities()
        var wasCancelled: Boolean = false
            private set
        val fetchCalls = mutableListOf<String>()

        override suspend fun search(
            query: DanmakuSearchQuery,
            address: String?,
        ): DanmakuProviderResult<List<DanmakuMatch>> {
            onSearchStarted()
            try {
                delay(searchDelayMs)
                searchException?.let { throw it }
                return searchResult
            } catch (e: CancellationException) {
                wasCancelled = true
                throw e
            }
        }

        override suspend fun fetch(episodeId: String): DanmakuProviderResult<List<Danmaku>> {
            fetchCalls += episodeId
            return fetchResult
        }
    }

    private class RecordingLogger : AppLogger {
        private val entries = mutableListOf<LogContext?>()
        private val loggedCauses = mutableListOf<Throwable?>()

        override fun log(
            level: LogLevel,
            tag: String,
            message: String,
            cause: Throwable?,
            context: LogContext?,
        ) {
            entries += context
            loggedCauses += cause
        }

        /** 本次记录到的全部非空 operation，按记录顺序。 */
        fun operations(): List<String> = entries.mapNotNull { it?.operation }

        /** 本次记录到的全部非空 cause，按记录顺序。 */
        fun causes(): List<Throwable> = loggedCauses.filterNotNull()
    }
}
