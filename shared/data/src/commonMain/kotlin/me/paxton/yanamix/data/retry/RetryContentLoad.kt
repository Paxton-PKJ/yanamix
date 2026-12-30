package me.paxton.yanamix.data.retry

import kotlinx.coroutines.delay as coroutineDelay
import kotlin.time.Duration
import me.paxton.yanamix.domain.retry.RetrySpec

/**
 * 使用 [RetrySpec] 执行可替换内容读取。
 *
 * [initialFailureCount] 允许调用方把初次 fan-out 已经发生的一次失败计入同一预算：此时先退避再重试；
 * 手动重试传 0，首次请求立即执行。必须有失败预算的原因与参数依据统一记录在 [RetrySpec]，这里不复制参数。
 */
suspend fun <T> retryContentLoad(
    initialFailureCount: Int,
    isRetryableFailure: (T) -> Boolean,
    delay: suspend (Duration) -> Unit = ::defaultRetryDelay,
    load: suspend () -> T,
): T {
    require(initialFailureCount in 0 until RetrySpec.maxRetries)
    var failureCount = initialFailureCount
    while (true) {
        if (failureCount > 0) delay(RetrySpec.delayFor(failureCount))
        val result = load()
        if (!isRetryableFailure(result)) return result
        failureCount++
        if (failureCount >= RetrySpec.maxRetries) return result
    }
}

private suspend fun defaultRetryDelay(duration: Duration) {
    coroutineDelay(duration)
}
