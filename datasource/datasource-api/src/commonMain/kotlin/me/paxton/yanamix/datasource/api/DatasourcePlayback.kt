package me.paxton.yanamix.datasource.api

import kotlin.time.Duration
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.ServerId

data class DatasourcePlayback(
    val serverId: ServerId,
    val mediaId: MediaId,
    val sources: List<DatasourcePlaybackSource>,
    val duration: Duration? = null,
    val playSessionId: String? = null,
)

data class DatasourcePlaybackSource(
    val id: String,
    val uri: String,
    val delivery: PlaybackDelivery,
    val container: String? = null,
    val videoTracks: List<DatasourceVideoTrack> = emptyList(),
    val audioTracks: List<DatasourceAudioTrack> = emptyList(),
    val subtitleTracks: List<DatasourceSubtitleTrack> = emptyList(),
    val mediaSourceId: String? = null,
    val requiredHttpHeaders: Map<String, String> = emptyMap(),
)

enum class PlaybackDelivery {
    Direct,
    Transcoded,
}

sealed interface DatasourceMediaStream {
    val id: String
    val codec: String?
    val language: String?
}

data class DatasourceVideoTrack(
    override val id: String,
    override val codec: String? = null,
    override val language: String? = null,
    val width: Int? = null,
    val height: Int? = null,
    val bitRate: Int? = null,
    val videoRange: String? = null,
    val title: String? = null,
    val displayName: String? = null,
) : DatasourceMediaStream

data class DatasourceAudioTrack(
    override val id: String,
    override val codec: String? = null,
    override val language: String? = null,
    val displayName: String? = null,
    val isDefault: Boolean = false,
) : DatasourceMediaStream

data class DatasourceSubtitleTrack(
    override val id: String,
    override val codec: String? = null,
    override val language: String? = null,
    val displayName: String? = null,
    val url: String? = null,
    val external: Boolean = false,
    val title: String? = null,
    val isDefault: Boolean = false,
) : DatasourceMediaStream
