package me.paxton.yanamix

import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import me.paxton.yanamix.appshell.DesktopWindowChromeContentTopPadding
import me.paxton.yanamix.appshell.DesktopWindowChromeOverlay
import me.paxton.yanamix.appshell.PlatformDiagnosticsConfig
import me.paxton.yanamix.appshell.PlayerBackendDiagnosticsConfig
import me.paxton.yanamix.appshell.YanamixApp
import me.paxton.yanamix.datasource.emby.embyDatasourceModule
import me.paxton.yanamix.platform.desktop.desktopPlatformModule
import me.paxton.yanamix.ui.adaptive.InputMode
import me.paxton.yanamix.ui.adaptive.UiFormFactor
import me.paxton.yanamix.videoplayer.backend.mpv.mpvPlayerBackendModule
import me.paxton.yanamix.window.CaptionRect
import me.paxton.yanamix.window.WindowsCaptionHitState
import me.paxton.yanamix.window.WindowsFullscreenController
import me.paxton.yanamix.window.installWindowsCustomTitleBar
import java.awt.Dimension

private val DesktopMinimumWindowSize = Dimension(360, 480)
private val DesktopLandscapeUiMinimumWidth = 600.dp

fun main() = application {
    val windowState = rememberWindowState()
    // 保留标准（非 undecorated）窗口框架：让 DWM 继续提供最小化/最大化/还原动画、Aero Snap、
    // 阴影与原生边缘缩放；标题栏的隐藏与拖拽/缩放命中改由自定义窗口过程接管（见 ADR-0020）。
    Window(
        onCloseRequest = ::exitApplication,
        state = windowState,
        title = "Yanamix",
    ) {
        // The adaptive UI spec requires desktop to shrink to a half-screen portrait phone baseline.
        // Keeping the minimum width below the compact breakpoint lets Diagnostics verify Compact / PortraitUi.
        window.minimumSize = DesktopMinimumWindowSize

        val hitState = remember { WindowsCaptionHitState() }
        DisposableEffect(window) {
            val handle = try {
                installWindowsCustomTitleBar(window, hitState)
            } catch (t: Throwable) {
                // 显式暴露失败原因而非静默吞掉：接管失败时窗口回退为系统标准标题栏（可见、可用），
                // 不伪造成功，也不让应用崩溃。
                System.err.println("安装 Windows 自定义标题栏失败，回退系统标题栏：${t.message}")
                t.printStackTrace()
                null
            }
            onDispose { handle?.close() }
        }

        // 方案一全屏控制器：进入全屏时整窗 SetWindowPos 铺满显示器，退出时还原原始外框（见 ADR-0027）。
        val fullscreenController = remember(window) { WindowsFullscreenController(window) }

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
            windowContentTopPadding = DesktopWindowChromeContentTopPadding,
            onPortraitPlayerNavigationRequested = {
                if (windowState.placement == WindowPlacement.Floating &&
                    windowState.size.width < DesktopLandscapeUiMinimumWidth
                ) {
                    windowState.size = DpSize(
                        width = DesktopLandscapeUiMinimumWidth,
                        height = windowState.size.height,
                    )
                }
            },
            windowOverlay = {
                DesktopWindowChromeOverlay(
                    isMaximized = windowState.placement == WindowPlacement.Maximized,
                    onCaptionHitAreaChanged = { heightPx, leftInsetPx ->
                        hitState.captionHeightPx = heightPx
                        hitState.leftInsetPx = leftInsetPx
                    },
                    onSceneSizeChanged = { widthPx, heightPx ->
                        hitState.sceneWidthPx = widthPx
                        hitState.sceneHeightPx = heightPx
                    },
                    onButtonBoundsChanged = { bounds ->
                        hitState.buttonRects = bounds.map {
                            CaptionRect(
                                left = it.left,
                                top = it.top,
                                right = it.right,
                                bottom = it.bottom,
                            )
                        }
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
            onPlayerFullscreenChanged = { fullscreen ->
                fullscreenController.apply(fullscreen)
            },
        )
    }
}
