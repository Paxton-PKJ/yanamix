package me.paxton.yanamix.danmaku.ui

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.text.platform.Font
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import java.awt.EventQueue
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import me.paxton.yanamix.danmaku.api.Danmaku
import me.paxton.yanamix.danmaku.api.DanmakuLocation
import me.paxton.yanamix.danmaku.ui.atlas.DesktopAtlasTextRenderer

class DesktopInitialWidthPreparationTest {
    private fun input(bold: Boolean = false, density: Float = 1f, fontScale: Float = 1f,
        direction: LayoutDirection = LayoutDirection.Ltr) =
        DanmakuInitialWidthInput("真实 FRAME שלום 🙂", bold, density, fontScale, direction)

    private fun state(owner: Any, width: (String) -> Float) = DanmakuHostState(DanmakuMotionMode.BOTH).apply {
        setWidthMeasurer(owner, width)
        setHostSize(1920f, 1080f, 1f)
        repopulate(listOf(Danmaku("first", "width-worker", 1_000L, 0xFFFFFF, input().text,
            DanmakuLocation.TOP)), 0L, enterFromRightEdge = true)
        setPaused(false)
        tick(0L)
    }

    @Test(timeout = 300_000)
    fun realWorkerResultFeedsTheActualEmittedWidth() {
        val owner = Any()
        val state = state(owner) { error("A prepared actual width must not synchronously miss") }
        val ticket = assertNotNull(state.initialWidthPreparation(owner))
        val renderer = DesktopAtlasTextRenderer()
        try {
            renderer.prepareInitialWidth(input(), { state.stillNeedsPreparedWidth(ticket) }) {
                assertTrue(EventQueue.isDispatchThread())
                state.acceptPreparedWidth(ticket, it)
            }
            renderer.awaitIdle()
            EventQueue.invokeAndWait { }
            state.tick(2_000_000_000L)
            assertEquals(1, state.visibleDanmaku.size)
            assertTrue(state.measuredWidth(state.visibleDanmaku.single()) > 0f)
        } finally { renderer.close(); renderer.awaitClosed() }
    }

    @Test(timeout = 300_000)
    fun suspendedActualMeasurementDoesNotWaitAndLateResultCannotOverwriteUiWidth() {
        val owner = Any()
        val calls = AtomicInteger()
        val state = state(owner) { calls.incrementAndGet(); 120f }
        val ticket = assertNotNull(state.initialWidthPreparation(owner))
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val publications = AtomicInteger()
        val renderer = DesktopAtlasTextRenderer(measureInitialWidth = {
            entered.countDown(); release.await(); measureIndependentInitialWidth(it)
        })
        try {
            renderer.prepareInitialWidth(input(), { state.stillNeedsPreparedWidth(ticket) }) {
                publications.incrementAndGet(); state.acceptPreparedWidth(ticket, it)
            }
            entered.await()
            state.tick(2_000_000_000L)
            assertEquals(1L, release.count, "The original emission must finish while preparation is suspended")
            assertEquals(1, calls.get())
            assertEquals(1, state.visibleDanmaku.size)
            release.countDown(); renderer.awaitIdle(); EventQueue.invokeAndWait { }
            assertEquals(0, publications.get())
            assertEquals(120f, state.measuredWidth(state.visibleDanmaku.single()))
        } finally { release.countDown(); renderer.close(); renderer.awaitClosed() }
    }

    @Test(timeout = 300_000)
    fun closedOrStaleRequestsPublishNeitherResultsNorFailures() {
        for (close in listOf(false, true)) {
            val owner = Any()
            val state = state(owner) { 120f }
            val ticket = assertNotNull(state.initialWidthPreparation(owner))
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            val renderer = DesktopAtlasTextRenderer(measureInitialWidth = {
                entered.countDown(); release.await(); error("obsolete request failure")
            })
            val publications = AtomicInteger()
            try {
                renderer.prepareInitialWidth(input(), { state.stillNeedsPreparedWidth(ticket) }) { publications.incrementAndGet() }
                entered.await()
                if (close) renderer.close() else state.seek(500L)
                assertEquals(1L, release.count)
                release.countDown()
                if (close) renderer.awaitClosed() else renderer.awaitIdle()
                EventQueue.invokeAndWait { }
                assertEquals(0, publications.get())
            } finally { release.countDown(); renderer.close(); renderer.awaitClosed() }
        }
    }

    @Test(timeout = 300_000)
    fun currentPreparationFailureUsesTheExistingRendererFailurePath() {
        val cause = IllegalStateException("current width preparation failure")
        val renderer = DesktopAtlasTextRenderer(measureInitialWidth = { throw cause })
        val checked = CountDownLatch(1)
        try {
            renderer.prepareInitialWidth(input(), { checked.countDown(); true }) { error("No success after failure") }
            checked.await()
            EventQueue.invokeAndWait { }
            assertSame(cause, assertFailsWith<IllegalStateException> { renderer.awaitIdle() }.cause)
        } finally {
            renderer.close()
            assertSame(cause, assertFailsWith<IllegalStateException> { renderer.awaitClosed() }.cause)
        }
    }

    @Test(timeout = 300_000)
    fun independentDefaultFontWidthsMatchTheOriginalAcrossDensityScaleBoldAndDirection() {
        val renderer = DesktopAtlasTextRenderer(measureInitialWidth = {
            assertTrue(Thread.currentThread().name.startsWith("yanamix-danmaku-atlas-prepare-"))
            measureIndependentInitialWidth(it)
        })
        try {
            for (density in listOf(1f, 2f)) for (fontScale in listOf(1f, 1.3f))
                for (bold in listOf(false, true)) for (direction in listOf(LayoutDirection.Ltr, LayoutDirection.Rtl)) {
                    val request = input(bold, density, fontScale, direction)
                    val original = TextMeasurer(createFontFamilyResolver(), Density(density, fontScale), direction)
                    val expected = measureSingleLine(original, request.text, DanmakuHostState.BASE_FONT_SIZE, null, bold).size.width.toFloat()
                    var actual: Float? = null
                    renderer.prepareInitialWidth(request, { true }) { actual = it }
                    renderer.awaitIdle(); EventQueue.invokeAndWait { }
                    assertEquals(expected, actual, "$request")
                }
        } finally { renderer.close(); renderer.awaitClosed() }
    }

    @Test
    fun onlyTheAuthorizedStandardDefaultFontContextCanPrepareIndependently() {
        val resolver = createFontFamilyResolver()
        assertTrue(allowsIndependentInitialWidth(null, resolver, resolver))
        assertFalse(allowsIndependentInitialWidth(null, resolver, null))
        assertFalse(allowsIndependentInitialWidth(null, resolver, createFontFamilyResolver()))
        assertFalse(allowsIndependentInitialWidth(FontFamily.SansSerif, resolver, resolver))
        val selectedFile = FontFamily(Font(File("C:/Windows/Fonts/arial.ttf")))
        assertFalse(allowsIndependentInitialWidth(selectedFile, resolver, resolver))
        assertTrue(resolveInitialWidthPreparation(null))
        assertTrue(resolveInitialWidthPreparation(" TRUE "))
        assertFalse(resolveInitialWidthPreparation("false"))
        assertFailsWith<IllegalArgumentException> { resolveInitialWidthPreparation("") }
        assertFailsWith<IllegalArgumentException> { resolveInitialWidthPreparation("baseline") }
    }
}
