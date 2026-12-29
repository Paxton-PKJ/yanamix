package me.paxton.yanamix.danmaku.ui.atlas

import androidx.compose.ui.text.TextLayoutResult
import java.lang.ref.Reference
import java.lang.reflect.Field
import java.lang.reflect.Method
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.Font
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Point
import org.jetbrains.skia.TextBlob
import org.jetbrains.skia.TextBlobBuilder
import org.jetbrains.skia.impl.Native
import org.jetbrains.skia.paragraph.Paragraph

internal data class CapturedGlyph(
    val font: Font,
    val paint: Paint,
    val glyph: Short,
    val x: Float,
    val y: Float,
    val originX: Float,
    val originY: Float,
    val colored: Boolean,
) {
    val subpixel: Boolean = font.isSubpixel
}

/** Independent native clones may move to the CPU worker; the Compose paragraph never does. */
internal class ParagraphCapture private constructor(
    val glyphs: List<CapturedGlyph>,
    private val fonts: List<Font>,
    private val paints: List<Paint>,
) : AutoCloseable {
    private var closed = false

    fun drawFresh(canvas: Canvas, x: Float, y: Float) {
        check(!closed)
        for (glyph in glyphs) {
            oneGlyphBlob(glyph.font, glyph.glyph, Point(glyph.x, glyph.y)).use {
                canvas.drawTextBlob(it, x + glyph.originX, y + glyph.originY, glyph.paint)
            }
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        paints.forEach { it.close() }
        fonts.forEach { it.close() }
    }

    companion object {
        private val nativePointer = Native::class.java.getMethod("get_ptr\$skiko")
        private val fontConstructor = Font::class.java.getConstructor(java.lang.Long.TYPE)
        private val paintConstructor = Paint::class.java.getConstructor(java.lang.Long.TYPE, java.lang.Boolean.TYPE)

        // Each new danmaku layout is captured on UI; resolve the reflective members once per runtime class.
        private val paragraphInfoListField = declaredField("paragraphInfoList")
        private val getParagraphMethod = object : ClassValue<Method>() {
            override fun computeValue(type: Class<*>) = type.getMethod("getParagraph")
        }
        private val skiaParagraphField = declaredField("paragraph")
        private val colorTableTags = setOf("COLR", "CBDT", "sbix", "SVG ")

        private fun declaredField(name: String) = object : ClassValue<Field>() {
            override fun computeValue(type: Class<*>) = type.getDeclaredField(name).apply { isAccessible = true }
        }

        fun initialize() { ParagraphRuns.ensureLoaded() }

        fun capture(layout: TextLayoutResult): ParagraphCapture {
            val multiParagraph = layout.multiParagraph
            val paragraphs = paragraphInfoListField.get(multiParagraph.javaClass).get(multiParagraph) as List<*>
            check(paragraphs.size == 1) { "Danmaku atlas requires the Host's single-line paragraph" }
            val info = checkNotNull(paragraphs.single())
            val compose = getParagraphMethod.get(info.javaClass).invoke(info)
            val paragraph = skiaParagraphField.get(compose.javaClass).get(compose) as Paragraph
            val handle = ParagraphRuns.nCapture(nativePointer.invoke(paragraph) as Long)
            check(handle != 0L)
            val fonts = ArrayList<Font>()
            val paints = ArrayList<Paint>()
            try {
                val counts = ParagraphRuns.nCounts(handle)
                check(counts[2] == 0) { "Unsupported visible paragraph painting operation" }
                repeat(counts[0]) { index ->
                    val operation = ParagraphRuns.nOp(handle, index)
                    when (operation[0].toInt()) {
                        4, 5 -> Unit // Paragraph save/restore encloses these single-line draw operations.
                        3 -> check(operation[1] == 0f && operation[2] == 0f) { "Unexpected paragraph-local translation" }
                        1 -> {
                            val pointer = ParagraphRuns.nTakePaint(handle, index)
                            check(pointer != 0L)
                            paintConstructor.newInstance(pointer, true).use {
                                check(it.hasNothingToDraw()) { "Visible paragraph rectangle requires atlas support" }
                            }
                        }
                        0 -> {
                            val pointer = ParagraphRuns.nTakePaint(handle, index)
                            check(pointer != 0L)
                            paints += paintConstructor.newInstance(pointer, true)
                        }
                        else -> error("Unexpected paragraph paint operation ${operation[0]}")
                    }
                }
                // A whitespace-only paragraph can expose visitor runs without issuing any text draw.
                // The captured paint operation stream proves that it has no visible glyph pixels.
                if (paints.isEmpty()) return ParagraphCapture(emptyList(), fonts, paints)
                check(paints.isEmpty() || paints.all { it == paints.first() }) { "Danmaku paint variants must have a single native paint" }
                val glyphs = ArrayList<CapturedGlyph>()
                repeat(counts[1]) { index ->
                    val run = ParagraphRuns.nRunInfo(handle, index)
                    val pointer = ParagraphRuns.nTakeFont(handle, index)
                    check(pointer != 0L)
                    val font = fontConstructor.newInstance(pointer)
                    fonts += font
                    val colored = checkNotNull(font.typeface).use { typeface ->
                        checkNotNull(typeface.tableTags).any { it in colorTableTags }
                    }
                    val ids = ParagraphRuns.nRunGlyphs(handle, index)
                    val positions = ParagraphRuns.nRunPositions(handle, index)
                    check(positions.size == ids.size * 2)
                    for (i in ids.indices) glyphs += CapturedGlyph(font, paints.first(), ids[i], positions[i * 2], positions[i * 2 + 1], run[1], run[2], colored)
                }
                return ParagraphCapture(glyphs, fonts, paints)
            } catch (failure: Throwable) {
                paints.forEach { it.close() }
                fonts.forEach { it.close() }
                throw failure
            } finally {
                ParagraphRuns.nClose(handle)
                Reference.reachabilityFence(paragraph)
            }
        }
    }
}

internal fun oneGlyphBlob(font: Font, glyph: Short, position: Point = Point(0f, 0f)): TextBlob =
    TextBlobBuilder().use {
        it.appendRunPos(font, shortArrayOf(glyph), arrayOf(position))
        checkNotNull(it.build())
    }

private val matrixGetter = Canvas::class.java.methods.single { it.name.startsWith("getLocalToDeviceAsMatrix33-") }
internal fun initializeParagraphCapture() {
    // Recorded fallback draws first resolved this return type much later in playback,
    // reading ui-graphics-desktop.jar on UI. Resolve it on the existing startup worker.
    // Loading only: this creates no brush and does not run its static initializer.
    Class.forName("androidx.compose.ui.graphics.Brush", false, ParagraphCapture::class.java.classLoader)
    ParagraphCapture.initialize()
}
internal fun canvasMatrix(canvas: Canvas): FloatArray = (matrixGetter.invoke(canvas) as FloatArray).also {
    check(it.size == 9 && it.all(Float::isFinite)) { "Invalid canvas transformation" }
}
