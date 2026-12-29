package me.paxton.yanamix.data.aggregation

import me.paxton.yanamix.domain.repository.Resource
import me.paxton.yanamix.domain.server.ServerProfile

/**
 * 响应式聚合输出（ADR-0066 §2 / P2d）：先给出参与聚合的完整服务器骨架，再按服务器各自发出
 * 一份独立的 [Resource]。
 *
 * **为什么是嵌套而不是压平**：这里有两个正交的轴——「骨架建不建得起来」（外层 `DomainResult`，
 * 取不到服务器清单就连分区依据都没有）与「每台服务器进展如何」（本类型）。ADR-0066 §2 明确要求
 * 沿用 [ServerPartitionUpdate] 已经确立的嵌套形状，不把扇出的 N 元结构压成一个页面级状态：
 * **每台服务器有自己的本地值、自己的新鲜度、自己的失败**，聚合页没有单一的「加载中」。
 *
 * 与 [ServerPartitionUpdate] 的区别只在内层载荷：那里是已经判过状态的
 * [me.paxton.yanamix.domain.aggregation.ServerPartition]（一次性快照语义），这里是长期订阅的
 * [Resource]（值、新鲜度、后台重新校验与失败正交）。
 * 把 `Resource` 投影成 `PartitionStatus` 是 **feature 层**的关注点：`PartitionStatus.Degraded.error`
 * 还被自动分区重试的判据 `hasRetryableContentFailure()` 消费（它控制发不发网络请求），
 * 因此 ADR-0066 §2 裁定 `PartitionStatus` **保留**、不合并进 `Resource`。
 */
sealed interface ServerResourceUpdate<T> {
    /**
     * 参与聚合的服务器清单，顺序沿用服务器管理页顺序。
     *
     * 只给清单、不给状态：此时每台服务器都还没有任何本地读结果，凭空造一个状态就等于在数据层
     * 替 UI 决定「先画什么」。空清单表示无服务器参与聚合，由上层呈现空态。
     */
    data class Initialized<T>(val servers: List<ServerProfile>) : ServerResourceUpdate<T>

    /** [server] 上这份载荷的最新本地状态。同一台服务器会随其数据库变化重复发出。 */
    data class Updated<T>(
        val server: ServerProfile,
        val resource: Resource<List<T>>,
    ) : ServerResourceUpdate<T>
}
