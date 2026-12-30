package me.paxton.yanamix.platform.api.storage

import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Write-through in-memory cache decorator for [TokenStore] with per-key single-flight read coalescing,
 * explicit cache invalidation, and [AutoCloseable] lifecycle management.
 *
 * - Warm hits (both present tokens and absent `null` results) are served lock-free from a volatile snapshot.
 * - Concurrent cold misses for the same key share a single [delegate] `read` call; canceling one caller
 *   does not cancel other callers awaiting the same key.
 * - `write(key, value)` writes to [delegate] first and updates/evicts the cache only after the delegate
 *   succeeds. Writing `null` immediately removes the key from the cache map.
 * - `invalidate(key)` and `invalidateAll()` evict cached entries and bump version counters so stale
 *   in-flight reads started before invalidation cannot repopulate the cache or deliver invalidated
 *   credentials to their waiters (stale waiters retry against the latest open/cache/delegate state).
 * - `close()` cancels the internal single-flight scope (propagating [CancellationException] to any
 *   in-flight coalesced readers), drops cached credentials from memory, and rejects subsequent reads/writes.
 * - Delegate exceptions are never cached and always propagate to callers.
 */
@OptIn(ExperimentalAtomicApi::class)
class CachingTokenStore(
    private val delegate: TokenStore,
) : TokenStore, AutoCloseable {
    private data class CacheEntry(val value: String?)

    private sealed interface FlightOutcome {
        data class Value(val value: String?) : FlightOutcome
        data class Failure(val error: Throwable) : FlightOutcome
        data object Stale : FlightOutcome
    }

    private class InFlightRead(
        val deferred: CompletableDeferred<FlightOutcome>,
        val keyVersion: Long,
        val globalVersion: Long,
    )

    private val stateMutex = Mutex()
    private val writeMutex = Mutex()
    private val leaderJob = SupervisorJob()
    private val leaderScope = CoroutineScope(leaderJob)
    private val closed = AtomicBoolean(false)

    @Volatile
    private var cache: Map<String, CacheEntry> = emptyMap()

    private val inFlight = mutableMapOf<String, InFlightRead>()
    private val keyVersions = mutableMapOf<String, Long>()
    private var globalVersion = 0L

    override suspend fun read(key: String): String? {
        while (true) {
            ensureOpen()
            cache[key]?.let { return it.value }

            var leaderToStart: InFlightRead? = null
            val flight = stateMutex.withLock {
                ensureOpen()
                cache[key]?.let { return it.value }
                inFlight[key] ?: InFlightRead(
                    deferred = CompletableDeferred(),
                    keyVersion = keyVersions[key] ?: 0L,
                    globalVersion = globalVersion,
                ).also { created ->
                    inFlight[key] = created
                    leaderToStart = created
                }
            }

            if (leaderToStart != null) {
                val callerDispatcher = currentCoroutineContext()[ContinuationInterceptor] ?: EmptyCoroutineContext
                val job = leaderScope.launch(context = callerDispatcher, start = CoroutineStart.UNDISPATCHED) {
                    executeLeaderRead(key, leaderToStart)
                }
                // If close() raced between stateMutex release and leaderScope.launch, leaderScope is already
                // cancelled so the coroutine body will not run. Completing the deferred here guarantees that
                // neither this caller nor any coalesced follower can hang indefinitely.
                job.invokeOnCompletion { cause ->
                    if (!leaderToStart.deferred.isCompleted) {
                        leaderToStart.deferred.complete(
                            FlightOutcome.Failure(cause ?: closedException()),
                        )
                    }
                }
            }

            when (val outcome = flight.deferred.await()) {
                is FlightOutcome.Value -> return outcome.value
                is FlightOutcome.Failure -> throw outcome.error
                FlightOutcome.Stale -> continue
            }
        }
    }

    override suspend fun write(key: String, value: String?) {
        ensureOpen()
        writeMutex.withLock {
            ensureOpen()
            try {
                delegate.write(key, value)
            } catch (error: Throwable) {
                // Backing stores may mutate or delete the credential before throwing or cancelling.
                // Advance the key version, detach any pre-write in-flight read, and evict the
                // unconfirmed cache entry without swallowing the original error or cancellation.
                withContext(NonCancellable) {
                    stateMutex.withLock {
                        keyVersions[key] = (keyVersions[key] ?: 0L) + 1L
                        inFlight.remove(key)
                        cache = if (closed.load()) emptyMap() else cache - key
                    }
                }
                throw error
            }
            withContext(NonCancellable) {
                stateMutex.withLock {
                    keyVersions[key] = (keyVersions[key] ?: 0L) + 1L
                    inFlight.remove(key)
                    if (closed.load()) {
                        cache = emptyMap()
                    } else {
                        cache = if (value == null) {
                            cache - key
                        } else {
                            cache + (key to CacheEntry(value))
                        }
                    }
                }
            }
        }
    }

    override suspend fun invalidate(key: String) {
        withContext(NonCancellable) {
            stateMutex.withLock {
                keyVersions[key] = (keyVersions[key] ?: 0L) + 1L
                inFlight.remove(key)
                cache = cache - key
            }
        }
        delegate.invalidate(key)
    }

    override suspend fun invalidateAll() {
        withContext(NonCancellable) {
            stateMutex.withLock {
                globalVersion += 1L
                inFlight.clear()
                cache = emptyMap()
            }
        }
        delegate.invalidateAll()
    }

    override fun close() {
        if (!closed.compareAndSet(expectedValue = false, newValue = true)) {
            return
        }
        cache = emptyMap()
        leaderScope.cancel(closedException())
    }

    private suspend fun executeLeaderRead(key: String, flight: InFlightRead) {
        try {
            val value = delegate.read(key)
            val outcome = withContext(NonCancellable) {
                stateMutex.withLock {
                    if (inFlight[key] === flight) {
                        inFlight.remove(key)
                    }
                    when {
                        closed.load() -> {
                            cache = emptyMap()
                            FlightOutcome.Failure(closedException())
                        }
                        globalVersion == flight.globalVersion && (keyVersions[key] ?: 0L) == flight.keyVersion -> {
                            cache = cache + (key to CacheEntry(value))
                            FlightOutcome.Value(value)
                        }
                        else -> FlightOutcome.Stale
                    }
                }
            }
            flight.deferred.complete(outcome)
        } catch (error: Throwable) {
            withContext(NonCancellable) {
                stateMutex.withLock {
                    if (inFlight[key] === flight) {
                        inFlight.remove(key)
                    }
                }
            }
            flight.deferred.complete(FlightOutcome.Failure(error))
        }
    }

    private fun ensureOpen() {
        if (closed.load()) {
            throw closedException()
        }
    }

    private fun closedException(): CancellationException =
        CancellationException("CachingTokenStore is closed")
}
