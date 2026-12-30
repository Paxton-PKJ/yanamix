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
import me.paxton.yanamix.platform.api.storage.SettingsStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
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

    @Test
    fun resolve_corruptSources_returnsFailureWithoutBackfilling() = runTest {
        val raw = """[{"providerId":"dandanplay-compatible","address":"https://private.example/secret"""
        val writes = mutableListOf<Pair<String, String?>>()
        val store = object : SettingsStore {
            override suspend fun readString(key: String): String? = if (key == "danmaku.sources") raw else null
            override suspend fun writeString(key: String, value: String?) { writes += key to value }
            override suspend fun readBoolean(key: String): Boolean? = null
            override suspend fun writeBoolean(key: String, value: Boolean?) = Unit
        }
        val repo = RealDanmakuSettingsRepository(settingsStore = store)
        val useCase = RealDanmakuUseCase(
            providers = listOf(FakeDanmakuProvider(id = "dandanplay")),
            settingsRepository = repo,
        )

        val result = useCase.resolve(DanmakuSearchQuery(title = "Test Anime", episode = 1))

        assertIs<DomainResult.Failure>(result)
        assertTrue(writes.isEmpty(), "弹幕源解码失败时用例层不得触发默认源补写")
    }

    @Test
    fun resolve_settingsCancellation_propagates() = runTest {
        val cancellation = CancellationException("cancelled settings read")
        val delegate = FakeDanmakuSettingsRepository()
        val repo = object : DanmakuSettingsRepository by delegate {
            override suspend fun getSources(): List<DanmakuSourceEntry> = throw cancellation
        }
        val useCase = RealDanmakuUseCase(
            providers = listOf(FakeDanmakuProvider(id = "dandanplay")),
            settingsRepository = repo,
        )

        val thrown = assertFailsWith<CancellationException> {
            useCase.resolve(DanmakuSearchQuery(title = "Test Anime", episode = 1))
        }
        assertEquals("cancelled settings read", thrown.message)
    }

    @Test
    fun resolve_providerDirectThrow_isIsolatedAndNotAttributedToSettingsRead() = runTest {
        val secretUrl = "https://private.danmaku.example/search?token=secret-token-123"
        val throwingProvider = object : me.paxton.yanamix.danmaku.api.DanmakuProvider {
            override val id: String = "throwing"
            override val capabilities = me.paxton.yanamix.danmaku.api.DanmakuProviderCapabilities()
            override suspend fun search(
                query: DanmakuSearchQuery,
                address: String?,
            ) = throw IllegalStateException("GET $secretUrl failed with raw body")

            override suspend fun fetch(episodeId: String) = throw IllegalStateException("GET $secretUrl failed")
        }
        val goodProvider = FakeDanmakuProvider(id = "good")
        goodProvider.givenSearchResults("Test Anime", listOf(strongMatch("ep-100", providerId = "good")))
        goodProvider.givenFetchResults("ep-100", listOf(danmakuFixture(id = "g-1", providerId = "good")))

        val recorder = RecordingLogger()
        val useCase = RealDanmakuUseCase(
            providers = listOf(throwingProvider, goodProvider),
            settingsRepository = FakeDanmakuSettingsRepository(
                initialSources = listOf(defaultSource("throwing"), defaultSource("good")),
            ),
            logger = recorder,
        )

        val result = useCase.resolve(DanmakuSearchQuery(title = "Test Anime", episode = 1))

        assertIs<DomainResult.Success<DanmakuResolveOutcome>>(result)
        assertEquals("good", result.value.providerId)
        assertTrue(recorder.messages().none { it.contains("读取弹幕设置失败") }, "provider 直接抛错不得归因于读取弹幕设置失败")
        assertTrue(recorder.messages().none { it.contains(secretUrl) }, "provider 异常日志不得泄露地址或查询参数")
    }

    @Test
    fun search_providerDirectThrow_isolatesSourceWithoutLeakingUrlOrSettingsAttribution() = runTest {
        val secretUrl = "https://private.danmaku.example/search?token=secret-token-456"
        val throwingProvider = object : me.paxton.yanamix.danmaku.api.DanmakuProvider {
            override val id: String = "throwing"
            override val capabilities = me.paxton.yanamix.danmaku.api.DanmakuProviderCapabilities()
            override suspend fun search(
                query: DanmakuSearchQuery,
                address: String?,
            ) = throw IllegalStateException("GET $secretUrl failed")

            override suspend fun fetch(episodeId: String) = throw IllegalStateException("GET $secretUrl failed")
        }
        val goodProvider = FakeDanmakuProvider(id = "good")
        goodProvider.givenSearchResults("Test", listOf(
            DanmakuMatch(episodeId = "g-1", title = "G1", score = 0.9, providerId = "good")
        ))

        val recorder = RecordingLogger()
        val useCase = RealDanmakuUseCase(
            providers = listOf(throwingProvider, goodProvider),
            settingsRepository = FakeDanmakuSettingsRepository(
                initialSources = listOf(defaultSource("throwing"), defaultSource("good")),
            ),
            logger = recorder,
        )

        val result = useCase.search(DanmakuSearchQuery(title = "Test"))

        assertIs<DomainResult.Success<List<DanmakuSourceSearchResult>>>(result)
        val goodResult = result.value.find { it.providerId == "good" }!!
        assertEquals(1, goodResult.matches.size)
        assertEquals(null, goodResult.error)
        val badResult = result.value.find { it.providerId == "throwing" }!!
        val badError = requireNotNull(badResult.error)
        assertTrue(!badError.contains(secretUrl), "返回错误不得泄露地址或查询参数")
        assertTrue(recorder.messages().none { it.contains("读取弹幕设置失败") })
        assertTrue(recorder.messages().none { it.contains(secretUrl) })
    }

    @Test
    fun resolve_allProvidersDirectThrow_returnsSanitizedFailureWithoutSettingsAttribution() = runTest {
        val secretUrl = "https://private.danmaku.example/search?token=secret-all-fail"
        val throwingProvider = object : me.paxton.yanamix.danmaku.api.DanmakuProvider {
            override val id: String = "throwing"
            override val capabilities = me.paxton.yanamix.danmaku.api.DanmakuProviderCapabilities()
            override suspend fun search(query: DanmakuSearchQuery, address: String?) =
                throw IllegalStateException("GET $secretUrl failed")
            override suspend fun fetch(episodeId: String) =
                throw IllegalStateException("GET $secretUrl failed")
        }
        val recorder = RecordingLogger()
        val useCase = RealDanmakuUseCase(
            providers = listOf(throwingProvider),
            settingsRepository = FakeDanmakuSettingsRepository(initialSources = listOf(defaultSource("throwing"))),
            logger = recorder,
        )

        val result = useCase.resolve(DanmakuSearchQuery(title = "Test Anime", episode = 1))

        assertIs<DomainResult.Failure>(result)
        assertTrue(!result.error.message.contains(secretUrl))
        assertTrue(recorder.messages().none { it.contains("读取弹幕设置失败") })
        assertTrue(recorder.messages().none { it.contains(secretUrl) })
    }

    @Test
    fun manualFetchAndCount_providerDirectThrow_returnsSanitizedFailureWithoutSettingsAttribution() = runTest {
        val secretUrl = "https://private.danmaku.example/comment?token=secret-fetch"
        val throwingProvider = object : me.paxton.yanamix.danmaku.api.DanmakuProvider {
            override val id: String = "throwing"
            override val capabilities = me.paxton.yanamix.danmaku.api.DanmakuProviderCapabilities()
            override suspend fun search(query: DanmakuSearchQuery, address: String?) =
                throw IllegalStateException("GET $secretUrl failed")
            override suspend fun fetch(episodeId: String) =
                throw IllegalStateException("GET $secretUrl raw=<secret-body>")
        }
        val recorder = RecordingLogger()
        val useCase = RealDanmakuUseCase(
            providers = listOf(throwingProvider),
            settingsRepository = FakeDanmakuSettingsRepository(initialSources = listOf(defaultSource("throwing"))),
            logger = recorder,
        )

        val fetchResult = useCase.manualFetch(providerId = "throwing", episodeId = "ep-1")
        val countResult = useCase.countDanmaku(providerId = "throwing", episodeId = "ep-1")

        assertIs<DomainResult.Failure>(fetchResult)
        assertIs<DomainResult.Failure>(countResult)
        assertTrue(!fetchResult.error.message.contains(secretUrl))
        assertTrue(!fetchResult.error.message.contains("secret-body"))
        assertTrue(!countResult.error.message.contains(secretUrl))
        assertTrue(recorder.messages().none { it.contains("读取弹幕设置失败") })
        assertTrue(recorder.messages().none { it.contains(secretUrl) })
    }

    @Test
    fun providerDirectCancellation_propagatesAcrossUseCaseMethods() = runTest {
        val cancellingProvider = object : me.paxton.yanamix.danmaku.api.DanmakuProvider {
            override val id: String = "cancelling"
            override val capabilities = me.paxton.yanamix.danmaku.api.DanmakuProviderCapabilities()
            override suspend fun search(query: DanmakuSearchQuery, address: String?) =
                throw CancellationException("provider search cancelled")
            override suspend fun fetch(episodeId: String) =
                throw CancellationException("provider fetch cancelled")
        }
        val useCase = RealDanmakuUseCase(
            providers = listOf(cancellingProvider),
            settingsRepository = FakeDanmakuSettingsRepository(initialSources = listOf(defaultSource("cancelling"))),
        )

        assertFailsWith<CancellationException> {
            useCase.resolve(DanmakuSearchQuery(title = "Test", episode = 1))
        }
        assertFailsWith<CancellationException> {
            useCase.search(DanmakuSearchQuery(title = "Test"))
        }
        assertFailsWith<CancellationException> {
            useCase.manualFetch("cancelling", "ep-1")
        }
        assertFailsWith<CancellationException> {
            useCase.countDanmaku("cancelling", "ep-1")
        }
    }

    @Test
    fun settingsReadFailure_isAttributedToSettingsReadAndSanitized() = runTest {
        val secretDetail = "https://private.danmaku.example/store?token=raw-secret-payload"
        val delegate = FakeDanmakuSettingsRepository(initialSources = listOf(defaultSource("dandanplay")))
        val failingSourcesRepo = object : DanmakuSettingsRepository by delegate {
            override suspend fun getSources(): List<DanmakuSourceEntry> =
                throw IllegalStateException("corrupt store at $secretDetail")
        }
        val failingConfigRepo = object : DanmakuSettingsRepository by delegate {
            override suspend fun getConfig() =
                throw IllegalStateException("corrupt config at $secretDetail")
        }
        val provider = FakeDanmakuProvider(id = "dandanplay").apply {
            givenFetchResults("ep-1", rollingDanmakuList(count = 2))
        }

        val sourcesLogger = RecordingLogger()
        val sourcesResult = RealDanmakuUseCase(listOf(provider), failingSourcesRepo, sourcesLogger)
            .resolve(DanmakuSearchQuery(title = "Test", episode = 1))
        assertIs<DomainResult.Failure>(sourcesResult)
        assertTrue(!sourcesResult.error.message.contains(secretDetail), "设置读取失败返回消息不得泄露原始异常内容")
        assertTrue(sourcesLogger.messages().any { it.contains("读取弹幕设置失败") }, "设置读取失败应归因于读取弹幕设置失败")
        assertTrue(sourcesLogger.messages().none { it.contains(secretDetail) }, "设置读取失败日志不得泄露原始异常内容")

        val configLogger = RecordingLogger()
        val configResult = RealDanmakuUseCase(listOf(provider), failingConfigRepo, configLogger)
            .countDanmaku("dandanplay", "ep-1")
        assertIs<DomainResult.Failure>(configResult)
        assertTrue(!configResult.error.message.contains(secretDetail))
        assertTrue(configLogger.messages().any { it.contains("读取弹幕设置失败") })
        assertTrue(configLogger.messages().none { it.contains(secretDetail) })
    }

    @Test
    fun compatibleEpisodeIdWithQueryParams_redactedAcrossStorageBackedLogsWithoutAlteringFetchId() = runTest {
        val secretHost = "private.danmaku.example"
        val secretQuery = "token=secret-query-99"
        val compatibleAddress = "https://$secretHost/api/v2?$secretQuery"
        val realEpisodeId = "$compatibleAddress|ep-9001"
        val receivedFetchIds = mutableListOf<String>()
        var failFetch = false
        val provider = object : me.paxton.yanamix.danmaku.api.DanmakuProvider {
            override val id: String = "dandanplay-compatible"
            override val capabilities = me.paxton.yanamix.danmaku.api.DanmakuProviderCapabilities()
            override suspend fun search(
                query: DanmakuSearchQuery,
                address: String?,
            ): me.paxton.yanamix.danmaku.api.DanmakuProviderResult<List<DanmakuMatch>> =
                me.paxton.yanamix.danmaku.api.DanmakuProviderResult.Success(
                    listOf(
                        DanmakuMatch(
                            episodeId = realEpisodeId,
                            title = "Test Anime - 第1集",
                            score = 0.95,
                            providerId = id,
                            animeTitle = "Test Anime",
                            episodeNumber = 1,
                        ),
                    ),
                )

            override suspend fun fetch(episodeId: String): me.paxton.yanamix.danmaku.api.DanmakuProviderResult<List<me.paxton.yanamix.danmaku.api.Danmaku>> {
                receivedFetchIds += episodeId
                return if (failFetch) {
                    me.paxton.yanamix.danmaku.api.DanmakuProviderResult.Error(
                        message = "HTTP 502",
                        cause = IllegalStateException("GET $compatibleAddress/comment/ep-9001 failed"),
                    )
                } else {
                    me.paxton.yanamix.danmaku.api.DanmakuProviderResult.Success(rollingDanmakuList(count = 2))
                }
            }
        }
        val entries = java.util.Collections.synchronizedList(mutableListOf<me.paxton.yanamix.platform.api.logging.LogEntry>())
        val sink = object : me.paxton.yanamix.platform.api.logging.LogSink {
            override suspend fun append(entry: me.paxton.yanamix.platform.api.logging.LogEntry) {
                entries += entry
            }
        }
        val noopDelegate = object : AppLogger {
            override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?, context: LogContext?) = Unit
        }
        val storageLogger = me.paxton.yanamix.platform.api.logging.StorageBackedLogger(noopDelegate, sink, this)
        val useCase = RealDanmakuUseCase(
            providers = listOf(provider),
            settingsRepository = FakeDanmakuSettingsRepository(
                initialSources = listOf(
                    DanmakuSourceEntry(
                        providerId = "dandanplay-compatible",
                        name = "私有兼容源",
                        enabled = true,
                        address = compatibleAddress,
                    ),
                ),
            ),
            logger = storageLogger,
        )

        val okManual = useCase.manualFetch("dandanplay-compatible", realEpisodeId)
        assertIs<DomainResult.Success<DanmakuResolveOutcome>>(okManual)
        val okCount = useCase.countDanmaku("dandanplay-compatible", realEpisodeId)
        assertIs<DomainResult.Success<Int>>(okCount)

        failFetch = true
        val failedResolve = useCase.resolve(DanmakuSearchQuery(title = "Test Anime", episode = 1))
        val failedManual = useCase.manualFetch("dandanplay-compatible", realEpisodeId)
        val failedCount = useCase.countDanmaku("dandanplay-compatible", realEpisodeId)
        assertIs<DomainResult.Failure>(failedResolve)
        assertIs<DomainResult.Failure>(failedManual)
        assertIs<DomainResult.Failure>(failedCount)
        assertTrue("502" in failedManual.error.message, "应保留必要状态码信息")

        storageLogger.close()

        assertEquals(
            List(5) { realEpisodeId },
            receivedFetchIds,
            "真实请求语义与 episodeId 不得被脱敏逻辑篡改",
        )
        assertTrue(entries.isNotEmpty())
        entries.forEach { entry ->
            assertTrue(secretHost !in entry.message, "message 不得暴露兼容源地址: ${entry.message}")
            assertTrue(secretQuery !in entry.message, "message 不得暴露查询参数: ${entry.message}")
            val throwable = entry.throwableMessage.orEmpty()
            assertTrue(secretHost !in throwable, "throwableMessage 不得暴露兼容源地址: $throwable")
            assertTrue(secretQuery !in throwable, "throwableMessage 不得暴露查询参数: $throwable")
            val extrasText = entry.context?.extras?.entries?.joinToString { "${it.key}=${it.value}" }.orEmpty()
            assertTrue(secretHost !in extrasText, "extras 不得暴露兼容源地址: $extrasText")
            assertTrue(secretQuery !in extrasText, "extras 不得暴露查询参数: $extrasText")
        }
    }

    @Test
    fun providerReturnedErrorMessageWithAddressSignatureAndRawBody_redactedAcrossAllUseCasePaths() = runTest {
        val secretHost = "private.danmaku.example"
        val secretQuery = "token=review_marker_33"
        val secretSignature = "X-Signature=sig_secret_99"
        val rawBody = """{"secretPayload":"raw-response-body-33"}"""
        val compatibleAddress = "https://$secretHost/api/v2?$secretQuery"
        val realEpisodeId = "$compatibleAddress|ep-9001"
        val receivedFetchIds = mutableListOf<String>()
        var searchMode = "http502"
        var fetchMode = "http502"

        val provider = object : me.paxton.yanamix.danmaku.api.DanmakuProvider {
            override val id: String = "dandanplay-compatible"
            override val capabilities = me.paxton.yanamix.danmaku.api.DanmakuProviderCapabilities()
            override suspend fun search(
                query: DanmakuSearchQuery,
                address: String?,
            ): me.paxton.yanamix.danmaku.api.DanmakuProviderResult<List<DanmakuMatch>> = when (searchMode) {
                "http502" -> me.paxton.yanamix.danmaku.api.DanmakuProviderResult.Error(
                    message = "HTTP 502 while fetching $compatibleAddress $secretSignature body=$rawBody",
                    cause = IllegalStateException("GET $compatibleAddress/search/anime failed"),
                )
                "transport" -> me.paxton.yanamix.danmaku.api.DanmakuProviderResult.Error(
                    message = "GET $compatibleAddress failed $secretSignature $rawBody",
                    cause = IllegalStateException("GET $compatibleAddress failed"),
                )
                else -> me.paxton.yanamix.danmaku.api.DanmakuProviderResult.Success(
                    listOf(
                        DanmakuMatch(
                            episodeId = realEpisodeId,
                            title = "Test Anime - 第1集",
                            score = 0.95,
                            providerId = id,
                            animeTitle = "Test Anime",
                            episodeNumber = 1,
                        ),
                    ),
                )
            }

            override suspend fun fetch(
                episodeId: String,
            ): me.paxton.yanamix.danmaku.api.DanmakuProviderResult<List<me.paxton.yanamix.danmaku.api.Danmaku>> {
                receivedFetchIds += episodeId
                return when (fetchMode) {
                    "http502" -> me.paxton.yanamix.danmaku.api.DanmakuProviderResult.Error(
                        message = "HTTP 502 while fetching $compatibleAddress $secretSignature body=$rawBody",
                        cause = IllegalStateException("GET $compatibleAddress/comment/ep-9001 failed"),
                    )
                    else -> me.paxton.yanamix.danmaku.api.DanmakuProviderResult.Error(
                        message = "GET $compatibleAddress/comment failed $secretSignature $rawBody",
                        cause = IllegalStateException("GET $compatibleAddress/comment failed"),
                    )
                }
            }
        }

        val entries = java.util.Collections.synchronizedList(mutableListOf<me.paxton.yanamix.platform.api.logging.LogEntry>())
        val sink = object : me.paxton.yanamix.platform.api.logging.LogSink {
            override suspend fun append(entry: me.paxton.yanamix.platform.api.logging.LogEntry) {
                entries += entry
            }
        }
        val noopDelegate = object : AppLogger {
            override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?, context: LogContext?) = Unit
        }
        val storageLogger = me.paxton.yanamix.platform.api.logging.StorageBackedLogger(noopDelegate, sink, this)
        val useCase = RealDanmakuUseCase(
            providers = listOf(provider),
            settingsRepository = FakeDanmakuSettingsRepository(
                initialSources = listOf(
                    DanmakuSourceEntry(
                        providerId = "dandanplay-compatible",
                        name = "私有兼容源",
                        enabled = true,
                        address = compatibleAddress,
                    ),
                ),
            ),
            logger = storageLogger,
        )

        // 1. search 返回 Error（含 HTTP 502 + 地址/签名/响应原文，结果经 active.error 进面板）
        searchMode = "http502"
        val searchHttpResult = useCase.search(DanmakuSearchQuery(title = "Test Anime", episode = 1))
        assertIs<DomainResult.Success<List<DanmakuSourceSearchResult>>>(searchHttpResult)
        val searchHttpError = requireNotNull(searchHttpResult.value.single().error)
        assertTrue("502" in searchHttpError, "search 源级错误应保留 HTTP 状态码: $searchHttpError")

        // 2. search 返回 Error（传输异常，无状态码）
        searchMode = "transport"
        val searchTransportResult = useCase.search(DanmakuSearchQuery(title = "Test Anime", episode = 1))
        assertIs<DomainResult.Success<List<DanmakuSourceSearchResult>>>(searchTransportResult)
        val searchTransportError = requireNotNull(searchTransportResult.value.single().error)
        assertTrue("IllegalStateException" in searchTransportError, "search 传输错误应保留异常分类: $searchTransportError")

        // 3. resolve 搜索阶段返回 Error
        val resolveSearchFailed = useCase.resolve(DanmakuSearchQuery(title = "Test Anime", episode = 1))
        assertIs<DomainResult.Failure>(resolveSearchFailed)

        // 4. resolve 拉取阶段、manualFetch、countDanmaku 返回带地址/签名/响应原文的 HTTP 502 Error
        searchMode = "ok"
        fetchMode = "http502"
        val resolveFetchFailed = useCase.resolve(DanmakuSearchQuery(title = "Test Anime", episode = 1))
        val failedManual = useCase.manualFetch("dandanplay-compatible", realEpisodeId)
        val failedCount = useCase.countDanmaku("dandanplay-compatible", realEpisodeId)
        assertIs<DomainResult.Failure>(resolveFetchFailed)
        assertIs<DomainResult.Failure>(failedManual)
        assertIs<DomainResult.Failure>(failedCount)
        assertTrue("502" in resolveFetchFailed.error.message, "resolve 拉取失败应保留 HTTP 状态码: ${resolveFetchFailed.error.message}")
        assertTrue("502" in failedManual.error.message, "manualFetch 应保留 HTTP 状态码: ${failedManual.error.message}")
        assertTrue("502" in failedCount.error.message, "countDanmaku 应保留 HTTP 状态码: ${failedCount.error.message}")

        // 5. manualFetch / countDanmaku 返回传输异常 Error
        fetchMode = "transport"
        val failedManualTransport = useCase.manualFetch("dandanplay-compatible", realEpisodeId)
        assertIs<DomainResult.Failure>(failedManualTransport)
        assertTrue(
            "IllegalStateException" in failedManualTransport.error.message,
            "manualFetch 传输失败应保留异常分类: ${failedManualTransport.error.message}",
        )

        storageLogger.close()

        assertEquals(
            List(4) { realEpisodeId },
            receivedFetchIds,
            "真实 fetch episodeId 不得被脱敏逻辑篡改",
        )

        val sensitiveMarkers = listOf(secretHost, secretQuery, "sig_secret_99", "raw-response-body-33")
        val domainOutputs = listOf(
            "search.http502" to searchHttpError,
            "search.transport" to searchTransportError,
            "resolve.search" to resolveSearchFailed.error.message,
            "resolve.fetch" to resolveFetchFailed.error.message,
            "manualFetch.http502" to failedManual.error.message,
            "countDanmaku.http502" to failedCount.error.message,
            "manualFetch.transport" to failedManualTransport.error.message,
        )
        for ((label, text) in domainOutputs) {
            for (marker in sensitiveMarkers) {
                assertTrue(marker !in text, "$label 返回错误不得泄露 $marker: $text")
            }
        }
        assertTrue(entries.isNotEmpty())
        entries.forEach { entry ->
            val throwable = entry.throwableMessage.orEmpty()
            val extrasText = entry.context?.extras?.entries?.joinToString { "${it.key}=${it.value}" }.orEmpty()
            for (marker in sensitiveMarkers) {
                assertTrue(marker !in entry.message, "日志 message 不得泄露 $marker: ${entry.message}")
                assertTrue(marker !in throwable, "日志 throwableMessage 不得泄露 $marker: $throwable")
                assertTrue(marker !in extrasText, "日志 extras 不得泄露 $marker: $extrasText")
            }
        }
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
        assertTrue(
            recorder.messages().any { it.contains("source-1") && it.contains("IllegalStateException") },
            "直接抛出的异常应以 Warning 日志保留脱敏异常类型，不得静默吞掉: ${recorder.messages()}",
        )
        assertTrue(recorder.messages().none { it.contains("source-1 crashed") }, "日志不得泄露原始异常 message")
        assertTrue(recorder.causes().isEmpty(), "provider 异常日志不得携带原始 cause 以免泄露敏感信息")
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
        assertEquals("Provider failed (IllegalStateException)", result.value[0].error)
        assertTrue(result.value[0].matches.isEmpty())
        assertEquals(null, result.value[1].error)
        assertEquals(listOf("s2-1"), result.value[1].matches.map { it.episodeId })
        assertEquals(null, result.value[2].error)
        assertEquals(listOf("s3-1"), result.value[2].matches.map { it.episodeId })
        assertFalse(source2.wasCancelled, "source-1 抛异常不得取消兄弟源 source-2")
        assertFalse(source3.wasCancelled, "source-1 抛异常不得取消兄弟源 source-3")
        assertEquals(150L, elapsed)
        assertTrue(
            recorder.messages().any { it.contains("source-1") && it.contains("IllegalStateException") },
            "直接抛出的异常应以 Warning 日志保留脱敏异常类型: ${recorder.messages()}",
        )
        assertTrue(recorder.messages().none { it.contains("source-1 crashed") }, "日志不得泄露原始异常 message")
        assertTrue(recorder.causes().isEmpty(), "provider 异常日志不得携带原始 cause 以免泄露敏感信息")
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
        private val entries = mutableListOf<Pair<String, LogContext?>>()
        private val loggedCauses = mutableListOf<Throwable?>()

        override fun log(
            level: LogLevel,
            tag: String,
            message: String,
            cause: Throwable?,
            context: LogContext?,
        ) {
            entries += ("$message | ${cause?.message.orEmpty()}" to context)
            loggedCauses += cause
        }

        /** 本次记录到的全部非空 operation，按记录顺序。 */
        fun operations(): List<String> = entries.mapNotNull { it.second?.operation }

        fun messages(): List<String> = entries.map { it.first }

        /** 本次记录到的全部非空 cause，按记录顺序。 */
        fun causes(): List<Throwable> = loggedCauses.filterNotNull()
    }
}
