package me.paxton.yanamix.domain.playback

import kotlin.time.Duration

data class PlaybackPosition(
    val position: Duration,
    val duration: Duration? = null,
)
