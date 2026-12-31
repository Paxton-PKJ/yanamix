package me.paxton.yanamix.videoplayer.backend.mediamp

import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerSubtitleTrack
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.SelectedTrackState

/**
 * 一次 load / 换源会话的完整描述：uri、请求头、轨道快照、初始选择、外挂字幕与
 * datasource id -> mpv 序数映射（映射仅在设置 aid/vid/sid 的调用点使用，事件/UI 边界
 * 全程保持 datasource id，见 ADR-0023）。
 */
internal data class MediampLoadSession(
    val mediaId: String,
    val sourceId: String,
    val uri: String,
    val httpHeaders: Map<String, String>,
    val tracks: PlayerTracks,
    val selectedTracks: SelectedTrackState,
    val externalSubtitles: List<PlayerSubtitleTrack>,
    val videoOrdinals: Map<String, String>,
    val audioOrdinals: Map<String, String>,
    val subtitleOrdinals: Map<String, String>,
    val startPosition: PlayerPosition?,
) {
    /** 内嵌字幕返回 mpv 序数；外挂字幕返回 null（走 sub-add 路径）。 */
    fun mpvSubtitleId(datasourceId: String): String? {
        if (externalSubtitles.any { it.id == datasourceId }) return null
        return subtitleOrdinals[datasourceId] ?: datasourceId
    }

    fun mpvAudioId(datasourceId: String): String = audioOrdinals[datasourceId] ?: datasourceId

    fun mpvVideoId(datasourceId: String): String = videoOrdinals[datasourceId] ?: datasourceId
}

internal fun buildMediampLoadSession(
    media: PlayerMedia,
    source: PlayerMediaSource,
    startPosition: PlayerPosition?,
): MediampLoadSession {
    val sourceOrigin = parseMediampHttpOrigin(source.uri)
        ?: throw IllegalArgumentException("Playback source URI must be a valid http or https URL without userinfo.")
    val validatedSubtitles = source.tracks.subtitles.filter { subtitle ->
        val rawUrl = subtitle.url
        if (rawUrl == null) {
            true
        } else {
            parseMediampHttpOrigin(rawUrl) == sourceOrigin
        }
    }
    val validatedTracks = source.tracks.copy(subtitles = validatedSubtitles)
    val validatedExternalSubtitles = validatedSubtitles.filter { it.isExternal && it.url != null }
    val selectedSubtitleId = source.selectedTracks.subtitleTrackId?.takeIf { selectedId ->
        validatedSubtitles.any { it.id == selectedId }
    }
    return MediampLoadSession(
        mediaId = media.id,
        sourceId = source.id,
        uri = source.uri,
        httpHeaders = sanitizeMediampHttpHeaders(source.requiredHttpHeaders),
        tracks = validatedTracks,
        selectedTracks = source.selectedTracks.copy(
            sourceId = source.id,
            subtitleTrackId = selectedSubtitleId,
        ),
        externalSubtitles = validatedExternalSubtitles,
        videoOrdinals = validatedTracks.video.map { it.id }.datasourceToMpvOrdinalMap(),
        audioOrdinals = validatedTracks.audio.map { it.id }.datasourceToMpvOrdinalMap(),
        subtitleOrdinals = validatedSubtitles
            .filterNot { it.isExternal }
            .map { it.id }
            .datasourceToMpvOrdinalMap(),
        startPosition = startPosition,
    )
}
