package me.paxton.yanamix.platform.api.logging

/**
 * 日志追踪上下文传播（trace / request）。
 *
 * 目的：把「一次业务操作」与它触发的「HTTP 请求（含重定向跳转）」在日志里关联起来，
 * 使日志查看器能以「操作为父、请求为子」两级展示。
 *
 * 机制（JVM actual）：基于 ThreadLocal + kotlinx.coroutines 的 asContextElement()，
 * 把 traceId / requestId 镜像到协程恢复所在线程，供 Ktor 的非 suspend 日志回调同步读取。
 * 已通过 spike 验证：单请求 REQUEST/RESPONSE 两条回调、以及重定向跟随后的回调，均能读到；
 * 并发操作之间互不串味。
 *
 * 分层约定：
 * - [withNewTrace]：业务操作入口包裹一次。语义为「有则复用、无则新建」：进入时若当前协程上下文
 *   已在某个 trace 内则复用其 traceId，否则生成新的。使上层缓存操作（CachingMediaRepository 先开
 *   trace）与其下游 datasource（TracingMediaDatasource 再包一层）能聚到同一操作节点，而非各开一个
 *   traceId 分裂成两个节点。并发/顺序的兄弟操作进入时 currentTraceId() 为 null，仍各自新建，互不串味。
 * - [withNewRequest]：单次 HTTP 逻辑请求入口（如 EmbyHttpClient.execute）包裹一次，生成新的
 *   requestId；该请求内部 Ktor 自动跟随的 307/308 重定向天然共享同一 requestId，故重定向链的
 *   所有日志会聚成同一个「请求」子节点。
 * - [currentTraceId] / [currentRequestId]：同步读取，供 StorageBackedLogger 在 log() 同步段捕获。
 *
 * 平台约束：actual 依赖 JVM ThreadLocal，仅在 androidMain / desktopMain 提供。当前两个目标平台
 * 均为 JVM，覆盖完整。无 trace 上下文时（如未包裹的调用、弹幕源）返回 null，日志照常平铺展示。
 */
expect suspend fun <T> withNewTrace(block: suspend () -> T): T

/**
 * 在指定的 [traceId] 上下文中执行 suspend [block]（无条件采用传入 id，不复用亦不新建）。
 *
 * 与 [withNewTrace]（有则复用无则新建）职责不同：本函数用于把「父操作的 traceId」显式传播进一个
 * **不继承父协程上下文**的新协程作用域。典型场景——CachingMediaRepository 陈旧命中时，把回源刷新丢进
 * 独立的 refreshScope.launch；该协程树不继承父 trace 的 ThreadLocal 镜像，需在协程体首行用本函数
 * 重新把父 traceId 设入，使后台回源触发的 datasource → HTTP 日志并入「那条陈旧命中的操作节点」，
 * 而非另起一个独立节点。[traceId] 为 null 时等价于「无 trace 上下文」执行。
 *
 * 机制同 [withNewTrace]：withContext(asContextElement(traceId))，故 block 内即便切线程/挂起，
 * ThreadLocal 镜像仍随协程恢复正确重建（区别于非 suspend 的 [withTraceContext]，后者一旦挂起切线程即失效）。
 */
expect suspend fun <T> withTraceId(traceId: String?, block: suspend () -> T): T

expect suspend fun <T> withNewRequest(block: suspend () -> T): T

expect fun currentTraceId(): String?

expect fun currentRequestId(): String?

/**
 * 在给定的 trace / request 上下文中同步执行 [block]（不新建 id，用传入值）。
 * 用途：HTTP 日志在 Ktor HttpSend 拦截器里记录，而拦截器可能运行在脱离业务协程的作用域
 * （如 launch(NonCancellable) 里的上报），导致 asContextElement 的 ThreadLocal 镜像失效、
 * currentTraceId() 读到 null。改由调用方在能确定 id 的地方（execute 内经请求 attributes 传递）
 * 显式取出 traceId/requestId，用本函数临时设入 ThreadLocal 后再调 logger.log()，
 * 使 StorageBackedLogger 的同步捕获能拿到正确值。非 suspend：捕获在 log() 内同步完成。
 */
expect fun <T> withTraceContext(traceId: String?, requestId: String?, block: () -> T): T

