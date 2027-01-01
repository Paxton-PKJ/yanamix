package me.paxton.yanamix.videoplayer.backend.mediamp

internal actual fun createMediampLock(): MediampLock = object : MediampLock {
    private val monitor = Any()
    override fun <T> withLock(block: () -> T): T = synchronized(monitor, block)
}
