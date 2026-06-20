package me.paxton.yanamix.videoplayer.api

data class PlayerTracks(
    val video: List<PlayerVideoTrack> = emptyList(),
    val audio: List<PlayerAudioTrack> = emptyList(),
    val subtitles: List<PlayerSubtitleTrack> = emptyList(),
)

data class PlayerVideoTrack(
    val id: String,
    val codec: String? = null,
    val language: String? = null,
    val width: Int? = null,
    val height: Int? = null,
    val bitrate: Long? = null,
    val videoRange: String? = null,
    val title: String? = null,
    val displayName: String? = null,
)

data class PlayerAudioTrack(
    val id: String,
    val codec: String? = null,
    val language: String? = null,
    val displayName: String? = null,
    val isDefault: Boolean = false,
)

data class PlayerSubtitleTrack(
    val id: String,
    val codec: String? = null,
    val language: String? = null,
    val displayName: String? = null,
    val url: String? = null,
    val isForced: Boolean = false,
    val isExternal: Boolean = false,
    val title: String? = null,
    val isDefault: Boolean = false,
)

data class SelectedTrackState(
    val videoTrackId: String? = null,
    val audioTrackId: String? = null,
    val subtitleTrackId: String? = null,
    val sourceId: String? = null,
)
