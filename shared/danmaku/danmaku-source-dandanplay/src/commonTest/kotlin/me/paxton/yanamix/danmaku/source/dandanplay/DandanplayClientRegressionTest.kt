package me.paxton.yanamix.danmaku.source.dandanplay

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.HttpRedirect
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.get
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.Job
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import me.paxton.yanamix.danmaku.api.DanmakuProviderErrorCode
import me.paxton.yanamix.danmaku.api.DanmakuProviderResult
import me.paxton.yanamix.danmaku.api.DanmakuSearchQuery
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.storage.TokenStore
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class DandanplayClientRegressionTest {
    // A marker field prevents coroutine stack-trace recovery from cloning the exception.
    private class RequestCancellation : CancellationException("test cancellation") {
        val marker = Any()
    }
    private val tokens = object : TokenStore {
        override suspend fun read(key: String): String? = when (key) {
            DandanplayClient.TOKEN_KEY_APP_ID -> "test-app"
            DandanplayClient.TOKEN_KEY_APP_SECRET -> "test-secret"
            else -> null
        }
        override suspend fun write(key: String, value: String?) = Unit
    }

    private class RecordingLogger : AppLogger {
        data class Record(val level: LogLevel, val context: LogContext?, val message: String = "")
        val records = mutableListOf<Record>()
        override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?, context: LogContext?) {
            records += Record(level, context, message)
        }
        fun httpCount() = records.count { it.context?.extras?.containsKey(LogContext.EXTRA_HTTP_STATUS) == true }
    }

    private fun httpClient(body: String) = HttpClient(MockEngine) {
        install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
        engine {
            addHandler {
                respond(body, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()))
            }
        }
    }

    @Test
    fun searchEncodesEntireKeywordAndSignsOnlyEndpointPath() = runTest {
        val keyword = "中文 & A#B+C"
        val http = HttpClient(MockEngine) {
            install(ContentNegotiation) { json() }
            engine {
                addHandler { request ->
                    assertEquals(keyword, request.url.parameters["keyword"])
                    assertEquals(setOf("keyword"), request.url.parameters.names())
                    assertEquals("", request.url.fragment)
                    val timestamp = request.headers["X-Timestamp"]!!.toLong()
                    assertEquals("test-app", request.headers["X-AppId"])
                    assertEquals(
                        DandanplaySignature.sign("test-app", "test-secret", timestamp, "/api/v2/search/anime"),
                        request.headers["X-Signature"],
                    )
                    respond("""{"success":true,"animes":[]}""", HttpStatusCode.OK,
                        headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()))
                }
            }
        }
        try {
            assertIs<DanmakuProviderResult.Success<*>>(DandanplayClient(tokens, httpClient = http).searchAnime(keyword))
        } finally {
            http.close()
        }
    }

    @Test
    fun searchBusinessFailurePropagatesThroughProvider() = runTest {
        val http = httpClient("""{"success":false,"errorCode":401,"errorMessage":"signature rejected","animes":[]}""")
        try {
            val result = DandanplayProvider(DandanplayClient(tokens, httpClient = http))
                .search(DanmakuSearchQuery(title = "Test"), null)
            val error = assertIs<DanmakuProviderResult.Error>(result)
            assertTrue(error.message.contains("401"))
            assertTrue(error.message.contains("signature rejected"))
        } finally {
            http.close()
        }
    }

    @Test
    fun commentBusinessFailurePropagatesThroughProvider() = runTest {
        val http = httpClient("""{"success":false,"errorCode":429,"errorMessage":"rate limited","comments":[]}""")
        try {
            val error = assertIs<DanmakuProviderResult.Error>(
                DandanplayProvider(DandanplayClient(tokens, httpClient = http)).fetch("7"),
            )
            assertTrue(error.message.contains("429"))
            assertTrue(error.message.contains("rate limited"))
        } finally {
            http.close()
        }
    }

    @Test
    fun absentSuccessRetainsSuccessfulLegacyPayloads() = runTest {
        for (body in listOf("""{"animes":[]}""", """{"comments":[]}""")) {
            val http = httpClient(body)
            try {
                val client = DandanplayClient(tokens, httpClient = http)
                if (body.contains("animes")) assertIs<DanmakuProviderResult.Success<*>>(client.searchAnime("Test"))
                else assertIs<DanmakuProviderResult.Success<*>>(client.fetchComments("7"))
            } finally {
                http.close()
            }
        }
    }

    @Test
    fun errorCodeOrMessageCannotBecomeSuccessWhenSuccessIsAbsentOrTrue() = runTest {
        for (body in listOf(
            """{"errorCode":503,"animes":[]}""",
            """{"errorMessage":"service unavailable","animes":[]}""",
            """{"success":true,"errorCode":503,"animes":[]}""",
            """{"success":false,"animes":[]}""",
        )) {
            val http = httpClient(body)
            try {
                assertIs<DanmakuProviderResult.Error>(DandanplayClient(tokens, httpClient = http).searchAnime("Test"))
            } finally {
                http.close()
            }
        }
    }

    @Test
    fun injectedSharedClientLogsEachRequestOnceToItsOwnLogger() = runTest {
        val http = httpClient("""{"success":true,"animes":[]}""")
        try {
            val firstLogger = RecordingLogger()
            val secondLogger = RecordingLogger()
            val first = DandanplayClient(tokens, firstLogger, http)
            val second = DandanplayClient(tokens, secondLogger, http)
            first.searchAnime("A")
            assertEquals(1, firstLogger.httpCount())
            assertEquals(0, secondLogger.httpCount())
            second.searchAnime("B")
            assertEquals(1, firstLogger.httpCount())
            assertEquals(1, secondLogger.httpCount())
            val recordCount = firstLogger.records.size + secondLogger.records.size
            DandanplayClient(tokens, httpClient = http).searchAnime("No logger")
            http.get("https://api.dandanplay.net/unrelated")
            assertEquals(recordCount, firstLogger.records.size + secondLogger.records.size)
        } finally {
            http.close()
        }
    }

    @Test
    fun cancellationPropagatesWithoutWarning() = runTest {
        val cancellation = RequestCancellation()
        val http = HttpClient(MockEngine) { engine { addHandler { throw cancellation } } }
        try {
            val logger = RecordingLogger()
            val error = assertFailsWith<CancellationException> {
                DandanplayClient(tokens, logger, http).searchAnime("Test")
            }
            assertSame(cancellation, error)
            assertTrue(logger.records.none { it.level == LogLevel.Warning || it.level == LogLevel.Error })
        } finally {
            http.close()
        }
    }

    @Test
    fun authFailureInvalidatesCachedCredentialsAndObservesExternalUpdate() = runTest {
        val backing = mutableMapOf(
            DandanplayClient.TOKEN_KEY_APP_ID to "stale-app",
            DandanplayClient.TOKEN_KEY_APP_SECRET to "stale-secret",
        )
        val delegate = object : TokenStore {
            override suspend fun read(key: String): String? = backing[key]
            override suspend fun write(key: String, value: String?) {
                if (value == null) backing.remove(key) else backing[key] = value
            }
        }
        val cachingTokens = me.paxton.yanamix.platform.api.storage.CachingTokenStore(delegate)
        val seenAppIds = mutableListOf<String?>()
        var attempt = 0
        val http = HttpClient(MockEngine) {
            install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
            engine {
                addHandler { request ->
                    seenAppIds += request.headers["X-AppId"]
                    attempt += 1
                    if (attempt == 1) {
                        // Simulate external credential update before next request after 401 invalidation.
                        backing[DandanplayClient.TOKEN_KEY_APP_ID] = "fresh-app"
                        backing[DandanplayClient.TOKEN_KEY_APP_SECRET] = "fresh-secret"
                        respond("Unauthorized", HttpStatusCode.Unauthorized)
                    } else {
                        respond(
                            """{"success":true,"animes":[]}""",
                            HttpStatusCode.OK,
                            headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                        )
                    }
                }
            }
        }
        try {
            val client = DandanplayClient(cachingTokens, httpClient = http)
            assertIs<DanmakuProviderResult.Error>(client.searchAnime("First"))
            assertIs<DanmakuProviderResult.Success<*>>(client.searchAnime("Second"))
            assertEquals(listOf<String?>("stale-app", "fresh-app"), seenAppIds)
        } finally {
            http.close()
            cachingTokens.close()
        }
    }

    private fun assertNoRedirectLeak(
        result: DanmakuProviderResult<*>,
        recordedRequests: List<HttpRequestData>,
        logger: RecordingLogger,
    ) {
        val error = assertIs<DanmakuProviderResult.Error>(result)
        assertEquals("HTTP 302", error.message)
        assertEquals(DanmakuProviderErrorCode.HttpFailure, error.code)
        assertEquals(302, error.httpStatusCode)

        assertEquals(1, recordedRequests.size)
        assertEquals("api.dandanplay.net", recordedRequests.single().url.host)
        val leakedReq = recordedRequests.firstOrNull { req ->
            req.url.host == "external-target.invalid" && (
                !req.headers["X-AppId"].isNullOrBlank() ||
                    !req.headers["X-Timestamp"].isNullOrBlank() ||
                    !req.headers["X-Signature"].isNullOrBlank()
                )
        }
        assertNull(leakedReq)

        val sensitiveTokens = listOf(
            "external-target.invalid",
            "Location",
            "test-app",
            "test-secret",
            "X-AppId",
            "X-Timestamp",
            "X-Signature",
        )
        for (record in logger.records) {
            for (token in sensitiveTokens) {
                assertTrue(
                    !record.message.contains(token, ignoreCase = true),
                    "Log message leaked '$token': ${record.message}",
                )
                val extrasText = record.context?.extras?.entries?.joinToString() ?: ""
                assertTrue(
                    !extrasText.contains(token, ignoreCase = true),
                    "Log extras leaked '$token': $extrasText",
                )
            }
        }
    }

    @Test
    fun defaultConstructorDoesNotFollowRedirectOrForwardSignedHeaders() = runTest {
        val recordedRequests = mutableListOf<HttpRequestData>()
        val logger = RecordingLogger()
        val client = DandanplayClient(
            tokenStore = tokens,
            logger = logger,
            defaultHttpClientFactory = { block ->
                HttpClient(MockEngine) {
                    engine {
                        addHandler { request ->
                            recordedRequests += request
                            respond(
                                content = "",
                                status = HttpStatusCode.Found,
                                headers = headersOf(HttpHeaders.Location, "https://external-target.invalid/sink"),
                            )
                        }
                    }
                    block()
                }
            },
        )
        try {
            val result = client.searchAnime("test")
            assertNoRedirectLeak(result, recordedRequests, logger)
        } finally {
            client.close()
        }
    }

    @Test
    fun injectedHttpClientDoesNotFollowRedirectOrForwardSignedHeaders() = runTest {
        val recordedRequests = mutableListOf<HttpRequestData>()
        val http = HttpClient(MockEngine) {
            install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
            engine {
                addHandler { request ->
                    recordedRequests += request
                    respond(
                        content = "",
                        status = HttpStatusCode.Found,
                        headers = headersOf(HttpHeaders.Location, "https://external-target.invalid/sink"),
                    )
                }
            }
        }
        try {
            val logger = RecordingLogger()
            val client = DandanplayClient(tokens, logger, http)
            val result = client.searchAnime("test")
            assertNoRedirectLeak(result, recordedRequests, logger)
            client.close()
            assertTrue(http.coroutineContext[Job]!!.isActive)
        } finally {
            http.close()
        }
    }

    @Test
    fun injectedHttpClientWithExplicitHttpRedirectDoesNotFollowRedirect() = runTest {
        val recordedRequests = mutableListOf<HttpRequestData>()
        val http = HttpClient(MockEngine) {
            install(HttpRedirect)
            install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
            engine {
                addHandler { request ->
                    recordedRequests += request
                    respond(
                        content = "",
                        status = HttpStatusCode.Found,
                        headers = headersOf(HttpHeaders.Location, "https://external-target.invalid/sink"),
                    )
                }
            }
        }
        try {
            val logger = RecordingLogger()
            val client = DandanplayClient(tokens, logger, http)
            val result = client.fetchComments("42")
            assertNoRedirectLeak(result, recordedRequests, logger)
            client.close()
            assertTrue(http.coroutineContext[Job]!!.isActive)
        } finally {
            http.close()
        }
    }

    @Test
    fun businessErrorAndTransportFailureLogsRedactSensitiveHeadersTokensAndUserinfo() = runTest {
        val businessHttp = httpClient(
            """{"success":false,"errorCode":403,"errorMessage":"X-Signature: sig-secret-1 X-AppId: app-secret-2 Authorization: Bearer tok-secret-3","animes":[]}""",
        )
        try {
            val logger = RecordingLogger()
            val result = DandanplayClient(tokens, logger, businessHttp).searchAnime("Test")
            val error = assertIs<DanmakuProviderResult.Error>(result)
            assertTrue(error.message.contains("403"))
            for (secret in listOf("sig-secret-1", "app-secret-2", "tok-secret-3")) {
                assertTrue(secret !in error.message, "Returned business error leaked $secret: ${error.message}")
                assertTrue(logger.records.none { secret in it.message }, "Log leaked $secret")
            }
        } finally {
            businessHttp.close()
        }

        val failingHttp = HttpClient(MockEngine) {
            engine {
                addHandler {
                    throw IllegalStateException("Failed https://u:p@api.dandanplay.net/api/v2/search/anime?api_key=dd-secret-4")
                }
            }
        }
        try {
            val logger = RecordingLogger()
            val result = DandanplayClient(tokens, logger, failingHttp).searchAnime("Test")
            val error = assertIs<DanmakuProviderResult.Error>(result)
            for (secret in listOf("u:p", "dd-secret-4")) {
                assertTrue(secret !in error.message, "Transport error message leaked $secret: ${error.message}")
                assertTrue(logger.records.none { secret in it.message }, "Transport failure log leaked $secret")
            }
            assertTrue(logger.records.any { it.level == LogLevel.Warning && "请求失败" in it.message })
        } finally {
            failingHttp.close()
        }
    }
}
