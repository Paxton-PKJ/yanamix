package me.paxton.yanamix.videoplayer.backend.mpv

import me.paxton.yanamix.videoplayer.api.PlayerAudioTrack
import me.paxton.yanamix.videoplayer.api.PlayerSubtitleTrack
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.PlayerVideoTrack
import me.paxton.yanamix.videoplayer.api.SelectedTrackState

internal enum class MpvObservedTrackType {
    Video,
    Audio,
    Subtitle,
}

internal data class MpvObservedTrack(
    val id: String,
    val type: MpvObservedTrackType,
    val codec: String? = null,
    val language: String? = null,
    val displayName: String? = null,
    val title: String? = null,
    val width: Int? = null,
    val height: Int? = null,
    val bitrate: Long? = null,
    val isDefault: Boolean = false,
    val isForced: Boolean = false,
    val externalUrl: String? = null,
)

internal data class MpvObservedTrackSelection(
    val videoTrackId: String? = null,
    val audioTrackId: String? = null,
    val subtitleTrackId: String? = null,
    val sourceId: String? = null,
)

internal data class MpvMappedTracks(
    val tracks: PlayerTracks,
    val selected: SelectedTrackState,
)

internal class MpvTrackMapper {
    fun emptyTracks(): PlayerTracks = PlayerTracks()

    fun map(
        tracks: List<MpvObservedTrack>,
        selected: MpvObservedTrackSelection = MpvObservedTrackSelection(),
    ): MpvMappedTracks {
        val playerTracks = PlayerTracks(
            video = tracks.filter { it.type == MpvObservedTrackType.Video }.map { track ->
                PlayerVideoTrack(
                    id = track.id,
                    codec = track.codec,
                    language = track.language,
                    width = track.width,
                    height = track.height,
                    bitrate = track.bitrate,
                    displayName = track.displayName,
                )
            },
            audio = tracks.filter { it.type == MpvObservedTrackType.Audio }.map { track ->
                PlayerAudioTrack(
                    id = track.id,
                    codec = track.codec,
                    language = track.language,
                    displayName = track.displayName,
                    isDefault = track.isDefault,
                )
            },
            subtitles = tracks.filter { it.type == MpvObservedTrackType.Subtitle }.map { track ->
                PlayerSubtitleTrack(
                    id = track.id,
                    codec = track.codec,
                    language = track.language,
                    displayName = track.displayName,
                    url = track.externalUrl,
                    isForced = track.isForced,
                    isExternal = track.externalUrl != null,
                    title = track.title,
                    isDefault = track.isDefault,
                )
            },
        )
        return MpvMappedTracks(
            tracks = playerTracks,
            selected = SelectedTrackState(
                videoTrackId = selected.videoTrackId,
                audioTrackId = selected.audioTrackId,
                subtitleTrackId = selected.subtitleTrackId,
                sourceId = selected.sourceId,
            ),
        )
    }
}
