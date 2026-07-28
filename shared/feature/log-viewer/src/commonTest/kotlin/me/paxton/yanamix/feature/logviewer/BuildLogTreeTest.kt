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

    private fun assertSingleOperation(nodes: List<LogNode>): LogNode.Operation {
        assertEquals(1, nodes.size)
        return nodes.first() as LogNode.Operation
    }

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
