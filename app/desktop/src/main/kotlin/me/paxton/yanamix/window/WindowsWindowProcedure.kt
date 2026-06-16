package me.paxton.yanamix.window

import com.sun.jna.CallbackReference
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.Structure
import com.sun.jna.platform.win32.WinDef.HWND
import com.sun.jna.platform.win32.WinDef.LPARAM
import com.sun.jna.platform.win32.WinDef.LRESULT
import com.sun.jna.platform.win32.WinDef.POINT
import com.sun.jna.platform.win32.WinDef.RECT
import com.sun.jna.platform.win32.WinDef.UINT
import com.sun.jna.platform.win32.WinDef.WPARAM
import com.sun.jna.platform.win32.WinUser
import java.awt.Window

/**
 * 在 Windows 上为一个标准（非 undecorated）AWT 窗口接管窗口过程，实现“隐藏标题栏但保留系统窗口行为”。
 *
 * 方案（见 ADR-0020，参考 Animeko 的 customize-but-keep-system-frame 思路，未复制其 AGPL 代码）：
 * - `WM_NCCALCSIZE` 返回 0：把整窗变成客户区，系统标题栏与边框“不再绘制”，标题栏视觉消失。
 * - `WM_NCHITTEST`：按几何把窗口边缘判为缩放边框、顶部空白判为标题区，交回系统处理缩放 / 拖拽 /
 *   Aero Snap / 双击最大化。
 * - `DwmExtendFrameIntoClientArea`：在 `WM_NCCALCSIZE` 返回 0 后恢复系统阴影。
 * - Compose 内容由子渲染窗口承载，给该子窗口装一个只做命中测试的窗口过程：客户区返回 HTCLIENT
 *   交给 Compose，标题区 / 缩放边框返回 HTTRANSPARENT 透传回父窗口由系统接管。
 *
 * 仅做几何命中（不读取 Compose 内部命中信息）：标题可拖拽区与窗口控制按钮区由 [WindowsCaptionHitState]
 * 提供，左上角导航控件通过固定让位区避让。
 *
 * @return 安装成功返回可用于还原窗口过程的 [AutoCloseable]；非 Windows 平台返回 null。
 */
internal fun installWindowsCustomTitleBar(
    window: Window,
    hitState: WindowsCaptionHitState,
): AutoCloseable? {
    if (!System.getProperty("os.name").orEmpty().lowercase().contains("win")) return null
    return WindowsCustomTitleBar(window, hitState)
}

private class WindowsCustomTitleBar(
    window: Window,
    private val hitState: WindowsCaptionHitState,
) : AutoCloseable {
    private val user32 = ExtendedUser32.INSTANCE
    private val parentHandle = HWND(Native.getWindowPointer(window))

    private val parentProc = FrameWindowProc()
    private val childHandle: HWND? = findRenderChild(parentHandle)
    private val childProc: HitTestWindowProc? = childHandle?.let { HitTestWindowProc(it) }

    init {
        parentProc.install(parentHandle)
        childProc?.install()
        // 在 WM_NCCALCSIZE 返回 0 后恢复 DWM 阴影；margins 全 -1 把框架延伸到整个客户区，
        // 同时保留系统阴影与顶部 1px 边框线。
        Dwmapi.INSTANCE.DwmExtendFrameIntoClientArea(parentHandle, Dwmapi.Margins(-1, -1, -1, -1))
        // 触发一次 WM_NCCALCSIZE，使新窗口过程立即生效、标题栏立刻隐藏。
        user32.SetWindowPos(
            parentHandle, null, 0, 0, 0, 0,
            Win32.SWP_NOMOVE or Win32.SWP_NOSIZE or Win32.SWP_NOZORDER or
                Win32.SWP_NOACTIVATE or Win32.SWP_FRAMECHANGED,
        )
    }

    override fun close() {
        childProc?.close()
        parentProc.close()
    }

    /** 把屏幕坐标的 `WM_NCHITTEST` 命中码计算为客户区坐标下的命中结果。 */
    private fun computeHitResult(lParam: LPARAM): WindowsWindowHitResult {
        val point = POINT(Win32.loWordSigned(lParam.toLong()), Win32.hiWordSigned(lParam.toLong()))
        // 统一换算到父窗口客户区坐标，与 Compose boundsInWindow 上报的按钮 / 让位区坐标一致。
        user32.ScreenToClient(parentHandle, point)
        val x = point.x.toFloat()
        val y = point.y.toFloat()

        if (!isMaximized()) {
            val border = hitResizeBorder(point.x, point.y)
            if (border != null) return border
        }
        return hitState.hitCaptionOrClient(x, y)
    }

    private fun hitResizeBorder(x: Int, y: Int): WindowsWindowHitResult? {
        val size = clientSize() ?: return null
        val dpi: UINT = user32.GetDpiForWindow(parentHandle)
        val padded = user32.GetSystemMetricsForDpi(Win32.SM_CXPADDEDBORDER, dpi)
        val frameX = user32.GetSystemMetricsForDpi(Win32.SM_CXFRAME, dpi) + padded
        val frameY = user32.GetSystemMetricsForDpi(Win32.SM_CYFRAME, dpi) + padded

        val onLeft = x < frameX
        val onRight = x >= size.width - frameX
        val onTop = y < frameY
        val onBottom = y >= size.height - frameY
        return when {
            onTop && onLeft -> WindowsWindowHitResult.BORDER_TOP_LEFT
            onTop && onRight -> WindowsWindowHitResult.BORDER_TOP_RIGHT
            onBottom && onLeft -> WindowsWindowHitResult.BORDER_BOTTOM_LEFT
            onBottom && onRight -> WindowsWindowHitResult.BORDER_BOTTOM_RIGHT
            onLeft -> WindowsWindowHitResult.BORDER_LEFT
            onRight -> WindowsWindowHitResult.BORDER_RIGHT
            onTop -> WindowsWindowHitResult.BORDER_TOP
            onBottom -> WindowsWindowHitResult.BORDER_BOTTOM
            else -> null
        }
    }

    private fun clientSize(): WindowSize? {
        val rect = RECT()
        if (!user32.GetClientRect(parentHandle, rect)) return null
        return WindowSize(rect.right - rect.left, rect.bottom - rect.top)
    }

    private fun isMaximized(): Boolean {
        val placement = WinUser.WINDOWPLACEMENT()
        if (!user32.GetWindowPlacement(parentHandle, placement).booleanValue()) return false
        return placement.showCmd == Win32.SW_SHOWMAXIMIZED
    }

    private fun findRenderChild(parent: HWND): HWND? {
        // Compose Desktop 在 Windows 上用一个填满客户区的重量级子窗口承载 Skia 渲染并接收鼠标。
        // 用纯 Win32 枚举所有后代窗口、取客户区面积最大者作为渲染子窗口，避免依赖具体 Skiko API。
        // 若渲染模型为单一窗口（无子窗口），返回 null，父窗口过程独立工作。
        var best: HWND? = null
        var bestArea = 0L
        val callback = WinUser.WNDENUMPROC { hWnd, _ ->
            val rect = RECT()
            if (user32.GetClientRect(hWnd, rect)) {
                val area = (rect.right - rect.left).toLong() * (rect.bottom - rect.top).toLong()
                if (area > bestArea) {
                    bestArea = area
                    best = hWnd
                }
            }
            true
        }
        user32.EnumChildWindows(parent, callback, Pointer.NULL)
        return best
    }

    private data class WindowSize(val width: Int, val height: Int)

    /** 父窗口过程：隐藏标题栏（`WM_NCCALCSIZE`）+ 把缩放 / 拖拽命中交回系统（`WM_NCHITTEST`）。 */
    private inner class FrameWindowProc : WinUser.WindowProc {
        private lateinit var previous: Pointer

        fun install(hwnd: HWND) {
            previous = user32.SetWindowLongPtr(hwnd, Win32.GWL_WNDPROC, CallbackReference.getFunctionPointer(this))
        }

        override fun callback(hwnd: HWND, uMsg: Int, wParam: WPARAM, lParam: LPARAM): LRESULT {
            return when (uMsg) {
                Win32.WM_NCCALCSIZE -> {
                    // wParam == 0 时无需调整客户区，按默认处理。
                    if (wParam.toInt() == 0) {
                        user32.CallWindowProc(previous, hwnd, uMsg, wParam, lParam)
                    } else {
                        adjustClientArea(lParam)
                        // 返回 0：客户区即调整后的窗口矩形，系统不再绘制标题栏与边框。
                        LRESULT(0)
                    }
                }

                Win32.WM_NCHITTEST -> LRESULT(computeHitResult(lParam).code.toLong())

                else -> user32.CallWindowProc(previous, hwnd, uMsg, wParam, lParam)
            }
        }

        private fun adjustClientArea(lParam: LPARAM) {
            // NCCALCSIZE_PARAMS 的首个成员 rgrc[0] 是建议的新窗口矩形（偏移 0），按 RECT 直接读写即可。
            val rect = Structure.newInstance(RECT::class.java, Win32.pointer(lParam.toLong()))
            rect.read()
            if (isMaximized()) {
                // 最大化时系统把窗口向外扩展一圈边框并略微移出屏幕，需向内收缩等量边框，
                // 否则客户区内容会被裁剪到屏幕外（含任务栏一侧）。
                val dpi: UINT = user32.GetDpiForWindow(parentHandle)
                val padded = user32.GetSystemMetricsForDpi(Win32.SM_CXPADDEDBORDER, dpi)
                val frameX = user32.GetSystemMetricsForDpi(Win32.SM_CXFRAME, dpi) + padded
                val frameY = user32.GetSystemMetricsForDpi(Win32.SM_CYFRAME, dpi) + padded
                rect.left += frameX
                rect.top += frameY
                rect.right -= frameX
                rect.bottom -= frameY
            }
            // 非最大化：不内缩，客户区铺满整窗，标题栏被覆盖隐藏；
            // 缩放边框由 WM_NCHITTEST 的命中带提供，无需在此保留可见非客户区。
            rect.write()
        }

        fun close() {
            user32.SetWindowLongPtr(parentHandle, Win32.GWL_WNDPROC, previous)
        }
    }

    /**
     * 渲染子窗口的命中测试窗口过程：客户区交给 Compose，标题区 / 缩放边框透传回父窗口由系统接管。
     */
    private inner class HitTestWindowProc(private val handle: HWND) : WinUser.WindowProc {
        private lateinit var previous: Pointer

        fun install() {
            previous = user32.SetWindowLongPtr(handle, Win32.GWL_WNDPROC, CallbackReference.getFunctionPointer(this))
        }

        override fun callback(hwnd: HWND, uMsg: Int, wParam: WPARAM, lParam: LPARAM): LRESULT {
            if (uMsg == Win32.WM_NCHITTEST) {
                val result = computeHitResult(lParam)
                // 客户区由本子窗口（Compose）处理；标题区 / 缩放边框透传给父窗口，由系统完成
                // 原生拖拽、缩放、Aero Snap。
                val code = if (result == WindowsWindowHitResult.CLIENT) {
                    WindowsWindowHitResult.CLIENT.code
                } else {
                    WindowsWindowHitResult.TRANSPARENT.code
                }
                return LRESULT(code.toLong())
            }
            return user32.CallWindowProc(previous, hwnd, uMsg, wParam, lParam)
        }

        fun close() {
            user32.SetWindowLongPtr(handle, Win32.GWL_WNDPROC, previous)
        }
    }
}
