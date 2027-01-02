package me.paxton.yanamix

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import java.io.File
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.withContext
import me.paxton.yanamix.appshell.DesktopWindowChromeContentTopPadding
import me.paxton.yanamix.appshell.DesktopWindowChromeOverlay
import me.paxton.yanamix.appshell.PlatformDiagnosticsConfig
import me.paxton.yanamix.appshell.PlayerBackendDiagnosticsConfig
import me.paxton.yanamix.appshell.YanamixApp
import me.paxton.yanamix.appshell.createYanamixApplication
import me.paxton.yanamix.data.dataRealServerModule
import me.paxton.yanamix.appshell.yanamixAppVersion
import me.paxton.yanamix.appshell.diagnostics.DesktopLibraryStartupProbe
import me.paxton.yanamix.appshell.diagnostics.LibraryStartupProbe
import me.paxton.yanamix.appshell.diagnostics.resolveDesktopLibraryStartupProbe
import me.paxton.yanamix.videoplayer.api.diagnostics.MpvLogStore
import me.paxton.yanamix.datasource.emby.embyDatasourceModule
import me.paxton.yanamix.danmaku.rememberDesktopDanmakuFrameSource
import me.paxton.yanamix.danmaku.DesktopDanmakuFrameSourceOwner
import me.paxton.yanamix.danmaku.ui.LocalDanmakuFrameSource
import me.paxton.yanamix.danmaku.ui.LocalDanmakuWidthPreparationResolver
import androidx.compose.ui.platform.LocalFontFamilyResolver
import me.paxton.yanamix.diagnostics.GC_CANDIDATE_MODE
import me.paxton.yanamix.diagnostics.GC_CAPTURE_PROFILE
import me.paxton.yanamix.diagnostics.GcCandidateCapture
import me.paxton.yanamix.diagnostics.UNIFIED_CAPTURE_DIR
import me.paxton.yanamix.appshell.LocalDiagnosticPlaybackScenario
import me.paxton.yanamix.diagnostics.DesktopPlaybackScenario
import me.paxton.yanamix.diagnostics.UnifiedCapture
import me.paxton.yanamix.diagnostics.StallTraceContext
import me.paxton.yanamix.diagnostics.StallTraceKind
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.CrashReporter
import me.paxton.yanamix.platform.api.logging.FileCrashReporter
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.logging.LogRedactor
import me.paxton.yanamix.platform.api.logging.PlatformLogResources
import me.paxton.yanamix.platform.api.logging.installUncaughtExceptionHandler
import me.paxton.yanamix.platform.api.logging.reportUncaughtCoroutineFailure
import me.paxton.yanamix.platform.desktop.DesktopAppPaths
import me.paxton.yanamix.platform.desktop.desktopPlatformModule
import me.paxton.yanamix.player.settingsDrivenMediaPlayerModule
import me.paxton.yanamix.ui.adaptive.InputMode
import me.paxton.yanamix.ui.adaptive.UiFormFactor
import me.paxton.yanamix.ui.foundation.shortcut.DesktopBackHandler
import me.paxton.yanamix.ui.foundation.shortcut.DesktopShortcutRegistry
import me.paxton.yanamix.ui.foundation.shortcut.LocalDesktopShortcutRegistry
import me.paxton.yanamix.videoplayer.api.MediaPlayer
import me.paxton.yanamix.videoplayer.backend.mediamp.MediampVideoSurface
import me.paxton.yanamix.window.CaptionRect
import me.paxton.yanamix.window.DesktopDetachedWindow
import me.paxton.yanamix.window.DesktopWindowGeometryStore
import me.paxton.yanamix.window.WindowsCaptionHitState
import me.paxton.yanamix.window.WindowsComposeFullscreenController
import me.paxton.yanamix.window.installWindowsCustomTitleBar
import me.paxton.yanamix.window.rememberDesktopAppIconPainter
import java.awt.Dimension
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.PrintStream
import java.util.concurrent.atomic.AtomicReference

private val DesktopMinimumWindowSize = Dimension(360, 480)
private val DesktopMinimumWindowDpSize = DpSize(360.dp, 480.dp)
private val DesktopDefaultWindowDpSize = DpSize(1280.dp, 800.dp)
private val DesktopLandscapeUiMinimumWidth = 600.dp
// 拖拽缩放会连续改 size；防抖后再写盘，关闭时再立刻落盘一次，避免丢最后一次尺寸。
private const val WindowSizePersistDebounceMs = 400L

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

fun main(args: Array<String>) {
    // Java 18+ 起 stdout.encoding 与 file.encoding 解耦：Windows 上标准输出/错误流默认仍按控制台代码页
    // （简体中文环境为 GBK/936）编码，即使 gradle.properties 设了 -Dfile.encoding=UTF-8 也不改变它。
    // DesktopAppLogger（println/System.err）与 WindowsMpvLogSink（System.err）输出中文时因此以 GBK 字节
    // 写出，被按 UTF-8 读取的日志消费端解成 U+FFFD（即「锟斤拷」乱码）。这里在进程入口显式把标准输出/
    // 错误重定向为 UTF-8，令日志中文可读、mpv 错误可被正常排查。仅改日志输出编码，不触碰任何数据/播放链路。
    System.setOut(PrintStream(FileOutputStream(FileDescriptor.out), true, "UTF-8"))
    System.setErr(PrintStream(FileOutputStream(FileDescriptor.err), true, "UTF-8"))
    if (portableMaintenanceRequested(args)) return managePortableProfile()
    prepareDesktopStorage()
    val desktopLogger = LateBoundAppLogger()
    System.getProperty(UNIFIED_CAPTURE_DIR)?.let { directory ->
        UnifiedCapture.start(java.nio.file.Path.of(directory), logger = desktopLogger).use {
            launchDesktopApp(startupProbe = null, exitProcessOnExit = false, desktopLogger = desktopLogger)
        }
        finishCaptureProcess(desktopLogger)
    }
    // Keep the default path free of JFR/JNA/management initialization. The explicit
    // candidate is verified and recorded before opening the actual application.
    if (System.getProperty(GC_CANDIDATE_MODE) != null || System.getProperty(GC_CAPTURE_PROFILE) != null) {
        GcCandidateCapture.runApplication(logger = desktopLogger) {
            launchDesktopApp(startupProbe = null, exitProcessOnExit = false, desktopLogger = desktopLogger)
        }
    }
    // 启动探针默认关闭：仅 yanamix.probe.libraryStartup=true 时创建，且必须显式给出 outputDir。
    // 关闭路径不读取 outputDir、不创建目录、不启动任何采样。
    val startupProbe = resolveDesktopLibraryStartupProbe()
    startupProbe?.marker("process-entry")
    var applicationFailure: Throwable? = null
    try {
        launchDesktopApp(startupProbe, desktopLogger = desktopLogger)
    } catch (failure: Throwable) {
        applicationFailure = failure
        throw failure
    } finally {
        exportStartupProbeOnce(startupProbe, applicationFailure)
    }
    // 探针模式等待 application 返回并完成导出后再退出，避免 Compose 提前结束进程。
    if (startupProbe != null) kotlin.system.exitProcess(0)
}

/**
 * 应用退出/取消/失败后恰导出一次。输出错误显式暴露：没有原始业务异常时原样抛出；有原始异常时
 * 作为 suppressed 附加，绝不覆盖或吞掉原异常，也不把导出失败伪造成成功。
 *
 * 写盘发生在 `application {}` 返回之后，不进入 Compose 回调或逐帧路径。
 */
private fun exportStartupProbeOnce(
    probe: DesktopLibraryStartupProbe?,
    applicationFailure: Throwable?,
) {
    if (probe == null) return
    val exportFailure = try {
        probe.exportOnce()
        null
    } catch (failure: Throwable) {
        failure
    }
    if (exportFailure != null) {
        if (applicationFailure != null) {
            applicationFailure.addSuppressed(exportFailure)
        } else {
            throw exportFailure
        }
    }
}

/**
 * A capture launch owns this JVM. Join the non-daemon frame CSV writers, then exit explicitly: capture
 * b81c2713 completed and closed its window, yet a second AWT-EventQueue created during shutdown and
 * AWT-Shutdown kept the process alive indefinitely (thread dump in that run). Remaining non-daemon
 * threads are reported, not hidden; why AWT started that queue is still unexplained.
 */
private fun finishCaptureProcess(logger: AppLogger? = null) {
    Thread.getAllStackTraces().keys.filter { it.name == "yanamix-danmaku-frame-trace-writer" }.forEach { it.join() }
    val lingering = Thread.getAllStackTraces().keys
        .filter { it.isAlive && !it.isDaemon && it !== Thread.currentThread() && it.name != "DestroyJavaVM" }
    if (lingering.isNotEmpty()) {
        logger?.log(
            LogLevel.Warning,
            "UnifiedCapture",
            "[Yanamix unified] non-daemon threads after capture close: " + lingering.joinToString { it.name },
        )
    }
    kotlin.system.exitProcess(0)
}

private fun launchDesktopApp(
    startupProbe: LibraryStartupProbe?,
    exitProcessOnExit: Boolean = startupProbe == null,
    desktopLogger: LateBoundAppLogger = LateBoundAppLogger(),
) {
    val playerDiskCacheDirectory = desktopDiskCacheDir()
    val earlyCrashReporter = FileCrashReporter(
        logsDirectory = DesktopAppPaths().logsDirectory,
        platformId = "desktop",
    )
    val crashReporterRef = AtomicReference<CrashReporter?>(earlyCrashReporter)
    val uncaughtHandlerHandle = installUncaughtExceptionHandler(
        crashReporter = earlyCrashReporter,
        platformId = "desktop",
    )
    val processScope = createDesktopProcessScope(
        logger = desktopLogger,
        crashReporterProvider = { crashReporterRef.get() },
    )
    val mpvLogStore = MpvLogStore(scope = processScope, redactor = LogRedactor::redact)
    val container = try {
        createYanamixApplication(
            platformModule = desktopPlatformModule(),
            dataModule = dataRealServerModule,
            datasourceModule = embyDatasourceModule(version = yanamixAppVersion),
            playerBackendModule = settingsDrivenMediaPlayerModule(
                diskCacheDir = playerDiskCacheDirectory,
                logSink = mpvLogStore,
            ),
            uiFormFactor = UiFormFactor.Desktop,
        )
    } catch (failure: Throwable) {
        processScope.cancel()
        throw failure
    }
    val logsDirectory = File(
        container.koin.get<me.paxton.yanamix.platform.api.PlatformServices>().fileSystem.directories.logs.value,
    )
    mpvLogStore.configureSnapshotDirectory(logsDirectory)
    container.koin.getOrNull<AppLogger>()?.let(desktopLogger::bind)
    desktopLogger.log(
        level = LogLevel.Info,
        tag = "DesktopMain",
        message = "Desktop application started (version=$yanamixAppVersion)",
        context = LogContext(
            operation = "app_startup",
            extras = mapOf("platform" to "desktop", "version" to yanamixAppVersion),
        ),
    )
    DesktopWindowGeometryStore.bindLogger(desktopLogger)
    val diCrashReporter = container.koin.get<CrashReporter>()
    crashReporterRef.set(diCrashReporter)
    uncaughtHandlerHandle.bindCrashReporter(diCrashReporter)
    uncaughtHandlerHandle.bindPlatformLogResources(container.koin.getOrNull<PlatformLogResources>())
    var applicationFailure: Throwable? = null
    try {
    // Return through finally before terminating the JVM so process resources are always closed.
    application(exitProcessOnExit = false) {
    // 启动前同步读取上次窗口尺寸；无有效记录时用桌面默认尺寸。
    val initialWindowSize = remember {
        DesktopWindowGeometryStore.loadSize(DesktopMinimumWindowDpSize) ?: DesktopDefaultWindowDpSize
    }
    val windowState = rememberWindowState(size = initialWindowSize)
    // 统一采集下的诊断自动播放（显式参数才存在）；普通启动为 null。
    val playbackScenario = remember { DesktopPlaybackScenario.fromSystemProperty(logger = desktopLogger) }
    var interactiveWindowResize by remember { mutableStateOf(false) }
    val danmakuFrameSourceOwner = remember { DesktopDanmakuFrameSourceOwner(logger = desktopLogger) }
    DisposableEffect(danmakuFrameSourceOwner) { onDispose { danmakuFrameSourceOwner.close() } }
    val desktopShortcutRegistry = remember { DesktopShortcutRegistry() }
    val appIcon = rememberDesktopAppIconPainter(logger = desktopLogger)
    val requestWindowClose: () -> Unit = {
        requestDesktopApplicationClose(
            requestDanmakuClose = danmakuFrameSourceOwner::requestClose,
            markCloseRequested = { StallTraceContext.mark(StallTraceKind.CloseRequested) },
            saveWindowSize = { DesktopWindowGeometryStore.saveSize(windowState.size) },
            exitApplication = ::exitApplication,
        )
    }
    // 保留标准（非 undecorated）窗口框架：让 DWM 继续提供最小化/最大化/还原动画、Aero Snap、
    // 阴影与原生边缘缩放；标题栏的隐藏与拖拽/缩放命中改由自定义窗口过程接管（见 ADR-0020）。
    Window(
        onCloseRequest = requestWindowClose,
        state = windowState,
        title = "Yanamix",
        icon = appIcon,
        onPreviewKeyEvent = { keyEvent -> desktopShortcutRegistry.dispatch(keyEvent) },
    ) {
        // The adaptive UI spec requires desktop to shrink to a half-screen portrait phone baseline.
        // Keeping the minimum width below the compact breakpoint lets Diagnostics verify Compact / PortraitUi.
        window.minimumSize = DesktopMinimumWindowSize

        DisposableEffect(window, desktopShortcutRegistry) {
            val focusResetListener = object : WindowAdapter() {
                override fun windowLostFocus(event: WindowEvent) {
                    desktopShortcutRegistry.resetPressedKeys()
                }
            }
            window.addWindowFocusListener(focusResetListener)
            onDispose {
                window.removeWindowFocusListener(focusResetListener)
                desktopShortcutRegistry.resetPressedKeys()
            }
        }

        if (StallTraceContext.isActive) {
            DisposableEffect(window) {
                val listener = object : WindowAdapter() {
                    override fun windowGainedFocus(event: WindowEvent) = StallTraceContext.mark(StallTraceKind.WindowFocus, true)
                    override fun windowLostFocus(event: WindowEvent) = StallTraceContext.mark(StallTraceKind.WindowFocus, false)
                }
                window.addWindowFocusListener(listener)
                StallTraceContext.mark(StallTraceKind.WindowFocus, window.isFocused)
                onDispose {
                    window.removeWindowFocusListener(listener)
                    StallTraceContext.mark(StallTraceKind.WindowCompositionDisposed)
                }
            }
        }

        // 尺寸变化防抖落盘：最大化时 Compose 仍保留还原用 size，下次启动以浮动窗口恢复该尺寸。
        LaunchedEffect(windowState) {
            snapshotFlow { windowState.size }
                .debounce(WindowSizePersistDebounceMs)
                .collectLatest { size ->
                    withContext(Dispatchers.IO) {
                        DesktopWindowGeometryStore.saveSize(size)
                    }
                }
        }

        val hitState = remember { WindowsCaptionHitState() }
        val customTitleBarActive = rememberCustomTitleBarActive(
            key = window,
            install = {
                installWindowsCustomTitleBar(
                    window = window,
                    hitState = hitState,
                    onInteractiveResizeChanged = { interactiveWindowResize = it },
                )
            },
            onInstallFailure = { failure -> reportCustomTitleBarInstallFailure(failure, desktopLogger) },
            onDisposeCleanup = { interactiveWindowResize = false },
        )

        val mediampFullscreenController = remember(window, windowState) {
            WindowsComposeFullscreenController(window, windowState)
        }
        DisposableEffect(mediampFullscreenController) {
            onDispose {
                if (mediampFullscreenController.isFullscreen) {
                    mediampFullscreenController.apply(false)
                }
            }
        }

        val playerBackendDiagnostics = remember {
            PlayerBackendDiagnosticsConfig.mediamp()
        }
        // 桌面 MediaMP 视频与控制层都在主窗口 Compose 树内。
        val playerVideoSurface: (@Composable (MediaPlayer, Modifier) -> Unit) =
            { player, modifier ->
                // MediaMP surface 必须在 WM_ENTERSIZEMOVE/WM_EXITSIZEMOVE 全程保持挂载：依赖侧会
                // 继续用既有 ring 出帧并缩放到当前 Canvas，尺寸稳定后才同步最终 ring，避免黑屏及逐帧重建。
                if (shouldRenderMediampVideoSurface(interactiveWindowResize)) {
                    MediampVideoSurface(player, modifier)
                }
            }
        // 使用非独占 Win32 无边框铺满，保留并恢复完整 WINDOWPLACEMENT。
        val onPlayerFullscreenChanged: (Boolean) -> Unit = { fullscreen ->
            StallTraceContext.mark(StallTraceKind.FullscreenRequested, fullscreen)
            mediampFullscreenController.apply(fullscreen)
        }
        val danmakuFrameSource = rememberDesktopDanmakuFrameSource(
            window, mainWindowContainsPlayer = true,
            logger = desktopLogger,
            owner = danmakuFrameSourceOwner,
        )
        // 场景结束后走与系统关闭相同的路径：先停帧源、保存窗口尺寸，再退出应用。
        playbackScenario?.closeApplication = requestWindowClose
        CompositionLocalProvider(
            LocalDanmakuFrameSource provides danmakuFrameSource,
            LocalDanmakuWidthPreparationResolver provides LocalFontFamilyResolver.current,
            LocalDiagnosticPlaybackScenario provides playbackScenario,
            LocalDesktopShortcutRegistry provides desktopShortcutRegistry,
        ) {
        val windowChromeOverlay: (@Composable () -> Unit)? = if (customTitleBarActive) {
            {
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
                    onClose = requestWindowClose,
                )
            }
        } else {
            null
        }
        YanamixApp(
            application = container,
            hasRealDataSource = true,
            playerBackendDiagnosticsConfig = playerBackendDiagnostics,
            startupProbe = startupProbe,
            playerDiskCacheDirectoryPath = playerDiskCacheDirectory,
            platformDiagnosticsConfig = PlatformDiagnosticsConfig.desktop(),
            inputMode = InputMode.Pointer,
            uiFormFactor = UiFormFactor.Desktop,
            windowContentTopPadding = resolveDesktopWindowContentTopPadding(customTitleBarActive),
            systemBackHandler = { enabled, onBack ->
                DesktopBackHandler(
                    dispatcher = desktopShortcutRegistry.backDispatcher,
                    enabled = enabled,
                    onBack = onBack,
                )
            },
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
            retainPlayerContentOnExit = true,
            // 独立窗口能力（ADR-0049）：桌面提供第二个原生窗口的承载，日志查看器据此可弹出独立窗口，
            // 使应用运行时能边操作边实时看日志。Android / TV 不传此参数，弹出入口整体不显示。
            detachedWindowRenderer = { spec -> DesktopDetachedWindow(spec, logger = desktopLogger) },
            // 日志查看器的第二个数据源：mpv 后端日志（与应用日志分开查看，不混入同一时间线）。
            mpvLogStore = mpvLogStore,
            windowOverlay = windowChromeOverlay,
        )
        }
    }
}
    } catch (failure: Throwable) {
        applicationFailure = failure
        throw failure
    } finally {
        runCatching {
            kotlinx.coroutines.runBlocking {
                mpvLogStore.flushSnapshotToDisk(logsDirectory)
            }
        }
        if (applicationFailure == null) {
            uncaughtHandlerHandle.restore()
            crashReporterRef.set(null)
        }
        processScope.cancel()
        desktopLogger.log(
            level = LogLevel.Info,
            tag = "DesktopMain",
            message = "Desktop application shutting down",
            context = LogContext(
                operation = "app_shutdown",
                extras = mapOf("platform" to "desktop"),
            ),
        )
        try {
            container.close()
        } catch (closeFailure: Throwable) {
            if (applicationFailure != null) applicationFailure.addSuppressed(closeFailure) else throw closeFailure
        }
    }
    if (exitProcessOnExit) kotlin.system.exitProcess(0)
}

/** MediaMP GPU 画布在 Windows 交互移动/缩放期间也必须保持挂载。 */
@Suppress("UNUSED_PARAMETER")
internal fun shouldRenderMediampVideoSurface(interactiveWindowResize: Boolean): Boolean =
    true

@Composable
internal fun rememberCustomTitleBarActive(
    key: Any?,
    install: () -> AutoCloseable?,
    onInstallFailure: (Throwable) -> Unit = { failure -> reportCustomTitleBarInstallFailure(failure, logger = null) },
    onDisposeCleanup: () -> Unit = {},
): Boolean {
    var customTitleBarActive by remember(key) { mutableStateOf(false) }
    DisposableEffect(key) {
        val handle = try {
            install()
        } catch (t: Throwable) {
            onInstallFailure(t)
            null
        }
        customTitleBarActive = handle != null
        onDispose {
            customTitleBarActive = false
            onDisposeCleanup()
            handle?.close()
        }
    }
    return customTitleBarActive
}

internal fun resolveDesktopWindowContentTopPadding(customTitleBarActive: Boolean) =
    if (customTitleBarActive) DesktopWindowChromeContentTopPadding else 0.dp

internal fun requestDesktopApplicationClose(
    requestDanmakuClose: (onComplete: () -> Unit) -> Unit,
    markCloseRequested: () -> Unit,
    saveWindowSize: () -> Unit,
    exitApplication: () -> Unit,
) {
    requestDanmakuClose {
        markCloseRequested()
        // 关闭前立即保存当前浮动尺寸，不依赖防抖定时器是否已触发。
        saveWindowSize()
        exitApplication()
    }
}

private fun reportCustomTitleBarInstallFailure(t: Throwable, logger: AppLogger? = null) {
    // 显式暴露失败原因而非静默吞掉：接管失败时窗口回退为系统标准标题栏（可见、可用），
    // 不伪造成功，也不让应用崩溃。
    logger?.log(
        LogLevel.Warning,
        "DesktopTitleBar",
        "安装 Windows 自定义标题栏失败，回退系统标题栏：${t.message}",
        cause = t,
    )
}

internal fun createDesktopProcessScope(
    dispatcher: CoroutineDispatcher = Dispatchers.Main,
    onFailure: ((Throwable) -> Unit)? = null,
    logger: AppLogger? = null,
    loggerProvider: () -> AppLogger? = { logger },
    crashReporterProvider: () -> CrashReporter? = { null },
): CoroutineScope {
    val failureHandler: (Throwable) -> Unit = onFailure ?: { failure ->
        reportUncaughtCoroutineFailure(
            logger = loggerProvider(),
            crashReporter = crashReporterProvider(),
            tag = "DesktopProcessScope",
            source = "desktop_process_scope",
            message = "Uncaught failure in desktop process scope: ${failure::class.simpleName}: ${failure.message}",
            cause = failure,
        )
    }
    val exceptionHandler = CoroutineExceptionHandler { _, failure ->
        if (failure !is CancellationException) {
            failureHandler(failure)
        }
    }
    return CoroutineScope(SupervisorJob() + dispatcher + exceptionHandler)
}

/**
 * Late-bound [AppLogger] delegate for desktop process-level components created before Koin starts.
 * Buffers early log records up to a bounded cap and replays them in order once [bind] attaches
 * the DI-managed [AppLogger].
 */
internal class LateBoundAppLogger : AppLogger {
    private data class PendingRecord(
        val level: LogLevel,
        val tag: String,
        val message: String,
        val cause: Throwable?,
        val context: LogContext?,
    )

    private val delegate = AtomicReference<AppLogger?>(null)
    private val pendingLock = Any()
    private val pending = ArrayList<PendingRecord>()

    fun bind(logger: AppLogger) {
        val toFlush: List<PendingRecord>
        synchronized(pendingLock) {
            delegate.set(logger)
            toFlush = if (pending.isEmpty()) emptyList() else pending.toList().also { pending.clear() }
        }
        toFlush.forEach { record ->
            logger.log(record.level, record.tag, record.message, record.cause, record.context)
        }
    }

    override fun log(
        level: LogLevel,
        tag: String,
        message: String,
        cause: Throwable?,
        context: LogContext?,
    ) {
        delegate.get()?.let { target ->
            target.log(level, tag, message, cause, context)
            return
        }
        synchronized(pendingLock) {
            val target = delegate.get()
            if (target != null) {
                target.log(level, tag, message, cause, context)
            } else if (pending.size < MaxPendingRecords) {
                pending += PendingRecord(level, tag, message, cause, context)
            }
        }
    }

    private companion object {
        const val MaxPendingRecords = 64
    }
}
