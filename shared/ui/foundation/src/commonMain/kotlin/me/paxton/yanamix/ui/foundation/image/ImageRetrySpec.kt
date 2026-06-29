package me.paxton.yanamix.ui.foundation.image

import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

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
    const val maxRetries: Int = 3
    val initialDelay: Duration = 2.seconds
    val maxDelay: Duration = 30.seconds
    private const val multiplier: Int = 2

    fun delayFor(failureCount: Int): Duration {
        var delay = initialDelay
        repeat((failureCount - 1).coerceAtLeast(0)) {
            delay = (delay * multiplier).coerceAtMost(maxDelay)
        }
        return delay.coerceAtMost(maxDelay)
    }
}
