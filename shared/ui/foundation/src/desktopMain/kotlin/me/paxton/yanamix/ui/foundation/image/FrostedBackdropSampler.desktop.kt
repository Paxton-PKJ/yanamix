package me.paxton.yanamix.ui.foundation.image

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.graphics.toAwtImage
import coil3.BitmapImage
import coil3.Image
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.awt.image.BufferedImage

/**
 * Desktop 毛玻璃背景图平均色采样 actual：从 Skia Bitmap 转 AWT BufferedImage 后逐像素求 sRGB 通道平均。
 *
 * 为提高性能先缩放到最长边 256px 再采样（与 [HeroImageLuminanceAnalyzer] 同缩放口径）。
 */
actual object FrostedBackdropSampler {

    private const val MaxSampleDimension = 256

    actual suspend fun averageColor(image: Image): Color? =
        withContext(Dispatchers.Default) {
            val skiaBitmap = (image as? BitmapImage)?.bitmap ?: return@withContext null
            val scaled = downscale(skiaBitmap.asComposeImageBitmap().toAwtImage())

            val width = scaled.width
            val height = scaled.height
            val pixels = IntArray(width * height)
            scaled.getRGB(0, 0, width, height, pixels, 0, width)
            if (pixels.isEmpty()) return@withContext null

            var totalR = 0L
            var totalG = 0L
            var totalB = 0L
            for (pixel in pixels) {
                totalR += (pixel shr 16 and 0xFF).toLong()
                totalG += (pixel shr 8 and 0xFF).toLong()
                totalB += (pixel and 0xFF).toLong()
            }
            val count = pixels.size.toFloat()
            Color(
                red = totalR / count / 255f,
                green = totalG / count / 255f,
                blue = totalB / count / 255f,
            )
        }

    private fun downscale(source: BufferedImage): BufferedImage {
        val longest = maxOf(source.width, source.height)
        if (longest <= MaxSampleDimension) return source
        val ratio = MaxSampleDimension.toFloat() / longest
        val width = (source.width * ratio).toInt().coerceAtLeast(1)
        val height = (source.height * ratio).toInt().coerceAtLeast(1)
        val scaled = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        val graphics = scaled.createGraphics()
        try {
            graphics.drawImage(source, 0, 0, width, height, null)
        } finally {
            graphics.dispose()
        }
        return scaled
    }
}
