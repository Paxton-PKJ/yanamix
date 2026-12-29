package me.paxton.yanamix.danmaku.source.dandanplaycompatible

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
import me.paxton.yanamix.danmaku.api.DanmakuProviderResult
import kotlin.test.Test
import kotlin.test.assertIs
import kotlin.test.assertTrue

class DandanplayCompatibleClientLifecycleTest {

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
            val first = DandanplayCompatibleClient(httpClient = http)
            first.close()
            first.close()
            assertTrue(http.coroutineContext[Job]!!.isActive)
            val result = DandanplayCompatibleClient(httpClient = http).searchAnime("https://danmu.test", "Test")
            assertIs<DanmakuProviderResult.Success<*>>(result)
        } finally {
            http.close()
        }
    }
}
