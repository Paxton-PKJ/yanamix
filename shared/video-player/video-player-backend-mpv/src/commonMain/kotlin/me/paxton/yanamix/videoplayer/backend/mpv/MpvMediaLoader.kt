package me.paxton.yanamix.videoplayer.backend.mpv

import me.paxton.yanamix.videoplayer.api.PlayerAudioTrack
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerSubtitleTrack
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.PlayerVideoTrack
import me.paxton.yanamix.videoplayer.api.SelectedTrackState

internal class MpvMediaLoader(
    private val commands: MpvCommandAdapter,
) {
    suspend fun load(media: PlayerMedia): MpvEngineResult<MpvLoadRequest> = when (val request = buildLoadRequest(media)) {
        is MpvEngineResult.Success -> when (val result = commands.load(request.value)) {
            is MpvEngineResult.Success -> MpvEngineResult.Success(request.value)
            is MpvEngineResult.Failure -> result
        }
        is MpvEngineResult.Failure -> request
    }

    fun buildLoadRequest(media: PlayerMedia): MpvEngineResult<MpvLoadRequest> {
        val source = media.sources.firstOrNull()
            ?: return MpvEngineResult.Failure(
                MpvEngineFailure(
                    operation = MpvEngineOperation.Load,
                    message = "Media ${media.id} has no playable sources.",
                ),
            )
        return MpvEngineResult.Success(buildLoadRequest(media, source))
    }

    fun buildLoadRequest(
        media: PlayerMedia,
        sourceId: String,
    ): MpvEngineResult<MpvLoadRequest> {
        val source = media.sources.firstOrNull { it.id == sourceId }
            ?: return MpvEngineResult.Failure(
                MpvEngineFailure(
                    operation = MpvEngineOperation.SelectSource,
                    message = "Media ${media.id} does not contain source $sourceId.",
                ),
            )
        return MpvEngineResult.Success(buildLoadRequest(media, source))
    }

    private fun buildLoadRequest(
        media: PlayerMedia,
        source: PlayerMediaSource,
    ): MpvLoadRequest {
        val selectableTracks = source.tracks.toMpvSelectableTracks()
        return MpvLoadRequest(
            mediaId = media.id,
            sourceId = source.id,
            uri = source.uri,
            delivery = source.delivery,
            container = source.container,
            mimeType = source.mimeType,
            httpHeaders = source.requiredHttpHeaders,
            externalSubtitles = selectableTracks.tracks.subtitles.mapNotNull { subtitle ->
                val url = subtitle.url ?: return@mapNotNull null
                if (!subtitle.isExternal) return@mapNotNull null
                MpvExternalSubtitle(
                    trackId = subtitle.id,
                    url = url,
                    language = subtitle.language,
                    displayName = subtitle.displayName,
                    isForced = subtitle.isForced,
                    isExternal = subtitle.isExternal,
                    httpHeaders = source.requiredHttpHeaders,
                )
            },
            tracks = selectableTracks.tracks,
            selectedTracks = selectableTracks.selectedTracks(source.selectedTracks, source.id),
            videoOrdinalToOriginalId = selectableTracks.videoIds.reverse(),
            audioOrdinalToOriginalId = selectableTracks.audioIds.reverse(),
            subtitleOrdinalToOriginalId = selectableTracks.subtitleReverseIds(),
        )
    }
}

private fun Map<String, String>.reverse(): Map<String, String> =
    entries.associate { (originalId, mpvOrdinal) -> mpvOrdinal to originalId }

internal data class MpvReverseMappedSelection(
    val selected: SelectedTrackState,
    val containsUnmappedTracks: Boolean,
)

/**
 * Reverse-maps an mpv-ordinal [SelectedTrackState] back to datasource ids using the per-type
 * maps captured at load time, so [me.paxton.yanamix.videoplayer.api.PlayerEvent.TracksChanged]
 * leaves the backend boundary carrying datasource ids (see ADR-0023). A non-null selected id
 * with no reverse entry while remapping was active means mpv reported a track Yanamix did not
 * supply; those keep the mpv ordinal and set [MpvReverseMappedSelection.containsUnmappedTracks].
 */
internal fun SelectedTrackState.toDatasourceSelection(request: MpvLoadRequest): MpvReverseMappedSelection {
    val video = reverseTrackId(videoTrackId, request.videoOrdinalToOriginalId)
    val audio = reverseTrackId(audioTrackId, request.audioOrdinalToOriginalId)
    val subtitle = reverseTrackId(subtitleTrackId, request.subtitleOrdinalToOriginalId)
    return MpvReverseMappedSelection(
        selected = SelectedTrackState(
            videoTrackId = video.id,
            audioTrackId = audio.id,
            subtitleTrackId = subtitle.id,
            sourceId = sourceId,
        ),
        containsUnmappedTracks = video.unmapped || audio.unmapped || subtitle.unmapped,
    )
}

private data class ReversedTrackId(val id: String?, val unmapped: Boolean)

private fun reverseTrackId(id: String?, reverseMap: Map<String, String>): ReversedTrackId {
    if (id == null) return ReversedTrackId(null, unmapped = false)
    reverseMap[id]?.let { return ReversedTrackId(it, unmapped = false) }
    // No reverse entry. If remapping was active for this track type (map non-empty), mpv reported
    // an id Yanamix did not map → unmapped. Otherwise ids were never remapped (already datasource ids).
    return ReversedTrackId(id, unmapped = reverseMap.isNotEmpty())
}

private data class MpvSelectableTracks(
    val tracks: PlayerTracks,
    val videoIds: Map<String, String>,
    val audioIds: Map<String, String>,
    val subtitleIds: Map<String, String>,
)

private fun PlayerTracks.toMpvSelectableTracks(): MpvSelectableTracks {
    val videoIds = video.map { it.id }.toMpvOrdinalIdMap()
    val audioIds = audio.map { it.id }.toMpvOrdinalIdMap()
    val embeddedSubtitles = subtitles.filterNot { it.isExternal }
    val subtitleIds = embeddedSubtitles.map { it.id }.toMpvOrdinalIdMap()

    return MpvSelectableTracks(
        tracks = PlayerTracks(
            video = video.map { it.withMpvId(videoIds) },
            audio = audio.map { it.withMpvId(audioIds) },
            subtitles = subtitles.map { subtitle ->
                if (subtitle.isExternal) {
                    subtitle.withMpvExternalId()
                } else {
                    subtitle.withMpvId(subtitleIds)
                }
            },
        ),
        videoIds = videoIds,
        audioIds = audioIds,
        subtitleIds = subtitleIds,
    )
}

private fun MpvSelectableTracks.selectedTracks(
    selected: SelectedTrackState,
    sourceId: String,
): SelectedTrackState = SelectedTrackState(
    videoTrackId = selected.videoTrackId?.let { videoIds[it] ?: it },
    audioTrackId = selected.audioTrackId?.let { audioIds[it] ?: it },
    subtitleTrackId = selected.subtitleTrackId?.let { originalId ->
        subtitleIds[originalId]
            ?: tracks.subtitles.firstOrNull { it.id == "external:$originalId" }?.id
            ?: originalId
    },
    sourceId = sourceId,
)

// mpv subtitle id (ordinal or "external:<datasource id>") -> datasource id.
// Embedded tracks reverse the ordinal map; external tracks strip the "external:" prefix.
private fun MpvSelectableTracks.subtitleReverseIds(): Map<String, String> = buildMap {
    subtitleIds.forEach { (originalId, mpvOrdinal) -> put(mpvOrdinal, originalId) }
    tracks.subtitles.forEach { subtitle ->
        if (subtitle.isExternal && subtitle.id.startsWith("external:")) {
            put(subtitle.id, subtitle.id.removePrefix("external:"))
        }
    }
}

private fun List<String>.toMpvOrdinalIdMap(): Map<String, String> {
    val numericIds = mapNotNull { id -> id.toIntOrNull()?.let { id to it } }
    if (numericIds.size != size) return emptyMap()
    return numericIds
        .sortedBy { it.second }
        .mapIndexed { index, (id, _) -> id to (index + 1).toString() }
        .toMap()
}

private fun PlayerVideoTrack.withMpvId(idMap: Map<String, String>): PlayerVideoTrack =
    idMap[id]?.let { copy(id = it) } ?: this

private fun PlayerAudioTrack.withMpvId(idMap: Map<String, String>): PlayerAudioTrack =
    idMap[id]?.let { copy(id = it) } ?: this

private fun PlayerSubtitleTrack.withMpvId(idMap: Map<String, String>): PlayerSubtitleTrack =
    idMap[id]?.let { copy(id = it) } ?: this

private fun PlayerSubtitleTrack.withMpvExternalId(): PlayerSubtitleTrack =
    if (id.toIntOrNull() == null) this else copy(id = "external:$id")
