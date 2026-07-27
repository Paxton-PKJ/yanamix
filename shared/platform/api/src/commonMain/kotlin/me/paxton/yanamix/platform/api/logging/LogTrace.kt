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
 * - [withNewTrace]：业务操作入口（如 EmbyDatasource 的每个方法）包裹一次，生成新的 traceId。
 * - [withNewRequest]：单次 HTTP 逻辑请求入口（如 EmbyHttpClient.execute）包裹一次，生成新的
 *   requestId；该请求内部 Ktor 自动跟随的 307/308 重定向天然共享同一 requestId，故重定向链的
 *   所有日志会聚成同一个「请求」子节点。
 * - [currentTraceId] / [currentRequestId]：同步读取，供 StorageBackedLogger 在 log() 同步段捕获。
 *
 * 平台约束：actual 依赖 JVM ThreadLocal，仅在 androidMain / desktopMain 提供。当前两个目标平台
 * 均为 JVM，覆盖完整。无 trace 上下文时（如未包裹的调用、弹幕源）返回 null，日志照常平铺展示。
 */
expect suspend fun <T> withNewTrace(block: suspend () -> T): T

expect suspend fun <T> withNewRequest(block: suspend () -> T): T

expect fun currentTraceId(): String?

expect fun currentRequestId(): String?
