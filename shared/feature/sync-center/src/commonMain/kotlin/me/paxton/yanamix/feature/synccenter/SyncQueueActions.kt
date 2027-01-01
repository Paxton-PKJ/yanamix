package me.paxton.yanamix.feature.synccenter

import me.paxton.yanamix.domain.error.DomainResult

/**
 * 同步中心对队列的**动作面**——本模块唯一需要的数据层写能力。
 *
 * 生产实现在同模块的适配器类里（接口的唯一实现，位于同名文件）：该文件是本模块**唯一**直接接触
 * data 层队列存储的地方——本接口自身只用 data 层暴露的状态与值类型。
 *
 * **为什么四个动作只返回 `DomainResult<Unit>` 而非业务去向。** 业务去向不参与界面分支：取消是否生效
 * （行已进入 InFlight / 已被同步成功删掉）、重试的三种去向（重新排队 / 被更新的意图取代 / 行已不存在）、
 * 清空实际删了几行，全都表现为**队列订阅的重发射**——界面唯一的状态来源（ADR-0072 决策 A 的硬约束：
 * UI 跟随即 SQL 派生，不得在动作路径上做任何本地状态修改，也就不得据返回值做第二套分支）。
 * 仅在本地存储读写失败时通过 `DomainResult.Failure(DomainError.StorageFailure)` 向界面报告错误，
 * 让用户看到本地化提示，同时列表内容仍严格保持不变直到上游重发射。
 */
interface SyncQueueActions {
    suspend fun cancel(id: Long): DomainResult<Unit>

    suspend fun retry(id: Long): DomainResult<Unit>

    suspend fun discard(id: Long): DomainResult<Unit>

    suspend fun clearQueue(): DomainResult<Unit>
}
