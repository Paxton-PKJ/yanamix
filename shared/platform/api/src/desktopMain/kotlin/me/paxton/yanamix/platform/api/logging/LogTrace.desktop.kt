package me.paxton.yanamix.platform.api.logging

import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.withContext
import java.util.UUID

// JVM ThreadLocal + asContextElement()：把 traceId / requestId / pageScope 镜像到协程恢复所在线程，
// 供 Ktor 非 suspend 日志回调同步读取（见 LogTrace.kt 顶部说明与 spike 验证结论）。
// android / desktop actual 实现完全一致（均为 JVM），如需改动请两处同步。
private val traceIdThreadLocal = ThreadLocal<String?>()
private val requestIdThreadLocal = ThreadLocal<String?>()

actual suspend fun <T> withNewTrace(block: suspend () -> T): T {
    // 「有则复用、无则新建」：一次业务操作只对应一个 traceId。若当前协程上下文已在某个 trace 内
    // （如 CachingMediaRepository 先开 trace 再调用下游 datasource 的 TracingMediaDatasource），
    // 复用外层 traceId，使缓存日志与它触发的 HTTP 日志聚到同一操作节点；否则生成新的 traceId。
    // 并发/顺序的兄弟操作进入时 currentTraceId() 为 null，仍各自新建，互不串味。
    val existing = traceIdThreadLocal.get()
    if (existing != null) {
        return block()
    }
    val traceId = UUID.randomUUID().toString()
    return withContext(traceIdThreadLocal.asContextElement(traceId)) {
        block()
    }
}

actual suspend fun <T> withTraceId(traceId: String?, block: suspend () -> T): T {
    // 无条件采用传入 traceId（区别于 withNewTrace 的「有则复用无则新建」）：用于把父 trace 显式传播进
    // 独立 scope.launch 协程。traceId 为 null 时等价于「无 trace 上下文」执行 block。
    // 机制：withContext(asContextElement(traceId))，故 block 内挂起/切线程后 ThreadLocal 镜像仍随协程
    // 恢复正确重建（与非 suspend 的 withTraceContext 不同，后者一旦挂起切线程即失效）。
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

private val pageScopeThreadLocal = ThreadLocal<String?>()

actual fun currentPageScope(): String? = pageScopeThreadLocal.get()

actual fun pageScopeContextElement(pageScope: String?): kotlin.coroutines.CoroutineContext.Element =
    pageScopeThreadLocal.asContextElement(pageScope)

actual suspend fun <T> withPageScope(pageScope: String?, block: suspend () -> T): T =
    withContext(pageScopeThreadLocal.asContextElement(pageScope)) {
        block()
    }

actual fun currentTraceId(): String? = traceIdThreadLocal.get()

actual fun currentRequestId(): String? = requestIdThreadLocal.get()

/**
 * 返回当前 traceId 的 CoroutineContext.Element，用于在 launch 时显式传递 trace 上下文。
 *
 * 典型用法：CachingMediaRepository 后台刷新协程在独立 refreshScope.launch 时，无法通过
 * withTraceId 包裹（因 launch 会立即返回），需在 launch 调用点通过 context 参数传递：
 *
 *     val traceContext = traceIdContextElement(currentTraceId())
 *     refreshScope.launch(traceContext) {
 *         // 协程体内 currentTraceId() 能读到父操作的 traceId
 *     }
 *
 * 返回值为 ThreadContextElement，使 traceId 在协程挂起/恢复时随线程切换自动同步到 ThreadLocal。
 */
fun traceIdContextElement(traceId: String?) = traceIdThreadLocal.asContextElement(traceId)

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
