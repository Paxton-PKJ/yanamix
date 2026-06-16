package me.paxton.yanamix

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowState
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import me.paxton.yanamix.appshell.PlatformDiagnosticsConfig
import me.paxton.yanamix.appshell.PlayerBackendDiagnosticsConfig
import me.paxton.yanamix.appshell.YanamixApp
import me.paxton.yanamix.datasource.emby.embyDatasourceModule
import me.paxton.yanamix.platform.desktop.desktopPlatformModule
import me.paxton.yanamix.ui.adaptive.InputMode
import me.paxton.yanamix.ui.adaptive.UiFormFactor
import me.paxton.yanamix.videoplayer.backend.mpv.mpvPlayerBackendModule
import java.awt.Dimension
import java.awt.MouseInfo
import java.awt.Point

private val DesktopMinimumWindowSize = Dimension(360, 480)
private val DesktopDragAreaHeight = 32.dp
private val DesktopCaptionButtonHeight = 32.dp
private val DesktopCaptionButtonWidth = 48.dp
private val DesktopCaptionButtonHoverColor = Color(0x1A000000)
private val DesktopCaptionCloseHoverColor = Color(0xFFC42B1C)
@OptIn(ExperimentalTextApi::class)
private val WindowsCaptionIconFont = FontFamily("Segoe Fluent Icons")

fun main() = application {
    val windowState = rememberWindowState()
    Window(
        onCloseRequest = ::exitApplication,
        state = windowState,
        title = "Yanamix",
        undecorated = true,
    ) {
        // The adaptive UI spec requires desktop to shrink to a half-screen portrait phone baseline.
        // Keeping the minimum width below the compact breakpoint lets Diagnostics verify Compact / PortraitUi.
        window.minimumSize = DesktopMinimumWindowSize
        val platformModule = remember { desktopPlatformModule() }
        val datasourceModule = remember { embyDatasourceModule() }
        val playerBackendModule = remember { mpvPlayerBackendModule() }
        YanamixApp(
            platformModule = platformModule,
            datasourceModule = datasourceModule,
            playerBackendModule = playerBackendModule,
            playerBackendDiagnosticsConfig = PlayerBackendDiagnosticsConfig.mpv(),
            platformDiagnosticsConfig = PlatformDiagnosticsConfig.desktop(),
            inputMode = InputMode.Pointer,
            uiFormFactor = UiFormFactor.Desktop,
            windowOverlay = {
                DesktopWindowOverlay(
                    windowState = windowState,
                    onDragStart = {
                        DesktopWindowDragState(
                            pointerLocation = Point(MouseInfo.getPointerInfo().location),
                            windowLocation = Point(window.location),
                        )
                    },
                    onDrag = { dragState ->
                        val pointerLocation = MouseInfo.getPointerInfo().location
                        window.setLocation(
                            dragState.windowLocation.x + pointerLocation.x - dragState.pointerLocation.x,
                            dragState.windowLocation.y + pointerLocation.y - dragState.pointerLocation.y,
                        )
                    },
                    onMinimize = { windowState.isMinimized = true },
                    onToggleMaximize = {
                        windowState.placement = if (windowState.placement == WindowPlacement.Maximized) {
                            WindowPlacement.Floating
                        } else {
                            WindowPlacement.Maximized
                        }
                    },
                    onClose = ::exitApplication,
                )
            },
        )
    }
}

private data class DesktopWindowDragState(
    val pointerLocation: Point,
    val windowLocation: Point,
)

@Composable
private fun DesktopWindowOverlay(
    windowState: WindowState,
    onDragStart: () -> DesktopWindowDragState,
    onDrag: (DesktopWindowDragState) -> Unit,
    onMinimize: () -> Unit,
    onToggleMaximize: () -> Unit,
    onClose: () -> Unit,
) {
    Box(modifier = Modifier.fillMaxSize()) {
        DesktopWindowDragArea(
            onDragStart = onDragStart,
            onDrag = onDrag,
        )
        DesktopWindowControlsOverlay(
            windowState = windowState,
            onMinimize = onMinimize,
            onToggleMaximize = onToggleMaximize,
            onClose = onClose,
        )
    }
}

@Composable
private fun DesktopWindowDragArea(
    onDragStart: () -> DesktopWindowDragState,
    onDrag: (DesktopWindowDragState) -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(DesktopDragAreaHeight)
            .pointerInput(onDragStart, onDrag) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val dragState = onDragStart()
                    drag(down.id) { change ->
                        onDrag(dragState)
                        change.consume()
                    }
                }
            },
    )
}

@Composable
private fun DesktopWindowControlsOverlay(
    windowState: WindowState,
    onMinimize: () -> Unit,
    onToggleMaximize: () -> Unit,
    onClose: () -> Unit,
) {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.TopEnd,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DesktopCaptionButton(
                glyph = "\uE921",
                contentDescription = "最小化窗口",
                onClick = onMinimize,
            )
            DesktopCaptionButton(
                glyph = if (windowState.placement == WindowPlacement.Maximized) "\uE923" else "\uE922",
                contentDescription = if (windowState.placement == WindowPlacement.Maximized) {
                    "还原窗口"
                } else {
                    "最大化窗口"
                },
                onClick = onToggleMaximize,
            )
            DesktopCaptionButton(
                glyph = "\uE8BB",
                contentDescription = "关闭窗口",
                isClose = true,
                onClick = onClose,
            )
        }
    }
}

@Composable
private fun DesktopCaptionButton(
    glyph: String,
    contentDescription: String,
    isClose: Boolean = false,
    onClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    val backgroundColor = when {
        hovered && isClose -> DesktopCaptionCloseHoverColor
        hovered -> DesktopCaptionButtonHoverColor
        else -> Color.Transparent
    }
    val contentColor = if (hovered && isClose) {
        Color.White
    } else {
        MaterialTheme.colorScheme.onSurface
    }

    Box(
        modifier = Modifier
            .width(DesktopCaptionButtonWidth)
            .height(DesktopCaptionButtonHeight)
            .background(backgroundColor)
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
            fontFamily = WindowsCaptionIconFont,
            fontSize = 10.sp,
            color = contentColor,
        )
    }
}
