package me.paxton.yanamix.videoplayer.ui.platform

import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.BaseTSD.LONG_PTR
import com.sun.jna.platform.win32.WinDef
import com.sun.jna.win32.StdCallLibrary

/** Windows User32 API used by the desktop player controls overlay. */
internal interface User32Ext : StdCallLibrary {
    fun SetWindowLongPtrA(hWnd: WinDef.HWND, nIndex: Int, dwNewLong: LONG_PTR): LONG_PTR
    fun GetWindowLongPtrA(hWnd: WinDef.HWND, nIndex: Int): LONG_PTR
    fun BeginDeferWindowPos(nNumWindows: Int): LONG_PTR
    fun DeferWindowPos(
        hWinPosInfo: LONG_PTR,
        hWnd: WinDef.HWND,
        hWndInsertAfter: WinDef.HWND?,
        x: Int,
        y: Int,
        cx: Int,
        cy: Int,
        uFlags: Int,
    ): LONG_PTR
    fun EndDeferWindowPos(hWinPosInfo: LONG_PTR): Boolean
    fun GetClientRect(hWnd: WinDef.HWND, lpRect: WinDef.RECT): Boolean
    fun GetWindowRect(hWnd: WinDef.HWND, lpRect: WinDef.RECT): Boolean
    fun ShowWindow(hWnd: WinDef.HWND, nCmdShow: Int): Boolean
    fun ClientToScreen(hWnd: WinDef.HWND, lpPoint: WinDef.POINT): Boolean
    fun CallWindowProcA(
        lpPrevWndFunc: LONG_PTR,
        hWnd: WinDef.HWND,
        Msg: Int,
        wParam: LONG_PTR,
        lParam: LONG_PTR,
    ): LONG_PTR

    companion object {
        val INSTANCE: User32Ext = Native.load("user32", User32Ext::class.java)

        const val SWP_NOACTIVATE = 0x0010

        const val GWL_EXSTYLE = -20
        const val GWL_STYLE = -16
        const val GWL_HWNDPARENT = -8
        const val GWL_WNDPROC = -4

        const val WS_EX_NOACTIVATE = 0x08000000
        const val WS_CAPTION = 0x00C00000
        const val WS_THICKFRAME = 0x00040000

        const val HTCLIENT = 1
        const val HTTRANSPARENT = -1

        const val WM_NCHITTEST = 0x0084
        const val WM_WINDOWPOSCHANGED = 0x0047
        const val WM_SIZE = 0x0005
        const val WM_ACTIVATE = 0x0006

        const val SIZE_RESTORED = 0
        const val SIZE_MINIMIZED = 1
        const val SIZE_MAXIMIZED = 2

        const val WA_INACTIVE = 0

        const val SW_HIDE = 0
        const val SW_SHOWNOACTIVATE = 4
    }
}

internal val HWND_TOP: WinDef.HWND = WinDef.HWND(Pointer(0L))

internal fun GET_Y_LPARAM(lParam: Long): Int =
    ((lParam shr 16) and 0xFFFF).toInt().toShort().toInt()
