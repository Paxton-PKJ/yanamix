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
    onInteractiveResizeChanged: (Boolean) -> Unit = {},
): AutoCloseable? {
    if (!System.getProperty("os.name").orEmpty().lowercase().contains("win")) return null
    return WindowsCustomTitleBar(window, hitState, onInteractiveResizeChanged)
}

private class WindowsCustomTitleBar(
    window: Window,
    private val hitState: WindowsCaptionHitState,
    private val onInteractiveResizeChanged: (Boolean) -> Unit,
) : AutoCloseable {
    private val user32 = ExtendedUser32.INSTANCE
    private val parentHandle = HWND(Native.getWindowPointer(window))

    private val parentProc = FrameWindowProc()
    // 渲染子窗口的命中测试过程：Skiko 重量级渲染子窗口可能在窗口首帧之后才创建，
    // 因此延迟到能找到子窗口时再安装（见 [ensureChildProc]）。
    private var childProc: HitTestWindowProc? = null

    init {
        parentProc.install(parentHandle)
        ensureChildProc()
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

    /**
     * 安装渲染子窗口的命中测试窗口过程；已安装则直接返回。
     *
     * Compose Desktop / Skiko 在 Windows 上用一个填满客户区的重量级子窗口承载渲染并接收鼠标，
     * 该子窗口可能在窗口首次显示 / 首帧之后才创建。若安装时机早于子窗口创建，子窗口会以默认过程
     * 把标题区 / 缩放边框命中返回 `HTCLIENT`、独吞鼠标，导致标题拖拽与原生边缘缩放全部失效。
     * 因此本方法被 [FrameWindowProc] 在父窗口稳定收到的 `WM_WINDOWPOSCHANGED` 中重复调用，
     * 直到成功安装一次为止；若渲染模型为单一窗口（无子窗口），保持 null，父窗口过程独立工作。
     */
    private fun ensureChildProc() {
        if (childProc != null) return
        val child = findRenderChild(parentHandle) ?: return
        childProc = HitTestWindowProc(child).also { it.install() }
    }

    override fun close() {
        childProc?.close()
        parentProc.close()
    }

    /**
     * 把屏幕坐标的 `WM_NCHITTEST` 命中码计算为命中结果。
     *
     * [target] 是实际接收该 `WM_NCHITTEST` 的窗口：父窗口过程传父窗口，子渲染窗口过程传子窗口。
     * Compose `boundsInWindow` 与覆盖层尺寸都相对**渲染根窗口（即子渲染窗口）客户区原点**上报，
     * 因此命中点必须按接收消息的同一窗口做 `ScreenToClient`。否则当子渲染窗口相对父窗口客户区存在
     * 偏移（AWT 内容面板内缩 / 下移）时，按钮矩形与命中点会整体错位，控制按钮被误判为标题区，
     * 既无法点击也无法触发悬停。
     */
    private fun computeHitResult(lParam: LPARAM, target: HWND): WindowsWindowHitResult {
        val point = POINT(Win32.loWordSigned(lParam.toLong()), Win32.hiWordSigned(lParam.toLong()))
        // 换算到接收消息窗口自身的客户区物理像素坐标，与 Compose boundsInWindow 的原点一致。
        user32.ScreenToClient(target, point)
        val size = clientSize(target)

        // 缩放边框命中用物理坐标判定（系统度量也是物理像素），与 Compose 几何无关。
        // 全屏铺满时 WindowsFullscreenController 去除了 WS_THICKFRAME 以锁定尺寸；此时跳过缩放
        // 边框命中，让边缘回落客户区 / 标题区，避免出现缩放光标与系统拒绝缩放的不一致体验。
        if (!isMaximized() && hasResizableFrame() && size != null) {
            val border = hitResizeBorder(point.x, point.y, size)
            if (border != null) return border
        }

        // 标题区 / 控制按钮命中需与 Compose boundsInWindow 上报的几何比较：按
        // 物理客户区尺寸 / Compose 覆盖层尺寸 的实测比例把物理坐标换算回 Compose 像素再比较，
        // 自动消除高 DPI 缩放带来的尺度差异。尺寸未上报时按 1:1 处理（等价无缩放）。
        val sceneWidth = hitState.sceneWidthPx
        val sceneHeight = hitState.sceneHeightPx
        val composeX: Float
        val composeY: Float
        if (size != null && size.width > 0 && size.height > 0 && sceneWidth > 0f && sceneHeight > 0f) {
            composeX = point.x.toFloat() * sceneWidth / size.width.toFloat()
            composeY = point.y.toFloat() * sceneHeight / size.height.toFloat()
        } else {
            composeX = point.x.toFloat()
            composeY = point.y.toFloat()
        }
        return hitState.hitCaptionOrClient(composeX, composeY)
    }

    private fun hitResizeBorder(x: Int, y: Int, size: WindowSize): WindowsWindowHitResult? {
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

    private fun clientSize(handle: HWND): WindowSize? {
        val rect = RECT()
        if (!user32.GetClientRect(handle, rect)) return null
        return WindowSize(rect.right - rect.left, rect.bottom - rect.top)
    }

    private fun isMaximized(): Boolean {
        val placement = WinUser.WINDOWPLACEMENT()
        if (!user32.GetWindowPlacement(parentHandle, placement).booleanValue()) return false
        return placement.showCmd == Win32.SW_SHOWMAXIMIZED
    }

    /**
     * 当前窗口是否仍保留可缩放边框（`WS_THICKFRAME`）。
     *
     * 全屏铺满时 [WindowsFullscreenController] 去除该样式以在系统层面锁定尺寸；缩放边框命中判定
     * 据此跳过，使全屏边缘不再呈现缩放光标，与系统拒绝缩放保持一致。
     */
    private fun hasResizableFrame(): Boolean {
        val style = user32.GetWindowLongPtr(parentHandle, Win32.GWL_STYLE).toLong()
        return (style and Win32.WS_THICKFRAME.toLong()) != 0L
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

                Win32.WM_NCHITTEST -> LRESULT(computeHitResult(lParam, hwnd).code.toLong())

                Win32.WM_WINDOWPOSCHANGED -> {
                    // 渲染子窗口可能在窗口显示后才创建；借助父窗口稳定收到的位置 / 显示变更消息补装
                    // 子窗口命中过程，确保标题拖拽与原生边缘缩放在子窗口就绪后立即可用。
                    ensureChildProc()
                    user32.CallWindowProc(previous, hwnd, uMsg, wParam, lParam)
                }

                Win32.WM_ENTERSIZEMOVE -> {
                    // 只跟随 Windows 明确的交互 resize 生命周期；不使用固定延时猜测拖拽是否结束。
                    // MediaMP 主 Compose 画布据此暂停 D3D11/D3D12 纹理互操作，避免每个边框帧都重配 GPU surface。
                    onInteractiveResizeChanged(true)
                    user32.CallWindowProc(previous, hwnd, uMsg, wParam, lParam)
                }

                Win32.WM_EXITSIZEMOVE -> {
                    onInteractiveResizeChanged(false)
                    user32.CallWindowProc(previous, hwnd, uMsg, wParam, lParam)
                }

                else -> user32.CallWindowProc(previous, hwnd, uMsg, wParam, lParam)
            }
        }

        private fun adjustClientArea(lParam: LPARAM) {
            // NCCALCSIZE_PARAMS 的首个成员 rgrc[0] 是建议的新窗口矩形（偏移 0），按 RECT 直接读写即可。
            val rect = Structure.newInstance(RECT::class.java, Win32.pointer(lParam.toLong()))
            rect.read()
            if (isMaximized() && hasResizableFrame()) {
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
                val result = computeHitResult(lParam, hwnd)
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
