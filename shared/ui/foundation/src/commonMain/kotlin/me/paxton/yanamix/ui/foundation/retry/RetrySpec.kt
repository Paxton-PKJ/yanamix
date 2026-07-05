package me.paxton.yanamix.ui.foundation.retry

import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * 通用 UI 内容加载失败退避重试参数。
 *
 * 必须有这层限制的原因：图片加载与详情页选轨/播放信息预览都属于用户正在浏览的 UI 内容请求，
 * 失败常见于网络抖动或服务端临时不可用；短退避可覆盖瞬时故障，达到 maxRetries 后停止以免
 * 无效请求持续占用网络和服务器资源。正常成功路径不受影响。
 */
object RetrySpec {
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
