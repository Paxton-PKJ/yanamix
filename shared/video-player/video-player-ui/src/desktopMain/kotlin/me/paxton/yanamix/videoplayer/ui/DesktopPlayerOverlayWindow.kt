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
import me.paxton.yanamix.videoplayer.ui.platform.MainWindowProc
import me.paxton.yanamix.videoplayer.ui.platform.OverlayWindowProc
import me.paxton.yanamix.videoplayer.api.PlayerAudioTrack
import me.paxton.yanamix.videoplayer.api.PlayerError
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerSubtitleTrack
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.PlayerVideoTrack
import me.paxton.yanamix.videoplayer.api.SelectedTrackState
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
    tracks: PlayerTracks,
    selected: SelectedTrackState,
    sources: List<PlayerMediaSource>,
    commandError: PlayerError?,
    onPlayPause: () -> Unit,
    onSeek: (kotlin.time.Duration) -> Unit,
    onStop: () -> Unit,
    onExit: () -> Unit,
    onVideoSelected: (PlayerVideoTrack) -> Unit,
    onAudioSelected: (PlayerAudioTrack) -> Unit,
    onSubtitleSelected: (PlayerSubtitleTrack?) -> Unit,
    onSourceSelected: (PlayerMediaSource) -> Unit,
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

            val installation = overlayHwnd?.let { setupOverlayWindow(ownerHwnd, it) }

            onDispose {
                installation?.close()
            }
        }

        // 渲染 overlay 内容
        PlayerOverlayContent(
            state = state,
            position = position,
            buffering = buffering,
            tracks = tracks,
            selected = selected,
            sources = sources,
            commandError = commandError,
            onPlayPause = onPlayPause,
            onSeek = onSeek,
            onStop = onStop,
            onExit = onExit,
            onVideoSelected = onVideoSelected,
            onAudioSelected = onAudioSelected,
            onSubtitleSelected = onSubtitleSelected,
            onSourceSelected = onSourceSelected,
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
private fun setupOverlayWindow(ownerHwnd: WinDef.HWND, overlayHwnd: WinDef.HWND): DesktopOverlayWindowInstallation {
    require(EventQueue.isDispatchThread()) { "setupOverlayWindow must be called on AWT EDT" }

    val ownerPointerValue = Pointer.nativeValue(ownerHwnd.pointer)
    val originalOwner = User32Ext.INSTANCE.GetWindowLongPtrA(overlayHwnd, User32Ext.GWL_HWNDPARENT)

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
    val updatedExStyle = User32Ext.INSTANCE.GetWindowLongPtrA(overlayHwnd, User32Ext.GWL_EXSTYLE).toLong()

    // 3. 子类化 overlay WndProc 实现热区穿透
    val originalOverlayProc = User32Ext.INSTANCE.GetWindowLongPtrA(overlayHwnd, User32Ext.GWL_WNDPROC)
    val overlayProc = OverlayWindowProc(originalOverlayProc)

    // 注意：需要保持 overlayProc 的强引用，避免被 GC
    User32Ext.INSTANCE.SetWindowLongPtrA(
        overlayHwnd,
        User32Ext.GWL_WNDPROC,
        LONG_PTR(Pointer.nativeValue(com.sun.jna.CallbackReference.getFunctionPointer(overlayProc)))
    )

    val overlaySync = OverlayWindowSync(ownerHwnd, overlayHwnd)
    val originalOwnerProc = User32Ext.INSTANCE.GetWindowLongPtrA(ownerHwnd, User32Ext.GWL_WNDPROC)
    val mainProc = MainWindowProc(originalOwnerProc, overlaySync)
    User32Ext.INSTANCE.SetWindowLongPtrA(
        ownerHwnd,
        User32Ext.GWL_WNDPROC,
        LONG_PTR(Pointer.nativeValue(com.sun.jna.CallbackReference.getFunctionPointer(mainProc)))
    )

    // 4. 同步初始位置
    overlaySync.forceSync()

    println("Overlay window setup complete:")
    println("  Owner HWND: ${ownerHwnd.pointer}")
    println("  Overlay HWND: ${overlayHwnd.pointer}")
    println("  WS_EX_NOACTIVATE: ${(updatedExStyle and User32Ext.WS_EX_NOACTIVATE.toLong()) != 0L}")
    println("  Overlay WndProc subclassed: true")
    println("  Owner WndProc subclassed: true")

    return DesktopOverlayWindowInstallation(
        ownerHwnd = ownerHwnd,
        overlayHwnd = overlayHwnd,
        originalOwner = originalOwner,
        originalOwnerProc = originalOwnerProc,
        originalOverlayProc = originalOverlayProc,
        overlayProc = overlayProc,
        mainProc = mainProc,
    )
}

private class DesktopOverlayWindowInstallation(
    private val ownerHwnd: WinDef.HWND,
    private val overlayHwnd: WinDef.HWND,
    private val originalOwner: LONG_PTR,
    private val originalOwnerProc: LONG_PTR,
    private val originalOverlayProc: LONG_PTR,
    @Suppress("unused") private val overlayProc: OverlayWindowProc,
    @Suppress("unused") private val mainProc: MainWindowProc,
) : AutoCloseable {
    override fun close() {
        require(EventQueue.isDispatchThread()) { "DesktopOverlayWindowInstallation.close must be called on AWT EDT" }
        User32Ext.INSTANCE.SetWindowLongPtrA(ownerHwnd, User32Ext.GWL_WNDPROC, originalOwnerProc)
        User32Ext.INSTANCE.SetWindowLongPtrA(overlayHwnd, User32Ext.GWL_WNDPROC, originalOverlayProc)
        User32Ext.INSTANCE.SetWindowLongPtrA(overlayHwnd, User32Ext.GWL_HWNDPARENT, originalOwner)
    }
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
        if (!EventQueue.isDispatchThread()) {
            EventQueue.invokeLater { onMinimized() }
            return
        }
        User32Ext.INSTANCE.ShowWindow(overlayHwnd, User32Ext.SW_HIDE)
    }

    fun onRestored() {
        if (!EventQueue.isDispatchThread()) {
            EventQueue.invokeLater { onRestored() }
            return
        }
        User32Ext.INSTANCE.ShowWindow(overlayHwnd, User32Ext.SW_SHOWNOACTIVATE)
        forceSync()
    }

    fun onActivationChanged(activated: Boolean) {
        if (activated) forceSync()
    }
}
