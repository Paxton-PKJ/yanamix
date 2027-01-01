package me.paxton.yanamix.data.media

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import me.paxton.yanamix.data.cache.SqlCacheLifecycle
import me.paxton.yanamix.platform.api.logging.LogContext

/**
 * 协调同一缓存身份的回源生产者。
 *
 * 网络与 resolver operation 在锁外执行；最终 [CacheCommitIfCurrent] 在该 identity 的短临界区内
 * 完成 generation 检查与 SQL 提交，使 invalidate/supersede 不能穿插在“检查通过”与“写入完成”之间。
 * 不同 identity 使用不同 Mutex，互不串行；registry Mutex 只负责 identity state 的查找与移除。
 * 生产者取消时，仍活跃的等待者会重新竞争生产；所有等待者都取消时不会凭空重启工作。
 */
class CacheInFlightCoordinator internal constructor(
    private val observer: (CacheCoordinationEvent) -> Unit = {},
) {
    constructor() : this({})
    private val registryMutex = Mutex()
    private val states = mutableMapOf<CacheIdentity, IdentityState>()

    internal suspend fun <T> execute(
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
                        observer(CacheCoordinationEvent(identity, requestedIntent, current.generation, "superseded"))
                        val replacement = Entry(++state.generation, requestedIntent)
                        state.current = replacement
                        replacement to true
                    } else if (current != null) {
                        observer(
                            CacheCoordinationEvent(
                                identity,
                                requestedIntent,
                                current.generation,
                                LogContext.CACHE_COORDINATION_JOINED,
                            ),
                        )
                        current to false
                    } else {
                        val created = Entry(++state.generation, requestedIntent)
                        state.current = created
                        observer(
                            CacheCoordinationEvent(
                                identity,
                                requestedIntent,
                                created.generation,
                                LogContext.CACHE_COORDINATION_PRODUCER,
                            ),
                        )
                        created to true
                    }
                }
                requestedIntent = CacheRefreshIntent.DefaultMiss

                if (isProducer) {
                    try {
                        val value = produce { commitAction ->
                            state.mutex.withLock {
                                if (state.current !== entry || state.generation != entry.generation) {
                                    observer(CacheCoordinationEvent(identity, entry.intent, entry.generation, "commit_rejected", "generation_changed"))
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
                        // 收尾必须走完：已取消的协程在锁有竞争时 withLock 会直接抛取消，跳过 result.cancel，
                        // 加入者就永远停在 await。完成 result 也放在 NonCancellable 块内：withContext 返回到已取消的
                        // 上下文时可能再抛取消，块外的语句会被跳过。同 SharedCacheReadSource 收尾。
                        withContext(NonCancellable) {
                            state.mutex.withLock {
                                if (state.current === entry) state.current = null
                            }
                            entry.result.cancel(error)
                        }
                        throw error
                    } catch (error: Throwable) {
                        withContext(NonCancellable) {
                            state.mutex.withLock {
                                if (state.current === entry) state.current = null
                            }
                            entry.result.completeExceptionally(error)
                        }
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
            // 参与计数归还与 states 登记移除在 registryMutex → state.mutex 一致锁序下原子协调，
            // 避免解锁后再删时把已被新参与者复用的 state 移走；取消路径上同样不可被打断。
            withContext(NonCancellable) {
                registryMutex.withLock {
                    val removable = state.mutex.withLock {
                        state.participants -= 1
                        state.participants == 0 && state.current == null
                    }
                    if (removable && states[identity] === state) {
                        states.remove(identity)
                    }
                }
            }
        }
    }

    internal suspend fun invalidateServer(serverId: String) = invalidateMatching { it.serverId == serverId }

    internal suspend fun invalidateUser(serverId: String, userId: String) =
        invalidateMatching { it.serverId == serverId && it.userId == userId }

    internal suspend fun invalidateAll() = invalidateMatching { true }

    private suspend fun invalidateMatching(predicate: (CacheIdentity) -> Boolean) {
        registryMutex.withLock {
            states.forEach { (identity, state) ->
                if (predicate(identity)) {
                    state.mutex.withLock {
                        state.generation += 1
                        observer(
                            CacheCoordinationEvent(
                                identity,
                                state.current?.intent ?: CacheRefreshIntent.DefaultMiss,
                                state.generation,
                                "invalidated",
                            ),
                        )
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

internal class SessionCoordinationKey private constructor(
    private val fingerprint: SessionFingerprint,
) {
    override fun equals(other: Any?): Boolean =
        other is SessionCoordinationKey && fingerprint == other.fingerprint

    override fun hashCode(): Int = fingerprint.hashCode()

    override fun toString(): String = "SessionCoordinationKey(redacted)"

    companion object {
        fun of(fingerprint: SessionFingerprint): SessionCoordinationKey =
            SessionCoordinationKey(fingerprint)
    }
}

internal class WriteEpochCoordinationKey private constructor(
    private val epoch: SqlCacheLifecycle.WriteEpoch,
) {
    override fun equals(other: Any?): Boolean =
        other is WriteEpochCoordinationKey && epoch == other.epoch

    override fun hashCode(): Int = epoch.hashCode()

    override fun toString(): String = "WriteEpochCoordinationKey(redacted)"

    companion object {
        fun of(epoch: SqlCacheLifecycle.WriteEpoch): WriteEpochCoordinationKey =
            WriteEpochCoordinationKey(epoch)
    }
}

internal data class CacheIdentity(
    val serverId: String,
    val userId: String,
    val kind: String,
    val cacheKey: String,
    val sessionScope: SessionCoordinationKey,
    val writeEpoch: WriteEpochCoordinationKey?,
)

internal fun stableCacheLogId(
    serverId: String,
    userId: String,
    kind: String,
    cacheKey: String,
): String = listOf(serverId, userId, kind, cacheKey).joinToString("\u001F").hashCode().toUInt().toString(16)

internal fun CacheIdentity.stableLogId(): String =
    stableCacheLogId(serverId, userId, kind, cacheKey)

internal enum class CacheRefreshIntent {
    DefaultMiss,
    StaleRevalidate,
    ForceRefresh,
}

internal data class CacheCoordinationEvent(
    val identity: CacheIdentity,
    val intent: CacheRefreshIntent,
    val generation: Long,
    val coordination: String,
    val rejection: String? = null,
)
