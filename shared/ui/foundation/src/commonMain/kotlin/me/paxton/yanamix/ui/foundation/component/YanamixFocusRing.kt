package me.paxton.yanamix.ui.foundation.component

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import me.paxton.yanamix.ui.foundation.theme.focusRingColor
import me.paxton.yanamix.ui.foundation.theme.focusRingHaloColor

/** 焦点环内层主描边宽度（WCAG 2.2 G195 / C40）。 */
val YanamixFocusRingWidth: Dp = 2.dp

/** 焦点环外层反差描边宽度（WCAG 2.2 C40 / G209）。 */
val YanamixFocusRingHaloWidth: Dp = 1.dp

/**
 * 共享双色键盘 / D-pad 焦点环修饰符（2 dp 主描边 + 1 dp 反差 halo）。
 *
 * 仅使用 Compose Multiplatform `commonMain` 绘制 API（`drawWithCache` + `onDrawWithContent`），
 * 不改变组件布局尺寸，也不引入默认 Material 涟漪。
 *
 * @param focused 为 `true` 时绘制双色焦点环；为 `false` 时直接返回原修饰符，无额外绘制开销。
 * @param shape 焦点环轮廓形状，支持任意 [Shape]（矩形、圆角矩形、圆形、自定义路径）。
 * @param inset 为 `true` 时将整套双色描边（1 dp 外 halo + 2 dp 内环）完全绘入组件边界内，
 *   适用于紧贴窗口边缘或受父级裁剪的控件；为 `false` 时 2 dp 主描边贴合内缘、1 dp halo 紧贴外缘。
 * @param ringColor 主描边色，默认取 [ColorScheme.focusRingColor]。
 * @param haloColor 反差描边色，默认取 [ColorScheme.focusRingHaloColor]。
 * @param ringWidth 主描边宽度，默认 [YanamixFocusRingWidth]（2 dp）。
 * @param haloWidth 反差描边宽度，默认 [YanamixFocusRingHaloWidth]（1 dp）。
 */
@Composable
fun Modifier.yanamixFocusRing(
    focused: Boolean,
    shape: Shape = MaterialTheme.shapes.medium,
    inset: Boolean = false,
    ringColor: Color = MaterialTheme.colorScheme.focusRingColor,
    haloColor: Color = MaterialTheme.colorScheme.focusRingHaloColor,
    ringWidth: Dp = YanamixFocusRingWidth,
    haloWidth: Dp = YanamixFocusRingHaloWidth,
): Modifier {
    if (!focused) return this
    return drawWithCache {
        val ringWidthPx = ringWidth.toPx()
        val haloWidthPx = haloWidth.toPx()
        val haloStrokeInset = if (inset) haloWidthPx / 2f else -haloWidthPx / 2f
        val ringStrokeInset = if (inset) haloWidthPx + ringWidthPx / 2f else ringWidthPx / 2f

        val baseOutline = if (size.width > 0f && size.height > 0f) {
            shape.createOutline(size, layoutDirection, this)
        } else {
            null
        }
        val haloSpec = baseOutline?.let {
            buildRingStrokeSpec(
                baseOutline = it,
                shape = shape,
                size = size,
                layoutDirection = layoutDirection,
                density = this,
                strokeInsetPx = haloStrokeInset,
                strokeWidthPx = haloWidthPx,
            )
        }
        val ringSpec = baseOutline?.let {
            buildRingStrokeSpec(
                baseOutline = it,
                shape = shape,
                size = size,
                layoutDirection = layoutDirection,
                density = this,
                strokeInsetPx = ringStrokeInset,
                strokeWidthPx = ringWidthPx,
            )
        }

        onDrawWithContent {
            drawContent()
            if (haloSpec != null && haloWidthPx > 0f) {
                drawRingStroke(haloSpec, haloColor)
            }
            if (ringSpec != null && ringWidthPx > 0f) {
                drawRingStroke(ringSpec, ringColor)
            }
        }
    }
}

private sealed interface RingStrokeSpec {
    val strokeWidthPx: Float

    data class RectStroke(
        val topLeft: Offset,
        val size: Size,
        override val strokeWidthPx: Float,
    ) : RingStrokeSpec

    data class PathStroke(
        val path: Path,
        val translatePx: Float = 0f,
        override val strokeWidthPx: Float,
    ) : RingStrokeSpec
}

private fun buildRingStrokeSpec(
    baseOutline: Outline,
    shape: Shape,
    size: Size,
    layoutDirection: LayoutDirection,
    density: androidx.compose.ui.unit.Density,
    strokeInsetPx: Float,
    strokeWidthPx: Float,
): RingStrokeSpec? {
    if (strokeWidthPx <= 0f) return null
    val adjustedWidth = size.width - 2f * strokeInsetPx
    val adjustedHeight = size.height - 2f * strokeInsetPx
    if (adjustedWidth <= 0f || adjustedHeight <= 0f) return null

    return when (baseOutline) {
        is Outline.Rectangle -> RingStrokeSpec.RectStroke(
            topLeft = Offset(
                x = baseOutline.rect.left + strokeInsetPx,
                y = baseOutline.rect.top + strokeInsetPx,
            ),
            size = Size(
                width = (baseOutline.rect.width - 2f * strokeInsetPx).coerceAtLeast(0f),
                height = (baseOutline.rect.height - 2f * strokeInsetPx).coerceAtLeast(0f),
            ),
            strokeWidthPx = strokeWidthPx,
        )

        is Outline.Rounded -> {
            val rr = baseOutline.roundRect
            val left = rr.left + strokeInsetPx
            val top = rr.top + strokeInsetPx
            val right = rr.right - strokeInsetPx
            val bottom = rr.bottom - strokeInsetPx
            if (right <= left || bottom <= top) return null
            val adjustedRoundRect = RoundRect(
                left = left,
                top = top,
                right = right,
                bottom = bottom,
                topLeftCornerRadius = adjustCornerRadius(rr.topLeftCornerRadius, strokeInsetPx),
                topRightCornerRadius = adjustCornerRadius(rr.topRightCornerRadius, strokeInsetPx),
                bottomRightCornerRadius = adjustCornerRadius(rr.bottomRightCornerRadius, strokeInsetPx),
                bottomLeftCornerRadius = adjustCornerRadius(rr.bottomLeftCornerRadius, strokeInsetPx),
            )
            RingStrokeSpec.PathStroke(
                path = Path().apply { addRoundRect(adjustedRoundRect) },
                strokeWidthPx = strokeWidthPx,
            )
        }

        is Outline.Generic -> {
            val adjustedOutline = shape.createOutline(
                size = Size(adjustedWidth, adjustedHeight),
                layoutDirection = layoutDirection,
                density = density,
            )
            val path = when (adjustedOutline) {
                is Outline.Generic -> adjustedOutline.path
                is Outline.Rounded -> Path().apply { addRoundRect(adjustedOutline.roundRect) }
                is Outline.Rectangle -> Path().apply { addRect(adjustedOutline.rect) }
            }
            RingStrokeSpec.PathStroke(
                path = path,
                translatePx = strokeInsetPx,
                strokeWidthPx = strokeWidthPx,
            )
        }
    }
}

private fun adjustCornerRadius(radius: CornerRadius, strokeInsetPx: Float): CornerRadius {
    if (radius.x == 0f && radius.y == 0f) return CornerRadius.Zero
    return CornerRadius(
        x = (radius.x - strokeInsetPx).coerceAtLeast(0f),
        y = (radius.y - strokeInsetPx).coerceAtLeast(0f),
    )
}

private fun DrawScope.drawRingStroke(spec: RingStrokeSpec, color: Color) {
    val stroke = Stroke(width = spec.strokeWidthPx)
    when (spec) {
        is RingStrokeSpec.RectStroke -> drawRect(
            color = color,
            topLeft = spec.topLeft,
            size = spec.size,
            style = stroke,
        )

        is RingStrokeSpec.PathStroke -> {
            if (spec.translatePx != 0f) {
                translate(left = spec.translatePx, top = spec.translatePx) {
                    drawPath(path = spec.path, color = color, style = stroke)
                }
            } else {
                drawPath(path = spec.path, color = color, style = stroke)
            }
        }
    }
}
