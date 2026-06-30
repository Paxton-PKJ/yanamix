package me.paxton.yanamix.videoplayer.ui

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
import me.paxton.yanamix.videoplayer.ui.platform.isPointerButtonDown
import me.paxton.yanamix.videoplayer.ui.platform.isShortcutModifierDown
import me.paxton.yanamix.videoplayer.ui.platform.shouldKeepOverlayHiddenForShortcutBypass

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
    danmakuContent: (@Composable () -> Unit)? = null,
    danmakuPanelContent: (@Composable () -> Unit)? = null,
    overlayHandlesRef: OverlayWindowHandlesRef? = null,
) {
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
                danmakuContent?.invoke()
                PlayerOverlayContent(
                    state = state,
                    position = position,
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
                    danmakuPanelContent = danmakuPanelContent,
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
        }).maskFullscreenUntilFirstFrame(isFullscreen, hasRenderedFirstFrame),
    ) {
        content()
    }
}

/**
 * Between entering fullscreen and mpv presenting its first frame, mpv's `--wid` d3d11 swapchain is
 * still sized to the embedded bind size (e.g. 720x512) and renders that stale box into the top-left of
 * the fullscreen canvas. That surface is invisible to every Win32 window API (the canvas HWND, its
 * child, and mpv's osd are all already monitor-sized) and composites above the canvas GDI, so no
 * window resize or GDI repaint can cover it. The overlay is the one layer composited above the canvas;
 * fill it opaque black until the backend reports the first rendered frame, then go fully transparent so
 * the video shows. Keyed on the first-frame signal, NOT the player state: mpv reports Playing at
 * file-loaded — before its video output is reconfigured to the fullscreen size — so a state-based gate
 * lifts the mask while the stale swapchain box is still on screen.
 */
private fun Modifier.maskFullscreenUntilFirstFrame(
    isFullscreen: Boolean,
    hasRenderedFirstFrame: Boolean,
): Modifier = if (isFullscreen && !hasRenderedFirstFrame) {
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

    val sync = PlayerOverlayWindowSync(
        ownerHwnd,
        overlayHwnd,
        probeSession,
        composeSizeBridge,
        preallocatedSizeResult.size,
        viewportState,
        requestRebuild,
    )
    val originalOverlayProc = User32Ext.INSTANCE.GetWindowLongPtrA(overlayHwnd, User32Ext.GWL_WNDPROC)
    val overlayProc = OverlayWindowProc(
        originalProc = originalOverlayProc,
        probeSession = probeSession,
        viewportState = viewportState,
        onShortcutBypassRequested = sync::onShortcutBypassRequested,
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
    sync.startShortcutBypassPolling()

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
) {
    @Volatile
    private var lastBounds: PlayerContentBounds? = null

    @Volatile
    private var syncPending: Boolean = false

    @Volatile
    private var isDragging: Boolean = false

    @Volatile
    private var disabled: Boolean = false

    fun disable() {
        disabled = true
        shortcutBypassPollTimer.stop()
    }

    fun enable() {
        disabled = false
        if (EventQueue.isDispatchThread()) {
            syncLatestContentBounds(TRIGGER_COMPOSE_BOUNDS)
            shortcutBypassPollTimer.start()
        } else {
            EventQueue.invokeLater {
                syncLatestContentBounds(TRIGGER_COMPOSE_BOUNDS)
                shortcutBypassPollTimer.start()
            }
        }
    }

    @Volatile
    private var dragStartLeftPx: Int = 0

    @Volatile
    private var dragStartTopPx: Int = 0

    @Volatile
    private var ownerCallbackDiagnosticsLogged: Boolean = false

    @Volatile
    private var hiddenForShortcutBypass: Boolean = false

    private val shortcutBypassPollTimer = Timer(SHORTCUT_BYPASS_POLL_INTERVAL_MS) {
        pollShortcutBypassState()
    }.apply {
        isRepeats = true
        setCoalesce(true)
    }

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

    fun startShortcutBypassPolling() {
        require(EventQueue.isDispatchThread()) {
            "PlayerOverlayWindowSync.startShortcutBypassPolling must be called on AWT EDT"
        }
        pollShortcutBypassState()
        shortcutBypassPollTimer.start()
    }

    fun close() {
        require(EventQueue.isDispatchThread()) { "PlayerOverlayWindowSync.close must be called on AWT EDT" }
        shortcutBypassPollTimer.stop()
    }

    fun onShortcutBypassRequested() {
        hideForShortcutBypass(
            source = "nchittest",
            sequence = null,
            modifierDown = true,
            pointerButtonDown = isPointerButtonDown(),
            cursorInViewport = true,
        )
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
        // Minimized owner windows do not provide a meaningful client rectangle for overlay placement.
        if (User32Ext.INSTANCE.IsIconic(ownerHwnd)) return
        val bounds = lastBounds?.takeIf { it.widthPx > 0 && it.heightPx > 0 }
        val sequence = bounds?.let { probeSession?.newSequence(trigger, it.toProbeRect()) }
        if (bounds != null) {
            probeSession?.logEvent(trigger, sequence)
        }
        val suppressOverlayShow = refreshShortcutBypassHiddenState(
            source = trigger,
            sequence = sequence,
        )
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
                showOverlay = !suppressOverlayShow,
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
        val suppressOverlayShow = refreshShortcutBypassHiddenState(
            source = "owner-client-sync",
            sequence = sequence,
        )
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
                showOverlay = showOverlay && !suppressOverlayShow,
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

    private fun pollShortcutBypassState() {
        if (!EventQueue.isDispatchThread()) {
            EventQueue.invokeLater { pollShortcutBypassState() }
            return
        }
        val wasHidden = hiddenForShortcutBypass
        val keepHidden = refreshShortcutBypassHiddenState(
            source = "poll",
            sequence = null,
        )
        if (wasHidden && !keepHidden) {
            syncLatestContentBounds(TRIGGER_SHORTCUT_BYPASS_RESTORE)
        }
    }

    private fun refreshShortcutBypassHiddenState(
        source: String,
        sequence: PlayerOverlayProbeSequence?,
    ): Boolean {
        val cursorInViewport = isCursorInsideOverlayViewport()
        val modifierDown = isShortcutModifierDown() && cursorInViewport
        val pointerButtonDown = isPointerButtonDown()
        val keepHidden = shouldKeepOverlayHiddenForShortcutBypass(
            modifierDown = modifierDown,
            pointerButtonDown = pointerButtonDown,
            hiddenForShortcutBypass = hiddenForShortcutBypass,
        )
        if (keepHidden) {
            hideForShortcutBypass(
                source = source,
                sequence = sequence,
                modifierDown = modifierDown,
                pointerButtonDown = pointerButtonDown,
                cursorInViewport = cursorInViewport,
            )
            return true
        }
        if (hiddenForShortcutBypass) {
            hiddenForShortcutBypass = false
            probeSession?.logEvent(
                event = "shortcut-bypass-visibility",
                sequence = sequence,
                fields = mapOf(
                    "status" to "restore-ready",
                    "source" to source,
                    "modifierDown" to modifierDown,
                    "pointerButtonDown" to pointerButtonDown,
                    "cursorInViewport" to cursorInViewport,
                ),
            )
        }
        return false
    }

    private fun hideForShortcutBypass(
        source: String,
        sequence: PlayerOverlayProbeSequence?,
        modifierDown: Boolean,
        pointerButtonDown: Boolean,
        cursorInViewport: Boolean,
    ) {
        if (hiddenForShortcutBypass) return
        hiddenForShortcutBypass = true
        val previousVisible = User32Ext.INSTANCE.ShowWindow(overlayHwnd, User32Ext.SW_HIDE)
        probeSession?.logEvent(
            event = "shortcut-bypass-visibility",
            sequence = sequence,
            fields = mapOf(
                "status" to "hidden",
                "source" to source,
                "modifierDown" to modifierDown,
                "pointerButtonDown" to pointerButtonDown,
                "cursorInViewport" to cursorInViewport,
                "showWindowPreviousVisible" to previousVisible,
                "pollIntervalMs" to SHORTCUT_BYPASS_POLL_INTERVAL_MS,
            ),
        )
    }

    private fun isCursorInsideOverlayViewport(): Boolean {
        val viewport = viewportState.viewport ?: return false
        val cursor = WinDef.POINT()
        if (!User32Ext.INSTANCE.GetCursorPos(cursor)) return false
        val overlayRect = WinDef.RECT()
        if (!User32Ext.INSTANCE.GetWindowRect(overlayHwnd, overlayRect)) return false
        val x = cursor.x - overlayRect.left
        val y = cursor.y - overlayRect.top
        return x >= 0 &&
            y >= 0 &&
            x < viewport.widthPx &&
            y < viewport.heightPx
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
): Boolean {
    val overlayBounds = playerOverlayPreallocatedBounds(viewportBounds, preallocatedSize) ?: return false
    val topLeft = WinDef.POINT(overlayBounds.leftPx, overlayBounds.topPx)
    if (!User32Ext.INSTANCE.ClientToScreen(ownerHwnd, topLeft)) return false

    probeSession?.beginSetWindowPos(sequence)
    val setWindowPosResult = try {
        User32Ext.INSTANCE.SetWindowPos(
            overlayHwnd,
            null,
            topLeft.x,
            topLeft.y,
            overlayBounds.widthPx,
            overlayBounds.heightPx,
            OVERLAY_SET_WINDOW_POS_FLAGS,
        )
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

// AltSnap can choose the top HWND with WindowFromPoint before sending WM_NCHITTEST,
// and this no-activate owned overlay does not receive global modifier-only key events.
// The one-frame Swing timer is an observation cadence while the overlay exists, not a timeout,
// so the overlay can hide before modifier+mouse window operations select their target.
private const val SHORTCUT_BYPASS_POLL_INTERVAL_MS = 16
