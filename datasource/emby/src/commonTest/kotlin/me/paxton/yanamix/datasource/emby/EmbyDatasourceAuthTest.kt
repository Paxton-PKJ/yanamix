package me.paxton.yanamix.datasource.emby

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.datasource.api.DatasourceAuthRequest
import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.datasource.api.DatasourceAuthState
import me.paxton.yanamix.datasource.api.DatasourceConnectionRequest
import me.paxton.yanamix.datasource.api.DatasourceError
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.api.DatasourceUser
import me.paxton.yanamix.datasource.api.PagedResult
import me.paxton.yanamix.datasource.emby.http.EmbyClientProfile
import me.paxton.yanamix.datasource.emby.http.EmbyHttpClient
import me.paxton.yanamix.datasource.emby.http.embyJson
import me.paxton.yanamix.domain.media.LibraryQuery
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.SearchQuery
import me.paxton.yanamix.domain.playback.WatchStatus
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId

class EmbyDatasourceAuthTest {
    private val profile = EmbyClientProfile(deviceId = "device-1", version = "0.1.0")

    @Test
    fun authenticateMapsEmbyResponseToDatasourceSession() = runTest {
        val datasource = datasourceWith(HttpStatusCode.OK, authResponse)

        val result = datasource.authenticate(
            DatasourceAuthRequest(
                serverId = ServerId("server-1"),
                serverUrl = "https://example.test",
                username = "demo",
                password = "secret",
            ),
        )

        val success = assertIs<DatasourceResult.Success<DatasourceAuthSession>>(result)
        assertEquals("server-1", success.value.serverId.value)
        assertEquals("https://example.test", success.value.serverUrl)
        assertEquals("session-1", success.value.sessionId)
        assertEquals("token-1", success.value.accessToken)
        assertEquals("user-1", success.value.user.id.value)
        assertEquals(DatasourceAuthState.Authenticated, success.value.authState)
    }

    @Test
    fun restoreSessionUsesAuthenticatedSystemInfo() = runTest {
        val datasource = datasourceWith(HttpStatusCode.OK, "{\"Id\":\"server-system\"}")

        val result = datasource.restoreSession(session())

        assertIs<DatasourceResult.Success<DatasourceAuthSession>>(result)
    }

    @Test
    fun testConnectionSurfacesAuthRequiredPublicInfo() = runTest {
        val datasource = datasourceWith(HttpStatusCode.Unauthorized, "{}")

        val result = datasource.testConnection(
            DatasourceConnectionRequest(
                serverId = ServerId("server-1"),
                serverUrl = "https://example.test",
            ),
        )

        val failure = assertIs<DatasourceResult.Failure>(result)
        assertIs<DatasourceError.AuthenticationFailed>(failure.error)
    }

    @Test
    fun librariesMapsUserViewsToLibrarySummaries() = runTest {
        val datasource = datasourceWith(HttpStatusCode.OK, viewsResponse)

        val result = datasource.libraries(session(), LibraryQuery(ServerId("server-1"), setOf(MediaType.Movie)))

        val success = assertIs<DatasourceResult.Success<List<LibrarySummary>>>(result)
        assertEquals(1, success.value.size)
        assertEquals("library-movies", success.value.first().id.value)
        assertEquals("Movies", success.value.first().name)
        assertEquals(setOf(MediaType.Movie), success.value.first().supportedTypes)
    }

    @Test
    fun browseMapsItemsImagesTicksAndUserData() = runTest {
        val datasource = datasourceWith(HttpStatusCode.OK, itemsResponse)

        val result = datasource.browse(session(), MediaQuery(ServerId("server-1"), libraryId = me.paxton.yanamix.domain.id.LibraryId("library-movies")))

        val success = assertIs<DatasourceResult.Success<PagedResult<MediaItem>>>(result)
        assertEquals(1, success.value.items.size)
        val item = success.value.items.first()
        assertEquals("movie-1", item.ref.mediaId.value)
        assertEquals("Example Movie", item.title)
        assertEquals(MediaType.Movie, item.type)
        assertEquals(90, item.runtime?.inWholeMinutes)
        assertTrue(item.images.first().url.startsWith("https://example.test/Items/movie-1/Images/Primary"))
        assertTrue(item.images.first().url.contains("Tag=primary-tag"))
        val watchedState = assertNotNull(item.watchedState)
        assertEquals(WatchStatus.InProgress, watchedState.status)
        assertEquals(5, watchedState.position?.position?.inWholeMinutes)
        assertEquals(90, watchedState.position?.duration?.inWholeMinutes)
    }

    @Test
    fun browseIncludesRequestedMediaTypesLimitAndSort() = runTest {
        var requestedUrl = ""
        val datasource = datasourceWith(HttpStatusCode.OK, itemsResponse) { requestedUrl = it }

        val result = datasource.browse(
            session(),
            MediaQuery(
                serverId = ServerId("server-1"),
                libraryId = me.paxton.yanamix.domain.id.LibraryId("library-movies"),
                mediaTypes = setOf(MediaType.Movie, MediaType.Series),
                sort = me.paxton.yanamix.domain.media.MediaSort(
                    me.paxton.yanamix.domain.media.MediaSortField.CreatedAt,
                    me.paxton.yanamix.domain.media.SortDirection.Descending,
                ),
                page = me.paxton.yanamix.domain.media.PageRequest(limit = 15),
            ),
        )

        assertIs<DatasourceResult.Success<PagedResult<MediaItem>>>(result)
        assertTrue(requestedUrl.contains("IncludeItemTypes=Movie%2CSeries"))
        assertTrue(requestedUrl.contains("Limit=15"))
        assertTrue(requestedUrl.contains("SortBy=DateCreated"))
        assertTrue(requestedUrl.contains("SortOrder=Descending"))
    }

    @Test
    fun watchHistoryUsesResumeEndpointAndMapsEpisodeDisplayMetadata() = runTest {
        var requestedUrl = ""
        val datasource = datasourceWith(HttpStatusCode.OK, resumeItemsResponse) { requestedUrl = it }

        val result = datasource.watchHistory(
            session(),
            MediaQuery(
                serverId = ServerId("server-1"),
                mediaTypes = setOf(MediaType.Movie, MediaType.Episode),
            ),
        )

        val success = assertIs<DatasourceResult.Success<PagedResult<MediaItem>>>(result)
        assertEquals(2, success.value.items.size)
        val episode = success.value.items.first()
        assertEquals("episode-1", episode.ref.mediaId.value)
        assertEquals(MediaType.Episode, episode.type)
        assertEquals("Pilot", episode.title)
        assertEquals("Example Series", episode.seriesTitle)
        assertEquals("series-1", episode.seriesRef?.mediaId?.value)
        assertEquals(1, episode.seasonNumber)
        assertEquals(2, episode.episodeNumber)
        assertEquals(10, episode.watchedState?.position?.position?.inWholeMinutes)
        assertEquals(45, episode.watchedState?.position?.duration?.inWholeMinutes)
        assertTrue(requestedUrl.contains("/Users/user-1/Items/Resume"))
        assertTrue(requestedUrl.contains("IncludeItemTypes=Movie%2CEpisode"))
        assertTrue(requestedUrl.contains("Recursive=true"))
        assertTrue(requestedUrl.contains("EnableUserData=true"))
    }

    @Test
    fun searchMapsItemsAndUsesSearchQueryParameters() = runTest {
        var requestedUrl = ""
        val datasource = datasourceWith(HttpStatusCode.OK, itemsResponse) { requestedUrl = it }

        val result = datasource.search(session(), SearchQuery(ServerId("server-1"), keyword = "Example Movie"))

        val success = assertIs<DatasourceResult.Success<PagedResult<MediaItem>>>(result)
        assertEquals(1, success.value.items.size)
        assertTrue(requestedUrl.contains("/Users/user-1/Items"))
        assertTrue(requestedUrl.contains("SearchTerm=Example+Movie"))
        assertTrue(requestedUrl.contains("Recursive=true"))
        assertTrue(requestedUrl.contains("EnableUserData=true"))
    }

    @Test
    fun searchIncludesRequestedMediaTypes() = runTest {
        var requestedUrl = ""
        val datasource = datasourceWith(HttpStatusCode.OK, itemsResponse) { requestedUrl = it }

        val result = datasource.search(
            session(),
            SearchQuery(
                serverId = ServerId("server-1"),
                keyword = "Example",
                mediaTypes = setOf(MediaType.Movie, MediaType.Series),
            ),
        )

        assertIs<DatasourceResult.Success<PagedResult<MediaItem>>>(result)
        assertTrue(requestedUrl.contains("IncludeItemTypes=Movie%2CSeries"))
    }

    private fun datasourceWith(
        status: HttpStatusCode,
        content: String,
        onRequestUrl: (String) -> Unit = {},
    ): EmbyDatasource = EmbyDatasource(
        clientProfile = profile,
        clientFactory = { baseUrl, clientProfile, _ ->
            EmbyHttpClient(
                rawBaseUrl = baseUrl,
                clientProfile = clientProfile,
                ktorClient = HttpClient(MockEngine) {
                    install(ContentNegotiation) { json(embyJson) }
                    engine {
                        addHandler { request ->
                            onRequestUrl(request.url.toString())
                            respond(
                                content = content,
                                status = status,
                                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                            )
                        }
                    }
                },
            )
        },
    )

    private fun session(): DatasourceAuthSession = DatasourceAuthSession(
        sessionId = "session-1",
        serverId = ServerId("server-1"),
        serverUrl = "https://example.test",
        user = DatasourceUser(UserId("user-1"), "Demo"),
        authState = DatasourceAuthState.Authenticated,
        accessToken = "token-1",
    )

    private companion object {
        const val authResponse = """
            {
              "AccessToken": "token-1",
              "User": { "Id": "user-1", "Name": "Demo" },
              "SessionInfo": { "Id": "session-1", "UserId": "user-1" }
            }
        """

                const val viewsResponse = """
                        {
                            "Items": [
                                { "Id": "library-movies", "Name": "Movies", "Type": "CollectionFolder", "CollectionType": "movies" },
                                { "Id": "library-series", "Name": "Shows", "Type": "CollectionFolder", "CollectionType": "tvshows" }
                            ],
                            "TotalRecordCount": 2
                        }
                """

                const val itemsResponse = """
                        {
                            "Items": [
                                {
                                    "Id": "movie-1",
                                    "Name": "Example Movie",
                                    "Type": "Movie",
                                    "ParentId": "library-movies",
                                    "Overview": "Example overview",
                                    "RunTimeTicks": 54000000000,
                                    "ProductionYear": 2024,
                                    "ImageTags": { "Primary": "primary-tag" },
                                    "UserData": {
                                        "PlaybackPositionTicks": 3000000000,
                                        "Played": false,
                                        "PlayCount": 0
                                    }
                                }
                            ],
                            "TotalRecordCount": 1
                        }
                """

                const val resumeItemsResponse = """
                        {
                            "Items": [
                                {
                                    "Id": "episode-1",
                                    "Name": "Pilot",
                                    "Type": "Episode",
                                    "SeriesId": "series-1",
                                    "SeriesName": "Example Series",
                                    "ParentIndexNumber": 1,
                                    "IndexNumber": 2,
                                    "RunTimeTicks": 27000000000,
                                    "ImageTags": { "Primary": "episode-primary-tag" },
                                    "UserData": {
                                        "PlaybackPositionTicks": 6000000000,
                                        "Played": false,
                                        "PlayCount": 0
                                    }
                                },
                                {
                                    "Id": "movie-1",
                                    "Name": "Example Movie",
                                    "Type": "Movie",
                                    "RunTimeTicks": 54000000000,
                                    "ImageTags": { "Primary": "movie-primary-tag" },
                                    "UserData": {
                                        "PlaybackPositionTicks": 3000000000,
                                        "Played": false,
                                        "PlayCount": 0
                                    }
                                }
                            ],
                            "TotalRecordCount": 2
                        }
                """
    }
}
