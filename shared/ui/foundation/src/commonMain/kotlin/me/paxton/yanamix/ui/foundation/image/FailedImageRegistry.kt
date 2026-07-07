package me.paxton.yanamix.ui.foundation.image

import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.snapshots.SnapshotStateMap

/**
 * 进程级图片加载失败追踪。key = 图片 URL（token 经 header 注入，URL 天然稳定）。
 *
 * - 记录每个 URL 的连续失败次数；达到 [ImageRetrySpec.maxRetries] 后视为「已放弃」，停止自动重试。
 * - 使用 SnapshotStateMap，使其在 Composable 中读取（如 isGivenUp）能订阅变更触发重组。
 * - 不设上限：条目为字符串 key + 整数计数，开销极小，进程寿命有限。
 */
class FailedImageRegistry {
    private val failureCounts: SnapshotStateMap<String, Int> = mutableStateMapOf()

    fun count(url: String): Int = failureCounts[url] ?: 0

    fun isGivenUp(url: String): Boolean = count(url) >= ImageRetrySpec.maxRetries

    /** 累计一次失败并返回最新计数。 */
    fun increment(url: String): Int {
        val next = count(url) + 1
        failureCounts[url] = next
        return next
    }

    /** 清除该 URL 的失败计数（加载成功后清零，或组件重新挂载时清放弃标记以触发自然重新加载）。 */
    fun clear(url: String) {
        failureCounts.remove(url)
    }
}
