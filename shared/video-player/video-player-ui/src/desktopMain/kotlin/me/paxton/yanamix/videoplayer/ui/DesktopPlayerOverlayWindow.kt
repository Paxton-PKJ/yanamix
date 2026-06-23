package me.paxton.yanamix.videoplayer.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowState
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.BaseTSD.LONG_PTR
import com.sun.jna.platform.win32.WinDef
import me.paxton.yanamix.videoplayer.ui.platform.User32Ext
import me.paxton.yanamix.videoplayer.ui.platform.HWND_TOP
import me.paxton.yanamix.videoplayer.ui.platform.OverlayWindowProc
import java.awt.EventQueue
import javax.swing.JFrame

/**
 * 桌面端播放器透明叠加窗口
 *
 * 设计原理：
 * - 创建透明的 owned Compose 窗口，叠加在主窗口之上
 * - 通过 owned 关系确保 z-order 和生命周期同步
 * - 通过 WS_EX_NOACTIVATE 确保不抢焦点
 * - 通过 WM_NCHITTEST 实现静态热区穿透（顶部/底部接收事件，中间视频区穿透）
 *
 * 线程模型：
 * - 所有窗口操作在 AWT EDT 执行
 * - Compose recomposition 在 EDT 执行
 * - 使用 @Volatile 避免 WndProc 中的 snapshot tracking
 */
@Composable
internal fun DesktopPlayerOverlayWindow(
    ownerWindow: java.awt.Window,
    state: me.paxton.yanamix.videoplayer.api.PlayerState,
    position: me.paxton.yanamix.videoplayer.api.PlayerPosition,
    buffering: me.paxton.yanamix.videoplayer.api.PlayerBufferingState,
    onPlayPause: () -> Unit,
    onSeek: (kotlin.time.Duration) -> Unit,
    onStop: () -> Unit,
    onExit: () -> Unit,
) {
    Window(
        onCloseRequest = { /* Overlay 由主窗口控制生命周期，不允许直接关闭 */ },
        transparent = true,
        undecorated = true,
        state = WindowState(width = 800.dp, height = 600.dp),
        title = "Player Overlay",
    ) {
        DisposableEffect(ownerWindow) {
            val overlayFrame = window as? JFrame
            val ownerHwnd = WinDef.HWND(Native.getWindowPointer(ownerWindow))
            val overlayHwnd = overlayFrame?.let { WinDef.HWND(Native.getWindowPointer(it)) }

            var overlayProc: OverlayWindowProc? = null

            if (overlayHwnd != null) {
                overlayProc = setupOverlayWindow(ownerHwnd, overlayHwnd)
            }

            onDispose {
                // 保持 overlayProc 引用直到 dispose
                // 避免 GC 回收导致回调失效
                overlayProc?.let {
                    println("Disposing overlay window, releasing WndProc reference")
                }
            }
        }

        // 渲染 overlay 内容
        PlayerOverlayContent(
            state = state,
            position = position,
            buffering = buffering,
            onPlayPause = onPlayPause,
            onSeek = onSeek,
            onStop = onStop,
            onExit = onExit,
        )
    }
}

/**
 * 设置 overlay 窗口的 Win32 属性
 *
 * 1. 建立 owned 关系（GWL_HWNDPARENT）
 * 2. 添加 WS_EX_NOACTIVATE（不抢焦点）
 * 3. 子类化 WndProc 实现 WM_NCHITTEST 热区穿透
 * 4. 同步初始位置
 */
private fun setupOverlayWindow(ownerHwnd: WinDef.HWND, overlayHwnd: WinDef.HWND): OverlayWindowProc {
    require(EventQueue.isDispatchThread()) { "setupOverlayWindow must be called on AWT EDT" }

    val ownerPointerValue = Pointer.nativeValue(ownerHwnd.pointer)

    // 1. 设置 owned 关系
    User32Ext.INSTANCE.SetWindowLongPtrA(
        overlayHwnd,
        User32Ext.GWL_HWNDPARENT,
        LONG_PTR(ownerPointerValue)
    )

    // 2. 添加 WS_EX_NOACTIVATE
    val exStyle = User32Ext.INSTANCE.GetWindowLongPtrA(overlayHwnd, User32Ext.GWL_EXSTYLE)
    User32Ext.INSTANCE.SetWindowLongPtrA(
        overlayHwnd,
        User32Ext.GWL_EXSTYLE,
        LONG_PTR(exStyle.toLong() or User32Ext.WS_EX_NOACTIVATE.toLong())
    )

    // 3. 子类化 WndProc 实现热区穿透
    val originalProc = User32Ext.INSTANCE.GetWindowLongPtrA(overlayHwnd, User32Ext.GWL_WNDPROC)
    val overlayProc = OverlayWindowProc(originalProc)

    // 注意：需要保持 overlayProc 的强引用，避免被 GC
    User32Ext.INSTANCE.SetWindowLongPtrA(
        overlayHwnd,
        User32Ext.GWL_WNDPROC,
        LONG_PTR(Pointer.nativeValue(com.sun.jna.CallbackReference.getFunctionPointer(overlayProc)))
    )

    // 4. 同步初始位置
    syncOverlayBounds(ownerHwnd, overlayHwnd)

    println("Overlay window setup complete:")
    println("  Owner HWND: ${ownerHwnd.pointer}")
    println("  Overlay HWND: ${overlayHwnd.pointer}")
    println("  WS_EX_NOACTIVATE: ${(exStyle.toLong() and User32Ext.WS_EX_NOACTIVATE.toLong()) != 0L}")
    println("  WndProc subclassed: true")

    return overlayProc
}

/**
 * 同步 overlay 窗口位置到主窗口客户区
 *
 * 使用 DeferWindowPos 批量提交窗口位置更新，减少闪烁。
 */
private fun syncOverlayBounds(ownerHwnd: WinDef.HWND, overlayHwnd: WinDef.HWND) {
    require(EventQueue.isDispatchThread()) { "syncOverlayBounds must be called on AWT EDT" }

    val rect = WinDef.RECT()
    if (!User32Ext.INSTANCE.GetClientRect(ownerHwnd, rect)) {
        println("Warning: GetClientRect failed")
        return
    }

    val topLeft = WinDef.POINT()
    topLeft.x = rect.left
    topLeft.y = rect.top
    if (!User32Ext.INSTANCE.ClientToScreen(ownerHwnd, topLeft)) {
        println("Warning: ClientToScreen failed")
        return
    }

    val hdwp = User32Ext.INSTANCE.BeginDeferWindowPos(1)
    if (hdwp.toLong() == 0L) {
        println("Warning: BeginDeferWindowPos failed")
        return
    }

    val hdwp2 = User32Ext.INSTANCE.DeferWindowPos(
        hdwp,
        overlayHwnd,
        HWND_TOP,
        topLeft.x,
        topLeft.y,
        rect.right - rect.left,
        rect.bottom - rect.top,
        User32Ext.SWP_NOACTIVATE
    )

    if (hdwp2.toLong() == 0L) {
        println("Warning: DeferWindowPos failed")
        return
    }

    User32Ext.INSTANCE.EndDeferWindowPos(hdwp2)
}

/**
 * Overlay 窗口同步管理器
 *
 * 负责：
 * - 响应主窗口的 WM_WINDOWPOSCHANGED 同步位置
 * - 响应主窗口的 WM_SIZE 处理最小化/恢复
 * - 响应主窗口的 WM_ACTIVATE 处理激活状态
 *
 * TODO: Step 3 后续实现主窗口 WndProc 子类化，集成此管理器
 */
internal class OverlayWindowSync(
    private val ownerHwnd: WinDef.HWND,
    private val overlayHwnd: WinDef.HWND,
) {
    @Volatile
    private var syncEnabled = true

    fun syncBounds() {
        if (!syncEnabled) return
        if (!EventQueue.isDispatchThread()) {
            EventQueue.invokeLater { syncBoundsInternal() }
            return
        }
        syncBoundsInternal()
    }

    private fun syncBoundsInternal() {
        syncOverlayBounds(ownerHwnd, overlayHwnd)
    }

    fun disableSync() {
        syncEnabled = false
    }

    fun enableSync() {
        syncEnabled = true
    }

    fun forceSync() {
        if (EventQueue.isDispatchThread()) {
            syncBoundsInternal()
        } else {
            EventQueue.invokeLater { syncBoundsInternal() }
        }
    }

    fun onMinimized() {
        // TODO: 暂停动画或隐藏 overlay
    }

    fun onRestored() {
        // TODO: 恢复动画 + 强制同步一次
        forceSync()
    }

    fun onActivationChanged(activated: Boolean) {
        // TODO: 根据激活状态调整行为
    }
}
