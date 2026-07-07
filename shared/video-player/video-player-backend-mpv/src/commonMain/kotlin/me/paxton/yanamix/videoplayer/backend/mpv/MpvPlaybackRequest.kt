package me.paxton.yanamix.videoplayer.backend.mpv

import me.paxton.yanamix.videoplayer.api.PlayerMediaDelivery
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.SelectedTrackState

internal data class MpvLoadRequest(
    val mediaId: String,
    val sourceId: String,
    val uri: String,
    val delivery: PlayerMediaDelivery?,
    val container: String?,
    val mimeType: String?,
    val httpHeaders: Map<String, String>,
    val externalSubtitles: List<MpvExternalSubtitle>,
    val tracks: PlayerTracks,
    val selectedTracks: SelectedTrackState,
    // datasource id -> mpv ordinal, per track type. mpv numbers vid/aid/sid in independent 1-based
    // namespaces; these maps are applied ONLY at the libmpv aid/vid/sid call site so datasource ids
    // stay canonical at every event/UI boundary (see ADR-0023). Empty when the source ids are not all
    // numeric — then the datasource id is passed through unchanged. The subtitle map covers embedded
    // tracks only; external subtitles are added with `sub-add` and never carry an ordinal.
    val videoDatasourceToMpvId: Map<String, String> = emptyMap(),
    val audioDatasourceToMpvId: Map<String, String> = emptyMap(),
    val subtitleDatasourceToMpvId: Map<String, String> = emptyMap(),
    // Resume position folded into mpv's `start` option so decoding begins here, with no post-load seek
    // (which would present frame 0 then jump — a visible flash). Set for both the first load and an
    // in-place episode switch, so neither path relies on a queued pendingSeek. Null means start from 0.
    val startPosition: PlayerPosition? = null,
)

internal data class MpvExternalSubtitle(
    val trackId: String,
    val url: String,
    val language: String?,
    val displayName: String?,
    val isForced: Boolean,
    val isExternal: Boolean,
    val httpHeaders: Map<String, String>,
)

internal data class MpvSeekRequest(
    val position: PlayerPosition,
    val sourceId: String?,
    val delivery: PlayerMediaDelivery?,
)

internal data class MpvTrackSelection(
    val trackId: String,
)

internal data class MpvSubtitleSelection(
    val trackId: String?,
    val externalSubtitle: MpvExternalSubtitle?,
)

internal data class MpvSourceSelection(
    val request: MpvLoadRequest,
)
