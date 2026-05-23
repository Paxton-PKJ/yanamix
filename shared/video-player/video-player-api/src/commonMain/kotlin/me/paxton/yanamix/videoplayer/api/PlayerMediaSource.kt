package me.paxton.yanamix.videoplayer.api

data class PlayerMediaSource(
    val id: String,
    val uri: String,
    val container: String? = null,
    val mimeType: String? = null,
    val tracks: PlayerTracks = PlayerTracks(),
)
