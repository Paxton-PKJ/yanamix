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
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.logging.currentRequestId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * 验证「一次取数尝试的 HTTP 日志与业务结果日志共享同一 requestId」（ADR-0048 决策 20d）——即日志查看器
 * 能把二者聚进**同一个**请求子节点。
 *
 * 为什么要这条测试：此前失败路径（非 2xx）的 HTTP 日志与业务日志分居树的两个层级，多源并发时两批各自
 * 扎堆、按时间戳交织后无从配对（实测症状：一条 401 的 HTTP 日志孤零零挂在节点下，与它对应的
 * 「源=X 搜索失败: HTTP 401」隔着好几条别的源的日志）。requestId 一致是「能配对」的充要条件，故直接断言它。
 *
 * RecordingLogger 在 log() 内同步读 [currentRequestId]——这正是 StorageBackedLogger 捕获 requestId 的方式，
 * 故本测试覆盖的是真实注入路径，而非模拟。
 */
class DandanplayCompatibleRequestGroupingTest {

    private class RecordingLogger : AppLogger {
        data class Record(
            val level: LogLevel,
            val message: String,
            val context: LogContext?,
            /** 记录时刻的 requestId：与 StorageBackedLogger 同一取法（同步读协程上下文镜像）。 */
            val requestId: String?,
        )

        val records = mutableListOf<Record>()

        override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?, context: LogContext?) {
            records += Record(level, message, context, currentRequestId())
        }

        fun httpLogs() = records.filter {
            it.context?.extras?.containsKey(LogContext.EXTRA_HTTP_STATUS) == true
        }

        /** 业务日志：带 domain、不带状态码（与 deriveLayer 的判据一致）。 */
        fun businessLogs() = records.filter {
            it.context?.domain != null && it.context?.extras?.containsKey(LogContext.EXTRA_HTTP_STATUS) != true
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
    fun failedRequestPairsHttpLogWithBusinessLogUnderSameRequestId() = runTest {
        // 实测症状的直接回归：401 的 HTTP 日志与「搜索失败: HTTP 401」必须同 requestId，否则在查看器里
        // 前者成为孤立的请求子节点、后者落到操作节点层，中间夹着其它源的日志，无从判断谁对应谁。
        val recorder = RecordingLogger()
        val client = mockClient(HttpStatusCode.Unauthorized, """{"errorMessage":"unauthorized"}""")
        val danmakuClient = DandanplayCompatibleClient(logger = recorder, httpClient = client)

        danmakuClient.searchAnime("https://danmu.test", "剑来")

        val httpLog = assertNotNull(recorder.httpLogs().singleOrNull(), "应有且仅有一条 HTTP 日志")
        val businessLog = assertNotNull(recorder.businessLogs().singleOrNull(), "应有且仅有一条业务日志")

        assertEquals("401", httpLog.context?.extras?.get(LogContext.EXTRA_HTTP_STATUS))
        assertTrue(businessLog.message.contains("HTTP 401"), "业务日志应写明状态码：${businessLog.message}")

        assertNotNull(httpLog.requestId, "HTTP 日志须带 requestId（否则无法聚成请求子节点）")
        assertEquals(
            httpLog.requestId,
            businessLog.requestId,
            "失败路径的 HTTP 日志与业务日志须共享 requestId，否则二者在查看器里无法配对",
        )
    }

    @Test
    fun successfulRequestPairsHttpLogWithBusinessLogUnderSameRequestId() = runTest {
        // 成功路径同理（本就通过，作为对照锁定：修失败路径时不能反而破坏它）。
        val recorder = RecordingLogger()
        val client = mockClient(
            HttpStatusCode.OK,
            """{"animes":[{"animeId":1,"animeTitle":"Test","type":"tv","episodes":[]}]}""",
        )
        val danmakuClient = DandanplayCompatibleClient(logger = recorder, httpClient = client)

        danmakuClient.searchAnime("https://danmu.test", "Test")

        val httpLog = assertNotNull(recorder.httpLogs().singleOrNull())
        val businessLog = assertNotNull(recorder.businessLogs().singleOrNull())

        assertNotNull(httpLog.requestId)
        assertEquals(httpLog.requestId, businessLog.requestId)
    }

    @Test
    fun concurrentRequestsDoNotShareRequestIds() = runTest {
        // 并发的多次取数各自一个 requestId：否则多源 fan-out 时所有日志会挤进同一个请求子节点，
        // 配对问题只是从「跨层级」变成「同层级混作一团」。
        val recorder = RecordingLogger()
        val client = mockClient(
            HttpStatusCode.OK,
            """{"animes":[{"animeId":1,"animeTitle":"Test","type":"tv","episodes":[]}]}""",
        )
        val danmakuClient = DandanplayCompatibleClient(logger = recorder, httpClient = client)

        danmakuClient.searchAnime("https://danmu.test", "A")
        danmakuClient.searchAnime("https://danmu.test", "B")

        val requestIds = recorder.httpLogs().mapNotNull { it.requestId }
        assertEquals(2, requestIds.size, "两次取数应各有一条 HTTP 日志")
        assertEquals(2, requestIds.toSet().size, "两次取数的 requestId 必须不同")
    }
}
