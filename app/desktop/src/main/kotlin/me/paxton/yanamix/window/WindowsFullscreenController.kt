package me.paxton.yanamix.window

import com.sun.jna.Native
import com.sun.jna.platform.win32.WinDef.HWND
import com.sun.jna.platform.win32.WinDef.RECT
import com.sun.jna.platform.win32.WinUser.MONITORINFO
import java.awt.Window

/**
 * 桌面端“窗口铺满显示器”全屏控制器（方案一）。
 *
 * 设计（见 ADR-0027）：
 * - 进入全屏：保存 owner 窗口当前外框 RECT 与窗口样式，去除 `WS_THICKFRAME`（可缩放边框）样式以在
 *   系统层面锁定窗口尺寸（禁止任何边缘缩放 / Aero Snap 缩放），再用 `SetWindowPos` 把整个 owner 窗口
 *   移动 / 拉伸到所在显示器的完整显示区域（`MONITORINFO.rcMonitor`，含任务栏区域，铺满整块屏幕）。
 * - 退出全屏：先还原窗口样式（恢复 `WS_THICKFRAME`），再用保存的 RECT 把 owner 窗口还原回原始位置与尺寸。
 *
 * 该方案不修改 DWM 的 WindowPlacement（不触发系统最大化），不操作任务栏，整窗移动与样式变更完全可逆；
 * mpv child Canvas 与透明 overlay 仍按既有机制跟随页面 bounds，无需 reparent。
 *
 * `WS_THICKFRAME` 同时是 overlay / mpv Canvas resize 边缘让出（`SetWindowRgn` 内缩）与自定义标题栏
 * `WM_NCHITTEST` 缩放命中的判定信号：全屏期间该样式被去除，让出与命中判定都会随之跳过，从而消除
 * 全屏时边缘的页面色让出间隙（“白边”），并让铺满画面真正贴到显示器边缘。
 *
 * 若后续验证方案一不合适（例如 child Canvas 在整窗移动后出现裁剪 / 不铺满），再切换到方案二
 * （把 mpv child Canvas reparent 到覆盖整块显示器），见 ADR-0027 的 fallback 记录。
 *
 * 仅在 Windows 平台生效；其它平台 [enter]/[exit] 均为 no-op。
 */
internal class WindowsFullscreenController(window: Window) {
    private val isWindows = System.getProperty("os.name").orEmpty().lowercase().contains("win")
    private val user32 = if (isWindows) ExtendedUser32.INSTANCE else null
    private val ownerHandle = if (isWindows) HWND(Native.getWindowPointer(window)) else null

    // 保存进入全屏前的 owner 窗口外框，用于退出时按原值还原；null 表示当前不在全屏态。
    private var savedBounds: RECT? = null

    // 保存进入全屏前的 GWL_STYLE，用于退出时原样还原（含被去除的 WS_THICKFRAME）。
    private var savedStyle: Long? = null

    /** 当前是否处于本控制器接管的全屏铺满状态。 */
    val isFullscreen: Boolean get() = savedBounds != null

    fun enter() {
        val user32 = user32 ?: return
        val ownerHandle = ownerHandle ?: return
        if (savedBounds != null) return

        val current = RECT()
        if (!user32.GetWindowRect(ownerHandle, current)) return

        val monitor = user32.MonitorFromWindow(ownerHandle, Win32.MONITOR_DEFAULTTONEAREST)
        val monitorInfo = MONITORINFO()
        if (!user32.GetMonitorInfoA(monitor, monitorInfo)) return
        val bounds = monitorInfo.rcMonitor

        savedBounds = current

        // 去除 WS_THICKFRAME：在系统层面锁定窗口尺寸，禁止任何边缘缩放 / Aero Snap 缩放。
        // 该样式同时是 overlay / mpv Canvas 边缘让出与自定义标题栏缩放命中的判定信号，去除后
        // 全屏期间不再让出页面色边缘间隙，画面贴到显示器边缘。
        val style = user32.GetWindowLongPtr(ownerHandle, Win32.GWL_STYLE).toLong()
        savedStyle = style
        user32.SetWindowLongPtr(
            ownerHandle,
            Win32.GWL_STYLE,
            Win32.pointer(style and Win32.WS_THICKFRAME.toLong().inv()),
        )

        user32.SetWindowPos(
            ownerHandle,
            null,
            bounds.left,
            bounds.top,
            bounds.right - bounds.left,
            bounds.bottom - bounds.top,
            Win32.SWP_NOZORDER or Win32.SWP_NOACTIVATE or Win32.SWP_FRAMECHANGED,
        )
    }

    fun exit() {
        val user32 = user32 ?: return
        val ownerHandle = ownerHandle ?: return
        val restore = savedBounds ?: return
        savedBounds = null

        // 先还原窗口样式（恢复 WS_THICKFRAME），再还原外框；顺序保证 SWP_FRAMECHANGED 时
        // 系统按已恢复的样式重新计算非客户区。
        savedStyle?.let { style ->
            user32.SetWindowLongPtr(ownerHandle, Win32.GWL_STYLE, Win32.pointer(style))
        }
        savedStyle = null

        user32.SetWindowPos(
            ownerHandle,
            null,
            restore.left,
            restore.top,
            restore.right - restore.left,
            restore.bottom - restore.top,
            Win32.SWP_NOZORDER or Win32.SWP_NOACTIVATE or Win32.SWP_FRAMECHANGED,
        )
    }

    /** 按目标全屏态同步窗口位置：true 进入铺满，false 还原。 */
    fun apply(fullscreen: Boolean) {
        if (fullscreen) enter() else exit()
    }
}
