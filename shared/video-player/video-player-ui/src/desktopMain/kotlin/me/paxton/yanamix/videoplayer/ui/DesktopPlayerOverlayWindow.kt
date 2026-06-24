package me.paxton.yanamix.videoplayer.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.WindowState
import com.sun.jna.CallbackReference
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.BaseTSD.LONG_PTR
import com.sun.jna.platform.win32.WinDef
import java.awt.EventQueue
import javax.swing.JFrame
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
import me.paxton.yanamix.videoplayer.ui.platform.MainWindowProc
import me.paxton.yanamix.videoplayer.ui.platform.OverlayWindowProc
import me.paxton.yanamix.videoplayer.ui.platform.User32Ext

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
    onPlayPause: () -> Unit,
    onSeek: (kotlin.time.Duration) -> Unit,
    onStop: () -> Unit,
    onExit: () -> Unit,
    onVideoSelected: (PlayerVideoTrack) -> Unit,
    onAudioSelected: (PlayerAudioTrack) -> Unit,
    onSubtitleSelected: (PlayerSubtitleTrack?) -> Unit,
    onSourceSelected: (PlayerMediaSource) -> Unit,
) {
    val overlayWindowState = remember {
        WindowState(
            position = WindowPosition.PlatformDefault,
            width = 800.dp,
            height = 600.dp,
        )
    }
    var installation by remember { mutableStateOf<PlayerOverlayWindowInstallation?>(null) }

    DisposableEffect(installation, contentBounds) {
        installation?.syncBounds(contentBounds)
        onDispose { }
    }

    Window(
        onCloseRequest = { /* Overlay follows the player page lifecycle. */ },
        transparent = true,
        undecorated = true,
        resizable = false,
        state = overlayWindowState,
        title = "Player Overlay",
    ) {
        DisposableEffect(ownerWindow) {
            val overlayFrame = window as? JFrame
            val ownerHwnd = WinDef.HWND(Native.getWindowPointer(ownerWindow))
            val overlayHwnd = overlayFrame?.let { WinDef.HWND(Native.getWindowPointer(it)) }
            installation = overlayHwnd?.let { setupOverlayWindow(ownerHwnd, it, contentBounds) }

            onDispose {
                installation?.close()
                installation = null
            }
        }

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
        )
    }
}

private fun setupOverlayWindow(
    ownerHwnd: WinDef.HWND,
    overlayHwnd: WinDef.HWND,
    initialBounds: PlayerContentBounds,
): PlayerOverlayWindowInstallation {
    require(EventQueue.isDispatchThread()) { "setupOverlayWindow must be called on AWT EDT" }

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

    val originalOverlayProc = User32Ext.INSTANCE.GetWindowLongPtrA(overlayHwnd, User32Ext.GWL_WNDPROC)
    val overlayProc = OverlayWindowProc(originalOverlayProc)
    User32Ext.INSTANCE.SetWindowLongPtrA(
        overlayHwnd,
        User32Ext.GWL_WNDPROC,
        LONG_PTR(Pointer.nativeValue(CallbackReference.getFunctionPointer(overlayProc))),
    )

    val sync = PlayerOverlayWindowSync(ownerHwnd, overlayHwnd)
    val originalOwnerProc = User32Ext.INSTANCE.GetWindowLongPtrA(ownerHwnd, User32Ext.GWL_WNDPROC)
    val mainProc = MainWindowProc(originalOwnerProc, sync)
    User32Ext.INSTANCE.SetWindowLongPtrA(
        ownerHwnd,
        User32Ext.GWL_WNDPROC,
        LONG_PTR(Pointer.nativeValue(CallbackReference.getFunctionPointer(mainProc))),
    )
    sync.syncBounds(initialBounds)

    return PlayerOverlayWindowInstallation(
        ownerHwnd = ownerHwnd,
        overlayHwnd = overlayHwnd,
        originalOwner = originalOwner,
        originalOwnerProc = originalOwnerProc,
        originalOverlayProc = originalOverlayProc,
        overlayProc = overlayProc,
        mainProc = mainProc,
        sync = sync,
    )
}

private class PlayerOverlayWindowInstallation(
    private val ownerHwnd: WinDef.HWND,
    private val overlayHwnd: WinDef.HWND,
    private val originalOwner: LONG_PTR,
    private val originalOwnerProc: LONG_PTR,
    private val originalOverlayProc: LONG_PTR,
    @Suppress("unused") private val overlayProc: OverlayWindowProc,
    @Suppress("unused") private val mainProc: MainWindowProc,
    private val sync: PlayerOverlayWindowSync,
) : AutoCloseable {
    fun syncBounds(bounds: PlayerContentBounds) {
        sync.syncBounds(bounds)
    }

    override fun close() {
        require(EventQueue.isDispatchThread()) { "PlayerOverlayWindowInstallation.close must be called on AWT EDT" }
        User32Ext.INSTANCE.SetWindowLongPtrA(ownerHwnd, User32Ext.GWL_WNDPROC, originalOwnerProc)
        User32Ext.INSTANCE.SetWindowLongPtrA(overlayHwnd, User32Ext.GWL_WNDPROC, originalOverlayProc)
        User32Ext.INSTANCE.SetWindowLongPtrA(overlayHwnd, User32Ext.GWL_HWNDPARENT, originalOwner)
    }
}

internal class PlayerOverlayWindowSync(
    private val ownerHwnd: WinDef.HWND,
    private val overlayHwnd: WinDef.HWND,
) {
    @Volatile
    private var lastBounds: PlayerContentBounds? = null

    @Volatile
    private var syncPending: Boolean = false

    @Volatile
    private var isDragging: Boolean = false

    @Volatile
    private var dragStartLeftPx: Int = 0

    @Volatile
    private var dragStartTopPx: Int = 0

    fun syncBounds(bounds: PlayerContentBounds) {
        lastBounds = bounds
        if (isDragging) return
        if (EventQueue.isDispatchThread()) {
            syncLatestContentBounds()
        } else {
            EventQueue.invokeLater {
                if (!isDragging) syncLatestContentBounds()
            }
        }
    }

    fun onOwnerWindowPosChanged() {
        syncFromCurrentOwnerClient()
    }

    fun onOwnerEnterSizeMove() {
        val bounds = lastBounds
        // Native resize enters a modal Win32 loop where Compose layouts do not run.
        // Keep the content offset from the start of this drag; breakpoint/layout changes
        // are corrected by the next Compose relayout after WM_EXITSIZEMOVE.
        dragStartLeftPx = bounds?.leftPx ?: 0
        dragStartTopPx = bounds?.topPx ?: 0
        isDragging = true
    }

    fun onOwnerExitSizeMove() {
        if (isDragging) {
            syncFromCurrentOwnerClient()
        }
        isDragging = false
        dragStartLeftPx = 0
        dragStartTopPx = 0
    }

    private fun scheduleSync() {
        if (!EventQueue.isDispatchThread()) {
            EventQueue.invokeLater { scheduleSync() }
            return
        }
        if (syncPending) return
        syncPending = true
        EventQueue.invokeLater {
            syncPending = false
            syncFromCurrentOwnerClient()
        }
    }

    private fun syncLatestContentBounds() {
        // Minimized owner windows do not provide a meaningful client rectangle for overlay placement.
        if (User32Ext.INSTANCE.IsIconic(ownerHwnd)) return
        val bounds = lastBounds?.takeIf { it.widthPx > 0 && it.heightPx > 0 }
        if (bounds == null || !syncOverlayBounds(ownerHwnd, overlayHwnd, bounds)) {
            User32Ext.INSTANCE.ShowWindow(overlayHwnd, User32Ext.SW_HIDE)
        }
    }

    private fun syncFromCurrentOwnerClient() {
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
        if (bounds == null || !syncOverlayBounds(ownerHwnd, overlayHwnd, bounds)) {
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

    fun onRestored() {
        if (!EventQueue.isDispatchThread()) {
            EventQueue.invokeLater { onRestored() }
            return
        }
        scheduleSync()
    }
}

private fun syncOverlayBounds(
    ownerHwnd: WinDef.HWND,
    overlayHwnd: WinDef.HWND,
    bounds: PlayerContentBounds,
): Boolean {
    val topLeft = WinDef.POINT(bounds.leftPx, bounds.topPx)
    if (!User32Ext.INSTANCE.ClientToScreen(ownerHwnd, topLeft)) return false

    if (!User32Ext.INSTANCE.SetWindowPos(
        overlayHwnd,
        null,
        topLeft.x,
        topLeft.y,
        bounds.widthPx,
        bounds.heightPx,
        OVERLAY_SET_WINDOW_POS_FLAGS,
    )) return false
    User32Ext.INSTANCE.ShowWindow(overlayHwnd, User32Ext.SW_SHOWNOACTIVATE)
    return true
}

private const val OVERLAY_SET_WINDOW_POS_FLAGS =
    User32Ext.SWP_NOACTIVATE or
        User32Ext.SWP_NOZORDER or
        User32Ext.SWP_NOREDRAW or
        User32Ext.SWP_NOCOPYBITS
