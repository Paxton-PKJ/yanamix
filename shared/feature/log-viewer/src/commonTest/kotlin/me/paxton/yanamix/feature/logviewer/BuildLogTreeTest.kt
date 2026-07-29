package me.paxton.yanamix.feature.logviewer

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogEntry
import me.paxton.yanamix.platform.api.logging.LogLevel

class BuildLogTreeTest {

    @Test
    fun operationExtractsServerNameFromExtras() {
        // 业务日志带服务器名 extras（数据源层 embyLogContext 注入），操作节点应提取出来供折叠态展示。
        val logs = listOf(
            businessLog(
                timestamp = 1_000L,
                operation = "获取继续观看",
                serverName = "家庭影院",
            ),
        )

        val nodes = buildLogTree(logs)

        val operation = assertSingleOperation(nodes)
        assertEquals("家庭影院", operation.serverName)
    }

    @Test
    fun operationTakesLatestHttpStatusAsFinalStatus() {
        // 同一操作内多跳请求：finalHttpStatus 取时间最晚那条（重定向 307 在前、最终 200 在后）。
        val logs = listOf(
            httpLog(timestamp = 3_000L, status = "200"),
            httpLog(timestamp = 2_000L, status = "307"),
            businessLog(timestamp = 1_000L, operation = "浏览媒体内容", serverName = "家庭影院"),
        )

        val nodes = buildLogTree(logs)

        val operation = assertSingleOperation(nodes)
        assertEquals("200", operation.finalHttpStatus)
    }

    @Test
    fun operationWithoutNetworkRequestHasNullFinalStatus() {
        // 纯业务操作（无任何带状态码的条目）：finalHttpStatus 为 null，折叠态不显示 HTTP 标签。
        val logs = listOf(
            businessLog(timestamp = 1_000L, operation = "解析媒体库ID", serverName = null),
        )

        val nodes = buildLogTree(logs)

        val operation = assertSingleOperation(nodes)
        assertNull(operation.finalHttpStatus)
        assertNull(operation.serverName)
    }

    @Test
    fun danmakuLogsWithTraceGroupIntoOperationWithRequestChild() {
        // 弹幕接入 trace 后：一次弹幕操作的业务日志（同 traceId、无 requestId）与其 HTTP 日志
        // （同 traceId + requestId）应聚为一个操作节点，HTTP 聚成一个请求子节点，不再平铺裸 HTTP。
        val logs = listOf(
            LogEntry(
                timestamp = 2_000L,
                level = LogLevel.Verbose,
                tag = "DandanplayClient",
                message = "GET https://api.dandanplay.net/api/v2/search/anime → 200",
                context = LogContext(
                    component = "DandanplayClient",
                    operation = "HTTP请求",
                    extras = mapOf(LogContext.EXTRA_HTTP_STATUS to "200"),
                ),
                traceId = "danmaku-trace-1",
                requestId = "danmaku-req-1",
            ),
            LogEntry(
                timestamp = 1_000L,
                level = LogLevel.Info,
                tag = "DanmakuUseCase",
                message = "源=弹弹play 命中",
                context = LogContext(component = "DanmakuUseCase", operation = "自动匹配弹幕"),
                traceId = "danmaku-trace-1",
            ),
        )

        val operation = assertSingleOperation(buildLogTree(logs))

        assertEquals("200", operation.finalHttpStatus)
        assertNull(operation.serverName)
        // 一条业务日志 + 一个请求子节点。
        assertEquals(2, operation.children.size)
        assertEquals(1, operation.children.count { it is OperationChild.Request })
    }

    @Test
    fun staleHitWithoutRefreshSuccessStaysStale() {
        // 陈旧命中、后台刷新尚未成功：cacheResult 保持 HIT_STALE，折叠态显示「陈旧缓存·刷新中」。
        val logs = listOf(
            cacheResultLog(
                timestamp = 1_000L,
                operation = "获取继续观看",
                cacheResult = LogContext.CACHE_RESULT_HIT_STALE,
            ),
        )

        val operation = assertSingleOperation(buildLogTree(logs))

        assertEquals(LogContext.CACHE_RESULT_HIT_STALE, operation.cacheResult)
    }

    @Test
    fun staleHitWithRefreshSuccessBecomesRefreshed() {
        // 陈旧命中 + 后台刷新成功（refresh.status=success）：cacheResult 合成为 REFRESHED，
        // 折叠态标签从「陈旧缓存·刷新中」切换为「缓存已刷新」（而非直接消失）。
        val logs = listOf(
            LogEntry(
                timestamp = 2_000L,
                level = LogLevel.Debug,
                tag = "CachingMediaRepository",
                message = "后台刷新成功，缓存已更新: 获取继续观看",
                context = LogContext(
                    component = "CachingMediaRepository",
                    operation = null,
                    extras = mapOf("refresh.status" to "success"),
                ),
                traceId = "trace-1",
            ),
            cacheResultLog(
                timestamp = 1_000L,
                operation = "获取继续观看",
                cacheResult = LogContext.CACHE_RESULT_HIT_STALE,
            ),
        )

        val operation = assertSingleOperation(buildLogTree(logs))

        assertEquals(LogContext.CACHE_RESULT_REFRESHED, operation.cacheResult)
    }

    private fun assertSingleOperation(nodes: List<LogNode>): LogNode.Operation {
        assertEquals(1, nodes.size)
        return nodes.first() as LogNode.Operation
    }

    private fun cacheResultLog(
        timestamp: Long,
        operation: String,
        cacheResult: String,
    ): LogEntry = LogEntry(
        timestamp = timestamp,
        level = LogLevel.Debug,
        tag = "CachingMediaRepository",
        message = "$operation：缓存结果 $cacheResult",
        context = LogContext(
            component = "CachingMediaRepository",
            operation = operation,
            extras = mapOf(LogContext.EXTRA_CACHE_RESULT to cacheResult),
        ),
        traceId = "trace-1",
    )

    private fun businessLog(
        timestamp: Long,
        operation: String,
        serverName: String?,
    ): LogEntry = LogEntry(
        timestamp = timestamp,
        level = LogLevel.Debug,
        tag = "EmbyDatasource",
        message = operation,
        context = LogContext(
            component = "EmbyDatasource",
            operation = operation,
            extras = serverName?.let { mapOf(LogContext.EXTRA_SERVER_NAME to it) },
        ),
        traceId = "trace-1",
    )

    private fun httpLog(timestamp: Long, status: String): LogEntry = LogEntry(
        timestamp = timestamp,
        level = LogLevel.Verbose,
        tag = "EmbyHttpClient",
        message = "GET https://example.test → $status",
        context = LogContext(
            component = "EmbyHttpClient",
            operation = "HTTP请求",
            extras = mapOf(LogContext.EXTRA_HTTP_STATUS to status),
        ),
        traceId = "trace-1",
        requestId = "req-1",
    )
}
