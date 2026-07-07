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
 * `android.graphics.Bitmap`。
 *
 * 关键（见两次崩溃堆栈）：Coil 3 在 Android O+ 默认把图片解码为 [Bitmap.Config.HARDWARE]
 * （GPU 位图，省常驻内存）。硬件位图的像素在 GPU 缓冲区，CPU 侧既不能 `getPixels()`
 * （`IllegalStateException: unable to getPixels(), ... Config#HARDWARE`），也不能被软件
 * [android.graphics.Canvas] 绘制（`IllegalArgumentException: Software rendering doesn't
 * support hardware bitmaps`）。要在 CPU 侧读像素，唯一途径是 `Bitmap.copy(ARGB_8888, false)`
 * 把整幅位图从 GPU 缓冲区复制回软件内存（`copy` 支持从 HARDWARE 读回）。
 *
 * 因无法「边复制边降采样」（复制回软件前碰不到像素），该软件副本是原图全尺寸、瞬时分配，
 * 取色后立即 `recycle()`；降采样交给 [Palette] 内部（其默认把取色区缩到 112×112）。相比全局
 * `allowHardware(false)` 让所有图片常驻软件位图（媒体应用大图多、常驻内存显著上涨），此法把开销
 * 收窄为「取色时一次瞬时全尺寸副本」，不改全局图片解码策略、不动跨模块签名。
 *
 * 返回 `null` 表示无可提取主色或位图不可读；调用方按 ADR-0031 §4.3「保留上次成功种子色、
 * 不回退全局」处理。`copy` 失败返回 null 是其文档化的失败返回值，此处按取色失败的既定契约处理，
 * 非隐藏兜底。
 */
actual object CoverColorExtractor {

    actual suspend fun extract(image: Image): Color? = withContext(Dispatchers.Default) {
        val bitmap = (image as? BitmapImage)?.bitmap ?: return@withContext null
        // 硬件位图不可读像素/不可绘制，必须先 copy 回软件位图；非硬件位图直接用。见类文档。
        val readable = bitmap.toSoftwareForPixelAccess() ?: return@withContext null
        val palette = Palette.from(readable).generate()
        // 仅回收本函数为读像素而新建的软件副本；原始位图归 Coil 缓存管理，不能回收。
        if (readable !== bitmap) readable.recycle()
        val swatch = palette.vibrantSwatch
            ?: palette.dominantSwatch
            ?: palette.darkVibrantSwatch
            ?: palette.lightVibrantSwatch
            ?: palette.mutedSwatch
            ?: return@withContext null
        Color(swatch.rgb)
    }

    /**
     * 若位图是 CPU 不可读的 [Bitmap.Config.HARDWARE]，复制为 [Bitmap.Config.ARGB_8888] 软件位图返回；
     * 否则原样返回（已可读）。`copy` 从 HARDWARE 读回失败时返回 `null`（其文档化行为）。
     */
    private fun Bitmap.toSoftwareForPixelAccess(): Bitmap? =
        if (config == Bitmap.Config.HARDWARE) {
            copy(Bitmap.Config.ARGB_8888, false)
        } else {
            this
        }
}
