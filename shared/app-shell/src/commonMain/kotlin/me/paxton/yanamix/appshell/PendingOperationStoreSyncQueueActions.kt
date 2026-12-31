package me.paxton.yanamix.appshell

import me.paxton.yanamix.data.sync.PendingOperationStore
import me.paxton.yanamix.feature.synccenter.SyncQueueActions

/**
 * 生产实现：把 [SyncQueueActions] 原样委托给 `shared/data` 的 `PendingOperationStore`。
 *
 * **本文件是本模块唯一允许出现 `PendingOperationStore` 的地方**：feature 层只经由 data 层暴露的
 * 状态与动作类型工作，不直接依赖 SQLDelight 或缓存实现（stage plan §3 的依赖方向）。动作结果在此
 * 处不求值——见 [SyncQueueActions] 的说明（结果只能经队列订阅反映）。
 */
class PendingOperationStoreSyncQueueActions(
    private val store: PendingOperationStore,
) : SyncQueueActions {
    override suspend fun cancel(id: Long) {
        store.cancelPending(id)
    }

    override suspend fun retry(id: Long) {
        store.retryFailed(id)
    }

    override suspend fun discard(id: Long) {
        store.discardFailed(id)
    }

    override suspend fun clearQueue() {
        store.clearQueue()
    }
}
