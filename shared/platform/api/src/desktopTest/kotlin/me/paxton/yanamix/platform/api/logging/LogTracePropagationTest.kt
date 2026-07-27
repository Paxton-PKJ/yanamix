package me.paxton.yanamix.platform.api.logging

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 阶段 1d：验证 traceId / requestId 传播链路端到端成立（不经 Emby，纯 platform:api 层）。
 *
 * 核心断言在「同步捕获」这一环：StorageBackedLogger.log() 在调用方线程同步读取
 * currentTraceId()/currentRequestId()。这里用一个在 delegate.log() 内同步读取二者的假 logger，
 * 直接复刻该时机——绕开 storage.append 的 Dispatchers.Default 异步，聚焦传播本身。
 */
class LogTracePropagationTest {

    private data class Seen(val message: String, val traceId: String?, val requestId: String?)

    // 假 delegate：在 log() 同步段读取当前 trace/request，与 StorageBackedLogger 的捕获时机一致。
    private class CapturingLogger(val seen: MutableList<Seen>) : AppLogger {
        override fun log(
            level: LogLevel,
            tag: String,
            message: String,
            cause: Throwable?,
            context: LogContext?,
        ) {
            seen += Seen(message, currentTraceId(), currentRequestId())
        }
    }

    @Test
    fun noTraceContextYieldsNulls() {
        val seen = mutableListOf<Seen>()
        val logger = CapturingLogger(seen)

        logger.log(LogLevel.Info, "Tag", "无 trace 上下文")

        assertEquals(1, seen.size)
        assertNull(seen[0].traceId, "无 withNewTrace 包裹时 traceId 应为 null")
        assertNull(seen[0].requestId, "无 withNewRequest 包裹时 requestId 应为 null")
    }

    @Test
    fun traceIdVisibleWithinOperation() = kotlinx.coroutines.test.runTest {
        val seen = mutableListOf<Seen>()
        val logger = CapturingLogger(seen)

        var traceInside: String? = null
        withNewTrace {
            traceInside = currentTraceId()
            logger.log(LogLevel.Debug, "EmbyDatasource", "获取继续观看")
        }

        assertNotNull(traceInside, "withNewTrace 内 currentTraceId 不应为 null")
        assertEquals(traceInside, seen.single().traceId, "业务日志应看到操作的 traceId")
        assertNull(seen.single().requestId, "未包裹 withNewRequest，requestId 应为 null")
    }

    @Test
    fun requestIdSharedAcrossRedirectChainWithinSameRequest() = kotlinx.coroutines.test.runTest {
        // 模拟：一个操作内发起一次逻辑请求，请求内部产生多条日志（REQUEST → 307 → 重定向 REQUEST → 200）。
        // 它们都在同一个 withNewRequest 内，应共享同一 requestId，从而在 UI 聚成同一「请求」子节点。
        val seen = mutableListOf<Seen>()
        val logger = CapturingLogger(seen)

        withNewTrace {
            withNewRequest {
                logger.log(LogLevel.Verbose, "EmbyHttpClient", "REQUEST /Items/Resume")
                logger.log(LogLevel.Verbose, "EmbyHttpClient", "RESPONSE 307")
                logger.log(LogLevel.Verbose, "EmbyHttpClient", "REQUEST cdn/Items/Resume")
                logger.log(LogLevel.Verbose, "EmbyHttpClient", "RESPONSE 200")
            }
        }

        val requestIds = seen.map { it.requestId }.toSet()
        assertEquals(1, requestIds.size, "重定向链内所有日志应共享同一 requestId")
        assertNotNull(requestIds.single(), "requestId 不应为 null")
        val traceIds = seen.map { it.traceId }.toSet()
        assertEquals(1, traceIds.size, "同一操作内所有日志应共享同一 traceId")
    }

    @Test
    fun twoRequestsWithinOperationGetDistinctRequestIdsButSameTrace() = kotlinx.coroutines.test.runTest {
        // 一个操作内两次逻辑请求（如 latest 的 Suggestions + hydrate）：traceId 相同、requestId 不同，
        // 使 UI 在同一操作父节点下聚出两个请求子节点。
        val seen = mutableListOf<Seen>()
        val logger = CapturingLogger(seen)

        withNewTrace {
            logger.log(LogLevel.Debug, "EmbyDatasource", "获取推荐内容")
            withNewRequest { logger.log(LogLevel.Verbose, "EmbyHttpClient", "REQUEST Suggestions") }
            withNewRequest { logger.log(LogLevel.Verbose, "EmbyHttpClient", "REQUEST Items?Ids=") }
        }

        val opLog = seen.first { it.message == "获取推荐内容" }
        val req1 = seen.first { it.message == "REQUEST Suggestions" }
        val req2 = seen.first { it.message == "REQUEST Items?Ids=" }

        assertEquals(opLog.traceId, req1.traceId, "请求应继承操作 traceId")
        assertEquals(opLog.traceId, req2.traceId, "请求应继承操作 traceId")
        assertNull(opLog.requestId, "操作本身的日志无 requestId")
        assertNotNull(req1.requestId)
        assertNotNull(req2.requestId)
        assertTrue(req1.requestId != req2.requestId, "两次逻辑请求应有不同 requestId")
    }

    @Test
    fun concurrentOperationsDoNotLeakTraceIds() = kotlinx.coroutines.test.runTest {
        // 并发 fan-out（多服务器）：每个操作的日志只应看到自己的 traceId，无串味。
        val seen = java.util.concurrent.CopyOnWriteArrayList<Seen>()
        val logger = CapturingLogger(seen as MutableList<Seen>)

        withContext(Dispatchers.Default) {
            listOf("op-A", "op-B", "op-C").map { name ->
                async {
                    withNewTrace {
                        val tid = currentTraceId()
                        logger.log(LogLevel.Debug, "EmbyDatasource", "$name#$tid")
                    }
                }
            }.awaitAll()
        }

        // 每条日志 message 里带了它当时读到的 traceId，校验与捕获到的一致（无错位）。
        seen.forEach { entry ->
            val tidInMessage = entry.message.substringAfter("#")
            assertEquals(entry.traceId, tidInMessage, "并发下 traceId 串味：${entry.message}")
        }
        assertEquals(3, seen.map { it.traceId }.toSet().size, "三个并发操作应有三个不同 traceId")
    }
}
