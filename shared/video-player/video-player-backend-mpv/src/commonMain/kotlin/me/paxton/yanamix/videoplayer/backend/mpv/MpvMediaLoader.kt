package me.paxton.yanamix.videoplayer.backend.mpv

import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerPosition

internal class MpvMediaLoader(
    private val commands: MpvCommandAdapter,
) {
    suspend fun load(
        media: PlayerMedia,
        startPosition: PlayerPosition? = null,
    ): MpvEngineResult<MpvLoadRequest> = when (val request = buildLoadRequest(media, startPosition = startPosition)) {
        is MpvEngineResult.Success -> when (val result = commands.load(request.value)) {
            is MpvEngineResult.Success -> MpvEngineResult.Success(request.value)
            is MpvEngineResult.Failure -> result
        }
        is MpvEngineResult.Failure -> request
    }

    fun buildLoadRequest(
        media: PlayerMedia,
        startPosition: PlayerPosition? = null,
    ): MpvEngineResult<MpvLoadRequest> {
        val source = media.sources.firstOrNull()
            ?: return MpvEngineResult.Failure(
                MpvEngineFailure(
                    operation = MpvEngineOperation.Load,
                    message = "Media ${media.id} has no playable sources.",
                ),
            )
        return MpvEngineResult.Success(buildLoadRequest(media, source, startPosition))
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
        return MpvEngineResult.Success(buildLoadRequest(media, source, startPosition = null))
    }

    private fun buildLoadRequest(
        media: PlayerMedia,
        source: PlayerMediaSource,
        startPosition: PlayerPosition?,
    ): MpvLoadRequest {
        // datasource id -> mpv 1-based ordinal, derived per track type. mpv assigns ordinals in the
        // order tracks appear in the container; Emby stream ids are numeric stream indexes, so sorting
        // by that index reproduces mpv's numbering. Embedded subtitles share the namespace; external
        // ones are added with sub-add and never get an ordinal. Empty when ids are not all numeric —
        // the datasource id is then passed straight to mpv.
        val videoIds = source.tracks.video.map { it.id }.datasourceToMpvOrdinalMap()
        val audioIds = source.tracks.audio.map { it.id }.datasourceToMpvOrdinalMap()
        val embeddedSubtitleIds = source.tracks.subtitles
            .filterNot { it.isExternal }
            .map { it.id }
            .datasourceToMpvOrdinalMap()

        return MpvLoadRequest(
            mediaId = media.id,
            sourceId = source.id,
            uri = source.uri,
            delivery = source.delivery,
            container = source.container,
            mimeType = source.mimeType,
            httpHeaders = source.requiredHttpHeaders,
            externalSubtitles = source.tracks.subtitles.mapNotNull { subtitle ->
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
            // Tracks and selection keep datasource ids; the UI and every PlayerEvent compare against
            // these. Ordinal translation happens only when the engine sets aid/vid/sid.
            tracks = source.tracks,
            selectedTracks = source.selectedTracks.copy(sourceId = source.id),
            videoDatasourceToMpvId = videoIds,
            audioDatasourceToMpvId = audioIds,
            subtitleDatasourceToMpvId = embeddedSubtitleIds,
            startPosition = startPosition,
        )
    }
}

/**
 * The mpv property value to pass for a datasource subtitle id: its embedded ordinal, or for an
 * external subtitle there is no ordinal (it is delivered via `sub-add`). Returns null only when the
 * id belongs to an external subtitle, signalling the caller to take the sub-add path.
 */
internal fun MpvLoadRequest.mpvSubtitleId(datasourceId: String): String? {
    if (externalSubtitles.any { it.trackId == datasourceId }) return null
    return subtitleDatasourceToMpvId[datasourceId] ?: datasourceId
}

internal fun MpvLoadRequest.mpvAudioId(datasourceId: String): String =
    audioDatasourceToMpvId[datasourceId] ?: datasourceId

internal fun MpvLoadRequest.mpvVideoId(datasourceId: String): String =
    videoDatasourceToMpvId[datasourceId] ?: datasourceId

private fun List<String>.datasourceToMpvOrdinalMap(): Map<String, String> {
    val numericIds = mapNotNull { id -> id.toIntOrNull()?.let { id to it } }
    if (numericIds.size != size) return emptyMap()
    return numericIds
        .sortedBy { it.second }
        .mapIndexed { index, (id, _) -> id to (index + 1).toString() }
        .toMap()
}
