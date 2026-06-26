package me.paxton.yanamix.videoplayer.ui.fullscreen.internal

import com.sun.jna.platform.win32.WinDef
import com.sun.jna.platform.win32.WinUser
import me.paxton.yanamix.videoplayer.ui.platform.User32Ext

internal class MonitorRect(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
}

internal fun queryMonitorRect(hwnd: WinDef.HWND): MonitorRect? {
    val monitor = User32Ext.INSTANCE.MonitorFromWindow(hwnd, User32Ext.MONITOR_DEFAULTTONEAREST)
    val info = WinUser.MONITORINFO()
    if (!User32Ext.INSTANCE.GetMonitorInfoA(monitor, info)) return null
    val rc = info.rcMonitor
    return MonitorRect(
        left = rc.left,
        top = rc.top,
        right = rc.right,
        bottom = rc.bottom,
    )
}
