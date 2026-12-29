package me.paxton.yanamix.danmaku.ui

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import java.awt.EventQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import me.paxton.yanamix.danmaku.ui.atlas.DesktopAtlasTextRenderer

class DesktopContinuousWidthPreparationTest {
    @Test(timeout = 300_000)
    fun successiveRealTextsUseTheWorkerOwnedMeasurerAcrossEnvironments() {
        val renderer = DesktopAtlasTextRenderer(continuousWidthPreparationEnabled = true)
        try {
            for (density in listOf(1f, 2f)) for (scale in listOf(1f, 1.3f))
                for (direction in listOf(LayoutDirection.Ltr, LayoutDirection.Rtl)) for (bold in listOf(false, true)) {
                    val original = TextMeasurer(createFontFamilyResolver(), Density(density, scale), direction)
                    for (text in listOf("连续真实文本 שלום 🙂", "下一条 actual 严並", "连续真实文本 שלום 🙂")) {
                        val request = DanmakuInitialWidthInput(text, bold, density, scale, direction)
                        val expected = measureSingleLine(original, text, DanmakuHostState.BASE_FONT_SIZE, null, bold).size.width.toFloat()
                        var actual: Float? = null
                        renderer.prepareInitialWidth(request, { true }) { actual = it }
                        renderer.awaitIdle()
                        EventQueue.invokeAndWait { }
                        assertEquals(expected, actual, "$request")
                    }
                }
        } finally { renderer.close(); renderer.awaitClosed() }
    }

    @Test(timeout = 300_000)
    fun staleOrClosedCompletionAlwaysReleasesTheUiRequestSlot() {
        for (close in listOf(false, true)) {
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            val finished = AtomicInteger()
            val renderer = DesktopAtlasTextRenderer(measureInitialWidth = {
                entered.countDown(); release.await(); error("stale width error")
            })
            try {
                renderer.prepareInitialWidth(DanmakuInitialWidthInput("真实文本", false, 1f, 1f, LayoutDirection.Ltr),
                    isCurrent = { false }, onFinished = { assertTrue(EventQueue.isDispatchThread()); finished.incrementAndGet() },
                    publish = { error("Obsolete result must not publish") })
                entered.await()
                if (close) renderer.close()
                release.countDown()
                if (close) renderer.awaitClosed() else renderer.awaitIdle()
                EventQueue.invokeAndWait { }
                assertEquals(1, finished.get())
            } finally { release.countDown(); renderer.close(); renderer.awaitClosed() }
        }
    }

    @Test
    fun continuousModeDefaultsOnAndRejectsInvalidOverrides() {
        assertTrue(resolveContinuousWidthPreparation(null))
        assertTrue(resolveContinuousWidthPreparation(" TRUE "))
        assertFalse(resolveContinuousWidthPreparation("false"))
        assertFailsWith<IllegalArgumentException> { resolveContinuousWidthPreparation("first") }
    }
}
