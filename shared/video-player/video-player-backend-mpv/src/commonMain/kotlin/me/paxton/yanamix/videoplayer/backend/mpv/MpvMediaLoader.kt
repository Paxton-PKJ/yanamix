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
        val tracks = source.tracks.toMpvSelectableTracks()
        return MpvLoadRequest(
            mediaId = media.id,
            sourceId = source.id,
            uri = source.uri,
            delivery = source.delivery,
            container = source.container,
            mimeType = source.mimeType,
            httpHeaders = source.requiredHttpHeaders,
            externalSubtitles = tracks.subtitles.mapNotNull { subtitle ->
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
            tracks = tracks,
            selectedTracks = SelectedTrackState(sourceId = source.id),
        )
    }
}

private fun PlayerTracks.toMpvSelectableTracks(): PlayerTracks {
    val videoIds = video.map { it.id }.toMpvOrdinalIdMap()
    val audioIds = audio.map { it.id }.toMpvOrdinalIdMap()
    val embeddedSubtitles = subtitles.filterNot { it.isExternal }
    val subtitleIds = embeddedSubtitles.map { it.id }.toMpvOrdinalIdMap()

    return PlayerTracks(
        video = video.map { it.withMpvId(videoIds) },
        audio = audio.map { it.withMpvId(audioIds) },
        subtitles = subtitles.map { subtitle ->
            if (subtitle.isExternal) {
                subtitle.withMpvExternalId()
            } else {
                subtitle.withMpvId(subtitleIds)
            }
        },
    )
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
