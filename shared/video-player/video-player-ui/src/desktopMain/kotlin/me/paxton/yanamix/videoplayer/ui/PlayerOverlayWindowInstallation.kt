package me.paxton.yanamix.videoplayer.ui

import com.sun.jna.CallbackReference
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.BaseTSD.LONG_PTR
import com.sun.jna.platform.win32.WinDef
import com.sun.jna.platform.win32.WinUser
import java.awt.EventQueue
import javax.swing.JFrame
import me.paxton.yanamix.videoplayer.ui.platform.MainWindowProc
import me.paxton.yanamix.videoplayer.ui.platform.OverlayWindowProc
import me.paxton.yanamix.videoplayer.ui.platform.User32Ext

internal fun setupOverlayWindow(
    ownerHwnd: WinDef.HWND,
    overlayHwnd: WinDef.HWND,
    overlayFrame: JFrame,
    initialBounds: PlayerContentBounds,
    probeSession: PlayerOverlayProbeSession?,
    requestRebuild: () -> Unit,
): PlayerOverlayWindowInstallation {
    require(EventQueue.isDispatchThread()) { "setupOverlayWindow must be called on AWT EDT" }

    probeSession?.resetForOverlay(overlayFrame)
    val composeSizeBridge = OverlayComposeSizeBridge.createOrNull(overlayFrame, probeSession)
    val preallocatedSizeResult = resolvePreallocatedOverlaySize(probeSession)
    val viewportState = PlayerOverlayViewportState(initialBounds.takeIf { it.isUsable })

    val ownerPointerValue = Pointer.nativeValue(ownerHwnd.pointer)
    val originalOwner = User32Ext.INSTANCE.GetWindowLongPtrA(overlayHwnd, User32Ext.GWL_HWNDPARENT)
    User32Ext.INSTANCE.SetWindowLongPtrA(
        overlayHwnd,
        User32Ext.GWL_HWNDPARENT,
        LONG_PTR(ownerPointerValue),
    )

    val exStyle = User32Ext.INSTANCE.GetWindowLongPtrA(overlayHwnd, User32Ext.GWL_EXSTYLE)
    User32Ext.INSTANCE.SetWindowLongPtrA(
        overlayHwnd,
        User32Ext.GWL_EXSTYLE,
        LONG_PTR(exStyle.toLong() or User32Ext.WS_EX_NOACTIVATE.toLong()),
    )

    val style = User32Ext.INSTANCE.GetWindowLongPtrA(overlayHwnd, User32Ext.GWL_STYLE)
    val nonResizableStyle = style.toLong() and User32Ext.WS_THICKFRAME.toLong().inv() and
        User32Ext.WS_CAPTION.toLong().inv()
    User32Ext.INSTANCE.SetWindowLongPtrA(
        overlayHwnd,
        User32Ext.GWL_STYLE,
        LONG_PTR(nonResizableStyle),
    )
    User32Ext.INSTANCE.ShowWindow(overlayHwnd, User32Ext.SW_HIDE)

    val selfSyncGuard = me.paxton.yanamix.videoplayer.ui.platform.OverlaySelfSyncGuard()
    val sync = PlayerOverlayWindowSync(
        ownerHwnd,
        overlayHwnd,
        probeSession,
        composeSizeBridge,
        preallocatedSizeResult.size,
        viewportState,
        requestRebuild,
        selfSyncGuard,
    )
    val originalOverlayProc = User32Ext.INSTANCE.GetWindowLongPtrA(overlayHwnd, User32Ext.GWL_WNDPROC)
    val overlayProc = OverlayWindowProc(
        originalProc = originalOverlayProc,
        probeSession = probeSession,
        viewportState = viewportState,
        selfSyncGuard = selfSyncGuard,
        onExternalOverlayFrame = { nx, ny, nw, nh, cx, cy, cw, ch, hasMove, hasSize ->
            sync.onExternalOverlayFrame(nx, ny, nw, nh, cx, cy, cw, ch, hasMove, hasSize)
        },
    )
    User32Ext.INSTANCE.SetWindowLongPtrA(
        overlayHwnd,
        User32Ext.GWL_WNDPROC,
        LONG_PTR(Pointer.nativeValue(CallbackReference.getFunctionPointer(overlayProc))),
    )

    val originalOwnerProc = User32Ext.INSTANCE.GetWindowLongPtrA(ownerHwnd, User32Ext.GWL_WNDPROC)
    val mainProc = MainWindowProc(originalOwnerProc, sync)
    User32Ext.INSTANCE.SetWindowLongPtrA(
        ownerHwnd,
        User32Ext.GWL_WNDPROC,
        LONG_PTR(Pointer.nativeValue(CallbackReference.getFunctionPointer(mainProc))),
    )
    sync.syncInitialBounds(initialBounds)

    return PlayerOverlayWindowInstallation(
        ownerHwnd = ownerHwnd,
        overlayHwnd = overlayHwnd,
        originalOwner = originalOwner,
        originalOwnerProc = originalOwnerProc,
        originalOverlayProc = originalOverlayProc,
        overlayProc = overlayProc,
        mainProc = mainProc,
        composeSizeBridge = composeSizeBridge,
        sync = sync,
    )
}

internal class PlayerOverlayViewportState(
    initialViewport: PlayerContentBounds? = null,
) {
    @Volatile
    var viewport: PlayerContentBounds? = initialViewport
        private set

    fun update(viewport: PlayerContentBounds?) {
        this.viewport = viewport?.takeIf { it.isUsable }
    }
}

internal class PlayerOverlayWindowInstallation(
    private val ownerHwnd: WinDef.HWND,
    private val overlayHwnd: WinDef.HWND,
    private val originalOwner: LONG_PTR,
    private val originalOwnerProc: LONG_PTR,
    private val originalOverlayProc: LONG_PTR,
    @Suppress("unused") private val overlayProc: OverlayWindowProc,
    @Suppress("unused") private val mainProc: MainWindowProc,
    @Suppress("unused") private val composeSizeBridge: OverlayComposeSizeBridge?,
    private val sync: PlayerOverlayWindowSync,
) : AutoCloseable {
    fun syncBounds(bounds: PlayerContentBounds) {
        sync.syncBounds(bounds)
    }

    fun disableSync() {
        sync.disable()
    }

    fun enableSync() {
        sync.enable()
    }

    override fun close() {
        require(EventQueue.isDispatchThread()) { "PlayerOverlayWindowInstallation.close must be called on AWT EDT" }
        sync.close()
        User32Ext.INSTANCE.SetWindowLongPtrA(ownerHwnd, User32Ext.GWL_WNDPROC, originalOwnerProc)
        User32Ext.INSTANCE.SetWindowLongPtrA(overlayHwnd, User32Ext.GWL_WNDPROC, originalOverlayProc)
        User32Ext.INSTANCE.SetWindowLongPtrA(overlayHwnd, User32Ext.GWL_HWNDPARENT, originalOwner)
    }
}

private fun resolvePreallocatedOverlaySize(
    probeSession: PlayerOverlayProbeSession?,
): PlayerOverlayPreallocatedSizeResult {
    val workAreas = mutableListOf<PlayerOverlayWorkArea>()
    val errors = mutableListOf<String>()
    val callback = WinUser.MONITORENUMPROC { monitor, _, _, _ ->
        val monitorInfo = WinUser.MONITORINFO()
        monitorInfo.cbSize = monitorInfo.size()
        val infoResult = runCatching {
            User32Ext.INSTANCE.GetMonitorInfoA(monitor, monitorInfo)
        }.getOrElse { error ->
            errors += "GetMonitorInfoA threw ${error::class.qualifiedName}: ${error.message}"
            false
        }
        if (infoResult) {
            val work = monitorInfo.rcWork
            workAreas += PlayerOverlayWorkArea(
                leftPx = work.left,
                topPx = work.top,
                widthPx = work.right - work.left,
                heightPx = work.bottom - work.top,
            )
        } else {
            errors += "GetMonitorInfoA returned false lastError=${Native.getLastError()}"
        }
        1
    }
    val enumResult = runCatching {
        User32Ext.INSTANCE.EnumDisplayMonitors(null, null, callback, WinDef.LPARAM(0))
    }.getOrElse { error ->
        errors += "EnumDisplayMonitors threw ${error::class.qualifiedName}: ${error.message}"
        false
    }
    if (!enumResult) {
        errors += "EnumDisplayMonitors returned false lastError=${Native.getLastError()}"
    }

    val result = preallocatedOverlaySizeOrFallback(workAreas)
    if (result.source == PlayerOverlayPreallocatedSizeSource.Fallback2k) {
        logOverlayBridgeError(
            "Monitor work area enumeration failed; using user-requested " +
                "${FALLBACK_PREALLOCATED_OVERLAY_WIDTH_PX}x${FALLBACK_PREALLOCATED_OVERLAY_HEIGHT_PX} " +
                "overlay fallback. workAreaCount=${workAreas.size}; errors=${errors.joinToString(" | ")}",
            null,
        )
    }
    probeSession?.logEvent(
        event = "monitor-work-area",
        sequence = null,
        fields = mapOf(
            "enumResult" to enumResult,
            "workAreaCount" to workAreas.size,
            "source" to result.source.name,
            "width" to result.size.widthPx,
            "height" to result.size.heightPx,
            "errors" to errors,
        ),
    )
    return result
}
