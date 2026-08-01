package me.paxton.yanamix.ui.foundation.component

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * [softShadow] 的最大外溢量（≈ 默认 blur 20dp + yOffset 4dp）。滚动页应在 `verticalScroll` 之后的滚动内容
 * **底部**追加此量的 padding，使末尾 [SettingsGroup] 卡片向下外溢的阴影落在滚动内容内、不被 `verticalScroll`
 * 的 clipToBounds 裁切。仅需底部：顶部首卡上方通常已有标题 / SectionHeader 留白吸收其较小的向上外溢。
 */
val SettingsScrollShadowPadding: Dp = 24.dp

/**
 * 四向均匀、边缘羽化的柔和阴影 [Modifier]：营造「容器微微浮起、无可辨边界」的弥散悬浮观感。
 *
 * 用**平台原生的真·高斯 drop shadow** 绘制，两端效果对齐、均无降级：
 * - Desktop：Skia `ImageFilter.makeDropShadowOnly`（Compose Desktop 底层即 Skia）。
 * - Android：`Paint.setShadowLayer`（API 1 起即支持真高斯，无版本门槛，故不用 `Modifier.blur`——后者 API 31 以下失效）。
 *
 * 刻意不用 `Modifier.blur`（会导致 Android 12 以下降级）与纯多层 `drawRoundRect` 叠加
 * （无法真羽化、四角会累积成可见团块）。差异面收缩到单个绘制原语 [drawGaussianShadow]：common 统一掌控
 * 几何（矩形取节点大小）、圆角、模糊半径、偏移、颜色与 [intensity]，平台仅负责「用原生 API 画一次高斯投影」，
 * 最大限度避免平台差异化渲染。
 *
 * 画在 [drawBehind] 里，位于被修饰节点绘制内容之下、不受该节点自身 `shape` 裁剪影响；故应挂在容器
 * `Surface` 的 modifier 链上、`padding(...)` 之后，使外扩阴影落在 padding 预留的空白区（见 [SettingsGroup]）。
 *
 * @param cornerRadius 容器圆角（应与容器 `shape` 一致，如 `shapes.large` = 12dp）。
 * @param color 阴影基色（调用方读主题传入，如 `colorScheme.onSurface`；本扩展不 @Composable、不读主题以保持可测）。
 * @param blurRadius 高斯模糊半径（越大越弥散、边界越柔）。
 * @param yOffset 阴影整体向下偏移（极轻微，保留四向扩散观感）。
 * @param peakAlpha 阴影不透明度（真高斯只绘制一次，故单次 alpha 高于旧多层方案的每层值）。
 * @param intensity 外部强度乘数（0 = 无阴影，1 = 满强度）。供外观页毛玻璃预览态把阴影随容器底色一起淡出。
 */
fun Modifier.softShadow(
    cornerRadius: Dp,
    color: Color,
    blurRadius: Dp = 20.dp,
    yOffset: Dp = 4.dp,
    peakAlpha: Float = 0.18f,
    intensity: Float = 1f,
): Modifier {
    if (intensity <= 0f || peakAlpha <= 0f) return this
    val effectiveAlpha = (peakAlpha * intensity).coerceIn(0f, 1f)
    if (effectiveAlpha <= 0f) return this
    val shadowColor = color.copy(alpha = effectiveAlpha)
    return drawBehind {
        drawGaussianShadow(
            cornerRadiusPx = cornerRadius.toPx(),
            blurRadiusPx = blurRadius.toPx(),
            offsetYPx = yOffset.toPx(),
            color = shadowColor,
        )
    }
}

/**
 * 平台差异点（唯一）：用平台原生真·高斯 drop shadow API，为一个大小 = [DrawScope.size]、圆角
 * [cornerRadiusPx] 的圆角矩形画出**只有投影、不含填充**的高斯阴影，向下偏移 [offsetYPx]，模糊半径
 * [blurRadiusPx]，颜色（含 alpha）为 [color]。common 已算好全部几何与参数，平台实现不得再引入额外偏移/缩放，
 * 以保证两端渲染一致。
 */
internal expect fun DrawScope.drawGaussianShadow(
    cornerRadiusPx: Float,
    blurRadiusPx: Float,
    offsetYPx: Float,
    color: Color,
)
