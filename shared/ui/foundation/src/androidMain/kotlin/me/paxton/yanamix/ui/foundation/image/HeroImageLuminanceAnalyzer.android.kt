package me.paxton.yanamix.ui.foundation.image

import android.graphics.Bitmap
import coil3.BitmapImage
import coil3.Image
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Android Hero 图片亮度分析 actual：从 Android Bitmap 读取顶部像素计算平均亮度。
 *
 * 采样顶部区域（默认顶部 25%），计算每个像素的相对亮度（ITU-R BT.709 标准：
 * `0.2126*R + 0.7152*G + 0.0722*B`），返回平均值。
 *
 * 为提高性能，先缩放到最长边 256px 再采样。
 */
actual object HeroImageLuminanceAnalyzer {

    private const val MaxSampleDimension = 256

    actual suspend fun analyzeTopRegion(image: Image, topFraction: Float): Float? =
        withContext(Dispatchers.Default) {
            val bitmap = (image as? BitmapImage)?.bitmap ?: return@withContext null
            val scaled = downscale(bitmap)

            val topHeight = (scaled.height * topFraction.coerceIn(0f, 1f)).toInt().coerceAtLeast(1)
            val width = scaled.width
            val pixels = IntArray(width * topHeight)
            scaled.getPixels(pixels, 0, width, 0, 0, width, topHeight)

            if (pixels.isEmpty()) return@withContext null

            var totalLuminance = 0.0
            for (pixel in pixels) {
                val r = (pixel shr 16 and 0xFF) / 255.0
                val g = (pixel shr 8 and 0xFF) / 255.0
                val b = (pixel and 0xFF) / 255.0
                // ITU-R BT.709 relative luminance
                totalLuminance += 0.2126 * r + 0.7152 * g + 0.0722 * b
            }

            (totalLuminance / pixels.size).toFloat()
        }

    private fun downscale(source: Bitmap): Bitmap {
        val longest = maxOf(source.width, source.height)
        if (longest <= MaxSampleDimension) return source
        val ratio = MaxSampleDimension.toFloat() / longest
        val width = (source.width * ratio).toInt().coerceAtLeast(1)
        val height = (source.height * ratio).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(source, width, height, true)
    }
}
