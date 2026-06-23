package me.paxton.yanamix.videoplayer.ui.platform

import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.WinDef
import com.sun.jna.platform.win32.BaseTSD.LONG_PTR
import com.sun.jna.win32.StdCallLibrary

/**
 * Windows User32 API 封装（桌面端播放器 overlay 窗口专用）
 *
 * 提供窗口操作、属性读写、坐标转换等功能。
 */
internal interface User32Ext : StdCallLibrary {
    fun GetClientRect(hWnd: WinDef.HWND, lpRect: WinDef.RECT): Boolean
    fun ClientToScreen(hWnd: WinDef.HWND, lpPoint: WinDef.POINT): Boolean
    fun SetWindowPos(
        hWnd: WinDef.HWND,
        hWndInsertAfter: WinDef.HWND?,
        X: Int,
        Y: Int,
        cx: Int,
        cy: Int,
        uFlags: Int
    ): Boolean
    fun GetWindowLongPtrA(hWnd: WinDef.HWND, nIndex: Int): LONG_PTR
    fun SetWindowLongPtrA(hWnd: WinDef.HWND, nIndex: Int, dwNewLong: LONG_PTR): LONG_PTR
    fun BeginDeferWindowPos(nNumWindows: Int): LONG_PTR
    fun DeferWindowPos(
        hWinPosInfo: LONG_PTR,
        hWnd: WinDef.HWND,
        hWndInsertAfter: WinDef.HWND?,
        x: Int,
        y: Int,
        cx: Int,
        cy: Int,
        uFlags: Int
    ): LONG_PTR
    fun EndDeferWindowPos(hWinPosInfo: LONG_PTR): Boolean
    fun GetWindowRect(hWnd: WinDef.HWND, lpRect: WinDef.RECT): Boolean
    fun ShowWindow(hWnd: WinDef.HWND, nCmdShow: Int): Boolean
    fun CallWindowProcA(
        lpPrevWndFunc: LONG_PTR,
        hWnd: WinDef.HWND,
        Msg: Int,
        wParam: LONG_PTR,
        lParam: LONG_PTR
    ): LONG_PTR

    companion object {
        val INSTANCE: User32Ext = Native.load("user32", User32Ext::class.java)

        // SetWindowPos flags
        const val SWP_NOACTIVATE = 0x0010
        const val SWP_NOZORDER = 0x0004
        const val SWP_NOMOVE = 0x0002
        const val SWP_NOSIZE = 0x0001

        // GetWindowLong / SetWindowLong indices
        const val GWL_EXSTYLE = -20
        const val GWL_HWNDPARENT = -8
        const val GWL_WNDPROC = -4

        // Extended Window Styles
        const val WS_EX_LAYERED = 0x00080000
        const val WS_EX_NOACTIVATE = 0x08000000

        // WM_NCHITTEST return values
        const val HTCLIENT = 1
        const val HTTRANSPARENT = -1

        // Window Messages
        const val WM_NCHITTEST = 0x0084
        const val WM_WINDOWPOSCHANGED = 0x0047
        const val WM_SIZE = 0x0005
        const val WM_ACTIVATE = 0x0006

        // WM_SIZE wParam values
        const val SIZE_RESTORED = 0
        const val SIZE_MINIMIZED = 1
        const val SIZE_MAXIMIZED = 2

        // WM_ACTIVATE wParam values
        const val WA_INACTIVE = 0
        const val WA_ACTIVE = 1
        const val WA_CLICKACTIVE = 2

        // ShowWindow commands
        const val SW_HIDE = 0
        const val SW_SHOWNOACTIVATE = 4
    }
}

// HWND special values (定义在 interface 外部)
internal val HWND_TOP: WinDef.HWND = WinDef.HWND(Pointer(0L))
internal val HWND_TOPMOST: WinDef.HWND = WinDef.HWND(Pointer(-1L))
internal val HWND_NOTOPMOST: WinDef.HWND = WinDef.HWND(Pointer(-2L))

/**
 * 从 lParam 提取 Y 坐标（低位字）
 */
internal fun GET_Y_LPARAM(lParam: Long): Int {
    return ((lParam shr 16) and 0xFFFF).toInt().toShort().toInt()
}

/**
 * 从 lParam 提取 X 坐标（高位字）
 */
internal fun GET_X_LPARAM(lParam: Long): Int {
    return (lParam and 0xFFFF).toInt().toShort().toInt()
}
