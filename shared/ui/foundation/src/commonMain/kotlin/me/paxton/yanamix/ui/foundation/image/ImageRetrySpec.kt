package me.paxton.yanamix.ui.foundation.image

import kotlin.time.Duration
import me.paxton.yanamix.ui.foundation.retry.RetrySpec

/**
 * 图片加载失败退避重试参数集中常量。
 *
 * 依据：图片加载失败多为网络抖动或服务端临时不可用，短退避可覆盖瞬时故障；
 * 达到 maxRetries 后判为持续性故障，停止以免无效重试占用带宽。正常成功路径不受影响。
 *
 * delayFor(failureCount) 返回第 failureCount 次失败后的退避延时（指数增长，封顶 maxDelay）：
 * failureCount=1 -> initialDelay；之后每多一次失败乘以 multiplier，封顶 maxDelay。
 */
internal object ImageRetrySpec {
    const val maxRetries: Int = RetrySpec.maxRetries
    val initialDelay: Duration = RetrySpec.initialDelay
    val maxDelay: Duration = RetrySpec.maxDelay

    fun delayFor(failureCount: Int): Duration = RetrySpec.delayFor(failureCount)
}
