package me.paxton.yanamix.window

import com.sun.jna.Native
import com.sun.jna.platform.win32.WinDef.HWND
import com.sun.jna.platform.win32.WinUser
import com.sun.jna.platform.win32.WinUser.MONITORINFO
import java.awt.EventQueue
import java.awt.Window

/**
 * MediaMP Compose-canvas 路径的 Windows 无边框全屏控制器。
 *
 * 与 mpv 的 child Canvas reparent 全屏完全独立。本控制器只调整主 AWT 窗口的 Win32 style / rect，
 * 不使用 Compose Desktop 的独占式 [androidx.compose.ui.window.WindowPlacement.Fullscreen]：独占式全屏在
 * 失焦、多显示器点击与恢复 WindowPlacement 时会重建主 Skiko 窗口状态，正是 MediaMP 主画布路径的
 * 尺寸错乱和退出卡顿来源。退出时恢复进入前的完整 WINDOWPLACEMENT，因此 Maximized 不会退成 Floating。
 */
internal class WindowsComposeFullscreenController(
    private val host: ComposeFullscreenWindowHost,
) {
    constructor(window: Window) : this(composeFullscreenWindowHost(window))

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

private fun composeFullscreenWindowHost(window: Window): ComposeFullscreenWindowHost =
    if (System.getProperty("os.name").orEmpty().lowercase().contains("win")) {
        Win32ComposeFullscreenWindowHost(window)
    } else {
        UnsupportedComposeFullscreenWindowHost
    }

private object UnsupportedComposeFullscreenWindowHost : ComposeFullscreenWindowHost {
    override fun enterFullscreen(): ComposeFullscreenRestoreState =
        error("MediaMP Compose-canvas fullscreen is only available on Windows.")

    override fun restore(state: ComposeFullscreenRestoreState) = Unit
}

internal interface ComposeFullscreenWindowHost {
    fun enterFullscreen(): ComposeFullscreenRestoreState

    fun restore(state: ComposeFullscreenRestoreState)
}

/** 进入前的完整 Win32 placement + style；字段保持纯值，便于无原生窗口的 JVM 回归测试。 */
internal data class ComposeFullscreenRestoreState(
    val style: Long,
    val placement: ComposeWindowPlacementSnapshot,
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
