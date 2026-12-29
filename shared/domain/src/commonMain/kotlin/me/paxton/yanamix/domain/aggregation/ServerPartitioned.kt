package me.paxton.yanamix.domain.aggregation

import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.server.ServerProfile

/**
 * 聚合模式下「按服务器分区」的结果骨架，供聚合搜索、聚合收藏、聚合历史三处共用（ADR-0042）。
 *
 * 聚合 = 向多个「参与聚合」的服务器扇出同一请求，结果按来源服务器分区呈现，不去重、不跨服务器判同
 * （判同只发生在详情页，见 [MediaMatch]）。每个分区独立携带自己的加载/成功/降级状态，使某台服务器
 * 失败时能在对应分区显式暴露，而不牵连其他分区（AGENTS.md：显式暴露问题、不静默吞错）。
 */
data class ServerPartitioned<T>(
    val partitions: List<ServerPartition<T>>,
)

/**
 * 按服务器身份替换一个既有分区，同时保留 [partitions] 的持久化服务器顺序。
 *
 * 渐进 fan-out、自动重试和手动重试都会通过同一 reducer 提交结果。未知服务器不追加：它表示更新属于
 * 已被新 query/tab/media 取代的旧请求，调用方的 generation guard 会负责记录/拒绝该陈旧结果。
 */
fun <T> ServerPartitioned<T>.replacePartition(updated: ServerPartition<T>): ServerPartitioned<T> {
    val index = partitions.indexOfFirst { it.server.id == updated.server.id }
    if (index < 0) return this
    return copy(
        partitions = partitions.toMutableList().apply { this[index] = updated },
    )
}

/** 仅用于同一次查询的分区刷新。成功的空列表和有内容的部分结果均以新响应为准。 */
fun <T> ServerPartitioned<T>.replacePartitionKeepingItems(updated: ServerPartition<T>): ServerPartitioned<T> =
    replacePartition(updated.keepingItemsFrom(partitions))

/** 按新骨架的服务器顺序保留仍参与本次刷新的分区，不恢复已退出的服务器。 */
fun <T> ServerPartitioned<T>.preserveItemsFrom(previous: List<ServerPartition<T>>): ServerPartitioned<T> =
    copy(partitions = partitions.map { it.keepingItemsFrom(previous) })

private fun <T> ServerPartition<T>.keepingItemsFrom(previous: List<ServerPartition<T>>): ServerPartition<T> {
    if (items.isNotEmpty() || status == PartitionStatus.Success) return this
    val old = previous.firstOrNull { it.server.id == server.id } ?: return this
    return copy(items = old.items)
}

/**
 * 单台服务器的分区结果。[server] 标明来源，[items] 为该服务器返回的内容，[status] 表达该分区自身的
 * 加载状态与失败原因。[items] 与 [status] 相互独立：[PartitionStatus.Degraded] 时 [items] 通常为空，
 * 但不强制——保留「部分成功 + 降级提示」的表达空间，不做无依据截断。
 */
data class ServerPartition<T>(
    val server: ServerProfile,
    val items: List<T>,
    val status: PartitionStatus,
)

/**
 * 分区加载状态。[Degraded] 直接承载既有 [DomainError]，从而复用其错误分类
 * （NotFound / Unauthorized / Unsupported / Validation / NetworkFailure / ResponseFailure / StorageFailure / ExternalFailure），
 * 满足 AGENTS.md「区分网络失败 / 状态码错误 / 服务端异常」，不新造平行错误类型。
 */
sealed interface PartitionStatus {
    data object Loading : PartitionStatus

    data object Success : PartitionStatus

    data class Degraded(val error: DomainError) : PartitionStatus
}
