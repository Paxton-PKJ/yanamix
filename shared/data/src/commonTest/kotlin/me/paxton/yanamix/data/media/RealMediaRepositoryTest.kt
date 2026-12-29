package me.paxton.yanamix.data.media

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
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
import me.paxton.yanamix.datasource.api.DatasourcePlaybackReporter
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.api.MediaDatasource
import me.paxton.yanamix.datasource.api.PagedResult
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.Genre
import me.paxton.yanamix.domain.media.GenreQuery
import me.paxton.yanamix.domain.media.LibraryQuery
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.media.MediaCollectionCounts
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.SearchQuery
import me.paxton.yanamix.domain.media.SearchSuggestion
import me.paxton.yanamix.domain.media.SearchSuggestionQuery
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore

class RealMediaRepositoryTest {
    @Test
    fun librariesAndBrowseUseStoredSession() = runTest {
        val serverId = ServerId("server-1")
        val settingsStore = MemorySettingsStore()
        val tokenStore = MemoryTokenStore()
        settingsStore.writeString(
            "emby.servers",
            """
            {"servers":[{"id":"server-1","name":"server-1","type":"Emby","baseUrl":"https://example.test","session":{"sessionId":"session-1","userId":"user-1","userName":"Demo"}}]}
            """.trimIndent(),
        )
        tokenStore.write(RealServerRepository.tokenKey(serverId), "token-1")
        val repository = RealMediaRepository(FakeLibraryDatasource(), settingsStore, tokenStore)

        val libraries = assertIs<DomainResult.Success<List<LibrarySummary>>>(repository.libraries(LibraryQuery(serverId)))
        // P7.1（ADR-0070 §6 判据 1）：suspend browse 已删，改经 observeBrowse 单发射取值。
        val browse = repository.observeBrowse(MediaQuery(serverId, LibraryId("library-1"))).first()
        // P7.1b：suspend watchHistory 同理，改经 observeWatchHistory 单发射取值。
        val watchHistory = repository.observeWatchHistory(MediaQuery(serverId)).first()
        val search = assertIs<DomainResult.Success<List<MediaItem>>>(repository.search(SearchQuery(serverId, keyword = "Movie")))
        val suggestions = assertIs<DomainResult.Success<List<SearchSuggestion>>>(repository.searchSuggestions(SearchSuggestionQuery(serverId)))
        val details = assertIs<DomainResult.Success<MediaDetail>>(repository.details(MediaRef(serverId, MediaId("media-1"))))

        assertEquals("library-1", libraries.value.first().id.value)
        assertEquals(null, browse.lastFailure)
        assertEquals("media-1", assertNotNull(browse.value).first().ref.mediaId.value)
        assertEquals(null, watchHistory.lastFailure)
        assertEquals("media-1", assertNotNull(watchHistory.value).first().ref.mediaId.value)
        assertEquals("media-1", search.value.first().ref.mediaId.value)
        assertEquals(listOf("Movie"), suggestions.value.map { it.text })
        assertEquals("media-1", details.value.ref.mediaId.value)
    }

    @Test
    fun collectionCountsUsesStoredCurrentUserSession() = runTest {
        val serverId = ServerId("server-1")
        val settingsStore = MemorySettingsStore()
        val tokenStore = MemoryTokenStore()
        writeStoredSession(settingsStore, tokenStore, serverId)
        val datasource = FakeLibraryDatasource()
        val repository = RealMediaRepository(datasource, settingsStore, tokenStore)

        val result = repository.collectionCounts(serverId)

        val success = assertIs<DomainResult.Success<MediaCollectionCounts>>(result)
        assertEquals(3, success.value.movieCount)
        assertEquals(null, success.value.seriesCount)
        assertEquals("user-1", datasource.collectionCountsUserId)
    }

    @Test
    fun storedServerNameFlowsIntoDatasourceSessionServerInfo() = runTest {
        val serverId = ServerId("server-1")
        val settingsStore = MemorySettingsStore()
        val tokenStore = MemoryTokenStore()
        // 与线上 emby.servers 一致：顶层含 name/serverVersion（由 RealServerRepository 写入）。
        settingsStore.writeString(
            "emby.servers",
            """
            {"servers":[{"id":"server-1","name":"家庭影院","serverVersion":"4.8.11.0","type":"Emby","baseUrl":"https://example.test","session":{"sessionId":"session-1","userId":"user-1","userName":"Demo"}}]}
            """.trimIndent(),
        )
        tokenStore.write(RealServerRepository.tokenKey(serverId), "token-1")
        val datasource = FakeLibraryDatasource()
        val repository = RealMediaRepository(datasource, settingsStore, tokenStore)

        repository.collectionCounts(serverId)

        assertEquals("家庭影院", datasource.collectionCountsServerName)
    }

    @Test
    fun collectionCountsWithoutStoredSessionReturnsUnauthorized() = runTest {
        val repository = RealMediaRepository(FakeLibraryDatasource(), MemorySettingsStore(), MemoryTokenStore())

        val result = repository.collectionCounts(ServerId("missing"))

        val failure = assertIs<DomainResult.Failure>(result)
        assertIs<DomainError.Unauthorized>(failure.error)
    }

    @Test
    fun browseWithoutStoredSessionReturnsUnauthorized() = runTest {
        val repository = RealMediaRepository(FakeLibraryDatasource(), MemorySettingsStore(), MemoryTokenStore())

        // P7.1：suspend browse 已删，错误映射断言改经 observeBrowse 单发射的 lastFailure。
        val resource = repository.observeBrowse(MediaQuery(ServerId("missing-server"))).first()

        assertEquals(null, resource.value)
        assertIs<DomainError.Unauthorized>(resource.lastFailure)
    }

    @Test
    fun detailsPropagatesDatasourceFailure() = runTest {
        val serverId = ServerId("server-1")
        val settingsStore = MemorySettingsStore()
        val tokenStore = MemoryTokenStore()
        writeStoredSession(settingsStore, tokenStore, serverId)
        val repository = RealMediaRepository(FailingDetailsDatasource(), settingsStore, tokenStore)

        val result = repository.details(MediaRef(serverId, MediaId("missing-media")))

        val failure = assertIs<DomainResult.Failure>(result)
        // 替身返回远端 404：自分支 2 第 8 项起映射为 NotFound，不再是 ResponseFailure(404)。
        assertIs<DomainError.NotFound>(failure.error)
    }

    @Test
    fun browsePropagatesInvalidSessionAsUnauthorized() = runTest {
        val serverId = ServerId("server-1")
        val settingsStore = MemorySettingsStore()
        val tokenStore = MemoryTokenStore()
        writeStoredSession(settingsStore, tokenStore, serverId)
        val repository = RealMediaRepository(FailingBrowseDatasource(DatasourceError.InvalidSession("expired")), settingsStore, tokenStore)

        // P7.1：suspend browse 已删，错误映射断言改经 observeBrowse 单发射的 lastFailure。
        val resource = repository.observeBrowse(MediaQuery(serverId)).first()

        assertEquals(null, resource.value)
        assertIs<DomainError.Unauthorized>(resource.lastFailure)
    }

    @Test
    fun browsePropagatesNetworkFailureAsExternalFailure() = runTest {
        val serverId = ServerId("server-1")
        val settingsStore = MemorySettingsStore()
        val tokenStore = MemoryTokenStore()
        writeStoredSession(settingsStore, tokenStore, serverId)
        val repository = RealMediaRepository(FailingBrowseDatasource(DatasourceError.NetworkFailure("offline")), settingsStore, tokenStore)

        val resource = repository.observeBrowse(MediaQuery(serverId)).first()

        assertEquals(null, resource.value)
        assertIs<DomainError.NetworkFailure>(resource.lastFailure)
    }

    @Test
    fun browsePropagatesResponseFailureAsExternalFailure() = runTest {
        val serverId = ServerId("server-1")
        val settingsStore = MemorySettingsStore()
        val tokenStore = MemoryTokenStore()
        writeStoredSession(settingsStore, tokenStore, serverId)
        val repository = RealMediaRepository(FailingBrowseDatasource(DatasourceError.ResponseFailure("bad response", statusCode = 500)), settingsStore, tokenStore)

        val resource = repository.observeBrowse(MediaQuery(serverId)).first()

        assertEquals(null, resource.value)
        assertIs<DomainError.ResponseFailure>(resource.lastFailure)
    }

    @Test
    fun cancellationInsideStorageMappingIsRethrownNotMappedToFailure() = runTest {
        // 取消是结构化并发的控制流，不得被映射成「存储失败」交给界面。
        val serverId = ServerId("server-1")
        val settingsStore = MemorySettingsStore()
        val tokenStore = MemoryTokenStore()
        writeStoredSession(settingsStore, tokenStore, serverId)
        val cancellation = kotlinx.coroutines.CancellationException("caller left")
        val repository = RealMediaRepository(
            object : FakeLibraryDatasource() {
                override suspend fun libraries(
                    session: DatasourceAuthSession,
                    query: LibraryQuery,
                ): DatasourceResult<List<LibrarySummary>> = throw cancellation
            },
            settingsStore,
            tokenStore,
        )

        val thrown = kotlin.test.assertFailsWith<kotlinx.coroutines.CancellationException> {
            repository.libraries(LibraryQuery(serverId))
        }
        assertEquals(cancellation, thrown)
    }

    private open class FakeLibraryDatasource : MediaDatasource {
        var collectionCountsUserId: String? = null
            private set
        var collectionCountsServerName: String? = null
            private set

        override val identity = DatasourceIdentity(DatasourceId("emby"), DatasourceKind.MediaServer, "Emby")
        override val capabilities = DatasourceCapabilities()

        override suspend fun testConnection(request: DatasourceConnectionRequest): DatasourceResult<Unit> = DatasourceResult.Success(Unit)
        override suspend fun authenticate(request: DatasourceAuthRequest): DatasourceResult<DatasourceAuthSession> = unsupported()
        override suspend fun restoreSession(session: DatasourceAuthSession): DatasourceResult<DatasourceAuthSession> = DatasourceResult.Success(session)
        override suspend fun logout(session: DatasourceAuthSession): DatasourceResult<Unit> = DatasourceResult.Success(Unit)

        override suspend fun libraries(session: DatasourceAuthSession, query: LibraryQuery): DatasourceResult<List<LibrarySummary>> = DatasourceResult.Success(
            listOf(LibrarySummary(LibraryId("library-1"), query.serverId, "Movies", setOf(MediaType.Movie))),
        )

        override suspend fun collectionCounts(session: DatasourceAuthSession): DatasourceResult<MediaCollectionCounts> {
            collectionCountsUserId = session.user.id.value
            collectionCountsServerName = session.serverInfo?.serverName
            return DatasourceResult.Success(
                MediaCollectionCounts(
                    movieCount = 3,
                    seriesCount = null,
                    episodeCount = null,
                    artistCount = null,
                    programCount = null,
                    trailerCount = null,
                    songCount = null,
                    albumCount = null,
                    musicVideoCount = null,
                    boxSetCount = null,
                    bookCount = null,
                    itemCount = null,
                ),
            )
        }

        override suspend fun latest(session: DatasourceAuthSession, query: MediaQuery): DatasourceResult<PagedResult<MediaItem>> = browse(session, query)

        override suspend fun watchHistory(
            session: DatasourceAuthSession,
            query: MediaQuery,
        ): DatasourceResult<PagedResult<MediaItem>> = browse(session, query)

        override suspend fun browse(session: DatasourceAuthSession, query: MediaQuery): DatasourceResult<PagedResult<MediaItem>> = DatasourceResult.Success(
            PagedResult(listOf(MediaItem(MediaRef(query.serverId, MediaId("media-1")), "Movie", MediaType.Movie, query.libraryId))),
        )

        override suspend fun genres(session: DatasourceAuthSession, query: GenreQuery): DatasourceResult<List<Genre>> =
            DatasourceResult.Success(emptyList())

        override suspend fun search(session: DatasourceAuthSession, query: SearchQuery): DatasourceResult<PagedResult<MediaItem>> = DatasourceResult.Success(
            PagedResult(listOf(MediaItem(MediaRef(query.serverId, MediaId("media-1")), "Movie", MediaType.Movie))),
        )
        override suspend fun searchSuggestions(
            session: DatasourceAuthSession,
            query: SearchSuggestionQuery,
        ): DatasourceResult<List<SearchSuggestion>> = DatasourceResult.Success(
            listOf(SearchSuggestion(text = "Movie")),
        )
        override suspend fun details(session: DatasourceAuthSession, ref: MediaRef): DatasourceResult<MediaDetail> = DatasourceResult.Success(
            MediaDetail(
                ref = ref,
                title = "Movie",
                type = MediaType.Movie,
            ),
        )
        override suspend fun personDetails(
            session: DatasourceAuthSession,
            ref: me.paxton.yanamix.domain.id.PersonRef,
        ): DatasourceResult<me.paxton.yanamix.domain.media.PersonDetail> =
            DatasourceResult.Success(me.paxton.yanamix.domain.media.PersonDetail(ref = ref, name = ref.name))
        override suspend fun setFavorite(session: DatasourceAuthSession, ref: MediaRef, favorite: Boolean): DatasourceResult<Unit> =
            DatasourceResult.Success(Unit)
        override suspend fun playback(
            session: DatasourceAuthSession,
            request: DatasourcePlaybackRequest,
        ): DatasourceResult<DatasourcePlayback> = unsupported()
        override fun playbackReporter(session: DatasourceAuthSession): DatasourcePlaybackReporter? = null

        private fun unsupported(): DatasourceResult.Failure = DatasourceResult.Failure(DatasourceError.Unsupported("not needed"))
    }

    private class FailingDetailsDatasource : FakeLibraryDatasource() {
        override suspend fun details(session: DatasourceAuthSession, ref: MediaRef): DatasourceResult<MediaDetail> =
            DatasourceResult.Failure(DatasourceError.ResponseFailure("not found", statusCode = 404))
    }

    private class FailingBrowseDatasource(private val error: DatasourceError) : FakeLibraryDatasource() {
        override suspend fun browse(session: DatasourceAuthSession, query: MediaQuery): DatasourceResult<PagedResult<MediaItem>> =
            DatasourceResult.Failure(error)
    }

    private suspend fun writeStoredSession(
        settingsStore: SettingsStore,
        tokenStore: TokenStore,
        serverId: ServerId,
    ) {
        settingsStore.writeString(
            "emby.servers",
            """
            {"servers":[{"id":"${serverId.value}","name":"${serverId.value}","type":"Emby","baseUrl":"https://example.test","session":{"sessionId":"session-1","userId":"user-1","userName":"Demo"}}]}
            """.trimIndent(),
        )
        tokenStore.write(RealServerRepository.tokenKey(serverId), "token-1")
    }

    private class MemoryTokenStore : TokenStore {
        private val values = mutableMapOf<String, String>()
        override suspend fun read(key: String): String? = values[key]
        override suspend fun write(key: String, value: String?) {
            if (value == null) values.remove(key) else values[key] = value
        }
    }

    private class MemorySettingsStore : SettingsStore {
        private val strings = mutableMapOf<String, String>()
        private val booleans = mutableMapOf<String, Boolean>()
        override suspend fun readString(key: String): String? = strings[key]
        override suspend fun writeString(key: String, value: String?) {
            if (value == null) strings.remove(key) else strings[key] = value
        }
        override suspend fun readBoolean(key: String): Boolean? = booleans[key]
        override suspend fun writeBoolean(key: String, value: Boolean?) {
            if (value == null) booleans.remove(key) else booleans[key] = value
        }
    }
}
