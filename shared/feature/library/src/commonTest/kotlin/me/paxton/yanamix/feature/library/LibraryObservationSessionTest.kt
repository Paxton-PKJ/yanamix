package me.paxton.yanamix.feature.library

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.domain.repository.Resource

@OptIn(ExperimentalCoroutinesApi::class)
class LibraryObservationSessionTest {
    @Test
    fun repeatedDynamicRailRemovalReleasesInitialChildrenEvenBeforeProducerStarts() = runTest {
        val session = LibraryObservationSession(backgroundScope)
        session.commit()
        val childrenBeforeRails = session.job.children.count()
        var entries = 0
        val source = flow<Resource<List<String>>> {
            entries++
            awaitCancellation()
        }
        repeat(3) { round ->
            // A membership update can remove a rail before its scheduled producer ever enters try.
            val notStarted = session.observe(source, initialSnapshot = false) { _, _ -> }
            notStarted.job.cancel()
            runCurrent()
            assertEquals(round, entries)
            assertTrue(notStarted.initial.isCancelled, "Unstarted dynamic producer must release its unused initial")
            assertEquals(childrenBeforeRails, session.job.children.count(), "Removed rail must leave no session child")

            val started = session.observe(source, initialSnapshot = false) { _, _ -> }
            runCurrent()
            assertEquals(round + 1, entries)
            started.job.cancel()
            runCurrent()
            assertTrue(started.initial.isCancelled)
            assertEquals(childrenBeforeRails, session.job.children.count())
        }
        assertTrue(session.job.isActive, "Rail cancellation must not end the loading generation")
    }

    @Test
    fun cancellationBeforeInitialProducerStartsCancelsItsRealInitialAwait() = runTest {
        val session = LibraryObservationSession(backgroundScope)
        val initial = session.observe(flow<Resource<List<String>>> { awaitCancellation() }) { _, _ -> }
        initial.job.cancel()
        runCurrent()
        assertTrue(initial.initial.isCancelled)
        assertTrue(session.job.isActive)
    }
}
