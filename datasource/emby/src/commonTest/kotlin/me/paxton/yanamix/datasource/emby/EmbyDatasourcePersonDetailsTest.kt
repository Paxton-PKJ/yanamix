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
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.datasource.api.DatasourceAuthState
import me.paxton.yanamix.datasource.api.DatasourceError
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.api.DatasourceUser
import me.paxton.yanamix.datasource.emby.http.EmbyClientProfile
import me.paxton.yanamix.datasource.emby.http.EmbyHttpClient
import me.paxton.yanamix.datasource.emby.http.embyJson
import me.paxton.yanamix.domain.id.PersonId
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.media.ExternalIdSource
import me.paxton.yanamix.domain.media.MediaImageKind
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.PersonDetail

class EmbyDatasourcePersonDetailsTest {
    private val profile = EmbyClientProfile(deviceId = "device-1", version = "0.1.0")
    private val serverId = ServerId("server-1")
    private val ref = PersonRef(serverId, PersonId("person-1"), "Actor One")

    @Test
    fun personDetailsMapsOverviewProviderIdsImageAndWorks() = runTest {
        // The person and works requests are issued concurrently on the mock engine.
        val requestedUrls = MutableStateFlow(emptyList<String>())
        val datasource = datasourceWith { url ->
            requestedUrls.update { it + url }
            when {
                url.contains("/Persons/Actor%20One") || url.contains("/Persons/Actor One") -> personResponse
                url.contains("/Users/user-1/Items?") -> worksResponse
                else -> error("Unexpected URL: $url")
            }
        }

        val result = datasource.personDetails(session(), ref)

        val detail = assertIs<DatasourceResult.Success<PersonDetail>>(result).value
        assertEquals("Actor One", detail.name)
        assertEquals("Bio text", detail.overview)
        assertEquals("17419", detail.externalIds[ExternalIdSource.TMDB])
        assertEquals("nm0186505", detail.externalIds[ExternalIdSource.IMDB])
        assertTrue(detail.images.any { it.kind == MediaImageKind.Primary })
        // 按 Movie / Series 拆分，跟随 Emby 返回顺序。
        assertEquals(listOf("Movie A"), detail.movies.map { it.title })
        assertEquals(MediaType.Movie, detail.movies.single().type)
        assertEquals(listOf("Series B"), detail.series.map { it.title })
        assertEquals(MediaType.Series, detail.series.single().type)
        // 人物详情请求携带 UserId；作品请求携带 PersonIds 与 IncludeItemTypes。
        val urls = requestedUrls.value
        assertTrue(urls.any { it.contains("/Persons/") && it.contains("UserId=user-1") }, urls.toString())
        assertTrue(urls.any { it.contains("PersonIds=person-1") && it.contains("IncludeItemTypes=Movie%2CSeries") }, urls.toString())
    }

    @Test
    fun personDetailsWithoutTokenReturnsInvalidSession() = runTest {
        val datasource = datasourceWith { personResponse }

        val result = datasource.personDetails(session(accessToken = null), ref)

        val failure = assertIs<DatasourceResult.Failure>(result)
        assertIs<DatasourceError.InvalidSession>(failure.error)
    }

    private fun datasourceWith(responseForUrl: (String) -> String): EmbyDatasource = EmbyDatasource(
        clientProfile = profile,
        clientFactory = { baseUrl, clientProfile, _ ->
            EmbyHttpClient(
                rawBaseUrl = baseUrl,
                clientProfile = clientProfile,
                ktorClient = HttpClient(MockEngine) {
                    install(ContentNegotiation) { json(embyJson) }
                    engine {
                        addHandler { request ->
                            respond(
                                content = responseForUrl(request.url.toString()),
                                status = HttpStatusCode.OK,
                                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                            )
                        }
                    }
                },
            )
        },
    )

    private fun session(accessToken: String? = "token-1"): DatasourceAuthSession = DatasourceAuthSession(
        sessionId = "session-1",
        serverId = serverId,
        serverUrl = "https://example.test",
        user = DatasourceUser(UserId("user-1"), "Demo"),
        authState = DatasourceAuthState.Authenticated,
        accessToken = accessToken,
    )

    private companion object {
        const val personResponse = """
            {
              "Id": "person-1",
              "Name": "Actor One",
              "Type": "Person",
              "Overview": "Bio text",
              "ProviderIds": { "Tmdb": "17419", "Imdb": "nm0186505" },
              "ImageTags": { "Primary": "person-1-primary" }
            }
        """

        const val worksResponse = """
            {
              "Items": [
                { "Id": "movie-a", "Name": "Movie A", "Type": "Movie", "ImageTags": { "Primary": "movie-a-primary" } },
                { "Id": "series-b", "Name": "Series B", "Type": "Series", "ImageTags": { "Primary": "series-b-primary" } }
              ],
              "TotalRecordCount": 2
            }
        """
    }
}
