package me.paxton.yanamix.appshell.image

import coil3.ImageLoader
import coil3.disk.DiskCache
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class AppImageStartupTest {
    @Test
    fun slowRuntimeDoesNotAddAnotherSplashMinimumAndNavigationWaitsForReady() = runTest {
        val release = CompletableDeferred<Unit>()
        val owner = AppImageRuntimeOwner(backgroundScope, StandardTestDispatcher(testScheduler)) { release.await(); runtime() }
        var prepared = false
        var navigationCalls = 0
        owner.start()
        val startup = async {
            val route = prepareAppImageStartup(1_000, testScheduler.timeSource) { prepared = true; "library" }
            owner.await()
            navigationCalls++
            route
        }
        runCurrent()
        assertTrue(prepared)
        advanceTimeBy(2_000)
        runCurrent()
        assertFalse(startup.isCompleted)
        assertEquals(0, navigationCalls)
        release.complete(Unit)
        runCurrent()
        assertEquals("library", startup.await())
        assertEquals(2_000, testScheduler.currentTime)
        assertEquals(1, navigationCalls)
        owner.close()
    }

    @Test
    fun fastRuntimeStillKeepsOriginalMinimumAndPreparationTimeCountsTowardsIt() = runTest {
        val owner = AppImageRuntimeOwner(backgroundScope, StandardTestDispatcher(testScheduler)) { runtime() }
        owner.start()
        val startup = async {
            val route = prepareAppImageStartup(1_000, testScheduler.timeSource) { delay(400); "server-management" }
            owner.await()
            route
        }
        runCurrent()
        advanceTimeBy(999)
        runCurrent()
        assertFalse(startup.isCompleted)
        advanceTimeBy(1)
        runCurrent()
        assertEquals("server-management", startup.await())
        assertEquals(1_000, testScheduler.currentTime)
        owner.close()
    }

    private fun runtime() = object : AppImageRuntime {
        override val imageLoader: ImageLoader get() = error("Unused")
        override val diskCache: DiskCache get() = error("Unused")
        override fun close() = Unit
    }
}
