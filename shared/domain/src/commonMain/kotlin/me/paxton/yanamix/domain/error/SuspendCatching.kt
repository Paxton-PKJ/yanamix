package me.paxton.yanamix.domain.error

import kotlinx.coroutines.CancellationException

/**
 * Executes [block] and wraps any non-cancellation [Throwable] in [Result.failure].
 *
 * Unlike stdlib [runCatching], [CancellationException] is always rethrown so structured
 * concurrency cancellation is never silently swallowed.
 */
inline fun <T> runSuspendCatching(block: () -> T): Result<T> = try {
    Result.success(block())
} catch (cancellation: CancellationException) {
    throw cancellation
} catch (error: Throwable) {
    Result.failure(error)
}
