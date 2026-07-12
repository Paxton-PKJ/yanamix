package me.paxton.yanamix.ui.foundation.image

import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.snapshots.SnapshotStateMap

/**
 * 进程级图片加载失败追踪。key = 完整请求失败身份（source scope + decode class）。
 *
 * - 记录每个请求身份的连续失败次数；达到 [ImageRetrySpec.maxRetries] 后视为「已放弃」，停止自动重试。
 * - 使用 SnapshotStateMap，使其在 Composable 中读取（如 [isGivenUp]）能订阅变更触发重组。
 * - consumer 挂载/卸载不修改共享失败状态；只有成功、显式重试或 clear-all 会清除计数。
 * - 不设上限：条目为结构化字符串 key + 整数计数，开销极小，进程寿命有限。
 */
class FailedImageRegistry {
    private val failureCounts: SnapshotStateMap<ImageFailureKey, Int> = mutableStateMapOf()

    fun count(key: ImageFailureKey): Int = failureCounts[key] ?: 0

    fun isGivenUp(key: ImageFailureKey): Boolean = count(key) >= ImageRetrySpec.maxRetries

    /** 累计一次失败并返回最新计数。 */
    fun increment(key: ImageFailureKey): Int {
        val next = count(key) + 1
        failureCounts[key] = next
        return next
    }

    /** 成功只清除对应请求身份的连续失败计数。 */
    fun markSuccess(key: ImageFailureKey) {
        failureCounts.remove(key)
    }

    /** 用户显式重试只重置对应请求身份，不影响同 URL 的其它用户或 decode class。 */
    fun retry(key: ImageFailureKey) {
        failureCounts.remove(key)
    }

    fun clearAll() {
        failureCounts.clear()
    }
}
