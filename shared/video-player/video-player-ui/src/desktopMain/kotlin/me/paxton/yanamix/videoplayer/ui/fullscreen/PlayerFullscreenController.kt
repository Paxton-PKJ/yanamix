package me.paxton.yanamix.videoplayer.ui.fullscreen

import com.sun.jna.platform.win32.WinDef
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import me.paxton.yanamix.videoplayer.ui.fullscreen.internal.FullscreenTransition
import me.paxton.yanamix.videoplayer.ui.fullscreen.internal.FullscreenWindowHandles
import java.awt.Canvas
import java.awt.EventQueue
import javax.swing.JPanel

interface PlayerFullscreenController {
    val isFullscreen: StateFlow<Boolean>
    fun toggle()
    fun enter()
    fun exit()
    fun exitForShutdown()
}

internal class Win32PlayerFullscreenController : PlayerFullscreenController {
    private val _isFullscreen = MutableStateFlow(false)
    override val isFullscreen: StateFlow<Boolean> = _isFullscreen.asStateFlow()

    @Volatile
    private var isTransitioning = false

    private var handles: FullscreenWindowHandles? = null
    private var transition: FullscreenTransition? = null

    fun registerHandles(
        canvasHwnd: WinDef.HWND,
        canvas: Canvas,
        panel: JPanel,
        overlayHwnd: WinDef.HWND,
        overlayOriginalOwner: WinDef.HWND,
        onSyncDisable: () -> Unit,
        onSyncEnable: () -> Unit,
    ) {
        handles = FullscreenWindowHandles(
            canvasHwnd = canvasHwnd,
            canvas = canvas,
            panel = panel,
            overlayHwnd = overlayHwnd,
            overlayOriginalOwner = overlayOriginalOwner,
            onSyncDisable = onSyncDisable,
            onSyncEnable = onSyncEnable,
        )
        transition = FullscreenTransition(handles!!)
    }

    fun unregisterHandles() {
        if (_isFullscreen.value) {
            exitFullscreenInternal(emitState = false, restoreSync = false)
        }
        transition = null
        handles = null
    }

    override fun toggle() {
        if (_isFullscreen.value) exit() else enter()
    }

    override fun enter() {
        if (_isFullscreen.value || isTransitioning) return
        val t = transition ?: return
        require(EventQueue.isDispatchThread()) { "enter() must be called on AWT EDT" }
        isTransitioning = true
        val entered = try {
            t.enter()
        } finally {
            isTransitioning = false
        }
        if (entered) {
            _isFullscreen.value = true
        }
    }

    override fun exit() {
        exitFullscreenInternal(emitState = true, restoreSync = true)
    }

    override fun exitForShutdown() {
        exitFullscreenInternal(emitState = false, restoreSync = false)
    }

    private fun exitFullscreenInternal(emitState: Boolean, restoreSync: Boolean) {
        if (!_isFullscreen.value || isTransitioning) return
        val t = transition ?: return
        isTransitioning = true
        try {
            t.exit(restoreSync = restoreSync)
        } finally {
            isTransitioning = false
        }
        if (emitState) {
            _isFullscreen.value = false
        }
    }
}
