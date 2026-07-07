package me.paxton.yanamix.videoplayer.ui

import androidx.compose.foundation.background
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.SwingPanel
import com.sun.jna.Native
import com.sun.jna.platform.win32.WinDef
import java.awt.BorderLayout
import java.awt.Canvas
import java.awt.EventQueue
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.HierarchyEvent
import javax.swing.JPanel
import me.paxton.yanamix.videoplayer.api.DesktopChildWindowPlayerSurface
import me.paxton.yanamix.videoplayer.api.MediaPlayer
import me.paxton.yanamix.videoplayer.api.PlayerError
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceRequest
import me.paxton.yanamix.videoplayer.ui.platform.Gdi32Ext
import me.paxton.yanamix.videoplayer.ui.platform.User32Ext

internal class PlayerSurfaceHandlesRef {
    var canvasHwnd: WinDef.HWND? by mutableStateOf(null)
        private set
    var canvas: Canvas? by mutableStateOf(null)
        private set
    var panel: JPanel? by mutableStateOf(null)
        private set

    internal fun set(canvas: Canvas, panel: JPanel) {
        this.canvas = canvas
        this.panel = panel
        if (canvas.isDisplayable) {
            val ptr = Native.getComponentPointer(canvas)
            this.canvasHwnd = ptr?.let { WinDef.HWND(it) }
        } else {
            canvas.addHierarchyListener { event ->
                if ((event.changeFlags and HierarchyEvent.DISPLAYABILITY_CHANGED.toLong()) != 0L &&
                    canvas.isDisplayable
                ) {
                    val ptr = Native.getComponentPointer(canvas)
                    this.canvasHwnd = ptr?.let { WinDef.HWND(it) }
                }
            }
        }
    }

    internal fun clear() {
        canvasHwnd = null
        canvas = null
        panel = null
    }
}

@Composable
internal actual fun PlayerSurfaceHost(
    player: MediaPlayer,
    onError: (PlayerError) -> Unit,
    modifier: Modifier,
) {
    PlayerSurfaceHostWithHandles(
        player = player,
        onError = onError,
        handlesRef = null,
        modifier = modifier,
    )
}

@Composable
internal fun PlayerSurfaceHostWithHandles(
    player: MediaPlayer,
    onError: (PlayerError) -> Unit,
    handlesRef: PlayerSurfaceHandlesRef?,
    modifier: Modifier = Modifier,
) {
    var surfaceRequest by remember { mutableStateOf<PlayerSurfaceRequest?>(null) }
    val childWindow = remember { ComposeDesktopChildWindow() }
    val surface = remember(childWindow) { DesktopChildWindowPlayerSurface(childWindow) }

    val pageColor = MaterialTheme.colorScheme.surface

    SwingPanel(
        background = pageColor,
        factory = {
            DesktopSurfacePanel(
                childWindow = childWindow,
                surface = surface,
                onSurfaceRequestChanged = { surfaceRequest = it },
            ).also { panel ->
                handlesRef?.set(childWindow, panel)
            }
        },
        modifier = modifier.background(pageColor),
    )

    DisposableEffect(childWindow) {
        onDispose {
            surfaceRequest = null
            handlesRef?.clear()
        }
    }

    BindPlayerSurfaceRequest(
        player = player,
        request = surfaceRequest,
        onError = onError,
    )
}

private class DesktopSurfacePanel(
    private val childWindow: ComposeDesktopChildWindow,
    private val surface: DesktopChildWindowPlayerSurface,
    private val onSurfaceRequestChanged: (PlayerSurfaceRequest?) -> Unit,
) : JPanel() {
    init {
        layout = BorderLayout()
        background = java.awt.Color.BLACK
        add(childWindow, BorderLayout.CENTER)
        childWindow.addComponentListener(
            object : ComponentAdapter() {
                override fun componentShown(e: ComponentEvent) {
                    publishSurface()
                    childWindow.refreshResizeBorderRegion()
                }

                override fun componentResized(e: ComponentEvent) {
                    publishSurface()
                    childWindow.refreshResizeBorderRegion()
                }

                override fun componentMoved(e: ComponentEvent) {
                    childWindow.refreshResizeBorderRegion()
                }
            },
        )
        childWindow.addHierarchyListener { event ->
            if ((event.changeFlags and HierarchyEvent.SHOWING_CHANGED.toLong()) != 0L) {
                publishSurface()
                childWindow.refreshResizeBorderRegion()
            }
        }
    }

    override fun addNotify() {
        super.addNotify()
        EventQueue.invokeLater { publishSurface() }
    }

    override fun removeNotify() {
        onSurfaceRequestChanged(null)
        super.removeNotify()
    }

    private fun publishSurface() {
        if (
            !childWindow.isDisplayable ||
            !childWindow.isShowing ||
            childWindow.width <= 0 ||
            childWindow.height <= 0
        ) {
            onSurfaceRequestChanged(null)
            return
        }
        onSurfaceRequestChanged(
            PlayerSurfaceRequest(
                surface = surface,
            ),
        )
    }
}

private class ComposeDesktopChildWindow : Canvas() {
    init {
        background = java.awt.Color.BLACK
    }

    /**
     * Carve the owner window's native resize-border strip out of this mpv `--wid` Canvas so a cursor
     * on a touched main-window edge falls through to the main window and triggers the system resize
     * cursor. `SetWindowRgn` also clips mpv's own child render window, so the whole video surface layer
     * yields the edge — the overlay above already does the same, but the overlay alone is not the top
     * hit-test target on the video region; this Canvas is.
     */
    fun refreshResizeBorderRegion() {
        refreshMpvSurfaceResizeBorderRegion(this)
    }
}

/**
 * Re-carve the owner-window resize-border strip out of the mpv `--wid` Canvas.
 *
 * Normally driven by the Canvas [ComponentAdapter] (resize/move). Fullscreen exit also needs it:
 * `enter()` clears the Canvas region via `SetWindowRgn(canvasHwnd, null)`, and on exit the Canvas
 * returns to its previous size, so AWT fires no `componentResized` and the region would otherwise
 * stay a full rect that blocks the main-window edge until an unrelated resize. The exit path calls
 * this directly to restore edge-drag immediately.
 */
internal fun refreshMpvSurfaceResizeBorderRegion(canvas: Canvas) {
    if (!canvas.isDisplayable || !canvas.isShowing || canvas.width <= 0 || canvas.height <= 0) return
    applyMpvSurfaceResizeBorderRegion(canvas)
}

/**
 * Re-carve the Canvas resize-border region after a fullscreen exit.
 *
 * `enter()` cleared the region via `SetWindowRgn(canvasHwnd, null)`; on exit the Canvas returns to its
 * previous size, so AWT fires no `componentResized` and the cleared (full-rect) region keeps blocking
 * the owner-window edge until an unrelated resize. The exit path can't carve synchronously: the panel
 * `revalidate()` and Compose's switch back to windowed bounds are queued on the EDT, so the final
 * geometry only settles after the exit call returns. Posting via [EventQueue.invokeLater] runs the
 * carve after those, and it gates on native geometry (validated inside the carve) instead of AWT
 * `isShowing`, which can read stale during the transition.
 */
internal fun recarveMpvSurfaceResizeBorderAfterFullscreenExit(canvas: Canvas) {
    EventQueue.invokeLater {
        if (canvas.isDisplayable) applyMpvSurfaceResizeBorderRegion(canvas)
    }
}

private fun applyMpvSurfaceResizeBorderRegion(canvas: Canvas) {
    val canvasPointer = Native.getComponentPointer(canvas) ?: return
    val canvasHwnd = WinDef.HWND(canvasPointer)
    val ownerHwnd = User32Ext.INSTANCE.GetAncestor(canvasHwnd, User32Ext.GA_ROOT) ?: return

    val canvasRect = WinDef.RECT()
    if (!User32Ext.INSTANCE.GetWindowRect(canvasHwnd, canvasRect)) return
    val canvasWidthPx = canvasRect.right - canvasRect.left
    val canvasHeightPx = canvasRect.bottom - canvasRect.top
    if (canvasWidthPx <= 0 || canvasHeightPx <= 0) return

    val ownerClientRect = WinDef.RECT()
    if (!User32Ext.INSTANCE.GetClientRect(ownerHwnd, ownerClientRect)) return
    val ownerClientSize = PlayerOverlayOwnerClientSize(
        widthPx = ownerClientRect.right - ownerClientRect.left,
        heightPx = ownerClientRect.bottom - ownerClientRect.top,
    )
    if (!ownerClientSize.isUsable) return

    val canvasTopLeft = WinDef.POINT(canvasRect.left, canvasRect.top)
    if (!User32Ext.INSTANCE.ScreenToClient(ownerHwnd, canvasTopLeft)) return

    // 全屏铺满时 owner 窗口被去除 WS_THICKFRAME（见 WindowsFullscreenController）以锁定尺寸；
    // 此时无 resize 边缘可让，用零边框让 Canvas region 铺满，画面贴到显示器边缘、消除页面色让出间隙。
    val resizeBorder = if (ownerWindowHasResizableFrame(ownerHwnd)) {
        val dpi = User32Ext.INSTANCE.GetDpiForWindow(ownerHwnd)
        val padded = User32Ext.INSTANCE.GetSystemMetricsForDpi(User32Ext.SM_CXPADDEDBORDER, dpi)
        PlayerOverlayResizeBorder(
            widthPx = User32Ext.INSTANCE.GetSystemMetricsForDpi(User32Ext.SM_CXFRAME, dpi) + padded,
            heightPx = User32Ext.INSTANCE.GetSystemMetricsForDpi(User32Ext.SM_CYFRAME, dpi) + padded,
        )
    } else {
        PlayerOverlayResizeBorder(widthPx = 0, heightPx = 0)
    }

    val regionBounds = playerOverlayWindowRegion(
        viewportBounds = PlayerContentBounds(
            leftPx = canvasTopLeft.x,
            topPx = canvasTopLeft.y,
            widthPx = canvasWidthPx,
            heightPx = canvasHeightPx,
        ),
        ownerClientSize = ownerClientSize,
        resizeBorder = resizeBorder,
    ) ?: return

    val region = Gdi32Ext.INSTANCE.CreateRectRgn(
        regionBounds.leftPx,
        regionBounds.topPx,
        regionBounds.rightPx,
        regionBounds.bottomPx,
    ) ?: run {
        System.err.println(
            "[Yanamix overlay][error] mpv surface resize-border region could not be created " +
                "(${regionBounds.widthPx}x${regionBounds.heightPx}); lastError=${Native.getLastError()}.",
        )
        return
    }
    if (User32Ext.INSTANCE.SetWindowRgn(canvasHwnd, region, true) == 0) {
        Gdi32Ext.INSTANCE.DeleteObject(region)
        System.err.println(
            "[Yanamix overlay][error] mpv surface resize-border region could not be applied; " +
                "lastError=${Native.getLastError()}.",
        )
    }
}
