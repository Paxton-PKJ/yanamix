package me.paxton.yanamix.platform.api.storage

import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest

class CachingTokenStoreTest {
    @Test
    fun warmHitsAreServedFromMemoryWithoutDelegateReads() = runTest {
        val delegate = FakeDelegateTokenStore(mutableMapOf("emby.token.s1" to "secret-1"))
        val store = CachingTokenStore(delegate)

        assertEquals("secret-1", store.read("emby.token.s1"))
        assertEquals("secret-1", store.read("emby.token.s1"))
        assertEquals("secret-1", store.read("emby.token.s1"))
        assertEquals(1, delegate.readCount.get())
    }

    @Test
    fun absentKeysAreCachedAsNull() = runTest {
        val delegate = FakeDelegateTokenStore()
        val store = CachingTokenStore(delegate)

        assertNull(store.read("emby.token.missing"))
        assertNull(store.read("emby.token.missing"))
        assertNull(store.read("emby.token.missing"))
        assertEquals(1, delegate.readCount.get())
    }

    @Test
    fun concurrentColdMissesForSameKeyCoalesceIntoSingleDelegateRead() = runTest {
        val gate = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()
        val delegate = FakeDelegateTokenStore(
            values = mutableMapOf("emby.token.s1" to "coalesced-token"),
            onRead = {
                started.complete(Unit)
                gate.await()
            },
        )
        val store = CachingTokenStore(delegate)

        val callers = List(16) {
            async(start = CoroutineStart.UNDISPATCHED) { store.read("emby.token.s1") }
        }
        started.await()
        assertEquals(1, delegate.readCount.get())

        gate.complete(Unit)
        val results = callers.awaitAll()
        assertTrue(results.all { it == "coalesced-token" })
        assertEquals(1, delegate.readCount.get())
    }

    @Test
    fun cancelingOneAwaitingCallerDoesNotCancelOtherCallers() = runTest {
        val gate = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()
        val delegate = FakeDelegateTokenStore(
            values = mutableMapOf("emby.token.s1" to "shared-token"),
            onRead = {
                started.complete(Unit)
                gate.await()
            },
        )
        val store = CachingTokenStore(delegate)

        val first = async(start = CoroutineStart.UNDISPATCHED) { store.read("emby.token.s1") }
        val second = async(start = CoroutineStart.UNDISPATCHED) { store.read("emby.token.s1") }
        started.await()

        first.cancel()
        assertFailsWith<CancellationException> { first.await() }

        gate.complete(Unit)
        assertEquals("shared-token", second.await())
        assertEquals(1, delegate.readCount.get())
    }

    @Test
    fun writeUpdatesCacheAtomicallyAndWriteNullEvictsImmediately() = runTest {
        val delegate = FakeDelegateTokenStore()
        val store = CachingTokenStore(delegate)

        store.write("emby.token.s1", "token-v1")
        assertEquals("token-v1", delegate.values["emby.token.s1"])
        assertEquals("token-v1", store.read("emby.token.s1"))
        assertEquals(0, delegate.readCount.get())

        store.write("emby.token.s1", "token-v2")
        assertEquals("token-v2", store.read("emby.token.s1"))
        assertEquals(0, delegate.readCount.get())

        // Writing null evicts the entry immediately so the token reference is dropped from memory.
        store.write("emby.token.s1", null)
        assertNull(delegate.values["emby.token.s1"])
        assertNull(store.read("emby.token.s1"))
        assertEquals(1, delegate.readCount.get())
        // Subsequent reads hit the cached absent entry.
        assertNull(store.read("emby.token.s1"))
        assertEquals(1, delegate.readCount.get())
    }

    @Test
    fun delegateReadAndWriteExceptionsPropagateAndAreNeverCached() = runTest {
        val readFailure = IllegalStateException("keyring read failed")
        val writeFailure = IllegalStateException("keyring write failed")
        var failRead = true
        var failWrite = true
        val delegate = FakeDelegateTokenStore(
            values = mutableMapOf("emby.token.s1" to "recovered-token", "emby.token.s2" to "existing-token"),
            onRead = { if (failRead) throw readFailure },
            onWrite = { if (failWrite) throw writeFailure },
        )
        val store = CachingTokenStore(delegate)

        assertSame(readFailure, assertFailsWith<IllegalStateException> { store.read("emby.token.s1") })
        failRead = false
        assertEquals("recovered-token", store.read("emby.token.s1"))
        assertEquals(2, delegate.readCount.get())

        // Failed write on an uncached key leaves it uncached.
        assertSame(writeFailure, assertFailsWith<IllegalStateException> { store.write("emby.token.s2", "bad") })
        assertEquals("existing-token", store.read("emby.token.s2"))

        // Failed write on a cached key leaves the previously cached value intact.
        assertSame(writeFailure, assertFailsWith<IllegalStateException> { store.write("emby.token.s1", "bad") })
        assertEquals("recovered-token", store.read("emby.token.s1"))

        failWrite = false
        store.write("emby.token.s1", "updated-token")
        assertEquals("updated-token", store.read("emby.token.s1"))
    }

    @Test
    fun concurrentWriteIsNotOverwrittenByStaleInFlightRead() = runTest {
        val readStarted = CompletableDeferred<Unit>()
        val allowReadToFinish = CompletableDeferred<Unit>()
        val delegate = FakeDelegateTokenStore(
            values = mutableMapOf("emby.token.s1" to "stale-token"),
            onRead = {
                readStarted.complete(Unit)
                allowReadToFinish.await()
            },
        )
        val store = CachingTokenStore(delegate)

        val staleRead = async(start = CoroutineStart.UNDISPATCHED) { store.read("emby.token.s1") }
        readStarted.await()

        store.write("emby.token.s1", "fresh-token")
        allowReadToFinish.complete(Unit)
        staleRead.await()

        assertEquals("fresh-token", store.read("emby.token.s1"))
    }

    @Test
    fun closeCancelsInFlightCoalescedReadersAndRejectsSubsequentOperations() = runTest {
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val delegateCancelled = CompletableDeferred<Unit>()
        val delegate = FakeDelegateTokenStore(
            values = mutableMapOf("emby.token.s1" to "secret-1"),
            onRead = {
                started.complete(Unit)
                try {
                    gate.await()
                } catch (cancelled: CancellationException) {
                    delegateCancelled.complete(Unit)
                    throw cancelled
                }
            },
        )
        val store = CachingTokenStore(delegate)

        val callers = List(8) {
            async(start = CoroutineStart.UNDISPATCHED) { store.read("emby.token.s1") }
        }
        started.await()
        assertEquals(1, delegate.readCount.get())

        store.close()
        // Idempotent second close must be a safe no-op.
        store.close()

        delegateCancelled.await()
        callers.forEach { caller ->
            assertFailsWith<CancellationException> { caller.await() }
        }

        // Subsequent reads and writes must fail with CancellationException without touching delegate.
        assertFailsWith<CancellationException> { store.read("emby.token.s1") }
        assertFailsWith<CancellationException> { store.write("emby.token.s1", "new-value") }
        assertEquals(1, delegate.readCount.get())
        assertEquals("secret-1", delegate.values["emby.token.s1"])
    }

    @Test
    fun invalidateKeyEvictsSingleEntryAndObservesExternalDelegateChange() = runTest {
        val delegate = FakeDelegateTokenStore(
            mutableMapOf(
                "emby.token.s1" to "token-v1",
                "emby.token.s2" to "other-v1",
            ),
        )
        CachingTokenStore(delegate).use { store ->
            assertEquals("token-v1", store.read("emby.token.s1"))
            assertEquals("other-v1", store.read("emby.token.s2"))
            assertEquals(2, delegate.readCount.get())

            // Simulate external OS keyring mutation outside the running app process.
            delegate.values["emby.token.s1"] = "token-v2-external"
            delegate.values["emby.token.s2"] = "other-v2-external"

            // Warm cache still serves previous values until invalidated.
            assertEquals("token-v1", store.read("emby.token.s1"))
            assertEquals("other-v1", store.read("emby.token.s2"))
            assertEquals(2, delegate.readCount.get())

            store.invalidate("emby.token.s1")
            assertEquals(listOf("emby.token.s1"), delegate.invalidatedKeys)

            // Only invalidated key re-reads from delegate; untouched key remains cached.
            assertEquals("token-v2-external", store.read("emby.token.s1"))
            assertEquals("other-v1", store.read("emby.token.s2"))
            assertEquals(3, delegate.readCount.get())
        }
    }

    @Test
    fun invalidateAllEvictsAllEntriesIncludingCachedNullsAndObservesExternalChanges() = runTest {
        val delegate = FakeDelegateTokenStore(mutableMapOf("emby.token.s1" to "token-v1"))
        CachingTokenStore(delegate).use { store ->
            assertEquals("token-v1", store.read("emby.token.s1"))
            assertNull(store.read("emby.token.s2"))
            assertEquals(2, delegate.readCount.get())

            // Simulate external OS keyring updates (rotating s1 and adding previously absent s2).
            delegate.values["emby.token.s1"] = "token-v2-external"
            delegate.values["emby.token.s2"] = "added-externally"

            store.invalidateAll()
            assertEquals(1, delegate.invalidateAllCount.get())

            assertEquals("token-v2-external", store.read("emby.token.s1"))
            assertEquals("added-externally", store.read("emby.token.s2"))
            assertEquals(4, delegate.readCount.get())
        }
    }

    @Test
    fun concurrentInvalidatePreventsStaleInFlightReadFromRepopulatingCache() = runTest {
        val firstReadStarted = CompletableDeferred<Unit>()
        val allowFirstReadToFinish = CompletableDeferred<Unit>()
        val invocation = AtomicInteger(0)
        val delegate = FakeDelegateTokenStore(
            values = mutableMapOf("emby.token.s1" to "stale-token"),
            onRead = {
                if (invocation.incrementAndGet() == 1) {
                    firstReadStarted.complete(Unit)
                    allowFirstReadToFinish.await()
                }
            },
        )
        CachingTokenStore(delegate).use { store ->
            val staleRead = async(start = CoroutineStart.UNDISPATCHED) { store.read("emby.token.s1") }
            firstReadStarted.await()

            // External rotation + explicit invalidation while staleRead is still suspended.
            delegate.values["emby.token.s1"] = "fresh-external-token"
            store.invalidate("emby.token.s1")

            // A new reader arriving after invalidation must NOT coalesce onto the pre-invalidation flight.
            assertEquals("fresh-external-token", store.read("emby.token.s1"))
            assertEquals(2, delegate.readCount.get())

            // Allow the stale read to finish; neither cache nor the stale waiter may observe the old token.
            allowFirstReadToFinish.complete(Unit)
            assertEquals("fresh-external-token", staleRead.await())
            assertEquals("fresh-external-token", store.read("emby.token.s1"))
            assertEquals(2, delegate.readCount.get())
        }
    }

    @Test
    fun concurrentInvalidateAllPreventsStaleInFlightReadFromRepopulatingCache() = runTest {
        val firstReadStarted = CompletableDeferred<Unit>()
        val allowFirstReadToFinish = CompletableDeferred<Unit>()
        val invocation = AtomicInteger(0)
        val delegate = FakeDelegateTokenStore(
            values = mutableMapOf("emby.token.s1" to "stale-token"),
            onRead = {
                if (invocation.incrementAndGet() == 1) {
                    firstReadStarted.complete(Unit)
                    allowFirstReadToFinish.await()
                }
            },
        )
        CachingTokenStore(delegate).use { store ->
            val staleRead = async(start = CoroutineStart.UNDISPATCHED) { store.read("emby.token.s1") }
            firstReadStarted.await()

            delegate.values["emby.token.s1"] = "fresh-after-invalidate-all"
            store.invalidateAll()

            // Allow stale read to complete first; it must NOT populate cache or return stale-token to its waiter.
            allowFirstReadToFinish.complete(Unit)
            assertEquals("fresh-after-invalidate-all", staleRead.await())

            // Subsequent read hits the fresh value without resurrecting stale-token.
            assertEquals("fresh-after-invalidate-all", store.read("emby.token.s1"))
            assertEquals(2, delegate.readCount.get())
        }
    }

    @Test
    fun suspendedReadWaitersReceiveRotatedTokenAfterConcurrentWriteAndNeverOldToken() = runTest {
        val readCapturedOld = CompletableDeferred<Unit>()
        val releaseOldRead = CompletableDeferred<Unit>()
        val invocation = AtomicInteger(0)
        val delegate = FakeDelegateTokenStore(
            values = mutableMapOf("emby.token.s1" to "synthetic-token-old"),
            onRead = {
                if (invocation.incrementAndGet() == 1) {
                    readCapturedOld.complete(Unit)
                    releaseOldRead.await()
                }
            },
        )
        CachingTokenStore(delegate).use { store ->
            val waiter1 = async(start = CoroutineStart.UNDISPATCHED) { store.read("emby.token.s1") }
            val waiter2 = async(start = CoroutineStart.UNDISPATCHED) { store.read("emby.token.s1") }
            readCapturedOld.await()

            // Credential rotation / account switch while old read is suspended after capturing old value.
            store.write("emby.token.s1", "synthetic-token-new")

            releaseOldRead.complete(Unit)
            assertEquals("synthetic-token-new", waiter1.await())
            assertEquals("synthetic-token-new", waiter2.await())
            assertEquals("synthetic-token-new", store.read("emby.token.s1"))
            // Waiters hit the warm write-through cache entry on retry; no extra delegate read is needed.
            assertEquals(1, delegate.readCount.get())
        }
    }

    @Test
    fun suspendedReadWaitersReceiveNullAfterConcurrentLogoutAndNeverOldToken() = runTest {
        val readCapturedOld = CompletableDeferred<Unit>()
        val releaseOldRead = CompletableDeferred<Unit>()
        val invocation = AtomicInteger(0)
        val delegate = FakeDelegateTokenStore(
            values = mutableMapOf("emby.token.s1" to "synthetic-token-old"),
            onRead = {
                if (invocation.incrementAndGet() == 1) {
                    readCapturedOld.complete(Unit)
                    releaseOldRead.await()
                }
            },
        )
        CachingTokenStore(delegate).use { store ->
            val waiter1 = async(start = CoroutineStart.UNDISPATCHED) { store.read("emby.token.s1") }
            val waiter2 = async(start = CoroutineStart.UNDISPATCHED) { store.read("emby.token.s1") }
            readCapturedOld.await()

            // Logout clears token while old read is suspended after capturing old value.
            store.write("emby.token.s1", null)

            releaseOldRead.complete(Unit)
            assertNull(waiter1.await())
            assertNull(waiter2.await())
            assertNull(store.read("emby.token.s1"))
            assertEquals(2, delegate.readCount.get())
        }
    }

    @Test
    fun sharedReaderCancellationDuringStaleReadRotationDoesNotAffectSurvivingReader() = runTest {
        val readCapturedOld = CompletableDeferred<Unit>()
        val releaseOldRead = CompletableDeferred<Unit>()
        val invocation = AtomicInteger(0)
        val delegate = FakeDelegateTokenStore(
            values = mutableMapOf("emby.token.s1" to "synthetic-token-old"),
            onRead = {
                if (invocation.incrementAndGet() == 1) {
                    readCapturedOld.complete(Unit)
                    releaseOldRead.await()
                }
            },
        )
        CachingTokenStore(delegate).use { store ->
            val cancelledReader = async(start = CoroutineStart.UNDISPATCHED) { store.read("emby.token.s1") }
            val survivingReader = async(start = CoroutineStart.UNDISPATCHED) { store.read("emby.token.s1") }
            readCapturedOld.await()

            cancelledReader.cancel()
            assertFailsWith<CancellationException> { cancelledReader.await() }

            store.write("emby.token.s1", "synthetic-token-new")
            releaseOldRead.complete(Unit)

            assertEquals("synthetic-token-new", survivingReader.await())
            assertEquals("synthetic-token-new", store.read("emby.token.s1"))
        }
    }

    @Test
    fun closeAfterRotationCancelsSuspendedStaleWaitersInsteadOfReturningOldOrNewToken() = runTest {
        val readCapturedOld = CompletableDeferred<Unit>()
        val releaseOldRead = CompletableDeferred<Unit>()
        val delegate = FakeDelegateTokenStore(
            values = mutableMapOf("emby.token.s1" to "synthetic-token-old"),
            onRead = {
                readCapturedOld.complete(Unit)
                releaseOldRead.await()
            },
        )
        val store = CachingTokenStore(delegate)
        val waiter1 = async(start = CoroutineStart.UNDISPATCHED) { store.read("emby.token.s1") }
        val waiter2 = async(start = CoroutineStart.UNDISPATCHED) { store.read("emby.token.s1") }
        readCapturedOld.await()

        store.write("emby.token.s1", "synthetic-token-new")
        store.close()
        releaseOldRead.complete(Unit)

        assertFailsWith<CancellationException> { waiter1.await() }
        assertFailsWith<CancellationException> { waiter2.await() }
        assertFailsWith<CancellationException> { store.read("emby.token.s1") }
    }

    @Test
    fun writeThatMutatesOrDeletesBackingStoreBeforeThrowingEvictsWarmCacheAndPropagatesError() = runTest {
        val mutateFailure = IllegalStateException("keyring write failed after partial mutation")
        val deleteFailure = IllegalStateException("keyring write failed after deleting old token")
        var writeStep = 0
        lateinit var delegate: FakeDelegateTokenStore
        delegate = FakeDelegateTokenStore(
            values = mutableMapOf("emby.token.s1" to "synthetic-token-old"),
            onWrite = { key ->
                when (++writeStep) {
                    1 -> {
                        delegate.values[key] = "synthetic-token-partial"
                        throw mutateFailure
                    }
                    2 -> {
                        delegate.values.remove(key)
                        throw deleteFailure
                    }
                }
            },
        )
        CachingTokenStore(delegate).use { store ->
            // Warm cache with initial synthetic token.
            assertEquals("synthetic-token-old", store.read("emby.token.s1"))
            assertEquals(1, delegate.readCount.get())

            // Backing store mutates value then throws: original error propagates and stale cache is evicted.
            assertSame(
                mutateFailure,
                assertFailsWith<IllegalStateException> { store.write("emby.token.s1", "synthetic-token-new") },
            )
            assertEquals("synthetic-token-partial", store.read("emby.token.s1"))
            assertEquals(2, delegate.readCount.get())

            // Backing store deletes value then throws: original error propagates and stale cache is evicted.
            assertSame(
                deleteFailure,
                assertFailsWith<IllegalStateException> { store.write("emby.token.s1", "synthetic-token-next") },
            )
            assertNull(store.read("emby.token.s1"))
            assertEquals(3, delegate.readCount.get())
        }
    }

    @Test
    fun writeThatMutatesOrDeletesBackingStoreBeforeCancellingEvictsWarmCacheAndPropagatesCancellation() = runTest {
        val writeMutated = CompletableDeferred<Unit>()
        val writeGate = CompletableDeferred<Unit>()
        lateinit var delegate: FakeDelegateTokenStore
        delegate = FakeDelegateTokenStore(
            values = mutableMapOf("emby.token.s1" to "synthetic-token-old"),
            onWrite = { key ->
                delegate.values.remove(key)
                writeMutated.complete(Unit)
                writeGate.await()
            },
        )
        CachingTokenStore(delegate).use { store ->
            assertEquals("synthetic-token-old", store.read("emby.token.s1"))
            assertEquals(1, delegate.readCount.get())

            val cancelledWrite = async(start = CoroutineStart.UNDISPATCHED) {
                store.write("emby.token.s1", "synthetic-token-new")
            }
            writeMutated.await()
            cancelledWrite.cancel()
            assertFailsWith<CancellationException> { cancelledWrite.await() }

            // Must NOT keep serving unconfirmed "synthetic-token-old" from cache after cancelled write.
            assertNull(store.read("emby.token.s1"))
            assertEquals(2, delegate.readCount.get())
        }
    }

    @Test
    fun writeFailureOrCancellationWithSideEffectInvalidatesInFlightRead() = runTest {
        // Case 1: delegate.write mutates backing store then throws while an old read is suspended.
        val readCapturedOld = CompletableDeferred<Unit>()
        val releaseOldRead = CompletableDeferred<Unit>()
        val readCalls = AtomicInteger(0)
        val writeFailure = IllegalStateException("keyring write failed after mutation")
        lateinit var delegate: FakeDelegateTokenStore
        delegate = FakeDelegateTokenStore(
            values = mutableMapOf("emby.token.s1" to "synthetic-token-old"),
            onRead = {
                if (readCalls.incrementAndGet() == 1) {
                    readCapturedOld.complete(Unit)
                    releaseOldRead.await()
                }
            },
            onWrite = { key ->
                delegate.values[key] = "synthetic-token-mutated"
                throw writeFailure
            },
        )
        CachingTokenStore(delegate).use { store ->
            val staleWaiter = async(start = CoroutineStart.UNDISPATCHED) { store.read("emby.token.s1") }
            readCapturedOld.await()

            assertSame(
                writeFailure,
                assertFailsWith<IllegalStateException> { store.write("emby.token.s1", "synthetic-token-new") },
            )
            releaseOldRead.complete(Unit)

            assertEquals("synthetic-token-mutated", staleWaiter.await())
            assertEquals("synthetic-token-mutated", store.read("emby.token.s1"))
            assertEquals(2, delegate.readCount.get())
        }

        // Case 2: delegate.write deletes backing store then cancels while an old read is suspended.
        val cancelReadCapturedOld = CompletableDeferred<Unit>()
        val releaseCancelOldRead = CompletableDeferred<Unit>()
        val cancelReadCalls = AtomicInteger(0)
        val writeDeleted = CompletableDeferred<Unit>()
        val writeGate = CompletableDeferred<Unit>()
        lateinit var cancelDelegate: FakeDelegateTokenStore
        cancelDelegate = FakeDelegateTokenStore(
            values = mutableMapOf("emby.token.s1" to "synthetic-token-old"),
            onRead = {
                if (cancelReadCalls.incrementAndGet() == 1) {
                    cancelReadCapturedOld.complete(Unit)
                    releaseCancelOldRead.await()
                }
            },
            onWrite = { key ->
                cancelDelegate.values.remove(key)
                writeDeleted.complete(Unit)
                writeGate.await()
            },
        )
        CachingTokenStore(cancelDelegate).use { store ->
            val staleWaiter = async(start = CoroutineStart.UNDISPATCHED) { store.read("emby.token.s1") }
            cancelReadCapturedOld.await()

            val cancelledWrite = async(start = CoroutineStart.UNDISPATCHED) {
                store.write("emby.token.s1", "synthetic-token-new")
            }
            writeDeleted.await()
            cancelledWrite.cancel()
            assertFailsWith<CancellationException> { cancelledWrite.await() }

            releaseCancelOldRead.complete(Unit)
            assertNull(staleWaiter.await())
            assertNull(store.read("emby.token.s1"))
            assertEquals(2, cancelDelegate.readCount.get())
        }
    }

    private class FakeDelegateTokenStore(
        val values: MutableMap<String, String> = mutableMapOf(),
        private val onRead: suspend (String) -> Unit = {},
        private val onWrite: suspend (String) -> Unit = {},
    ) : TokenStore {
        val readCount = AtomicInteger(0)
        val invalidatedKeys = mutableListOf<String>()
        val invalidateAllCount = AtomicInteger(0)

        override suspend fun read(key: String): String? {
            readCount.incrementAndGet()
            val snapshot = values[key]
            onRead(key)
            return snapshot
        }

        override suspend fun write(key: String, value: String?) {
            onWrite(key)
            if (value == null) values.remove(key) else values[key] = value
        }

        override suspend fun invalidate(key: String) {
            invalidatedKeys += key
        }

        override suspend fun invalidateAll() {
            invalidateAllCount.incrementAndGet()
        }
    }
}
