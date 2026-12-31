package me.paxton.yanamix.data.media

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import java.util.concurrent.atomic.AtomicInteger
import me.paxton.yanamix.data.cache.SqlCacheLifecycle
import me.paxton.yanamix.data.cache.YanamixCache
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
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.MediaId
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
import me.paxton.yanamix.domain.media.PersonDetail
import me.paxton.yanamix.domain.media.SearchFilterOptions
import me.paxton.yanamix.domain.media.SearchFilterOptionsQuery
import me.paxton.yanamix.domain.media.SearchQuery
import me.paxton.yanamix.domain.media.SearchResult
import me.paxton.yanamix.domain.media.SearchSuggestion
import me.paxton.yanamix.domain.media.SearchSuggestionQuery
import me.paxton.yanamix.domain.media.Tag
import me.paxton.yanamix.domain.media.TagQuery

class LibraryAttributionResolverTest {
    private val serverId = ServerId("server-1")
    private val userId = UserId("user-1")

    private fun testSession(token: String = "token-1"): DatasourceAuthSession = DatasourceAuthSession(
        sessionId = "session-user-1",
        serverId = serverId,
        serverUrl = "https://example.test",
        user = DatasourceUser(userId, "User"),
        authState = DatasourceAuthState.Authenticated,
        accessToken = token,
    )

    private fun newResolver(
        datasource: MediaDatasource,
        concurrency: Int = 2,
        readSession: suspend (ServerId) -> DatasourceAuthSession? = { testSession() },
    ): Pair<LibraryAttributionResolver, SqlCacheLifecycle> {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(driver)
        val lifecycle = SqlCacheLifecycle(YanamixCache(driver))
        val commits = MediaCacheCommitPipeline(
            sqlCacheLifecycle = lifecycle,
            inFlightCoordinator = CacheInFlightCoordinator(),
            monotonicClock = { 1_000L },
            logger = null,
            readSession = readSession,
        )
        val resolver = LibraryAttributionResolver(
            datasource = datasource,
            sqlCacheLifecycle = lifecycle,
            commits = commits,
            clock = { 1_000L },
            storageContext = EmptyCoroutineContext,
            attributionResolveConcurrency = concurrency,
            readSession = readSession,
        )
        return resolver to lifecycle
    }

    @Test
    fun resolvesCachedAttributionsAcrossChunksWithoutDatasourceFallback() = runTest {
        var datasourceCalls = 0
        val datasource = StubAttributionDatasource { _, _ ->
            datasourceCalls += 1
            DatasourceResult.Success(LibraryId("remote-lib"))
        }
        val (resolver, _) = newResolver(datasource)

        // Seed more items than ATTRIBUTION_QUERY_CHUNK_SIZE (500) to exercise chunked lookup.
        val count = CachingMediaRepository.ATTRIBUTION_QUERY_CHUNK_SIZE + 25
        val entries = (1..count).associate { idx ->
            MediaId("item-$idx") to LibraryId("lib-${idx % 3}")
        }
        resolver.cacheItemLibraryAttribution(serverId, entries)

        val resolved = assertIs<DomainResult.Success<Map<MediaId, DomainResult<LibraryId?>>>>(
            resolver.resolveItemLibraryIds(serverId, entries.keys),
        )
        assertEquals(0, datasourceCalls)
        assertEquals(count, resolved.value.size)
        entries.forEach { (itemId, expectedLib) ->
            val itemResult = assertIs<DomainResult.Success<LibraryId?>>(resolved.value[itemId])
            assertEquals(expectedLib, itemResult.value)
        }
    }

    @Test
    fun fallsBackToDatasourceWithBoundedConcurrencyAndCachesDiscoveredResults() = runTest {
        val inFlight = AtomicInteger(0)
        val maxInFlight = AtomicInteger(0)
        val datasourceCalls = AtomicInteger(0)
        val datasource = StubAttributionDatasource { _, ref ->
            datasourceCalls.incrementAndGet()
            val current = inFlight.incrementAndGet()
            maxInFlight.updateAndGet { prev -> maxOf(prev, current) }
            delay(10)
            inFlight.decrementAndGet()
            DatasourceResult.Success(LibraryId("lib-for-${ref.mediaId.value}"))
        }
        val (resolver, _) = newResolver(datasource, concurrency = 2)

        val ids = (1..6).map { MediaId("item-$it") }.toSet()
        val first = assertIs<DomainResult.Success<Map<MediaId, DomainResult<LibraryId?>>>>(
            resolver.resolveItemLibraryIds(serverId, ids),
        )
        assertEquals(6, datasourceCalls.get())
        assertTrue(maxInFlight.get() <= 2, "Expected bounded concurrency <= 2, got ${maxInFlight.get()}")
        ids.forEach { id ->
            val itemResult = assertIs<DomainResult.Success<LibraryId?>>(first.value[id])
            assertEquals(LibraryId("lib-for-${id.value}"), itemResult.value)
        }

        // Second resolve hits SQLite attribution cache with zero datasource calls.
        val second = assertIs<DomainResult.Success<LibraryId?>>(
            resolver.resolveItemLibraryId(MediaRef(serverId, MediaId("item-1"))),
        )
        assertEquals(LibraryId("lib-for-item-1"), second.value)
        assertEquals(6, datasourceCalls.get())
    }

    @Test
    fun returnsUnauthorizedWhenSessionIsMissing() = runTest {
        val datasource = StubAttributionDatasource { _, _ -> DatasourceResult.Success(null) }
        val (resolver, _) = newResolver(datasource, readSession = { null })

        val single = assertIs<DomainResult.Failure>(
            resolver.resolveItemLibraryId(MediaRef(serverId, MediaId("item-1"))),
        )
        assertIs<DomainError.Unauthorized>(single.error)

        val batch = assertIs<DomainResult.Failure>(
            resolver.resolveItemLibraryIds(serverId, setOf(MediaId("item-1"))),
        )
        assertIs<DomainError.Unauthorized>(batch.error)
    }
}

private class StubAttributionDatasource(
    private val onResolveLibraryId: suspend (DatasourceAuthSession, MediaRef) -> DatasourceResult<LibraryId?>,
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
    override suspend fun personDetails(session: DatasourceAuthSession, ref: PersonRef) = unsupported<PersonDetail>()
    override suspend fun search(session: DatasourceAuthSession, query: SearchQuery) = unsupported<PagedResult<MediaItem>>()
    override suspend fun searchSuggestions(session: DatasourceAuthSession, query: SearchSuggestionQuery) = unsupported<List<SearchSuggestion>>()
    override suspend fun searchFilterOptions(session: DatasourceAuthSession, query: SearchFilterOptionsQuery) = unsupported<SearchFilterOptions>()
    override suspend fun genres(session: DatasourceAuthSession, query: GenreQuery) = unsupported<List<Genre>>()
    override suspend fun tags(session: DatasourceAuthSession, query: TagQuery) = unsupported<List<Tag>>()
    override suspend fun watchHistory(session: DatasourceAuthSession, query: MediaQuery) = unsupported<PagedResult<MediaItem>>()
    override suspend fun favorites(session: DatasourceAuthSession, query: MediaQuery) = unsupported<PagedResult<SearchResult>>()
    override suspend fun setFavorite(session: DatasourceAuthSession, ref: MediaRef, favorite: Boolean) = unsupported<Unit>()
    override suspend fun playback(session: DatasourceAuthSession, request: DatasourcePlaybackRequest) = unsupported<DatasourcePlayback>()
    override fun playbackReporter(session: DatasourceAuthSession): me.paxton.yanamix.datasource.api.DatasourcePlaybackReporter? = null

    override suspend fun resolveLibraryId(
        session: DatasourceAuthSession,
        ref: MediaRef,
    ): DatasourceResult<LibraryId?> = onResolveLibraryId(session, ref)
}
