package me.paxton.yanamix.danmaku.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.DrawStyle
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import java.awt.EventQueue
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicReference
import java.util.function.Consumer
import javax.swing.JFrame
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import me.paxton.yanamix.danmaku.ui.atlas.GlyphAtlas
import me.paxton.yanamix.danmaku.ui.atlas.GlyphRasterWorkspace
import me.paxton.yanamix.danmaku.ui.atlas.ParagraphCapture
import me.paxton.yanamix.danmaku.ui.atlas.canvasMatrix
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Surface
import org.jetbrains.skiko.SkiaLayer
import org.jetbrains.skiko.SkikoRenderDelegate

class DesktopAtlasGpuTest {
    private class Session : AutoCloseable {
        private data class Request(val action: (Surface) -> Any?, val result: CompletableFuture<Any?>)
        private val pending = AtomicReference<Request?>()
        private lateinit var window: JFrame
        private lateinit var layer: SkiaLayer
        private val agent = Class.forName("AtlasGpuTestAgent")
        init {
            EventQueue.invokeAndWait {
                layer = SkiaLayer()
                layer.renderDelegate = object : SkikoRenderDelegate {
                    override fun onRender(canvas: org.jetbrains.skia.Canvas, width: Int, height: Int, nanoTime: Long) { canvas.clear(0xFF20242A.toInt()) }
                }
                agent.getMethod("install", Any::class.java, Consumer::class.java).invoke(null, layer, Consumer<Any> { value ->
                    val request = pending.getAndSet(null) ?: return@Consumer
                    try {
                        assertEquals("DIRECT3D", layer.renderApi.toString())
                        val canvas = value as org.jetbrains.skia.Canvas
                        val surface = org.jetbrains.skia.Canvas::class.java.getMethod("get_owner\$skiko").invoke(canvas) as Surface
                        request.result.complete(request.action(surface))
                    } catch (failure: Throwable) { request.result.completeExceptionally(failure) }
                })
                window = JFrame("Yanamix atlas controlled GPU test")
                window.defaultCloseOperation = JFrame.DISPOSE_ON_CLOSE
                window.setSize(1280, 800)
                layer.attachTo(window.contentPane as javax.swing.JComponent)
                window.isVisible = true
            }
        }
        @Suppress("UNCHECKED_CAST")
        fun <T> run(action: (Surface) -> T): T {
            val result = CompletableFuture<Any?>()
            check(pending.compareAndSet(null, Request(action, result)))
            EventQueue.invokeAndWait { layer.needRedraw() }
            return result.get() as T
        }
        override fun close() {
            EventQueue.invokeAndWait {
                agent.getMethod("uninstall", Any::class.java).invoke(null, layer)
                layer.dispose(); window.dispose()
            }
        }
    }

    private fun layout(text: String, color: Color, style: DrawStyle, density: Float): TextLayoutResult =
        TextMeasurer(createFontFamilyResolver(), Density(density), LayoutDirection.Ltr).measure(text,
            TextStyle(fontSize = 28.sp, fontFamily = FontFamily.SansSerif, fontWeight = if (density == 2f) FontWeight.Bold else FontWeight.Normal,
                color = color, drawStyle = style), softWrap = false, maxLines = 1,
            constraints = Constraints(maxWidth = Int.MAX_VALUE), skipCache = true)

    private fun render(parent: Surface, scale: Float, block: DrawScope.() -> Unit): IntArray {
        val info = parent.imageInfo.withWidthHeight(1280, 256).withColorAlphaType(ColorAlphaType.PREMUL)
        return checkNotNull(parent.makeSurface(info)).use { surface ->
            CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, surface.canvas.asComposeCanvas(), Size(1280f, 256f)) {
                drawRect(Color(0xFF20242A))
                scale(scale, scale, Offset.Zero) { block() }
            }
            Bitmap().use { bitmap ->
                val read = info.withColorType(ColorType.BGRA_8888)
                check(bitmap.allocPixels(read))
                check(surface.readPixels(bitmap, 0, 0))
                val bytes = checkNotNull(bitmap.readPixels(read))
                IntArray(1280 * 256).also { ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer().get(it) }
            }
        }
    }

    @Test(timeout = 300_000)
    fun actualDirect3DAtlasMatchesFreshNativeGlyphs() {
        Session().use { session ->
            for (density in listOf(1f, 2f)) for (scale in listOf(.8f, 1f, 1.25f)) for (style in listOf(Fill, Stroke(2f * density))) {
                val color = Color(0xB3E7C655)
                val text = layout("弹幕 AV fi שלום 🙂", color, style, density)
                // The Skiko render callback can migrate between render threads. Test the immutable
                // prepared asset here; Host UI ownership/worker cancellation are tested separately.
                val capture = session.run { parent ->
                    render(parent, scale) { ComposeDanmakuTextRenderer.draw(this, text, color, Offset(31.375f, 31.375f), style) }
                    ParagraphCapture.capture(text)
                }
                val asset = capture.use { captured -> GlyphRasterWorkspace().use { workspace -> GlyphAtlas.build(captured, scale, scale, workspace) } }
                try {
                    fun frame(parent: Surface, x: Float) = render(parent, scale) {
                        val canvas = drawContext.canvas.nativeCanvas
                        canvas.save()
                        val matrix = try { canvas.translate(x, 31.375f); canvasMatrix(canvas) } finally { canvas.restore() }
                        canvas.save()
                        try { canvas.resetMatrix(); asset.draw(canvas, matrix) } finally { canvas.restore() }
                    }
                    for (x in listOf(31f, 31.124f, 31.375f, 31.999f)) {
                        val pair = session.run { parent ->
                            val expected = ParagraphCapture.capture(text).use { capture ->
                                assertTrue(capture.glyphs.any { it.colored })
                                render(parent, scale) { capture.drawFresh(drawContext.canvas.nativeCanvas, x, 31.375f) }
                            }
                            expected to frame(parent, x)
                        }
                        if (!pair.first.contentEquals(pair.second)) {
                            val directory = Path.of("build/atlas-gpu-pixel-fixtures", UUID.randomUUID().toString())
                            Files.createDirectories(directory)
                            fun bytes(values: IntArray) = ByteBuffer.allocate(values.size * 4).also { it.asIntBuffer().put(values) }.array()
                            Files.write(directory.resolve("expected.argb"), bytes(pair.first))
                            Files.write(directory.resolve("actual.argb"), bytes(pair.second))
                            val changed = pair.first.indices.filter { pair.first[it] != pair.second[it] }
                            val delta = listOf(24, 16, 8, 0).map { shift -> changed.maxOf { kotlin.math.abs((pair.first[it] ushr shift and 255) - (pair.second[it] ushr shift and 255)) } }
                            val condition = "density=$density scale=$scale style=$style x=$x changed=${changed.size} maxARGB=$delta"
                            Files.writeString(directory.resolve("case.txt"), "$condition\nwidth=1280\nheight=256\n")
                            error("GPU pixel mismatch: $condition evidence=$directory")
                        }
                    }
                } finally { asset.close() }
            }
        }
    }

    @Test(timeout = 300_000)
    fun actualDirect3DCombinedOutlineAtlasMatchesFreshNativeTwoPasses() {
        Session().use { session ->
            for (density in listOf(1f, 2f)) for (scale in listOf(.8f, 1f, 1.25f)) {
                val fillColor = Color(0xB3E7C655)
                val outlineColor = Color.Black.copy(alpha = .7f)
                val stroke = Stroke(2f * density)
                val fill = layout("弹幕 AV fi שלום 🙂", fillColor, Fill, density)
                val outline = layout("弹幕 AV fi שלום 🙂", outlineColor, stroke, density)
                val captures = session.run { parent ->
                    render(parent, scale) {
                        ComposeDanmakuTextRenderer.draw(this, outline, outlineColor, Offset(31.375f, 31.375f), stroke)
                        ComposeDanmakuTextRenderer.draw(this, fill, fillColor, Offset(31.375f, 31.375f), Fill)
                    }
                    listOf(ParagraphCapture.capture(outline), ParagraphCapture.capture(fill))
                }
                val asset = try { GlyphRasterWorkspace().use { workspace -> GlyphAtlas.build(captures, scale, scale, workspace) } }
                    finally { captures.forEach { it.close() } }
                try {
                    for (x in listOf(31f, 31.124f, 31.375f, 31.999f)) {
                        val pair = session.run { parent ->
                            val expected = ParagraphCapture.capture(outline).use { under ->
                                ParagraphCapture.capture(fill).use { over ->
                                    render(parent, scale) {
                                        under.drawFresh(drawContext.canvas.nativeCanvas, x, 31.375f)
                                        over.drawFresh(drawContext.canvas.nativeCanvas, x, 31.375f)
                                    }
                                }
                            }
                            val actual = render(parent, scale) {
                                val canvas = drawContext.canvas.nativeCanvas
                                canvas.save()
                                val matrix = try { canvas.translate(x, 31.375f); canvasMatrix(canvas) } finally { canvas.restore() }
                                canvas.save()
                                try { canvas.resetMatrix(); asset.draw(canvas, matrix) } finally { canvas.restore() }
                            }
                            expected to actual
                        }
                        val changed = pair.first.indices.count { pair.first[it] != pair.second[it] }
                        assertEquals(0, changed, "Combined outline atlas density=$density scale=$scale x=$x")
                    }
                } finally { asset.close() }
            }
        }
    }

    @Test(timeout = 300_000)
    fun actualDirect3DAtlasDrawnAtANewOpacityMatchesFreshNativeTwoPasses() {
        Session().use { session ->
            val stroke = Stroke(2f)
            val base = Color(0xFFE7C655)
            fun colors(opacity: Float) = Color.Black.copy(alpha = opacity) to base.copy(alpha = opacity)
            val fill = layout("弹幕 AV fi שלום 🙂", base, Fill, 1f)
            val outline = layout("弹幕 AV fi שלום 🙂", Color.Black, stroke, 1f)
            fun nativePasses(scope: DrawScope, opacity: Float) {
                val (outlineColor, fillColor) = colors(opacity)
                ComposeDanmakuTextRenderer.draw(scope, outline, outlineColor, Offset(31.375f, 31.375f), stroke)
                ComposeDanmakuTextRenderer.draw(scope, fill, fillColor, Offset(31.375f, 31.375f), Fill)
            }
            val captures = session.run { parent ->
                render(parent, 1f) { nativePasses(this, .7f) }
                listOf(ParagraphCapture.capture(outline), ParagraphCapture.capture(fill))
            }
            val asset = try { GlyphRasterWorkspace().use { workspace -> GlyphAtlas.build(captures, 1f, 1f, workspace) } }
                finally { captures.forEach { it.close() } }
            try {
                for (opacity in listOf(.3f, .55f, 1f)) for (x in listOf(31f, 31.375f, 31.999f)) {
                    val (outlineColor, fillColor) = colors(opacity)
                    val pair = session.run { parent ->
                        // Drawing natively at the new opacity installs it on the same paragraphs; capture them for the fresh reference.
                        render(parent, 1f) { nativePasses(this, opacity) }
                        val expected = ParagraphCapture.capture(outline).use { under ->
                            ParagraphCapture.capture(fill).use { over ->
                                render(parent, 1f) {
                                    under.drawFresh(drawContext.canvas.nativeCanvas, x, 31.375f)
                                    over.drawFresh(drawContext.canvas.nativeCanvas, x, 31.375f)
                                }
                            }
                        }
                        val actual = render(parent, 1f) {
                            val canvas = drawContext.canvas.nativeCanvas
                            canvas.save()
                            val matrix = try { canvas.translate(x, 31.375f); canvasMatrix(canvas) } finally { canvas.restore() }
                            canvas.save()
                            try { canvas.resetMatrix(); asset.draw(canvas, matrix, outlineColor.toArgb(), fillColor.toArgb()) }
                            finally { canvas.restore() }
                        }
                        expected to actual
                    }
                    val changed = pair.first.indices.count { pair.first[it] != pair.second[it] }
                    assertEquals(0, changed, "Atlas captured at 0.7 drawn at opacity=$opacity x=$x")
                }
            } finally { asset.close() }
        }
    }
}
