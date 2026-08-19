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
 * - [pageScopeContextElement] / [withPageScope]：页面归属。由页面作用域创建时绑定一次，其下所有
 *   协程自动继承，故业务代码（StateHolder / repository / datasource）无需感知页面概念。
 * - [currentTraceId] / [currentRequestId] / [currentPageScope]：同步读取，供 StorageBackedLogger
 *   在 log() 同步段捕获。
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
 * 当前协程上下文所属的**页面标识**（路由类简单名，如 `Library`）。同步读取，供 [StorageBackedLogger]
 * 在 log() 同步段捕获后写入 [LogEntry.pageScope]。
 *
 * 语义是「**发起**这次操作的页面」，不是「日志写入时用户所在的页面」。故由页面自身的作用域携带
 * （见 [pageScopeContextElement]），而不是读某个随导航变化的全局当前路由——后者会让后台刷新、
 * 预热、离屏完成的请求全部记成用户当时碰巧所在的页面（图片日志曾犯此错，见 ADR-0048 决策 12）。
 *
 * 无页面上下文时返回 null（如应用启动期、纯后台任务），日志查看器不显示页面标签。
 */
expect fun currentPageScope(): String?

/**
 * 返回携带 [pageScope] 的 CoroutineContext.Element，用于把页面归属绑定到某个作用域。
 *
 * 两个注入点（均为「页面创建时绑定一次」，故其下所有协程自动继承，无需逐调用点传参）：
 * - push 子页：`AppNavigationState.entryHolder` 为每个路由条目新建作用域时并入本元素。
 * - 根页：Holder 构造时传入固定页面标识，由壳层并入其作用域。
 *
 * 返回值为 ThreadContextElement，故协程挂起/切线程后 ThreadLocal 镜像仍随恢复正确重建。
 */
expect fun pageScopeContextElement(pageScope: String?): kotlin.coroutines.CoroutineContext.Element

/**
 * 在指定 [pageScope] 上下文中执行 suspend [block]。
 *
 * 用于**不继承父协程上下文**的独立作用域（如缓存层后台刷新的 refreshScope.launch），使其日志仍归属
 * 发起页面而非无页面。与 [withTraceId] 同一用途、同一机制。
 */
expect suspend fun <T> withPageScope(pageScope: String?, block: suspend () -> T): T

/**
 * 在给定的 trace / request 上下文中同步执行 [block]（不新建 id，用传入值）。
 * 用途：HTTP 日志在 Ktor HttpSend 拦截器里记录，而拦截器可能运行在脱离业务协程的作用域
 * （如 launch(NonCancellable) 里的上报），导致 asContextElement 的 ThreadLocal 镜像失效、
 * currentTraceId() 读到 null。改由调用方在能确定 id 的地方（execute 内经请求 attributes 传递）
 * 显式取出 traceId/requestId，用本函数临时设入 ThreadLocal 后再调 logger.log()，
 * 使 StorageBackedLogger 的同步捕获能拿到正确值。非 suspend：捕获在 log() 内同步完成。
 */
expect fun <T> withTraceContext(traceId: String?, requestId: String?, block: () -> T): T

