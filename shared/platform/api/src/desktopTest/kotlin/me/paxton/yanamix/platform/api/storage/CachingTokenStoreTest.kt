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

    private class FakeDelegateTokenStore(
        val values: MutableMap<String, String> = mutableMapOf(),
        private val onRead: suspend (String) -> Unit = {},
        private val onWrite: suspend (String) -> Unit = {},
    ) : TokenStore {
        val readCount = AtomicInteger(0)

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
    }
}
