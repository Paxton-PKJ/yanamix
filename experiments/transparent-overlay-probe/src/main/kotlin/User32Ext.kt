import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.WinDef.HWND
import com.sun.jna.platform.win32.WinDef.RECT
import com.sun.jna.platform.win32.WinDef.POINT
import com.sun.jna.platform.win32.WinUser
import com.sun.jna.win32.StdCallLibrary
import com.sun.jna.platform.win32.BaseTSD.LONG_PTR

interface User32Ext : StdCallLibrary {
    fun GetClientRect(hWnd: HWND, lpRect: RECT): Boolean
    fun ClientToScreen(hWnd: HWND, lpPoint: POINT): Boolean
    fun SetWindowPos(
        hWnd: HWND,
        hWndInsertAfter: HWND?,
        X: Int,
        Y: Int,
        cx: Int,
        cy: Int,
        uFlags: Int
    ): Boolean
    fun GetWindowLongPtrA(hWnd: HWND, nIndex: Int): LONG_PTR
    fun SetWindowLongPtrA(hWnd: HWND, nIndex: Int, dwNewLong: LONG_PTR): LONG_PTR

    companion object {
        val INSTANCE: User32Ext = Native.load("user32", User32Ext::class.java)

        // SetWindowPos flags
        const val SWP_NOACTIVATE = 0x0010
        const val SWP_NOZORDER = 0x0004

        // GetWindowLong / SetWindowLong indices
        const val GWL_EXSTYLE = -20
        const val GWL_HWNDPARENT = -8

        // Extended Window Styles
        const val WS_EX_LAYERED = 0x00080000
        const val WS_EX_NOACTIVATE = 0x08000000
    }
}
