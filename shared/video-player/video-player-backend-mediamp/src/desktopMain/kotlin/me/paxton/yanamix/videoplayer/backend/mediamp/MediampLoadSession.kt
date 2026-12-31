package me.paxton.yanamix.videoplayer.backend.mediamp

import me.paxton.yanamix.domain.http.HttpHeaderValidationResult
import me.paxton.yanamix.domain.http.validateHttpHeaders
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

internal fun validateDesktopMediampHttpHeaders(headers: Map<String, String>): Map<String, String> =
    when (val validation = validateHttpHeaders(headers, rejectCommasExceptUserAgentAndReferer = true)) {
        is HttpHeaderValidationResult.Valid -> validation.headers
        is HttpHeaderValidationResult.Invalid -> throw IllegalArgumentException(validation.failure.safeReason)
    }

internal fun buildMediampLoadSession(
    media: PlayerMedia,
    source: PlayerMediaSource,
    startPosition: PlayerPosition?,
): MediampLoadSession = MediampLoadSession(
    mediaId = media.id,
    sourceId = source.id,
    uri = source.uri,
    httpHeaders = validateDesktopMediampHttpHeaders(source.requiredHttpHeaders),
    tracks = source.tracks,
    selectedTracks = source.selectedTracks.copy(sourceId = source.id),
    externalSubtitles = source.tracks.subtitles.filter { it.isExternal && it.url != null },
    videoOrdinals = source.tracks.video.map { it.id }.datasourceToMpvOrdinalMap(),
    audioOrdinals = source.tracks.audio.map { it.id }.datasourceToMpvOrdinalMap(),
    subtitleOrdinals = source.tracks.subtitles
        .filterNot { it.isExternal }
        .map { it.id }
        .datasourceToMpvOrdinalMap(),
    startPosition = startPosition,
)
