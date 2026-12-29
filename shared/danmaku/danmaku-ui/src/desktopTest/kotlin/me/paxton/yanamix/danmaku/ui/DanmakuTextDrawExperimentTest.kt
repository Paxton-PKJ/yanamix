package me.paxton.yanamix.danmaku.ui

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import me.paxton.yanamix.danmaku.api.Danmaku
import me.paxton.yanamix.danmaku.api.DanmakuLocation
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DanmakuTextDrawExperimentTest {
    private data class Result(val pixels: IntArray, val stats: DanmakuTextDrawSnapshot?, val probe: RollingDrawProbe, val visible: Int)
    private val background = Color(0xFF20242A)

    @Test
    fun skipPreservesRealLayoutsAndGeometryButRemovesEveryRegularGlyphPass() {
        val original = render(null, notice = false)
        val on = render(DanmakuTextDrawExperiment(true), notice = false)
        val skip = render(DanmakuTextDrawExperiment(false), notice = false)
        assertContentEquals(original.pixels, on.pixels)
        assertTrue(on.pixels.any { it != 0xFF20242A.toInt() })
        assertTrue(skip.pixels.all { it == 0xFF20242A.toInt() }, "Skip must remove actual glyph pixels, including outlines")
        val a = checkNotNull(on.stats); val b = checkNotNull(skip.stats)
        assertEquals(3, on.visible); assertEquals(on.visible, skip.visible)
        assertEquals(3L, a.regularRuns); assertEquals(a.regularRuns, b.regularRuns)
        assertTrue(a.widthMeasures > 0); assertEquals(a.widthMeasures, b.widthMeasures)
        assertEquals(6L, a.layoutMisses); assertEquals(a.layoutMisses, b.layoutMisses)
        assertEquals(a.fillLayouts, b.fillLayouts); assertEquals(a.outlineLayouts, b.outlineLayouts)
        assertEquals(3L, a.emittedFill); assertEquals(3L, a.emittedOutline)
        assertEquals(0L, b.emittedFill + b.emittedOutline)
        assertEquals(3L, b.skippedFill); assertEquals(3L, b.skippedOutline)
        assertTrue(on.probe.captured); assertFalse(skip.probe.captured, "A skipped glyph is not an actually drawn representative")
    }

    @Test
    fun noticeKeepsItsBackgroundAndBothPaintLayoutsWhenGlyphsAreSkipped() {
        val original = render(null, notice = true)
        val on = render(DanmakuTextDrawExperiment(true), notice = true)
        val skip = render(DanmakuTextDrawExperiment(false), notice = true)
        assertContentEquals(original.pixels, on.pixels)
        assertTrue(skip.pixels.any { it != 0xFF20242A.toInt() }, "Notice background must remain")
        assertTrue(on.pixels.indices.any { on.pixels[it] != skip.pixels[it] })
        val a = checkNotNull(on.stats); val b = checkNotNull(skip.stats)
        assertEquals(1L, a.noticeRuns); assertEquals(1L, b.noticeRuns)
        assertEquals(1L, a.noticeBackgrounds); assertEquals(1L, b.noticeBackgrounds)
        assertEquals(2L, a.layoutMisses); assertEquals(a.layoutMisses, b.layoutMisses)
        assertEquals(1L, b.fillLayouts); assertEquals(1L, b.outlineLayouts)
        assertEquals(0L, b.emittedFill + b.emittedOutline)
        assertEquals(1L, b.skippedFill); assertEquals(1L, b.skippedOutline)
    }

    private fun render(experiment: DanmakuTextDrawExperiment?, notice: Boolean): Result {
        val measurer = TextMeasurer(createFontFamilyResolver(), Density(1f), LayoutDirection.Ltr)
        val state = DanmakuHostState()
        state.updateConfig(state.config.copy(strokeWidth = 2f))
        state.setHostSize(1280f, 1080f, 1f)
        state.setWidthMeasurer { text ->
            experiment?.widthMeasured()
            measurer.measure(text).size.width.toFloat()
        }
        val corpus = if (notice) emptyList() else DanmakuLocation.entries.mapIndexed { index, location ->
            Danmaku(id = "controlled-$index", providerId = "controlled", playTimeMs = 0,
                color = 0xFFFFFF, text = "字形 Test $index", location = location)
        }
        state.repopulate(corpus, 0)
        if (notice) state.showNotice("NOTICE 字形")
        state.setPaused(false); state.tick(1_000_000_000); state.tick(3_000_000_000)
        val cache = DanmakuRenderCache(onLayoutMiss = { experiment?.layoutMissed() })
        val image = ImageBitmap(1280, 1080)
        val probe = RollingDrawProbe()
        CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(image), Size(1280f, 1080f)) {
            drawRect(background)
            drawDanmaku(state, measurer, cache, FontFamily.Default, false, 1f, 1f, probe, experiment)
            drawNotice(state, measurer, cache, FontFamily.Default, false, 1f, experiment)
        }
        val pixels = IntArray(image.width * image.height).also { image.readPixels(it) }
        return Result(pixels, experiment?.snapshot(), probe, state.visibleDanmaku.size)
    }
}
