package me.paxton.yanamix.videoplayer.ui.platform

import com.sun.jna.Callback
import com.sun.jna.platform.win32.BaseTSD.LONG_PTR
import com.sun.jna.platform.win32.WinDef
import me.paxton.yanamix.videoplayer.ui.PlayerOverlayHitResult
import me.paxton.yanamix.videoplayer.ui.PlayerOverlayWindowSync
import me.paxton.yanamix.videoplayer.ui.hitPlayerOverlayChrome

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
        if (uMsg == User32Ext.WM_NCHITTEST) {
            return handleNcHitTest(hWnd, lParam)
        }
        return User32Ext.INSTANCE.CallWindowProcA(originalProc, hWnd, uMsg, wParam, lParam)
    }

    private fun handleNcHitTest(hWnd: WinDef.HWND, lParam: LONG_PTR): LONG_PTR {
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

        val clientY = screenY - rect.top
        val height = rect.bottom - rect.top
        return when (hitPlayerOverlayChrome(clientY, height, topBannerHeightPx, bottomControlBarHeightPx)) {
            PlayerOverlayHitResult.Client -> LONG_PTR(User32Ext.HTCLIENT.toLong())
            PlayerOverlayHitResult.Transparent -> LONG_PTR(User32Ext.HTTRANSPARENT.toLong())
        }
    }
}

internal class MainWindowProc(
    private val originalProc: LONG_PTR,
    private val overlaySync: PlayerOverlayWindowSync,
) : WindowProc {
    override fun callback(
        hWnd: WinDef.HWND,
        uMsg: Int,
        wParam: LONG_PTR,
        lParam: LONG_PTR,
    ): LONG_PTR {
        if (uMsg == User32Ext.WM_ENTERSIZEMOVE) {
            overlaySync.onOwnerEnterSizeMove()
        }
        val result = User32Ext.INSTANCE.CallWindowProcA(originalProc, hWnd, uMsg, wParam, lParam)
        when (uMsg) {
            User32Ext.WM_WINDOWPOSCHANGED -> overlaySync.onOwnerWindowPosChanged()
            User32Ext.WM_EXITSIZEMOVE -> overlaySync.onOwnerExitSizeMove()
            User32Ext.WM_SIZE -> when (wParam.toInt()) {
                User32Ext.SIZE_MINIMIZED -> overlaySync.onMinimized()
                User32Ext.SIZE_RESTORED,
                User32Ext.SIZE_MAXIMIZED,
                -> overlaySync.onRestored()
            }
        }
        return result
    }
}
