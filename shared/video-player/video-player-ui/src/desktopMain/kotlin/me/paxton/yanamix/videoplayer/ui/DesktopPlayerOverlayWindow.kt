package me.paxton.yanamix.videoplayer.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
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
import me.paxton.yanamix.videoplayer.ui.platform.HWND_TOP
import me.paxton.yanamix.videoplayer.ui.platform.MainWindowProc
import me.paxton.yanamix.videoplayer.ui.platform.OverlayWindowProc
import me.paxton.yanamix.videoplayer.ui.platform.User32Ext

@Composable
internal fun DesktopPlayerOverlayWindow(
    ownerWindow: java.awt.Window,
    playerBounds: PlayerOverlayScreenBounds,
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
    val density = LocalDensity.current
    val initialWidth = with(density) { playerBounds.width.toDp() }
    val initialHeight = with(density) { playerBounds.height.toDp() }
    Window(
        onCloseRequest = { /* Overlay follows the player page lifecycle. */ },
        transparent = true,
        undecorated = true,
        resizable = false,
        state = WindowState(width = initialWidth, height = initialHeight),
        title = "Player Overlay",
    ) {
        var installation by remember { mutableStateOf<PlayerOverlayWindowInstallation?>(null) }

        DisposableEffect(ownerWindow) {
            val overlayFrame = window as? JFrame
            val ownerHwnd = WinDef.HWND(Native.getWindowPointer(ownerWindow))
            val overlayHwnd = overlayFrame?.let { WinDef.HWND(Native.getWindowPointer(it)) }
            installation = overlayHwnd?.let { setupOverlayWindow(ownerHwnd, it) }

            onDispose {
                installation?.close()
                installation = null
            }
        }

        DisposableEffect(installation, playerBounds) {
            installation?.syncBounds(playerBounds)
            onDispose { }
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

private fun setupOverlayWindow(ownerHwnd: WinDef.HWND, overlayHwnd: WinDef.HWND): PlayerOverlayWindowInstallation {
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

    val sync = PlayerOverlayWindowSync(overlayHwnd)
    val originalOwnerProc = User32Ext.INSTANCE.GetWindowLongPtrA(ownerHwnd, User32Ext.GWL_WNDPROC)
    val mainProc = MainWindowProc(originalOwnerProc, sync)
    User32Ext.INSTANCE.SetWindowLongPtrA(
        ownerHwnd,
        User32Ext.GWL_WNDPROC,
        LONG_PTR(Pointer.nativeValue(CallbackReference.getFunctionPointer(mainProc))),
    )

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
    fun syncBounds(bounds: PlayerOverlayScreenBounds) {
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
    private val overlayHwnd: WinDef.HWND,
) {
    @Volatile
    private var lastBounds: PlayerOverlayScreenBounds? = null

    @Volatile
    private var syncPending: Boolean = false

    fun syncBounds(bounds: PlayerOverlayScreenBounds) {
        lastBounds = bounds
        scheduleSync()
    }

    fun syncBounds() {
        scheduleSync()
    }

    private fun scheduleSync() {
        if (!EventQueue.isDispatchThread()) {
            EventQueue.invokeLater { scheduleSync() }
            return
        }
        if (syncPending) return
        syncPending = true
        // AWT/SwingPanel can publish several resize/move notifications during one layout pass.
        // Posting one EDT task applies only the latest complete surface HWND snapshot without
        // adding a timed debounce or dropping the final geometry update.
        EventQueue.invokeLater {
            syncPending = false
            syncNow()
        }
    }

    private fun syncNow() {
        val bounds = latestUsableOverlayBounds(lastBounds)
        if (bounds == null || !syncOverlayBounds(overlayHwnd, bounds)) {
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

    fun onActivationChanged(activated: Boolean) {
        if (activated) scheduleSync()
    }
}

private fun syncOverlayBounds(overlayHwnd: WinDef.HWND, bounds: PlayerOverlayScreenBounds): Boolean {
    require(EventQueue.isDispatchThread()) { "syncOverlayBounds must be called on AWT EDT" }
    val sourceHwnd = WinDef.HWND(Pointer(bounds.sourceHwnd))
    val rect = WinDef.RECT()
    if (!User32Ext.INSTANCE.GetWindowRect(sourceHwnd, rect)) return false
    val width = rect.right - rect.left
    val height = rect.bottom - rect.top
    if (width <= 0 || height <= 0) return false

    val hdwp = User32Ext.INSTANCE.BeginDeferWindowPos(1)
    if (hdwp.toLong() == 0L) return false
    val hdwp2 = User32Ext.INSTANCE.DeferWindowPos(
        hdwp,
        overlayHwnd,
        HWND_TOP,
        rect.left,
        rect.top,
        width,
        height,
        User32Ext.SWP_NOACTIVATE,
    )
    if (hdwp2.toLong() == 0L) return false
    if (!User32Ext.INSTANCE.EndDeferWindowPos(hdwp2)) return false
    User32Ext.INSTANCE.ShowWindow(overlayHwnd, User32Ext.SW_SHOWNOACTIVATE)
    return true
}
