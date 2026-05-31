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
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.datasource.api.DatasourceAuthRequest
import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.datasource.api.DatasourceAuthState
import me.paxton.yanamix.datasource.api.DatasourceConnectionRequest
import me.paxton.yanamix.datasource.api.DatasourceError
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.api.DatasourceUser
import me.paxton.yanamix.datasource.emby.http.EmbyClientProfile
import me.paxton.yanamix.datasource.emby.http.EmbyHttpClient
import me.paxton.yanamix.datasource.emby.http.embyJson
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

    private fun datasourceWith(status: HttpStatusCode, content: String): EmbyDatasource = EmbyDatasource(
        clientProfile = profile,
        clientFactory = { baseUrl, clientProfile, _ ->
            EmbyHttpClient(
                rawBaseUrl = baseUrl,
                clientProfile = clientProfile,
                ktorClient = HttpClient(MockEngine) {
                    install(ContentNegotiation) { json(embyJson) }
                    engine {
                        addHandler {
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
    }
}
