package me.paxton.yanamix.videoplayer.backend.mpv

import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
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
        val tracks = source.tracks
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
