package me.paxton.yanamix.danmaku.ui.atlas

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.IntBuffer
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorSpace
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface
import org.jetbrains.skia.TextBlob
import kotlin.math.ceil
import kotlin.math.floor

internal data class RasterGlyph(
    val width: Int,
    val height: Int,
    val bearingX: Int,
    val bearingY: Int,
    val bytes: ByteArray,
    val colored: Boolean,
)

/** Single-worker CPU storage. Capacity grows from native glyph bounds, with no glyph-size cutoff. */
internal class GlyphRasterWorkspace : AutoCloseable {
    private var surface: Surface? = null
    private var bitmap: Bitmap? = null
    private var bytes = ByteArray(0)
    private var words: IntBuffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer()
    private var width = 0
    private var height = 0
    private val owner = Thread.currentThread()
    var allocations = 0L; private set
    var reads = 0L; private set
    var boundsQueries = 0L; private set
    var blobBuilds = 0L; private set
    var paintClones = 0L; private set
    var closed = false; private set

    private fun ensureCapacity(requiredWidth: Int, requiredHeight: Int) {
        check(!closed && Thread.currentThread() === owner)
        if (requiredWidth <= width && requiredHeight <= height) return
        val nextWidth = maxOf(width, requiredWidth)
        val nextHeight = maxOf(height, requiredHeight)
        // JVM byte arrays and Skia rowBytes use signed Int; reject an unrepresentable allocation explicitly.
        val count = Math.multiplyExact(Math.multiplyExact(nextWidth, nextHeight), 4)
        val info = ImageInfo(nextWidth, nextHeight, ColorType.BGRA_8888, ColorAlphaType.PREMUL, ColorSpace.sRGB)
        val nextSurface = checkNotNull(Surface.makeRaster(info)) { "Cannot allocate glyph raster $nextWidth x $nextHeight" }
        val nextBitmap = Bitmap()
        try {
            check(nextBitmap.allocPixels(info)) { "Cannot allocate glyph readback bitmap" }
            val nextBytes = ByteArray(count)
            bitmap?.close()
            surface?.close()
            surface = nextSurface
            bitmap = nextBitmap
            width = nextWidth
            height = nextHeight
            bytes = nextBytes
            words = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer()
            allocations++
        } catch (failure: Throwable) {
            nextBitmap.close()
            nextSurface.close()
            throw failure
        }
    }

    /** Keep one-glyph native query granularity; the result is shared by its four phases. */
    fun measureBounds(glyph: CapturedGlyph): Rect {
        check(!closed && Thread.currentThread() === owner)
        boundsQueries++
        return glyph.font.getBounds(shortArrayOf(glyph.glyph), glyph.paint).single()
    }

    fun rasterize(glyph: CapturedGlyph, scaleX: Float, scaleY: Float, phase: Int): RasterGlyph {
        check(!closed && Thread.currentThread() === owner)
        return rasterize(glyph, scaleX, scaleY, phase, measureBounds(glyph))
    }

    /** Phase changes only the canvas transform, not the glyph, font, or opaque paint. */
    fun forEachPhase(glyph: CapturedGlyph, scaleX: Float, scaleY: Float, consume: (Int, RasterGlyph) -> Unit) {
        val bounds = measureBounds(glyph)
        withNativeGlyph(glyph) { blob, opaque ->
            for (phase in 0..3) consume(phase, rasterize(glyph, scaleX, scaleY, phase, bounds, blob, opaque))
        }
    }

    private inline fun <T> withNativeGlyph(glyph: CapturedGlyph, action: (TextBlob, Paint) -> T): T {
        check(!closed && Thread.currentThread() === owner)
        return oneGlyphBlob(glyph.font, glyph.glyph).also { blobBuilds++ }.use { blob ->
            glyph.paint.makeClone().also { paintClones++ }.use { opaque ->
                opaque.setAlphaf(1f)
                action(blob, opaque)
            }
        }
    }

    fun rasterize(glyph: CapturedGlyph, scaleX: Float, scaleY: Float, phase: Int, bounds: Rect): RasterGlyph =
        withNativeGlyph(glyph) { blob, opaque -> rasterize(glyph, scaleX, scaleY, phase, bounds, blob, opaque) }

    private fun rasterize(glyph: CapturedGlyph, scaleX: Float, scaleY: Float, phase: Int, bounds: Rect,
        blob: TextBlob, opaque: Paint): RasterGlyph {
        check(listOf(bounds.left, bounds.top, bounds.right, bounds.bottom, scaleX, scaleY).all { it.isFinite() })
        // Two device pixels cover mask edge rounding plus the transparent border retained by the atlas.
        // A boundary observation below grows the raster rather than clipping unusual native glyph ink.
        var originX = ceil(-bounds.left * scaleX).toInt() + 2
        var originY = ceil(-bounds.top * scaleY).toInt() + 2
        var requiredWidth = maxOf(4, ceil(bounds.right * scaleX + originX).toInt() + 3)
        var requiredHeight = maxOf(4, ceil(bounds.bottom * scaleY + originY).toInt() + 3)
        while (true) {
            ensureCapacity(requiredWidth, requiredHeight)
            val target = checkNotNull(surface)
            val canvas = target.canvas
            canvas.clear(0)
            canvas.save()
            val matrix = try {
                canvas.resetMatrix()
                canvas.scale(scaleX, scaleY)
                canvas.translate((originX + phase / 4f) / scaleX, (originY + .375f) / scaleY)
                val actual = canvasMatrix(canvas)
                canvas.drawTextBlob(blob, 0f, 0f, opaque)
                actual
            } finally { canvas.restore() }
            val buffer = checkNotNull(bitmap)
            check(target.readPixels(buffer, 0, 0)) { "Native glyph raster readback failed" }
            check(readPixels.invoke(buffer, bytes, target.imageInfo, width * 4, 0, 0) == true) { "Native glyph byte readback failed" }
            reads++
            var left = width
            var top = height
            var right = -1
            var bottom = -1
            for (y in 0 until height) for (x in 0 until width) {
                val pixel = words.get(y * width + x)
                if (pixel ushr 24 != 0) {
                    left = minOf(left, x); top = minOf(top, y)
                    right = maxOf(right, x); bottom = maxOf(bottom, y)
                } else check(pixel == 0) { "Premultiplied glyph raster has nonzero transparent RGB" }
            }
            if (right < 0) return RasterGlyph(0, 0, 0, 0, ByteArray(0), glyph.colored)
            if (left == 0 || top == 0 || right == width - 1 || bottom == height - 1) {
                // Grow this glyph's requested extent, preserving integral origin/phase shifts.
                // Retained workspace capacity must not amplify the same bounds miss on every phase.
                originX = Math.addExact(originX, requiredWidth)
                originY = Math.addExact(originY, requiredHeight)
                requiredWidth = Math.multiplyExact(requiredWidth, 3)
                requiredHeight = Math.multiplyExact(requiredHeight, 3)
                continue
            }
            left--; top--; right++; bottom++
            val cropWidth = right - left + 1
            val cropHeight = bottom - top + 1
            val channels = if (glyph.colored) 4 else 1
            val crop = ByteArray(Math.multiplyExact(Math.multiplyExact(cropWidth, cropHeight), channels))
            for (y in 0 until cropHeight) for (x in 0 until cropWidth) {
                val pixel = words.get((top + y) * width + left + x)
                val offset = (y * cropWidth + x) * channels
                if (glyph.colored) {
                    crop[offset] = (pixel ushr 16).toByte()
                    crop[offset + 1] = (pixel ushr 8).toByte()
                    crop[offset + 2] = pixel.toByte()
                    crop[offset + 3] = (pixel ushr 24).toByte()
                } else crop[offset] = (pixel ushr 24).toByte()
            }
            val roundedX = matrix[2] + if (glyph.subpixel) .125f else .5f
            val roundedY = matrix[5] + .5f
            return RasterGlyph(cropWidth, cropHeight, left - floor(roundedX).toInt(), top - floor(roundedY).toInt(), crop, glyph.colored)
        }
    }

    override fun close() {
        check(Thread.currentThread() === owner)
        if (closed) return
        closed = true
        bitmap?.close(); bitmap = null
        surface?.close(); surface = null
        bytes = ByteArray(0)
        words = ByteBuffer.wrap(bytes).asIntBuffer()
    }

    companion object {
        private val readPixels = Bitmap::class.java.getMethod("readPixels\$skiko", ByteArray::class.java, ImageInfo::class.java,
            Integer.TYPE, Integer.TYPE, Integer.TYPE)
    }
}
