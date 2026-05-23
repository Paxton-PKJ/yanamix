package me.paxton.yanamix.videoplayer.api

import kotlin.time.Duration

data class PlayerPosition(
    val position: Duration,
    val duration: Duration? = null,
    val bufferedPosition: Duration? = null,
)
