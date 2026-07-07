package me.paxton.yanamix.ui.foundation.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.graphics.toAwtImage
import coil3.BitmapImage
import coil3.Image
import com.materialkolor.quantize.QuantizerCelebi
import com.materialkolor.score.Score
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.awt.image.BufferedImage

/**
 * 桌面封面取色 actual：用 material-color-utilities 的 `QuantizerCelebi` + `Score` 在 JVM 侧
 * 自实现（ADR-0031 §4.2），不引入平台专属取色库。
 *
 * 输入是 Coil 已解码的 [Image]；JVM/desktop 侧其实现为 [BitmapImage]，`.bitmap` 即
 * `org.jetbrains.skia.Bitmap`，经 [asComposeImageBitmap] 转 Compose `ImageBitmap`
 * 再 [toAwtImage] 转 AWT `BufferedImage` → `getRGB` 取像素 → 量化打分取主导色。
 *
 * 同样缩放到最长边 112px 再量化：与小图采样精度等价且显著省 CPU，不改变成功路径。
 *
 * 返回 `null` 表示无可提取主色；调用方按 ADR-0031 §4.3「保留上次成功种子色、不回退全局」处理。
 */
actual object CoverColorExtractor {

    private const val MaxSampleDimension = 112
    private const val MaxColors = 16

    actual suspend fun extract(image: Image): Color? = withContext(Dispatchers.Default) {
        val skiaBitmap = (image as? BitmapImage)?.bitmap ?: return@withContext null
        val source = skiaBitmap.asComposeImageBitmap().toAwtImage()
        val scaled = downscale(source)
        val pixels = scaled.getRGB(0, 0, scaled.width, scaled.height, null, 0, scaled.width)
        val colorToCount = QuantizerCelebi.quantize(pixels, MaxColors)
        if (colorToCount.isEmpty()) return@withContext null
        val scored = Score.score(colorToCount)
        if (scored.isEmpty()) null else Color(scored.first())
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
