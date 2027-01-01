package me.paxton.yanamix.videoplayer.backend.mediamp

/**
 * Minimal cross-platform mutual exclusion primitive used by [MediampEventHub] to keep all emit,
 * snapshot, and subscriber queue operations strictly non-suspending in `commonMain`.
 */
internal interface MediampLock {
    fun <T> withLock(block: () -> T): T
}

internal expect fun createMediampLock(): MediampLock
