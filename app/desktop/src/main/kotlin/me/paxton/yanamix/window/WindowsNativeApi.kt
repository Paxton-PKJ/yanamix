package me.paxton.yanamix.window

import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.Structure
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinDef.HWND
import com.sun.jna.platform.win32.WinDef.POINT
import com.sun.jna.platform.win32.WinDef.UINT
import com.sun.jna.platform.win32.WinUser.HMONITOR
import com.sun.jna.platform.win32.WinUser.MONITORINFO
import com.sun.jna.win32.StdCallLibrary
import com.sun.jna.win32.W32APIOptions

/**
 * Windows 自定义标题栏所需的原生接口与常量。
 *
 * 设计目标（见 ADR-0020）：保留标准窗口框架（`WS_CAPTION | WS_THICKFRAME`），让 DWM 继续负责
 * 系统级最小化 / 最大化 / 还原动画、Aero Snap、阴影与原生边缘缩放；仅通过自定义 `WindowProc`
 * 把标题栏“画没”（`WM_NCCALCSIZE`）并把拖拽 / 缩放命中交回系统（`WM_NCHITTEST`）。
 *
 * 这里只声明本项目用到的函数，扩展自 JNA platform 的 [User32]，避免重复声明已有绑定。
 */
internal interface ExtendedUser32 : User32 {
    /**
     * 返回指定窗口的 DPI。需要 Windows 10 1607 及以上；无效句柄返回 0。
     */
    fun GetDpiForWindow(hWnd: HWND): UINT

    /**
     * 按指定 DPI 返回系统度量值（如 `SM_CXFRAME`），用于在高 DPI 下计算正确的缩放边框宽度。
     */
    fun GetSystemMetricsForDpi(nIndex: Int, dpi: UINT): Int

    /**
     * 把屏幕坐标转换为指定窗口的客户区坐标。`WM_NCHITTEST` 的 lParam 是屏幕坐标，需转换后再做命中判定。
     */
    fun ScreenToClient(hWnd: HWND, lpPoint: POINT): Boolean

    /**
     * 取得显示器信息（`MONITORINFO.rcMonitor` 为该显示器的完整屏幕矩形）。
     *
     * 这里显式声明返回 Kotlin `Boolean`（底层 `GetMonitorInfoA`），而非复用 JNA platform [User32] 的
     * `GetMonitorInfo`（其返回 JNA `BOOL`，无法直接用 `!` 取反）。
     */
    fun GetMonitorInfoA(hMonitor: HMONITOR, lpmi: MONITORINFO): Boolean

    companion object {
        val INSTANCE: ExtendedUser32 =
            Native.load("user32", ExtendedUser32::class.java, W32APIOptions.DEFAULT_OPTIONS)
    }
}

/**
 * DWM 接口。仅声明把窗口框架延伸进客户区所需的函数；用于在 `WM_NCCALCSIZE` 返回 0 后恢复窗口阴影。
 */
@Suppress("FunctionName")
internal interface Dwmapi : StdCallLibrary {
    /**
     * 把窗口框架延伸进客户区。
     *
     * `WM_NCCALCSIZE` 返回 0 会移除整个非客户区，连同 DWM 阴影一起消失；用非零 margins 调用本函数即可
     * 让 DWM 重新为窗口绘制系统阴影与顶部 1px 边框线。
     */
    fun DwmExtendFrameIntoClientArea(hWnd: HWND, margins: Margins): Int

    @Structure.FieldOrder("cxLeftWidth", "cxRightWidth", "cyTopHeight", "cyBottomHeight")
    class Margins(
        @JvmField var cxLeftWidth: Int = 0,
        @JvmField var cxRightWidth: Int = 0,
        @JvmField var cyTopHeight: Int = 0,
        @JvmField var cyBottomHeight: Int = 0,
    ) : Structure(), Structure.ByValue

    companion object {
        val INSTANCE: Dwmapi =
            Native.load("dwmapi", Dwmapi::class.java, W32APIOptions.DEFAULT_OPTIONS)
    }
}

/**
 * 本项目用到的 Win32 常量。集中声明以避免依赖 JNA platform 是否恰好导出某个常量。
 */
internal object Win32 {
    // GetWindowLongPtr / SetWindowLongPtr 索引
    const val GWL_WNDPROC: Int = -4
    const val GWL_STYLE: Int = -16

    // 窗口样式
    const val WS_CAPTION: Int = 0x00C00000
    const val WS_THICKFRAME: Int = 0x00040000
    const val WS_MAXIMIZE: Int = 0x01000000

    // 系统度量
    const val SM_CXFRAME: Int = 32
    const val SM_CYFRAME: Int = 33
    const val SM_CXPADDEDBORDER: Int = 92

    // GetWindow 关系
    const val GW_CHILD: Int = 5

    // MonitorFromWindow 标志：无相交显示器时返回最近的显示器
    const val MONITOR_DEFAULTTONEAREST: Int = 0x00000002

    // ShowWindow / WINDOWPLACEMENT.showCmd
    const val SW_SHOWNORMAL: Int = 1
    const val SW_SHOWMAXIMIZED: Int = 3

    // SetWindowPos 标志
    const val SWP_NOSIZE: Int = 0x0001
    const val SWP_NOMOVE: Int = 0x0002
    const val SWP_NOZORDER: Int = 0x0004
    const val SWP_NOACTIVATE: Int = 0x0010
    const val SWP_FRAMECHANGED: Int = 0x0020

    // 窗口消息
    const val WM_NCCALCSIZE: Int = 0x0083
    const val WM_NCHITTEST: Int = 0x0084
    const val WM_WINDOWPOSCHANGED: Int = 0x0047
    const val WM_ENTERSIZEMOVE: Int = 0x0231
    const val WM_EXITSIZEMOVE: Int = 0x0232

    /** lParam 低 16 位，按有符号短整型解释（多显示器下坐标可能为负）。 */
    fun loWordSigned(value: Long): Int = (value and 0xFFFF).toShort().toInt()

    /** lParam 高 16 位，按有符号短整型解释。 */
    fun hiWordSigned(value: Long): Int = ((value shr 16) and 0xFFFF).toShort().toInt()

    fun pointer(handle: Long): Pointer = Pointer(handle)
}
