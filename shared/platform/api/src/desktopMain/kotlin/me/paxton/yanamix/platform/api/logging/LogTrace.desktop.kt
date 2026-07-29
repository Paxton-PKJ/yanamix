package me.paxton.yanamix.platform.api.logging

import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.withContext
import java.util.UUID

// JVM ThreadLocal + asContextElement()：把 traceId / requestId 镜像到协程恢复所在线程，
// 供 Ktor 非 suspend 日志回调同步读取（见 LogTrace.kt 顶部说明与 spike 验证结论）。
// android / desktop actual 实现完全一致（均为 JVM），如需改动请两处同步。
private val traceIdThreadLocal = ThreadLocal<String?>()
private val requestIdThreadLocal = ThreadLocal<String?>()

actual suspend fun <T> withNewTrace(block: suspend () -> T): T {
    val traceId = UUID.randomUUID().toString()
    return withContext(traceIdThreadLocal.asContextElement(traceId)) {
        block()
    }
}

actual suspend fun <T> withNewRequest(block: suspend () -> T): T {
    val requestId = UUID.randomUUID().toString()
    return withContext(requestIdThreadLocal.asContextElement(requestId)) {
        block()
    }
}

actual fun currentTraceId(): String? = traceIdThreadLocal.get()

actual fun currentRequestId(): String? = requestIdThreadLocal.get()

// 同步设入 traceId/requestId ThreadLocal 执行 block，结束后恢复原值（支持嵌套/复用）。
// 不新建 id：用调用方从请求 attributes 显式取出的可靠值，修复 Ktor 拦截器读不到镜像的问题。
actual fun <T> withTraceContext(traceId: String?, requestId: String?, block: () -> T): T {
    val prevTrace = traceIdThreadLocal.get()
    val prevRequest = requestIdThreadLocal.get()
    traceIdThreadLocal.set(traceId)
    requestIdThreadLocal.set(requestId)
    try {
        return block()
    } finally {
        traceIdThreadLocal.set(prevTrace)
        requestIdThreadLocal.set(prevRequest)
    }
}
