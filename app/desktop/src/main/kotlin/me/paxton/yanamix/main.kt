package me.paxton.yanamix

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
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
import me.paxton.yanamix.videoplayer.api.diagnostics.MpvLogStore
import me.paxton.yanamix.data.player.PlayerBackendChoice
import me.paxton.yanamix.data.player.PlayerBackendSettingsRepository
import me.paxton.yanamix.data.player.PlayerCacheSettingsRepository
import me.paxton.yanamix.data.player.PlayerEngineSettingsRepository
import me.paxton.yanamix.datasource.emby.embyDatasourceModule
import me.paxton.yanamix.platform.desktop.desktopPlatformModule
import me.paxton.yanamix.player.SettingsDrivenMediaPlayerFactory
import me.paxton.yanamix.ui.adaptive.InputMode
import me.paxton.yanamix.ui.adaptive.UiFormFactor
import me.paxton.yanamix.videoplayer.api.MediaPlayer
import me.paxton.yanamix.videoplayer.api.MediaPlayerFactory
import me.paxton.yanamix.videoplayer.backend.mediamp.MediampVideoSurface
import me.paxton.yanamix.videoplayer.backend.mediamp.mediampMediaPlayerFactory
import me.paxton.yanamix.videoplayer.backend.mpv.MpvMediaPlayerFactory
import me.paxton.yanamix.window.CaptionRect
import me.paxton.yanamix.window.DesktopDetachedWindow
import me.paxton.yanamix.window.DesktopWindowGeometryStore
import me.paxton.yanamix.window.WindowsCaptionHitState
import me.paxton.yanamix.window.WindowsComposeFullscreenController
import me.paxton.yanamix.window.installWindowsCustomTitleBar
import org.koin.dsl.bind
import org.koin.dsl.module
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
 * 桌面播放后端在**应用内「设置 → 播放器」**切换（持久化于 SettingsStore），下次进入播放页生效。
 * 新旧后端共存：
 * - MediaMP（默认）：mpv Render API 后端，视频渲染在主窗口 Compose 画布内，控制层为主窗口内
 *   普通覆盖层（无独立 Overlay 窗口）。
 * - mpv：既有 mpv `--wid` child window 后端 + 透明 Overlay 窗口（完整保留，可随时切回）。
 *
 * [resolveDesktopBackendOverride] 为调试逃生口：`-Dyanamix.player.backend=mpv|mediamp` 显式设置时
 * 优先于应用内设置（返回 null 表示未指定，走应用内设置）。
 */
private fun resolveDesktopBackendOverride(): PlayerBackendChoice? {
    val configured = System.getProperty("yanamix.player.backend")?.trim()?.lowercase()
    val override = when (configured) {
        "mpv" -> PlayerBackendChoice.Mpv
        "mediamp" -> PlayerBackendChoice.Mediamp
        null, "" -> null
        else -> {
            // 显式暴露配置错误而非静默吞掉；返回 null 交回应用内设置，保证应用可用。
            System.err.println("[Yanamix] 未知的 yanamix.player.backend=$configured，忽略该覆盖，改用应用内设置。")
            null
        }
    }
    System.err.println(
        "[Yanamix] player backend override = ${override ?: "<none, use in-app setting>"} " +
            "(yanamix.player.backend=${configured ?: "<unset>"})",
    )
    return override
}

/**
 * 播放器磁盘缓存目录（`demuxer-cache-dir`）。
 *
 * **这是项目选择而非 mpv 的必填项**（mpv 文档标注为 Optional，留空时它自行选择系统临时目录）：
 * 显式指定是为了把临时文件集中在一处，便于排查与手动清理。
 *
 * 放在系统临时目录下的固定子目录：缓存文件由 mpv 在媒体关闭时自行删除（`demuxer-cache-unlink-files`
 * 默认 immediate，创建后即 unlink，进程崩溃也不会残留），无需应用侧清理。
 */
private fun desktopDiskCacheDir(): String =
    java.nio.file.Path.of(System.getProperty("java.io.tmpdir"), "yanamix-player-cache")
        .also { java.nio.file.Files.createDirectories(it) }
        .toString()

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
    val backendOverride = remember { resolveDesktopBackendOverride() }
    val appScope = rememberCoroutineScope()
    // 当前活跃后端（供全屏策略与诊断分流用）：初值取覆盖或默认 MediaMP；委托工厂每次创建播放器时
    // 经 onBackendActivated 回写实际所用后端。用可变状态而非固定值，才能让「设置里切了 mpv、下次进
    // 播放页」后，全屏改走 mpv 的 Win32 控制器（不再误切 WindowPlacement）。
    var activeBackend by remember { mutableStateOf(backendOverride ?: PlayerBackendChoice.Mediamp) }
    var interactiveWindowResize by remember { mutableStateOf(false) }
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
                installWindowsCustomTitleBar(
                    window = window,
                    hitState = hitState,
                    onInteractiveResizeChanged = { interactiveWindowResize = it },
                )
            } catch (t: Throwable) {
                // 显式暴露失败原因而非静默吞掉：接管失败时窗口回退为系统标准标题栏（可见、可用），
                // 不伪造成功，也不让应用崩溃。
                System.err.println("安装 Windows 自定义标题栏失败，回退系统标题栏：${t.message}")
                t.printStackTrace()
                null
            }
            onDispose {
                interactiveWindowResize = false
                handle?.close()
            }
        }

        val mediampFullscreenController = remember(window) {
            WindowsComposeFullscreenController(window)
        }
        DisposableEffect(mediampFullscreenController) {
            onDispose {
                if (mediampFullscreenController.isFullscreen) {
                    mediampFullscreenController.apply(false)
                }
            }
        }

        val platformModule = remember { desktopPlatformModule() }
        val datasourceModule = remember { embyDatasourceModule() }
        // 后端选择改由应用内「设置 → 播放器」驱动：装配唯一的委托工厂，两后端实例都持有，
        // createPlayer 时按持久化设置（或调试覆盖）委托对应后端，并回写 activeBackend 供全屏/诊断分流。
        // repository 由 YanamixApp 内 playerBackendSettingsModule 提供，与本模块同一 Koin 容器，故可 get()。
        // mpv 后端日志的进程内缓冲（唯一实例）：既交给 MediaMP 工厂作采集去向，又交给 YanamixApp 供日志
        // 查看器展示。二者必须是同一个实例，故在此创建而不是各自 new——mpv 的日志 handler 本身是进程级
        // 单槽，实例唯一性也只有在这里能保证。
        // 挂在 appScope 上：其消费协程随应用存活，与采集端（全局 handler）同生命周期。
        val mpvLogStore = remember { MpvLogStore(scope = appScope) }
        val playerBackendModule = remember {
            module {
                single<MediaPlayerFactory> {
                    SettingsDrivenMediaPlayerFactory(
                        repository = get<PlayerBackendSettingsRepository>(),
                        cacheRepository = get<PlayerCacheSettingsRepository>(),
                        engineSettingsRepository = get<PlayerEngineSettingsRepository>(),
                        diskCacheDir = desktopDiskCacheDir(),
                        mediampFactoryFor = { settings, engineSettings, settingsFlow ->
                            mediampMediaPlayerFactory(settings, engineSettings, settingsFlow, logSink = mpvLogStore)
                        },
                        mpvFactory = { settings -> MpvMediaPlayerFactory(settings) },
                        overrideChoice = backendOverride,
                        onBackendActivated = { activeBackend = it },
                        observeScope = appScope,
                    )
                } bind MediaPlayerFactory::class
            }
        }
        val playerBackendDiagnostics = remember(activeBackend) {
            when (activeBackend) {
                PlayerBackendChoice.Mediamp -> PlayerBackendDiagnosticsConfig.mediamp()
                PlayerBackendChoice.Mpv -> PlayerBackendDiagnosticsConfig.mpv()
            }
        }
        // 视频画布注入始终传 MediaMP 画布：桌面播放器 UI 按 player.capabilities.renderPaths 分流——
        // mediamp（ComposeCanvas）才调用它在主窗口内渲染；mpv（DesktopChildWindow）走 --wid + 透明
        // Overlay 窗口路径、根本不调用它。故无论当前设置为何都可安全注入，无需随后端切换重建。
        val playerVideoSurface: (@Composable (MediaPlayer, Modifier) -> Unit) =
            { player, modifier ->
                // MediaMP surface 必须在 WM_ENTERSIZEMOVE/WM_EXITSIZEMOVE 全程保持挂载：依赖侧会
                // 继续用既有 ring 出帧并缩放到当前 Canvas，尺寸稳定后才同步最终 ring，避免黑屏及逐帧重建。
                if (shouldRenderMediampVideoSurface(interactiveWindowResize)) {
                    MediampVideoSurface(player, modifier)
                }
            }
        // 全屏策略按**当前活跃后端**分流：MediaMP 视频在主窗口 Compose 树内，使用非独占 Win32
        // 无边框铺满（保留/恢复完整 WINDOWPLACEMENT）；mpv 维持既有 Win32PlayerFullscreenController，此处空实现
        // 不重复移窗。activeBackend 为可变状态：设置切换后下次进播放页 createPlayer 回写，全屏随之改道。
        val onPlayerFullscreenChanged: (Boolean) -> Unit = when (activeBackend) {
            PlayerBackendChoice.Mediamp -> { fullscreen ->
                mediampFullscreenController.apply(fullscreen)
            }
            PlayerBackendChoice.Mpv -> { _ -> }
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
            retainPlayerContentOnExit = activeBackend == PlayerBackendChoice.Mediamp,
            // 独立窗口能力（ADR-0049）：桌面提供第二个原生窗口的承载，日志查看器据此可弹出独立窗口，
            // 使应用运行时能边操作边实时看日志。Android / TV 不传此参数，弹出入口整体不显示。
            detachedWindowRenderer = { spec -> DesktopDetachedWindow(spec) },
            // 日志查看器的第二个数据源：mpv 后端日志（与应用日志分开查看，不混入同一时间线）。
            mpvLogStore = mpvLogStore,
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

/** MediaMP GPU 画布在 Windows 交互移动/缩放期间也必须保持挂载。 */
@Suppress("UNUSED_PARAMETER")
internal fun shouldRenderMediampVideoSurface(interactiveWindowResize: Boolean): Boolean =
    true
