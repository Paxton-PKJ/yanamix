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

/**
 * Overlay 窗口过程。负责：
 * 1. `WM_NCHITTEST` 按几何区分「控件区」(HTCLIENT) 与「点击穿透区」(HTTRANSPARENT)——应用内鼠标穿透。
 * 2. `WM_WINDOWPOSCHANGING` 拦截**外部**（AltSnap 等拖窗工具）对 overlay 的移动/缩放，否决 overlay 自身
 *    几何改动并把增量**转移到主窗口**（见 ADR-0034 / change proposal）。
 *
 * 为什么用拦截转发而非 `WS_EX_TRANSPARENT`：AltSnap 用 `WindowFromPoint(pt)` 选目标窗口，而
 * `WS_EX_TRANSPARENT` **不改变 `WindowFromPoint` 的几何命中**（只让鼠标消息在派发时穿透），且我们的
 * overlay 是 D3D+DirectComposition 窗口（非经典分层），`WindowFromPoint` 无论如何都返回 overlay。故改为
 * 「允许其抓到 overlay，但拦截其 SetWindowPos，把移动/缩放 delta 转发给主窗口」。
 *
 * 区分「本应用 sync」与「外部拖窗」：[selfSyncGuard]。sync 对 overlay 的 SetWindowPos 包在 guard 内，
 * guard.active 时放行不转发；否则视为外部来源。
 */
internal class OverlayWindowProc(
    private val originalProc: LONG_PTR,
    private val probeSession: PlayerOverlayProbeSession?,
    private val viewportState: PlayerOverlayViewportState,
    private val selfSyncGuard: OverlaySelfSyncGuard,
    // 处理一帧外部（AltSnap）对 overlay 的几何改动。传入 overlay 目标 rect（WINDOWPOS）与当前旧 rect
    // （GetWindowRect，变化生效前的真值），返回需追加到 WINDOWPOS.flags 的位（全屏钉住→SWP_NOMOVE|
    // SWP_NOSIZE 否决；否则 0 放行）。区间开关、delta=目标−旧、主窗口平行驱动、鼠标松开轮询都在实现方。
    private val onExternalOverlayFrame: (
        newX: Int, newY: Int, newW: Int, newH: Int,
        curX: Int, curY: Int, curW: Int, curH: Int,
        hasMove: Boolean, hasSize: Boolean,
    ) -> Int,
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
        when (uMsg) {
            User32Ext.WM_NCHITTEST -> return handleNcHitTest(hWnd, lParam)
            User32Ext.WM_WINDOWPOSCHANGING -> handleWindowPosChanging(hWnd, lParam)
        }
        return User32Ext.INSTANCE.CallWindowProcA(originalProc, hWnd, uMsg, wParam, lParam)
    }

    /**
     * 拦截外部对 overlay 的 `WM_WINDOWPOSCHANGING`（见 ADR-0034 v5）：`!guard.active` 且改几何时，读
     * WINDOWPOS 目标 rect 与 overlay **当前旧 rect**（WINDOWPOSCHANGING 在变化生效前发，GetWindowRect 得旧
     * 值），交给 [onExternalOverlayFrame] 算 `delta = 目标 − 旧`（净增量，天然剔除任何被动漂移，永不累加），
     * 据返回值决定否决（全屏钉住）或放行。本应用自身 sync 放行不干预。
     */
    private fun handleWindowPosChanging(hWnd: WinDef.HWND, lParam: LONG_PTR) {
        if (selfSyncGuard.active) return
        val wp = WindowPos(com.sun.jna.Pointer(lParam.toLong()))
        wp.read()

        val hasMove = (wp.flags and User32Ext.SWP_NOMOVE) == 0
        val hasSize = (wp.flags and User32Ext.SWP_NOSIZE) == 0
        if (!hasMove && !hasSize) return // 纯 z-order/其他变化，非几何拖动，放行。

        val rect = WinDef.RECT()
        if (!User32Ext.INSTANCE.GetWindowRect(hWnd, rect)) return
        val curX = rect.left
        val curY = rect.top
        val curW = rect.right - rect.left
        val curH = rect.bottom - rect.top

        val addFlags = onExternalOverlayFrame(
            wp.x, wp.y, wp.cx, wp.cy, curX, curY, curW, curH, hasMove, hasSize,
        )
        if (addFlags != 0) {
            wp.flags = wp.flags or addFlags
            wp.write()
        }
    }

    private fun handleNcHitTest(hWnd: WinDef.HWND, lParam: LONG_PTR): LONG_PTR {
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
        val hit = hitPlayerOverlayViewportChrome(
            x = clientX,
            y = clientY,
            viewportWidthPx = viewport?.widthPx ?: 0,
            viewportHeightPx = viewport?.heightPx ?: 0,
            topBannerHeightPx = topBannerHeightPx,
            bottomControlBarHeightPx = bottomControlBarHeightPx,
        )
        return when (hit) {
            PlayerOverlayHitResult.Client -> LONG_PTR(User32Ext.HTCLIENT.toLong())
            PlayerOverlayHitResult.Transparent -> LONG_PTR(User32Ext.HTTRANSPARENT.toLong())
        }
    }
}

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
