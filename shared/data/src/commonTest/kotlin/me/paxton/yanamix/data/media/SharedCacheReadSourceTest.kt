package me.paxton.yanamix.data.media

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import me.paxton.yanamix.data.cache.CacheRead

@OptIn(ExperimentalCoroutinesApi::class)
class SharedCacheReadSourceTest {
    @Test
    fun sameKeyReentryWaitsForRetirementWithoutBlockingOtherKeys() = runTest {
        val reads = SharedCacheReadSource<String, Int>()
        val changes = MutableSharedFlow<Int>()
        val closing = CompletableDeferred<Unit>()
        val releaseClose = CompletableDeferred<Unit>()
        var starts = 0
        var active = 0
        var peakActive = 0
        var snapshot = 1
        val source = {
            flow {
                val lifetime = ++starts
                active++
                peakActive = maxOf(peakActive, active)
                try {
                    emit(CacheRead.Hit(snapshot, 100L))
                    changes.collect { emit(CacheRead.Hit(it, 100L)) }
                } finally {
                    if (lifetime == 1) withContext(NonCancellable) {
                        closing.complete(Unit)
                        releaseClose.await()
                    }
                    active--
                }
            }
        }
        val first = backgroundScope.launch { reads.observe("same", source).collect() }
        testScheduler.runCurrent()
        first.cancel()
        closing.await()
        snapshot = 2
        val nextValues = mutableListOf<CacheRead<Int>>()
        val next = backgroundScope.launch { reads.observe("same", source).collect { nextValues += it } }
        val otherValues = mutableListOf<CacheRead<Int>>()
        val other = backgroundScope.launch {
            reads.observe("other") {
                flow {
                    emit(CacheRead.Hit(9, 100L))
                    changes.collect { emit(CacheRead.Hit(it, 100L)) }
                }
            }.collect { otherValues += it }
        }
        try {
            testScheduler.runCurrent()
            assertEquals<List<CacheRead<Int>>>(listOf(CacheRead.Hit(9, 100L)), otherValues, "Another key must keep making progress during cleanup")
            assertEquals(1, starts, "Same-key reentry must wait until the retiring upstream has finished cleanup")
            assertTrue(nextValues.isEmpty(), "A waiting participant must not consume the retiring entry's replay")
            releaseClose.complete(Unit)
            first.join()
            testScheduler.runCurrent()
            assertEquals(2, starts)
            assertEquals(1, peakActive, "Old and new same-key upstreams must never overlap")
            assertEquals<List<CacheRead<Int>>>(listOf(CacheRead.Hit(2, 100L)), nextValues)
        } finally {
            releaseClose.complete(Unit)
            first.cancelAndJoin()
            next.cancelAndJoin()
            other.cancelAndJoin()
        }
        assertEquals(0, active)
    }

    @Test
    fun finalCancellationWaitsForUpstreamCleanupAndNewLifetimeDoesNotReplay() = runTest {
        val reads = SharedCacheReadSource<String, Int>()
        val changes = MutableSharedFlow<Int>()
        val closing = CompletableDeferred<Unit>()
        val releaseClose = CompletableDeferred<Unit>()
        var starts = 0
        var snapshot = 1
        val source = {
            flow {
                starts++
                try {
                    emit(CacheRead.Hit(snapshot, 100L))
                    changes.collect { emit(CacheRead.Hit(it, 100L)) }
                } finally {
                    withContext(NonCancellable) {
                        closing.complete(Unit)
                        releaseClose.await()
                    }
                }
            }
        }
        val first = mutableListOf<CacheRead<Int>>()
        val second = mutableListOf<CacheRead<Int>>()
        val a = backgroundScope.launch { reads.observe("key", source).collect { first += it } }
        val b = backgroundScope.launch { reads.observe("key", source).collect { second += it } }
        testScheduler.runCurrent()
        assertEquals(1, starts)
        a.cancelAndJoin()
        changes.emit(2)
        testScheduler.runCurrent()
        assertEquals<List<CacheRead<Int>>>(listOf(CacheRead.Hit(1, 100L)), first)
        assertEquals(CacheRead.Hit(2, 100L), second.last())
        b.cancel()
        closing.await()
        assertTrue(!b.isCompleted, "Final cancellation must wait for the upstream's explicit cleanup signal")
        releaseClose.complete(Unit)
        b.join()
        snapshot = 3
        val next = mutableListOf<CacheRead<Int>>()
        val c = backgroundScope.launch { reads.observe("key", source).collect { next += it } }
        testScheduler.runCurrent()
        assertEquals(2, starts)
        assertEquals<List<CacheRead<Int>>>(listOf(CacheRead.Hit(3, 100L)), next)
        c.cancelAndJoin()
    }

    @Test
    fun distinctIdentitiesAndTypedReadersDoNotShareSnapshots() = runTest {
        data class Identity(val user: String, val query: String, val session: String, val generation: Int)
        val reader = SharedCacheReadSource<Identity, String>()
        val otherReader = SharedCacheReadSource<Identity, String>()
        val base = Identity("user", "query-v2", "session", 1)
        val identities = listOf(base, base.copy(user = "other"), base.copy(query = "other-v2"),
            base.copy(session = "new-session"), base.copy(generation = 2))
        val changes = MutableSharedFlow<String>()
        var starts = 0
        val jobs = identities.mapIndexed { index, key ->
            val values = mutableListOf<CacheRead<String>>()
            backgroundScope.launch {
                reader.observe(key) {
                    flow {
                        starts++
                        emit(CacheRead.Hit("value-$index", 100L))
                        changes.collect { emit(CacheRead.Hit(it, 100L)) }
                    }
                }.collect { values += it }
            } to values
        }
        val differentReaderValues = mutableListOf<CacheRead<String>>()
        val differentReader = backgroundScope.launch {
            otherReader.observe(base) {
                flow {
                    starts++
                    emit(CacheRead.Hit("other-reader", 100L))
                    changes.collect { emit(CacheRead.Hit(it, 100L)) }
                }
            }.collect { differentReaderValues += it }
        }
        testScheduler.runCurrent()
        assertEquals(6, starts)
        jobs.forEachIndexed { index, (_, values) -> assertEquals<List<CacheRead<String>>>(listOf(CacheRead.Hit("value-$index", 100L)), values) }
        assertEquals<List<CacheRead<String>>>(listOf(CacheRead.Hit("other-reader", 100L)), differentReaderValues)
        jobs.forEach { it.first.cancelAndJoin() }
        differentReader.cancelAndJoin()
    }

    @Test
    fun upstreamFailureReachesEveryParticipantAndRetiresAfterTheyLeave() = runTest {
        val reads = SharedCacheReadSource<String, Int>()
        val release = CompletableDeferred<Unit>()
        val failure = IllegalStateException("synthetic read failure")
        val failures = mutableListOf<Throwable>()
        var starts = 0
        val jobs = List(2) {
            backgroundScope.launch {
                reads.observe("key") {
                    flow<CacheRead<Int>> {
                        starts++
                        emit(CacheRead.Hit(1, 100L))
                        release.await()
                        throw failure
                    }
                }.catch { failures += it }.collect()
            }
        }
        testScheduler.runCurrent()
        assertEquals(1, starts)
        release.complete(Unit)
        jobs.forEach { it.join() }
        assertEquals(2, failures.size)
        failures.forEach { assertSame(failure, it) }
        val values = mutableListOf<CacheRead<Int>>()
        reads.observe("key") { flow { emit(CacheRead.Hit(2, 100L)) } }.collect { values += it }
        assertEquals<List<CacheRead<Int>>>(listOf(CacheRead.Hit(2, 100L)), values)
    }

    @Test
    fun upstreamFailureWithParentScope_isContainedWithoutUncaughtExceptionOrLeakedParentJob() = runTest {
        val parentJob = SupervisorJob()
        val uncaught = mutableListOf<Throwable>()
        val handler = CoroutineExceptionHandler { _, error -> uncaught += error }
        val parentScope = CoroutineScope(parentJob + Dispatchers.IO + handler)
        val reads = SharedCacheReadSource<String, Int>(parentScope = parentScope)
        val failure = IllegalStateException("contained read failure")
        val failures = mutableListOf<Throwable>()

        val job = backgroundScope.launch {
            reads.observe("key") {
                flow<CacheRead<Int>> {
                    emit(CacheRead.Hit(1, 100L))
                    throw failure
                }
            }.catch { failures += it }.collect()
        }
        testScheduler.runCurrent()
        job.join()

        assertEquals(1, failures.size)
        assertSame(failure, failures.single())
        assertTrue(uncaught.isEmpty(), "active upstream failure must be delivered via Update.Failed without escaping")
        assertTrue(parentJob.children.toList().isEmpty(), "retired entry must detach owner Job from parentScope")
        parentJob.cancelAndJoin()
        assertTrue(uncaught.isEmpty())
    }

    @Test
    fun concurrentLastParticipantCancellationWithUpstreamFailure_doesNotEscapeToExceptionHandler() = runTest {
        val parentJob = SupervisorJob()
        val uncaught = mutableListOf<Throwable>()
        val handler = CoroutineExceptionHandler { _, error -> uncaught += error }
        val parentScope = CoroutineScope(parentJob + Dispatchers.IO + handler)
        val reads = SharedCacheReadSource<String, Int>(parentScope = parentScope)
        val started = CompletableDeferred<Unit>()

        val observer = backgroundScope.launch {
            reads.observe("key") {
                flow<CacheRead<Int>> {
                    try {
                        emit(CacheRead.Hit(1, 100L))
                        started.complete(Unit)
                        CompletableDeferred<Unit>().await()
                    } finally {
                        throw IllegalStateException("upstream failed while owner was cancelling")
                    }
                }
            }.collect()
        }
        testScheduler.runCurrent()
        started.await()

        observer.cancelAndJoin()
        testScheduler.runCurrent()

        assertTrue(uncaught.isEmpty(), "non-cancellation failure while inactive must not escape to CoroutineExceptionHandler")
        assertTrue(parentJob.children.toList().isEmpty(), "retired entry must not leave child jobs on parentScope")

        val values = mutableListOf<CacheRead<Int>>()
        reads.observe("key") { flow { emit(CacheRead.Hit(2, 100L)) } }.collect { values += it }
        assertEquals<List<CacheRead<Int>>>(listOf(CacheRead.Hit(2, 100L)), values)

        parentJob.cancelAndJoin()
        assertTrue(uncaught.isEmpty())
    }

    @Test
    fun parentScopeShutdown_cancelsAndJoinsActiveUpstreamWhilePreservingCallerDispatcher() = runTest {
        val parentJob = SupervisorJob()
        val uncaught = mutableListOf<Throwable>()
        val handler = CoroutineExceptionHandler { _, error -> uncaught += error }
        val parentScope = CoroutineScope(parentJob + Dispatchers.IO + handler)
        val reads = SharedCacheReadSource<String, Int>(parentScope = parentScope)
        val closing = CompletableDeferred<Unit>()
        val releaseClose = CompletableDeferred<Unit>()
        val received = mutableListOf<CacheRead<Int>>()

        val observerCancellations = mutableListOf<CancellationException>()
        val observer = backgroundScope.launch {
            try {
                reads.observe("key") {
                    flow {
                        try {
                            emit(CacheRead.Hit(42, 100L))
                            CompletableDeferred<Unit>().await()
                        } finally {
                            withContext(NonCancellable) {
                                closing.complete(Unit)
                                releaseClose.await()
                            }
                        }
                    }
                }.collect { received += it }
            } catch (cancellation: CancellationException) {
                observerCancellations += cancellation
                throw cancellation
            }
        }
        testScheduler.runCurrent()
        assertEquals<List<CacheRead<Int>>>(
            listOf(CacheRead.Hit(42, 100L)),
            received,
            "upstream must run on caller TestDispatcher rather than drifting to parentScope's Dispatchers.IO",
        )

        val shutdown = launch { parentJob.cancelAndJoin() }
        testScheduler.runCurrent()
        closing.await()
        assertTrue(!shutdown.isCompleted, "parentScope cancelAndJoin must wait for upstream cleanup to finish")
        assertTrue(!observer.isCompleted, "observer must not complete before upstream cleanup finishes")

        releaseClose.complete(Unit)
        shutdown.join()
        observer.join()
        assertTrue(observer.isCancelled, "observer must terminate with cancellation on its own when parentScope closes")
        assertEquals(1, observerCancellations.size, "observer must observe CancellationException when parentScope closes")
        assertTrue(parentJob.children.toList().isEmpty(), "entry must be retired without leaving child jobs on parentScope")
        assertTrue(uncaught.isEmpty(), "parentScope shutdown must not trigger CoroutineExceptionHandler")
    }

    @Test
    fun alreadyCancelledParentScope_cancelsObserverPromptlyAndReleasesEntry() = runTest {
        val parentJob = SupervisorJob()
        val uncaught = mutableListOf<Throwable>()
        val handler = CoroutineExceptionHandler { _, error -> uncaught += error }
        val parentScope = CoroutineScope(parentJob + Dispatchers.IO + handler)
        parentJob.cancelAndJoin()

        val reads = SharedCacheReadSource<String, Int>(parentScope = parentScope)
        var starts = 0
        val observerCancellations = mutableListOf<CancellationException>()

        val observer = backgroundScope.launch {
            try {
                reads.observe("key") {
                    flow {
                        starts++
                        emit(CacheRead.Hit(1, 100L))
                    }
                }.collect()
            } catch (cancellation: CancellationException) {
                observerCancellations += cancellation
                throw cancellation
            }
        }
        testScheduler.runCurrent()
        observer.join()

        assertTrue(observer.isCancelled, "observer must terminate with cancellation when parentScope is already cancelled")
        assertEquals(1, observerCancellations.size)
        assertEquals(0, starts, "upstream must not start when parentScope is already cancelled")
        assertTrue(parentJob.children.toList().isEmpty(), "entry must be retired without leaving child jobs on parentScope")
        assertTrue(uncaught.isEmpty(), "already-cancelled parentScope must not trigger CoroutineExceptionHandler")

        val retryCancellations = mutableListOf<CancellationException>()
        val retryObserver = backgroundScope.launch {
            try {
                reads.observe("key") {
                    flow {
                        starts++
                        emit(CacheRead.Hit(2, 100L))
                    }
                }.collect()
            } catch (cancellation: CancellationException) {
                retryCancellations += cancellation
                throw cancellation
            }
        }
        testScheduler.runCurrent()
        retryObserver.join()

        assertTrue(retryObserver.isCancelled, "subsequent observer on released key must also terminate promptly")
        assertEquals(1, retryCancellations.size)
        assertEquals(0, starts)
        assertTrue(uncaught.isEmpty())
    }

    @Test
    fun upstreamCancellationWhileActive_cancelsObserversAndRetiresEntry() = runTest {
        val parentJob = SupervisorJob()
        val uncaught = mutableListOf<Throwable>()
        val handler = CoroutineExceptionHandler { _, error -> uncaught += error }
        val parentScope = CoroutineScope(parentJob + Dispatchers.IO + handler)
        val reads = SharedCacheReadSource<String, Int>(parentScope = parentScope)
        val release = CompletableDeferred<Unit>()
        val cleanupFinished = CompletableDeferred<Unit>()
        val cancelledDeferred = CompletableDeferred<Unit>().apply {
            cancel(CancellationException("upstream deferred cancelled"))
        }
        var starts = 0
        val received = List(2) { mutableListOf<CacheRead<Int>>() }
        val cancellations = mutableListOf<CancellationException>()

        val observers = List(2) { index ->
            backgroundScope.launch {
                try {
                    reads.observe("key") {
                        flow {
                            starts++
                            try {
                                emit(CacheRead.Hit(1, 100L))
                                release.await()
                                cancelledDeferred.await()
                            } finally {
                                withContext(NonCancellable) {
                                    cleanupFinished.complete(Unit)
                                }
                            }
                        }
                    }.collect { received[index] += it }
                } catch (cancellation: CancellationException) {
                    cancellations += cancellation
                    throw cancellation
                }
            }
        }
        testScheduler.runCurrent()
        assertEquals(1, starts)
        received.forEach { assertEquals<List<CacheRead<Int>>>(listOf(CacheRead.Hit(1, 100L)), it) }

        release.complete(Unit)
        observers.forEach { it.join() }

        assertTrue(cleanupFinished.isCompleted, "upstream finally cleanup must run before retirement")
        assertEquals(2, cancellations.size, "every active observer must receive CancellationException without manual cancel")
        observers.forEach { assertTrue(it.isCancelled, "observer must finish as cancelled") }
        assertTrue(uncaught.isEmpty(), "upstream CancellationException must not trigger CoroutineExceptionHandler")
        assertTrue(parentJob.children.toList().isEmpty(), "last departing participant must cancel/join owner and retire entry")

        val nextValues = mutableListOf<CacheRead<Int>>()
        reads.observe("key") { flow { emit(CacheRead.Hit(2, 100L)) } }.collect { nextValues += it }
        assertEquals<List<CacheRead<Int>>>(listOf(CacheRead.Hit(2, 100L)), nextValues)

        parentJob.cancelAndJoin()
        assertTrue(uncaught.isEmpty())
    }
}
