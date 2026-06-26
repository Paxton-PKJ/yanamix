package me.paxton.yanamix.videoplayer.ui.fullscreen.internal

import com.sun.jna.CallbackReference
import com.sun.jna.Pointer
import com.sun.jna.Structure
import com.sun.jna.platform.win32.BaseTSD.LONG_PTR
import com.sun.jna.platform.win32.WinDef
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
                        return LONG_PTR(0)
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
