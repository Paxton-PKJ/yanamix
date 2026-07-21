package me.paxton.yanamix

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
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
import me.paxton.yanamix.videoplayer.api.MediaPlayer
import me.paxton.yanamix.videoplayer.backend.mediamp.MediampVideoSurface
import me.paxton.yanamix.videoplayer.backend.mediamp.mediampPlayerBackendModule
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

/**
 * 桌面播放器后端选择（新旧后端共存的唯一切换点）：
 * - `mediamp`（默认）：MediaMP mpv Render API 后端，视频渲染在主窗口 Compose 画布内，
 *   控制层为主窗口内普通覆盖层（无独立 Overlay 窗口）。
 * - `mpv`：既有 mpv `--wid` child window 后端 + 透明 Overlay 窗口（完整保留，可随时切回）。
 *
 * 经 JVM 系统属性 `-Dyanamix.player.backend=mpv|mediamp` 覆盖。
 */
private enum class DesktopPlayerBackend { Mediamp, Mpv }

private fun resolveDesktopPlayerBackend(): DesktopPlayerBackend {
    val configured = System.getProperty("yanamix.player.backend")?.trim()?.lowercase()
    val resolved = when (configured) {
        "mpv" -> DesktopPlayerBackend.Mpv
        "mediamp", null, "" -> DesktopPlayerBackend.Mediamp
        else -> {
            // 显式暴露配置错误而非静默吞掉；仍以默认后端启动保证应用可用。
            System.err.println("[Yanamix] 未知的 yanamix.player.backend=$configured，回退默认 mediamp 后端。")
            DesktopPlayerBackend.Mediamp
        }
    }
    // 启动即播报所选后端（运维诊断：确认切换参数已生效）。
    System.err.println("[Yanamix] player backend = $resolved (yanamix.player.backend=${configured ?: "<unset>"})")
    return resolved
}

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
    val playerBackend = remember { resolveDesktopPlayerBackend() }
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
        val playerBackendModule = remember(playerBackend) {
            when (playerBackend) {
                DesktopPlayerBackend.Mediamp -> mediampPlayerBackendModule()
                DesktopPlayerBackend.Mpv -> mpvPlayerBackendModule()
            }
        }
        val playerBackendDiagnostics = remember(playerBackend) {
            when (playerBackend) {
                DesktopPlayerBackend.Mediamp -> PlayerBackendDiagnosticsConfig.mediamp()
                DesktopPlayerBackend.Mpv -> PlayerBackendDiagnosticsConfig.mpv()
            }
        }
        // MediaMP 后端的视频画布注入（Compose 画布渲染路径）；mpv 后端为 null → 播放器 UI 走既有
        // --wid child window + 透明 Overlay 窗口路径。
        val playerVideoSurface: (@Composable (MediaPlayer, Modifier) -> Unit)? =
            when (playerBackend) {
                DesktopPlayerBackend.Mediamp -> { player, modifier -> MediampVideoSurface(player, modifier) }
                DesktopPlayerBackend.Mpv -> null
            }
        // MediaMP 路径的全屏：视频在主窗口 Compose 树内，无需 Win32 canvas/overlay 迁移，直接切
        // Compose WindowPlacement（DWM 负责过渡动画，最小化/恢复由窗口系统自然处理）。
        // mpv 路径维持既有 Win32PlayerFullscreenController，这里保持空实现不重复移窗。
        val onPlayerFullscreenChanged: (Boolean) -> Unit = when (playerBackend) {
            DesktopPlayerBackend.Mediamp -> { fullscreen ->
                windowState.placement = if (fullscreen) {
                    WindowPlacement.Fullscreen
                } else {
                    WindowPlacement.Floating
                }
            }
            DesktopPlayerBackend.Mpv -> { _ -> }
        }
        YanamixApp(
            platformModule = platformModule,
            datasourceModule = datasourceModule,
            playerBackendModule = playerBackendModule,
            playerBackendDiagnosticsConfig = playerBackendDiagnostics,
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
            onPlayerFullscreenChanged = onPlayerFullscreenChanged,
            playerVideoSurface = playerVideoSurface,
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
