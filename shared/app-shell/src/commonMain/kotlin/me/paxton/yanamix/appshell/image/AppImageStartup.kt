package me.paxton.yanamix.appshell.image

import kotlinx.coroutines.delay
import kotlin.time.TimeSource

/** The existing Splash interval starts alongside runtime construction, never after it. */
internal suspend fun <T> prepareAppImageStartup(
    minimumDisplayMillis: Long,
    timeSource: TimeSource = TimeSource.Monotonic,
    prepare: suspend () -> T,
): T {
    val startedAt = timeSource.markNow()
    val prepared = prepare()
    val remaining = minimumDisplayMillis - startedAt.elapsedNow().inWholeMilliseconds
    if (remaining > 0) delay(remaining)
    return prepared
}
