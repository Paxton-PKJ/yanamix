package me.paxton.yanamix.ui.foundation.component

import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import org.jetbrains.skia.ImageFilter
import org.jetbrains.skia.Paint
import org.jetbrains.skia.RRect
import org.jetbrains.skia.Rect

/**
 * Desktop（Skia）真·高斯 drop shadow：用 [ImageFilter.makeDropShadowOnly]（只出投影、不含填充）给一个
 * 圆角矩形生成高斯阴影。Compose Desktop 底层即 Skia，无版本门槛、无降级。
 *
 * sigma 换算：Skia 高斯 sigma ≈ 模糊半径 / 2（与 Android `setShadowLayer` 的 radius 语义对齐，保证两端观感一致）。
 */
internal actual fun DrawScope.drawGaussianShadow(
    cornerRadiusPx: Float,
    blurRadiusPx: Float,
    offsetYPx: Float,
    color: Color,
) {
    if (blurRadiusPx <= 0f || color.alpha <= 0f) return
    val sigma = blurRadiusPx / 2f
    val paint = Paint().apply {
        imageFilter = ImageFilter.makeDropShadowOnly(
            dx = 0f,
            dy = offsetYPx,
            sigmaX = sigma,
            sigmaY = sigma,
            color = color.toSkiaColor(),
        )
    }
    val rrect = RRect.makeXYWH(
        l = 0f,
        t = 0f,
        w = size.width,
        h = size.height,
        radius = cornerRadiusPx,
    )
    drawContext.canvas.nativeCanvas.drawRRect(rrect, paint)
    paint.close()
}

// Compose Color(0..1 通道) → Skia packed ARGB Int。
private fun Color.toSkiaColor(): Int {
    val a = (alpha * 255f + 0.5f).toInt().coerceIn(0, 255)
    val r = (red * 255f + 0.5f).toInt().coerceIn(0, 255)
    val g = (green * 255f + 0.5f).toInt().coerceIn(0, 255)
    val b = (blue * 255f + 0.5f).toInt().coerceIn(0, 255)
    return (a shl 24) or (r shl 16) or (g shl 8) or b
}
