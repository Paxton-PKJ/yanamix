package me.paxton.yanamix.window

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.WindowState
import androidx.compose.ui.window.rememberWindowState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.withContext
import me.paxton.yanamix.appshell.DetachedWindowSpec
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.ui.foundation.component.AppSnackbarHost
import me.paxton.yanamix.ui.foundation.component.AppSnackbarManager
import me.paxton.yanamix.ui.foundation.component.LocalAppSnackbarManager
import me.paxton.yanamix.ui.foundation.theme.spacingM
import java.awt.Dimension

private val DetachedWindowMinimumSize = Dimension(420, 320)
private val DetachedWindowMinimumDpSize = DpSize(420.dp, 320.dp)
private val DetachedWindowDefaultDpSize = DpSize(720.dp, 900.dp)

// 拖拽缩放/移动会连续改 size/position；防抖后再写盘，离开组合时再落盘一次，避免丢最后一次几何。
// 与主窗口 WindowSizePersistDebounceMs 同口径。
private const val DetachedWindowGeometryPersistDebounceMs = 400L

/**
 * 桌面端独立窗口渲染器（ADR-0049）：把 app-shell 下发的 [DetachedWindowSpec] 承载到第二个原生窗口。
 *
 * 本函数在**主窗口组合树内部**被调用，因此其 content 自动继承同一 Koin 容器与调用点的 CompositionLocal
 * （`DesktopPlayerOverlayWindow` 已验证的既有范式）。窗口生命周期由 app-shell 的状态驱动：状态置否即本
 * Composable 离开组合，窗口随之销毁——故主窗口退出时独立窗口必然一并关闭，无需额外挂钩。
 *
 * 置顶用 Compose 的 `alwaysOnTop` 参数而非 JNA：该参数即映射到 AWT `Window.setAlwaysOnTop`，无需自定义
 * 窗口过程。本窗口是普通的带系统标题栏窗口（与主窗口的自定义标题栏不同）——独立日志窗口是工具窗口，
 * 保留系统标题栏即可获得原生拖拽/缩放/最大化，无须再接管 WindowProc。
 */
@Composable
internal fun DesktopDetachedWindow(
    spec: DetachedWindowSpec,
    logger: AppLogger? = null,
) {
    val geometryKey = DesktopWindowGeometryStore.LogViewerWindowKey
    // 启动前同步读取上次几何（一次文件读取取回尺寸与位置）；无有效记录时用默认尺寸 + 平台默认摆位。
    val initialGeometry = remember {
        DesktopWindowGeometryStore.loadGeometry(DetachedWindowMinimumDpSize, geometryKey)
    }
    val windowState = rememberWindowState(
        size = initialGeometry.first ?: DetachedWindowDefaultDpSize,
        position = initialGeometry.second
            ?.let { (x, y) -> WindowPosition(x.dp, y.dp) }
            ?: WindowPosition.PlatformDefault,
    )

    val appIcon = rememberDesktopAppIconPainter(logger = logger)

    Window(
        onCloseRequest = {
            // 不在此落盘：关窗必然紧接着让本 Composable 离开组合，由下面的 onDispose 统一写一次。
            // 两处都写会在每一次正常关窗时产生两个并发写入方（见 persistGeometry 的 IO 作用域），
            // 对同一文件做两轮读改写，纯属自找竞争。
            spec.onCloseRequest()
        },
        state = windowState,
        title = spec.title,
        icon = appIcon,
        alwaysOnTop = spec.alwaysOnTop,
    ) {
        window.minimumSize = DetachedWindowMinimumSize

        // 几何变化防抖落盘：下次弹出该窗口时恢复到用户上次摆放的尺寸与位置。
        LaunchedEffect(windowState) {
            snapshotFlow { Triple(windowState.size, windowState.position, windowState.placement) }
                .debounce(DetachedWindowGeometryPersistDebounceMs)
                .collectLatest { (size, position, placement) ->
                    // 只记浮动态几何。最大化时 Compose 会把最大化后的实际位置写进 position，Windows 上
                    // 那是负坐标（如 -8,-8，源于不可见的缩放边框）；存下它，下次以非最大化尺寸摆到 (-8,-8)
                    // 会有一角落在屏幕外，而 store 刻意不做越界钳制（见其 loadPosition 注释）。
                    if (placement != WindowPlacement.Floating) return@collectLatest
                    withContext(Dispatchers.IO) {
                        DesktopWindowGeometryStore.saveGeometry(size, position, geometryKey)
                    }
                }
        }

        // 离开组合时落盘——这是唯一的落盘点，覆盖全部三条退出路径：用户点本窗口的 X（onCloseRequest 只置
        // 状态，随后本 Composable 即离开组合）、主窗口关闭走 exitApplication（直接拆掉 application 作用域、
        // 连带 dispose 本窗口，**不**经过 onCloseRequest）、以及「收回」（app-shell 置 detached=false）。
        // 若只靠上面的防抖，用户拖动/缩放后 400ms 内退出应用或收回窗口，这次几何就静默丢了。
        DisposableEffect(windowState) {
            onDispose {
                persistGeometry(windowState)
            }
        }

        // 聚焦请求：app-shell 每次希望置前就自增计数（如已弹出时用户又点了设置页入口）。
        // 首次组合也会触发一次，正好让新弹出的窗口取得焦点。
        LaunchedEffect(spec.focusRequest) {
            // 必须先解除最小化：toFront()/requestFocus() 对已最小化的窗口无效（实测状态仍为 ICONIFIED，
            // 屏幕上毫无反应）。而此时主窗口内的日志页已出栈、设置页入口又改为「聚焦已有窗口」，
            // 若聚焦不生效，用户除了去任务栏找就再没有回到日志的入口。
            windowState.isMinimized = false
            window.toFront()
            window.requestFocus()
        }

        DesktopDetachedWindowContent(spec = spec)
    }
}

@Composable
internal fun DesktopDetachedWindowContent(spec: DetachedWindowSpec) {
    val windowSnackbarManager = remember { AppSnackbarManager() }
    CompositionLocalProvider(LocalAppSnackbarManager provides windowSnackbarManager) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .onKeyEvent { event ->
                    event.type == KeyEventType.KeyDown &&
                        event.key == Key.Escape &&
                        windowSnackbarManager.tryDismissCurrent()
                },
        ) {
            spec.content()
            AppSnackbarHost(
                manager = windowSnackbarManager,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = spacingM, vertical = spacingM),
            )
        }
    }
}

/**
 * 落盘当前几何。
 *
 * **同步**执行而非丢给 IO 协程：本函数的调用点是 `onDispose`，而 Compose 的 `application {}` 在其
 * `awaitApplication` 返回后紧接着调 `System.exit(0)`。异步写盘跑在守护线程上，会稳定输在这场竞速里
 * （实测 6 次运行 0 次写成功），`NonCancellable` 只防协程取消、防不了 JVM 直接退出。
 * 这是个几行的 properties 文件，同步写的代价可以忽略。
 */
private fun persistGeometry(windowState: WindowState) {
    // 只记浮动态，理由同上面的防抖分支。
    if (windowState.placement != WindowPlacement.Floating) return
    DesktopWindowGeometryStore.saveGeometry(
        windowState.size,
        windowState.position,
        DesktopWindowGeometryStore.LogViewerWindowKey,
    )
}
