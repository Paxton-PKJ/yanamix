package me.paxton.yanamix.platform.api.storage

import kotlin.concurrent.Volatile
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Write-through in-memory cache decorator for [TokenStore] with per-key single-flight read coalescing.
 *
 * - Warm hits (both present tokens and absent `null` results) are served lock-free from a volatile snapshot.
 * - Concurrent cold misses for the same key share a single [delegate] `read` call; canceling one caller
 *   does not cancel other callers awaiting the same key.
 * - `write(key, value)` writes to [delegate] first and updates/evicts the cache only after the delegate
 *   succeeds. Writing `null` immediately removes the key from the cache map.
 * - Delegate exceptions are never cached and always propagate to callers.
 *
 * Note: External edits made directly to the OS keyring outside this process are not observed until restart.
 */
class CachingTokenStore(
    private val delegate: TokenStore,
) : TokenStore {
    private data class CacheEntry(val value: String?)

    private class InFlightRead(
        val deferred: CompletableDeferred<Result<String?>>,
        val version: Long,
    )

    private val stateMutex = Mutex()
    private val writeMutex = Mutex()
    private val leaderScope = CoroutineScope(SupervisorJob())

    @Volatile
    private var cache: Map<String, CacheEntry> = emptyMap()

    private val inFlight = mutableMapOf<String, InFlightRead>()
    private val keyVersions = mutableMapOf<String, Long>()

    override suspend fun read(key: String): String? {
        cache[key]?.let { return it.value }

        var leaderToStart: InFlightRead? = null
        val flight = stateMutex.withLock {
            cache[key]?.let { return it.value }
            inFlight[key] ?: InFlightRead(
                deferred = CompletableDeferred(),
                version = keyVersions[key] ?: 0L,
            ).also { created ->
                inFlight[key] = created
                leaderToStart = created
            }
        }

        if (leaderToStart != null) {
            val callerDispatcher = currentCoroutineContext()[ContinuationInterceptor] ?: EmptyCoroutineContext
            leaderScope.launch(context = callerDispatcher, start = CoroutineStart.UNDISPATCHED) {
                executeLeaderRead(key, leaderToStart)
            }
        }

        return flight.deferred.await().getOrThrow()
    }

    override suspend fun write(key: String, value: String?) {
        writeMutex.withLock {
            delegate.write(key, value)
            withContext(NonCancellable) {
                stateMutex.withLock {
                    keyVersions[key] = (keyVersions[key] ?: 0L) + 1L
                    inFlight.remove(key)
                    cache = if (value == null) {
                        cache - key
                    } else {
                        cache + (key to CacheEntry(value))
                    }
                }
            }
        }
    }

    private suspend fun executeLeaderRead(key: String, flight: InFlightRead) {
        try {
            val value = delegate.read(key)
            stateMutex.withLock {
                if (inFlight[key] === flight) {
                    inFlight.remove(key)
                }
                if ((keyVersions[key] ?: 0L) == flight.version) {
                    cache = cache + (key to CacheEntry(value))
                }
            }
            flight.deferred.complete(Result.success(value))
        } catch (error: Throwable) {
            stateMutex.withLock {
                if (inFlight[key] === flight) {
                    inFlight.remove(key)
                }
            }
            flight.deferred.complete(Result.failure(error))
        }
    }
}
