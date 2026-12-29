package me.paxton.yanamix.data.aggregation

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import me.paxton.yanamix.domain.aggregation.PartitionStatus
import me.paxton.yanamix.domain.aggregation.ServerPartition
import me.paxton.yanamix.domain.aggregation.ServerPartitioned
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.media.CachePolicy
import me.paxton.yanamix.domain.repository.Resource
import me.paxton.yanamix.domain.server.ServerProfile

/**
 * 把一次「按服务器的列表查询」并发扇出到多台服务器，按服务器分区收敛结果（ADR-0042）。
 *
 * 每台服务器一个分区：
 * - 该服务器查询 [DomainResult.Success] → [PartitionStatus.Success]，携带其条目；
 * - 该服务器查询 [DomainResult.Failure] → [PartitionStatus.Degraded]，携带真实 [me.paxton.yanamix.domain.error.DomainError]。
 *
 * 单台失败**只**降级该分区、不影响其它分区，也不把失败伪造成「正常无数据」（AGENTS.md 错误处理原则）。
 * 这里**不**设任何扇出超时 / 条数上限 / 重试上限：并发交由结构化并发（[coroutineScope]）管理，
 * 取消/断网/状态码错误由各分区的 [DomainResult.Failure] 显式承载（ADR-0042 §无依据限制约束）。
 *
 * 分区顺序与 [servers] 入参顺序一致（调用方已按服务器管理页顺序传入）。
 */
internal fun <T> fanOutByServer(
    servers: List<ServerProfile>,
    query: suspend (ServerProfile) -> DomainResult<List<T>>,
): Flow<ServerPartitionUpdate<T>> = channelFlow {
    send(
        ServerPartitionUpdate.Initialized(
            ServerPartitioned(
                servers.map { server ->
                    ServerPartition(
                        server = server,
                        items = emptyList(),
                        status = PartitionStatus.Loading,
                    )
                },
            ),
        ),
    )
    servers.forEach { server ->
        launch {
            send(ServerPartitionUpdate.Updated(loadServerPartition(server, query)))
        }
    }
}

/**
 * 响应式扇出（ADR-0066 §2 / P2d）：先送出服务器骨架，再让**每台服务器各自订阅**自己的
 * [Resource]，任一服务器的本地数据变化都只发出它自己那一条更新。
 *
 * 与 [fanOutByServer] 的关键差别是生命周期：那里每台服务器答一次就结束，这里每台服务器是一条
 * 长期订阅，[channelFlow] 直到调用方取消才结束。这正是取代 `CachedContentRefreshed` 事件重读的
 * 机制——后台刷新落库后，SQL 订阅自己就会发出新值，不需要一条粗粒度事件把整页叫醒。
 *
 * 单台服务器的失败由它自己那份 [Resource.lastFailure] 承载，**不牵连其它分区**、不吞错：
 * 各订阅相互独立，一台失败既不会终止 [channelFlow]，也不会让别的服务器少发一次更新。
 * 这里同样**不**设扇出超时 / 条数上限 / 重试上限（沿用 [fanOutByServer] 的同一条约束）。
 */
internal fun <T> fanOutResourceByServer(
    servers: List<ServerProfile>,
    observe: (ServerProfile) -> Flow<Resource<List<T>>>,
): Flow<ServerResourceUpdate<T>> = channelFlow {
    send(ServerResourceUpdate.Initialized(servers))
    servers.forEach { server ->
        launch {
            observe(server).collect { resource ->
                send(ServerResourceUpdate.Updated(server, resource))
            }
        }
    }
}

/** 单服务器读取与结果映射的唯一实现，供初次 fan-out、自动重试和手动重试共同复用。 */
internal suspend fun <T> loadServerPartition(
    server: ServerProfile,
    query: suspend (ServerProfile) -> DomainResult<List<T>>,
): ServerPartition<T> = when (val result = query(server)) {
    is DomainResult.Success -> ServerPartition(
        server = server,
        items = result.value,
        status = PartitionStatus.Success,
    )
    is DomainResult.Failure -> ServerPartition(
        server = server,
        items = emptyList(),
        status = PartitionStatus.Degraded(result.error),
    )
}

/**
 * P7.1b（ADR-0070 §6 判据 1 / ADR-0066 §6）：把单服务器的响应式列表读**折叠一次**回
 * `DomainResult`，供 `*Partition` 一次性读使用（聚合分区重试是并列迁移期最后一处存量
 * suspend 调用点；其一次性语义由本助手承担，Route 的重试接线不变）。
 *
 * 按 [CachePolicy] 分流（实核 `CachingMediaRepository` 的 `cachedLoad` 与
 * `observeCachedResource` 两段生产源码的语义对照）：
 *
 * | cachePolicy | 取哪一发 | 转 `DomainResult` |
 * |---|---|---|
 * | [CachePolicy.ForceRefresh] | `first { !it.isRevalidating }`（首发可能带陈旧 value 且 `isRevalidating=true`，**不能取**） | `lastFailure != null` ⇒ [DomainResult.Failure][me.paxton.yanamix.domain.error.DomainResult.Failure]（即便 value 非空——旧 suspend 直接返回 refresh 的 Failure）；否则 `Success(value)` |
 * | [CachePolicy.Default] | `first { it.value != null \|\| !it.isRevalidating }`（陈旧命中即取旧值，不等刷新——等了就把「先本地再后台」变成「等网络」） | `value != null` ⇒ `Success(value)`；否则 `Failure(lastFailure)` |
 * | [CachePolicy.CacheOnly] | 同 `Default`（首发即终态：Hit 有值 / Miss 带 NotFound） | 同上 |
 *
 * 与 `CachingMediaRepositoryTest.readOnce` 同源（同一张语义表）：那边是测试侧独立
 * oracle，两边**不得互相引用**——生产代码不依赖测试，测试 oracle 不依赖生产实现，
 * 等价性由「同一语义表 + 两边各自的红绿证据」保证。
 */
internal suspend fun <T> Flow<Resource<List<T>>>.awaitOnce(cachePolicy: CachePolicy): DomainResult<List<T>> {
    val resource = if (cachePolicy == CachePolicy.ForceRefresh) {
        first { !it.isRevalidating }
    } else {
        first { it.value != null || !it.isRevalidating }
    }
    return if (resource.value != null && (cachePolicy != CachePolicy.ForceRefresh || resource.lastFailure == null)) {
        DomainResult.Success(resource.value!!)
    } else {
        DomainResult.Failure(resource.lastFailure!!)
    }
}
