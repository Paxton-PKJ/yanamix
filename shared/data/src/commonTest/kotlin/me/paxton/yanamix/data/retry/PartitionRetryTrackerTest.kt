package me.paxton.yanamix.data.retry

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext

@OptIn(ExperimentalCoroutinesApi::class)
class PartitionRetryTrackerTest {
    @Test
    fun cancellationResistantOldRetryCannotCommitOrRemoveReplacementJob() = runTest {
        val retries = PartitionRetryTracker<String>()
        val releaseOld = CompletableDeferred<Unit>()
        val releaseNew = CompletableDeferred<Unit>()
        val committed = mutableListOf<String>()
        var oldFinished = false
        val oldToken = retries.begin("server")
        val oldJob = launch(start = CoroutineStart.LAZY) {
            withContext(NonCancellable) {
                releaseOld.await()
                if (retries.isCurrent("server", oldToken)) committed += "old"
                retries.finish("server", oldToken)
                oldFinished = true
            }
        }
        retries.attach("server", oldJob)
        oldJob.start()
        runCurrent()

        val newToken = retries.begin("server")
        val newJob = launch(start = CoroutineStart.LAZY) {
            releaseNew.await()
            if (retries.isCurrent("server", newToken)) committed += "new"
            retries.finish("server", newToken)
        }
        retries.attach("server", newJob)
        newJob.start()
        runCurrent()
        releaseOld.complete(Unit)
        runCurrent()

        assertTrue(oldFinished)
        assertTrue(oldJob.isCancelled)
        assertEquals(emptyList(), committed)
        assertTrue(retries.isCurrent("server", newToken))
        retries.cancelAll()
        assertTrue(newJob.isCancelled)
        assertFalse(retries.contains("server"))
    }

    @Test
    fun oldResultArrivingAfterReplacementSuccessCannotOverwriteIt() = runTest {
        val retries = PartitionRetryTracker<String>()
        val releaseOld = CompletableDeferred<Unit>()
        val committed = mutableListOf<String>()
        val oldToken = retries.begin("server")
        val oldJob = launch(start = CoroutineStart.LAZY) {
            withContext(NonCancellable) {
                releaseOld.await()
                if (retries.isCurrent("server", oldToken)) committed += "old"
                retries.finish("server", oldToken)
            }
        }
        retries.attach("server", oldJob)
        oldJob.start()
        runCurrent()

        val newToken = retries.begin("server")
        val newJob = launch(start = CoroutineStart.LAZY) {
            if (retries.isCurrent("server", newToken)) committed += "new"
            retries.finish("server", newToken)
        }
        retries.attach("server", newJob)
        newJob.start()
        runCurrent()
        releaseOld.complete(Unit)
        runCurrent()

        assertEquals(listOf("new"), committed)
        assertFalse(retries.contains("server"))
    }

    @Test
    fun retryKeysKeepTabsAndServersIndependent() {
        val retries = PartitionRetryTracker<Pair<String, String>>()
        val movieA = "movies" to "server-a"
        val seriesA = "series" to "server-a"
        val movieB = "movies" to "server-b"
        val movieJob = Job()
        val seriesJob = Job()
        val peerJob = Job()
        retries.begin(movieA)
        retries.attach(movieA, movieJob)
        val seriesToken = retries.begin(seriesA)
        retries.attach(seriesA, seriesJob)
        val peerToken = retries.begin(movieB)
        retries.attach(movieB, peerJob)

        retries.begin(movieA)

        assertTrue(movieJob.isCancelled)
        assertFalse(seriesJob.isCancelled)
        assertFalse(peerJob.isCancelled)
        assertTrue(retries.isCurrent(seriesA, seriesToken))
        assertTrue(retries.isCurrent(movieB, peerToken))
        retries.cancelAll()
    }

    @Test
    fun resetCancelsAllJobsAndDoesNotReuseAnOldToken() {
        val retries = PartitionRetryTracker<String>()
        val firstJob = Job()
        val secondJob = Job()
        val oldToken = retries.begin("first")
        retries.attach("first", firstJob)
        retries.begin("second")
        retries.attach("second", secondJob)

        retries.cancelAll()
        val newToken = retries.begin("first")
        retries.finish("first", oldToken)

        assertTrue(firstJob.isCancelled)
        assertTrue(secondJob.isCancelled)
        assertFalse(retries.contains("second"))
        assertFalse(retries.isCurrent("first", oldToken))
        assertTrue(newToken > oldToken)
        assertTrue(retries.isCurrent("first", newToken))
        retries.cancelAll()
    }

    @Test
    fun lazyJobCanFinishImmediatelyAfterItIsAttached() = runTest {
        val retries = PartitionRetryTracker<String>()
        val token = retries.begin("server")
        var entered = false
        val job = launch(UnconfinedTestDispatcher(testScheduler), start = CoroutineStart.LAZY) {
            entered = true
            assertTrue(retries.isCurrent("server", token))
            retries.finish("server", token)
        }
        assertFalse(entered)
        retries.attach("server", job)

        job.start()

        assertTrue(entered)
        assertTrue(job.isCompleted)
        assertFalse(retries.contains("server"))
        retries.cancelAll()
        assertFalse(job.isCancelled)
    }
}
