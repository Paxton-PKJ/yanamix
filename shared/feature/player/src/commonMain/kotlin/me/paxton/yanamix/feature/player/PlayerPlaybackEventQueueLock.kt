package me.paxton.yanamix.feature.player

/**
 * [PlayerPlaybackEventQueue] 内部使用的轻量非挂起互斥锁：保护 O(1) `ArrayDeque` 与会话快照状态，
 * 避免在 `commonMain` 下用不可变 `List` 做 O(N) 拷贝，且绝不跨挂起调用持有。
 */
internal expect inline fun <T> withPlayerEventQueueLock(lock: Any, block: () -> T): T
