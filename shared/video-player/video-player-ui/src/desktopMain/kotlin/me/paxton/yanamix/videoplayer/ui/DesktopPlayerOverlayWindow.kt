package me.paxton.yanamix.videoplayer.ui

import kotlin.time.Duration
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.WindowState
import com.sun.jna.CallbackReference
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.BaseTSD.LONG_PTR
import com.sun.jna.platform.win32.WinDef
import com.sun.jna.platform.win32.WinUser
import java.awt.Component
import java.awt.EventQueue
import java.lang.reflect.Field
import java.lang.reflect.Method
import javax.swing.JFrame
import javax.swing.Timer
import kotlin.coroutines.CoroutineContext
import me.paxton.yanamix.videoplayer.api.PlaybackSpeed
import me.paxton.yanamix.videoplayer.api.PlayerAudioTrack
import me.paxton.yanamix.videoplayer.api.PlayerBufferingState
import me.paxton.yanamix.videoplayer.api.PlayerError
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.api.PlayerSubtitleTrack
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.PlayerVideoTrack
import me.paxton.yanamix.videoplayer.api.SelectedTrackState
import me.paxton.yanamix.videoplayer.ui.platform.Gdi32Ext
import me.paxton.yanamix.videoplayer.ui.platform.MainWindowProc
import me.paxton.yanamix.videoplayer.ui.platform.OverlayWindowProc
import me.paxton.yanamix.videoplayer.ui.platform.User32Ext
import me.paxton.yanamix.videoplayer.ui.platform.classifyOverlayResizeEdges
import me.paxton.yanamix.videoplayer.ui.platform.computeOverlayExternalDelta
import me.paxton.yanamix.videoplayer.ui.platform.computeOwnerResizeRect

internal class OverlayWindowHandlesRef {
    var overlayHwnd: WinDef.HWND? by mutableStateOf(null)
        private set
    var overlayOriginalOwner: WinDef.HWND? by mutableStateOf(null)
        private set
    var onSyncDisable: (() -> Unit)? by mutableStateOf(null)
        private set
    var onSyncEnable: (() -> Unit)? by mutableStateOf(null)
        private set

    internal fun set(
        overlayHwnd: WinDef.HWND,
        overlayOriginalOwner: WinDef.HWND,
        onSyncDisable: () -> Unit,
        onSyncEnable: () -> Unit,
    ) {
        this.overlayHwnd = overlayHwnd
        this.overlayOriginalOwner = overlayOriginalOwner
        this.onSyncDisable = onSyncDisable
        this.onSyncEnable = onSyncEnable
    }

    internal fun clear() {
        overlayHwnd = null
        overlayOriginalOwner = null
        onSyncDisable = null
        onSyncEnable = null
    }
}

@Composable
internal fun DesktopPlayerOverlayWindow(
    ownerWindow: java.awt.Window,
    contentBounds: PlayerContentBounds,
    state: PlayerState,
    position: PlayerPosition,
    buffering: PlayerBufferingState,
    tracks: PlayerTracks,
    selected: SelectedTrackState,
    sources: List<PlayerMediaSource>,
    commandError: PlayerError?,
    hasRenderedFirstFrame: Boolean,
    onPlayPause: () -> Unit,
    onSeek: (kotlin.time.Duration) -> Unit,
    onStop: () -> Unit,
    onExit: () -> Unit,
    onVideoSelected: (PlayerVideoTrack) -> Unit,
    onAudioSelected: (PlayerAudioTrack) -> Unit,
    onSubtitleSelected: (PlayerSubtitleTrack?) -> Unit,
    onSourceSelected: (PlayerMediaSource) -> Unit,
    onToggleStats: (() -> Unit)?,
    isFullscreen: Boolean,
    onToggleFullscreen: (() -> Unit)?,
    logoUrl: String?,
    episodeLabel: String?,
    showEpisodeNavigation: Boolean,
    onPlayPrevious: (() -> Unit)?,
    onPlayNext: (() -> Unit)?,
    episodeContext: me.paxton.yanamix.videoplayer.api.PlayerEpisodeContext? = null,
    mediaTitle: String? = null,
    onPlayEpisode: ((String) -> Unit)? = null,
    danmakuContent: (@Composable () -> Unit)? = null,
    danmakuPanelContent: (@Composable () -> Unit)? = null,
    danmakuIconState: PlayerDanmakuIconState = PlayerDanmakuIconState.EnabledUnmatched,
    interactionOptions: PlayerOverlayInteractionOptions = PlayerOverlayInteractionOptions(),
    seekPreviewImageUrl: (suspend (Duration) -> String?)? = null,
    currentSpeed: PlaybackSpeed = PlaybackSpeed.Normal,
    onSpeedSelected: ((Float) -> Unit)? = null,
    onScreenshot: (() -> Unit)? = null,
    screenshotEnabled: Boolean = true,
    // 页面会话锁态与锁入口（见 PlayerOverlayContent）；必填锁态。
    pageLock: PlayerPageLockState,
    onRequestLock: (() -> Unit)? = null,
    overlayHandlesRef: OverlayWindowHandlesRef? = null,
) {
    // child window 路径保持本层收值；转成稳定 provider 交给控制层，读取仍落在控制层的可见控件条作用域内。
    val positionState = rememberUpdatedState(position)
    val positionProvider: () -> PlayerPosition = remember { { positionState.value } }
    val overlayWindowState = remember {
        WindowState(
            position = WindowPosition.PlatformDefault,
            width = 800.dp,
            height = 600.dp,
        )
    }
    var installation by remember { mutableStateOf<PlayerOverlayWindowInstallation?>(null) }
    var rebuildToken by remember { mutableIntStateOf(0) }
    val probeSession = if (PROBE_ENABLED) {
        remember { PlayerOverlayProbeSession() }
    } else {
        null
    }

    DisposableEffect(installation, contentBounds) {
        installation?.syncBounds(contentBounds)
        onDispose { }
    }

    // Reveal the overlay only after its fullscreen content has laid out. enter() positions the
    // overlay HWND fullscreen-sized but hidden (and disables sync), because the overlay content
    // Box only switches to fillMaxSize once the async isFullscreen state recomposes. Showing it
    // before that would flash embedded-size controls at the top-left for a frame. withFrameNanos
    // returns after Compose has laid out the new (fullscreen) content for the upcoming frame, so
    // by the time we ShowWindow the controls already occupy the full monitor.
    LaunchedEffect(isFullscreen, installation) {
        if (isFullscreen && installation != null) {
            val overlayHwnd = overlayHandlesRef?.overlayHwnd
            if (overlayHwnd != null) {
                withFrameNanos { }
                User32Ext.INSTANCE.ShowWindow(overlayHwnd, User32Ext.SW_SHOWNOACTIVATE)
            }
        }
    }

    Window(
        onCloseRequest = { /* Overlay follows the player page lifecycle. */ },
        transparent = true,
        undecorated = true,
        resizable = false,
        state = overlayWindowState,
        title = "Player Overlay",
    ) {
        DisposableEffect(ownerWindow, rebuildToken) {
            val overlayFrame = window as? JFrame
            val ownerHwnd = WinDef.HWND(Native.getWindowPointer(ownerWindow))
            val overlayHwnd = overlayFrame?.let { WinDef.HWND(Native.getWindowPointer(it)) }
            val inst = if (overlayFrame != null && overlayHwnd != null) {
                setupOverlayWindow(
                    ownerHwnd = ownerHwnd,
                    overlayHwnd = overlayHwnd,
                    overlayFrame = overlayFrame,
                    initialBounds = contentBounds,
                    probeSession = probeSession,
                    requestRebuild = { rebuildToken += 1 },
                )
            } else {
                null
            }
            installation = inst
            if (inst != null && overlayHwnd != null) {
                overlayHandlesRef?.set(
                    overlayHwnd = overlayHwnd,
                    overlayOriginalOwner = ownerHwnd,
                    onSyncDisable = { inst.disableSync() },
                    onSyncEnable = { inst.enableSync() },
                )
            }

            onDispose {
                overlayHandlesRef?.clear()
                installation?.close()
                installation = null
            }
        }

        val overlayContent: @Composable () -> Unit = {
            DesktopPlayerOverlayViewport(contentBounds, isFullscreen, hasRenderedFirstFrame) {
                // 弹幕层在锁定时继续绘制，控制器与时钟保持挂载。
                danmakuContent?.let { content ->
                    Box(Modifier.fillMaxSize()) { content() }
                }
                PlayerOverlayContent(
                    state = state,
                    positionProvider = positionProvider,
                    buffering = buffering,
                    tracks = tracks,
                    selected = selected,
                    sources = sources,
                    commandError = commandError,
                    onPlayPause = onPlayPause,
                    onSeek = onSeek,
                    onStop = onStop,
                    onExit = onExit,
                    onVideoSelected = onVideoSelected,
                    onAudioSelected = onAudioSelected,
                    onSubtitleSelected = onSubtitleSelected,
                    onSourceSelected = onSourceSelected,
                    onToggleStats = onToggleStats,
                    isFullscreen = isFullscreen,
                    onToggleFullscreen = onToggleFullscreen,
                    logoUrl = logoUrl,
                    episodeLabel = episodeLabel,
                    showEpisodeNavigation = showEpisodeNavigation,
                    onPlayPrevious = onPlayPrevious,
                    onPlayNext = onPlayNext,
                    episodeContext = episodeContext,
                    mediaTitle = mediaTitle,
                    onPlayEpisode = onPlayEpisode,
                    danmakuPanelContent = danmakuPanelContent,
                    danmakuIconState = danmakuIconState,
                    interactionOptions = interactionOptions,
                    seekPreviewImageUrl = seekPreviewImageUrl,
                    currentSpeed = currentSpeed,
                    onSpeedSelected = onSpeedSelected,
                    onScreenshot = onScreenshot,
                    screenshotEnabled = screenshotEnabled,
                    pageLock = pageLock,
                    onRequestLock = onRequestLock,
                )
            }
        }
        if (probeSession != null) {
            PlayerOverlayProbeRoot(
                probeSession = probeSession,
                content = overlayContent,
            )
        } else {
            overlayContent()
        }
    }
}

@Composable
private fun DesktopPlayerOverlayViewport(
    bounds: PlayerContentBounds,
    isFullscreen: Boolean,
    hasRenderedFirstFrame: Boolean,
    content: @Composable () -> Unit,
) {
    if (!isFullscreen && !bounds.isUsable) return
    val density = LocalDensity.current
    Box(
        modifier = (if (isFullscreen) {
            Modifier.fillMaxSize()
        } else {
            Modifier
                .width(with(density) { bounds.widthPx.toDp() })
                .height(with(density) { bounds.heightPx.toDp() })
        }).maskUntilFirstFrame(hasRenderedFirstFrame),
    ) {
        content()
    }
}

/**
 * Opaque-black the overlay viewport until the backend reports the first rendered frame, then go fully
 * transparent so the video shows. Covers two same-root symptoms:
 *
 * - **Fullscreen enter**: mpv's `--wid` d3d11 swapchain is still sized to the embedded bind size and
 *   renders that stale box into the top-left of the fullscreen canvas — invisible to every Win32 API
 *   and composited above the canvas GDI, so no window resize or GDI repaint can cover it.
 * - **Windowed start**: mpv (desktop `force-window=no`) paints nothing to the `--wid` canvas for the
 *   ~1-2s load window, so Windows shows the window-class default white brush. A `WM_ERASEBKGND` black
 *   fill fires only once (early, before the canvas reaches final geometry) and cannot cover the whole
 *   load window — proven by diagnostics. The overlay is the one layer continuously composited above the
 *   canvas, so masking here is the reliable cover for both cases.
 *
 * Keyed on the first-frame signal, NOT the player state: mpv reports Playing at file-loaded — before
 * its video output is reconfigured — so a state-based gate would lift the mask while the stale/white
 * surface is still on screen.
 */
private fun Modifier.maskUntilFirstFrame(
    hasRenderedFirstFrame: Boolean,
): Modifier = if (!hasRenderedFirstFrame) {
    background(Color.Black)
} else {
    this
}

private fun setupOverlayWindow(
    ownerHwnd: WinDef.HWND,
    overlayHwnd: WinDef.HWND,
    overlayFrame: JFrame,
    initialBounds: PlayerContentBounds,
    probeSession: PlayerOverlayProbeSession?,
    requestRebuild: () -> Unit,
): PlayerOverlayWindowInstallation {
    require(EventQueue.isDispatchThread()) { "setupOverlayWindow must be called on AWT EDT" }

    probeSession?.resetForOverlay(overlayFrame)
    val composeSizeBridge = OverlayComposeSizeBridge.createOrNull(overlayFrame, probeSession)
    val preallocatedSizeResult = resolvePreallocatedOverlaySize(probeSession)
    val viewportState = PlayerOverlayViewportState(initialBounds.takeIf { it.isUsable })

    val ownerPointerValue = Pointer.nativeValue(ownerHwnd.pointer)
    val originalOwner = User32Ext.INSTANCE.GetWindowLongPtrA(overlayHwnd, User32Ext.GWL_HWNDPARENT)
    User32Ext.INSTANCE.SetWindowLongPtrA(
        overlayHwnd,
        User32Ext.GWL_HWNDPARENT,
        LONG_PTR(ownerPointerValue),
    )

    val exStyle = User32Ext.INSTANCE.GetWindowLongPtrA(overlayHwnd, User32Ext.GWL_EXSTYLE)
    User32Ext.INSTANCE.SetWindowLongPtrA(
        overlayHwnd,
        User32Ext.GWL_EXSTYLE,
        LONG_PTR(exStyle.toLong() or User32Ext.WS_EX_NOACTIVATE.toLong()),
    )

    val style = User32Ext.INSTANCE.GetWindowLongPtrA(overlayHwnd, User32Ext.GWL_STYLE)
    val nonResizableStyle = style.toLong() and User32Ext.WS_THICKFRAME.toLong().inv() and
        User32Ext.WS_CAPTION.toLong().inv()
    User32Ext.INSTANCE.SetWindowLongPtrA(
        overlayHwnd,
        User32Ext.GWL_STYLE,
        LONG_PTR(nonResizableStyle),
    )
    User32Ext.INSTANCE.ShowWindow(overlayHwnd, User32Ext.SW_HIDE)

    val selfSyncGuard = me.paxton.yanamix.videoplayer.ui.platform.OverlaySelfSyncGuard()
    val sync = PlayerOverlayWindowSync(
        ownerHwnd,
        overlayHwnd,
        probeSession,
        composeSizeBridge,
        preallocatedSizeResult.size,
        viewportState,
        requestRebuild,
        selfSyncGuard,
    )
    val originalOverlayProc = User32Ext.INSTANCE.GetWindowLongPtrA(overlayHwnd, User32Ext.GWL_WNDPROC)
    val overlayProc = OverlayWindowProc(
        originalProc = originalOverlayProc,
        probeSession = probeSession,
        viewportState = viewportState,
        selfSyncGuard = selfSyncGuard,
        onExternalOverlayFrame = { nx, ny, nw, nh, cx, cy, cw, ch, hasMove, hasSize ->
            sync.onExternalOverlayFrame(nx, ny, nw, nh, cx, cy, cw, ch, hasMove, hasSize)
        },
    )
    User32Ext.INSTANCE.SetWindowLongPtrA(
        overlayHwnd,
        User32Ext.GWL_WNDPROC,
        LONG_PTR(Pointer.nativeValue(CallbackReference.getFunctionPointer(overlayProc))),
    )

    val originalOwnerProc = User32Ext.INSTANCE.GetWindowLongPtrA(ownerHwnd, User32Ext.GWL_WNDPROC)
    val mainProc = MainWindowProc(originalOwnerProc, sync)
    User32Ext.INSTANCE.SetWindowLongPtrA(
        ownerHwnd,
        User32Ext.GWL_WNDPROC,
        LONG_PTR(Pointer.nativeValue(CallbackReference.getFunctionPointer(mainProc))),
    )
    sync.syncInitialBounds(initialBounds)

    return PlayerOverlayWindowInstallation(
        ownerHwnd = ownerHwnd,
        overlayHwnd = overlayHwnd,
        originalOwner = originalOwner,
        originalOwnerProc = originalOwnerProc,
        originalOverlayProc = originalOverlayProc,
        overlayProc = overlayProc,
        mainProc = mainProc,
        composeSizeBridge = composeSizeBridge,
        sync = sync,
    )
}

internal class PlayerOverlayViewportState(
    initialViewport: PlayerContentBounds? = null,
) {
    @Volatile
    var viewport: PlayerContentBounds? = initialViewport
        private set

    fun update(viewport: PlayerContentBounds?) {
        this.viewport = viewport?.takeIf { it.isUsable }
    }
}

private class PlayerOverlayWindowInstallation(
    private val ownerHwnd: WinDef.HWND,
    private val overlayHwnd: WinDef.HWND,
    private val originalOwner: LONG_PTR,
    private val originalOwnerProc: LONG_PTR,
    private val originalOverlayProc: LONG_PTR,
    @Suppress("unused") private val overlayProc: OverlayWindowProc,
    @Suppress("unused") private val mainProc: MainWindowProc,
    @Suppress("unused") private val composeSizeBridge: OverlayComposeSizeBridge?,
    private val sync: PlayerOverlayWindowSync,
) : AutoCloseable {
    fun syncBounds(bounds: PlayerContentBounds) {
        sync.syncBounds(bounds)
    }

    fun disableSync() {
        sync.disable()
    }

    fun enableSync() {
        sync.enable()
    }

    override fun close() {
        require(EventQueue.isDispatchThread()) { "PlayerOverlayWindowInstallation.close must be called on AWT EDT" }
        sync.close()
        User32Ext.INSTANCE.SetWindowLongPtrA(ownerHwnd, User32Ext.GWL_WNDPROC, originalOwnerProc)
        User32Ext.INSTANCE.SetWindowLongPtrA(overlayHwnd, User32Ext.GWL_WNDPROC, originalOverlayProc)
        User32Ext.INSTANCE.SetWindowLongPtrA(overlayHwnd, User32Ext.GWL_HWNDPARENT, originalOwner)
    }
}

internal class PlayerOverlayWindowSync(
    private val ownerHwnd: WinDef.HWND,
    private val overlayHwnd: WinDef.HWND,
    private val probeSession: PlayerOverlayProbeSession?,
    private val composeSizeBridge: OverlayComposeSizeBridge?,
    private val preallocatedSize: PlayerOverlayPreallocatedSize,
    private val viewportState: PlayerOverlayViewportState,
    private val requestRebuild: () -> Unit,
    private val selfSyncGuard: me.paxton.yanamix.videoplayer.ui.platform.OverlaySelfSyncGuard,
) {
    @Volatile
    private var lastBounds: PlayerContentBounds? = null

    @Volatile
    private var syncPending: Boolean = false

    @Volatile
    private var isDragging: Boolean = false

    @Volatile
    private var disabled: Boolean = false

    // 外部拖动区间（AltSnap 等）：ADR-0034 v3/v5。区间内**冻结全部 sync**（overlay 与主窗口互不同步），
    // overlay 由外部工具放行驱动、真实变化；每帧 `delta = AltSnap 目标 − overlay 当前旧 rect` 平行施加到
    // 主窗口（净增量，永不累加）。区间由「overlay 首个外部几何帧」开启、「鼠标键松开」（物理真值，不依赖
    // AltSnap 消息，天然自愈）关闭并权威对齐。
    @Volatile
    private var externalDragActive: Boolean = false

    // 缩放会话（ADR-0034 v6）：AltSnap 对 overlay 大画布判错缩放边/幅度，故缩放帧不信其 WINDOWPOS，改用
    // 光标 vs 可见视频区自判边 + 光标 1:1 位移驱动主窗口。首个缩放帧锁定边和光标起点，之后每帧用光标位移算。
    @Volatile
    private var resizeSessionActive: Boolean = false

    @Volatile
    private var resizeEdgeLeft: Boolean = false

    @Volatile
    private var resizeEdgeRight: Boolean = false

    @Volatile
    private var resizeEdgeTop: Boolean = false

    @Volatile
    private var resizeEdgeBottom: Boolean = false

    @Volatile
    private var resizeCursorStartX: Int = 0

    @Volatile
    private var resizeCursorStartY: Int = 0

    @Volatile
    private var resizeOwnerStartX: Int = 0

    @Volatile
    private var resizeOwnerStartY: Int = 0

    @Volatile
    private var resizeOwnerStartW: Int = 0

    @Volatile
    private var resizeOwnerStartH: Int = 0

    // 仅区间内运行：轮询鼠标键是否已松开（拖动一定按住鼠标，松开＝拖动结束）。
    private val externalDragEndPollTimer = Timer(EXTERNAL_DRAG_POLL_INTERVAL_MS) {
        if (!isAnyMouseButtonDown()) endExternalDrag()
    }.apply {
        isRepeats = true
        setCoalesce(true)
    }

    /**
     * overlay WndProc 每帧回调（外部工具改 overlay 几何且非本应用 sync）。返回追加到 WINDOWPOS.flags 的位：
     * 全屏→`SWP_NOMOVE|SWP_NOSIZE` 否决钉住；否则 0 放行 overlay 真实变化。副作用：首帧开区间（冻结 sync +
     * 快照上一帧 rect + 启动鼠标松开轮询），每帧算帧间 delta 平行驱动主窗口、更新上一帧 rect。
     *
     * 本方法在 overlay WndProc 的 AWT-Windows 原生线程执行；`SetWindowPos`、`GetAsyncKeyState` 直接调用无需
     * 切 EDT，但 Swing `Timer` 的 start/stop 需在 EDT，故经 `EventQueue.invokeLater`。
     */
    fun onExternalOverlayFrame(
        newX: Int, newY: Int, newW: Int, newH: Int,
        curX: Int, curY: Int, curW: Int, curH: Int,
        hasMove: Boolean, hasSize: Boolean,
    ): Int {
        // 全屏期间放行、不介入（见 ADR-0034 v6.2）。桌面全屏走独立的 FullscreenTransition：把 mpv canvas
        // reparent 到桌面、overlay re-own 到 canvas，并在 overlay 上再叠一层 FullscreenOverlaySubclass（本
        // OverlayWindowProc 成为其 originalProc）。全屏进入时该转换用 SetWindowPos(overlay, 显示器 rect)（无
        // NOMOVE/NOSIZE）把 overlay 铺满，并把「我方帧」forward 给本 proc。若不放行，本方法会把这帧误判为
        // 「AltSnap 缩放」→ handleExternalResizeFrame + 返回 SWP_NOMOVE|SWP_NOSIZE 否决全屏定位 → overlay 尺寸
        // 错乱「部分消失」。且 `fullscreen` 判据读主窗口 WS_THICKFRAME，canvas-reparent 全屏下主窗口仍有该样式
        // → 误判为窗口化拖动，连全屏钉住也不生效。`disabled` 由全屏进入 onSyncDisable() 置位、退出 onSyncEnable()
        // 清除，与本实例同源，覆盖整个全屏会话，是最干净的抑制信号。
        if (disabled) return 0

        // 用户正常拖/缩**主窗口**时放行、不介入（见 ADR-0034 v6.3）。主窗口是 overlay 的 owner，Win32 改
        // owner 几何会同步连带给 owned overlay 发 WM_WINDOWPOSCHANGING（寄生帧）。该寄生帧 !guard.active，若
        // 不放行会被误判为「AltSnap 拖 overlay」→ 开 externalDragActive 区间冻结全部 sync → overlay 拖动中不
        // 跟随、只在松手才 sync。isDragging 由主窗口 WM_ENTERSIZEMOVE（在寄生帧之前）置位、WM_EXITSIZEMOVE
        // 清除，恰好覆盖「用户正常拖主窗口」全程；此时放行让既有 MainWindowProc→onOwnerWindowPosChanged→sync
        // 正常跟随。AltSnap 直接拖 overlay 时主窗口不进 sizemove 循环、isDragging=false，不受影响。
        if (isDragging) return 0

        val fullscreen = !ownerWindowHasResizableFrame(ownerHwnd)

        if (!externalDragActive) {
            // 开区间：冻结全部 sync + 启动鼠标松开轮询。无需快照——delta 每帧现读 overlay 当前旧 rect 作基准。
            externalDragActive = true
            startExternalDragPolling()
        }

        if (fullscreen) {
            return User32Ext.SWP_NOMOVE or User32Ext.SWP_NOSIZE
        }

        // 缩放帧（WINDOWPOS 改尺寸）：AltSnap 按 overlay 大画布判错缩放边和幅度（见 ADR-0034 v6 / Overlay
        // ExternalPos）。改用光标 vs 可见视频区自判边 + 光标 1:1 位移驱动主窗口对应边，并**否决 overlay 自身
        // 几何**（不触发 Skiko 动态 resize 崩溃）。返回 SWP_NOMOVE|SWP_NOSIZE 让 overlay 不动，靠区间结束 sync 归位。
        if (hasSize) {
            handleExternalResizeFrame()
            return User32Ext.SWP_NOMOVE or User32Ext.SWP_NOSIZE
        }

        // 移动帧（WINDOWPOS 只改位置）：AltSnap 用绝对定位 pt−offset（与窗口 rect 无关），delta 干净，维持既有
        // 路径——delta = AltSnap 目标位置 − overlay 当前旧 rect，镜像到主窗口。
        resizeSessionActive = false
        val delta = computeOverlayExternalDelta(
            hasMove = hasMove, hasSize = false,
            newX = newX, newY = newY, newW = newW, newH = newH,
            prevX = curX, prevY = curY, prevW = curW, prevH = curH,
            fullscreen = false,
        )
        // 平行驱动主窗口：把这一帧净 delta 加到主窗口当前 rect。sync 全关，不回写 overlay。
        if (delta.hasDelta) {
            val ownerRect = WinDef.RECT()
            if (User32Ext.INSTANCE.GetWindowRect(ownerHwnd, ownerRect)) {
                val ow = ownerRect.right - ownerRect.left
                val oh = ownerRect.bottom - ownerRect.top
                val nx = ownerRect.left + delta.dx
                val ny = ownerRect.top + delta.dy
                val nw = ow + delta.dw
                val nh = oh + delta.dh
                if (nw > 0 && nh > 0) {
                    val flags = User32Ext.SWP_NOACTIVATE or User32Ext.SWP_NOZORDER or
                        (if (delta.dw == 0 && delta.dh == 0) User32Ext.SWP_NOSIZE else 0) or
                        (if (delta.dx == 0 && delta.dy == 0) User32Ext.SWP_NOMOVE else 0)
                    // 用 guard 包裹：主窗口是 overlay 的 owner，改 owner 几何时系统会同步（同线程同栈）给
                    // owned overlay 连带发 WM_WINDOWPOSCHANGING。不包裹则该连带帧被 onExternalOverlayFrame
                    // 误判为「AltSnap 又一帧」，算出寄生 delta 再驱动主窗口 → 次级反馈 → 小范围抖动 + 掉帧。
                    // 包裹后连带帧在 WndProc 层 `if (guard.active) return` 直接放行（overlay 自然跟随 owner），
                    // 不再算寄生 delta。SetWindowPos 同步派发，withSelfSync 区间覆盖得到该连带消息。
                    selfSyncGuard.withSelfSync {
                        User32Ext.INSTANCE.SetWindowPos(ownerHwnd, null, nx, ny, nw, nh, flags)
                    }
                }
            }
        }
        return 0 // 放行 overlay 真实变化。
    }

    /**
     * 缩放帧处理（ADR-0034 v6）：不信 AltSnap 的 WINDOWPOS 尺寸（它按 overlay 大画布算，方向和幅度都错）。
     * 首帧用光标屏幕坐标 vs 可见视频区 3×3 分区锁定缩放边、快照光标与主窗口起点；每帧用光标相对起点位移 1:1
     * 驱动主窗口对应边（`SetWindowPos` 包 guard，overlay owned 连带帧放行）。overlay 自身几何在调用方被否决。
     */
    private fun handleExternalResizeFrame() {
        val cursor = WinDef.POINT()
        if (!User32Ext.INSTANCE.GetCursorPos(cursor)) return

        if (!resizeSessionActive) {
            val view = viewportState.viewport ?: return
            val viewTopLeft = WinDef.POINT(view.leftPx, view.topPx)
            if (!User32Ext.INSTANCE.ClientToScreen(ownerHwnd, viewTopLeft)) return
            val edges = classifyOverlayResizeEdges(
                cursorX = cursor.x, cursorY = cursor.y,
                viewLeft = viewTopLeft.x, viewTop = viewTopLeft.y,
                viewW = view.widthPx, viewH = view.heightPx,
            )
            if (!edges.any) return // 光标在正中，无缩放意图，忽略本帧。
            val ownerRect = WinDef.RECT()
            if (!User32Ext.INSTANCE.GetWindowRect(ownerHwnd, ownerRect)) return
            resizeEdgeLeft = edges.left
            resizeEdgeRight = edges.right
            resizeEdgeTop = edges.top
            resizeEdgeBottom = edges.bottom
            resizeCursorStartX = cursor.x
            resizeCursorStartY = cursor.y
            resizeOwnerStartX = ownerRect.left
            resizeOwnerStartY = ownerRect.top
            resizeOwnerStartW = ownerRect.right - ownerRect.left
            resizeOwnerStartH = ownerRect.bottom - ownerRect.top
            resizeSessionActive = true
        }

        val edges = me.paxton.yanamix.videoplayer.ui.platform.OverlayResizeEdges(
            left = resizeEdgeLeft, right = resizeEdgeRight, top = resizeEdgeTop, bottom = resizeEdgeBottom,
        )
        val target = computeOwnerResizeRect(
            edges = edges,
            cursorDx = cursor.x - resizeCursorStartX,
            cursorDy = cursor.y - resizeCursorStartY,
            ownerX = resizeOwnerStartX, ownerY = resizeOwnerStartY,
            ownerW = resizeOwnerStartW, ownerH = resizeOwnerStartH,
        )
        if (!target.valid) return
        val flags = User32Ext.SWP_NOACTIVATE or User32Ext.SWP_NOZORDER
        // guard 包裹同移动帧：主窗口是 overlay owner，改 owner 几何连带给 owned overlay 发 WINDOWPOSCHANGING，
        // 放行避免寄生重入。
        selfSyncGuard.withSelfSync {
            User32Ext.INSTANCE.SetWindowPos(ownerHwnd, null, target.x, target.y, target.w, target.h, flags)
        }
        // 缩放帧内让 overlay 跟随主窗口新客户区。缩放帧否决了 overlay 自身几何（返回 SWP_NOMOVE|SWP_NOSIZE），
        // 若不主动重贴，overlay 会冻结在旧尺寸/旧位置 → 缩小主窗口时 overlay 溢出，直到松手 sync 才归位（用户
        // 复测的偶发溢出）。overlay 始终预分配大画布尺寸，这里只更新位置 + window region（Compose scene 尺寸恒为
        // 预分配值、不变），不触发 Skiko 动态 resize 崩溃路径。
        reglueOverlayToCurrentOwnerClient()
    }

    /**
     * 把 overlay 重贴到主窗口**当前**客户区（缩放帧内用）。绕过 `externalDragActive` 冻结（该冻结是为了让
     * overlay 真实响应外部工具，但缩放帧我们否决了 overlay 自身几何，需主动重贴）。复用 `syncOverlayBounds`，
     * 其内部对 overlay 的 `SetWindowPos` 已包 guard；overlay 是 owned 窗，重贴不改 owner，无回环。
     */
    private fun reglueOverlayToCurrentOwnerClient() {
        if (User32Ext.INSTANCE.IsIconic(ownerHwnd)) return
        val offsetBounds = lastBounds ?: return
        val clientRect = WinDef.RECT()
        if (!User32Ext.INSTANCE.GetClientRect(ownerHwnd, clientRect)) return
        val clientW = clientRect.right - clientRect.left
        val clientH = clientRect.bottom - clientRect.top
        val bounds = playerOverlayBoundsInOwnerClient(
            contentLeftPx = offsetBounds.leftPx,
            contentTopPx = offsetBounds.topPx,
            ownerClientWidthPx = clientW,
            ownerClientHeightPx = clientH,
        ) ?: return
        syncOverlayBounds(
            ownerHwnd = ownerHwnd,
            overlayHwnd = overlayHwnd,
            viewportBounds = bounds,
            ownerClientSize = PlayerOverlayOwnerClientSize(widthPx = clientW, heightPx = clientH),
            preallocatedSize = preallocatedSize,
            viewportState = viewportState,
            probeSession = probeSession,
            sequence = null,
            composeSizeBridge = composeSizeBridge,
            ownerCallbackHwnd = ownerHwnd,
            showOverlay = true,
            selfSyncGuard = selfSyncGuard,
        )
    }

    private fun startExternalDragPolling() {
        if (EventQueue.isDispatchThread()) {
            externalDragEndPollTimer.start()
        } else {
            EventQueue.invokeLater { externalDragEndPollTimer.start() }
        }
    }

    /** 鼠标松开→关区间：停轮询、重开 sync、权威对齐 overlay=主窗口客户区。 */
    private fun endExternalDrag() {
        if (!externalDragActive) return
        externalDragActive = false
        resizeSessionActive = false
        externalDragEndPollTimer.stop()
        syncLatestContentBounds(TRIGGER_COMPOSE_BOUNDS)
    }

    fun disable() {
        disabled = true
    }

    fun enable() {
        disabled = false
        if (EventQueue.isDispatchThread()) {
            syncLatestContentBounds(TRIGGER_COMPOSE_BOUNDS)
        } else {
            EventQueue.invokeLater {
                syncLatestContentBounds(TRIGGER_COMPOSE_BOUNDS)
            }
        }
    }

    @Volatile
    private var dragStartLeftPx: Int = 0

    @Volatile
    private var dragStartTopPx: Int = 0

    @Volatile
    private var ownerCallbackDiagnosticsLogged: Boolean = false

    fun syncBounds(bounds: PlayerContentBounds) {
        lastBounds = bounds
        if (disabled) return
        if (isDragging) return
        if (EventQueue.isDispatchThread()) {
            syncLatestContentBounds(TRIGGER_COMPOSE_BOUNDS)
        } else {
            EventQueue.invokeLater {
                if (!isDragging && !disabled) syncLatestContentBounds(TRIGGER_COMPOSE_BOUNDS)
            }
        }
    }

    fun syncInitialBounds(bounds: PlayerContentBounds) {
        lastBounds = bounds
        syncLatestContentBounds(TRIGGER_SETUP_INITIAL)
    }

    fun close() {
        require(EventQueue.isDispatchThread()) { "PlayerOverlayWindowSync.close must be called on AWT EDT" }
        externalDragEndPollTimer.stop()
    }

    fun onOwnerWindowPosChanged(callbackHwnd: WinDef.HWND) {
        val sequence = probeSession?.newSequence(TRIGGER_NATIVE_WINDOWPOS)
        probeSession?.logEvent(
            event = "owner-windowpos",
            sequence = sequence,
            fields = mapOf(
                "callbackHwnd" to pointerValue(callbackHwnd),
                "ownerHwnd" to pointerValue(ownerHwnd),
            ),
        )
        logOwnerCallbackDiagnostics("owner-windowpos", callbackHwnd)
        syncFromCurrentOwnerClient(
            sequence = sequence,
            ownerCallbackHwnd = callbackHwnd,
            showOverlay = true,
        )
    }

    fun onOwnerEnterSizeMove(callbackHwnd: WinDef.HWND) {
        val bounds = lastBounds
        // Native resize enters a modal Win32 loop where Compose layouts do not run.
        // Keep the content offset from the start of this drag; breakpoint/layout changes
        // are corrected by the next Compose relayout after WM_EXITSIZEMOVE.
        dragStartLeftPx = bounds?.leftPx ?: 0
        dragStartTopPx = bounds?.topPx ?: 0
        isDragging = true
        val sequence = probeSession?.newSequence(TRIGGER_NATIVE_ENTER_SIZEMOVE)
        logOwnerCallbackDiagnostics("owner-enter", callbackHwnd)
        probeSession?.logEvent(
            event = "owner-enter",
            sequence = sequence,
            fields = mapOf(
                "dragStartLeftPx" to dragStartLeftPx,
                "dragStartTopPx" to dragStartTopPx,
                "hadLastBounds" to (bounds != null),
                "callbackHwnd" to pointerValue(callbackHwnd),
                "ownerHwnd" to pointerValue(ownerHwnd),
                "overlayVisibility" to "visible-preallocated",
            ),
        )
    }

    fun onOwnerExitSizeMove(callbackHwnd: WinDef.HWND) {
        val sequence = probeSession?.newSequence(TRIGGER_NATIVE_EXIT_SIZEMOVE)
        logOwnerCallbackDiagnostics("owner-exit", callbackHwnd)
        probeSession?.logEvent(
            event = "owner-exit",
            sequence = sequence,
            fields = mapOf(
                "callbackHwnd" to pointerValue(callbackHwnd),
                "ownerHwnd" to pointerValue(ownerHwnd),
            ),
        )
        if (isDragging) {
            syncFromCurrentOwnerClient(
                sequence = sequence,
                ownerCallbackHwnd = callbackHwnd,
                showOverlay = true,
            )
        }
        isDragging = false
        dragStartLeftPx = 0
        dragStartTopPx = 0
    }

    private fun scheduleSync(sequence: PlayerOverlayProbeSequence?) {
        if (!EventQueue.isDispatchThread()) {
            EventQueue.invokeLater { scheduleSync(sequence) }
            return
        }
        if (syncPending) return
        syncPending = true
        EventQueue.invokeLater {
            syncPending = false
            syncFromCurrentOwnerClient(
                sequence = sequence,
                ownerCallbackHwnd = ownerHwnd,
                showOverlay = true,
            )
        }
    }

    private fun syncLatestContentBounds(trigger: String) {
        // 外部缩放拖动区间内不写 overlay（让 overlay 真实响应 AltSnap 缩放，见 ADR-0034 v2）。
        if (externalDragActive) return
        // Minimized owner windows do not provide a meaningful client rectangle for overlay placement.
        if (User32Ext.INSTANCE.IsIconic(ownerHwnd)) return
        val bounds = lastBounds?.takeIf { it.widthPx > 0 && it.heightPx > 0 }
        val sequence = bounds?.let { probeSession?.newSequence(trigger, it.toProbeRect()) }
        if (bounds != null) {
            probeSession?.logEvent(trigger, sequence)
        }
        if (bounds == null || !syncOverlayBounds(
                ownerHwnd = ownerHwnd,
                overlayHwnd = overlayHwnd,
                viewportBounds = bounds,
                ownerClientSize = currentOwnerClientSize(ownerHwnd),
                preallocatedSize = preallocatedSize,
                viewportState = viewportState,
                probeSession = probeSession,
                sequence = sequence,
                composeSizeBridge = composeSizeBridge,
                ownerCallbackHwnd = ownerHwnd,
                showOverlay = true,
                selfSyncGuard = selfSyncGuard,
            )
        ) {
            User32Ext.INSTANCE.ShowWindow(overlayHwnd, User32Ext.SW_HIDE)
        }
    }

    private fun syncFromCurrentOwnerClient(
        sequence: PlayerOverlayProbeSequence?,
        ownerCallbackHwnd: WinDef.HWND,
        showOverlay: Boolean,
    ) {
        // 外部缩放拖动区间内不写 overlay（见 ADR-0034 v2）。
        if (externalDragActive) return
        // Minimized owner windows do not provide a meaningful client rectangle for overlay placement.
        if (User32Ext.INSTANCE.IsIconic(ownerHwnd)) return
        val offsetBounds = lastBounds
        val leftPx = if (isDragging) dragStartLeftPx else offsetBounds?.leftPx
        val topPx = if (isDragging) dragStartTopPx else offsetBounds?.topPx
        if (leftPx == null || topPx == null) {
            User32Ext.INSTANCE.ShowWindow(overlayHwnd, User32Ext.SW_HIDE)
            return
        }

        val clientRect = WinDef.RECT()
        if (!User32Ext.INSTANCE.GetClientRect(ownerHwnd, clientRect)) {
            User32Ext.INSTANCE.ShowWindow(overlayHwnd, User32Ext.SW_HIDE)
            return
        }

        val bounds = playerOverlayBoundsInOwnerClient(
            contentLeftPx = leftPx,
            contentTopPx = topPx,
            ownerClientWidthPx = clientRect.right - clientRect.left,
            ownerClientHeightPx = clientRect.bottom - clientRect.top,
        )
        probeSession?.updateExpectedRect(sequence, bounds?.toProbeRect())
        if (bounds == null || !syncOverlayBounds(
                ownerHwnd = ownerHwnd,
                overlayHwnd = overlayHwnd,
                viewportBounds = bounds,
                ownerClientSize = PlayerOverlayOwnerClientSize(
                    widthPx = clientRect.right - clientRect.left,
                    heightPx = clientRect.bottom - clientRect.top,
                ),
                preallocatedSize = preallocatedSize,
                viewportState = viewportState,
                probeSession = probeSession,
                sequence = sequence,
                composeSizeBridge = composeSizeBridge,
                ownerCallbackHwnd = ownerCallbackHwnd,
                showOverlay = showOverlay,
                selfSyncGuard = selfSyncGuard,
            )
        ) {
            User32Ext.INSTANCE.ShowWindow(overlayHwnd, User32Ext.SW_HIDE)
        }
    }

    fun onMinimized() {
        if (!EventQueue.isDispatchThread()) {
            EventQueue.invokeLater { onMinimized() }
            return
        }
        User32Ext.INSTANCE.ShowWindow(overlayHwnd, User32Ext.SW_HIDE)
    }

    fun onRestored(callbackHwnd: WinDef.HWND) {
        if (!EventQueue.isDispatchThread()) {
            EventQueue.invokeLater { onRestored(callbackHwnd) }
            return
        }
        val sequence = probeSession?.newSequence(TRIGGER_NATIVE_SIZE_RESTORE)
        probeSession?.logEvent(
            event = "owner-size-restore",
            sequence = sequence,
            fields = mapOf(
                "callbackHwnd" to pointerValue(callbackHwnd),
                "ownerHwnd" to pointerValue(ownerHwnd),
            ),
        )
        scheduleSync(sequence)
    }

    fun onDisplayConfigurationChanged(callbackHwnd: WinDef.HWND, message: Int) {
        if (!EventQueue.isDispatchThread()) {
            EventQueue.invokeLater { onDisplayConfigurationChanged(callbackHwnd, message) }
            return
        }
        User32Ext.INSTANCE.ShowWindow(overlayHwnd, User32Ext.SW_HIDE)
        probeSession?.logEvent(
            event = "owner-display-config-changed",
            sequence = null,
            fields = mapOf(
                "message" to message,
                "callbackHwnd" to pointerValue(callbackHwnd),
                "ownerHwnd" to pointerValue(ownerHwnd),
            ),
        )
        requestRebuild()
    }

    private fun logOwnerCallbackDiagnostics(sourceEvent: String, callbackHwnd: WinDef.HWND) {
        if (ownerCallbackDiagnosticsLogged) return
        ownerCallbackDiagnosticsLogged = true
        probeSession?.logEvent(
            event = "owner-callback-thread",
            sequence = null,
            fields = mapOf(
                "sourceEvent" to sourceEvent,
                "threadName" to Thread.currentThread().name,
                "isDispatchThread" to EventQueue.isDispatchThread(),
                "ownerHwnd" to pointerValue(ownerHwnd),
                "overlayHwnd" to pointerValue(overlayHwnd),
                "callbackHwnd" to pointerValue(callbackHwnd),
                "stackTrace" to Throwable("owner window callback stack").stackTraceToString(),
            ),
        )
    }
}

private fun syncOverlayBounds(
    ownerHwnd: WinDef.HWND,
    overlayHwnd: WinDef.HWND,
    viewportBounds: PlayerContentBounds,
    ownerClientSize: PlayerOverlayOwnerClientSize?,
    preallocatedSize: PlayerOverlayPreallocatedSize,
    viewportState: PlayerOverlayViewportState,
    probeSession: PlayerOverlayProbeSession?,
    sequence: PlayerOverlayProbeSequence?,
    composeSizeBridge: OverlayComposeSizeBridge?,
    ownerCallbackHwnd: WinDef.HWND,
    showOverlay: Boolean,
    selfSyncGuard: me.paxton.yanamix.videoplayer.ui.platform.OverlaySelfSyncGuard,
): Boolean {
    val overlayBounds = playerOverlayPreallocatedBounds(viewportBounds, preallocatedSize) ?: return false
    val topLeft = WinDef.POINT(overlayBounds.leftPx, overlayBounds.topPx)
    if (!User32Ext.INSTANCE.ClientToScreen(ownerHwnd, topLeft)) return false

    probeSession?.beginSetWindowPos(sequence)
    // guard 标记这次是本应用自己的同步：overlay WndProc 的 WM_WINDOWPOSCHANGING 拦截据此放行、不转发，
    // 避免把自己的同步误判成外部拖动而反推主窗口形成回环。
    val setWindowPosResult = try {
        selfSyncGuard.withSelfSync {
            User32Ext.INSTANCE.SetWindowPos(
                overlayHwnd,
                null,
                topLeft.x,
                topLeft.y,
                overlayBounds.widthPx,
                overlayBounds.heightPx,
                OVERLAY_SET_WINDOW_POS_FLAGS,
            )
        }
    } finally {
        probeSession?.endSetWindowPos()
    }
    probeSession?.logEvent(
        event = "set-window-pos",
        sequence = sequence,
        fields = mapOf(
            "x" to topLeft.x,
            "y" to topLeft.y,
            "width" to overlayBounds.widthPx,
            "height" to overlayBounds.heightPx,
            "viewportLeft" to viewportBounds.leftPx,
            "viewportTop" to viewportBounds.topPx,
            "viewportWidth" to viewportBounds.widthPx,
            "viewportHeight" to viewportBounds.heightPx,
            "flags" to OVERLAY_SET_WINDOW_POS_FLAGS,
            "result" to setWindowPosResult,
            "showOverlay" to showOverlay,
        ),
    )

    val overlayRect = WinDef.RECT()
    val overlayRectResult = User32Ext.INSTANCE.GetWindowRect(overlayHwnd, overlayRect)
    probeSession?.logEvent(
        event = "overlay-rect-after-set",
        sequence = sequence,
        fields = mapOf(
            "result" to overlayRectResult,
            "left" to overlayRect.left,
            "top" to overlayRect.top,
            "right" to overlayRect.right,
            "bottom" to overlayRect.bottom,
            "width" to (overlayRect.right - overlayRect.left),
            "height" to (overlayRect.bottom - overlayRect.top),
        ),
    )
    if (!setWindowPosResult) return false
    if (!applyOverlayWindowRegion(
            ownerHwnd = ownerHwnd,
            overlayHwnd = overlayHwnd,
            viewportBounds = viewportBounds,
            ownerClientSize = ownerClientSize,
            probeSession = probeSession,
            sequence = sequence,
        )
    ) {
        // Without the region, the preallocated HWND would again block clicks outside the player viewport.
        return false
    }

    viewportState.update(viewportBounds)
    probeSession?.markApplied(sequence)
    if (composeSizeBridge != null) {
        composeSizeBridge.setSceneSize(
            sequence,
            overlayBounds.widthPx,
            overlayBounds.heightPx,
            ownerHwnd,
            ownerCallbackHwnd,
        )
    } else {
        probeSession?.logEvent(
            event = "scene-set-size",
            sequence = sequence,
            fields = mapOf(
                "status" to "skipped",
                "reason" to "bridge-unavailable",
                "threadName" to Thread.currentThread().name,
                "isDispatchThread" to EventQueue.isDispatchThread(),
                "ownerHwnd" to pointerValue(ownerHwnd),
                "callbackHwnd" to pointerValue(ownerCallbackHwnd),
            ),
        )
    }
    if (showOverlay) {
        User32Ext.INSTANCE.ShowWindow(overlayHwnd, User32Ext.SW_SHOWNOACTIVATE)
    }
    return true
}

private fun applyOverlayWindowRegion(
    ownerHwnd: WinDef.HWND,
    overlayHwnd: WinDef.HWND,
    viewportBounds: PlayerContentBounds,
    ownerClientSize: PlayerOverlayOwnerClientSize?,
    probeSession: PlayerOverlayProbeSession?,
    sequence: PlayerOverlayProbeSequence?,
): Boolean {
    val resizeBorder = playerOverlayResizeBorder(ownerHwnd)
    val regionBounds = playerOverlayWindowRegion(
        viewportBounds = viewportBounds,
        ownerClientSize = ownerClientSize,
        resizeBorder = resizeBorder,
    ) ?: return false
    val region = Gdi32Ext.INSTANCE.CreateRectRgn(
        regionBounds.leftPx,
        regionBounds.topPx,
        regionBounds.rightPx,
        regionBounds.bottomPx,
    )
    if (region == null) {
        val lastError = Native.getLastError()
        logOverlayBridgeError(
            "Overlay window region could not be created. " +
                "region=${regionBounds.widthPx}x${regionBounds.heightPx}; lastError=$lastError.",
            null,
        )
        probeSession?.logEvent(
            event = "window-region",
            sequence = sequence,
            fields = mapOf(
                "status" to "create-failed",
                "left" to regionBounds.leftPx,
                "top" to regionBounds.topPx,
                "right" to regionBounds.rightPx,
                "bottom" to regionBounds.bottomPx,
                "width" to regionBounds.widthPx,
                "height" to regionBounds.heightPx,
                "lastError" to lastError,
            ),
        )
        return false
    }

    val setRegionResult = User32Ext.INSTANCE.SetWindowRgn(overlayHwnd, region, true)
    val success = setRegionResult != 0
    val setRegionLastError = if (success) null else Native.getLastError()
    if (!success) {
        Gdi32Ext.INSTANCE.DeleteObject(region)
        logOverlayBridgeError(
            "Overlay window region could not be applied. " +
                "region=${regionBounds.widthPx}x${regionBounds.heightPx}; lastError=$setRegionLastError.",
            null,
        )
    }
    probeSession?.logEvent(
        event = "window-region",
        sequence = sequence,
        fields = mapOf(
            "status" to if (success) "applied" else "set-failed",
            "left" to regionBounds.leftPx,
            "top" to regionBounds.topPx,
            "right" to regionBounds.rightPx,
            "bottom" to regionBounds.bottomPx,
            "width" to regionBounds.widthPx,
            "height" to regionBounds.heightPx,
            "result" to setRegionResult,
            "lastError" to setRegionLastError,
        ),
    )
    return success
}

private fun currentOwnerClientSize(ownerHwnd: WinDef.HWND): PlayerOverlayOwnerClientSize? {
    val clientRect = WinDef.RECT()
    if (!User32Ext.INSTANCE.GetClientRect(ownerHwnd, clientRect)) return null
    return PlayerOverlayOwnerClientSize(
        widthPx = clientRect.right - clientRect.left,
        heightPx = clientRect.bottom - clientRect.top,
    ).takeIf { it.isUsable }
}

private fun playerOverlayResizeBorder(ownerHwnd: WinDef.HWND): PlayerOverlayResizeBorder {
    // 全屏铺满时 owner 窗口被去除 WS_THICKFRAME（见 WindowsFullscreenController）以锁定尺寸；
    // 此时无 resize 边缘可让，返回零边框，使 overlay 区域不再内缩，画面贴到显示器边缘、消除页面色让出间隙。
    if (!ownerWindowHasResizableFrame(ownerHwnd)) {
        return PlayerOverlayResizeBorder(widthPx = 0, heightPx = 0)
    }
    val dpi = User32Ext.INSTANCE.GetDpiForWindow(ownerHwnd)
    val padded = User32Ext.INSTANCE.GetSystemMetricsForDpi(User32Ext.SM_CXPADDEDBORDER, dpi)
    return PlayerOverlayResizeBorder(
        widthPx = User32Ext.INSTANCE.GetSystemMetricsForDpi(User32Ext.SM_CXFRAME, dpi) + padded,
        heightPx = User32Ext.INSTANCE.GetSystemMetricsForDpi(User32Ext.SM_CYFRAME, dpi) + padded,
    )
}

/**
 * owner 窗口是否仍保留可缩放边框（`WS_THICKFRAME`）。
 *
 * 全屏铺满时 `WindowsFullscreenController` 去除该样式以在系统层面锁定尺寸；overlay 与 mpv Canvas 的
 * resize 边缘让出据此跳过，使全屏画面贴到显示器边缘、消除页面色让出间隙（“白边”）。
 */
internal fun ownerWindowHasResizableFrame(ownerHwnd: WinDef.HWND): Boolean {
    val style = User32Ext.INSTANCE.GetWindowLongPtrA(ownerHwnd, User32Ext.GWL_STYLE).toLong()
    return (style and User32Ext.WS_THICKFRAME.toLong()) != 0L
}

private fun resolvePreallocatedOverlaySize(
    probeSession: PlayerOverlayProbeSession?,
): PlayerOverlayPreallocatedSizeResult {
    val workAreas = mutableListOf<PlayerOverlayWorkArea>()
    val errors = mutableListOf<String>()
    val callback = WinUser.MONITORENUMPROC { monitor, _, _, _ ->
        val monitorInfo = WinUser.MONITORINFO()
        monitorInfo.cbSize = monitorInfo.size()
        val infoResult = runCatching {
            User32Ext.INSTANCE.GetMonitorInfoA(monitor, monitorInfo)
        }.getOrElse { error ->
            errors += "GetMonitorInfoA threw ${error::class.qualifiedName}: ${error.message}"
            false
        }
        if (infoResult) {
            val work = monitorInfo.rcWork
            workAreas += PlayerOverlayWorkArea(
                leftPx = work.left,
                topPx = work.top,
                widthPx = work.right - work.left,
                heightPx = work.bottom - work.top,
            )
        } else {
            errors += "GetMonitorInfoA returned false lastError=${Native.getLastError()}"
        }
        1
    }
    val enumResult = runCatching {
        User32Ext.INSTANCE.EnumDisplayMonitors(null, null, callback, WinDef.LPARAM(0))
    }.getOrElse { error ->
        errors += "EnumDisplayMonitors threw ${error::class.qualifiedName}: ${error.message}"
        false
    }
    if (!enumResult) {
        errors += "EnumDisplayMonitors returned false lastError=${Native.getLastError()}"
    }

    val result = preallocatedOverlaySizeOrFallback(workAreas)
    if (result.source == PlayerOverlayPreallocatedSizeSource.Fallback2k) {
        logOverlayBridgeError(
            "Monitor work area enumeration failed; using user-requested " +
                "${FALLBACK_PREALLOCATED_OVERLAY_WIDTH_PX}x${FALLBACK_PREALLOCATED_OVERLAY_HEIGHT_PX} " +
                "overlay fallback. workAreaCount=${workAreas.size}; errors=${errors.joinToString(" | ")}",
            null,
        )
    }
    probeSession?.logEvent(
        event = "monitor-work-area",
        sequence = null,
        fields = mapOf(
            "enumResult" to enumResult,
            "workAreaCount" to workAreas.size,
            "source" to result.source.name,
            "width" to result.size.widthPx,
            "height" to result.size.heightPx,
            "errors" to errors,
        ),
    )
    return result
}

internal class OverlaySkikoSurfaceBridge private constructor(
    private val probeSession: PlayerOverlayProbeSession?,
    private val composePanel: Any,
    private val composeContainer: Any,
    private val mediator: Any,
    private val contentComponent: Any,
    private val clipComponents: Any,
    private val redrawerManager: Any,
    private val redrawer: Any,
    private val changeSizeMethod: Method,
    private val stateFields: Map<String, Field>,
    private val dimensionFields: List<Field>,
    private val surfaceAvailable: Boolean,
) {
    private val composePanelIdentity: Int = System.identityHashCode(composePanel)
    private val composeContainerIdentity: Int = System.identityHashCode(composeContainer)
    private val mediatorIdentity: Int = System.identityHashCode(mediator)
    private val contentComponentIdentity: Int = System.identityHashCode(contentComponent)
    private val clipComponentsIdentity: Int = System.identityHashCode(clipComponents)
    private val redrawerManagerIdentity: Int = System.identityHashCode(redrawerManager)
    private val redrawerIdentity: Int = System.identityHashCode(redrawer)

    fun changeSize(
        sequence: PlayerOverlayProbeSequence?,
        nativeWidth: Int,
        nativeHeight: Int,
        ownerHwnd: WinDef.HWND,
        callbackHwnd: WinDef.HWND,
    ) {
        if (!SURFACE_ENABLED) {
            logSkipped(sequence, "surface-disabled", nativeWidth, nativeHeight, ownerHwnd, callbackHwnd)
            return
        }
        if (!surfaceAvailable) {
            logSkipped(sequence, "precheck-failed", nativeWidth, nativeHeight, ownerHwnd, callbackHwnd)
            return
        }

        val requestedWidth = surfaceRequestedWidth(nativeWidth)
        val requestedHeight = surfaceRequestedHeight(nativeHeight)
        val requestedSource = surfaceRequestedSource()
        val beforeThread = Thread.currentThread().name
        val beforeIsDispatchThread = EventQueue.isDispatchThread()
        val beforeState = readSurfaceState()
        probeSession?.logEvent(
            event = "surface-change-size",
            sequence = sequence,
            fields = mapOf(
                "phase" to "before",
                "status" to "calling",
                "threadName" to beforeThread,
                "isDispatchThread" to beforeIsDispatchThread,
                "ownerHwnd" to pointerValue(ownerHwnd),
                "callbackHwnd" to pointerValue(callbackHwnd),
                "nativeWidth" to nativeWidth,
                "nativeHeight" to nativeHeight,
                "requestedSource" to requestedSource,
                "requestedWidth" to requestedWidth,
                "requestedHeight" to requestedHeight,
                "redrawerIdentity" to redrawerIdentity,
            ) + beforeState.toFields("before"),
        )

        var returned = false
        var returnValue: Any? = null
        var exception: Throwable? = null
        try {
            returnValue = changeSizeMethod.invoke(redrawer, requestedWidth, requestedHeight)
            returned = true
        } catch (error: Throwable) {
            exception = error
        }

        val afterThread = Thread.currentThread().name
        val afterIsDispatchThread = EventQueue.isDispatchThread()
        val afterState = readSurfaceState()
        probeSession?.logEvent(
            event = "surface-change-size",
            sequence = sequence,
            fields = mapOf(
                "phase" to "after",
                "status" to if (returned) "returned" else "error",
                "returned" to returned,
                "returnValue" to returnValue,
                "exception" to exception?.stackTraceToString(),
                "threadName" to afterThread,
                "isDispatchThread" to afterIsDispatchThread,
                "ownerHwnd" to pointerValue(ownerHwnd),
                "callbackHwnd" to pointerValue(callbackHwnd),
                "nativeWidth" to nativeWidth,
                "nativeHeight" to nativeHeight,
                "requestedSource" to requestedSource,
                "requestedWidth" to requestedWidth,
                "requestedHeight" to requestedHeight,
                "redrawerIdentity" to redrawerIdentity,
                "redrawerWidthMismatch" to afterState.redrawerWidth?.let { it != requestedWidth },
                "redrawerHeightMismatch" to afterState.redrawerHeight?.let { it != requestedHeight },
            ) + afterState.toFields("after"),
        )
    }

    private fun logSkipped(
        sequence: PlayerOverlayProbeSequence?,
        reason: String,
        nativeWidth: Int,
        nativeHeight: Int,
        ownerHwnd: WinDef.HWND,
        callbackHwnd: WinDef.HWND,
    ) {
        probeSession?.logEvent(
            event = "surface-change-size",
            sequence = sequence,
            fields = mapOf(
                "status" to "skipped",
                "reason" to reason,
                "threadName" to Thread.currentThread().name,
                "isDispatchThread" to EventQueue.isDispatchThread(),
                "ownerHwnd" to pointerValue(ownerHwnd),
                "callbackHwnd" to pointerValue(callbackHwnd),
                "nativeWidth" to nativeWidth,
                "nativeHeight" to nativeHeight,
                "requestedSource" to surfaceRequestedSource(),
                "requestedWidth" to surfaceRequestedWidth(nativeWidth),
                "requestedHeight" to surfaceRequestedHeight(nativeHeight),
                "redrawerIdentity" to redrawerIdentity,
            ),
        )
    }

    private fun readSurfaceState(): SurfaceStateSnapshot {
        val layer = stateFields["layer"]?.readSurfaceValue(redrawer)
        val dimensionValues = dimensionFields.associate { field ->
            field.name to field.readSurfaceValue(redrawer).surfaceLogValue()
        }
        val redrawerWidth = dimensionValues["width"] as? Int
        val redrawerHeight = dimensionValues["height"] as? Int
        return SurfaceStateSnapshot(
            swapChainInitialized = stateFields["isSwapChainInitialized"]?.readSurfaceValue(redrawer) as? Boolean,
            device = stateFields["device"]?.readSurfaceValue(redrawer) as? Long,
            adapterMemorySize = stateFields["adapterMemorySize"]?.readSurfaceValue(redrawer) as? Long,
            adapterName = stateFields["adapterName"]?.readSurfaceValue(redrawer) as? String,
            contextHandler = stateFields["contextHandler"]?.readSurfaceValue(redrawer),
            layer = layer,
            properties = stateFields["properties"]?.readSurfaceValue(redrawer),
            redrawerWidth = redrawerWidth,
            redrawerHeight = redrawerHeight,
            dimensionValues = dimensionValues,
            contentComponentSize = contentComponent.surfaceComponentSize(),
            clipComponentsSize = clipComponents.surfaceComponentSize(),
            layerSize = layer.surfaceComponentSize(),
        )
    }

    companion object {
        fun createOrNull(
            overlayFrame: JFrame,
            probeSession: PlayerOverlayProbeSession?,
        ): OverlaySkikoSurfaceBridge? {
            if (!SURFACE_ENABLED) return null

            val resolved = runCatching {
                val composePanel = overlayFrame.javaClass.field("composePanel").get(overlayFrame)
                val composeContainer = composePanel.javaClass.field("_composeContainer").get(composePanel)
                val mediator = composeContainer.javaClass.field("mediator").get(composeContainer)
                val contentComponent = mediator.javaClass.field("contentComponent\$receiver").get(mediator)
                val clipComponents = contentComponent.javaClass.field("clipComponents\$receiver").get(contentComponent)
                val redrawerManager = clipComponents.javaClass.field("redrawerManager").get(clipComponents)
                val redrawer = redrawerManager.javaClass.field("redrawer").get(redrawerManager)
                val changeSizeMethod = redrawer.javaClass.declaredMethod(
                    "changeSize",
                    java.lang.Integer.TYPE,
                    java.lang.Integer.TYPE,
                )
                val stateFields = redrawer.javaClass.surfaceAllFields()
                    .filter { field ->
                        field.name in SURFACE_STATE_FIELD_NAMES
                    }
                    .associateBy { it.name }
                val dimensionFields = redrawer.javaClass.surfaceAllFields()
                    .filter { field ->
                        field.name.equals("width", ignoreCase = true) ||
                            field.name.equals("height", ignoreCase = true) ||
                            field.name.contains("size", ignoreCase = true)
                    }
                    .distinctBy { field -> field.declaringClass.name + "#" + field.name }
                SurfaceResolved(
                    composePanel = composePanel,
                    composeContainer = composeContainer,
                    mediator = mediator,
                    contentComponent = contentComponent,
                    clipComponents = clipComponents,
                    redrawerManager = redrawerManager,
                    redrawer = redrawer,
                    changeSizeMethod = changeSizeMethod,
                    stateFields = stateFields,
                    dimensionFields = dimensionFields,
                )
            }
            val resolveError = resolved.exceptionOrNull()
            val surfaceResolved = resolved.getOrNull()
                ?: run {
                    probeSession?.logEvent(
                        event = "skiko-surface-precheck",
                        sequence = null,
                        fields = mapOf(
                            "surfaceAvailable" to false,
                            "surfaceEnabled" to SURFACE_ENABLED,
                            "hardcodedSizeEnabled" to SURFACE_HARDCODED_SIZE_ENABLED,
                            "hardcodedWidth" to SURFACE_HARDCODED_WIDTH,
                            "hardcodedHeight" to SURFACE_HARDCODED_HEIGHT,
                            "resolveError" to resolveError?.stackTraceToString(),
                        ),
                    )
                    return null
                }

            val redrawerTypeOk = surfaceResolved.redrawer.javaClass.name == DIRECT3D_REDRAWER_CLASS_NAME
            val changeSizeMethodOk = surfaceResolved.changeSizeMethod.parameterTypes.contentEquals(
                arrayOf(java.lang.Integer.TYPE, java.lang.Integer.TYPE),
            ) && surfaceResolved.changeSizeMethod.returnType == java.lang.Boolean.TYPE
            val surfaceAvailable = redrawerTypeOk && changeSizeMethodOk
            val bridge = OverlaySkikoSurfaceBridge(
                probeSession = probeSession,
                composePanel = surfaceResolved.composePanel,
                composeContainer = surfaceResolved.composeContainer,
                mediator = surfaceResolved.mediator,
                contentComponent = surfaceResolved.contentComponent,
                clipComponents = surfaceResolved.clipComponents,
                redrawerManager = surfaceResolved.redrawerManager,
                redrawer = surfaceResolved.redrawer,
                changeSizeMethod = surfaceResolved.changeSizeMethod,
                stateFields = surfaceResolved.stateFields,
                dimensionFields = surfaceResolved.dimensionFields,
                surfaceAvailable = surfaceAvailable,
            )
            val precheckState = bridge.readSurfaceState()
            probeSession?.logEvent(
                event = "skiko-surface-precheck",
                sequence = null,
                fields = mapOf(
                    "surfaceAvailable" to surfaceAvailable,
                    "surfaceEnabled" to SURFACE_ENABLED,
                    "hardcodedSizeEnabled" to SURFACE_HARDCODED_SIZE_ENABLED,
                    "hardcodedWidth" to SURFACE_HARDCODED_WIDTH,
                    "hardcodedHeight" to SURFACE_HARDCODED_HEIGHT,
                    "redrawerTypeOk" to redrawerTypeOk,
                    "changeSizeMethodOk" to changeSizeMethodOk,
                    "path" to SURFACE_REDRAWER_PATH,
                    "composePanelClass" to surfaceResolved.composePanel.javaClass.name,
                    "composeContainerClass" to surfaceResolved.composeContainer.javaClass.name,
                    "mediatorClass" to surfaceResolved.mediator.javaClass.name,
                    "contentComponentClass" to surfaceResolved.contentComponent.javaClass.name,
                    "clipComponentsClass" to surfaceResolved.clipComponents.javaClass.name,
                    "redrawerManagerClass" to surfaceResolved.redrawerManager.javaClass.name,
                    "redrawerClass" to surfaceResolved.redrawer.javaClass.name,
                    "changeSizeDeclaringClass" to surfaceResolved.changeSizeMethod.declaringClass.name,
                    "changeSizeSignature" to surfaceResolved.changeSizeMethod.toGenericString(),
                    "changeSizeReturnType" to surfaceResolved.changeSizeMethod.returnType.name,
                    "stateFieldNames" to surfaceResolved.stateFields.keys,
                    "dimensionFieldNames" to surfaceResolved.dimensionFields.map { field ->
                        "${field.declaringClass.name}.${field.name}:${field.type.name}"
                    },
                    "composePanelIdentity" to bridge.composePanelIdentity,
                    "composeContainerIdentity" to bridge.composeContainerIdentity,
                    "mediatorIdentity" to bridge.mediatorIdentity,
                    "contentComponentIdentity" to bridge.contentComponentIdentity,
                    "clipComponentsIdentity" to bridge.clipComponentsIdentity,
                    "redrawerManagerIdentity" to bridge.redrawerManagerIdentity,
                    "redrawerIdentity" to bridge.redrawerIdentity,
                ) + precheckState.toFields("precheck"),
            )

            return bridge
        }
    }
}

internal class OverlayFlushDispatcherBridge private constructor(
    private val probeSession: PlayerOverlayProbeSession?,
    private val sceneRecomposer: Any,
    private val flushDispatcher: Any,
    private val flushMethod: Method,
    private val immediateTasksField: Field?,
    private val flushAvailable: Boolean,
    private val relatedRecomposers: List<FlushRecomposerInfo>,
) {
    private val sceneRecomposerIdentity: Int = System.identityHashCode(sceneRecomposer)
    private val flushDispatcherIdentity: Int = System.identityHashCode(flushDispatcher)

    fun queueSizeFields(prefix: String): Map<String, Any?> =
        readFlushDispatcherQueueSize().toFields(prefix)

    fun flush(
        sequence: PlayerOverlayProbeSequence?,
        ownerHwnd: WinDef.HWND,
        callbackHwnd: WinDef.HWND,
    ) {
        if (!FLUSH_ENABLED) {
            logSkipped(sequence, "flush-disabled", ownerHwnd, callbackHwnd)
            return
        }
        if (!flushAvailable) {
            logSkipped(sequence, "precheck-failed", ownerHwnd, callbackHwnd)
            return
        }

        val beforeThread = Thread.currentThread().name
        val beforeIsDispatchThread = EventQueue.isDispatchThread()
        val queueBeforeFlush = queueSizeFields("queueBeforeFlush")
        probeSession?.beginFlush(sequence)
        probeSession?.logEvent(
            event = "flush-called",
            sequence = sequence,
            fields = mapOf(
                "phase" to "before",
                "status" to "calling",
                "threadName" to beforeThread,
                "isDispatchThread" to beforeIsDispatchThread,
                "ownerHwnd" to pointerValue(ownerHwnd),
                "callbackHwnd" to pointerValue(callbackHwnd),
                "sceneRecomposerIdentity" to sceneRecomposerIdentity,
                "flushDispatcherIdentity" to flushDispatcherIdentity,
            ) + queueBeforeFlush,
        )

        var returned = false
        var exception: Throwable? = null
        try {
            flushMethod.invoke(flushDispatcher)
            returned = true
        } catch (error: Throwable) {
            exception = error
        }

        val recomposeDuringFlush = probeSession?.endFlush() ?: 0L
        val afterThread = Thread.currentThread().name
        val afterIsDispatchThread = EventQueue.isDispatchThread()
        val queueAfterFlush = queueSizeFields("queueAfterFlush")
        if (recomposeDuringFlush == 0L) {
            probeSession?.logEvent(
                event = "flush-during-thread-check",
                sequence = sequence,
                fields = mapOf(
                    "phase" to "after",
                    "observed" to false,
                    "flushThreadName" to beforeThread,
                    "currentThreadName" to afterThread,
                    "sceneRecomposerIdentity" to sceneRecomposerIdentity,
                    "flushDispatcherIdentity" to flushDispatcherIdentity,
                ),
            )
        }
        probeSession?.logEvent(
            event = "flush-called",
            sequence = sequence,
            fields = mapOf(
                "phase" to "after",
                "status" to if (returned) "returned" else "error",
                "returned" to returned,
                "exception" to exception?.stackTraceToString(),
                "threadName" to afterThread,
                "isDispatchThread" to afterIsDispatchThread,
                "ownerHwnd" to pointerValue(ownerHwnd),
                "callbackHwnd" to pointerValue(callbackHwnd),
                "sceneRecomposerIdentity" to sceneRecomposerIdentity,
                "flushDispatcherIdentity" to flushDispatcherIdentity,
                "recomposeDuringFlush" to recomposeDuringFlush,
            ) + queueAfterFlush,
        )
    }

    private fun readFlushDispatcherQueueSize(): ProbeQueueSize {
        val field = immediateTasksField
            ?: return ProbeQueueSize(
                size = null,
                valueClass = null,
                valueIdentity = null,
                error = "immediateTasks field not resolved",
            )
        return runCatching {
            val value = field.get(flushDispatcher)
            val reflectedSize = value?.javaClass?.methods
                ?.firstOrNull { method ->
                    method.name == "size" &&
                        method.parameterTypes.isEmpty() &&
                        method.returnType == java.lang.Integer.TYPE
                }
                ?.invoke(value) as? Int
            ProbeQueueSize(
                size = (value as? Collection<*>)?.size ?: reflectedSize,
                valueClass = value?.javaClass?.name,
                valueIdentity = value?.let { System.identityHashCode(it) },
                error = null,
            )
        }.getOrElse { error ->
            ProbeQueueSize(
                size = null,
                valueClass = null,
                valueIdentity = null,
                error = error.stackTraceToString(),
            )
        }
    }

    private fun logSkipped(
        sequence: PlayerOverlayProbeSequence?,
        reason: String,
        ownerHwnd: WinDef.HWND,
        callbackHwnd: WinDef.HWND,
    ) {
        probeSession?.logEvent(
            event = "flush-called",
            sequence = sequence,
            fields = mapOf(
                "status" to "skipped",
                "reason" to reason,
                "threadName" to Thread.currentThread().name,
                "isDispatchThread" to EventQueue.isDispatchThread(),
                "ownerHwnd" to pointerValue(ownerHwnd),
                "callbackHwnd" to pointerValue(callbackHwnd),
                "sceneRecomposerIdentity" to sceneRecomposerIdentity,
                "flushDispatcherIdentity" to flushDispatcherIdentity,
            ) + queueSizeFields("queueAtFlushSkipped"),
        )
    }

    companion object {
        fun createOrNull(
            overlayFrame: JFrame,
            probeSession: PlayerOverlayProbeSession?,
        ): OverlayFlushDispatcherBridge? {
            if (!FLUSH_ENABLED) return null

            val resolved = runCatching {
                val composePanel = overlayFrame.javaClass.field("composePanel").get(overlayFrame)
                val composeContainer = composePanel.javaClass.field("_composeContainer").get(composePanel)
                val mediator = composeContainer.javaClass.field("mediator").get(composeContainer)
                val sceneDelegate = mediator.javaClass.field("scene\$delegate").get(mediator) as Lazy<*>
                val scene = sceneDelegate.value ?: error("Compose scene delegate returned null")
                val composeSceneRecomposer = scene.javaClass.field("recomposer").get(scene)
                    ?: error("Compose scene recomposer wrapper is null")
                val sceneRecomposer = compositionParentRecomposer(scene)
                    ?: composeSceneRecomposerActualRecomposer(composeSceneRecomposer)
                    ?: error("Overlay scene androidx.compose.runtime.Recomposer not found")
                val flushDispatcher = sceneRecomposer.flushDispatcher()
                    ?: error("FlushCoroutineDispatcher not found in scene recomposer effectCoroutineContext")
                val flushMethod = flushDispatcher.javaClass.declaredMethod("flush")
                val immediateTasksField = flushDispatcher.javaClass.field("immediateTasks")
                val relatedRecomposers = relatedOverlayRecomposers(scene, composeSceneRecomposer, sceneRecomposer)
                FlushResolved(
                    scene = scene,
                    sceneRecomposer = sceneRecomposer,
                    flushDispatcher = flushDispatcher,
                    flushMethod = flushMethod,
                    immediateTasksField = immediateTasksField,
                    relatedRecomposers = relatedRecomposers,
                )
            }

            val resolveError = resolved.exceptionOrNull()
            val flushResolved = resolved.getOrNull()
            if (flushResolved == null) {
                probeSession?.logEvent(
                    event = "flush-dispatcher-precheck",
                    sequence = null,
                    fields = mapOf(
                        "flushAvailable" to false,
                        "resolveError" to resolveError?.stackTraceToString(),
                    ),
                )
                return null
            }

            val sceneRecomposerTypeOk = flushResolved.sceneRecomposer.javaClass.name == RECOMPOSER_CLASS_NAME
            val flushDispatcherTypeOk = flushResolved.flushDispatcher.javaClass.name == FLUSH_DISPATCHER_CLASS_NAME
            val flushMethodOk = flushResolved.flushMethod.parameterTypes.isEmpty() &&
                flushResolved.flushMethod.returnType == Void.TYPE
            val flushAvailable = sceneRecomposerTypeOk && flushDispatcherTypeOk && flushMethodOk
            val precheckQueueSize = OverlayFlushDispatcherBridge(
                probeSession = probeSession,
                sceneRecomposer = flushResolved.sceneRecomposer,
                flushDispatcher = flushResolved.flushDispatcher,
                flushMethod = flushResolved.flushMethod,
                immediateTasksField = flushResolved.immediateTasksField,
                flushAvailable = flushAvailable,
                relatedRecomposers = flushResolved.relatedRecomposers,
            ).queueSizeFields("precheckQueue")
            val flushIdentities = flushResolved.relatedRecomposers.map { it.flushDispatcherIdentity }
            val nonNullFlushIdentities = flushIdentities.filterNotNull()
            probeSession?.logEvent(
                event = "flush-dispatcher-precheck",
                sequence = null,
                fields = mapOf(
                    "sceneRecomposerTypeOk" to sceneRecomposerTypeOk,
                    "flushDispatcherTypeOk" to flushDispatcherTypeOk,
                    "flushMethodOk" to flushMethodOk,
                    "flushAvailable" to flushAvailable,
                    "sceneClass" to flushResolved.scene.javaClass.name,
                    "sceneRecomposerClass" to flushResolved.sceneRecomposer.javaClass.name,
                    "flushDispatcherClass" to flushResolved.flushDispatcher.javaClass.name,
                    "flushMethodDeclaringClass" to flushResolved.flushMethod.declaringClass.name,
                    "flushMethodSignature" to flushResolved.flushMethod.toGenericString(),
                    "immediateTasksFieldOk" to true,
                    "immediateTasksFieldDeclaringClass" to flushResolved.immediateTasksField.declaringClass.name,
                    "immediateTasksFieldType" to flushResolved.immediateTasksField.type.name,
                    "sceneIdentity" to System.identityHashCode(flushResolved.scene),
                    "sceneRecomposerIdentity" to System.identityHashCode(flushResolved.sceneRecomposer),
                    "flushDispatcherIdentity" to System.identityHashCode(flushResolved.flushDispatcher),
                    "relatedRecomposerLabels" to flushResolved.relatedRecomposers.map { it.label },
                    "relatedRecomposerIdentities" to flushResolved.relatedRecomposers.map { it.recomposerIdentity },
                    "relatedFlushDispatcherIdentities" to flushIdentities,
                    "relatedFlushDispatcherClasses" to flushResolved.relatedRecomposers.map { it.flushDispatcherClass },
                    "relatedRecomposersShareFlushDispatcher" to (
                        nonNullFlushIdentities.isNotEmpty() &&
                            nonNullFlushIdentities.distinct().size == 1
                    ),
                ) + precheckQueueSize,
            )

            return OverlayFlushDispatcherBridge(
                probeSession = probeSession,
                sceneRecomposer = flushResolved.sceneRecomposer,
                flushDispatcher = flushResolved.flushDispatcher,
                flushMethod = flushResolved.flushMethod,
                immediateTasksField = flushResolved.immediateTasksField,
                flushAvailable = flushAvailable,
                relatedRecomposers = flushResolved.relatedRecomposers,
            )
        }

        private fun relatedOverlayRecomposers(
            scene: Any,
            composeSceneRecomposer: Any,
            selectedRecomposer: Any,
        ): List<FlushRecomposerInfo> {
            val result = linkedMapOf<Int, FlushRecomposerInfo>()
            fun add(label: String, recomposer: Any?) {
                if (recomposer == null || recomposer.javaClass.name != RECOMPOSER_CLASS_NAME) return
                val flush = recomposer.flushDispatcher()
                result.putIfAbsent(
                    System.identityHashCode(recomposer),
                    FlushRecomposerInfo(
                        label = label,
                        recomposerIdentity = System.identityHashCode(recomposer),
                        flushDispatcherIdentity = flush?.let { System.identityHashCode(it) },
                        flushDispatcherClass = flush?.javaClass?.name,
                    ),
                )
            }
            add("selected-overlay-recomposer", selectedRecomposer)
            add("scene.composition.observerHolder.parent", compositionParentRecomposer(scene))
            add("scene.recomposer.actual", composeSceneRecomposerActualRecomposer(composeSceneRecomposer))
            return result.values.toList()
        }

        private fun compositionParentRecomposer(scene: Any): Any? =
            runCatching {
                val composition = scene.javaClass.field("composition").get(scene)
                val observerHolder = composition.javaClass.field("observerHolder").get(composition)
                observerHolder.javaClass.field("parent").get(observerHolder)
            }.getOrNull()

        private fun composeSceneRecomposerActualRecomposer(composeSceneRecomposer: Any): Any? =
            findNestedRecomposer(
                instance = composeSceneRecomposer,
                visited = HashSet(),
            )

        private fun findNestedRecomposer(
            instance: Any?,
            visited: MutableSet<Int>,
        ): Any? {
            if (instance == null) return null
            val identity = System.identityHashCode(instance)
            if (!visited.add(identity)) return null
            if (instance.javaClass.name == RECOMPOSER_CLASS_NAME) return instance
            for (field in instance.javaClass.stageB3TraversalFields()) {
                val value = runCatching {
                    field.isAccessible = true
                    field.get(instance)
                }.getOrNull()
                val found = findNestedRecomposer(value, visited)
                if (found != null) return found
            }
            return null
        }

        private fun Class<*>.stageB3TraversalFields(): List<java.lang.reflect.Field> =
            generateSequence(this) { it.superclass }
                .takeWhile { it != Any::class.java }
                .flatMap { it.declaredFields.asSequence() }
                .filter { field ->
                    val text = (
                        field.name + " " +
                            field.type.name + " " +
                            field.genericType.typeName
                        ).lowercase()
                    !field.type.isPrimitive &&
                        field.type.name != "java.lang.String" &&
                        (
                            text.contains("recomposer") ||
                                text.contains("coroutine") ||
                                text.contains("context") ||
                                text.contains("job") ||
                                text.contains("handler") ||
                                text.contains("completion")
                            )
                }
                .toList()
    }
}

internal class OverlayComposeSizeBridge private constructor(
    private val probeSession: PlayerOverlayProbeSession?,
    private val composePanel: Any,
    private val composeContainer: Any,
    private val mediator: Any,
    private val scene: Any,
    private val setSceneSizeMethod: Method,
    private val getSceneSizeMethod: Method,
    private val intSizePackedValueMethod: Method,
    private val intSizeWidthMethod: Method,
    private val intSizeHeightMethod: Method,
    private val bridgeAvailable: Boolean,
) {
    private val identityHash: Int = System.identityHashCode(composeContainer)
    private val mediatorIdentityHash: Int = System.identityHashCode(mediator)
    private val sceneIdentityHash: Int = System.identityHashCode(scene)

    fun setSceneSize(
        sequence: PlayerOverlayProbeSequence?,
        width: Int,
        height: Int,
        ownerHwnd: WinDef.HWND,
        callbackHwnd: WinDef.HWND,
    ) {
        if (!bridgeAvailable) {
            logSkipped(sequence, "precheck-failed", ownerHwnd, callbackHwnd)
            return
        }

        probeSession?.markBridgeInjected(sequence)
        val beforeThread = Thread.currentThread().name
        val beforeIsDispatchThread = EventQueue.isDispatchThread()
        val beforeSceneSize = readSceneSize()
        probeSession?.logEvent(
            event = "bridge-call-thread",
            sequence = sequence,
            fields = mapOf(
                "phase" to "before",
                "threadName" to beforeThread,
                "isDispatchThread" to beforeIsDispatchThread,
                "ownerHwnd" to pointerValue(ownerHwnd),
                "callbackHwnd" to pointerValue(callbackHwnd),
            ),
        )
        probeSession?.logEvent(
            event = "scene-set-size",
            sequence = sequence,
            fields = mapOf(
                "phase" to "before",
                "status" to "calling",
                "threadName" to beforeThread,
                "isDispatchThread" to beforeIsDispatchThread,
                "ownerHwnd" to pointerValue(ownerHwnd),
                "callbackHwnd" to pointerValue(callbackHwnd),
                "composeContainerIdentity" to identityHash,
                "mediatorIdentity" to mediatorIdentityHash,
                "sceneIdentity" to sceneIdentityHash,
                "requestedWidth" to width,
                "requestedHeight" to height,
            ) + beforeSceneSize.toFields("beforeScene"),
        )
        var returned = false
        var exception: Throwable? = null
        try {
            setSceneSizeMethod.invoke(scene, IntSize(width, height))
            returned = true
        } catch (error: Throwable) {
            exception = error
        }

        val afterThread = Thread.currentThread().name
        val afterIsDispatchThread = EventQueue.isDispatchThread()
        val afterSceneSize = readSceneSize()
        probeSession?.logEvent(
            event = "scene-set-size",
            sequence = sequence,
            fields = mapOf(
                "phase" to "after",
                "status" to if (returned) "returned" else "error",
                "returned" to returned,
                "exception" to exception?.stackTraceToString(),
                "threadName" to afterThread,
                "isDispatchThread" to afterIsDispatchThread,
                "ownerHwnd" to pointerValue(ownerHwnd),
                "callbackHwnd" to pointerValue(callbackHwnd),
                "composeContainerIdentity" to identityHash,
                "mediatorIdentity" to mediatorIdentityHash,
                "sceneIdentity" to sceneIdentityHash,
                "requestedWidth" to width,
                "requestedHeight" to height,
                "sceneWidthMismatch" to afterSceneSize.width?.let { it != width },
                "sceneHeightMismatch" to afterSceneSize.height?.let { it != height },
                "mismatch" to (
                    afterSceneSize.width?.let { it != width } == true ||
                        afterSceneSize.height?.let { it != height } == true
                    ),
            ) + afterSceneSize.toFields("afterScene"),
        )
        probeSession?.logEvent(
            event = "bridge-call-thread",
            sequence = sequence,
            fields = mapOf(
                "phase" to "after",
                "threadName" to afterThread,
                "isDispatchThread" to afterIsDispatchThread,
                "ownerHwnd" to pointerValue(ownerHwnd),
                "callbackHwnd" to pointerValue(callbackHwnd),
            ),
        )
    }

    private fun readSceneSize(): ProbeDimension =
        runCatching {
            val intSize = getSceneSizeMethod.invoke(scene)
            if (intSize == null) {
                ProbeDimension(
                    width = null,
                    height = null,
                    raw = "null",
                    error = null,
                )
            } else {
                val packedValue = intSizePackedValueMethod.invoke(intSize) as Long
                ProbeDimension(
                    width = intSizeWidthMethod.invoke(null, packedValue) as Int,
                    height = intSizeHeightMethod.invoke(null, packedValue) as Int,
                    raw = intSize.toString(),
                    error = null,
                )
            }
        }.getOrElse { error ->
            ProbeDimension(
                width = null,
                height = null,
                raw = null,
                error = error.stackTraceToString(),
            )
        }

    private fun logSkipped(
        sequence: PlayerOverlayProbeSequence?,
        reason: String,
        ownerHwnd: WinDef.HWND,
        callbackHwnd: WinDef.HWND,
    ) {
        probeSession?.logEvent(
            event = "scene-set-size",
            sequence = sequence,
            fields = mapOf(
                "status" to "skipped",
                "reason" to reason,
                "threadName" to Thread.currentThread().name,
                "isDispatchThread" to EventQueue.isDispatchThread(),
                "ownerHwnd" to pointerValue(ownerHwnd),
                "callbackHwnd" to pointerValue(callbackHwnd),
                "composeContainerIdentity" to identityHash,
                "mediatorIdentity" to mediatorIdentityHash,
                "sceneIdentity" to sceneIdentityHash,
            ),
        )
    }

    companion object {
        fun createOrNull(
            overlayFrame: JFrame,
            probeSession: PlayerOverlayProbeSession?,
        ): OverlayComposeSizeBridge? {
            val resolved = runCatching {
                val composePanel = overlayFrame.javaClass.field("composePanel").get(overlayFrame)
                val composeContainer = composePanel.javaClass.field("_composeContainer").get(composePanel)
                val mediator = composeContainer.javaClass.field("mediator").get(composeContainer)
                val sceneDelegate = mediator.javaClass.field("scene\$delegate").get(mediator) as Lazy<*>
                val scene = sceneDelegate.value ?: error("Compose scene delegate returned null")
                val getSceneSizeMethod = scene.javaClass.declaredMethod("getSize-bOM6tXw")
                val intSizeClass = getSceneSizeMethod.returnType
                val setSceneSizeMethod = scene.javaClass.declaredMethod("setSize-fhxjrPA", intSizeClass)
                val intSizePackedValueMethod = intSizeClass.declaredMethod("getPackedValue")
                val intSizeWidthMethod = intSizeClass.declaredMethod("getWidth-impl", java.lang.Long.TYPE)
                val intSizeHeightMethod = intSizeClass.declaredMethod("getHeight-impl", java.lang.Long.TYPE)
                BridgeResolved(
                    composePanel = composePanel,
                    composeContainer = composeContainer,
                    mediator = mediator,
                    scene = scene,
                    setSceneSizeMethod = setSceneSizeMethod,
                    getSceneSizeMethod = getSceneSizeMethod,
                    intSizePackedValueMethod = intSizePackedValueMethod,
                    intSizeWidthMethod = intSizeWidthMethod,
                    intSizeHeightMethod = intSizeHeightMethod,
                )
            }
            val resolveError = resolved.exceptionOrNull()
            val bridgeResolved = resolved.getOrNull()
                ?: run {
                    logOverlayBridgeError(
                        "Compose scene size bridge could not be resolved.",
                        resolveError,
                    )
                    probeSession?.logEvent(
                        event = "compose-bridge-precheck",
                        sequence = null,
                        fields = mapOf(
                            "bridgeAvailable" to false,
                            "resolveError" to resolveError?.stackTraceToString(),
                        ),
                    )
                    return null
                }

            val sceneSize = OverlayComposeSizeBridge(
                probeSession = probeSession,
                composePanel = bridgeResolved.composePanel,
                composeContainer = bridgeResolved.composeContainer,
                mediator = bridgeResolved.mediator,
                scene = bridgeResolved.scene,
                setSceneSizeMethod = bridgeResolved.setSceneSizeMethod,
                getSceneSizeMethod = bridgeResolved.getSceneSizeMethod,
                intSizePackedValueMethod = bridgeResolved.intSizePackedValueMethod,
                intSizeWidthMethod = bridgeResolved.intSizeWidthMethod,
                intSizeHeightMethod = bridgeResolved.intSizeHeightMethod,
                bridgeAvailable = true,
            ).readSceneSize()
            val composeContainerTypeOk = bridgeResolved.composeContainer.javaClass.name == COMPOSE_CONTAINER_CLASS_NAME
            val sceneTypeOk = bridgeResolved.scene.javaClass.name == COMPOSE_SCENE_CLASS_NAME
            val bridgeAvailable = composeContainerTypeOk &&
                sceneTypeOk &&
                sceneSize.error == null
            if (!bridgeAvailable) {
                logOverlayBridgeError(
                    "Compose scene size bridge precheck failed: " +
                        "composeContainerTypeOk=$composeContainerTypeOk, " +
                        "sceneTypeOk=$sceneTypeOk, " +
                        "sceneSizeReadable=${sceneSize.error == null}.",
                    sceneSize.error?.let(::IllegalStateException),
                )
            }

            probeSession?.logEvent(
                event = "compose-bridge-precheck",
                sequence = null,
                fields = mapOf(
                    "composeContainerTypeOk" to composeContainerTypeOk,
                    "sceneTypeOk" to sceneTypeOk,
                    "setSceneSizeMethodOk" to true,
                    "getSceneSizeMethodOk" to true,
                    "mediatorOk" to true,
                    "sceneOk" to true,
                    "sceneSizeReadable" to (sceneSize.error == null),
                    "bridgeAvailable" to bridgeAvailable,
                    "composePanelClass" to bridgeResolved.composePanel.javaClass.name,
                    "composeContainerClass" to bridgeResolved.composeContainer.javaClass.name,
                    "mediatorClass" to bridgeResolved.mediator.javaClass.name,
                    "sceneClass" to bridgeResolved.scene.javaClass.name,
                    "setSceneSizeDeclaringClass" to bridgeResolved.setSceneSizeMethod.declaringClass.name,
                    "setSceneSizeSignature" to bridgeResolved.setSceneSizeMethod.toGenericString(),
                    "getSceneSizeDeclaringClass" to bridgeResolved.getSceneSizeMethod.declaringClass.name,
                    "getSceneSizeSignature" to bridgeResolved.getSceneSizeMethod.toGenericString(),
                    "intSizeClass" to bridgeResolved.getSceneSizeMethod.returnType.name,
                    "composeContainerIdentity" to System.identityHashCode(bridgeResolved.composeContainer),
                    "mediatorIdentity" to System.identityHashCode(bridgeResolved.mediator),
                    "sceneIdentity" to System.identityHashCode(bridgeResolved.scene),
                ) + sceneSize.toFields("precheckScene"),
            )

            return OverlayComposeSizeBridge(
                probeSession = probeSession,
                composePanel = bridgeResolved.composePanel,
                composeContainer = bridgeResolved.composeContainer,
                mediator = bridgeResolved.mediator,
                scene = bridgeResolved.scene,
                setSceneSizeMethod = bridgeResolved.setSceneSizeMethod,
                getSceneSizeMethod = bridgeResolved.getSceneSizeMethod,
                intSizePackedValueMethod = bridgeResolved.intSizePackedValueMethod,
                intSizeWidthMethod = bridgeResolved.intSizeWidthMethod,
                intSizeHeightMethod = bridgeResolved.intSizeHeightMethod,
                bridgeAvailable = bridgeAvailable,
            )
        }
    }
}

private data class BridgeResolved(
    val composePanel: Any,
    val composeContainer: Any,
    val mediator: Any,
    val scene: Any,
    val setSceneSizeMethod: Method,
    val getSceneSizeMethod: Method,
    val intSizePackedValueMethod: Method,
    val intSizeWidthMethod: Method,
    val intSizeHeightMethod: Method,
)

private data class SurfaceResolved(
    val composePanel: Any,
    val composeContainer: Any,
    val mediator: Any,
    val contentComponent: Any,
    val clipComponents: Any,
    val redrawerManager: Any,
    val redrawer: Any,
    val changeSizeMethod: Method,
    val stateFields: Map<String, Field>,
    val dimensionFields: List<Field>,
)

private data class SurfaceStateSnapshot(
    val swapChainInitialized: Boolean?,
    val device: Long?,
    val adapterMemorySize: Long?,
    val adapterName: String?,
    val contextHandler: Any?,
    val layer: Any?,
    val properties: Any?,
    val redrawerWidth: Int?,
    val redrawerHeight: Int?,
    val dimensionValues: Map<String, Any?>,
    val contentComponentSize: ProbeDimension,
    val clipComponentsSize: ProbeDimension,
    val layerSize: ProbeDimension,
) {
    fun toFields(prefix: String): Map<String, Any?> {
        val fields = LinkedHashMap<String, Any?>()
        fields["${prefix}SwapChainInitialized"] = swapChainInitialized
        fields["${prefix}Device"] = device
        fields["${prefix}AdapterMemorySize"] = adapterMemorySize
        fields["${prefix}AdapterName"] = adapterName
        fields["${prefix}ContextHandlerClass"] = contextHandler.surfaceLogClass()
        fields["${prefix}ContextHandlerIdentity"] = contextHandler.surfaceLogIdentity()
        fields["${prefix}ContextHandlerValue"] = contextHandler.surfaceLogValue()
        fields["${prefix}LayerClass"] = layer.surfaceLogClass()
        fields["${prefix}LayerIdentity"] = layer.surfaceLogIdentity()
        fields["${prefix}LayerValue"] = layer.surfaceLogValue()
        fields["${prefix}PropertiesClass"] = properties.surfaceLogClass()
        fields["${prefix}PropertiesIdentity"] = properties.surfaceLogIdentity()
        fields["${prefix}PropertiesValue"] = properties.surfaceLogValue()
        fields["${prefix}RedrawerWidth"] = redrawerWidth
        fields["${prefix}RedrawerHeight"] = redrawerHeight
        for ((name, value) in dimensionValues) {
            fields["${prefix}RedrawerDimension_$name"] = value
        }
        fields.putAll(contentComponentSize.toFields("${prefix}ContentComponent"))
        fields.putAll(clipComponentsSize.toFields("${prefix}ClipComponents"))
        fields.putAll(layerSize.toFields("${prefix}Layer"))
        return fields
    }
}

private data class FlushResolved(
    val scene: Any,
    val sceneRecomposer: Any,
    val flushDispatcher: Any,
    val flushMethod: Method,
    val immediateTasksField: Field,
    val relatedRecomposers: List<FlushRecomposerInfo>,
)

private data class FlushRecomposerInfo(
    val label: String,
    val recomposerIdentity: Int,
    val flushDispatcherIdentity: Int?,
    val flushDispatcherClass: String?,
)

private data class ProbeDimension(
    val width: Int?,
    val height: Int?,
    val raw: String?,
    val error: String?,
) {
    fun toFields(prefix: String): Map<String, Any?> = mapOf(
        "${prefix}Width" to width,
        "${prefix}Height" to height,
        "${prefix}Raw" to raw,
        "${prefix}Error" to error,
    )
}

private data class ProbeQueueSize(
    val size: Int?,
    val valueClass: String?,
    val valueIdentity: Int?,
    val error: String?,
) {
    fun toFields(prefix: String): Map<String, Any?> = mapOf(
        "${prefix}Size" to size,
        "${prefix}ValueClass" to valueClass,
        "${prefix}ValueIdentity" to valueIdentity,
        "${prefix}Error" to error,
    )
}

private data class SurfaceFieldReadError(
    val stackTrace: String,
)

private fun PlayerContentBounds.toProbeRect(): OverlayProbeRect = OverlayProbeRect(
    leftPx = leftPx,
    topPx = topPx,
    widthPx = widthPx,
    heightPx = heightPx,
)

private fun Class<*>.field(name: String): java.lang.reflect.Field {
    var current: Class<*>? = this
    while (current != null) {
        try {
            return current.getDeclaredField(name).apply { isAccessible = true }
        } catch (_: NoSuchFieldException) {
            current = current.superclass
        }
    }
    error("Field $name not found in ${this.name}")
}

private fun Class<*>.declaredMethod(name: String, vararg parameterTypes: Class<*>): Method =
    getDeclaredMethod(name, *parameterTypes).apply { isAccessible = true }

private fun logOverlayBridgeError(message: String, cause: Throwable?) {
    System.err.println("[Yanamix overlay][error] $message")
    cause?.printStackTrace(System.err)
}

private fun Class<*>.surfaceAllFields(): List<Field> =
    generateSequence(this) { it.superclass }
        .takeWhile { it != Any::class.java }
        .flatMap { clazz -> clazz.declaredFields.asSequence() }
        .onEach { field -> field.isAccessible = true }
        .toList()

private fun Field.readSurfaceValue(instance: Any): Any? =
    runCatching {
        isAccessible = true
        get(instance)
    }.getOrElse { error ->
        SurfaceFieldReadError(error.stackTraceToString())
    }

private fun Any?.surfaceComponentSize(): ProbeDimension =
    when (this) {
        null -> ProbeDimension(width = null, height = null, raw = "null", error = null)
        is Component -> runCatching {
            ProbeDimension(
                width = width,
                height = height,
                raw = size.toString(),
                error = null,
            )
        }.getOrElse { error ->
            ProbeDimension(
                width = null,
                height = null,
                raw = null,
                error = error.stackTraceToString(),
            )
        }
        else -> ProbeDimension(
            width = null,
            height = null,
            raw = null,
            error = "not java.awt.Component: ${javaClass.name}",
        )
    }

private fun Any?.surfaceLogClass(): String? = when (this) {
    null -> null
    is SurfaceFieldReadError -> SurfaceFieldReadError::class.java.name
    else -> javaClass.name
}

private fun Any?.surfaceLogIdentity(): Int? = when (this) {
    null,
    is SurfaceFieldReadError,
    -> null
    else -> System.identityHashCode(this)
}

private fun Any?.surfaceLogValue(): Any? = when (this) {
    null -> null
    is Number,
    is Boolean,
    is String,
    -> this
    is SurfaceFieldReadError -> this.stackTrace
    else -> "${javaClass.name}@${System.identityHashCode(this)}"
}

private fun surfaceRequestedSource(): String =
    if (SURFACE_HARDCODED_SIZE_ENABLED) "hardcoded" else "native"

private fun surfaceRequestedWidth(nativeWidth: Int): Int =
    if (SURFACE_HARDCODED_SIZE_ENABLED) SURFACE_HARDCODED_WIDTH else nativeWidth

private fun surfaceRequestedHeight(nativeHeight: Int): Int =
    if (SURFACE_HARDCODED_SIZE_ENABLED) SURFACE_HARDCODED_HEIGHT else nativeHeight

private fun Any.flushDispatcher(): Any? {
    val context = runCatching {
        javaClass.field("effectCoroutineContext").get(this) as? CoroutineContext
    }.getOrNull() ?: return null
    var dispatcher: Any? = null
    context.fold(Unit) { _, element ->
        if (element.javaClass.name == FLUSH_DISPATCHER_CLASS_NAME) {
            dispatcher = element
        }
    }
    return dispatcher
}

private fun pointerValue(hwnd: WinDef.HWND): Long =
    Pointer.nativeValue(hwnd.pointer)

private const val COMPOSE_CONTAINER_CLASS_NAME = "androidx.compose.ui.scene.ComposeContainer"
private const val COMPOSE_SCENE_CLASS_NAME = "androidx.compose.ui.scene.CanvasLayersComposeSceneImpl"
private const val RECOMPOSER_CLASS_NAME = "androidx.compose.runtime.Recomposer"
private const val FLUSH_DISPATCHER_CLASS_NAME = "androidx.compose.ui.platform.FlushCoroutineDispatcher"
private const val DIRECT3D_REDRAWER_CLASS_NAME = "org.jetbrains.skiko.redrawer.Direct3DRedrawer"
private const val SURFACE_REDRAWER_PATH =
    "ComposePanel._composeContainer.mediator.contentComponent\$receiver.clipComponents\$receiver.redrawerManager.redrawer"

private val SURFACE_STATE_FIELD_NAMES = setOf(
    "adapterMemorySize",
    "adapterName",
    "contextHandler",
    "device",
    "isSwapChainInitialized",
    "layer",
    "properties",
)

private const val OVERLAY_SET_WINDOW_POS_FLAGS =
    User32Ext.SWP_NOACTIVATE or
        User32Ext.SWP_NOZORDER or
        User32Ext.SWP_NOCOPYBITS

// 外部拖动区间内轮询鼠标键是否松开的间隔（毫秒）。非超时/非失败判定，仅观测「拖动是否已结束」的物理真值
// （拖窗一定按住鼠标，松开即结束）；区间外不运行。一帧级间隔即可（16ms≈60Hz），与 overlay 帧率同量级。
private const val EXTERNAL_DRAG_POLL_INTERVAL_MS = 16

// 任一鼠标键（左/中/右）是否按下。用于界定外部拖动区间的结束——不依赖 AltSnap 的 ENTER/EXIT 消息，
// 松开鼠标即真值结束，天然自愈（不会因消息丢失而永久停摆）。
private fun isAnyMouseButtonDown(): Boolean {
    val mask = 0x8000
    return (User32Ext.INSTANCE.GetAsyncKeyState(User32Ext.VK_LBUTTON).toInt() and mask) != 0 ||
        (User32Ext.INSTANCE.GetAsyncKeyState(User32Ext.VK_RBUTTON).toInt() and mask) != 0 ||
        (User32Ext.INSTANCE.GetAsyncKeyState(User32Ext.VK_MBUTTON).toInt() and mask) != 0
}

