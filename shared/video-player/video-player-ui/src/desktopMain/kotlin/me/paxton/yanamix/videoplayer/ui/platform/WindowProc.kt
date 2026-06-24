package me.paxton.yanamix.videoplayer.ui.platform

import com.sun.jna.Callback
import com.sun.jna.platform.win32.BaseTSD.LONG_PTR
import com.sun.jna.platform.win32.WinDef
import me.paxton.yanamix.videoplayer.ui.PlayerOverlayHitResult
import me.paxton.yanamix.videoplayer.ui.PROBE_ENABLED
import me.paxton.yanamix.videoplayer.ui.PlayerOverlayViewportState
import me.paxton.yanamix.videoplayer.ui.PlayerOverlayProbeSession
import me.paxton.yanamix.videoplayer.ui.PlayerOverlayWindowSync
import me.paxton.yanamix.videoplayer.ui.hitPlayerOverlayViewportChrome

internal interface WindowProc : Callback {
    fun callback(
        hWnd: WinDef.HWND,
        uMsg: Int,
        wParam: LONG_PTR,
        lParam: LONG_PTR,
    ): LONG_PTR
}

internal class OverlayWindowProc(
    private val originalProc: LONG_PTR,
    private val probeSession: PlayerOverlayProbeSession?,
    private val viewportState: PlayerOverlayViewportState,
    private val onShortcutBypassRequested: () -> Unit,
) : WindowProc {
    @Volatile
    private var topBannerHeightPx: Int = 80

    @Volatile
    private var bottomControlBarHeightPx: Int = 200

    override fun callback(
        hWnd: WinDef.HWND,
        uMsg: Int,
        wParam: LONG_PTR,
        lParam: LONG_PTR,
    ): LONG_PTR {
        if (PROBE_ENABLED) {
            val sequence = probeSession?.sequenceForNativeCallback()
            when (uMsg) {
                User32Ext.WM_WINDOWPOSCHANGED -> probeSession?.logEvent(
                    event = "overlay-wm-windowpos",
                    sequence = sequence,
                )
                User32Ext.WM_SIZE -> probeSession?.logEvent(
                    event = "overlay-wm-size",
                    sequence = sequence,
                    fields = mapOf("wParam" to wParam.toInt()),
                )
            }
        }
        if (uMsg == User32Ext.WM_NCHITTEST) {
            return handleNcHitTest(hWnd, lParam)
        }
        return User32Ext.INSTANCE.CallWindowProcA(originalProc, hWnd, uMsg, wParam, lParam)
    }

    private fun handleNcHitTest(hWnd: WinDef.HWND, lParam: LONG_PTR): LONG_PTR {
        if (isShortcutModifierDown()) {
            onShortcutBypassRequested()
            return LONG_PTR(User32Ext.HTTRANSPARENT.toLong())
        }
        val screenX = GET_X_LPARAM(lParam.toLong())
        val screenY = GET_Y_LPARAM(lParam.toLong())
        val rect = WinDef.RECT()
        if (!User32Ext.INSTANCE.GetWindowRect(hWnd, rect)) {
            return User32Ext.INSTANCE.CallWindowProcA(
                originalProc,
                hWnd,
                User32Ext.WM_NCHITTEST,
                LONG_PTR(0),
                lParam,
            )
        }

        val viewport = viewportState.viewport
        val clientX = screenX - rect.left
        val clientY = screenY - rect.top
        return when (
            hitPlayerOverlayViewportChrome(
                x = clientX,
                y = clientY,
                viewportWidthPx = viewport?.widthPx ?: 0,
                viewportHeightPx = viewport?.heightPx ?: 0,
                topBannerHeightPx = topBannerHeightPx,
                bottomControlBarHeightPx = bottomControlBarHeightPx,
            )
        ) {
            PlayerOverlayHitResult.Client -> LONG_PTR(User32Ext.HTCLIENT.toLong())
            PlayerOverlayHitResult.Transparent -> LONG_PTR(User32Ext.HTTRANSPARENT.toLong())
        }
    }
}

internal fun shouldBypassOverlayHitTestForShortcutModifier(
    isVirtualKeyDown: (Int) -> Boolean,
): Boolean = SHORTCUT_PASSTHROUGH_MODIFIER_KEYS.any(isVirtualKeyDown)

internal fun shouldKeepOverlayHiddenForShortcutBypass(
    modifierDown: Boolean,
    pointerButtonDown: Boolean,
    hiddenForShortcutBypass: Boolean,
): Boolean = modifierDown || (hiddenForShortcutBypass && pointerButtonDown)

internal fun isShortcutModifierDown(): Boolean =
    shouldBypassOverlayHitTestForShortcutModifier(::isVirtualKeyDown)

internal fun isPointerButtonDown(): Boolean =
    SHORTCUT_BYPASS_POINTER_KEYS.any(::isVirtualKeyDown)

private fun isVirtualKeyDown(virtualKey: Int): Boolean =
    User32Ext.INSTANCE.GetAsyncKeyState(virtualKey).toInt() and KEY_PRESSED_MASK != 0

private val SHORTCUT_BYPASS_POINTER_KEYS = intArrayOf(
    User32Ext.VK_LBUTTON,
    User32Ext.VK_RBUTTON,
    User32Ext.VK_MBUTTON,
    User32Ext.VK_XBUTTON1,
    User32Ext.VK_XBUTTON2,
)

private val SHORTCUT_PASSTHROUGH_MODIFIER_KEYS = intArrayOf(
    User32Ext.VK_SHIFT,
    User32Ext.VK_CONTROL,
    User32Ext.VK_MENU,
    User32Ext.VK_LSHIFT,
    User32Ext.VK_RSHIFT,
    User32Ext.VK_LCONTROL,
    User32Ext.VK_RCONTROL,
    User32Ext.VK_LMENU,
    User32Ext.VK_RMENU,
    User32Ext.VK_LWIN,
    User32Ext.VK_RWIN,
)

private const val KEY_PRESSED_MASK = 0x8000

internal class MainWindowProc(
    private val originalProc: LONG_PTR,
    private val overlaySync: PlayerOverlayWindowSync,
) : WindowProc {
    // JNA subclass callbacks for this owner HWND are delivered on the AWT-Windows
    // native toolkit thread, not the AWT Event Dispatch Thread. Do not call
    // Swing/AWT component APIs directly from this callback path.
    override fun callback(
        hWnd: WinDef.HWND,
        uMsg: Int,
        wParam: LONG_PTR,
        lParam: LONG_PTR,
    ): LONG_PTR {
        if (uMsg == User32Ext.WM_ENTERSIZEMOVE) {
            overlaySync.onOwnerEnterSizeMove(hWnd)
        }
        val result = User32Ext.INSTANCE.CallWindowProcA(originalProc, hWnd, uMsg, wParam, lParam)
        when (uMsg) {
            User32Ext.WM_WINDOWPOSCHANGED -> overlaySync.onOwnerWindowPosChanged(hWnd)
            User32Ext.WM_EXITSIZEMOVE -> overlaySync.onOwnerExitSizeMove(hWnd)
            User32Ext.WM_DISPLAYCHANGE,
            User32Ext.WM_DPICHANGED,
            -> overlaySync.onDisplayConfigurationChanged(hWnd, uMsg)
            User32Ext.WM_SIZE -> when (wParam.toInt()) {
                User32Ext.SIZE_MINIMIZED -> overlaySync.onMinimized()
                User32Ext.SIZE_RESTORED,
                User32Ext.SIZE_MAXIMIZED,
                -> overlaySync.onRestored(hWnd)
            }
        }
        return result
    }
}
