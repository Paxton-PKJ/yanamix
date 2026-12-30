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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.coroutines.ContinuationInterceptor
import kotlinx.serialization.json.Json
import me.paxton.yanamix.danmaku.api.DanmakuMatch
import me.paxton.yanamix.danmaku.api.DanmakuProviderResult
import me.paxton.yanamix.danmaku.api.DanmakuSearchQuery
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class DandanplayCompatibleProviderConcurrencyTest {
    private val address = "https://danmu.test"
    private val headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun search_16AnimesWithCap4_boundsConcurrencyPreservesOrderAndReducesLatency() = runTest {
        val animeCount = 16
        val cap = 4
        val httpDelayMs = 50L
        var activeBangumi = 0
        var peakBangumi = 0

        val animesJson = (1..animeCount).joinToString(",") { id ->
            """{"animeId":$id,"animeTitle":"Anime $id","type":"tv"}"""
        }
        val testDispatcher = coroutineContext[ContinuationInterceptor] as CoroutineDispatcher
        val http = HttpClient(MockEngine) {
            install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
            engine {
                dispatcher = testDispatcher
                addHandler { request ->
                    when (val path = request.url.encodedPath) {
                        "/api/v2/search/anime" -> {
                            delay(httpDelayMs)
                            respond("""{"success":true,"animes":[$animesJson]}""", HttpStatusCode.OK, headers)
                        }
                        else -> {
                            val animeId = path.substringAfterLast('/').toInt()
                            activeBangumi++
                            if (activeBangumi > peakBangumi) peakBangumi = activeBangumi
                            try {
                                delay(httpDelayMs)
                                val ep1 = animeId * 100 + 1
                                val ep2 = animeId * 100 + 2
                                respond(
                                    """{"success":true,"bangumi":{"episodes":[{"episodeId":$ep1,"episodeTitle":"Ep 1","episodeNumber":"1"},{"episodeId":$ep2,"episodeTitle":"Ep 2","episodeNumber":"2"}]}}""",
                                    HttpStatusCode.OK,
                                    headers,
                                )
                            } finally {
                                activeBangumi--
                            }
                        }
                    }
                }
            }
        }
        try {
            val provider = DandanplayCompatibleProvider(
                client = DandanplayCompatibleClient(httpClient = http),
                maxBangumiConcurrency = cap,
            )
            val startTime = currentTime
            val result = provider.search(DanmakuSearchQuery(title = "Anime"), address)
            val elapsed = currentTime - startTime

            val success = assertIs<DanmakuProviderResult.Success<List<DanmakuMatch>>>(result)
            assertEquals(250L, elapsed, "16 个番剧在并发上限 4、每次 50ms 下应耗时 250ms（1+4 轮）而非 850ms")
            assertEquals(cap, peakBangumi, "峰值并发数应严格受限于并发上限 $cap")
            assertEquals(0, activeBangumi)

            val expectedEpisodeIds = (1..animeCount).flatMap { animeId ->
                listOf("$address|${animeId * 100 + 1}", "$address|${animeId * 100 + 2}")
            }
            assertEquals(expectedEpisodeIds, success.data.map { it.episodeId })
        } finally {
            http.close()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun search_12AnimesWithCap4_completesInExpectedRoundTripsAndPreservesOrder() = runTest {
        val animeCount = 12
        val cap = 4
        val httpDelayMs = 50L
        var activeBangumi = 0
        var peakBangumi = 0

        val animesJson = (1..animeCount).joinToString(",") { id ->
            """{"animeId":$id,"animeTitle":"Show $id"}"""
        }
        val testDispatcher = coroutineContext[ContinuationInterceptor] as CoroutineDispatcher
        val http = HttpClient(MockEngine) {
            install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
            engine {
                dispatcher = testDispatcher
                addHandler { request ->
                    when (val path = request.url.encodedPath) {
                        "/api/v2/search/anime" -> {
                            delay(httpDelayMs)
                            respond("""{"success":true,"animes":[$animesJson]}""", HttpStatusCode.OK, headers)
                        }
                        else -> {
                            val animeId = path.substringAfterLast('/').toInt()
                            activeBangumi++
                            if (activeBangumi > peakBangumi) peakBangumi = activeBangumi
                            try {
                                // 让后一个番剧反而更快返回，验证结果仍按原 animes 顺序重组。
                                delay(httpDelayMs - (animeId % 3))
                                respond(
                                    """{"success":true,"bangumi":{"episodes":[{"episodeId":$animeId,"episodeTitle":"EP $animeId","episodeNumber":"1"}]}}""",
                                    HttpStatusCode.OK,
                                    headers,
                                )
                            } finally {
                                activeBangumi--
                            }
                        }
                    }
                }
            }
        }
        try {
            val provider = DandanplayCompatibleProvider(
                client = DandanplayCompatibleClient(httpClient = http),
                maxBangumiConcurrency = cap,
            )
            val startTime = currentTime
            val result = provider.search(DanmakuSearchQuery(title = "Show"), address)
            val elapsed = currentTime - startTime

            val success = assertIs<DanmakuProviderResult.Success<List<DanmakuMatch>>>(result)
            val maxExpectedMs = (1 + (animeCount + cap - 1) / cap) * httpDelayMs
            assertTrue(
                elapsed <= maxExpectedMs,
                "12 个番剧在 cap=$cap 下应不超过 $maxExpectedMs ms，实际 $elapsed ms",
            )
            assertEquals(cap, peakBangumi)
            assertEquals((1..animeCount).map { "$address|$it" }, success.data.map { it.episodeId })
        } finally {
            http.close()
        }
    }

    @Test
    fun search_reusesInlineEpisodesWithoutCallingFetchBangumi() = runTest {
        val requestedPaths = mutableListOf<String>()
        val testDispatcher = coroutineContext[ContinuationInterceptor] as CoroutineDispatcher
        val http = HttpClient(MockEngine) {
            install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
            engine {
                dispatcher = testDispatcher
                addHandler { request ->
                    requestedPaths += request.url.encodedPath
                    val body = when (request.url.encodedPath) {
                        "/api/v2/search/anime" ->
                            """
                            {
                              "success": true,
                              "animes": [
                                {
                                  "animeId": 1,
                                  "animeTitle": "Inline First",
                                  "episodes": [
                                    {"episodeId": 101, "episodeTitle": "01", "episodeNumber": "1"},
                                    {"episodeId": 102, "episodeTitle": "02", "episodeNumber": "2"}
                                  ]
                                },
                                {
                                  "animeId": 2,
                                  "animeTitle": "Fetched Second",
                                  "episodes": []
                                },
                                {
                                  "animeId": 3,
                                  "animeTitle": "Inline Third",
                                  "episodes": [
                                    {"episodeId": 301, "episodeTitle": "01", "episodeNumber": "1"}
                                  ]
                                }
                              ]
                            }
                            """.trimIndent()
                        "/api/v2/bangumi/2" ->
                            """{"success":true,"bangumi":{"episodes":[{"episodeId":201,"episodeTitle":"01","episodeNumber":"1"}]}}"""
                        else -> error("Unexpected path: ${request.url.encodedPath}")
                    }
                    respond(body, HttpStatusCode.OK, headers)
                }
            }
        }
        try {
            val provider = DandanplayCompatibleProvider(DandanplayCompatibleClient(httpClient = http))
            val result = provider.search(DanmakuSearchQuery(title = "Test"), address)
            val success = assertIs<DanmakuProviderResult.Success<List<DanmakuMatch>>>(result)

            assertEquals(listOf("/api/v2/search/anime", "/api/v2/bangumi/2"), requestedPaths)
            assertEquals(
                listOf("$address|101", "$address|102", "$address|201", "$address|301"),
                success.data.map { it.episodeId },
            )
        } finally {
            http.close()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun search_failingBangumiCancelsSiblingFetchesAndPropagatesError() = runTest {
        var cancelledSiblings = 0
        val testDispatcher = coroutineContext[ContinuationInterceptor] as CoroutineDispatcher
        val http = HttpClient(MockEngine) {
            install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
            engine {
                dispatcher = testDispatcher
                addHandler { request ->
                    when (request.url.encodedPath) {
                        "/api/v2/search/anime" -> {
                            val animesJson = (1..6).joinToString(",") { id ->
                                """{"animeId":$id,"animeTitle":"Anime $id"}"""
                            }
                            respond("""{"success":true,"animes":[$animesJson]}""", HttpStatusCode.OK, headers)
                        }
                        "/api/v2/bangumi/1" -> {
                            delay(20L)
                            respond(
                                """{"success":false,"errorCode":503,"errorMessage":"upstream unavailable"}""",
                                HttpStatusCode.OK,
                                headers,
                            )
                        }
                        else -> {
                            try {
                                delay(1_000L)
                                respond("""{"success":true,"bangumi":{"episodes":[]}}""", HttpStatusCode.OK, headers)
                            } catch (e: CancellationException) {
                                cancelledSiblings++
                                throw e
                            }
                        }
                    }
                }
            }
        }
        try {
            val provider = DandanplayCompatibleProvider(
                client = DandanplayCompatibleClient(httpClient = http),
                maxBangumiConcurrency = 4,
            )
            val startTime = currentTime
            val result = provider.search(DanmakuSearchQuery(title = "Test"), address)
            val elapsed = currentTime - startTime

            val error = assertIs<DanmakuProviderResult.Error>(result)
            assertTrue(error.message.contains("503"))
            assertTrue(error.message.contains("upstream unavailable"))
            assertEquals(20L, elapsed, "任一 bangumi 失败后应快速失败而不等待 1000ms 的兄弟请求")
            assertEquals(3, cancelledSiblings, "另外 3 个同批在途的 bangumi 请求应被立即取消")
        } finally {
            http.close()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun search_parentCancellationCancelsInFlightBangumiRequests() = runTest {
        val startedCount = CompletableDeferred<Unit>()
        var started = 0
        var cancelled = 0
        val testDispatcher = coroutineContext[ContinuationInterceptor] as CoroutineDispatcher
        val http = HttpClient(MockEngine) {
            install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
            engine {
                dispatcher = testDispatcher
                addHandler { request ->
                    when (request.url.encodedPath) {
                        "/api/v2/search/anime" -> {
                            val animesJson = (1..6).joinToString(",") { id ->
                                """{"animeId":$id,"animeTitle":"Anime $id"}"""
                            }
                            respond("""{"success":true,"animes":[$animesJson]}""", HttpStatusCode.OK, headers)
                        }
                        else -> {
                            started++
                            if (started == 4) startedCount.complete(Unit)
                            try {
                                delay(1_000L)
                                respond("""{"success":true,"bangumi":{"episodes":[]}}""", HttpStatusCode.OK, headers)
                            } catch (e: CancellationException) {
                                cancelled++
                                throw e
                            }
                        }
                    }
                }
            }
        }
        try {
            val provider = DandanplayCompatibleProvider(
                client = DandanplayCompatibleClient(httpClient = http),
                maxBangumiConcurrency = 4,
            )
            val job = launch {
                provider.search(DanmakuSearchQuery(title = "Test"), address)
            }
            startedCount.await()
            advanceTimeBy(10L)
            runCurrent()

            job.cancel()
            job.join()

            assertEquals(4, cancelled, "父协程取消时应取消全部 4 个在途 bangumi 请求")
        } finally {
            http.close()
        }
    }
}
