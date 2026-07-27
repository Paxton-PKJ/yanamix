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
