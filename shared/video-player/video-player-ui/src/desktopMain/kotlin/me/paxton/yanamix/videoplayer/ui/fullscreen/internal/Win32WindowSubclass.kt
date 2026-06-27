package me.paxton.yanamix.videoplayer.ui.fullscreen.internal

import com.sun.jna.CallbackReference
import com.sun.jna.Pointer
import com.sun.jna.Structure
import com.sun.jna.platform.win32.BaseTSD.LONG_PTR
import com.sun.jna.platform.win32.WinDef
import me.paxton.yanamix.videoplayer.ui.platform.Gdi32Ext
import me.paxton.yanamix.videoplayer.ui.platform.User32Ext
import me.paxton.yanamix.videoplayer.ui.platform.WindowProc

@Structure.FieldOrder("hwnd", "hwndInsertAfter", "x", "y", "cx", "cy", "flags")
internal class WINDOWPOS() : Structure() {
    @JvmField var hwnd: WinDef.HWND? = null
    @JvmField var hwndInsertAfter: WinDef.HWND? = null
    @JvmField var x: Int = 0
    @JvmField var y: Int = 0
    @JvmField var cx: Int = 0
    @JvmField var cy: Int = 0
    @JvmField var flags: Int = 0

    constructor(pointer: Pointer) : this() {
        useMemory(pointer)
        read()
    }
}

@Structure.FieldOrder(
    "ptReservedX", "ptReservedY",
    "ptMaxSizeX", "ptMaxSizeY",
    "ptMaxPositionX", "ptMaxPositionY",
    "ptMinTrackSizeX", "ptMinTrackSizeY",
    "ptMaxTrackSizeX", "ptMaxTrackSizeY",
)
internal class MINMAXINFO() : Structure() {
    @JvmField var ptReservedX: Int = 0
    @JvmField var ptReservedY: Int = 0
    @JvmField var ptMaxSizeX: Int = 0
    @JvmField var ptMaxSizeY: Int = 0
    @JvmField var ptMaxPositionX: Int = 0
    @JvmField var ptMaxPositionY: Int = 0
    @JvmField var ptMinTrackSizeX: Int = 0
    @JvmField var ptMinTrackSizeY: Int = 0
    @JvmField var ptMaxTrackSizeX: Int = 0
    @JvmField var ptMaxTrackSizeY: Int = 0

    constructor(pointer: Pointer) : this() {
        useMemory(pointer)
        read()
    }
}

internal class FullscreenCanvasSubclass(
    private val originalProc: LONG_PTR,
    private val overlayHwnd: WinDef.HWND,
    private val onCanvasDestroyed: () -> Unit,
) : WindowProc {
    @Volatile
    var isFullscreen: Boolean = false

    @Volatile
    var ourPositionChangeInProgress: Boolean = false

    // Target monitor rect (screen px). While fullscreen, any external SetWindowPos on the canvas
    // (AWT peer re-syncing to embedded bounds, DPI reposition) is rewritten to this rect instead of
    // merely blocked, so the canvas can never settle at the stale embedded top-left geometry.
    @Volatile
    var monitorLeft: Int = 0

    @Volatile
    var monitorTop: Int = 0

    @Volatile
    var monitorWidth: Int = 0

    @Volatile
    var monitorHeight: Int = 0

    override fun callback(
        hWnd: WinDef.HWND,
        uMsg: Int,
        wParam: LONG_PTR,
        lParam: LONG_PTR,
    ): LONG_PTR {
        when (uMsg) {
            User32Ext.WM_GETMINMAXINFO -> {
                if (isFullscreen) {
                    val mmi = MINMAXINFO(Pointer(lParam.toLong()))
                    mmi.ptMaxTrackSizeX = 32767
                    mmi.ptMaxTrackSizeY = 32767
                    mmi.ptMaxSizeX = 32767
                    mmi.ptMaxSizeY = 32767
                    mmi.write()
                    return LONG_PTR(0)
                }
            }
            User32Ext.WM_ERASEBKGND -> {
                if (isFullscreen) {
                    // The reparented top-level canvas is no longer painted by AWT, and while mpv is
                    // still loading it has no VO/frame. Without this the window class's default white
                    // brush shows through (the "white screen while loading" symptom). Paint black so
                    // the fullscreen canvas is black until mpv's first frame presents.
                    val hdc = WinDef.HDC(Pointer(wParam.toLong()))
                    val rect = WinDef.RECT()
                    if (User32Ext.INSTANCE.GetClientRect(hWnd, rect)) {
                        val brush = Gdi32Ext.INSTANCE.GetStockObject(Gdi32Ext.BLACK_BRUSH)
                        User32Ext.INSTANCE.FillRect(hdc, rect, brush)
                    }
                    return LONG_PTR(1)
                }
            }
            User32Ext.WM_WINDOWPOSCHANGING -> {
                if (isFullscreen) {
                    if (ourPositionChangeInProgress) {
                        // Our own SetWindowPos: let it through to the original proc so DefWindowProc
                        // emits WM_SIZE. mpv (vo=gpu-next, --wid) resizes its d3d11 swapchain to the
                        // canvas client area only when it sees WM_SIZE; swallowing this leaves the
                        // video rendering at the bind-time size (720x512) in the top-left of an
                        // otherwise-fullscreen canvas. No rect rewrite needed — we set the rect.
                        // fall through to CallWindowProcA below
                    } else if (monitorWidth > 0 && monitorHeight > 0) {
                        // Rewrite external reposition attempts to the full monitor rect, then forward
                        // to the original proc (so WM_SIZE still fires for mpv) instead of consuming.
                        // The AWT peer re-issues SetWindowPos with the canvas's embedded bounds after
                        // SetParent(null); pinning to the monitor rect keeps the canvas fullscreen.
                        val wp = WINDOWPOS(Pointer(lParam.toLong()))
                        wp.x = monitorLeft
                        wp.y = monitorTop
                        wp.cx = monitorWidth
                        wp.cy = monitorHeight
                        wp.flags = wp.flags and (User32Ext.SWP_NOMOVE or User32Ext.SWP_NOSIZE).inv()
                        wp.write()
                        // fall through to CallWindowProcA below
                    } else {
                        val wp = WINDOWPOS(Pointer(lParam.toLong()))
                        wp.flags = wp.flags or User32Ext.SWP_NOMOVE or User32Ext.SWP_NOSIZE
                        wp.write()
                        // fall through to CallWindowProcA below
                    }
                }
            }
            User32Ext.WM_WINDOWPOSCHANGED -> {
                // Do NOT consume this: DefWindowProc's handling of WM_WINDOWPOSCHANGED is what emits
                // WM_SIZE, which mpv needs to resize its d3d11 swapchain to the fullscreen canvas.
                // The position is already pinned in WM_WINDOWPOSCHANGING, so forwarding is safe.
            }
            User32Ext.WM_SETFOCUS -> {
                if (isFullscreen) {
                    User32Ext.INSTANCE.SetFocus(overlayHwnd)
                    return LONG_PTR(0)
                }
            }
            User32Ext.WM_DESTROY -> {
                onCanvasDestroyed()
            }
        }
        return User32Ext.INSTANCE.CallWindowProcA(originalProc, hWnd, uMsg, wParam, lParam)
    }

    /**
     * No-op. Window-level resizing of the --wid canvas cannot grow mpv's win32/d3d11 render area:
     * verified that mpv's osd-dimensions stay at the embedded bind size (e.g. 720x512) after the
     * canvas, its children, and WM_SIZE are all driven to the monitor size, and any real resize
     * delta only produces visible flicker. The loading-case residual swapchain box is instead masked
     * by the overlay (see DesktopPlayerOverlayWindow.maskFullscreenUntilFirstFrame) until mpv's first
     * frame. Kept as a stable hook so existing call sites compile unchanged.
     */
    fun resizeMpvSurfaceToFullscreen(@Suppress("UNUSED_PARAMETER") canvasHwnd: WinDef.HWND): Boolean {
        return true
    }
}

internal class FullscreenOverlaySubclass(
    private val originalProc: LONG_PTR,
    private val onOverlayDestroyed: () -> Unit,
) : WindowProc {
    @Volatile
    var isFullscreen: Boolean = false

    @Volatile
    var ourPositionChangeInProgress: Boolean = false

    override fun callback(
        hWnd: WinDef.HWND,
        uMsg: Int,
        wParam: LONG_PTR,
        lParam: LONG_PTR,
    ): LONG_PTR {
        when (uMsg) {
            User32Ext.WM_GETMINMAXINFO -> {
                if (isFullscreen) {
                    val mmi = MINMAXINFO(Pointer(lParam.toLong()))
                    mmi.ptMaxTrackSizeX = 32767
                    mmi.ptMaxTrackSizeY = 32767
                    mmi.ptMaxSizeX = 32767
                    mmi.ptMaxSizeY = 32767
                    mmi.write()
                    return LONG_PTR(0)
                }
            }
            User32Ext.WM_WINDOWPOSCHANGING -> {
                if (isFullscreen) {
                    if (ourPositionChangeInProgress) {
                        // Forward to Compose's original WndProc so it prepares its Skia render
                        // surface for the new size, then clear any restrictive flags it may add.
                        val result = User32Ext.INSTANCE.CallWindowProcA(
                            originalProc, hWnd, uMsg, wParam, lParam,
                        )
                        val wp = WINDOWPOS(Pointer(lParam.toLong()))
                        wp.flags = wp.flags and (User32Ext.SWP_NOSIZE or User32Ext.SWP_NOMOVE).inv()
                        wp.write()
                        return result
                    } else {
                        val wp = WINDOWPOS(Pointer(lParam.toLong()))
                        wp.flags = wp.flags or User32Ext.SWP_NOMOVE or User32Ext.SWP_NOSIZE
                        wp.write()
                    }
                }
            }
            User32Ext.WM_WINDOWPOSCHANGED -> {
                if (isFullscreen && !ourPositionChangeInProgress) {
                    return LONG_PTR(0)
                }
            }
            User32Ext.WM_ACTIVATE -> {
                if (isFullscreen && wParam.toInt() != User32Ext.WA_INACTIVE) {
                    User32Ext.INSTANCE.SetFocus(hWnd)
                }
            }
            User32Ext.WM_DESTROY -> {
                onOverlayDestroyed()
            }
        }
        return User32Ext.INSTANCE.CallWindowProcA(originalProc, hWnd, uMsg, wParam, lParam)
    }
}

internal class FullscreenSubclassInstallation(
    private val canvasHwnd: WinDef.HWND,
    private val overlayHwnd: WinDef.HWND,
    private val originalCanvasProc: LONG_PTR,
    private val originalOverlayProc: LONG_PTR,
    val canvasSubclass: FullscreenCanvasSubclass,
    val overlaySubclass: FullscreenOverlaySubclass,
) {
    fun uninstall() {
        User32Ext.INSTANCE.SetWindowLongPtrA(canvasHwnd, User32Ext.GWL_WNDPROC, originalCanvasProc)
        User32Ext.INSTANCE.SetWindowLongPtrA(overlayHwnd, User32Ext.GWL_WNDPROC, originalOverlayProc)
        canvasSubclass.isFullscreen = false
        overlaySubclass.isFullscreen = false
    }
}

internal fun installFullscreenSubclass(
    canvasHwnd: WinDef.HWND,
    overlayHwnd: WinDef.HWND,
    onCanvasDestroyed: () -> Unit,
    onOverlayDestroyed: () -> Unit,
): FullscreenSubclassInstallation {
    val originalCanvasProc = User32Ext.INSTANCE.GetWindowLongPtrA(canvasHwnd, User32Ext.GWL_WNDPROC)
    val originalOverlayProc = User32Ext.INSTANCE.GetWindowLongPtrA(overlayHwnd, User32Ext.GWL_WNDPROC)

    val canvasSubclass = FullscreenCanvasSubclass(
        originalProc = originalCanvasProc,
        overlayHwnd = overlayHwnd,
        onCanvasDestroyed = onCanvasDestroyed,
    )
    val overlaySubclass = FullscreenOverlaySubclass(
        originalProc = originalOverlayProc,
        onOverlayDestroyed = onOverlayDestroyed,
    )

    User32Ext.INSTANCE.SetWindowLongPtrA(
        canvasHwnd,
        User32Ext.GWL_WNDPROC,
        LONG_PTR(Pointer.nativeValue(CallbackReference.getFunctionPointer(canvasSubclass))),
    )
    User32Ext.INSTANCE.SetWindowLongPtrA(
        overlayHwnd,
        User32Ext.GWL_WNDPROC,
        LONG_PTR(Pointer.nativeValue(CallbackReference.getFunctionPointer(overlaySubclass))),
    )

    return FullscreenSubclassInstallation(
        canvasHwnd = canvasHwnd,
        overlayHwnd = overlayHwnd,
        originalCanvasProc = originalCanvasProc,
        originalOverlayProc = originalOverlayProc,
        canvasSubclass = canvasSubclass,
        overlaySubclass = overlaySubclass,
    )
}
