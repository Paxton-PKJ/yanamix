package me.paxton.yanamix.danmaku.ui

import androidx.compose.runtime.AbstractApplier
import androidx.compose.runtime.Composition
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.remember
import java.util.concurrent.CountDownLatch
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue
import me.paxton.yanamix.danmaku.ui.atlas.DesktopAtlasTextRenderer
import me.paxton.yanamix.danmaku.ui.atlas.initializeParagraphCapture

class DesktopAtlasCompositionTest {
    private class NoNodes : AbstractApplier<Unit>(Unit) {
        override fun insertBottomUp(index: Int, instance: Unit) = error("No UI nodes in this composition")
        override fun insertTopDown(index: Int, instance: Unit) = error("No UI nodes in this composition")
        override fun move(from: Int, to: Int, count: Int) = error("No UI nodes in this composition")
        override fun remove(index: Int, count: Int) = error("No UI nodes in this composition")
        override fun onClear() = Unit
    }

    @Test(timeout = 300_000)
    fun anAbandonedCompositionClosesItsSuspendedInitializer() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val recomposer = Recomposer(EmptyCoroutineContext)
        val composition = Composition(NoNodes(), recomposer)
        var renderer: DesktopAtlasTextRenderer? = null
        val cause = IllegalStateException("controlled composition abandonment")
        try {
            assertSame(cause, assertFailsWith<IllegalStateException> {
                composition.setContent {
                    renderer = remember {
                        DesktopAtlasTextRenderer(initializeCapture = {
                            entered.countDown(); release.await(); initializeParagraphCapture()
                        })
                    }
                    throw cause
                }
            })
            entered.await()
            assertTrue(requireNotNull(renderer).snapshot().closed,
                "A renderer remembered by an uncommitted composition must close on abandonment")
            assertEquals(1L, release.count, "Abandonment must not join the initializing worker")
            release.countDown()
            requireNotNull(renderer).awaitClosed()
            assertTrue(requireNotNull(renderer).snapshot().workerClosed)
        } finally {
            release.countDown()
            renderer?.let { it.close(); it.awaitClosed() }
            composition.dispose()
            recomposer.cancel()
        }
    }

    @Test(timeout = 300_000)
    fun forgettingTheRememberedRendererClosesItWithoutADisposableEffect() {
        val recomposer = Recomposer(EmptyCoroutineContext)
        val composition = Composition(NoNodes(), recomposer)
        var renderer: DesktopAtlasTextRenderer? = null
        try {
            composition.setContent { renderer = remember { DesktopAtlasTextRenderer() } }
            requireNotNull(renderer).awaitIdle()
            composition.dispose()
            assertTrue(requireNotNull(renderer).snapshot().closed)
            requireNotNull(renderer).awaitClosed()
            assertTrue(requireNotNull(renderer).snapshot().workerClosed)
        } finally {
            renderer?.let { it.close(); it.awaitClosed() }
            composition.dispose()
            recomposer.cancel()
        }
    }
}
