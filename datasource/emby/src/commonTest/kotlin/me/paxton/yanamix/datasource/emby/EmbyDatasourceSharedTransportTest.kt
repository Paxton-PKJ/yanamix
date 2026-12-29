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
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.datasource.api.DatasourceAuthState
import me.paxton.yanamix.datasource.api.DatasourceConnectionRequest
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.api.DatasourceSeekPreviewImageRequest
import me.paxton.yanamix.datasource.api.DatasourceServerNameRequest
import me.paxton.yanamix.datasource.api.DatasourceUser
import me.paxton.yanamix.datasource.api.SeekPreviewFrame
import me.paxton.yanamix.datasource.emby.http.EmbyClientProfile
import me.paxton.yanamix.datasource.emby.http.embyJson
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId

/** 默认 clientFactory 让一个 datasource 的所有 EmbyHttpClient 共用一个 Ktor 客户端，且仍只在真正发请求时创建。 */
class EmbyDatasourceSharedTransportTest {
    @Test
    fun wrappersForEveryCallAndServerShareOneLazilyCreatedTransport() = runTest {
        var creations = 0
        val requestedHosts = mutableListOf<String>()
        val datasource = EmbyDatasource(
            clientProfile = EmbyClientProfile(deviceId = "device-1", version = "test"),
            createTransport = {
                creations++
                HttpClient(MockEngine) {
                    install(ContentNegotiation) { json(embyJson) }
                    engine {
                        addHandler { request ->
                            requestedHosts += request.url.host
                            respond(
                                content = """{"ServerName":"shared","Version":"4.8.0.0"}""",
                                status = HttpStatusCode.OK,
                                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                            )
                        }
                    }
                }
            },
        )
        assertEquals(0, creations, "Constructing the datasource must not create the transport")

        val first = datasource.testConnection(DatasourceConnectionRequest(ServerId("a"), "https://a.example.test"))
        val second = datasource.testConnection(DatasourceConnectionRequest(ServerId("b"), "https://b.example.test"))
        val third = datasource.resolveServerInfo(DatasourceServerNameRequest("https://a.example.test"))

        assertIs<DatasourceResult.Success<Unit>>(first)
        assertIs<DatasourceResult.Success<Unit>>(second)
        assertIs<DatasourceResult.Success<*>>(third)
        assertEquals(listOf("a.example.test", "b.example.test", "a.example.test"), requestedHosts)
        assertEquals(1, creations, "Three wrappers across two servers must share one transport")
    }

    @Test
    fun urlOnlyCallsNeverCreateTheSharedTransport() {
        val datasource = EmbyDatasource(
            clientProfile = EmbyClientProfile(deviceId = "device-1", version = "test"),
            createTransport = { error("URL-only datasource calls must not create the shared transport") },
        )
        val session = DatasourceAuthSession(
            sessionId = "session-1",
            serverId = ServerId("a"),
            serverUrl = "https://a.example.test",
            user = DatasourceUser(id = UserId("user-1"), displayName = "User"),
            authState = DatasourceAuthState.Authenticated,
            accessToken = "token",
        )

        val url = datasource.seekPreviewImageUrl(
            session = session,
            ref = MediaRef(serverId = ServerId("a"), mediaId = MediaId("item-1")),
            request = DatasourceSeekPreviewImageRequest(SeekPreviewFrame(index = 3, position = 30.seconds), maxWidth = 320),
        )
        datasource.playbackReporter(session)

        assertTrue(url.startsWith("https://a.example.test/"), url)
    }
}
