package me.paxton.yanamix.ui.foundation.theme

import android.graphics.Bitmap
import androidx.compose.ui.graphics.Color
import androidx.palette.graphics.Palette
import coil3.BitmapImage
import coil3.Image
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Android 封面取色 actual：用 `androidx.palette` 从封面 Bitmap 提取主导色（ADR-0031 §4.2）。
 *
 * 输入是 Coil 已解码的 [Image]；Android 侧其实现为 [BitmapImage]，`.bitmap` 即
 * `android.graphics.Bitmap`，直接送 `Palette`，无需 `ImageBitmap` 中间转换。
 *
 * 缩放到最长边 112px 再取色：palette 在小图上已足够稳定且显著省 CPU（全尺寸大图取色无精度收益，
 * 仅增加耗时）；非拦截式保护——缩小是取色前的常规降采样，不改变成功路径，对正常位图必然命中。
 *
 * 返回 `null` 表示无可提取主色；调用方按 ADR-0031 §4.3「保留上次成功种子色、不回退全局」处理。
 */
actual object CoverColorExtractor {

    private const val MaxSampleDimension = 112

    actual suspend fun extract(image: Image): Color? = withContext(Dispatchers.Default) {
        val bitmap = (image as? BitmapImage)?.bitmap ?: return@withContext null
        val scaled = downscale(bitmap)
        val palette = Palette.from(scaled).generate()
        val swatch = palette.vibrantSwatch
            ?: palette.dominantSwatch
            ?: palette.darkVibrantSwatch
            ?: palette.lightVibrantSwatch
            ?: palette.mutedSwatch
            ?: return@withContext null
        Color(swatch.rgb)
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
