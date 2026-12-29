package me.paxton.yanamix.ui.foundation.image

import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.graphics.Color
import coil3.asImage
import com.materialkolor.quantize.QuantizerCelebi
import com.materialkolor.score.Score
import kotlinx.coroutines.runBlocking
import me.paxton.yanamix.ui.foundation.theme.CoverColorExtractor
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorSpace
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo
import org.junit.Test
import java.awt.image.BufferedImage
import java.lang.management.ManagementFactory
import java.util.Random
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class AnalysisImageTest {
    @Test
    fun unreadableBitmapStillPropagatesTheConversionFailure() {
        Bitmap().use { bitmap ->
            check(bitmap.setImageInfo(ImageInfo(1024, 768, ColorType.BGRA_8888,
                ColorAlphaType.PREMUL, ColorSpace.sRGB)))
            // Dimensions exist, but pixel storage does not: native readPixels returns null.
            assertFailsWith<NullPointerException> { legacy(bitmap, 112) }
            assertFailsWith<NullPointerException> { bitmap.toAnalysisImage(112) }
        }
    }

    @Test
    fun productionSamplersRetainSeedAndAverageColor() = runBlocking {
        fixture(1024, 768, ColorAlphaType.PREMUL, ColorSpace.displayP3).use { bitmap ->
            val cover = legacy(bitmap, 112)
            val pixels = cover.getRGB(0, 0, cover.width, cover.height, null, 0, cover.width)
            val seed = Color(Score.score(QuantizerCelebi.quantize(pixels, 16)).first())
            assertEquals(seed, CoverColorExtractor.extract(bitmap.asImage()))

            val background = legacy(bitmap, 256)
            val backgroundPixels = background.getRGB(0, 0, background.width, background.height,
                null, 0, background.width)
            val count = backgroundPixels.size.toFloat()
            val average = Color(
                backgroundPixels.sumOf { (it shr 16 and 255).toLong() } / count / 255f,
                backgroundPixels.sumOf { (it shr 8 and 255).toLong() } / count / 255f,
                backgroundPixels.sumOf { (it and 255).toLong() } / count / 255f,
            )
            assertEquals(average, FrostedBackdropSampler.averageColor(bitmap.asImage()))
        }
    }

    @Test
    fun sampledPixelsMatchExistingJava2dIncludingAlphaAndScaleBoundaries() {
        val dimensions = listOf(31 to 17, 112 to 112, 113 to 117, 257 to 256,
            256 to 257, 960 to 540, 1024 to 768, 1024 to 1, 1 to 1024, 4031 to 2257)
        for ((width, height) in dimensions) {
            for (alpha in listOf(ColorAlphaType.OPAQUE, ColorAlphaType.PREMUL, ColorAlphaType.UNPREMUL)) {
                fixture(width, height, alpha, ColorSpace.sRGB).use { bitmap ->
                    for (bound in listOf(112, 256)) assertSamePixels(bitmap, bound)
                }
            }
        }
    }

    @Test
    fun colorSpaceConversionAndNarrowImagesMatchExistingSampling() {
        for (space in listOf(ColorSpace.sRGBLinear, ColorSpace.displayP3)) {
            for ((width, height) in listOf(513 to 129, 2 to 2049, 2049 to 2)) {
                fixture(width, height, ColorAlphaType.PREMUL, space).use { bitmap ->
                    for (bound in listOf(112, 256)) assertSamePixels(bitmap, bound)
                }
            }
        }
    }

    @Test
    fun analysisDoesNotAllocateEvenOneFullResolutionPixelArray() {
        val allocations = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
        assertTrue(allocations.isThreadAllocatedMemorySupported)
        allocations.isThreadAllocatedMemoryEnabled = true
        fixture(4096, 2048, ColorAlphaType.PREMUL, ColorSpace.sRGB).use { bitmap ->
            // Initialize conversion classes outside the measured call.
            bitmap.toAnalysisImage(112)
            for (bound in listOf(112, 256)) {
                val before = allocations.getThreadAllocatedBytes(Thread.currentThread().id)
                val result = bitmap.toAnalysisImage(bound)
                val allocated = allocations.getThreadAllocatedBytes(Thread.currentThread().id) - before
                val fullPixelArrayBytes = bitmap.width.toLong() * bitmap.height * Int.SIZE_BYTES
                assertTrue(allocated < fullPixelArrayBytes,
                    "Analysis allocated $allocated bytes; one full-resolution pixel array is $fullPixelArrayBytes")
                assertEquals(bound, result.width)
            }
        }
    }

    private fun assertSamePixels(bitmap: Bitmap, bound: Int) {
        val expected = legacy(bitmap, bound)
        val actual = bitmap.toAnalysisImage(bound)
        assertEquals(expected.width, actual.width)
        assertEquals(expected.height, actual.height)
        for (y in 0 until actual.height) for (x in 0 until actual.width) {
            assertEquals(expected.getRGB(x, y), actual.getRGB(x, y),
                "${bitmap.width}x${bitmap.height}, bound=$bound alpha=${bitmap.alphaType} at ($x,$y)")
        }
    }

    private fun legacy(bitmap: Bitmap, bound: Int): BufferedImage {
        val source = bitmap.asComposeImageBitmap().toAwtImage()
        val longest = maxOf(source.width, source.height)
        if (longest <= bound) return source
        val ratio = bound.toFloat() / longest
        val width = (source.width * ratio).toInt().coerceAtLeast(1)
        val height = (source.height * ratio).toInt().coerceAtLeast(1)
        val scaled = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        val graphics = scaled.createGraphics()
        try { graphics.drawImage(source, 0, 0, width, height, null) }
        finally { graphics.dispose() }
        return scaled
    }

    private fun fixture(width: Int, height: Int, alpha: ColorAlphaType, space: ColorSpace): Bitmap {
        val bytes = ByteArray(width * height * 4).also { Random(613).nextBytes(it) }
        for (offset in bytes.indices step 4) {
            if (alpha == ColorAlphaType.OPAQUE) bytes[offset + 3] = 255.toByte()
            if (alpha == ColorAlphaType.PREMUL) {
                val a = bytes[offset + 3].toInt() and 255
                for (channel in 0..2) bytes[offset + channel] =
                    (((bytes[offset + channel].toInt() and 255) * a + 127) / 255).toByte()
            }
        }
        return Bitmap().apply {
            check(installPixels(ImageInfo(width, height, ColorType.BGRA_8888, alpha, space), bytes, width * 4))
            setImmutable()
        }
    }
}
