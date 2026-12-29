package me.paxton.yanamix.danmaku.source.dandanplay

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.Job
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.platform.api.storage.TokenStore
import me.paxton.yanamix.danmaku.api.DanmakuProviderResult
import kotlin.test.Test
import kotlin.test.assertIs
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
}
