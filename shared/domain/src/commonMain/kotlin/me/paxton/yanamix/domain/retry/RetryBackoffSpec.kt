package me.paxton.yanamix.domain.retry

import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** The shared exponential backoff curve used by UI reads and local-first write replay. */
object RetryBackoffSpec {
    val initialDelay: Duration = 2.seconds
    val maxDelay: Duration = 30.seconds
    private const val multiplier: Int = 2

    fun delayFor(failureCount: Long): Duration {
        var delay = initialDelay
        repeat((failureCount - 1).coerceAtLeast(0).toInt()) {
            delay = (delay * multiplier).coerceAtMost(maxDelay)
        }
        return delay.coerceAtMost(maxDelay)
    }
}
