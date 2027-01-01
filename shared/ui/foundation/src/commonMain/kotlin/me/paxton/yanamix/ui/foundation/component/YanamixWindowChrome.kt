package me.paxton.yanamix.ui.foundation.component

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.appStringResource

data class YanamixWindowControlBounds(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
)

val YanamixDesktopWindowControlHeight: Dp = 32.dp

private val DesktopWindowControlWidth = 48.dp
private val DesktopWindowControlIconSize = 10.dp
private val DesktopWindowControlStrokeWidth = 1.dp
private val DesktopWindowCloseHoverColor = Color(0xFFC42B1C)
private const val DesktopWindowControlHoverAlpha = 0.12f

private enum class DesktopWindowControlIconKind {
    Minimize,
    Maximize,
    Restore,
    Close,
}

@Composable
fun YanamixDesktopWindowControlsOverlay(
    isMaximized: Boolean,
    onMinimize: () -> Unit,
    onToggleMaximize: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    onSceneSizeChanged: (widthPx: Int, heightPx: Int) -> Unit = { _, _ -> },
    onButtonBoundsChanged: (List<YanamixWindowControlBounds>) -> Unit = {},
) {
    val buttonBounds = remember { linkedMapOf<String, YanamixWindowControlBounds>() }
    fun updateButtonBounds(key: String, bounds: YanamixWindowControlBounds) {
        buttonBounds[key] = bounds
        onButtonBoundsChanged(buttonBounds.values.toList())
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .onGloballyPositioned { coordinates ->
                onSceneSizeChanged(coordinates.size.width, coordinates.size.height)
            },
        contentAlignment = Alignment.TopEnd,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            DesktopWindowControlButton(
                iconKind = DesktopWindowControlIconKind.Minimize,
                contentDescription = appStringResource(AppStrings.window_control_minimize),
                onBoundsChanged = { updateButtonBounds("min", it) },
                onClick = onMinimize,
            )
            DesktopWindowControlButton(
                iconKind = if (isMaximized) {
                    DesktopWindowControlIconKind.Restore
                } else {
                    DesktopWindowControlIconKind.Maximize
                },
                contentDescription = appStringResource(
                    if (isMaximized) {
                        AppStrings.window_control_restore
                    } else {
                        AppStrings.window_control_maximize
                    },
                ),
                onBoundsChanged = { updateButtonBounds("max", it) },
                onClick = onToggleMaximize,
            )
            DesktopWindowControlButton(
                iconKind = DesktopWindowControlIconKind.Close,
                contentDescription = appStringResource(AppStrings.window_control_close),
                isClose = true,
                onBoundsChanged = { updateButtonBounds("close", it) },
                onClick = onClose,
            )
        }
    }
}

@Composable
private fun DesktopWindowControlButton(
    iconKind: DesktopWindowControlIconKind,
    contentDescription: String,
    onBoundsChanged: (YanamixWindowControlBounds) -> Unit,
    isClose: Boolean = false,
    onClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    val focused by interactionSource.collectIsFocusedAsState()
    val backgroundColor = when {
        hovered && isClose -> DesktopWindowCloseHoverColor
        hovered -> MaterialTheme.colorScheme.onSurface.copy(alpha = DesktopWindowControlHoverAlpha)
        else -> Color.Transparent
    }
    val contentColor = if (hovered && isClose) {
        Color.White
    } else {
        MaterialTheme.colorScheme.onSurface
    }

    Box(
        modifier = Modifier
            .width(DesktopWindowControlWidth)
            .height(YanamixDesktopWindowControlHeight)
            .onGloballyPositioned { coordinates ->
                val bounds = coordinates.boundsInWindow()
                onBoundsChanged(
                    YanamixWindowControlBounds(
                        left = bounds.left,
                        top = bounds.top,
                        right = bounds.right,
                        bottom = bounds.bottom,
                    ),
                )
            }
            .background(backgroundColor)
            .yanamixFocusRing(
                focused = focused,
                shape = RectangleShape,
                inset = true,
            )
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .semantics {
                this.contentDescription = contentDescription
            },
        contentAlignment = Alignment.Center,
    ) {
        DesktopWindowControlIcon(
            kind = iconKind,
            color = contentColor,
        )
    }
}

@Composable
private fun DesktopWindowControlIcon(
    kind: DesktopWindowControlIconKind,
    color: Color,
) {
    Canvas(modifier = Modifier.size(DesktopWindowControlIconSize)) {
        val strokePx = max(1f, DesktopWindowControlStrokeWidth.toPx().roundToInt().toFloat())
        val halfStroke = strokePx / 2f
        val maxX = floor(size.width).coerceAtLeast(strokePx * 2f)
        val maxY = floor(size.height).coerceAtLeast(strokePx * 2f)

        when (kind) {
            DesktopWindowControlIconKind.Minimize -> {
                val y = snapStrokeCenter(maxY / 2f, strokePx)
                drawLine(
                    color = color,
                    start = Offset(0f, y),
                    end = Offset(maxX, y),
                    strokeWidth = strokePx,
                    cap = StrokeCap.Butt,
                )
            }

            DesktopWindowControlIconKind.Maximize -> {
                val left = halfStroke
                val top = halfStroke
                val rectWidth = (maxX - strokePx).coerceAtLeast(strokePx)
                val rectHeight = (maxY - strokePx).coerceAtLeast(strokePx)
                drawRect(
                    color = color,
                    topLeft = Offset(left, top),
                    size = Size(rectWidth, rectHeight),
                    style = Stroke(
                        width = strokePx,
                        cap = StrokeCap.Square,
                        join = StrokeJoin.Miter,
                    ),
                )
            }

            DesktopWindowControlIconKind.Restore -> {
                val offsetPx = (maxX * 0.2f).roundToInt().toFloat().coerceAtLeast(strokePx * 2f)
                val frontLeft = halfStroke
                val frontTop = halfStroke + offsetPx
                val frontRight = (maxX - halfStroke - offsetPx).coerceAtLeast(frontLeft + strokePx)
                val frontBottom = (maxY - halfStroke).coerceAtLeast(frontTop + strokePx)

                drawRect(
                    color = color,
                    topLeft = Offset(frontLeft, frontTop),
                    size = Size(frontRight - frontLeft, frontBottom - frontTop),
                    style = Stroke(
                        width = strokePx,
                        cap = StrokeCap.Square,
                        join = StrokeJoin.Miter,
                    ),
                )

                val backLeft = halfStroke + offsetPx
                val backTop = halfStroke
                val backRight = maxX - halfStroke
                val backBottom = maxY - halfStroke - offsetPx
                val backPath = Path().apply {
                    moveTo(backLeft, frontTop)
                    lineTo(backLeft, backTop)
                    lineTo(backRight, backTop)
                    lineTo(backRight, backBottom)
                    lineTo(frontRight, backBottom)
                }
                drawPath(
                    path = backPath,
                    color = color,
                    style = Stroke(
                        width = strokePx,
                        cap = StrokeCap.Butt,
                        join = StrokeJoin.Miter,
                    ),
                )
            }

            DesktopWindowControlIconKind.Close -> {
                val inset = halfStroke
                drawLine(
                    color = color,
                    start = Offset(inset, inset),
                    end = Offset(maxX - inset, maxY - inset),
                    strokeWidth = strokePx,
                    cap = StrokeCap.Butt,
                )
                drawLine(
                    color = color,
                    start = Offset(maxX - inset, inset),
                    end = Offset(inset, maxY - inset),
                    strokeWidth = strokePx,
                    cap = StrokeCap.Butt,
                )
            }
        }
    }
}

private fun snapStrokeCenter(coord: Float, strokePx: Float): Float {
    val half = strokePx / 2f
    return (coord - half).roundToInt().toFloat() + half
}
