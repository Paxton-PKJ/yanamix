package me.paxton.yanamix.danmaku.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.DrawStyle
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.nativeCanvas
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
import java.util.concurrent.CountDownLatch
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import me.paxton.yanamix.danmaku.ui.atlas.CapturedGlyph
import me.paxton.yanamix.danmaku.ui.atlas.DesktopAtlasTextRenderer
import me.paxton.yanamix.danmaku.ui.atlas.GlyphAtlas
import me.paxton.yanamix.danmaku.ui.atlas.GlyphRasterWorkspace
import me.paxton.yanamix.danmaku.ui.atlas.ParagraphCapture
import me.paxton.yanamix.danmaku.ui.atlas.ParagraphRuns
import me.paxton.yanamix.danmaku.ui.atlas.checkAtlasAbiVersions
import me.paxton.yanamix.danmaku.ui.atlas.oneGlyphBlob
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface
import java.nio.ByteOrder
import kotlin.math.floor
import java.awt.EventQueue
import java.util.concurrent.atomic.AtomicInteger
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.snapshots.SnapshotStateObserver

class DesktopAtlasTextRendererTest {
    private fun layout(text: String, color: Color, style: DrawStyle, density: Float = 1f, bold: Boolean = false): TextLayoutResult =
        TextMeasurer(createFontFamilyResolver(), Density(density), LayoutDirection.Ltr).measure(
            text, TextStyle(fontSize = 28.sp, fontFamily = FontFamily.SansSerif,
                fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal, color = color, drawStyle = style),
            softWrap = false, maxLines = 1, constraints = Constraints(maxWidth = Int.MAX_VALUE), skipCache = true,
        )

    private fun raster(scale: Float = 1f, background: Color = Color(0xFF20242A), action: DrawScope.() -> Unit): ImageBitmap {
        val image = ImageBitmap(1280, 256)
        CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(image), Size(1280f, 256f)) {
            drawRect(background)
            scale(scale, scale, Offset.Zero) { action() }
        }
        return image
    }

    private fun frame(renderer: DanmakuTextRenderer, layout: TextLayoutResult, color: Color, style: DrawStyle,
        position: Offset = Offset(31.375f, 31.375f), scale: Float = 1f,
        background: Color = Color(0xFF20242A)): ImageBitmap = raster(scale, background) {
        renderer.beginFrame(this)
        try { renderer.draw(this, layout, color, position, style) } finally { renderer.endFrame() }
    }

    private fun pixels(image: ImageBitmap) = IntArray(image.width * image.height).also { image.readPixels(it) }

    private fun assertPixels(expected: ImageBitmap, actual: ImageBitmap, subject: String) {
        val a = pixels(expected)
        val b = pixels(actual)
        if (a.contentEquals(b)) return
        val directory = Path.of("build/atlas-pixel-fixtures", UUID.randomUUID().toString())
        Files.createDirectories(directory)
        fun bytes(values: IntArray) = ByteBuffer.allocate(values.size * 4).also { it.asIntBuffer().put(values) }.array()
        Files.write(directory.resolve("expected.argb"), bytes(a))
        Files.write(directory.resolve("actual.argb"), bytes(b))
        val changed = a.indices.filter { a[it] != b[it] }
        val channels = listOf(24, 16, 8, 0).map { shift -> changed.maxOf { kotlin.math.abs((a[it] ushr shift and 255) - (b[it] ushr shift and 255)) } }
        Files.writeString(directory.resolve("case.txt"), "$subject\nwidth=${expected.width}\nheight=${expected.height}\nchanged=${changed.size}\nmax_argb_delta=$channels\n")
        error("Pixel mismatch: $subject; changed=${changed.size}; maxARGB=$channels; evidence=$directory")
    }

    @Test(timeout = 300_000)
    fun explicitFactoryLoadsAtlasAndRejectsInvalidOrUnsupportedChoices() {
        val renderer = assertIs<DesktopAtlasTextRenderer>(createDesktopDanmakuTextRenderer("atlas"))
        renderer.close(); renderer.awaitClosed()
        assertEquals("atlas", parseDanmakuTextRenderer(null, true))
        assertEquals("compose", parseDanmakuTextRenderer(null, false))
        assertEquals("compose", parseDanmakuTextRenderer("compose", true))
        assertFailsWith<IllegalStateException> { parseDanmakuTextRenderer("invalid", true) }
        assertFailsWith<IllegalArgumentException> { parseDanmakuTextRenderer("atlas", false) }
        checkAtlasAbiVersions("0.150.1", "m150-1f14f1166a")
        assertFailsWith<IllegalStateException> { checkAtlasAbiVersions("0.151.0", "m150-1f14f1166a") }
        assertFailsWith<IllegalStateException> { checkAtlasAbiVersions("0.150.1", "other-skia") }
    }

    @Test(timeout = 300_000)
    fun rasterCoverageMatchesFreshNativeGlyphsAcrossPaintDensityScaleAndPhase() {
        for (subject in listOf("弹", "W", "א", "ﬁ")) for (density in listOf(1f, 2f)) for (scale in listOf(.8f, 1f, 1.25f)) for (style in listOf(Fill, Stroke(2f * density))) {
            // CPU glyph-mask and shader SrcOver use different integer color rounding. Test native
            // coverage here on transparent pixels; full RGBA/opacity is exact-checked on Direct3D.
            val color = Color.White
            val text = layout(subject, color, style, density, bold = density == 2f)
            val renderer = DesktopAtlasTextRenderer()
            try {
                renderer.awaitIdle()
                frame(renderer, text, color, style, scale = scale)
                renderer.awaitIdle()
                ParagraphCapture.capture(text).use { reference ->
                    for (x in listOf(31f, 31.124f, 31.375f, 31.999f)) {
                        val position = Offset(x, 31.375f)
                        val expected = raster(scale, Color.Transparent) { reference.drawFresh(drawContext.canvas.nativeCanvas, position.x, position.y) }
                        val actual = frame(renderer, text, color, style, position, scale, Color.Transparent)
                        assertPixels(expected, actual, "density=$density scale=$scale style=$style x=$x")
                    }
                }
                assertEquals(1L, renderer.snapshot().captures)
                assertEquals(4L, renderer.snapshot().hotPasses)
            } finally { renderer.close(); renderer.awaitClosed() }
        }
        assertContentEquals(intArrayOf(0, 0, 0, 0), ParagraphRuns.nAlive())
    }

    @Test(timeout = 300_000)
    fun colorFontRgbaReadbackPreservesActualNativePixels() {
        val color = Color(0xB3E76543)
        val text = layout("A🙂弹幕", color, Fill)
        frame(ComposeDanmakuTextRenderer, text, color, Fill)
        ParagraphCapture.capture(text).use { reference ->
            assertTrue(reference.glyphs.any { it.colored }, "Windows emoji fixture must reach a native color font")
            GlyphRasterWorkspace().use { workspace ->
                for (glyph in reference.glyphs.filter { it.colored }) for (phase in 0..3) {
                    val crop = workspace.rasterize(glyph, 1f, 1f, phase)
                    val info = ImageInfo(256, 256, ColorType.BGRA_8888, ColorAlphaType.PREMUL, org.jetbrains.skia.ColorSpace.sRGB)
                    val expected = checkNotNull(Surface.makeRaster(info)).use { surface ->
                        surface.canvas.clear(0)
                        glyph.paint.makeClone().use { opaque ->
                            opaque.setAlphaf(1f)
                            oneGlyphBlob(glyph.font, glyph.glyph).use { surface.canvas.drawTextBlob(it, 80f + phase / 4f, 80.375f, opaque) }
                        }
                        Bitmap().use { bitmap ->
                            check(bitmap.allocPixels(info)); check(surface.readPixels(bitmap, 0, 0))
                            val raw = checkNotNull(bitmap.readPixels(info))
                            IntArray(256 * 256).also { ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer().get(it) }
                        }
                    }
                    val actual = IntArray(256 * 256)
                    val left = floor(80f + phase / 4f + if (glyph.subpixel) .125f else .5f).toInt() + crop.bearingX
                    val top = floor(80.375f + .5f).toInt() + crop.bearingY
                    for (y in 0 until crop.height) for (x in 0 until crop.width) {
                        val i = (y * crop.width + x) * 4
                        actual[(top + y) * 256 + left + x] = (crop.bytes[i + 3].toInt() and 255 shl 24) or
                            (crop.bytes[i].toInt() and 255 shl 16) or (crop.bytes[i + 1].toInt() and 255 shl 8) or (crop.bytes[i + 2].toInt() and 255)
                    }
                    assertContentEquals(expected, actual, "Native RGBA crop phase=$phase")
                }
            }
        }
    }

    @Test(timeout = 300_000)
    fun whitespaceHasNoImageAndScaleChangesRetireThePriorAsset() {
        val renderer = DesktopAtlasTextRenderer()
        val spaces = layout("   ", Color.White, Fill)
        try {
            renderer.awaitIdle()
            frame(renderer, spaces, Color.White, Fill)
            renderer.awaitIdle()
            assertContentEquals(pixels(raster { }), pixels(frame(renderer, spaces, Color.White, Fill)))
            val text = layout("字体 W", Color.White, Fill)
            frame(renderer, text, Color.White, Fill)
            renderer.awaitIdle()
            frame(renderer, text, Color.White, Fill, scale = 1.25f)
            renderer.awaitIdle()
            assertEquals(3L, renderer.snapshot().captures)
            assertEquals(2L, renderer.snapshot().retired)
            assertEquals(1, renderer.snapshot().resident)
        } finally { renderer.close(); renderer.awaitClosed() }
        assertEquals(0, renderer.snapshot().resident)
        assertTrue(renderer.snapshot().workerClosed)
    }

    @Test(timeout = 300_000)
    fun outlinedDrawBakesBothLayersIntoOneAssetMatchingTwoSeparateDraws() {
        for (subject in listOf("弹幕 W", "A🙂弹幕 fi")) for (scale in listOf(.8f, 1.25f)) {
            val fillColor = Color(0xB3E7C655)
            val outlineColor = Color.Black.copy(alpha = .7f)
            val stroke = Stroke(3f)
            val fill = layout(subject, fillColor, Fill)
            val outline = layout(subject, outlineColor, stroke)
            val separate = DesktopAtlasTextRenderer()
            val combined = DesktopAtlasTextRenderer()
            fun separateFrame(position: Offset) = raster(scale) {
                separate.beginFrame(this)
                try { separate.draw(this, outline, outlineColor, position, stroke); separate.draw(this, fill, fillColor, position, Fill) }
                finally { separate.endFrame() }
            }
            fun combinedFrame(position: Offset) = raster(scale) {
                combined.beginFrame(this)
                try { combined.drawOutlined(this, outline, outlineColor, stroke, fill, fillColor, position) } finally { combined.endFrame() }
            }
            try {
                separate.awaitIdle(); combined.awaitIdle()
                // Cold frames are the complete Compose two-pass draw; both renderers then capture.
                assertPixels(separateFrame(Offset(31f, 31.375f)), combinedFrame(Offset(31f, 31.375f)), "cold subject=$subject scale=$scale")
                separate.awaitIdle(); combined.awaitIdle()
                for (x in listOf(31f, 31.124f, 31.375f, 31.999f)) {
                    val position = Offset(x, 31.375f)
                    assertPixels(separateFrame(position), combinedFrame(position), "hot subject=$subject scale=$scale x=$x")
                }
                assertEquals(1L, combined.snapshot().captures, "One entry holds both layers")
                assertEquals(4L, combined.snapshot().hotPasses, "Each hot frame submits one combined pass")
                assertEquals(8L, separate.snapshot().hotPasses)
            } finally {
                separate.close(); combined.close()
                separate.awaitClosed(); combined.awaitClosed()
            }
        }
        assertContentEquals(intArrayOf(0, 0, 0, 0), ParagraphRuns.nAlive())
    }

    @Test(timeout = 300_000)
    fun anOpacityChangeRedrawsTheHotAssetWithoutRecapturingAndMatchesAFreshBuild() {
        val stroke = Stroke(3f)
        val fill = layout("A🙂弹幕 fi", Color(0xFFE7C655), Fill)
        val outline = layout("A🙂弹幕 fi", Color.Black, stroke)
        fun colors(opacity: Float) = Color.Black.copy(alpha = opacity) to Color(0xFFE7C655).copy(alpha = opacity)
        fun frame(renderer: DesktopAtlasTextRenderer, opacity: Float, position: Offset) = raster {
            val (outlineColor, fillColor) = colors(opacity)
            renderer.beginFrame(this)
            try { renderer.drawOutlined(this, outline, outlineColor, stroke, fill, fillColor, position) } finally { renderer.endFrame() }
        }
        for (opacity in listOf(.3f, 1f)) {
            val reused = DesktopAtlasTextRenderer()
            val fresh = DesktopAtlasTextRenderer()
            try {
                reused.awaitIdle(); fresh.awaitIdle()
                frame(reused, .65f, Offset(31f, 31.375f)); reused.awaitIdle()
                frame(reused, .65f, Offset(31f, 31.375f))
                // The fresh renderer captures the paragraphs at the new opacity; the reused one keeps its asset.
                frame(fresh, opacity, Offset(31f, 31.375f)); fresh.awaitIdle()
                for (x in listOf(31f, 31.375f, 31.999f)) {
                    val position = Offset(x, 31.375f)
                    assertPixels(frame(fresh, opacity, position), frame(reused, opacity, position), "opacity=$opacity x=$x")
                }
                assertEquals(1L, reused.snapshot().captures, "Opacity must not recapture or rebuild the asset")
                assertEquals(0L, reused.snapshot().retired)
            } finally {
                reused.close(); fresh.close()
                reused.awaitClosed(); fresh.awaitClosed()
            }
        }
    }

    @Test(timeout = 300_000)
    fun changingTheOutlineUnderAFillRetiresItsCombinedAsset() {
        val renderer = DesktopAtlasTextRenderer()
        val fill = layout("弹幕", Color.White, Fill)
        val thin = layout("弹幕", Color.Black, Stroke(2f))
        val thick = layout("弹幕", Color.Black, Stroke(4f))
        fun frame(block: DrawScope.() -> Unit) = raster {
            renderer.beginFrame(this)
            try { block() } finally { renderer.endFrame() }
        }
        try {
            renderer.awaitIdle()
            frame { renderer.drawOutlined(this, thin, Color.Black, Stroke(2f), fill, Color.White, Offset(31f, 31f)) }
            renderer.awaitIdle()
            frame { renderer.drawOutlined(this, thick, Color.Black, Stroke(4f), fill, Color.White, Offset(31f, 31f)) }
            renderer.awaitIdle()
            frame { renderer.draw(this, fill, Color.White, Offset(31f, 31f), Fill) }
            renderer.awaitIdle()
            assertEquals(3L, renderer.snapshot().captures)
            assertEquals(2L, renderer.snapshot().retired)
            assertEquals(1, renderer.snapshot().resident)
        } finally { renderer.close(); renderer.awaitClosed() }
        assertEquals(0, renderer.snapshot().resident)
    }

    @Test(timeout = 300_000)
    fun atlasBuildReusesNativeGlyphBoundsAcrossRasterPhases() {
        val text = layout("FRAME 弹幕🙂 עברית fi", Color.White, Fill)
        frame(ComposeDanmakuTextRenderer, text, Color.White, Fill)
        ParagraphCapture.capture(text).use { captured ->
            val fontPaintRuns = captured.glyphs.indices.count { index ->
                index == 0 || captured.glyphs[index - 1].font !== captured.glyphs[index].font ||
                    captured.glyphs[index - 1].paint !== captured.glyphs[index].paint
            }
            assertTrue(captured.glyphs.size > fontPaintRuns,
                "The real paragraph must contain several glyphs in at least one font/paint run")
            GlyphRasterWorkspace().use { workspace ->
                GlyphAtlas.build(captured, 1f, 1f, workspace).use {
                    assertTrue(workspace.reads >= captured.glyphs.size * 4L,
                        "All four actual native raster phases must still be built")
                    assertEquals(captured.glyphs.size.toLong(), workspace.boundsQueries,
                        "One native bounds query per glyph must cover all four raster phases")
                }
            }
        }
    }

    @Test(timeout = 300_000)
    fun atlasBuildPreparesEachNativeGlyphOnceForAllRasterPhases() {
        val text = layout("FRAME 弹幕🙂 עברית fi", Color.White, Fill)
        frame(ComposeDanmakuTextRenderer, text, Color.White, Fill)
        ParagraphCapture.capture(text).use { captured ->
            GlyphRasterWorkspace().use { workspace ->
                GlyphAtlas.build(captured, 1f, 1f, workspace).use {
                    assertTrue(workspace.reads >= captured.glyphs.size * 4L,
                        "All native raster phases must still execute")
                    assertEquals(captured.glyphs.size.toLong(), workspace.blobBuilds,
                        "The same positioned glyph blob must be reused across its four phases")
                    assertEquals(captured.glyphs.size.toLong(), workspace.paintClones,
                        "The same opaque paint must be reused across its four phases")
                }
            }
        }
    }

    // The original 介 fixture depended on a particular Windows fallback font underestimating
    // its ink. Force this input through the existing measured-bounds overload instead. The H
    // crossbar must touch the right edge, so only a real native readback can trigger growth.
    private fun underreportedBounds(glyph: CapturedGlyph): Rect {
        val full = glyph.font.getBounds(shortArrayOf(glyph.glyph), glyph.paint).single()
        return Rect.makeLTRB(full.left, full.top, (full.left + full.right) / 2f, full.bottom)
    }

    @Test(timeout = 300_000)
    fun nativeBoundsExpansionReusesCapacityForAnIdenticalGlyphAndPhase() {
        val text = layout("H", Color.White, Fill)
        frame(ComposeDanmakuTextRenderer, text, Color.White, Fill)
        ParagraphCapture.capture(text).use { captured ->
            val glyph = captured.glyphs.single()
            val scale = 1440f / 1080f // Actual controlled Host canvas height / design height, density=1.
            GlyphRasterWorkspace().use { workspace ->
                val bounds = underreportedBounds(glyph)
                val first = workspace.rasterize(glyph, scale, scale, 0, bounds)
                assertTrue(workspace.allocations > 1, "Fixture must reach actual native bounds expansion")
                val allocations = workspace.allocations
                val repeated = workspace.rasterize(glyph, scale, scale, 0, bounds)
                assertEquals(allocations, workspace.allocations,
                    "Identical native glyph/scale/phase must reuse the already sufficient expanded workspace")
                assertEquals(first.width, repeated.width); assertEquals(first.height, repeated.height)
                assertEquals(first.bearingX, repeated.bearingX); assertEquals(first.bearingY, repeated.bearingY)
                assertContentEquals(first.bytes, repeated.bytes)
                for (phase in 0..3) {
                    val actual = workspace.rasterize(glyph, scale, scale, phase)
                    GlyphRasterWorkspace().use { fresh ->
                        val expected = fresh.rasterize(glyph, scale, scale, phase)
                        assertEquals(expected.width, actual.width); assertEquals(expected.height, actual.height)
                        assertEquals(expected.bearingX, actual.bearingX); assertEquals(expected.bearingY, actual.bearingY)
                        assertContentEquals(expected.bytes, actual.bytes, "Retained capacity must preserve native phase $phase")
                    }
                    assertEquals(allocations, workspace.allocations)
                }
            }
        }
    }

    @Test(timeout = 300_000)
    fun reusedGlyphBoundsPreserveExpandedNativeMaskForEveryPhase() {
        val text = layout("H", Color.White, Fill)
        frame(ComposeDanmakuTextRenderer, text, Color.White, Fill)
        ParagraphCapture.capture(text).use { captured ->
            val glyph = captured.glyphs.single()
            val scale = 1440f / 1080f
            GlyphRasterWorkspace().use { workspace ->
                val expanded = workspace.rasterize(glyph, scale, scale, 0, underreportedBounds(glyph))
                assertTrue(workspace.allocations > 1, "Fixture must reach the real native bounds mismatch")
                val expandedAllocations = workspace.allocations
                val initialBlobs = workspace.blobBuilds
                val initialPaints = workspace.paintClones
                workspace.forEachPhase(glyph, scale, scale) { phase, actual ->
                    if (phase == 0) {
                        assertContentEquals(expanded.bytes, actual.bytes)
                        assertEquals(expanded.bearingX, actual.bearingX)
                        assertEquals(expanded.bearingY, actual.bearingY)
                    }
                    assertEquals(expandedAllocations, workspace.allocations)
                    assertEquals(1L, workspace.boundsQueries, "All phases must reuse the one measured glyph bound")
                    assertEquals(initialBlobs + 1L, workspace.blobBuilds)
                    assertEquals(initialPaints + 1L, workspace.paintClones)
                    GlyphRasterWorkspace().use { scalar ->
                        val expected = scalar.rasterize(glyph, scale, scale, phase)
                        assertEquals(expected.width, actual.width); assertEquals(expected.height, actual.height)
                        assertEquals(expected.bearingX, actual.bearingX); assertEquals(expected.bearingY, actual.bearingY)
                        assertContentEquals(expected.bytes, actual.bytes, "Reused native bounds must preserve phase $phase")
                    }
                }
            }
        }
    }

    @Test(timeout = 300_000)
    fun readbackWorkspaceReusesCapacityAndSupportsGlyphsLargerThanTheOldFixture() {
        val text = layout("W🙂", Color.White, Fill, density = 8f)
        frame(ComposeDanmakuTextRenderer, text, Color.White, Fill)
        ParagraphCapture.capture(text).use { captured ->
            GlyphRasterWorkspace().use { workspace ->
                val glyph = captured.glyphs.first()
                val first = workspace.rasterize(glyph, 1f, 1f, 0)
                assertTrue(first.width > 128 || first.height > 128, "Fixture must exceed the retired 128-pixel surface")
                for (phase in 0..3) workspace.rasterize(glyph, 1f, 1f, phase)
                val allocations = workspace.allocations
                repeat(4) { for (phase in 0..3) workspace.rasterize(glyph, 1f, 1f, phase) }
                assertEquals(allocations, workspace.allocations)
            }
        }
    }

    @Test(timeout = 300_000)
    fun readyPublicationInvalidatesOnlyWhenTheHostNeedsAPausedRedraw() {
        for (paused in listOf(false, true)) {
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            val changes = AtomicInteger()
            val renderer = DesktopAtlasTextRenderer(redrawOnReady = {
                assertTrue(EventQueue.isDispatchThread(), "Read the Host pause state only on its UI dispatcher")
                paused
            }, beforeBuild = { entered.countDown(); release.await() })
            val observer = SnapshotStateObserver { it() }
            renderer.awaitIdle()
            EventQueue.invokeAndWait { Snapshot.sendApplyNotifications() }
            observer.start()
            try {
                val text = layout("ready redraw", Color.White, Fill)
                observer.observeReads(Any(), { changes.incrementAndGet() }) { frame(renderer, text, Color.White, Fill) }
                entered.await(); release.countDown(); renderer.awaitIdle()
                EventQueue.invokeAndWait { Snapshot.sendApplyNotifications() }
                assertEquals(if (paused) 1 else 0, changes.get(), "Ready publication must preserve the playing frame clock; paused=$paused")
            } finally {
                release.countDown(); observer.stop(); renderer.close(); renderer.awaitClosed()
            }
        }
    }

    @Test(timeout = 300_000)
    fun closeDoesNotWaitForBuildingWorkAndCancelsQueuedCaptures() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val renderer = DesktopAtlasTextRenderer { entered.countDown(); release.await() }
        val a = layout("A", Color.White, Fill)
        val b = layout("B", Color.White, Fill)
        try {
            renderer.awaitIdle()
            raster {
                renderer.beginFrame(this)
                try {
                    renderer.draw(this, a, Color.White, Offset(10f, 20f), Fill)
                    entered.await()
                    renderer.draw(this, b, Color.White, Offset(100f, 20f), Fill)
                } finally { renderer.endFrame() }
            }
            assertEquals(1, renderer.snapshot().queued)
            renderer.close()
            assertEquals(1L, release.count, "close returned while the real worker is deliberately blocked")
            assertFalse(renderer.snapshot().workerClosed)
            assertEquals(2L, renderer.snapshot().retired)
            assertEquals(0, renderer.snapshot().resident)
        } finally {
            release.countDown()
            renderer.close()
            renderer.awaitClosed()
        }
        assertEquals(0L, renderer.snapshot().builds)
        assertEquals(0, renderer.snapshot().queued)
        assertTrue(renderer.snapshot().workerClosed)
        assertContentEquals(intArrayOf(0, 0, 0, 0), ParagraphRuns.nAlive())
    }
}
