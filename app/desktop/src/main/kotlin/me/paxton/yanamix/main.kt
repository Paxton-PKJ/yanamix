package me.paxton.yanamix

import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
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
import me.paxton.yanamix.window.DesktopWindowGeometryStore
import me.paxton.yanamix.window.WindowsCaptionHitState
import me.paxton.yanamix.window.installWindowsCustomTitleBar
import java.awt.Dimension
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.PrintStream

private val DesktopMinimumWindowSize = Dimension(360, 480)
private val DesktopMinimumWindowDpSize = DpSize(360.dp, 480.dp)
private val DesktopDefaultWindowDpSize = DpSize(1280.dp, 800.dp)
private val DesktopLandscapeUiMinimumWidth = 600.dp
// 拖拽缩放会连续改 size；防抖后再写盘，关闭时再立刻落盘一次，避免丢最后一次尺寸。
private const val WindowSizePersistDebounceMs = 400L

fun main() {
    // Java 18+ 起 stdout.encoding 与 file.encoding 解耦：Windows 上标准输出/错误流默认仍按控制台代码页
    // （简体中文环境为 GBK/936）编码，即使 gradle.properties 设了 -Dfile.encoding=UTF-8 也不改变它。
    // DesktopAppLogger（println/System.err）与 WindowsMpvLogSink（System.err）输出中文时因此以 GBK 字节
    // 写出，被按 UTF-8 读取的日志消费端解成 U+FFFD（即「锟斤拷」乱码）。这里在进程入口显式把标准输出/
    // 错误重定向为 UTF-8，令日志中文可读、mpv 错误可被正常排查。仅改日志输出编码，不触碰任何数据/播放链路。
    System.setOut(PrintStream(FileOutputStream(FileDescriptor.out), true, "UTF-8"))
    System.setErr(PrintStream(FileOutputStream(FileDescriptor.err), true, "UTF-8"))
    launchDesktopApp()
}

private fun launchDesktopApp() = application {
    // 启动前同步读取上次窗口尺寸；无有效记录时用桌面默认尺寸。
    val initialWindowSize = remember {
        DesktopWindowGeometryStore.loadSize(DesktopMinimumWindowDpSize) ?: DesktopDefaultWindowDpSize
    }
    val windowState = rememberWindowState(size = initialWindowSize)
    // 保留标准（非 undecorated）窗口框架：让 DWM 继续提供最小化/最大化/还原动画、Aero Snap、
    // 阴影与原生边缘缩放；标题栏的隐藏与拖拽/缩放命中改由自定义窗口过程接管（见 ADR-0020）。
    Window(
        onCloseRequest = {
            // 关闭前立即保存当前浮动尺寸，不依赖防抖定时器是否已触发。
            DesktopWindowGeometryStore.saveSize(windowState.size)
            exitApplication()
        },
        state = windowState,
        title = "Yanamix",
    ) {
        // The adaptive UI spec requires desktop to shrink to a half-screen portrait phone baseline.
        // Keeping the minimum width below the compact breakpoint lets Diagnostics verify Compact / PortraitUi.
        window.minimumSize = DesktopMinimumWindowSize

        // 尺寸变化防抖落盘：最大化时 Compose 仍保留还原用 size，下次启动以浮动窗口恢复该尺寸。
        LaunchedEffect(windowState) {
            snapshotFlow { windowState.size }
                .debounce(WindowSizePersistDebounceMs)
                .collectLatest { size ->
                    DesktopWindowGeometryStore.saveSize(size)
                }
        }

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
        )
    }
}
