package me.paxton.yanamix.data.media

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.datasource.api.DatasourceAuthRequest
import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.datasource.api.DatasourceAuthState
import me.paxton.yanamix.datasource.api.DatasourceCapabilities
import me.paxton.yanamix.datasource.api.DatasourceConnectionRequest
import me.paxton.yanamix.datasource.api.DatasourceError
import me.paxton.yanamix.datasource.api.DatasourceId
import me.paxton.yanamix.datasource.api.DatasourceIdentity
import me.paxton.yanamix.datasource.api.DatasourceKind
import me.paxton.yanamix.datasource.api.DatasourcePlayback
import me.paxton.yanamix.datasource.api.DatasourcePlaybackRequest
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.api.DatasourceUser
import me.paxton.yanamix.datasource.api.MediaDatasource
import me.paxton.yanamix.datasource.api.PagedResult
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.error.isSuperseded
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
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

class SearchFilterOptionsCacheTest {
    private val serverId = ServerId("server-1")

    private fun testSession(
        userId: String = "user-1",
        token: String = "token-1",
        baseUrl: String = "https://example.test",
    ): DatasourceAuthSession = DatasourceAuthSession(
        sessionId = "session-$userId",
        serverId = serverId,
        serverUrl = baseUrl,
        user = DatasourceUser(UserId(userId), "User $userId"),
        authState = DatasourceAuthState.Authenticated,
        accessToken = token,
    )

    @Test
    fun cachesFreshResultAndRefreshesWhenStaleOrEvicted() = runTest {
        var now = 1_000L
        var calls = 0
        val session = testSession()
        val datasource = StubFilterOptionsDatasource { _, _ ->
            calls += 1
            DatasourceResult.Success(SearchFilterOptions(years = listOf(2020 + calls)))
        }
        val cache = SearchFilterOptionsCache(
            datasource = datasource,
            refreshScope = backgroundScope,
            clock = { now },
            cacheMaxAgeMs = 10_000L,
            readSession = { session },
        )

        val first = assertIs<DomainResult.Success<SearchFilterOptions>>(
            cache.load(SearchFilterOptionsQuery(serverId)),
        )
        assertEquals(listOf(2021), first.value.years)
        assertEquals(1, calls)

        // Within maxAge: hits memory cache without calling datasource.
        now += 5_000L
        val second = assertIs<DomainResult.Success<SearchFilterOptions>>(
            cache.load(SearchFilterOptionsQuery(serverId)),
        )
        assertEquals(listOf(2021), second.value.years)
        assertEquals(1, calls)

        // Past maxAge: refreshes from datasource.
        now += 5_000L
        val third = assertIs<DomainResult.Success<SearchFilterOptions>>(
            cache.load(SearchFilterOptionsQuery(serverId)),
        )
        assertEquals(listOf(2022), third.value.years)
        assertEquals(2, calls)

        // Explicit evict clears fresh entry and forces refresh.
        cache.evict(serverId)
        val fourth = assertIs<DomainResult.Success<SearchFilterOptions>>(
            cache.load(SearchFilterOptionsQuery(serverId)),
        )
        assertEquals(listOf(2023), fourth.value.years)
        assertEquals(3, calls)
    }

    @Test
    fun deduplicatesConcurrentCallersForSameSessionKey() = runTest {
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<DatasourceResult<SearchFilterOptions>>()
        var calls = 0
        val session = testSession()
        val datasource = StubFilterOptionsDatasource { _, _ ->
            calls += 1
            started.complete(Unit)
            gate.await()
        }
        val cache = SearchFilterOptionsCache(
            datasource = datasource,
            refreshScope = backgroundScope,
            clock = { 1_000L },
            cacheMaxAgeMs = 60_000L,
            readSession = { session },
        )

        val first = async { cache.load(SearchFilterOptionsQuery(serverId)) }
        started.await()
        val second = async { cache.load(SearchFilterOptionsQuery(serverId)) }
        runCurrent()
        assertEquals(1, calls)

        gate.complete(DatasourceResult.Success(SearchFilterOptions(years = listOf(2024))))
        val r1 = assertIs<DomainResult.Success<SearchFilterOptions>>(first.await())
        val r2 = assertIs<DomainResult.Success<SearchFilterOptions>>(second.await())
        assertEquals(listOf(2024), r1.value.years)
        assertEquals(listOf(2024), r2.value.years)
        assertEquals(1, calls)
    }

    @Test
    fun sessionChangeMidFetchReturnsSupersededFailureAndDoesNotPolluteCache() = runTest {
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<DatasourceResult<SearchFilterOptions>>()
        var activeSession: DatasourceAuthSession? = testSession(userId = "user-1", token = "token-1")
        var calls = 0
        val datasource = StubFilterOptionsDatasource { _, _ ->
            calls += 1
            if (calls == 1) {
                started.complete(Unit)
                gate.await()
            } else {
                DatasourceResult.Success(SearchFilterOptions(years = listOf(2025)))
            }
        }
        val cache = SearchFilterOptionsCache(
            datasource = datasource,
            refreshScope = backgroundScope,
            clock = { 1_000L },
            cacheMaxAgeMs = 60_000L,
            readSession = { activeSession },
        )

        val first = async { cache.load(SearchFilterOptionsQuery(serverId)) }
        started.await()
        activeSession = testSession(userId = "user-2", token = "token-2")
        gate.complete(DatasourceResult.Success(SearchFilterOptions(years = listOf(1999))))

        val failure = assertIs<DomainResult.Failure>(first.await())
        assertTrue(failure.error.isSuperseded)

        val second = assertIs<DomainResult.Success<SearchFilterOptions>>(
            cache.load(SearchFilterOptionsQuery(serverId)),
        )
        assertEquals(listOf(2025), second.value.years)
        assertEquals(2, calls)
    }

    @Test
    fun missingSessionReturnsUnauthorizedWithoutCallingDatasource() = runTest {
        var calls = 0
        val cache = SearchFilterOptionsCache(
            datasource = StubFilterOptionsDatasource { _, _ ->
                calls += 1
                DatasourceResult.Success(SearchFilterOptions())
            },
            refreshScope = backgroundScope,
            clock = { 1_000L },
            cacheMaxAgeMs = 60_000L,
            readSession = { null },
        )

        val result = assertIs<DomainResult.Failure>(cache.load(SearchFilterOptionsQuery(serverId)))
        assertIs<DomainError.Unauthorized>(result.error)
        assertEquals(0, calls)
    }
}

private class StubFilterOptionsDatasource(
    private val onSearchFilterOptions: suspend (DatasourceAuthSession, SearchFilterOptionsQuery) -> DatasourceResult<SearchFilterOptions>,
) : MediaDatasource {
    override val identity = DatasourceIdentity(DatasourceId("stub"), DatasourceKind.MediaServer, "Stub")
    override val capabilities: DatasourceCapabilities = DatasourceCapabilities()

    private fun <T> unsupported(): DatasourceResult<T> =
        DatasourceResult.Failure(DatasourceError.Unsupported("unused"))

    override suspend fun testConnection(request: DatasourceConnectionRequest) = unsupported<Unit>()
    override suspend fun authenticate(request: DatasourceAuthRequest) = unsupported<DatasourceAuthSession>()
    override suspend fun restoreSession(session: DatasourceAuthSession) = DatasourceResult.Success(session)
    override suspend fun logout(session: DatasourceAuthSession) = DatasourceResult.Success(Unit)
    override suspend fun libraries(session: DatasourceAuthSession, query: LibraryQuery) = unsupported<List<LibrarySummary>>()
    override suspend fun latest(session: DatasourceAuthSession, query: MediaQuery) = unsupported<PagedResult<MediaItem>>()
    override suspend fun browse(session: DatasourceAuthSession, query: MediaQuery) = unsupported<PagedResult<MediaItem>>()
    override suspend fun details(session: DatasourceAuthSession, ref: MediaRef) = unsupported<MediaDetail>()
    override suspend fun personDetails(session: DatasourceAuthSession, ref: PersonRef) = unsupported<me.paxton.yanamix.domain.media.PersonDetail>()
    override suspend fun search(session: DatasourceAuthSession, query: SearchQuery) = unsupported<PagedResult<MediaItem>>()
    override suspend fun searchSuggestions(session: DatasourceAuthSession, query: SearchSuggestionQuery) = unsupported<List<SearchSuggestion>>()
    override suspend fun searchFilterOptions(
        session: DatasourceAuthSession,
        query: SearchFilterOptionsQuery,
    ): DatasourceResult<SearchFilterOptions> = onSearchFilterOptions(session, query)
    override suspend fun genres(session: DatasourceAuthSession, query: GenreQuery) = unsupported<List<Genre>>()
    override suspend fun tags(session: DatasourceAuthSession, query: TagQuery) = unsupported<List<Tag>>()
    override suspend fun watchHistory(session: DatasourceAuthSession, query: MediaQuery) = unsupported<PagedResult<MediaItem>>()
    override suspend fun favorites(session: DatasourceAuthSession, query: MediaQuery) = unsupported<PagedResult<SearchResult>>()
    override suspend fun setFavorite(session: DatasourceAuthSession, ref: MediaRef, favorite: Boolean) = unsupported<Unit>()
    override suspend fun playback(session: DatasourceAuthSession, request: DatasourcePlaybackRequest) = unsupported<DatasourcePlayback>()
    override fun playbackReporter(session: DatasourceAuthSession): me.paxton.yanamix.datasource.api.DatasourcePlaybackReporter? = null
}
