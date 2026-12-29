package me.paxton.yanamix.appshell.image

import coil3.ImageLoader
import coil3.disk.DiskCache
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class AppImageRuntimeOwnerTest {
    @Test
    fun suspendedConstructionSharesOneRuntimeAndReleasesExactlyOnce() = runTest {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val runtime = RecordingRuntime()
        var calls = 0
        val owner = AppImageRuntimeOwner(backgroundScope, StandardTestDispatcher(testScheduler)) {
            calls++
            entered.complete(Unit)
            release.await()
            runtime
        }
        owner.start()
        val first = async { owner.await() }
        val second = async { owner.await() }
        runCurrent()
        assertTrue(entered.isCompleted)
        assertEquals(1, calls)
        assertIs<AppImageRuntimeState.Loading>(owner.state.value)
        assertTrue(!first.isCompleted && !second.isCompleted)
        release.complete(Unit)
        runCurrent()
        assertSame(runtime, first.await())
        assertSame(runtime, second.await())
        assertSame(runtime, owner.await())
        owner.close()
        owner.close()
        assertEquals(1, runtime.closes)
    }

    @Test
    fun closeWhileNonCooperativeFactoryRunsReleasesLateResult() = runTest {
        val release = CompletableDeferred<Unit>()
        val runtime = RecordingRuntime()
        val owner = AppImageRuntimeOwner(backgroundScope, StandardTestDispatcher(testScheduler)) {
            withContext(NonCancellable) { release.await(); runtime }
        }
        owner.start()
        runCurrent()
        owner.close()
        release.complete(Unit)
        runCurrent()
        assertEquals(1, runtime.closes)
        assertIs<AppImageRuntimeState.Closed>(owner.state.value)
    }

    @Test
    fun failureIsTerminalAndAwaitPropagatesOriginalCause() = runTest {
        val failure = IllegalStateException("factory failed")
        val owner = AppImageRuntimeOwner(backgroundScope, StandardTestDispatcher(testScheduler)) { throw failure }
        owner.start()
        runCurrent()
        assertSame(failure, assertFailsWith<IllegalStateException> { owner.await() })
        assertSame(failure, assertIs<AppImageRuntimeState.Failed>(owner.state.value).failure)
        owner.close()
    }

    @Test
    fun cooperativeCancellationCancelsFactory() = runTest {
        val entered = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        val owner = AppImageRuntimeOwner(backgroundScope, StandardTestDispatcher(testScheduler)) {
            try { entered.complete(Unit); CompletableDeferred<Unit>().await(); error("unreachable") }
            finally { cancelled.complete(Unit) }
        }
        owner.start()
        runCurrent()
        assertTrue(entered.isCompleted)
        owner.close()
        runCurrent()
        assertTrue(cancelled.isCompleted)
    }

    private class RecordingRuntime : AppImageRuntime {
        override val imageLoader: ImageLoader get() = error("Owner must not access the loader")
        override val diskCache: DiskCache get() = error("Owner must not access the cache")
        var closes = 0
        override fun close() { closes++ }
    }
}
