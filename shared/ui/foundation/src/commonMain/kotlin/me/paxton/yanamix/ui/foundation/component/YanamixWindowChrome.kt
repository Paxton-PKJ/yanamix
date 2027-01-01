package me.paxton.yanamix.ui.foundation.component

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
private val DesktopWindowCloseHoverColor = Color(0xFFC42B1C)
private const val DesktopWindowControlHoverAlpha = 0.12f

internal expect val DesktopWindowControlGlyphMinimize: String
internal expect val DesktopWindowControlGlyphMaximize: String
internal expect val DesktopWindowControlGlyphRestore: String
internal expect val DesktopWindowControlGlyphClose: String
internal expect val DesktopWindowControlFontFamily: FontFamily?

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
                glyph = DesktopWindowControlGlyphMinimize,
                contentDescription = appStringResource(AppStrings.window_control_minimize),
                onBoundsChanged = { updateButtonBounds("min", it) },
                onClick = onMinimize,
            )
            DesktopWindowControlButton(
                glyph = if (isMaximized) {
                    DesktopWindowControlGlyphRestore
                } else {
                    DesktopWindowControlGlyphMaximize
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
                glyph = DesktopWindowControlGlyphClose,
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
    glyph: String,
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
        Text(
            text = glyph,
            fontFamily = DesktopWindowControlFontFamily,
            fontSize = 10.sp,
            color = contentColor,
        )
    }
}
