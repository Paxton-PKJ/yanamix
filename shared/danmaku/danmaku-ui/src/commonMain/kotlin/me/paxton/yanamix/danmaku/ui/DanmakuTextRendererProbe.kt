package me.paxton.yanamix.danmaku.ui

import androidx.compose.runtime.staticCompositionLocalOf

/** Explicit controlled-test observation. Ordinary playback installs no observer or per-frame snapshot. */
data class DanmakuTextRendererFrame(
    val renderer: String,
    val instance: Long,
    val captures: Long,
    val hotPasses: Long,
    val resident: Int,
    val ready: Int,
    val workerThreadId: Long,
)

interface DanmakuTextRendererProbe {
    fun onFrame(frame: DanmakuTextRendererFrame)
    fun onClosed(frame: DanmakuTextRendererFrame) = Unit
    fun onFailure(cause: Throwable) = Unit
}

val LocalDanmakuTextRendererProbe = staticCompositionLocalOf<DanmakuTextRendererProbe?> { null }
