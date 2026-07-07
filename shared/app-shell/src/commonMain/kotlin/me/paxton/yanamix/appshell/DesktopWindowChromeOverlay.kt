package me.paxton.yanamix.appshell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import me.paxton.yanamix.ui.adaptive.LocalOrientationUi
import me.paxton.yanamix.ui.adaptive.OrientationUi
import me.paxton.yanamix.ui.foundation.component.YanamixDesktopWindowControlHeight
import me.paxton.yanamix.ui.foundation.component.YanamixDesktopWindowControlsOverlay

data class DesktopWindowChromeButtonBounds(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
)

val DesktopWindowChromeContentTopPadding: Dp = YanamixDesktopWindowControlHeight

private val PortraitNavReservedWidth = 56.dp
private val LandscapeNavReservedWidth = 220.dp

@Composable
fun DesktopWindowChromeOverlay(
    isMaximized: Boolean,
    onMinimize: () -> Unit,
    onToggleMaximize: () -> Unit,
    onClose: () -> Unit,
    onCaptionHitAreaChanged: (heightPx: Float, leftInsetPx: Float) -> Unit,
    onSceneSizeChanged: (widthPx: Float, heightPx: Float) -> Unit,
    onButtonBoundsChanged: (List<DesktopWindowChromeButtonBounds>) -> Unit,
) {
    val density = LocalDensity.current
    val orientation = LocalOrientationUi.current
    val captionHeightPx = with(density) { YanamixDesktopWindowControlHeight.toPx() }
    val leftInsetPx = with(density) {
        when (orientation) {
            OrientationUi.PortraitUi -> PortraitNavReservedWidth
            OrientationUi.LandscapeUi -> LandscapeNavReservedWidth
        }.toPx()
    }
    SideEffect {
        onCaptionHitAreaChanged(captionHeightPx, leftInsetPx)
    }

    YanamixDesktopWindowControlsOverlay(
        isMaximized = isMaximized,
        onMinimize = onMinimize,
        onToggleMaximize = onToggleMaximize,
        onClose = onClose,
        onSceneSizeChanged = { widthPx, heightPx ->
            onSceneSizeChanged(widthPx.toFloat(), heightPx.toFloat())
        },
        onButtonBoundsChanged = { bounds ->
            onButtonBoundsChanged(
                bounds.map {
                    DesktopWindowChromeButtonBounds(
                        left = it.left,
                        top = it.top,
                        right = it.right,
                        bottom = it.bottom,
                    )
                },
            )
        },
    )
}
