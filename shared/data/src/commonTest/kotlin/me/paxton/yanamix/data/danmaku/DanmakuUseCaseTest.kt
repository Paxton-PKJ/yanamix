package me.paxton.yanamix.data.danmaku

import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.danmaku.api.Danmaku
import me.paxton.yanamix.danmaku.api.DanmakuMatch
import me.paxton.yanamix.danmaku.api.DanmakuProviderResult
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
        blocklist: List<BlocklistEntry> = emptyList(),
    ): RealDanmakuUseCase = RealDanmakuUseCase(
        providers = providers.toList(),
        settingsRepository = FakeDanmakuSettingsRepository(
            initialBlocklist = blocklist,
        ),
    )

    @Test
    fun resolve_singleProvider_returnsMatchedDanmaku() = runTest {
        val provider = FakeDanmakuProvider(id = "dandanplay")
        provider.givenSearchResults("Test Anime", listOf(
            DanmakuMatch(episodeId = "ep-100", title = "Test Anime 01", score = 0.95)
        ))
        provider.givenFetchResults("ep-100", rollingDanmakuList(count = 5))

        val useCase = createUseCase(provider)
        val query = DanmakuSearchQuery(title = "Test Anime", episode = 1, duration = 24.minutes)
        val result = useCase.resolve(query)

        assertIs<DomainResult.Success<List<Danmaku>>>(result)
        assertEquals(5, result.value.size)
    }

    @Test
    fun resolve_multipleProviders_mergesDanmaku() = runTest {
        val provider1 = FakeDanmakuProvider(id = "provider-a")
        provider1.givenSearchResults("Test Anime", listOf(
            DanmakuMatch(episodeId = "ep-100", title = "Test Anime 01", score = 0.95)
        ))
        provider1.givenFetchResults("ep-100", listOf(
            danmakuFixture(id = "a-1", providerId = "provider-a")
        ))

        val provider2 = FakeDanmakuProvider(id = "provider-b")
        provider2.givenSearchResults("Test Anime", listOf(
            DanmakuMatch(episodeId = "ep-100", title = "Test Anime 01", score = 0.90)
        ))
        provider2.givenFetchResults("ep-100", listOf(
            danmakuFixture(id = "b-1", providerId = "provider-b")
        ))

        val useCase = createUseCase(provider1, provider2)
        val query = DanmakuSearchQuery(title = "Test Anime", episode = 1)
        val result = useCase.resolve(query)

        assertIs<DomainResult.Success<List<Danmaku>>>(result)
        assertEquals(2, result.value.size)
        assertTrue(result.value.any { it.providerId == "provider-a" })
        assertTrue(result.value.any { it.providerId == "provider-b" })
    }

    @Test
    fun resolve_providerSearchFails_isolatesFailure() = runTest {
        val goodProvider = FakeDanmakuProvider(id = "good")
        goodProvider.givenSearchResults("Test Anime", listOf(
            DanmakuMatch(episodeId = "ep-100", title = "Test Anime 01", score = 0.95)
        ))
        goodProvider.givenFetchResults("ep-100", listOf(
            danmakuFixture(id = "g-1", providerId = "good")
        ))

        val badProvider = FakeDanmakuProvider(id = "bad")
        badProvider.givenSearchError("Network timeout")

        val useCase = createUseCase(goodProvider, badProvider)
        val query = DanmakuSearchQuery(title = "Test Anime", episode = 1)
        val result = useCase.resolve(query)

        assertIs<DomainResult.Success<List<Danmaku>>>(result)
        assertEquals(1, result.value.size)
        assertEquals("good", result.value[0].providerId)
    }

    @Test
    fun resolve_allProvidersFail_returnsFailure() = runTest {
        val badProvider = FakeDanmakuProvider(id = "bad")
        badProvider.givenSearchError("Network timeout")

        val useCase = createUseCase(badProvider)
        val query = DanmakuSearchQuery(title = "Test Anime", episode = 1)
        val result = useCase.resolve(query)

        assertIs<DomainResult.Failure>(result)
        assertIs<DomainError.ExternalFailure>(result.error)
    }

    @Test
    fun resolve_filtersBlockedKeywords() = runTest {
        val provider = FakeDanmakuProvider(id = "dandanplay")
        provider.givenSearchResults("Test Anime", listOf(
            DanmakuMatch(episodeId = "ep-100", title = "Test Anime 01", score = 0.95)
        ))
        provider.givenFetchResults("ep-100", listOf(
            danmakuFixture(id = "ok", text = "Hello world"),
            danmakuFixture(id = "blocked", text = "This has badword in it"),
            danmakuFixture(id = "also-ok", text = "Normal comment"),
        ))

        val useCase = createUseCase(provider, blocklist = listOf(BlocklistEntry(pattern = "badword")))
        val query = DanmakuSearchQuery(title = "Test Anime", episode = 1)
        val result = useCase.resolve(query)

        assertIs<DomainResult.Success<List<Danmaku>>>(result)
        assertEquals(2, result.value.size)
        assertTrue(result.value.none { it.text.contains("badword") })
    }

    @Test
    fun resolve_noMatchFound_returnsEmpty() = runTest {
        val provider = FakeDanmakuProvider(id = "dandanplay")

        val useCase = createUseCase(provider)
        val query = DanmakuSearchQuery(title = "Unknown Anime", episode = 1)
        val result = useCase.resolve(query)

        assertIs<DomainResult.Success<List<Danmaku>>>(result)
        assertTrue(result.value.isEmpty())
    }

    @Test
    fun manualFetch_returnsProviderDanmaku() = runTest {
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
