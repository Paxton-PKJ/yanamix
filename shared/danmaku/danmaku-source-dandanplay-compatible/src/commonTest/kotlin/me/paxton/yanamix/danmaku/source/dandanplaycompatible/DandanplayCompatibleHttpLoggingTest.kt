package me.paxton.yanamix.danmaku.source.dandanplaycompatible

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.get
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlin.coroutines.cancellation.CancellationException
import me.paxton.yanamix.danmaku.api.DanmakuProviderResult
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogEntry
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.logging.LogSink
import me.paxton.yanamix.platform.api.logging.StorageBackedLogger
import me.paxton.yanamix.platform.api.logging.withNewTrace
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * 验证 DandanplayCompatibleClient 的 HttpSend 拦截器输出结构化 HTTP 日志（对齐 EmbyHttpClientRedirectLoggingTest）：
 * 一次请求输出一条「METHOD url → status」+ extras[EXTRA_HTTP_STATUS]，供日志查看器渲染状态码标签。
 * 注入的 MockEngine client 也会装拦截器（(httpClient ?: default).also{...}），故可直接验证真实路径。
 */
class DandanplayCompatibleHttpLoggingTest {
    // A marker field prevents coroutine stack-trace recovery from cloning the exception.
    private class RequestCancellation : CancellationException("test cancellation") {
        val marker = Any()
    }

    private class RecordingLogger : AppLogger {
        data class Record(val level: LogLevel, val message: String, val context: LogContext?)
        val records = mutableListOf<Record>()
        override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?, context: LogContext?) {
            records += Record(level, message, context)
        }
    }

    private fun mockClient(status: HttpStatusCode, body: String): HttpClient =
        HttpClient(MockEngine) {
            install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true; isLenient = true }) }
            engine {
                addHandler {
                    respond(
                        content = body,
                        status = status,
                        headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                    )
                }
            }
        }

    @Test
    fun httpSendInterceptorLogsStructuredLineWithStatusExtra() = runTest {
        val recorder = RecordingLogger()
        val client = mockClient(
            HttpStatusCode.OK,
            """{"animes":[{"animeId":1,"animeTitle":"Test","type":"tv","episodes":[]}]}""",
        )
        val danmakuClient = DandanplayCompatibleClient(logger = recorder, httpClient = client)

        val result = danmakuClient.searchAnime("https://danmu.test", "Test")

        assertTrue(result is DanmakuProviderResult.Success, "搜索应成功")
        // HttpSend 拦截器：一条「GET url → 200」+ extras 状态码。
        // 传输层日志的识别改用 extras 状态码而非 operation：ADR-0048 起传输层不再写 operation
        // （层次由日志查看器按 requestId 派生），原先按 operation == "HTTP请求" 筛会永远筛不到。
        val httpLog = recorder.records.firstOrNull {
            it.context?.extras?.containsKey(LogContext.EXTRA_HTTP_STATUS) == true && it.message.contains("→")
        }
        assertNotNull(httpLog, "应有一条 HTTP 结构化日志，实际：${recorder.records.map { it.message }}")
        assertTrue(httpLog.message.trimEnd().endsWith("→ 200"), "HTTP 日志应以 → 200 结尾：${httpLog.message}")
        assertEquals("200", httpLog.context?.extras?.get(LogContext.EXTRA_HTTP_STATUS))
        client.close()
    }

    @Test
    fun cancellationPropagatesWithoutWarning() = runTest {
        val cancellation = RequestCancellation()
        val client = HttpClient(MockEngine) { engine { addHandler { throw cancellation } } }
        try {
            val recorder = RecordingLogger()
            val error = assertFailsWith<CancellationException> {
                DandanplayCompatibleClient(recorder, client).searchAnime("https://danmu.test", "Test")
            }
            assertSame(cancellation, error)
            assertTrue(recorder.records.none { it.level == LogLevel.Warning || it.level == LogLevel.Error })
        } finally {
            client.close()
        }
    }

    @Test
    fun sharedInjectedClientLogsOnceAndUsesOnlyTheRequestOwnerLogger() = runTest {
        val client = mockClient(HttpStatusCode.OK, """{"animes":[]}""")
        try {
            val firstRecorder = RecordingLogger()
            val secondRecorder = RecordingLogger()
            val first = DandanplayCompatibleClient(firstRecorder, client)
            val second = DandanplayCompatibleClient(secondRecorder, client)
            first.searchAnime("https://danmu.test", "A")
            assertEquals(1, firstRecorder.records.count { it.context?.extras?.containsKey(LogContext.EXTRA_HTTP_STATUS) == true })
            assertEquals(0, secondRecorder.records.size)
            second.searchAnime("https://danmu.test", "B")
            assertEquals(1, firstRecorder.records.count { it.context?.extras?.containsKey(LogContext.EXTRA_HTTP_STATUS) == true })
            assertEquals(1, secondRecorder.records.count { it.context?.extras?.containsKey(LogContext.EXTRA_HTTP_STATUS) == true })
            val recordCount = firstRecorder.records.size + secondRecorder.records.size
            DandanplayCompatibleClient(httpClient = client).searchAnime("https://danmu.test", "No logger")
            client.get("https://danmu.test/unrelated")
            assertEquals(recordCount, firstRecorder.records.size + secondRecorder.records.size)
        } finally {
            client.close()
        }
    }

    @Test
    fun transportFailureStillLogsWarningAndReturnsError() = runTest {
        val failure = IllegalStateException("connection failed")
        val client = HttpClient(MockEngine) { engine { addHandler { throw failure } } }
        try {
            val recorder = RecordingLogger()
            val result = DandanplayCompatibleClient(recorder, client).searchAnime("https://danmu.test", "Test")
            assertTrue(result is DanmakuProviderResult.Error)
            assertTrue(recorder.records.any { it.level == LogLevel.Warning && it.message.contains("connection failed") })
        } finally {
            client.close()
        }
    }

    @Test
    fun privateAddressWithQueryParams_redactedAcrossSuccessNon2xxAndTransportFailure() = runTest {
        val secretHost = "private.invalid"
        val secretMarker = "review_marker_33"
        val privateAddress = "https://$secretHost/danmu?token=$secretMarker"
        val capturedRequestUrls = mutableListOf<String>()
        val capturedKeywords = mutableListOf<String?>()
        var mode = "ok"

        val client = HttpClient(MockEngine) {
            install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true; isLenient = true }) }
            engine {
                addHandler { request ->
                    capturedRequestUrls += request.url.toString()
                    capturedKeywords += request.url.parameters["keyword"]
                    when (mode) {
                        "ok" -> respond(
                            content = """{"animes":[{"animeId":1,"animeTitle":"Test","type":"tv","episodes":[]}]}""",
                            status = HttpStatusCode.OK,
                            headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                        )
                        "bad_gateway" -> respond(
                            content = "{}",
                            status = HttpStatusCode.BadGateway,
                            headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                        )
                        else -> throw IllegalStateException("Connect failed for $privateAddress/api/v2/search/anime")
                    }
                }
            }
        }

        val entriesMutex = Mutex()
        val entries = mutableListOf<LogEntry>()
        val sink = object : LogSink {
            override suspend fun append(entry: LogEntry) {
                entriesMutex.withLock { entries += entry }
            }
        }
        val noopDelegate = object : AppLogger {
            override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?, context: LogContext?) = Unit
        }
        val storageLogger = StorageBackedLogger(noopDelegate, sink, this)
        val danmakuClient = DandanplayCompatibleClient(logger = storageLogger, httpClient = client)

        try {
            val okResult = withNewTrace {
                mode = "ok"
                danmakuClient.searchAnime(privateAddress, "Test")
            }
            assertTrue(okResult is DanmakuProviderResult.Success, "成功路径应返回 Success")

            val badGatewayResult = withNewTrace {
                mode = "bad_gateway"
                danmakuClient.searchAnime(privateAddress, "Test")
            }
            assertTrue(badGatewayResult is DanmakuProviderResult.Error, "502 应返回 Error")
            assertEquals("HTTP 502", badGatewayResult.message)

            val transportResult = withNewTrace {
                mode = "transport"
                danmakuClient.searchAnime(privateAddress, "Test")
            }
            assertTrue(transportResult is DanmakuProviderResult.Error, "传输失败应返回 Error")
            assertTrue(
                transportResult.message.contains("Connect failed for"),
                "传输失败应保留无敏感内容的失败原因: ${transportResult.message}",
            )
            assertTrue(secretHost !in transportResult.message, "返回 Error.message 不得泄露地址: ${transportResult.message}")
            assertTrue(secretMarker !in transportResult.message, "返回 Error.message 不得泄露查询参数: ${transportResult.message}")
            assertTrue(
                secretHost !in transportResult.cause?.message.orEmpty() &&
                    secretMarker !in transportResult.cause?.message.orEmpty(),
                "返回 Error.cause 不得携带原始敏感地址或参数",
            )
        } finally {
            storageLogger.close()
            client.close()
        }

        // 1. 实际请求参数保持不变
        assertEquals(3, capturedRequestUrls.size, "三次请求均应发出")
        assertTrue(capturedRequestUrls.all { secretHost in it && secretMarker in it }, "实际 HTTP 请求不得改变地址或查询参数")
        assertEquals(listOf<String?>("Test", "Test", "Test"), capturedKeywords, "实际 keyword 参数不得改变")

        val snapshot = entriesMutex.withLock { entries.toList() }

        // 2. HTTP 日志与业务日志均保留，且共享 traceId / requestId 分组、状态码与 requestKind
        val http200 = snapshot.firstOrNull { it.context?.extras?.get(LogContext.EXTRA_HTTP_STATUS) == "200" }
        val http502 = snapshot.firstOrNull { it.context?.extras?.get(LogContext.EXTRA_HTTP_STATUS) == "502" }
        val httpTransportFail = snapshot.firstOrNull {
            it.level == LogLevel.Warning &&
                it.context?.extras?.containsKey(LogContext.EXTRA_HTTP_STATUS) != true &&
                it.message.contains("→ 请求失败:")
        }
        assertNotNull(http200, "成功路径应保留 HTTP 200 日志")
        assertNotNull(http502, "非 2xx 路径应保留 HTTP 502 日志")
        assertNotNull(httpTransportFail, "传输失败路径应保留 HTTP 失败警告日志")
        assertTrue(
            httpTransportFail.message.contains("Connect failed for"),
            "传输失败 HTTP 日志应保留无敏感内容的失败原因: ${httpTransportFail.message}",
        )

        val businessLogs = snapshot.filter {
            it.context?.extras?.get(LogContext.EXTRA_REQUEST_KIND) == LogContext.REQUEST_KIND_DANMAKU_SEARCH
        }
        assertEquals(3, businessLogs.size, "三次请求应各有 1 条业务日志")
        for (httpLog in listOf(http200, http502, httpTransportFail)) {
            assertNotNull(httpLog.traceId, "HTTP 日志应保留 traceId")
            assertNotNull(httpLog.requestId, "HTTP 日志应保留 requestId")
            val pairedBusiness = businessLogs.firstOrNull {
                it.requestId == httpLog.requestId && it.traceId == httpLog.traceId
            }
            assertNotNull(pairedBusiness, "HTTP 日志与业务日志应共享 traceId 与 requestId")
        }

        // 3. 所有日志的 message、throwableMessage、extras 均不得泄露私有地址或查询参数
        val sensitiveMarkers = listOf(secretHost, secretMarker, "token=$secretMarker")
        snapshot.forEach { entry ->
            val throwable = entry.throwableMessage.orEmpty()
            val extrasText = entry.context?.extras?.entries?.joinToString { "${it.key}=${it.value}" }.orEmpty()
            for (marker in sensitiveMarkers) {
                assertTrue(marker !in entry.message, "日志 message 不得泄露 $marker: ${entry.message}")
                assertTrue(marker !in throwable, "日志 throwableMessage 不得泄露 $marker: $throwable")
                assertTrue(marker !in extrasText, "日志 extras 不得泄露 $marker: $extrasText")
            }
        }
    }

    @Test
    fun parseFailureWithUnexpectedJsonShape_redactsPayloadAcrossLogsAndReturnValue() = runTest {
        val secretHost = "private.invalid"
        val secretMarker = "review_marker_33"
        val privateAddress = "https://$secretHost/danmu?token=$secretMarker"
        val payloadToken = "synthetic_payload_33"
        val payloadSignature = "synthetic_sig_33"
        val body = """{"animes":"unexpected","token":"$payloadToken","signature":"$payloadSignature"}"""

        val client = mockClient(HttpStatusCode.OK, body)
        val entriesMutex = Mutex()
        val entries = mutableListOf<LogEntry>()
        val sink = object : LogSink {
            override suspend fun append(entry: LogEntry) {
                entriesMutex.withLock { entries += entry }
            }
        }
        val noopDelegate = object : AppLogger {
            override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?, context: LogContext?) = Unit
        }
        val storageLogger = StorageBackedLogger(noopDelegate, sink, this)
        val danmakuClient = DandanplayCompatibleClient(logger = storageLogger, httpClient = client)

        val result = try {
            withNewTrace {
                danmakuClient.searchAnime(privateAddress, "Test")
            }
        } finally {
            storageLogger.close()
            client.close()
        }

        assertTrue(result is DanmakuProviderResult.Error, "响应类型不符时应返回 Error")
        assertTrue(
            result.message.contains("响应解析失败") || result.message.contains("Exception"),
            "返回错误应保留安全的解析失败阶段或异常类型: ${result.message}",
        )
        val sensitiveMarkers = listOf(
            secretHost,
            secretMarker,
            "token=$secretMarker",
            payloadToken,
            payloadSignature,
        )
        for (marker in sensitiveMarkers) {
            assertTrue(marker !in result.message, "返回 Error.message 不得泄露 $marker: ${result.message}")
            assertTrue(
                marker !in result.cause?.message.orEmpty(),
                "返回 Error.cause 不得泄露 $marker: ${result.cause?.message}",
            )
        }

        val snapshot = entriesMutex.withLock { entries.toList() }
        val http200 = snapshot.firstOrNull { it.context?.extras?.get(LogContext.EXTRA_HTTP_STATUS) == "200" }
        val businessErrorLog = snapshot.firstOrNull {
            it.level == LogLevel.Error &&
                it.context?.extras?.get(LogContext.EXTRA_REQUEST_KIND) == LogContext.REQUEST_KIND_DANMAKU_SEARCH
        }
        assertNotNull(http200, "解析失败时仍应保留 HTTP 200 结构化日志")
        assertNotNull(businessErrorLog, "解析失败时应保留 Error 业务日志")
        assertNotNull(http200.traceId, "HTTP 200 日志应保留 traceId")
        assertNotNull(http200.requestId, "HTTP 200 日志应保留 requestId")
        assertEquals(http200.traceId, businessErrorLog.traceId, "HTTP 日志与业务日志应共享 traceId")
        assertEquals(http200.requestId, businessErrorLog.requestId, "HTTP 日志与业务日志应共享 requestId")

        snapshot.forEach { entry ->
            val throwable = entry.throwableMessage.orEmpty()
            val extrasText = entry.context?.extras?.entries?.joinToString { "${it.key}=${it.value}" }.orEmpty()
            for (marker in sensitiveMarkers) {
                assertTrue(marker !in entry.message, "日志 message 不得泄露 $marker: ${entry.message}")
                assertTrue(marker !in throwable, "日志 throwableMessage 不得泄露 $marker: $throwable")
                assertTrue(marker !in extrasText, "日志 extras 不得泄露 $marker: $extrasText")
            }
        }
    }

    @Test
    fun businessErrorWithBearerAuthorization_redactsFullCredentialWhilePreservingStatusCode() = runTest {
        val secretHost = "private.invalid"
        val secretMarker = "review_marker_33"
        val privateAddress = "https://$secretHost/danmu?token=$secretMarker"
        val bearerSecret = "synthetic_value_33"
        val body = """{"success":false,"errorCode":403,"errorMessage":"Authorization: Bearer $bearerSecret"}"""

        val client = mockClient(HttpStatusCode.OK, body)
        val entriesMutex = Mutex()
        val entries = mutableListOf<LogEntry>()
        val sink = object : LogSink {
            override suspend fun append(entry: LogEntry) {
                entriesMutex.withLock { entries += entry }
            }
        }
        val noopDelegate = object : AppLogger {
            override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?, context: LogContext?) = Unit
        }
        val storageLogger = StorageBackedLogger(noopDelegate, sink, this)
        val danmakuClient = DandanplayCompatibleClient(logger = storageLogger, httpClient = client)

        val result = try {
            withNewTrace {
                danmakuClient.searchAnime(privateAddress, "Test")
            }
        } finally {
            storageLogger.close()
            client.close()
        }

        assertTrue(result is DanmakuProviderResult.Error, "业务错误应返回 Error")
        assertTrue(result.message.contains("403"), "返回错误应保留 403 状态码: ${result.message}")
        val sensitiveMarkers = listOf(
            secretHost,
            secretMarker,
            "token=$secretMarker",
            bearerSecret,
        )
        for (marker in sensitiveMarkers) {
            assertTrue(marker !in result.message, "返回 Error.message 不得泄露 $marker: ${result.message}")
            assertTrue(
                marker !in result.cause?.message.orEmpty(),
                "返回 Error.cause 不得泄露 $marker: ${result.cause?.message}",
            )
        }

        val snapshot = entriesMutex.withLock { entries.toList() }
        val http200 = snapshot.firstOrNull { it.context?.extras?.get(LogContext.EXTRA_HTTP_STATUS) == "200" }
        val businessWarnLog = snapshot.firstOrNull {
            it.level == LogLevel.Warning &&
                it.context?.extras?.get(LogContext.EXTRA_REQUEST_KIND) == LogContext.REQUEST_KIND_DANMAKU_SEARCH
        }
        assertNotNull(http200, "业务错误时仍应保留 HTTP 200 结构化日志")
        assertNotNull(businessWarnLog, "业务错误时应保留 Warning 业务日志")
        assertTrue(businessWarnLog.message.contains("403"), "业务日志应保留 403 状态码: ${businessWarnLog.message}")
        assertNotNull(http200.traceId, "HTTP 200 日志应保留 traceId")
        assertNotNull(http200.requestId, "HTTP 200 日志应保留 requestId")
        assertEquals(http200.traceId, businessWarnLog.traceId, "HTTP 日志与业务日志应共享 traceId")
        assertEquals(http200.requestId, businessWarnLog.requestId, "HTTP 日志与业务日志应共享 requestId")

        snapshot.forEach { entry ->
            val throwable = entry.throwableMessage.orEmpty()
            val extrasText = entry.context?.extras?.entries?.joinToString { "${it.key}=${it.value}" }.orEmpty()
            for (marker in sensitiveMarkers) {
                assertTrue(marker !in entry.message, "日志 message 不得泄露 $marker: ${entry.message}")
                assertTrue(marker !in throwable, "日志 throwableMessage 不得泄露 $marker: $throwable")
                assertTrue(marker !in extrasText, "日志 extras 不得泄露 $marker: $extrasText")
            }
        }
    }
}
