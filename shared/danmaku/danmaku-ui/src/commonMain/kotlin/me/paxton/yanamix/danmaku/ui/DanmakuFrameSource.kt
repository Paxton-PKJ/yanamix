package me.paxton.yanamix.danmaku.ui

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos as withComposeFrameNanos

/** Frame callbacks execute in the Host's UI coroutine. Keep one monotonic domain
 * for the lifetime of its state; changing clock domains while playing is invalid.
 */
fun interface DanmakuFrameSource {
    suspend fun withFrameNanos(onFrame: (Long) -> Unit)
}

object ComposeDanmakuFrameSource : DanmakuFrameSource {
    override suspend fun withFrameNanos(onFrame: (Long) -> Unit) {
        withComposeFrameNanos(onFrame)
    }
}

val LocalDanmakuFrameSource = staticCompositionLocalOf<DanmakuFrameSource> { ComposeDanmakuFrameSource }

internal suspend fun runDanmakuFrames(
    state: DanmakuHostState,
    trace: DanmakuFrameTrace?,
    frameSource: DanmakuFrameSource,
) {
    while (true) {
        frameSource.withFrameNanos { frameTimeNanos ->
            if (trace == null) {
                state.tick(frameTimeNanos)
            } else {
                val arrival = trace.nowNanos()
                val anchorResetPending = state.anchorResetPending
                val start = trace.nowNanos()
                state.tick(frameTimeNanos)
                val end = trace.nowNanos()
                trace.recordTick(
                    frameTimeNanos = frameTimeNanos,
                    arrivalNanos = arrival,
                    startNanos = start,
                    endNanos = end,
                    paused = state.isPaused,
                    motionPosMs = state.motionPosMs,
                    playbackSpeed = state.playbackSpeed,
                    danmakuSpeed = state.config.speed,
                    visibleCount = state.visibleDanmaku.size,
                    hostWidth = state.hostWidth,
                    hostHeight = state.hostHeight,
                    canvasWidth = 0f,
                    canvasHeight = 0f,
                    density = state.density,
                    fontScale = state.config.fontScale,
                    strokeWidth = state.config.strokeWidth,
                    displayAreaRatio = state.config.displayAreaRatio,
                    globalOffsetMs = state.config.globalOffsetMs,
                    anchorResetPending = anchorResetPending,
                )
                if (trace.checkpointsEnabled) trace.recordCheckpoint(DanmakuCheckpointKind.TickAfterRecord)
            }
        }
    }
}
