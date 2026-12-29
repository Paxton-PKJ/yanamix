package me.paxton.yanamix.data.media

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.data.cache.CacheRead
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.repository.Resource

class CacheObservationTest {
    @Test
    fun lateMissCannotReplaceACommittedHitWithAnEmptyTerminalState() = runTest {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var reads = 0
        val observation = CacheObservation<String>(CacheRead.Miss, refreshing = true, cacheOnly = false) {
            reads++
            entered.complete(Unit)
            release.await()
            CacheRead.Hit("committed", 123L)
        }
        val refresh = launch { observation.onSuccess { null } }
        entered.await()
        val lateRead = launch(start = CoroutineStart.UNDISPATCHED) { observation.onRead(CacheRead.Miss) }
        assertTrue(observation.resources().first().isRevalidating)
        assertFalse(lateRead.isCompleted)
        release.complete(Unit)
        refresh.join()
        lateRead.join()

        val terminal = observation.resources().first()
        assertEquals("committed", terminal.value)
        assertEquals(123L, terminal.lastLoadedAt?.toEpochMilliseconds())
        assertEquals(Resource.Origin.Cache, terminal.origin)
        assertFalse(terminal.isRevalidating)
        assertNull(terminal.lastFailure)
        assertEquals(2, reads)
    }

    @Test
    fun aConfirmedDeletionRemainsVisibleAndTheSubscriptionCanRecover() = runTest {
        var persisted: CacheRead<String> = CacheRead.Hit("old", 123L)
        val observation = CacheObservation<String>(CacheRead.Miss, refreshing = true, cacheOnly = false) { persisted }
        observation.onSuccess { null }
        persisted = CacheRead.Miss
        observation.onRead(CacheRead.Miss)
        val deleted = observation.resources().first()
        assertNull(deleted.value)
        assertFalse(deleted.isRevalidating)
        assertIs<DomainError.NotFound>(deleted.lastFailure)

        observation.onRead(CacheRead.Hit("restored", 234L))
        val restored = observation.resources().first()
        assertEquals("restored", restored.value)
        assertNull(restored.lastFailure)
    }

    @Test
    fun aMissingConfirmationKeepsItsExplicitFailure() = runTest {
        val observation = CacheObservation<String>(CacheRead.Miss, refreshing = true, cacheOnly = false) { CacheRead.Miss }
        val failure = DomainError.NotFound("missing after commit")
        observation.onSuccess { failure }
        val result = observation.resources().first()
        assertEquals(failure, result.lastFailure)
        assertNull(result.value)
        assertFalse(result.isRevalidating)
    }

    @Test
    fun cacheOnlyAndFailedRefreshDoNotPerformConfirmationReads() = runTest {
        val cached = CacheObservation<String>(CacheRead.Miss, refreshing = false, cacheOnly = true) {
            error("CacheOnly must not confirm a refresh")
        }
        assertIs<DomainError.NotFound>(cached.resources().first().lastFailure)
        cached.onRead(CacheRead.Hit("ready", 123L))
        assertNull(cached.resources().first().lastFailure)
        val refresh = CacheObservation(CacheRead.Hit("old", 123L), refreshing = true, cacheOnly = false) {
            error("A failed refresh must not confirm a write")
        }
        val failure = DomainError.ExternalFailure("offline")
        refresh.onFailure(failure)
        refresh.onRead(CacheRead.Hit("new", 234L))
        val result = refresh.resources().first()
        assertEquals("new", result.value)
        assertEquals(failure, result.lastFailure)
        assertFalse(result.isRevalidating)
    }
}
