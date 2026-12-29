package me.paxton.yanamix.feature.library

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import me.paxton.yanamix.domain.repository.Resource

/** One loading generation owns the producers, independently of the finite initial reduction. */
internal class LibraryObservationSession(owner: CoroutineScope) {
    val job = Job(owner.coroutineContext[Job])
    private val scope = CoroutineScope(owner.coroutineContext + job)
    private val committed = CompletableDeferred<Unit>(job)
    val isCommitted: Boolean get() = committed.isCompleted

    class Observation<T>(val initial: Deferred<Resource<T>>, val job: Job)

    fun <T> observe(
        source: Flow<Resource<T>>,
        initialSnapshot: Boolean = true,
        collectSource: suspend (suspend () -> Unit) -> Unit = { it() },
        onEmission: () -> Unit = {},
        update: suspend (Resource<T>, Boolean) -> Unit,
    ): Observation<T> {
        val initial = CompletableDeferred<Resource<T>>(job)
        val producer = scope.launch {
            var observedRevalidation = false
            try {
                collectSource { source.collect { resource ->
                    if (!currentCoroutineContext().isActive) return@collect
                    onEmission()
                    observedRevalidation = observedRevalidation || resource.isRevalidating
                    if (initialSnapshot && !initial.isCompleted) {
                        if (resource.value != null || !resource.isRevalidating || resource.lastFailure != null) {
                            initial.complete(resource)
                            // Backpressure keeps later emissions/errors in the SAME collection. No initial
                            // snapshot is replayed as an update, and no holder state changes before commit.
                            committed.await()
                        }
                    } else {
                        committed.await()
                        if (currentCoroutineContext().isActive) update(resource, observedRevalidation)
                    }
                } }
                if (!initial.isCompleted) {
                    if (initialSnapshot) throw NoSuchElementException("Library observation completed without an initial resource")
                    initial.cancel()
                }
            } catch (failure: Throwable) {
                initial.completeExceptionally(failure)
                throw failure
            }
        }
        // Cancellation before launch dispatch never enters try/catch. Release the parented
        // initial even then, so removing a dynamic rail cannot leave a session child behind.
        producer.invokeOnCompletion { initial.cancel() }
        return Observation(initial, producer)
    }

    fun commit() {
        committed.complete(Unit)
    }
}
