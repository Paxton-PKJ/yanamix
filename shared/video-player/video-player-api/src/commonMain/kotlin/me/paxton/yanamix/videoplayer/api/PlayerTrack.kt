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
    val profile: String? = null,
    val level: Double? = null,
    val bitDepth: Int? = null,
    val aspectRatio: String? = null,
    val pixelFormat: String? = null,
    val colorSpace: String? = null,
    val colorTransfer: String? = null,
    val colorPrimaries: String? = null,
    val videoRangeType: String? = null,
    val frameRate: Double? = null,
    val isAvc: Boolean = false,
    val isInterlaced: Boolean = false,
    val refFrames: Int? = null,
    val title: String? = null,
    val displayName: String? = null,
)

data class PlayerAudioTrack(
    val id: String,
    val codec: String? = null,
    val language: String? = null,
    val displayName: String? = null,
    val channels: Int? = null,
    val channelLayout: String? = null,
    val sampleRate: Int? = null,
    val bitrate: Long? = null,
    val profile: String? = null,
    val level: Double? = null,
    val bitDepth: Int? = null,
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
