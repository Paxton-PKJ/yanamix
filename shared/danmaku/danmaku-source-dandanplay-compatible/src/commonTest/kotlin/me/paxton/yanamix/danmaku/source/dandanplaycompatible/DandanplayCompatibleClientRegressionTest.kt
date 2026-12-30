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
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.coroutines.ContinuationInterceptor
import kotlinx.serialization.json.Json
import me.paxton.yanamix.danmaku.api.DanmakuProviderResult
import me.paxton.yanamix.danmaku.api.DanmakuMatch
import me.paxton.yanamix.danmaku.api.DanmakuSearchQuery
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class DandanplayCompatibleClientRegressionTest {
    private val address = "https://danmu.test"
    private val headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())

    private fun httpClient(body: String) = HttpClient(MockEngine) {
        install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
        engine { addHandler { respond(body, HttpStatusCode.OK, headers) } }
    }

    @Test
    fun businessFailuresAreErrorsForEveryEndpoint() = runTest {
        val bodies = listOf(
            """{"success":false,"errorCode":429,"errorMessage":"rate limited"}""",
            """{"success":false}""",
            """{"errorCode":503}""",
            """{"errorMessage":"service unavailable"}""",
            """{"success":true,"errorCode":503}""",
        )
        for (body in bodies) {
            val http = httpClient(body)
            try {
                val client = DandanplayCompatibleClient(httpClient = http)
                assertIs<DanmakuProviderResult.Error>(client.searchAnime(address, "Test"))
                assertIs<DanmakuProviderResult.Error>(client.fetchBangumi(address, 1))
                assertIs<DanmakuProviderResult.Error>(client.fetchComments(address, "7"))
            } finally {
                http.close()
            }
        }
    }

    @Test
    fun absentSuccessRetainsLegacyPayloadsForEveryEndpoint() = runTest {
        val http = httpClient("""{"animes":[],"bangumi":{"episodes":[]},"comments":[]}""")
        try {
            val client = DandanplayCompatibleClient(httpClient = http)
            assertIs<DanmakuProviderResult.Success<*>>(client.searchAnime(address, "Test"))
            assertIs<DanmakuProviderResult.Success<*>>(client.fetchBangumi(address, 1))
            assertIs<DanmakuProviderResult.Success<*>>(client.fetchComments(address, "7"))
        } finally {
            http.close()
        }
    }

    @Test
    fun searchBusinessFailurePropagatesThroughProvider() = runTest {
        val http = httpClient("""{"success":false,"errorCode":401,"errorMessage":"unauthorized","animes":[]}""")
        try {
            val result = DandanplayCompatibleProvider(DandanplayCompatibleClient(httpClient = http))
                .search(DanmakuSearchQuery(title = "Test"), address)
            val error = assertIs<DanmakuProviderResult.Error>(result)
            assertTrue(error.message.contains("401"))
            assertTrue(error.message.contains("unauthorized"))
        } finally {
            http.close()
        }
    }

    @Test
    fun bangumiBusinessFailurePropagatesEvenAfterAnEarlierSuccessfulAnime() = runTest {
        val paths = mutableListOf<String>()
        val testDispatcher = coroutineContext[ContinuationInterceptor] as CoroutineDispatcher
        val http = HttpClient(MockEngine) {
            install(ContentNegotiation) { json() }
            engine {
                dispatcher = testDispatcher
                addHandler { request ->
                    paths += request.url.encodedPath
                    val body = when (request.url.encodedPath) {
                        "/api/v2/search/anime" ->
                            """{"success":true,"animes":[{"animeId":1,"animeTitle":"First"},{"animeId":2,"animeTitle":"Second"}]}"""
                        "/api/v2/bangumi/1" ->
                            """{"success":true,"bangumi":{"episodes":[{"episodeId":7,"episodeTitle":"1"}]}}"""
                        "/api/v2/bangumi/2" ->
                            """{"success":false,"errorCode":403,"errorMessage":"details denied"}"""
                        else -> error("Unexpected request")
                    }
                    respond(body, HttpStatusCode.OK, headers)
                }
            }
        }
        try {
            val result = DandanplayCompatibleProvider(DandanplayCompatibleClient(httpClient = http))
                .search(DanmakuSearchQuery(title = "Test"), address)
            val failure = assertIs<DanmakuProviderResult.Error>(result)
            assertTrue(failure.message.contains("403"))
            assertTrue(failure.message.contains("details denied"))
            assertEquals(listOf("/api/v2/search/anime", "/api/v2/bangumi/1", "/api/v2/bangumi/2"), paths)
        } finally {
            http.close()
        }
    }

    @Test
    fun commentBusinessFailurePropagatesThroughProvider() = runTest {
        val http = httpClient("""{"success":false,"errorCode":429,"errorMessage":"rate limited","comments":[]}""")
        try {
            val result = DandanplayCompatibleProvider(DandanplayCompatibleClient(httpClient = http)).fetch("$address|7")
            val error = assertIs<DanmakuProviderResult.Error>(result)
            assertTrue(error.message.contains("429"))
            assertTrue(error.message.contains("rate limited"))
        } finally {
            http.close()
        }
    }

    @Test
    fun compatibleSearchAndFetchKeepSourceBindingAndDoNotAddOfficialCredentials() = runTest {
        val keyword = "中文 & A#B+C"
        val http = HttpClient(MockEngine) {
            install(ContentNegotiation) { json() }
            engine {
                addHandler { request ->
                    assertEquals("danmu.test", request.url.host)
                    assertEquals(null, request.headers["X-AppId"])
                    assertEquals(null, request.headers["X-Signature"])
                    val body = when (request.url.encodedPath) {
                        "/api/v2/search/anime" -> {
                            assertEquals(keyword, request.url.parameters["keyword"])
                            """{"animes":[{"animeId":1,"animeTitle":"Test"}]}"""
                        }
                        "/api/v2/bangumi/1" ->
                            """{"bangumi":{"episodes":[{"episodeId":7,"episodeTitle":"1"}]}}"""
                        "/api/v2/comment/7" -> {
                            assertEquals("json", request.url.parameters["format"])
                            """{"comments":[{"cid":3,"p":"1,1,16777215","m":"hello"}]}"""
                        }
                        else -> error("Unexpected request")
                    }
                    respond(body, HttpStatusCode.OK, headers)
                }
            }
        }
        try {
            val provider = DandanplayCompatibleProvider(DandanplayCompatibleClient(httpClient = http))
            val result = provider.search(DanmakuSearchQuery(title = keyword), address)
            assertIs<DanmakuProviderResult.Success<List<DanmakuMatch>>>(result)
            val match = result.data.single()
            assertEquals("$address|7", match.episodeId)
            val comments = provider.fetch(match.episodeId)
            assertIs<DanmakuProviderResult.Success<*>>(comments)
        } finally {
            http.close()
        }
    }

    @Test
    fun sameCommentIdFromDifferentSourcesHasDistinctOpaqueIdentity() {
        val firstAddress = "https://private-user:secret@first.test/private-token"
        val secondAddress = "https://private-user:secret@second.test/private-token"
        val comment = DandanplayCompatibleComment(cid = 3, p = "1,1,16777215", m = "hello")
        val first = assertNotNull(DandanplayCompatibleCommentMapper.toDanmaku(comment, firstAddress))
        val second = assertNotNull(DandanplayCompatibleCommentMapper.toDanmaku(comment, secondAddress))
        assertNotEquals(first.id, second.id)
        assertEquals(first.id, assertNotNull(DandanplayCompatibleCommentMapper.toDanmaku(comment, firstAddress)).id)
        for (item in listOf(first, second)) {
            assertEquals(DandanplayCompatibleProvider.PROVIDER_ID, item.providerId)
            assertFalse(item.id.contains("private-user"))
            assertFalse(item.id.contains("secret"))
            assertFalse(item.id.contains("private-token"))
            assertFalse(item.id.contains(".test"))
        }
    }
}
