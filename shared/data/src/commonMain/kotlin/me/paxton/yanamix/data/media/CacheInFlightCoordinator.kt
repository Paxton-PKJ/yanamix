package me.paxton.yanamix.data.media

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 协调同一缓存身份的回源生产者。
 *
 * 协调器不持有网络或数据库锁：Mutex 只保护 registry，真正的 operation 在锁外执行。
 * 生产者取消时，仍活跃的等待者会重新竞争生产；所有等待者都取消时不会凭空重启工作。
 */
internal class CacheInFlightCoordinator {
    private val registryMutex = Mutex()
    private val states = mutableMapOf<CacheIdentity, IdentityState>()

    suspend fun <T> execute(
        identity: CacheIdentity,
        intent: CacheRefreshIntent,
        produce: suspend (CacheCommitIfCurrent) -> T,
    ): T {
        val state = registryMutex.withLock {
            states.getOrPut(identity) { IdentityState() }.also { identityState ->
                identityState.mutex.withLock { identityState.participants += 1 }
            }
        }
        try {
            var requestedIntent = intent
            while (true) {
                val (entry, isProducer) = state.mutex.withLock {
                    val current = state.current
                    if (
                        requestedIntent == CacheRefreshIntent.ForceRefresh &&
                        current != null &&
                        current.intent != CacheRefreshIntent.ForceRefresh
                    ) {
                        current.result.cancel(CancellationException("Superseded by force refresh"))
                        val replacement = Entry(++state.generation, requestedIntent)
                        state.current = replacement
                        replacement to true
                    } else if (current != null) {
                        current to false
                    } else {
                        val created = Entry(++state.generation, requestedIntent)
                        state.current = created
                        created to true
                    }
                }
                requestedIntent = CacheRefreshIntent.DefaultMiss

                if (isProducer) {
                    try {
                        val value = produce { commitAction ->
                            state.mutex.withLock {
                                if (state.current !== entry || state.generation != entry.generation) {
                                    false
                                } else {
                                    commitAction()
                                }
                            }
                        }
                        state.mutex.withLock {
                            if (state.current === entry) state.current = null
                            entry.result.complete(value)
                        }
                        return value
                    } catch (error: CancellationException) {
                        state.mutex.withLock {
                            if (state.current === entry) state.current = null
                        }
                        entry.result.cancel(error)
                        throw error
                    } catch (error: Throwable) {
                        state.mutex.withLock {
                            if (state.current === entry) state.current = null
                        }
                        entry.result.completeExceptionally(error)
                        throw error
                    }
                } else {
                    try {
                        @Suppress("UNCHECKED_CAST")
                        return entry.result.await() as T
                    } catch (error: CancellationException) {
                        if (!currentCoroutineContext().isActive) throw error
                    }
                }
            }
        } finally {
            val removable = state.mutex.withLock {
                state.participants -= 1
                state.participants == 0 && state.current == null
            }
            if (removable) {
                registryMutex.withLock {
                    if (states[identity] === state) states.remove(identity)
                }
            }
        }
    }

    suspend fun invalidateServer(serverId: String) {
        registryMutex.withLock {
            states.forEach { (identity, state) ->
                if (identity.serverId == serverId) {
                    state.mutex.withLock {
                        state.generation += 1
                        state.current?.result?.cancel(CancellationException("Cache scope invalidated"))
                        state.current = null
                    }
                }
            }
        }
    }

    private class IdentityState {
        val mutex = Mutex()
        var generation = 0L
        var current: Entry? = null
        var participants = 0
    }

    private class Entry(
        val generation: Long,
        val intent: CacheRefreshIntent,
    ) {
        val result = CompletableDeferred<Any?>()
    }
}

internal typealias CacheCommitIfCurrent = suspend (suspend () -> Boolean) -> Boolean

internal data class CacheIdentity(
    val serverId: String,
    val userId: String,
    val kind: String,
    val cacheKey: String,
)

internal enum class CacheRefreshIntent {
    DefaultMiss,
    StaleRevalidate,
    ForceRefresh,
}
