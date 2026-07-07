package me.paxton.yanamix.ui.foundation.theme

import androidx.compose.ui.graphics.Color
import coil3.Image

/**
 * 封面取色器：从已加载的 [Image]（Coil 3 的产物，承载一张已解码位图）提取一个主导种子色，
 * 供场景动态主题（ADR-0031 §4.2 / §4.3）经 [resolveColorScheme] 生成子树
 * [androidx.compose.material3.ColorScheme]。
 *
 * - 输入是 Coil 已加载并缓存到内存的 [Image]，与 `AsyncMediaImage` 内存命中判定同源，
 *   不重复发起网络/磁盘请求。
 * - 返回 `null` 表示取色失败（位图为空、无可提取主色等）。调用方按 ADR-0031 §4.3「单页取色失败保留
 *   上一次成功种子色、不回退全局主题」处理——这是用户显式开启动态主题后的自然行为，非隐藏兜底。
 *
 * 平台实现：
 * - Android：`androidx.palette` 从 `BitmapImage.bitmap`（`android.graphics.Bitmap`）提取 vibrant / dominant 主导色。
 * - Desktop：material-color-utilities 的 `QuantizerCelebi` + `Score` 在 JVM 侧自实现；
 *   `BitmapImage.bitmap`（`org.jetbrains.skia.Bitmap`）经 `asImageBitmap().toAwtImage()` 转 AWT `BufferedImage` 取像素。
 *
 * 以 `expect object` 提供，无 DI：取色是无状态纯计算，UI 层直接调用即可，不进入 `PlatformServices` 契约。
 *
 * > 偏离说明：ADR-0031 §4.2 草拟签名为 `extract(imageBitmap: ImageBitmap)`，落地时改为直接接收 `coil3.Image`，
 * > 复用 Coil 加载结果（`BitmapImage` 各平台 actual 直接拿到平台位图），省去 `ImageBitmap` 中间转换。
 * > 能力 / 契约语义不变，仅收窄输入；见 ADR-0031 v1.3 Revision History。
 */
expect object CoverColorExtractor {

    /**
     * 从 [image] 提取主导色。CPU 密集，内部切到 [kotlinx.coroutines.Dispatchers.Default]，
     * 调用方可从任意调度器调用。返回 `null` 表示无可提取主色。
     */
    suspend fun extract(image: Image): Color?
}
