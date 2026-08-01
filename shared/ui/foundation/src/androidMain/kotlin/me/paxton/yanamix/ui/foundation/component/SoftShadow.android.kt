package me.paxton.yanamix.ui.foundation.component

import android.graphics.Paint
import android.graphics.RectF
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb

/**
 * Android 真·高斯 drop shadow：用 [Paint.setShadowLayer]（API 1 起支持真高斯，无版本门槛、无降级）给一个
 * 圆角矩形画阴影。刻意不用 `Modifier.blur`（API 31 以下失效，会降级）。
 *
 * 关键：`setShadowLayer` 在「所绘图形」之下生成高斯阴影。为「只出投影、不含填充」，把 paint 填充色设为透明——
 * 透明填充仍会投射 shadow layer（阴影颜色由 setShadowLayer 的 shadowColor 决定），故卡片本体不被任何填充覆盖。
 *
 * radius 语义与 Desktop（Skia sigma = 模糊半径/2）对齐：Android `setShadowLayer` 的 radius 即高斯半径，直接传入。
 */
internal actual fun DrawScope.drawGaussianShadow(
    cornerRadiusPx: Float,
    blurRadiusPx: Float,
    offsetYPx: Float,
    color: Color,
) {
    if (blurRadiusPx <= 0f || color.alpha <= 0f) return
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        // 填充透明：只留 shadow layer 的投影，不覆盖卡片本体。
        this.color = android.graphics.Color.TRANSPARENT
        setShadowLayer(blurRadiusPx, 0f, offsetYPx, color.toArgb())
    }
    val rect = RectF(0f, 0f, size.width, size.height)
    drawContext.canvas.nativeCanvas.drawRoundRect(rect, cornerRadiusPx, cornerRadiusPx, paint)
}
