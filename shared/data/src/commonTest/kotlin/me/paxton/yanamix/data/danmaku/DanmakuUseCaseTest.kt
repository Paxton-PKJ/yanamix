package me.paxton.yanamix.data.danmaku

import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.danmaku.api.Danmaku
import me.paxton.yanamix.danmaku.api.DanmakuMatch
import me.paxton.yanamix.danmaku.api.DanmakuSearchQuery
import me.paxton.yanamix.danmaku.testing.FakeDanmakuProvider
import me.paxton.yanamix.danmaku.testing.danmakuFixture
import me.paxton.yanamix.danmaku.testing.rollingDanmakuList
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes

class DanmakuUseCaseTest {

    private fun createUseCase(
        vararg providers: FakeDanmakuProvider,
        sources: List<DanmakuSourceEntry> = providers.map { defaultSource(it.id) },
        blocklist: List<BlocklistEntry> = emptyList(),
    ): RealDanmakuUseCase = RealDanmakuUseCase(
        providers = providers.toList(),
        settingsRepository = FakeDanmakuSettingsRepository(
            initialSources = sources,
            initialBlocklist = blocklist,
        ),
    )

    private fun defaultSource(providerId: String) = DanmakuSourceEntry(
        providerId = providerId,
        name = providerId,
        enabled = true,
    )

    @Test
    fun resolve_singleSource_returnsMatchedDanmaku() = runTest {
        val provider = FakeDanmakuProvider(id = "dandanplay")
        provider.givenSearchResults("Test Anime", listOf(
            DanmakuMatch(episodeId = "ep-100", title = "Test Anime 01", score = 0.95, providerId = "dandanplay")
        ))
        provider.givenFetchResults("ep-100", rollingDanmakuList(count = 5))

        val useCase = createUseCase(provider)
        val query = DanmakuSearchQuery(title = "Test Anime", episode = 1, duration = 24.minutes)
        val result = useCase.resolve(query)

        assertIs<DomainResult.Success<List<Danmaku>>>(result)
        assertEquals(5, result.value.size)
    }

    @Test
    fun resolve_algorithmB_picksFirstSourceWithMatch() = runTest {
        // 算法 B（ADR-0032）：按源顺序，第一个有匹配的源胜出，只从该源 fetch，不合并多源。
        val providerA = FakeDanmakuProvider(id = "source-a")
        providerA.givenSearchResults("Test Anime", listOf(
            DanmakuMatch(episodeId = "a-100", title = "Test Anime 01", score = 0.9, providerId = "source-a")
        ))
        providerA.givenFetchResults("a-100", listOf(danmakuFixture(id = "a-1", providerId = "source-a")))

        val providerB = FakeDanmakuProvider(id = "source-b")
        providerB.givenSearchResults("Test Anime", listOf(
            DanmakuMatch(episodeId = "b-100", title = "Test Anime 01", score = 0.99, providerId = "source-b")
        ))
        providerB.givenFetchResults("b-100", listOf(danmakuFixture(id = "b-1", providerId = "source-b")))

        // source-a 排在 source-b 之前，即使 b 的 score 更高，也只用 a。
        val useCase = createUseCase(providerA, providerB, sources = listOf(defaultSource("source-a"), defaultSource("source-b")))
        val query = DanmakuSearchQuery(title = "Test Anime", episode = 1)
        val result = useCase.resolve(query)

        assertIs<DomainResult.Success<List<Danmaku>>>(result)
        assertEquals(1, result.value.size)
        assertEquals("source-a", result.value[0].providerId)
        // source-b 不应被 fetch。
        assertTrue(providerB.fetchCalls.isEmpty())
    }

    @Test
    fun resolve_skipsEmptySourceFallsToNext() = runTest {
        val emptyProvider = FakeDanmakuProvider(id = "empty-source")
        // 无 search 结果（返回空）
        val goodProvider = FakeDanmakuProvider(id = "good-source")
        goodProvider.givenSearchResults("Test Anime", listOf(
            DanmakuMatch(episodeId = "g-100", title = "Test Anime 01", score = 0.9, providerId = "good-source")
        ))
        goodProvider.givenFetchResults("g-100", listOf(danmakuFixture(id = "g-1", providerId = "good-source")))

        val useCase = createUseCase(emptyProvider, goodProvider,
            sources = listOf(defaultSource("empty-source"), defaultSource("good-source")))
        val result = useCase.resolve(DanmakuSearchQuery(title = "Test Anime", episode = 1))

        assertIs<DomainResult.Success<List<Danmaku>>>(result)
        assertEquals("good-source", result.value[0].providerId)
    }

    @Test
    fun resolve_providerSearchFails_isolatesFailure() = runTest {
        val goodProvider = FakeDanmakuProvider(id = "good")
        goodProvider.givenSearchResults("Test Anime", listOf(
            DanmakuMatch(episodeId = "ep-100", title = "Test Anime 01", score = 0.95, providerId = "good")
        ))
        goodProvider.givenFetchResults("ep-100", listOf(danmakuFixture(id = "g-1", providerId = "good")))

        val badProvider = FakeDanmakuProvider(id = "bad")
        badProvider.givenSearchError("Network timeout")

        // bad 排在 good 之前：bad 失败后继续 good。
        val useCase = createUseCase(badProvider, goodProvider,
            sources = listOf(defaultSource("bad"), defaultSource("good")))
        val result = useCase.resolve(DanmakuSearchQuery(title = "Test Anime", episode = 1))

        assertIs<DomainResult.Success<List<Danmaku>>>(result)
        assertEquals(1, result.value.size)
        assertEquals("good", result.value[0].providerId)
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
    fun resolve_filtersBlockedKeywords() = runTest {
        val provider = FakeDanmakuProvider(id = "dandanplay")
        provider.givenSearchResults("Test Anime", listOf(
            DanmakuMatch(episodeId = "ep-100", title = "Test Anime 01", score = 0.95, providerId = "dandanplay")
        ))
        provider.givenFetchResults("ep-100", listOf(
            danmakuFixture(id = "ok", text = "Hello world"),
            danmakuFixture(id = "blocked", text = "This has badword in it"),
            danmakuFixture(id = "also-ok", text = "Normal comment"),
        ))

        val useCase = createUseCase(provider, blocklist = listOf(BlocklistEntry(pattern = "badword")))
        val result = useCase.resolve(DanmakuSearchQuery(title = "Test Anime", episode = 1))

        assertIs<DomainResult.Success<List<Danmaku>>>(result)
        assertEquals(2, result.value.size)
        assertTrue(result.value.none { it.text.contains("badword") })
    }

    @Test
    fun resolve_noMatchFound_returnsEmpty() = runTest {
        val provider = FakeDanmakuProvider(id = "dandanplay")
        // 无 search 结果

        val useCase = createUseCase(provider)
        val result = useCase.resolve(DanmakuSearchQuery(title = "Unknown Anime", episode = 1))

        assertIs<DomainResult.Success<List<Danmaku>>>(result)
        assertTrue(result.value.isEmpty())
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

        assertIs<DomainResult.Success<List<Danmaku>>>(result)
        assertEquals(8, result.value.size)
    }

    @Test
    fun manualFetch_unknownProvider_returnsFailure() = runTest {
        val useCase = createUseCase(FakeDanmakuProvider(id = "dandanplay"))

        val result = useCase.manualFetch(providerId = "nonexistent", episodeId = "ep-1")

        assertIs<DomainResult.Failure>(result)
        assertIs<DomainError.NotFound>(result.error)
    }
}
