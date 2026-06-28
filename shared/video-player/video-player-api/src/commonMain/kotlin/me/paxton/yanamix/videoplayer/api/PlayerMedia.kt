package me.paxton.yanamix.videoplayer.api

import kotlin.time.Duration

data class PlayerMedia(
    val id: String,
    val sources: List<PlayerMediaSource>,
    val title: String? = null,
    val logoUrl: String? = null,
    val duration: Duration? = null,
    val tracks: PlayerTracks = PlayerTracks(),
    val metadata: Map<String, String> = emptyMap(),
)
