package me.paxton.yanamix.danmaku.ui

import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.snapshots.SnapshotStateObserver
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import java.awt.EventQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue
import me.paxton.yanamix.danmaku.ui.atlas.DesktopAtlasTextRenderer
import me.paxton.yanamix.danmaku.ui.atlas.initializeParagraphCapture

class DesktopAtlasInitializationTest {
    private val text = TextMeasurer(createFontFamilyResolver(), Density(1f), LayoutDirection.Ltr)
        .measure("初始化 A🙂弹幕", TextStyle(fontSize = 28.sp), softWrap = false, maxLines = 1)

    private fun frame(renderer: DanmakuTextRenderer): IntArray {
        val image = ImageBitmap(512, 128)
        CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(image), Size(512f, 128f)) {
            renderer.beginFrame(this)
            try { renderer.draw(this, text, Color.White, Offset(20f, 20f), Fill) }
            finally { renderer.endFrame() }
        }
        return IntArray(image.width * image.height).also { image.readPixels(it) }
    }

    @Test(timeout = 300_000)
    fun aSuspendedRealInitializerLeavesTextDrawableWithoutCapturingOrWaiting() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val initializeCount = AtomicInteger()
        val owner = Thread.currentThread()
        val renderer = DesktopAtlasTextRenderer(initializeCapture = {
            assertTrue(Thread.currentThread() !== owner)
            initializeCount.incrementAndGet()
            entered.countDown()
            release.await()
            initializeParagraphCapture()
        })
        try {
            entered.await()
            val expected = frame(ComposeDanmakuTextRenderer)
            assertTrue(expected.any { it != 0 }, "The initialization frame must contain real text pixels")
            assertContentEquals(expected, frame(renderer))
            assertEquals(1L, release.count, "Drawing must finish while actual resource initialization is suspended")
            assertEquals(0L, renderer.snapshot().captures, "UI must not capture a paragraph before its bridge is ready")
            release.countDown()
            renderer.awaitIdle()
            assertContentEquals(expected, frame(renderer))
            renderer.awaitIdle()
            frame(renderer)
            assertEquals(1, initializeCount.get())
            assertEquals(1L, renderer.snapshot().captures)
            assertEquals(1L, renderer.snapshot().hotPasses)
        } finally {
            release.countDown()
            renderer.close()
            renderer.awaitClosed()
        }
    }

    @Test(timeout = 300_000)
    fun initializationPublicationUsesTheExistingPausedRedrawPolicy() {
        for (paused in listOf(false, true)) {
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            val changes = AtomicInteger()
            val renderer = DesktopAtlasTextRenderer(redrawOnReady = {
                assertTrue(EventQueue.isDispatchThread())
                paused
            }, initializeCapture = {
                entered.countDown(); release.await(); initializeParagraphCapture()
            })
            val observer = SnapshotStateObserver { it() }
            observer.start()
            try {
                entered.await()
                observer.observeReads(Any(), { changes.incrementAndGet() }) { frame(renderer) }
                release.countDown()
                renderer.awaitIdle()
                EventQueue.invokeAndWait { Snapshot.sendApplyNotifications() }
                assertEquals(if (paused) 1 else 0, changes.get())
            } finally {
                release.countDown(); observer.stop(); renderer.close(); renderer.awaitClosed()
            }
        }
    }

    @Test(timeout = 300_000)
    fun closeDuringInitializationDoesNotJoinOrPublishLateReadiness() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val changes = AtomicInteger()
        val renderer = DesktopAtlasTextRenderer(initializeCapture = {
            entered.countDown(); release.await(); initializeParagraphCapture()
        })
        val observer = SnapshotStateObserver { it() }
        observer.start()
        try {
            entered.await()
            observer.observeReads(Any(), { changes.incrementAndGet() }) { frame(renderer) }
            renderer.close()
            assertEquals(1L, release.count)
            assertFalse(renderer.snapshot().workerClosed)
            assertEquals(0L, renderer.snapshot().captures)
            release.countDown()
            renderer.awaitClosed()
            EventQueue.invokeAndWait { Snapshot.sendApplyNotifications() }
            assertEquals(0, changes.get())
            assertTrue(renderer.snapshot().workerClosed)
        } finally {
            release.countDown(); observer.stop(); renderer.close(); renderer.awaitClosed()
        }
    }

    @Test(timeout = 300_000)
    fun initializationFailureRemainsVisibleToFramesAndCloseWaiters() {
        val cause = IllegalStateException("controlled bridge initialization failure")
        val renderer = DesktopAtlasTextRenderer(initializeCapture = { throw cause })
        try {
            assertSame(cause, assertFailsWith<IllegalStateException> { renderer.awaitIdle() }.cause)
            assertSame(cause, assertFailsWith<IllegalStateException> { frame(renderer) }.cause)
        } finally {
            renderer.close()
            assertSame(cause, assertFailsWith<IllegalStateException> { renderer.awaitClosed() }.cause)
        }
    }
}
