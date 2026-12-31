package me.paxton.yanamix.danmaku.source.dandanplay

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.HttpTimeoutCapability
import io.ktor.client.plugins.HttpTimeoutConfig
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.pluginOrNull
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.Job
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import me.paxton.yanamix.platform.api.storage.TokenStore
import me.paxton.yanamix.danmaku.api.DanmakuProviderResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DandanplayClientLifecycleTest {
    private val tokens = object : TokenStore {
        override suspend fun read(key: String): String? = null
        override suspend fun write(key: String, value: String?) = Unit
    }

    @Test
    fun closingWrapperLeavesExternallyOwnedHttpClientUsable() = runTest {
        val http = HttpClient(MockEngine) {
            install(ContentNegotiation) { json() }
            engine {
                addHandler {
                    respond("""{"animes":[]}""", HttpStatusCode.OK,
                        headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()))
                }
            }
        }
        try {
            val first = DandanplayClient(tokens, httpClient = http)
            first.close()
            first.close()
            assertTrue(http.coroutineContext[Job]!!.isActive)
            val result = DandanplayClient(tokens, httpClient = http).searchAnime("Test")
            assertIs<DanmakuProviderResult.Success<*>>(result)
        } finally {
            http.close()
        }
    }

    @Test
    fun defaultHttpClientInstallsHttpTimeoutWithExpectedConnectAndSocketTimeouts() = runTest {
        var capturedTimeout: HttpTimeoutConfig? = null
        val configuredClient = HttpClient(MockEngine { request ->
            capturedTimeout = request.getCapabilityOrNull(HttpTimeoutCapability)
            respond(
                """{"animes":[]}""",
                HttpStatusCode.OK,
                headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
            )
        }) {
            with(DandanplayClient) {
                configureDefaultHttpClient(Json { ignoreUnknownKeys = true })
            }
        }
        try {
            assertNotNull(configuredClient.pluginOrNull(HttpTimeout))
            val result = DandanplayClient(tokens, httpClient = configuredClient).searchAnime("Test")
            assertIs<DanmakuProviderResult.Success<*>>(result)
            val timeout = assertNotNull(capturedTimeout)
            assertEquals(DandanplayClient.DEFAULT_CONNECT_TIMEOUT_MS, timeout.connectTimeoutMillis)
            assertEquals(DandanplayClient.DEFAULT_SOCKET_TIMEOUT_MS, timeout.socketTimeoutMillis)
            assertEquals(10_000L, timeout.connectTimeoutMillis)
            assertEquals(30_000L, timeout.socketTimeoutMillis)
            assertNull(timeout.requestTimeoutMillis)
        } finally {
            configuredClient.close()
        }
    }
}
