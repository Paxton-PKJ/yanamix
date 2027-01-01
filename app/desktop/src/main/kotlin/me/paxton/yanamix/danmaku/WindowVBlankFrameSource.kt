package me.paxton.yanamix.danmaku

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import com.sun.jna.Native
import com.sun.jna.platform.win32.WinDef
import java.awt.EventQueue
import java.awt.Window
import java.lang.ref.WeakReference
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicLong
import me.paxton.yanamix.danmaku.ui.DanmakuFrameSource
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogLevel

internal const val DANMAKU_FRAME_SOURCE = "yanamix.experiment.danmakuFrameSource"
internal const val DANMAKU_FRAME_SOURCE_FAILURE = "yanamix.diagnostics.danmakuFrameSourceFailure"

internal fun configuredDanmakuFrameSource(
    mode: String? = System.getProperty(DANMAKU_FRAME_SOURCE),
    osName: String = System.getProperty("os.name").orEmpty(),
): String = when (mode) {
    null -> if (osName.startsWith("Windows", ignoreCase = true)) "vblank" else "compose"
    "vblank" -> "vblank"
    "compose" -> "compose"
    else -> error("Invalid danmakuFrameSource: $mode")
}

@Composable
internal fun rememberDesktopDanmakuFrameSource(
    window: Window,
    mainWindowContainsPlayer: Boolean,
    logger: AppLogger? = null,
    owner: DesktopDanmakuFrameSourceOwner = remember(window, logger) { DesktopDanmakuFrameSourceOwner(logger = logger) },
): DanmakuFrameSource {
    val source = owner.sourceFor(window, mainWindowContainsPlayer)
    DisposableEffect(owner) { onDispose { owner.close() } }
    return source
}

internal class WindowVBlankFrameSource(
    window: Window,
    private val logger: AppLogger? = null,
    private val createDriver: (WinDef.HWND, Long) -> BlockingFramePulse = { handle, id -> WindowsVBlankDriver(handle, id) },
) : DanmakuFrameSource, AutoCloseable {
    val sourceId: Long = sequence.incrementAndGet()
    private val windowReference = WeakReference(window)
    private var delegate: BlockingFrameSource? = null
    private var closed = false

    override suspend fun withFrameNanos(onFrame: (Long) -> Unit) {
        check(EventQueue.isDispatchThread()) { "Window frame callbacks must belong to the UI coroutine" }
        if (closed) throw CancellationException("Window frame source closed")
        val source = delegate ?: run {
            check(System.getProperty("os.name").startsWith("Windows")) { "VBlank frame source requires Windows" }
            val owner = checkNotNull(windowReference.get()) { "Frame source window is unavailable" }
            check(owner.isDisplayable) { "Frame source window has no native peer" }
            val handle = WinDef.HWND(Native.getComponentPointer(owner))
            BlockingFrameSource({ createDriver(handle, sourceId) }, ::reportFailure).also { delegate = it }
        }
        source.withFrameNanos(onFrame)
    }

    override fun close() {
        check(EventQueue.isDispatchThread()) { "Close window frame source on its UI thread" }
        closed = true
        windowReference.clear()
        delegate?.close()
    }

    private fun reportFailure(cause: Throwable) {
        System.getProperties().putIfAbsent(DANMAKU_FRAME_SOURCE_FAILURE, cause.toString())
        logger?.log(
            LogLevel.Error,
            "WindowVBlankFrameSource",
            "[Yanamix display clock] FAILED: $cause",
            cause = cause,
        )
    }

    companion object { private val sequence = AtomicLong() }
}
