package me.paxton.yanamix.appshell.image

import com.sun.net.httpserver.HttpServer
import io.ktor.client.request.get
import java.net.InetSocketAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.data.image.ServerTokenResolver
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore

/**
 * End-to-end loopback integration tests exercising production [createImageHttpClient]
 * across two loopback origins (Origin A -> Origin B) and same-origin subpath redirects.
 */
class EmbyImageCrossOriginRedirectIntegrationTest {

    @Test
    fun crossOriginImageRedirectsStripAccessTokenHeader() = runTest {
        val markerToken = "marker-token-123"
        for (status in listOf(302, 307, 308)) {
            val sinkHeaders = mutableListOf<Map<String, List<String>>>()
            val originB = startServer { exchange ->
                sinkHeaders += exchange.requestHeaders.mapKeys { it.key.lowercase() }
                val bytes = byteArrayOf(1, 2, 3, 4)
                exchange.responseHeaders.add("Content-Type", "image/png")
                exchange.sendResponseHeaders(200, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
            }
            val originA = startServer { exchange ->
                exchange.responseHeaders.add("Location", "http://127.0.0.1:${originB.address.port}/sink/image")
                exchange.sendResponseHeaders(status, -1)
                exchange.close()
            }
            val originABaseUrl = "http://127.0.0.1:${originA.address.port}"
            val resolver = resolverFor(
                serversJson = """{"servers":[{"id":"server-1","name":"OriginA","baseUrl":"$originABaseUrl","type":"Emby","session":{"sessionId":"s1","userId":"u1","userName":"alice"}}]}""",
                tokens = mapOf("emby.token.server-1" to markerToken),
            )
            val imageClient = createImageHttpClient(
                tokenResolver = resolver,
                requestPolicy = TestImageRequestPolicy,
            )
            try {
                val response = imageClient.get("$originABaseUrl/Items/1/Images/Primary")
                assertEquals(200, response.status.value)
                assertEquals(1, sinkHeaders.size)
                val headers = sinkHeaders.single()
                val tokenLeaked = headers.containsKey(TestImageRequestPolicy.accessTokenHeaderName.lowercase()) ||
                    headers.containsKey("x-emby-token") ||
                    headers.values.flatten().any { it.contains(markerToken) }
                assertFalse(tokenLeaked, "HTTP $status cross-origin image redirect must strip token header")
            } finally {
                imageClient.close()
                originA.stop(0)
                originB.stop(0)
            }
        }
    }

    @Test
    fun sameOriginSubpathImageRedirectPreservesTokenHeader() = runTest {
        val markerToken = "same-origin-image-token"
        var finalTokenHeader: String? = null
        lateinit var server: HttpServer
        server = startServer { exchange ->
            when (exchange.requestURI.rawPath) {
                "/Items/1/Images/Primary" -> {
                    exchange.responseHeaders.add(
                        "Location",
                        "http://127.0.0.1:${server.address.port}/emby/Items/1/Images/Primary",
                    )
                    exchange.sendResponseHeaders(307, -1)
                    exchange.close()
                }
                "/emby/Items/1/Images/Primary" -> {
                    finalTokenHeader = exchange.requestHeaders.getFirst(TestImageRequestPolicy.accessTokenHeaderName)
                    val bytes = byteArrayOf(1, 2, 3, 4)
                    exchange.responseHeaders.add("Content-Type", "image/png")
                    exchange.sendResponseHeaders(200, bytes.size.toLong())
                    exchange.responseBody.use { it.write(bytes) }
                }
                else -> {
                    exchange.sendResponseHeaders(404, -1)
                    exchange.close()
                }
            }
        }
        val baseUrl = "http://127.0.0.1:${server.address.port}"
        val resolver = resolverFor(
            serversJson = """{"servers":[{"id":"server-1","name":"OriginA","baseUrl":"$baseUrl","type":"Emby","session":{"sessionId":"s1","userId":"u1","userName":"alice"}}]}""",
            tokens = mapOf("emby.token.server-1" to markerToken),
        )
        val imageClient = createImageHttpClient(
            tokenResolver = resolver,
            requestPolicy = TestImageRequestPolicy,
        )
        try {
            val response = imageClient.get("$baseUrl/Items/1/Images/Primary")
            assertEquals(200, response.status.value)
            assertEquals(markerToken, finalTokenHeader)
        } finally {
            imageClient.close()
            server.stop(0)
        }
    }

    private fun startServer(handler: (com.sun.net.httpserver.HttpExchange) -> Unit): HttpServer =
        HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/", handler)
            start()
        }

    private fun resolverFor(serversJson: String, tokens: Map<String, String>): ServerTokenResolver {
        val settings = object : SettingsStore {
            override suspend fun readString(key: String): String? = if (key == "emby.servers") serversJson else null
            override suspend fun writeString(key: String, value: String?) = Unit
            override suspend fun readBoolean(key: String): Boolean? = null
            override suspend fun writeBoolean(key: String, value: Boolean?) = Unit
        }
        val tokenStore = object : TokenStore {
            override suspend fun read(key: String): String? = tokens[key]
            override suspend fun write(key: String, value: String?) = Unit
        }
        return ServerTokenResolver(settings, tokenStore)
    }
}
