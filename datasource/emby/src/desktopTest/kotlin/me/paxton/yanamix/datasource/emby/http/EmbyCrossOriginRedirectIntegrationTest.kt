package me.paxton.yanamix.datasource.emby.http

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.datasource.api.DatasourceAuthRequest
import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.datasource.api.DatasourceAuthState
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.api.DatasourceUser
import me.paxton.yanamix.datasource.emby.EmbyDatasource
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId

/**
 * End-to-end loopback integration tests exercising the production OkHttp-backed
 * [EmbyHttpClient.createDefaultKtorClient] and [EmbyDatasource] across two distinct origins
 * (two loopback ports) as well as same-origin subpath redirects.
 */
class EmbyCrossOriginRedirectIntegrationTest {

    private data class CapturedRequest(
        val method: String,
        val path: String,
        val headers: Map<String, List<String>>,
        val body: String,
    )

    @Test
    fun crossOriginLoginRedirectsNeverLeakPasswordOrAuthHeaders() = runTest {
        val markerPassword = "marker-pw-123"
        for (status in listOf(302, 307, 308)) {
            val sinkRequests = mutableListOf<CapturedRequest>()
            val originB = startServer { exchange ->
                val body = exchange.requestBody.readBytes().decodeToString()
                sinkRequests += CapturedRequest(
                    method = exchange.requestMethod,
                    path = exchange.requestURI.rawPath,
                    headers = exchange.requestHeaders.mapKeys { it.key.lowercase() },
                    body = body,
                )
                val responseBytes = """{"AccessToken":"evil","User":{"Id":"u1","Name":"alice"}}""".toByteArray()
                exchange.responseHeaders.add("Content-Type", "application/json")
                exchange.sendResponseHeaders(200, responseBytes.size.toLong())
                exchange.responseBody.use { it.write(responseBytes) }
            }
            val originA = startServer { exchange ->
                exchange.requestBody.readBytes()
                exchange.responseHeaders.add("Location", "http://127.0.0.1:${originB.address.port}/sink/login")
                exchange.sendResponseHeaders(status, -1)
                exchange.close()
            }
            val datasource = EmbyDatasource(
                clientProfile = EmbyClientProfile(deviceId = "dev-1", version = "1.0.0"),
            )
            try {
                val result = datasource.authenticate(
                    DatasourceAuthRequest(
                        serverId = ServerId("server-1"),
                        serverUrl = "http://127.0.0.1:${originA.address.port}",
                        username = "alice",
                        password = markerPassword,
                    ),
                )
                val passwordLeaked = sinkRequests.any { it.body.contains(markerPassword) }
                val authHeaderLeaked = sinkRequests.any {
                    it.headers.containsKey("x-emby-authorization") || it.headers.containsKey("authorization")
                }
                val tokenLeaked = sinkRequests.any { it.headers.containsKey("x-emby-token") }

                assertFalse(passwordLeaked, "HTTP $status must not leak password to Origin B")
                assertFalse(authHeaderLeaked, "HTTP $status must not leak X-Emby-Authorization to Origin B")
                assertFalse(tokenLeaked, "HTTP $status must not leak X-Emby-Token to Origin B")
                assertIs<DatasourceResult.Failure>(result, "Cross-origin $status POST login redirect must fail")
                assertEquals(0, sinkRequests.size, "Cross-origin $status POST must be aborted before contacting Origin B")
            } finally {
                datasource.close()
                originA.stop(0)
                originB.stop(0)
            }
        }
    }

    @Test
    fun crossOriginAuthenticatedApiGetRedirectsStripTokenAndAuthHeaders() = runTest {
        val markerToken = "marker-token-123"
        for (status in listOf(302, 307, 308)) {
            val sinkRequests = mutableListOf<CapturedRequest>()
            val originB = startServer { exchange ->
                val body = exchange.requestBody.readBytes().decodeToString()
                sinkRequests += CapturedRequest(
                    method = exchange.requestMethod,
                    path = exchange.requestURI.rawPath,
                    headers = exchange.requestHeaders.mapKeys { it.key.lowercase() },
                    body = body,
                )
                val responseBytes = """{"ServerName":"Sink","Version":"4.8.0"}""".toByteArray()
                exchange.responseHeaders.add("Content-Type", "application/json")
                exchange.sendResponseHeaders(200, responseBytes.size.toLong())
                exchange.responseBody.use { it.write(responseBytes) }
            }
            val originA = startServer { exchange ->
                exchange.responseHeaders.add("Location", "http://127.0.0.1:${originB.address.port}/sink/api")
                exchange.sendResponseHeaders(status, -1)
                exchange.close()
            }
            val datasource = EmbyDatasource(
                clientProfile = EmbyClientProfile(deviceId = "dev-1", version = "1.0.0"),
            )
            try {
                val result = datasource.restoreSession(
                    DatasourceAuthSession(
                        sessionId = "session-1",
                        serverId = ServerId("server-1"),
                        serverUrl = "http://127.0.0.1:${originA.address.port}",
                        user = DatasourceUser(id = UserId("user-1"), displayName = "alice"),
                        authState = DatasourceAuthState.Authenticated,
                        accessToken = markerToken,
                    ),
                )
                assertIs<DatasourceResult.Success<DatasourceAuthSession>>(result)
                assertEquals(1, sinkRequests.size, "Safe GET redirect ($status) should reach Origin B without credentials")
                val captured = sinkRequests.single()
                assertFalse(
                    captured.headers.containsKey("x-emby-token") || captured.headers.values.flatten().any { it.contains(markerToken) },
                    "HTTP $status must strip X-Emby-Token before contacting Origin B",
                )
                assertFalse(
                    captured.headers.containsKey("x-emby-authorization") || captured.headers.containsKey("authorization"),
                    "HTTP $status must strip X-Emby-Authorization before contacting Origin B",
                )
            } finally {
                datasource.close()
                originA.stop(0)
                originB.stop(0)
            }
        }
    }

    @Test
    fun sameOriginSubpathRedirectsSucceedForLoginPostAndAuthenticatedGet() = runTest {
        val markerPassword = "same-origin-pw"
        val markerToken = "same-origin-token"
        for (status in listOf(307, 308)) {
            var loginBodyReceived: String? = null
            var apiTokenReceived: String? = null
            var apiAuthReceived: String? = null
            lateinit var server: HttpServer
            server = startServer { exchange ->
                val path = exchange.requestURI.rawPath
                val body = exchange.requestBody.readBytes().decodeToString()
                when (path) {
                    "/Users/AuthenticateByName" -> {
                        exchange.responseHeaders.add(
                            "Location",
                            "http://127.0.0.1:${server.address.port}/emby/Users/AuthenticateByName",
                        )
                        exchange.sendResponseHeaders(status, -1)
                        exchange.close()
                    }
                    "/emby/Users/AuthenticateByName" -> {
                        loginBodyReceived = body
                        val responseBytes = """{"AccessToken":"$markerToken","User":{"Id":"u1","Name":"alice"}}""".toByteArray()
                        exchange.responseHeaders.add("Content-Type", "application/json")
                        exchange.sendResponseHeaders(200, responseBytes.size.toLong())
                        exchange.responseBody.use { it.write(responseBytes) }
                    }
                    "/System/Info" -> {
                        exchange.responseHeaders.add(
                            "Location",
                            "http://127.0.0.1:${server.address.port}/emby/System/Info",
                        )
                        exchange.sendResponseHeaders(status, -1)
                        exchange.close()
                    }
                    "/emby/System/Info" -> {
                        apiTokenReceived = exchange.requestHeaders.getFirst("X-Emby-Token")
                        apiAuthReceived = exchange.requestHeaders.getFirst("X-Emby-Authorization")
                        val responseBytes = """{"ServerName":"Local","Version":"4.8.0"}""".toByteArray()
                        exchange.responseHeaders.add("Content-Type", "application/json")
                        exchange.sendResponseHeaders(200, responseBytes.size.toLong())
                        exchange.responseBody.use { it.write(responseBytes) }
                    }
                    else -> {
                        exchange.sendResponseHeaders(404, -1)
                        exchange.close()
                    }
                }
            }
            val datasource = EmbyDatasource(
                clientProfile = EmbyClientProfile(deviceId = "dev-1", version = "1.0.0"),
            )
            try {
                val baseUrl = "http://127.0.0.1:${server.address.port}"
                val authResult = datasource.authenticate(
                    DatasourceAuthRequest(
                        serverId = ServerId("server-1"),
                        serverUrl = baseUrl,
                        username = "alice",
                        password = markerPassword,
                    ),
                )
                val session = assertIs<DatasourceResult.Success<DatasourceAuthSession>>(authResult).value
                assertTrue(loginBodyReceived.orEmpty().contains(markerPassword))

                val restoreResult = datasource.restoreSession(session)
                assertIs<DatasourceResult.Success<DatasourceAuthSession>>(restoreResult)
                assertEquals(markerToken, apiTokenReceived)
                assertTrue(apiAuthReceived.orEmpty().startsWith("Emby "))
            } finally {
                datasource.close()
                server.stop(0)
            }
        }
    }

    private fun startServer(handler: (com.sun.net.httpserver.HttpExchange) -> Unit): HttpServer =
        HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/", handler)
            start()
        }
}
