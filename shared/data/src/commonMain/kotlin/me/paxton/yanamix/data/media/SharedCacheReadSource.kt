package me.paxton.yanamix.data.media

import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import me.paxton.yanamix.data.cache.CacheRead

/**
 * A typed reader's active collections jointly own one upstream per complete identity.
 * See docs/development/data/request-cache-lifecycle.md and
 * docs/adr/da85104f-8f80-4d5f-85b3-e6017bc7214d-shared-cache-read-lifecycle.md.
 */
internal class SharedCacheReadSource<K, T>(
    private val parentScope: CoroutineScope? = null,
) {
    private val mutex = Mutex()
    private val entries = mutableMapOf<K, Entry<T>>()

    fun observe(key: K, source: suspend () -> Flow<CacheRead<T>>): Flow<CacheRead<T>> = flow {
        val entry = acquire(key, source, currentCoroutineContext())
        try {
            var failure: Throwable? = null
            coroutineScope {
                val collectorJob = coroutineContext[Job]!!
                val cancellationHandle = entry.upstream.invokeOnCompletion { cause ->
                    if (cause is CancellationException) {
                        collectorJob.cancel(cause)
                    }
                }
                try {
                    entry.updates.onSubscription { entry.upstream.start() }
                        .takeWhile { update ->
                            when (update) {
                                is Update.Value -> true
                                is Update.Failed -> {
                                    failure = update.error
                                    false
                                }
                                Update.Completed -> false
                            }
                        }.collect { update ->
                            emit((update as Update.Value).read)
                        }
                } finally {
                    cancellationHandle.dispose()
                }
            }
            failure?.let { throw it }
        } finally {
            withContext(NonCancellable) {
                val closing = mutex.withLock {
                    entry.participants--
                    if (entry.participants == 0) {
                        // Keep the identity reserved until cleanup has finished. New participants
                        // wait outside the registry lock instead of overlapping SQL listeners.
                        check(entries[key] === entry)
                        entry.retiring = true
                        entry.owner.cancel()
                        true
                    } else {
                        false
                    }
                }
                if (closing) {
                    try {
                        entry.owner.join()
                    } finally {
                        mutex.withLock {
                            check(entries[key] === entry)
                            entries.remove(key)
                            // Removal precedes the signal in the same critical section, so an
                            // awakened participant cannot spin on an already-retired entry.
                            entry.retired.complete(Unit)
                        }
                    }
                }
            }
        }
    }

    private suspend fun acquire(
        key: K,
        source: suspend () -> Flow<CacheRead<T>>,
        context: CoroutineContext,
    ): Entry<T> {
        while (true) {
            val retired = mutex.withLock {
                entries[key]?.let { entry ->
                    if (entry.retiring) return@withLock entry.retired
                    entry.participants++
                    return entry
                }
                // Active participants jointly own this Job, independently of the first caller.
                val parentContext = parentScope?.coroutineContext
                val owner = Job(parentContext?.get(Job))
                val updates = MutableSharedFlow<Update<T>>(replay = 1)
                val fallbackExceptionHandler =
                    parentContext?.get(CoroutineExceptionHandler) ?: EmptyCoroutineContext
                val upstream = CoroutineScope(fallbackExceptionHandler + context.minusKey(Job) + owner)
                    .launch(start = CoroutineStart.LAZY) {
                        try {
                            source().collect { updates.emit(Update.Value(it)) }
                            updates.emit(Update.Completed)
                        } catch (cancellation: CancellationException) {
                            throw cancellation
                        } catch (error: Throwable) {
                            if (currentCoroutineContext().isActive) {
                                updates.emit(Update.Failed(error))
                            }
                        }
                    }
                return Entry(owner, upstream, updates).also { entries[key] = it }
            }
            retired.await()
        }
    }

    private class Entry<T>(
        val owner: Job,
        val upstream: Job,
        val updates: MutableSharedFlow<Update<T>>,
        var participants: Int = 1,
        var retiring: Boolean = false,
        val retired: CompletableDeferred<Unit> = CompletableDeferred(),
    )

    private sealed interface Update<out T> {
        data class Value<T>(val read: CacheRead<T>) : Update<T>
        data class Failed(val error: Throwable) : Update<Nothing>
        data object Completed : Update<Nothing>
    }
}
