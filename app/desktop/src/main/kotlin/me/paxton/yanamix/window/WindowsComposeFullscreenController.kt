package me.paxton.yanamix.window

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.WindowState
import com.sun.jna.Native
import com.sun.jna.platform.win32.WinDef.HWND
import com.sun.jna.platform.win32.WinUser
import com.sun.jna.platform.win32.WinUser.MONITORINFO
import java.awt.EventQueue
import java.awt.Frame
import java.awt.Rectangle
import java.awt.Window

/**
 * MediaMP Compose-canvas 路径的桌面全屏控制器。
 *
 * - Windows：调整主 AWT 窗口的 Win32 style / rect，不使用 Compose Desktop 的独占式
 *   [WindowPlacement.Fullscreen]（避免失焦、多显示器点击与恢复 WindowPlacement 时重建主 Skiko
 *   窗口状态）；退出时恢复进入前的完整 WINDOWPLACEMENT，因此 Maximized 不会退成 Floating。
 * - Linux：通过 Compose [WindowState] / AWT 全屏宿主进入并恢复进入前的窗口位置、尺寸与最大化状态。
 */
internal class WindowsComposeFullscreenController(
    private val host: ComposeFullscreenWindowHost,
) {
    constructor(window: Window, windowState: WindowState? = null) : this(
        composeFullscreenWindowHost(window = window, windowState = windowState),
    )

    private var restoreState: ComposeFullscreenRestoreState? = null

    val isFullscreen: Boolean get() = restoreState != null

    fun apply(fullscreen: Boolean) {
        check(EventQueue.isDispatchThread()) {
            "MediaMP fullscreen window changes must run on the AWT event dispatch thread."
        }
        if (fullscreen) enter() else exit()
    }

    private fun enter() {
        if (restoreState != null) return
        restoreState = host.enterFullscreen()
    }

    private fun exit() {
        val state = restoreState ?: return
        host.restore(state)
        restoreState = null
    }
}

internal fun composeFullscreenWindowHost(
    window: Window,
    windowState: WindowState? = null,
    osName: String = System.getProperty("os.name").orEmpty(),
): ComposeFullscreenWindowHost {
    val normalized = osName.lowercase()
    return when {
        "win" in normalized -> Win32ComposeFullscreenWindowHost(window)
        "linux" in normalized -> LinuxComposeFullscreenWindowHost(window, windowState)
        else -> UnsupportedComposeFullscreenWindowHost
    }
}

private object UnsupportedComposeFullscreenWindowHost : ComposeFullscreenWindowHost {
    override fun enterFullscreen(): ComposeFullscreenRestoreState =
        error("MediaMP Compose-canvas fullscreen is only available on Windows and Linux.")

    override fun restore(state: ComposeFullscreenRestoreState) = Unit
}

internal interface ComposeFullscreenWindowHost {
    fun enterFullscreen(): ComposeFullscreenRestoreState

    fun restore(state: ComposeFullscreenRestoreState)
}

/** 进入前的完整 placement + style；字段保持纯值，便于无原生窗口的 JVM 回归测试。 */
internal data class ComposeFullscreenRestoreState(
    val style: Long,
    val placement: ComposeWindowPlacementSnapshot,
    val linuxState: LinuxFullscreenRestoreSnapshot? = null,
)

internal data class LinuxFullscreenRestoreSnapshot(
    val placement: WindowPlacement?,
    val position: WindowPosition?,
    val size: DpSize?,
    val awtBounds: ComposeWindowRect,
    val extendedState: Int,
)

internal data class ComposeWindowPlacementSnapshot(
    val flags: Int,
    val showCommand: Int,
    val minimumPosition: ComposeWindowPoint,
    val maximumPosition: ComposeWindowPoint,
    val normalBounds: ComposeWindowRect,
)

internal data class ComposeWindowPoint(val x: Int, val y: Int)

internal data class ComposeWindowRect(val left: Int, val top: Int, val right: Int, val bottom: Int)

internal class LinuxComposeFullscreenWindowHost(
    private val window: Window,
    private val windowState: WindowState? = null,
) : ComposeFullscreenWindowHost {
    override fun enterFullscreen(): ComposeFullscreenRestoreState {
        val currentBounds = window.bounds
        val awtRect = ComposeWindowRect(
            left = currentBounds.x,
            top = currentBounds.y,
            right = currentBounds.x + currentBounds.width,
            bottom = currentBounds.y + currentBounds.height,
        )
        val extendedState = (window as? Frame)?.extendedState ?: Frame.NORMAL
        val snapshot = LinuxFullscreenRestoreSnapshot(
            placement = windowState?.placement,
            position = windowState?.position,
            size = windowState?.size,
            awtBounds = awtRect,
            extendedState = extendedState,
        )

        if (windowState != null) {
            windowState.placement = WindowPlacement.Fullscreen
        } else {
            val graphicsConfig = window.graphicsConfiguration
            val device = graphicsConfig?.device
            if (device != null && device.isFullScreenSupported) {
                device.fullScreenWindow = window
            } else if (graphicsConfig != null) {
                val screenBounds = graphicsConfig.bounds
                if (window is Frame) {
                    window.extendedState = Frame.NORMAL
                }
                window.bounds = Rectangle(screenBounds)
            }
        }

        return ComposeFullscreenRestoreState(
            style = 0L,
            placement = ComposeWindowPlacementSnapshot(
                flags = 0,
                showCommand = extendedState,
                minimumPosition = ComposeWindowPoint(0, 0),
                maximumPosition = ComposeWindowPoint(0, 0),
                normalBounds = awtRect,
            ),
            linuxState = snapshot,
        )
    }

    override fun restore(state: ComposeFullscreenRestoreState) {
        val linux = state.linuxState
        if (windowState != null && linux?.placement != null) {
            val targetPlacement = if (linux.placement == WindowPlacement.Fullscreen) {
                WindowPlacement.Floating
            } else {
                linux.placement
            }
            windowState.placement = targetPlacement
            if (targetPlacement == WindowPlacement.Floating) {
                linux.position?.let { windowState.position = it }
                linux.size?.let { windowState.size = it }
                val rect = linux.awtBounds
                if (rect.right > rect.left && rect.bottom > rect.top) {
                    window.setBounds(rect.left, rect.top, rect.right - rect.left, rect.bottom - rect.top)
                }
            }
            return
        }

        val device = window.graphicsConfiguration?.device
        if (device != null && device.fullScreenWindow === window) {
            device.fullScreenWindow = null
        }
        val rect = linux?.awtBounds ?: state.placement.normalBounds
        if (window is Frame) {
            window.extendedState = linux?.extendedState ?: Frame.NORMAL
        }
        val isMaximized = ((linux?.extendedState ?: Frame.NORMAL) and Frame.MAXIMIZED_BOTH) == Frame.MAXIMIZED_BOTH
        if (!isMaximized && rect.right > rect.left && rect.bottom > rect.top) {
            window.setBounds(rect.left, rect.top, rect.right - rect.left, rect.bottom - rect.top)
        }
    }
}

private class Win32ComposeFullscreenWindowHost(window: Window) : ComposeFullscreenWindowHost {
    private val user32 = ExtendedUser32.INSTANCE
    private val handle = HWND(Native.getWindowPointer(window))

    override fun enterFullscreen(): ComposeFullscreenRestoreState {
        val placement = WinUser.WINDOWPLACEMENT()
        check(user32.GetWindowPlacement(handle, placement).booleanValue()) {
            "GetWindowPlacement failed while entering MediaMP fullscreen (lastError=${Native.getLastError()})."
        }

        val monitor = user32.MonitorFromWindow(handle, Win32.MONITOR_DEFAULTTONEAREST)
        val monitorInfo = MONITORINFO()
        check(user32.GetMonitorInfoA(monitor, monitorInfo)) {
            "GetMonitorInfo failed while entering MediaMP fullscreen (lastError=${Native.getLastError()})."
        }

        val style = user32.GetWindowLongPtr(handle, Win32.GWL_STYLE).toLong()
        val fullscreenStyle = style and
            Win32.WS_CAPTION.toLong().inv() and
            Win32.WS_THICKFRAME.toLong().inv() and
            Win32.WS_MAXIMIZE.toLong().inv()
        user32.SetWindowLongPtr(handle, Win32.GWL_STYLE, Win32.pointer(fullscreenStyle))

        val bounds = monitorInfo.rcMonitor
        check(
            user32.SetWindowPos(
                handle,
                null,
                bounds.left,
                bounds.top,
                bounds.right - bounds.left,
                bounds.bottom - bounds.top,
                Win32.SWP_NOZORDER or Win32.SWP_NOACTIVATE or Win32.SWP_FRAMECHANGED,
            ),
        ) {
            // style 已经变化，失败时立即恢复，避免把窗口留在不可逆的半全屏态。
            user32.SetWindowLongPtr(handle, Win32.GWL_STYLE, Win32.pointer(style))
            user32.SetWindowPlacement(handle, placement)
            "SetWindowPos failed while entering MediaMP fullscreen (lastError=${Native.getLastError()})."
        }

        return ComposeFullscreenRestoreState(
            style = style,
            placement = placement.toSnapshot(),
        )
    }

    override fun restore(state: ComposeFullscreenRestoreState) {
        user32.SetWindowLongPtr(handle, Win32.GWL_STYLE, Win32.pointer(state.style))
        check(user32.SetWindowPlacement(handle, state.placement.toNative()).booleanValue()) {
            "SetWindowPlacement failed while leaving MediaMP fullscreen (lastError=${Native.getLastError()})."
        }
        check(
            user32.SetWindowPos(
                handle,
                null,
                0,
                0,
                0,
                0,
                Win32.SWP_NOMOVE or Win32.SWP_NOSIZE or Win32.SWP_NOZORDER or
                    Win32.SWP_NOACTIVATE or Win32.SWP_FRAMECHANGED,
            ),
        ) {
            "SetWindowPos frame refresh failed while leaving MediaMP fullscreen " +
                "(lastError=${Native.getLastError()})."
        }
    }
}

private fun WinUser.WINDOWPLACEMENT.toSnapshot(): ComposeWindowPlacementSnapshot =
    ComposeWindowPlacementSnapshot(
        flags = flags,
        showCommand = showCmd,
        minimumPosition = ComposeWindowPoint(ptMinPosition.x, ptMinPosition.y),
        maximumPosition = ComposeWindowPoint(ptMaxPosition.x, ptMaxPosition.y),
        normalBounds = ComposeWindowRect(
            left = rcNormalPosition.left,
            top = rcNormalPosition.top,
            right = rcNormalPosition.right,
            bottom = rcNormalPosition.bottom,
        ),
    )

private fun ComposeWindowPlacementSnapshot.toNative(): WinUser.WINDOWPLACEMENT =
    WinUser.WINDOWPLACEMENT().also { placement ->
        placement.flags = flags
        placement.showCmd = showCommand
        placement.ptMinPosition.x = minimumPosition.x
        placement.ptMinPosition.y = minimumPosition.y
        placement.ptMaxPosition.x = maximumPosition.x
        placement.ptMaxPosition.y = maximumPosition.y
        placement.rcNormalPosition.left = normalBounds.left
        placement.rcNormalPosition.top = normalBounds.top
        placement.rcNormalPosition.right = normalBounds.right
        placement.rcNormalPosition.bottom = normalBounds.bottom
        placement.write()
    }
