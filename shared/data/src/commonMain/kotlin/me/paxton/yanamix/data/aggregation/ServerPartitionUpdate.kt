package me.paxton.yanamix.data.aggregation

import me.paxton.yanamix.domain.aggregation.ServerPartition
import me.paxton.yanamix.domain.aggregation.ServerPartitioned

/**
 * data 层渐进聚合输出：先建立完整服务器骨架，再按单服务器完成顺序提交更新。
 * 页面持有的权威快照仍是 domain [ServerPartitioned]，此事件只表达 use-case 的增量传输语义。
 */
sealed interface ServerPartitionUpdate<T> {
    data class Initialized<T>(val value: ServerPartitioned<T>) : ServerPartitionUpdate<T>

    data class Updated<T>(val partition: ServerPartition<T>) : ServerPartitionUpdate<T>
}
