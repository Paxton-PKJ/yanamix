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
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import me.paxton.yanamix.danmaku.api.DanmakuProviderResult
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogLevel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * 验证 DandanplayCompatibleClient 的 HttpSend 拦截器输出结构化 HTTP 日志（对齐 EmbyHttpClientRedirectLoggingTest）：
 * 一次请求输出一条「METHOD url → status」+ extras[EXTRA_HTTP_STATUS]，供日志查看器渲染状态码标签。
 * 注入的 MockEngine client 也会装拦截器（(httpClient ?: default).also{...}），故可直接验证真实路径。
 */
class DandanplayCompatibleHttpLoggingTest {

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
    }
}
