package me.paxton.yanamix.domain.playback

data class UserTrackSelection(
    val videoTrackId: String? = null,
    val audioTrackId: String? = null,
    val subtitleTrackId: String? = null,
    val preferredSourceId: String? = null,
)
