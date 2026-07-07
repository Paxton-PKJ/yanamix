package me.paxton.yanamix.videoplayer.ui.platform

import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.BaseTSD.LONG_PTR
import com.sun.jna.platform.win32.WinDef
import com.sun.jna.platform.win32.WinUser
import com.sun.jna.platform.win32.WinDef.UINT
import com.sun.jna.win32.StdCallLibrary

/** Windows User32 API used by the desktop player controls overlay. */
internal interface User32Ext : StdCallLibrary {
    fun SetWindowLongPtrA(hWnd: WinDef.HWND, nIndex: Int, dwNewLong: LONG_PTR): LONG_PTR
    fun GetWindowLongPtrA(hWnd: WinDef.HWND, nIndex: Int): LONG_PTR
    fun SetWindowPos(
        hWnd: WinDef.HWND,
        hWndInsertAfter: WinDef.HWND?,
        x: Int,
        y: Int,
        cx: Int,
        cy: Int,
        uFlags: Int,
    ): Boolean
    fun SetWindowRgn(hWnd: WinDef.HWND, hRgn: WinDef.HRGN?, bRedraw: Boolean): Int
    fun GetClientRect(hWnd: WinDef.HWND, lpRect: WinDef.RECT): Boolean
    fun GetWindowRect(hWnd: WinDef.HWND, lpRect: WinDef.RECT): Boolean
    fun GetCursorPos(lpPoint: WinDef.POINT): Boolean
    fun ShowWindow(hWnd: WinDef.HWND, nCmdShow: Int): Boolean
    fun IsIconic(hWnd: WinDef.HWND): Boolean
    fun ClientToScreen(hWnd: WinDef.HWND, lpPoint: WinDef.POINT): Boolean
    fun ScreenToClient(hWnd: WinDef.HWND, lpPoint: WinDef.POINT): Boolean
    fun GetAncestor(hWnd: WinDef.HWND, gaFlags: Int): WinDef.HWND?
    fun EnumDisplayMonitors(
        hdc: WinDef.HDC?,
        lprcClip: WinDef.RECT?,
        lpfnEnum: WinUser.MONITORENUMPROC,
        dwData: WinDef.LPARAM?,
    ): Boolean
    fun GetMonitorInfoA(hMonitor: WinUser.HMONITOR, lpmi: WinUser.MONITORINFO): Boolean
    fun GetAsyncKeyState(vKey: Int): Short
    fun GetDpiForWindow(hWnd: WinDef.HWND): UINT
    fun GetSystemMetricsForDpi(nIndex: Int, dpi: UINT): Int
    fun CallWindowProcA(
        lpPrevWndFunc: LONG_PTR,
        hWnd: WinDef.HWND,
        Msg: Int,
        wParam: LONG_PTR,
        lParam: LONG_PTR,
    ): LONG_PTR

    fun SetParent(hWndChild: WinDef.HWND, hWndNewParent: WinDef.HWND?): WinDef.HWND?
    fun SetFocus(hWnd: WinDef.HWND): WinDef.HWND?
    fun FillRect(hDC: WinDef.HDC, lprc: WinDef.RECT, hbr: WinDef.HBRUSH?): Int
    fun MonitorFromWindow(hWnd: WinDef.HWND, dwFlags: Int): WinUser.HMONITOR
    fun BeginDeferWindowPos(nNumWindows: Int): Pointer?
    fun DeferWindowPos(
        hWinPosInfo: Pointer,
        hWnd: WinDef.HWND,
        hWndInsertAfter: WinDef.HWND?,
        x: Int,
        y: Int,
        cx: Int,
        cy: Int,
        uFlags: Int,
    ): Pointer?
    fun EndDeferWindowPos(hWinPosInfo: Pointer): Boolean
    fun SetThreadDpiAwarenessContext(dpiContext: Pointer): Pointer?

    companion object {
        val INSTANCE: User32Ext = Native.load("user32", User32Ext::class.java)

        const val SWP_NOACTIVATE = 0x0010
        const val SWP_NOZORDER = 0x0004
        const val SWP_NOCOPYBITS = 0x0100

        const val GWL_EXSTYLE = -20
        const val GWL_STYLE = -16
        const val GWL_HWNDPARENT = -8
        const val GWL_WNDPROC = -4

        const val WS_EX_NOACTIVATE = 0x08000000
        const val WS_CAPTION = 0x00C00000
        const val WS_THICKFRAME = 0x00040000

        const val SM_CXFRAME = 32
        const val SM_CYFRAME = 33
        const val SM_CXPADDEDBORDER = 92

        const val GA_PARENT = 1
        const val GA_ROOT = 2

        const val HTCLIENT = 1
        const val HTTRANSPARENT = -1

        const val VK_LBUTTON = 0x01
        const val VK_RBUTTON = 0x02
        const val VK_MBUTTON = 0x04
        const val VK_XBUTTON1 = 0x05
        const val VK_XBUTTON2 = 0x06
        const val WM_NCHITTEST = 0x0084
        const val WM_WINDOWPOSCHANGED = 0x0047
        const val WM_ENTERSIZEMOVE = 0x0231
        const val WM_EXITSIZEMOVE = 0x0232
        const val WM_SIZE = 0x0005
        const val WM_DISPLAYCHANGE = 0x007E
        const val WM_DPICHANGED = 0x02E0

        const val SIZE_RESTORED = 0
        const val SIZE_MINIMIZED = 1
        const val SIZE_MAXIMIZED = 2

        const val SW_HIDE = 0
        const val SW_SHOWNOACTIVATE = 4

        const val VK_SHIFT = 0x10
        const val VK_CONTROL = 0x11
        const val VK_MENU = 0x12
        const val VK_RETURN = 0x0D
        const val VK_LWIN = 0x5B
        const val VK_RWIN = 0x5C
        const val VK_LSHIFT = 0xA0
        const val VK_RSHIFT = 0xA1
        const val VK_LCONTROL = 0xA2
        const val VK_RCONTROL = 0xA3
        const val VK_LMENU = 0xA4
        const val VK_RMENU = 0xA5

        const val MONITOR_DEFAULTTONEAREST = 0x00000002

        const val SWP_FRAMECHANGED = 0x0020
        const val SWP_SHOWWINDOW = 0x0040
        const val SWP_HIDEWINDOW = 0x0080
        const val SWP_NOMOVE = 0x0002
        const val SWP_NOSIZE = 0x0001

        const val WS_CHILD = 0x40000000
        const val WS_POPUP = -0x80000000 // 0x80000000 as signed int

        const val WM_GETMINMAXINFO = 0x0024
        const val WM_WINDOWPOSCHANGING = 0x0046
        const val WM_ACTIVATE = 0x0006
        const val WM_SETFOCUS = 0x0007
        const val WM_DESTROY = 0x0002
        const val WM_ERASEBKGND = 0x0014

        const val WA_INACTIVE = 0

        val HWND_TOP = WinDef.HWND(Pointer(0))
        val DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2 = Pointer(-4L)
    }
}

internal fun GET_X_LPARAM(lParam: Long): Int =
    (lParam and 0xFFFF).toInt().toShort().toInt()

internal fun GET_Y_LPARAM(lParam: Long): Int =
    ((lParam shr 16) and 0xFFFF).toInt().toShort().toInt()
