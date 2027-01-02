package me.paxton.yanamix.danmaku

import java.awt.EventQueue
import java.awt.Window
import java.lang.ref.WeakReference
import me.paxton.yanamix.danmaku.ui.ComposeDanmakuFrameSource
import me.paxton.yanamix.danmaku.ui.DanmakuFrameSource
import me.paxton.yanamix.platform.api.logging.AppLogger

/** One application window owns its frame source, including both close entry points.
 * Native waits are detached by source.close(); resource release stays on the worker.
 */
internal class DesktopDanmakuFrameSourceOwner(
    private val mode: String = configuredDanmakuFrameSource(),
    private val createWindowSource: ((Window) -> WindowVBlankFrameSource)? = null,
    private val logger: AppLogger? = null,
) : AutoCloseable {
    private var windowReference: WeakReference<Window>? = null
    private var source: DanmakuFrameSource? = null
    private var closed = false

    fun sourceFor(window: Window, mainWindowContainsPlayer: Boolean): DanmakuFrameSource {
        check(EventQueue.isDispatchThread()) { "Bind window frame source on its UI thread" }
        check(mode != "vblank" || mainWindowContainsPlayer) {
            "Window VBlank requires the MediaMP same-window render path"
        }
        source?.let {
            check(windowReference?.get() === window) { "A frame source owner belongs to one window" }
            return it
        }
        windowReference = WeakReference(window)
        return when (mode) {
            "compose" -> ComposeDanmakuFrameSource
            "vblank" -> createWindowSource?.invoke(window) ?: WindowVBlankFrameSource(window, logger = logger)
            else -> error("Invalid danmakuFrameSource: $mode")
        }.also {
            source = it
            // A close request may arrive before the first composition binds a source.
            if (closed) (it as? AutoCloseable)?.close()
        }
    }

    fun requestClose(closeWindow: () -> Unit) {
        check(EventQueue.isDispatchThread()) { "Close window on its UI thread" }
        close()
        closeWindow()
    }

    override fun close() {
        check(EventQueue.isDispatchThread()) { "Close window frame owner on its UI thread" }
        if (closed) return
        closed = true
        (source as? AutoCloseable)?.close()
    }
}
