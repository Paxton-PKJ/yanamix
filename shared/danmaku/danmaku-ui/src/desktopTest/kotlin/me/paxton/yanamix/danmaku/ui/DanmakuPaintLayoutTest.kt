package me.paxton.yanamix.danmaku.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** Real desktop text + raster Canvas only; no Compose window/player/profile/network. */
class DanmakuPaintLayoutTest {
    private val text = "弹幕 Test"
    private fun measurer(density: Float = 1f) = TextMeasurer(createFontFamilyResolver(), Density(density), LayoutDirection.Ltr)
    private fun style(bold: Boolean = false) = DanmakuLayoutStyle(32f.toRawBits(), null, bold)

    @Test
    fun paintVariantsOwnTheirMutableParagraphsAndRepeatedKeysReuseThem() {
        val measurer = measurer()
        val cache = DanmakuRenderCache()
        val base = style()
        val fill = cache.layoutForPaint(measurer, text, base, FontFamily.SansSerif, Color.White, Fill)
        val outline = cache.layoutForPaint(measurer, text, base, FontFamily.SansSerif, Color.Black, Stroke(2f))
        val red = cache.layoutForPaint(measurer, text, base, FontFamily.SansSerif, Color.Red, Fill)
        val alpha = cache.layoutForPaint(measurer, text, base, FontFamily.SansSerif, Color.White.copy(alpha = .5f), Fill)
        val thicker = cache.layoutForPaint(measurer, text, base, FontFamily.SansSerif, Color.Black, Stroke(3f))
        // Opacity is a draw-time input: it neither keys a new paragraph nor rebuilds an atlas asset.
        assertSame(fill, alpha, "An opacity-only change must reuse the opaque-keyed layout")
        for (other in listOf(outline, red, thicker)) {
            assertNotSame(fill.multiParagraph, other.multiParagraph, "Paint-only variants must not alias TextMeasurer's LRU paragraph")
            assertEquals(fill.size, other.size, "Paint must not alter motion geometry")
        }
        assertNotSame(outline.multiParagraph, thicker.multiParagraph)
        assertSame(fill, cache.layoutForPaint(measurer, text, base, FontFamily.SansSerif, Color.White, Fill))
        assertSame(outline, cache.layoutForPaint(measurer, text, base, FontFamily.SansSerif, Color.Black, Stroke(2f)))
    }

    @Test
    fun cachedPaintMatchesOriginalPixelsAcrossDensityBoldColorAndAlpha() {
        for (density in listOf(1f, 2f)) for (bold in listOf(false, true)) {
            val m = measurer(density)
            val base = style(bold)
            val newCache = DanmakuRenderCache()
            val legacy = legacyLayout(m, base)
            val stroke = Stroke(2f * density)
            val foreground = Color(0xFF64E9FF).copy(alpha = .65f)
            val background = Color.Black.copy(alpha = .65f)
            val expected = raster {
                drawTextPasses(legacy, legacy, background, foreground, stroke)
            }
            val outline = newCache.layoutForPaint(m, text, base, FontFamily.SansSerif, background, stroke)
            val fill = newCache.layoutForPaint(m, text, base, FontFamily.SansSerif, foreground, Fill)
            val actual = raster { drawTextPasses(outline, fill, background, foreground, stroke) }
            val expectedPixels = pixels(expected)
            assertTrue(expectedPixels.any { it != 0xFF20242A.toInt() }, "Reference must contain visible glyph pixels")
            assertContentEquals(expectedPixels, pixels(actual), "density=$density bold=$bold")
        }
    }

    @Test
    fun aLayoutMeasuredAtOneOpacityDrawsAnotherOpacityLikeAFreshLayout() {
        val m = measurer()
        val base = style()
        val cache = DanmakuRenderCache()
        val stroke = Stroke(2f)
        val outline = cache.layoutForPaint(m, text, base, FontFamily.SansSerif, Color.Black.copy(alpha = .65f), stroke)
        val fill = cache.layoutForPaint(m, text, base, FontFamily.SansSerif, Color(0xFF64E9FF).copy(alpha = .65f), Fill)
        raster { drawTextPasses(outline, fill, Color.Black.copy(alpha = .65f), Color(0xFF64E9FF).copy(alpha = .65f), stroke) }
        for (opacity in listOf(.3f, 1f, .65f)) {
            val outlineColor = Color.Black.copy(alpha = opacity)
            val fillColor = Color(0xFF64E9FF).copy(alpha = opacity)
            val legacy = legacyLayout(m, base)
            val expected = pixels(raster { drawTextPasses(legacy, legacy, outlineColor, fillColor, stroke) })
            assertSame(fill, cache.layoutForPaint(m, text, base, FontFamily.SansSerif, fillColor, Fill))
            assertSame(outline, cache.layoutForPaint(m, text, base, FontFamily.SansSerif, outlineColor, stroke))
            assertContentEquals(expected, pixels(raster { drawTextPasses(outline, fill, outlineColor, fillColor, stroke) }), "opacity=$opacity")
        }
    }

    @Test
    fun warmedPaintVariantsAvoidTheLegacyRepeatedNativeWork() {
        val m = measurer()
        val base = style()
        val legacy = legacyLayout(m, base)
        val cache = DanmakuRenderCache()
        val stroke = Stroke(2f)
        val outline = cache.layoutForPaint(m, text, base, FontFamily.SansSerif, Color.Black, stroke)
        val fill = cache.layoutForPaint(m, text, base, FontFamily.SansSerif, Color.White, Fill)
        val image = ImageBitmap(512, 160)
        val canvas = Canvas(image)
        val scope = CanvasDrawScope()
        fun paint(a: TextLayoutResult, b: TextLayoutResult) {
            scope.draw(Density(1f), LayoutDirection.Ltr, canvas, Size(512f, 160f)) {
                drawTextPasses(a, b, Color.Black, Color.White, stroke)
            }
        }
        repeat(3) { paint(legacy, legacy); paint(outline, fill) }
        // Skiko's diagnostic counter, scoped to this controlled raster fixture.
        // Count API crossings rather than asserting a machine-dependent time budget.
        val type = Class.forName("org.jetbrains.skia.impl.Stats")
        val stats = type.getField("INSTANCE").get(null)
        val getEnabled = type.getMethod("getEnabled")
        val setEnabled = type.getMethod("setEnabled", Boolean::class.javaPrimitiveType)
        val getCalls = type.getMethod("getNativeCalls")
        val wasEnabled = getEnabled.invoke(stats) as Boolean
        try {
            setEnabled.invoke(stats, true)
            fun calls(block: () -> Unit): Long {
                val before = getCalls.invoke(stats) as Long
                block()
                return (getCalls.invoke(stats) as Long) - before
            }
            val legacyCalls = calls { repeat(60) { paint(legacy, legacy) } }
            val cachedCalls = calls { repeat(60) { paint(outline, fill) } }
            println("[DanmakuPaintFixture] raster_pairs=60 legacy_native_calls=$legacyCalls cached_native_calls=$cachedCalls")
            assertTrue(cachedCalls < legacyCalls, "Steady paint must avoid the original style-toggle native work: $cachedCalls vs $legacyCalls")
        } finally {
            setEnabled.invoke(stats, wasEnabled)
        }
    }

    private fun raster(block: DrawScope.() -> Unit): ImageBitmap {
        val image = ImageBitmap(512, 160)
        CanvasDrawScope().apply {
            draw(Density(1f), LayoutDirection.Ltr, Canvas(image), Size(512f, 160f)) {
                drawRect(Color(0xFF20242A))
                block()
            }
        }
        return image
    }

    private fun DrawScope.drawTextPasses(outline: TextLayoutResult, fill: TextLayoutResult, outlineColor: Color, fillColor: Color, stroke: Stroke) {
        drawText(outline, color = outlineColor, topLeft = Offset(20.5f, 20.5f), drawStyle = stroke)
        drawText(fill, color = fillColor, topLeft = Offset(20.5f, 20.5f), drawStyle = Fill)
    }

    private fun pixels(image: ImageBitmap): IntArray = IntArray(image.width * image.height).also { image.readPixels(it) }

    // Keep the original measure inputs independent of the modified render cache.
    private fun legacyLayout(measurer: TextMeasurer, base: DanmakuLayoutStyle): TextLayoutResult = measurer.measure(
        text = text,
        style = TextStyle(fontSize = Float.fromBits(base.fontSizeBits).sp, fontFamily = FontFamily.SansSerif,
            fontWeight = if (base.bold) FontWeight.Bold else FontWeight.Normal),
        softWrap = false,
        maxLines = 1,
        constraints = Constraints(maxWidth = Int.MAX_VALUE, maxHeight = Int.MAX_VALUE),
    )
}
