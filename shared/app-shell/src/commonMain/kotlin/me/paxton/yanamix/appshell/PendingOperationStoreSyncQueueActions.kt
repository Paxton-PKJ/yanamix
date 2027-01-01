package me.paxton.yanamix.appshell

import me.paxton.yanamix.data.sync.PendingOperationStore
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.feature.synccenter.SyncQueueActions

/**
 * 生产实现：把 [SyncQueueActions] 原样委托给 `shared/data` 的 `PendingOperationStore`。
 *
 * **本文件是本模块唯一允许出现 `PendingOperationStore` 的地方**：feature 层只经由 data 层暴露的
 * 状态与动作类型工作，不直接依赖 SQLDelight 或缓存实现（stage plan §3 的依赖方向）。业务去向在此
 * 处不暴露——只向上传播 `DomainResult<Unit>` 以便本地存储失败时展示错误反馈（ADR-0072 决策 A）。
 */
class PendingOperationStoreSyncQueueActions(
    private val store: PendingOperationStore,
) : SyncQueueActions {
    override suspend fun cancel(id: Long): DomainResult<Unit> = store.cancelPending(id).asUnitResult()

    override suspend fun retry(id: Long): DomainResult<Unit> = store.retryFailed(id).asUnitResult()

    override suspend fun discard(id: Long): DomainResult<Unit> = store.discardFailed(id).asUnitResult()

    override suspend fun clearQueue(): DomainResult<Unit> = store.clearQueue().asUnitResult()
}

private fun <T> DomainResult<T>.asUnitResult(): DomainResult<Unit> = when (this) {
    is DomainResult.Success -> DomainResult.Success(Unit)
    is DomainResult.Failure -> this
}
