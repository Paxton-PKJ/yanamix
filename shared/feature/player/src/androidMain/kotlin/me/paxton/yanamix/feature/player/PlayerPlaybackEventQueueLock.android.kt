package me.paxton.yanamix.feature.player

internal actual inline fun <T> withPlayerEventQueueLock(lock: Any, block: () -> T): T =
    synchronized(lock) { block() }
