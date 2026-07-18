package me.paxton.yanamix.data.aggregation

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import me.paxton.yanamix.domain.aggregation.PartitionStatus
import me.paxton.yanamix.domain.aggregation.ServerPartition
import me.paxton.yanamix.domain.aggregation.ServerPartitioned
import me.paxton.yanamix.domain.error.DomainResult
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
