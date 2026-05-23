package me.paxton.yanamix.videoplayer.api

import kotlin.time.Duration

enum class PlayerState {
    Idle,
    Loading,
    Ready,
    Buffering,
    Playing,
    Paused,
    Stopped,
    Completed,
    Error,
    Released,
}

data class PlayerBufferingState(
    val isBuffering: Boolean,
    val bufferedPosition: Duration? = null,
)

@JvmInline
value class PlaybackSpeed(val rate: Float) {
    init {
        require(rate > 0f) { "Playback speed must be positive." }
    }

    companion object {
        val Normal = PlaybackSpeed(1.0f)
    }
}
