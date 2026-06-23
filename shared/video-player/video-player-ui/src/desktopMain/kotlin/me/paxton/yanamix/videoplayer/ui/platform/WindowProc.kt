package me.paxton.yanamix.videoplayer.ui.platform

import com.sun.jna.Callback
import com.sun.jna.platform.win32.BaseTSD.LONG_PTR
import com.sun.jna.platform.win32.WinDef
import me.paxton.yanamix.videoplayer.ui.PlayerOverlayWindowSync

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
        return when {
            clientY <= topBannerHeightPx -> LONG_PTR(User32Ext.HTCLIENT.toLong())
            clientY >= height - bottomControlBarHeightPx -> LONG_PTR(User32Ext.HTCLIENT.toLong())
            else -> LONG_PTR(User32Ext.HTTRANSPARENT.toLong())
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
        when (uMsg) {
            User32Ext.WM_WINDOWPOSCHANGED -> overlaySync.syncBounds()
            User32Ext.WM_SIZE -> when (wParam.toInt()) {
                User32Ext.SIZE_MINIMIZED -> overlaySync.onMinimized()
                User32Ext.SIZE_RESTORED,
                User32Ext.SIZE_MAXIMIZED,
                -> overlaySync.onRestored()
            }
            User32Ext.WM_ACTIVATE -> {
                val activated = (wParam.toInt() and 0xFFFF) != User32Ext.WA_INACTIVE
                overlaySync.onActivationChanged(activated)
            }
        }
        return User32Ext.INSTANCE.CallWindowProcA(originalProc, hWnd, uMsg, wParam, lParam)
    }
}
