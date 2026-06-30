package me.paxton.yanamix.danmaku.ui

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import me.paxton.yanamix.danmaku.api.Danmaku
import me.paxton.yanamix.danmaku.api.DanmakuConfig
import me.paxton.yanamix.danmaku.api.DanmakuLocation

@Stable
class DanmakuHostState {

    var config: DanmakuConfig by mutableStateOf(DanmakuConfig())
        private set

    internal var estimatedPositionMs by mutableLongStateOf(0L)
        private set

    internal val visibleDanmaku = mutableStateListOf<ActiveDanmaku>()

    private var allDanmaku: List<Danmaku> = emptyList()
    private var nextIndex = 0

    private var anchorPositionMs = 0L
    private var anchorWallNanos = 0L
    private var speed = 1.0f
    private var paused = true
    private var needsAnchorReset = true

    private var trackAllocator = TrackAllocator(DEFAULT_TRACK_COUNT)
    internal var hostWidth = 0f
        private set
    private var trackHeight = 0f

    fun setAnchor(positionMs: Long, wallNanos: Long, speed: Float) {
        this.anchorPositionMs = positionMs
        this.anchorWallNanos = wallNanos
        this.speed = speed
        this.needsAnchorReset = false
        estimatedPositionMs = positionMs
    }

    fun setPaused(paused: Boolean) {
        if (this.paused == paused) return
        if (!paused) {
            anchorPositionMs = estimatedPositionMs
            needsAnchorReset = true
        }
        this.paused = paused
    }

    fun repopulate(danmakuList: List<Danmaku>, currentPositionMs: Long) {
        allDanmaku = danmakuList.sortedBy { it.playTimeMs }
        visibleDanmaku.clear()
        trackAllocator.reset()
        estimatedPositionMs = currentPositionMs
        anchorPositionMs = currentPositionMs
        needsAnchorReset = true
        nextIndex = allDanmaku.indexOfFirst { it.playTimeMs >= currentPositionMs }.coerceAtLeast(0)
    }

    fun syncPosition(positionMs: Long, speed: Float) {
        this.anchorPositionMs = positionMs
        this.speed = speed
        this.needsAnchorReset = true
        estimatedPositionMs = positionMs
    }

    fun updateSpeed(rate: Float) {
        anchorPositionMs = estimatedPositionMs
        needsAnchorReset = true
        speed = rate
    }

    fun updateConfig(config: DanmakuConfig) {
        this.config = config
    }

    fun tick(frameTimeNanos: Long) {
        if (paused) return

        if (needsAnchorReset) {
            anchorWallNanos = frameTimeNanos
            needsAnchorReset = false
        }

        val elapsedNanos = frameTimeNanos - anchorWallNanos
        val elapsedMs = (elapsedNanos / 1_000_000L * speed).toLong()
        estimatedPositionMs = anchorPositionMs + elapsedMs

        emitNewDanmaku()
        expireOldDanmaku()
    }

    internal fun setHostSize(width: Float, height: Float) {
        hostWidth = width
        val displayHeight = height * config.displayAreaRatio
        val scaledFontSize = BASE_FONT_SIZE * config.fontScale
        val newTrackCount = (displayHeight / (scaledFontSize + TRACK_GAP)).toInt().coerceAtLeast(1)
        trackHeight = scaledFontSize + TRACK_GAP
        if (newTrackCount != trackAllocator.trackCount) {
            trackAllocator = TrackAllocator(newTrackCount)
        }
    }

    private fun emitNewDanmaku() {
        val windowStartMs = estimatedPositionMs - EMIT_LOOK_BEHIND_MS
        val windowEndMs = estimatedPositionMs + EMIT_LOOK_AHEAD_MS

        while (nextIndex < allDanmaku.size) {
            val d = allDanmaku[nextIndex]
            if (d.playTimeMs > windowEndMs) break
            if (d.playTimeMs < windowStartMs) {
                nextIndex++
                continue
            }

            if (!isLocationAllowed(d.location)) {
                nextIndex++
                continue
            }

            if (config.densityLimit > 0 && visibleDanmaku.size >= config.densityLimit) {
                nextIndex++
                continue
            }

            val durationMs = computeDuration(d)
            val track = trackAllocator.allocate(d.location, estimatedPositionMs, durationMs)
            if (track < 0) {
                nextIndex++
                continue
            }

            val textWidth = estimateTextWidth(d.text)
            visibleDanmaku.add(
                ActiveDanmaku(
                    danmaku = d,
                    track = track,
                    entryTimeMs = estimatedPositionMs,
                    durationMs = durationMs,
                    textWidth = textWidth,
                )
            )
            nextIndex++
        }
    }

    private fun expireOldDanmaku() {
        visibleDanmaku.removeAll { it.exitTimeMs <= estimatedPositionMs }
    }

    private fun isLocationAllowed(location: DanmakuLocation): Boolean = when (location) {
        DanmakuLocation.ROLLING -> config.allowRolling
        DanmakuLocation.TOP -> config.allowTop
        DanmakuLocation.BOTTOM -> config.allowBottom
    }

    private fun computeDuration(danmaku: Danmaku): Long {
        val baseDuration = when (danmaku.location) {
            DanmakuLocation.ROLLING -> ROLLING_DURATION_MS
            DanmakuLocation.TOP, DanmakuLocation.BOTTOM -> FIXED_DURATION_MS
        }
        return (baseDuration / config.speed).toLong()
    }

    private fun estimateTextWidth(text: String): Float {
        return text.length * BASE_FONT_SIZE * config.fontScale * CHAR_WIDTH_FACTOR
    }

    internal companion object {
        const val DEFAULT_TRACK_COUNT = 12
        const val BASE_FONT_SIZE = 24f
        const val TRACK_GAP = 4f
        const val ROLLING_DURATION_MS = 8000L
        const val FIXED_DURATION_MS = 5000L
        const val CHAR_WIDTH_FACTOR = 0.6f
        const val EMIT_LOOK_BEHIND_MS = 100L
        const val EMIT_LOOK_AHEAD_MS = 50L
    }
}
