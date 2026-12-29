package me.paxton.yanamix.data

import kotlinx.coroutines.CancellationException
import me.paxton.yanamix.domain.error.DomainResult

/**
 * data 层各仓储「本地存储异常 → [DomainResult.Failure]」的唯一实现。
 *
 * 取消是结构化并发的控制流，必须原样重抛，不得映射成界面可见的存储失败；其余异常交给 [mapFailure]。
 * 各调用方仍各自给出错误类型与消息：同步队列持久化的 error_kind 与日志按类型名区分
 * StorageFailure / ExternalFailure / PlaybackError.StorageFailure，统一类型会改变已落盘与已展示的语义。
 */
internal suspend inline fun <T> mapStorageErrors(
    mapFailure: (Throwable) -> DomainResult<T>,
    block: () -> DomainResult<T>,
): DomainResult<T> = try {
    block()
} catch (error: CancellationException) {
    throw error
} catch (error: Throwable) {
    mapFailure(error)
}
