package me.paxton.yanamix.videoplayer.ui.platform

import com.sun.jna.Callback
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.WinDef
import com.sun.jna.platform.win32.BaseTSD.LONG_PTR
import java.awt.EventQueue

/**
 * Windows 窗口过程（WndProc）回调接口
 *
 * 用于子类化窗口，拦截和处理 Windows 消息。
 */
internal interface WindowProc : Callback {
    fun callback(
        hWnd: WinDef.HWND,
        uMsg: Int,
        wParam: LONG_PTR,
        lParam: LONG_PTR
    ): LONG_PTR
}

/**
 * Overlay 窗口过程处理器 - 实现静态热区判定
 *
 * 通过 WM_NCHITTEST 消息实现鼠标事件的选择性穿透：
 * - 顶部 banner 区域：HTCLIENT（接收事件）
 * - 底部控制条区域：HTCLIENT（接收事件）
 * - 中间视频区域：HTTRANSPARENT（穿透到主窗口）
 *
 * 设计原则：
 * - WM_NCHITTEST 只看坐标，不看控件可见性
 * - 使用 @Volatile 避免 snapshot tracking
 * - 必须调用原始 WndProc 处理其他消息
 */
internal class OverlayWindowProc(
    private val originalProc: LONG_PTR,
) : WindowProc {

    /**
     * 热区高度（像素）
     * 使用 @Volatile 避免 WndProc 调用栈中的 Compose snapshot read tracking
     */
    @Volatile
    private var topBannerHeightPx: Int = 80

    @Volatile
    private var bottomControlBarHeightPx: Int = 200

    /**
     * 更新热区高度
     *
     * 由 Compose 侧通过 onGloballyPositioned 或 LaunchedEffect(density) 调用
     */
    fun updateHotZones(topPx: Int, bottomPx: Int) {
        topBannerHeightPx = topPx
        bottomControlBarHeightPx = bottomPx
    }

    override fun callback(
        hWnd: WinDef.HWND,
        uMsg: Int,
        wParam: LONG_PTR,
        lParam: LONG_PTR
    ): LONG_PTR {
        // 处理 WM_NCHITTEST 实现热区判定
        if (uMsg == User32Ext.WM_NCHITTEST) {
            return handleNcHitTest(hWnd, lParam)
        }

        // 其他消息传递给原始 WndProc
        return User32Ext.INSTANCE.CallWindowProcA(originalProc, hWnd, uMsg, wParam, lParam)
    }

    private fun handleNcHitTest(hWnd: WinDef.HWND, lParam: LONG_PTR): LONG_PTR {
        // 提取鼠标坐标（屏幕坐标）
        val screenY = GET_Y_LPARAM(lParam.toLong())

        // 获取窗口矩形
        val rect = WinDef.RECT()
        if (!User32Ext.INSTANCE.GetWindowRect(hWnd, rect)) {
            // GetWindowRect 失败，返回默认处理
            return User32Ext.INSTANCE.CallWindowProcA(
                originalProc, hWnd, User32Ext.WM_NCHITTEST,
                LONG_PTR(0), lParam
            )
        }

        val windowTop = rect.top
        val windowBottom = rect.bottom
        val windowHeight = windowBottom - windowTop

        // 读取热区高度（volatile read）
        val topHeight = topBannerHeightPx
        val bottomHeight = bottomControlBarHeightPx

        // 计算客户区 Y 坐标
        val clientY = screenY - windowTop

        // 静态热区判定
        return when {
            // 顶部 banner 热区
            clientY <= topHeight -> LONG_PTR(User32Ext.HTCLIENT.toLong())

            // 底部控制条热区
            clientY >= windowHeight - bottomHeight -> LONG_PTR(User32Ext.HTCLIENT.toLong())

            // 中间视频区穿透
            else -> LONG_PTR(User32Ext.HTTRANSPARENT.toLong())
        }
    }
}

/**
 * 主窗口过程处理器 - 同步 overlay 位置
 *
 * 通过拦截主窗口的 Windows 消息，实现 overlay 窗口的自动同步：
 * - WM_WINDOWPOSCHANGED：窗口位置/尺寸改变时同步
 * - WM_SIZE：处理最小化/恢复/最大化
 * - WM_ACTIVATE：处理激活状态变化
 */
internal class MainWindowProc(
    private val originalProc: LONG_PTR,
    private val overlaySync: me.paxton.yanamix.videoplayer.ui.OverlayWindowSync,
) : WindowProc {

    override fun callback(
        hWnd: WinDef.HWND,
        uMsg: Int,
        wParam: LONG_PTR,
        lParam: LONG_PTR
    ): LONG_PTR {
        when (uMsg) {
            User32Ext.WM_WINDOWPOSCHANGED -> {
                // 窗口位置/尺寸改变，同步 overlay
                overlaySync.syncBounds()
            }

            User32Ext.WM_SIZE -> {
                val sizeType = wParam.toInt()
                when (sizeType) {
                    User32Ext.SIZE_MINIMIZED -> overlaySync.onMinimized()
                    User32Ext.SIZE_RESTORED, User32Ext.SIZE_MAXIMIZED -> overlaySync.onRestored()
                }
            }

            User32Ext.WM_ACTIVATE -> {
                val activated = (wParam.toInt() and 0xFFFF) != User32Ext.WA_INACTIVE
                overlaySync.onActivationChanged(activated)
            }
        }

        // 传递给原始 WndProc
        return User32Ext.INSTANCE.CallWindowProcA(originalProc, hWnd, uMsg, wParam, lParam)
    }
}
