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
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.datasource.api.DatasourceAuthState
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.api.DatasourceUser
import me.paxton.yanamix.datasource.emby.http.EmbyClientProfile
import me.paxton.yanamix.datasource.emby.http.EmbyHttpClient
import me.paxton.yanamix.datasource.emby.http.embyJson
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.media.MediaCollectionCounts

class EmbyDatasourceCollectionCountsTest {
    @Test
    fun collectionCountsUsesOneCurrentUserRequestAndPreservesMissingFields() = runTest {
        val requestedUrls = mutableListOf<String>()
        val datasource = EmbyDatasource(
            clientProfile = EmbyClientProfile(deviceId = "device-1", version = "0.1.0"),
            clientFactory = { baseUrl, clientProfile, _ ->
                EmbyHttpClient(
                    rawBaseUrl = baseUrl,
                    clientProfile = clientProfile,
                    ktorClient = HttpClient(MockEngine) {
                        install(ContentNegotiation) { json(embyJson) }
                        engine {
                            addHandler { request ->
                                requestedUrls += request.url.toString()
                                respond(
                                    content = """{"MovieCount":12,"EpisodeCount":0,"ItemCount":21}""",
                                    status = HttpStatusCode.OK,
                                    headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                                )
                            }
                        }
                    },
                )
            },
        )

        val result = datasource.collectionCounts(session())

        val success = assertIs<DatasourceResult.Success<MediaCollectionCounts>>(result)
        assertEquals(12, success.value.movieCount)
        assertNull(success.value.seriesCount)
        assertEquals(0, success.value.episodeCount)
        assertEquals(21, success.value.itemCount)
        assertEquals(1, requestedUrls.size)
        assertTrue(requestedUrls.single().contains("/Items/Counts"))
        assertTrue(requestedUrls.single().contains("UserId=user-1"))
    }

    @Test
    fun lastPlayedDateRequestsTheLastPlayedFieldWithoutExcludingResumableItems() = runTest {
        val requestedUrls = mutableListOf<String>()
        val datasource = EmbyDatasource(
            clientProfile = EmbyClientProfile(deviceId = "device-1", version = "0.1.0"),
            clientFactory = { baseUrl, clientProfile, _ ->
                EmbyHttpClient(
                    rawBaseUrl = baseUrl,
                    clientProfile = clientProfile,
                    ktorClient = HttpClient(MockEngine) {
                        install(ContentNegotiation) { json(embyJson) }
                        engine {
                            addHandler { request ->
                                requestedUrls += request.url.toString()
                                respond(
                                    content = """{"Items":[{"Id":"episode-1","UserData":{"Played":false,"PlaybackPositionTicks":10000,"LastPlayedDate":"2026-07-11T08:00:00Z"}}],"TotalRecordCount":1}""",
                                    status = HttpStatusCode.OK,
                                    headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                                )
                            }
                        }
                    },
                )
            },
        )

        val result = datasource.lastPlayedDate(session())

        val success = assertIs<DatasourceResult.Success<kotlin.time.Instant?>>(result)
        assertEquals(kotlin.time.Instant.parse("2026-07-11T08:00:00Z"), success.value)
        val url = requestedUrls.single()
        assertTrue(url.contains("SortBy=DatePlayed"))
        assertTrue(url.contains("Fields=UserDataLastPlayedDate"))
        assertTrue(!url.contains("Filters=IsPlayed"))
    }

    private fun session(): DatasourceAuthSession = DatasourceAuthSession(
        sessionId = "session-1",
        serverId = ServerId("server-1"),
        serverUrl = "https://example.test",
        user = DatasourceUser(UserId("user-1"), "Demo"),
        authState = DatasourceAuthState.Authenticated,
        accessToken = "token-1",
    )
}
