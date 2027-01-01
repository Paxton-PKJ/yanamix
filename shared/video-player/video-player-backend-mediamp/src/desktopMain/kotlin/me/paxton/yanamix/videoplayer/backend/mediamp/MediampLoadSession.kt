package me.paxton.yanamix.videoplayer.backend.mediamp

import me.paxton.yanamix.domain.http.HttpHeaderValidationResult
import me.paxton.yanamix.domain.http.validateHttpHeaders
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerMediaDelivery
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
    val delivery: PlayerMediaDelivery? = null,
    val negotiatedTracks: SelectedTrackState = selectedTracks,
) {
    /** 内嵌字幕返回 mpv 序数；外挂字幕返回 null（走 sub-add 路径）。 */
    fun mpvSubtitleId(datasourceId: String): String? {
        if (externalSubtitles.any { it.id == datasourceId }) return null
        return subtitleOrdinals[datasourceId] ?: datasourceId
    }

    fun mpvAudioId(datasourceId: String): String = audioOrdinals[datasourceId] ?: datasourceId

    fun mpvVideoId(datasourceId: String): String = videoOrdinals[datasourceId] ?: datasourceId
}

internal sealed interface DesktopMediampSourceTarget {
    data class Http(val origin: MediampHttpOrigin) : DesktopMediampSourceTarget
    data object LocalFile : DesktopMediampSourceTarget
    data object LavfiSynthetic : DesktopMediampSourceTarget
}

internal fun parseDesktopMediampSourceTarget(rawUri: String): DesktopMediampSourceTarget? {
    if (rawUri.isEmpty() || rawUri != rawUri.trim()) return null
    for (i in rawUri.indices) {
        val ch = rawUri[i]
        if (ch < ' ' || ch == '\u007F') return null
    }
    parseMediampHttpOrigin(rawUri)?.let { origin ->
        return DesktopMediampSourceTarget.Http(origin)
    }
    if (rawUri.startsWith("file:///", ignoreCase = true) && isSafeLocalFileUriPath(rawUri.substring("file:///".length))) {
        return DesktopMediampSourceTarget.LocalFile
    }
    if (rawUri.startsWith("av://lavfi:", ignoreCase = true) && rawUri.length > "av://lavfi:".length) {
        return DesktopMediampSourceTarget.LavfiSynthetic
    }
    return null
}

private fun isSafeLocalFileUriPath(pathAfterTripleSlash: String): Boolean {
    if (pathAfterTripleSlash.isEmpty()) return false
    // Reject UNC/SMB authority bypasses such as file:////host/share or file:///\host\share.
    return pathAfterTripleSlash[0] != '/' && pathAfterTripleSlash[0] != '\\'
}

internal fun isAllowedDesktopExternalSubtitle(
    url: String,
    sourceTarget: DesktopMediampSourceTarget,
): Boolean = when (sourceTarget) {
    is DesktopMediampSourceTarget.Http -> parseMediampHttpOrigin(url) == sourceTarget.origin
    DesktopMediampSourceTarget.LocalFile,
    DesktopMediampSourceTarget.LavfiSynthetic,
    -> isValidDesktopLocalSubtitlePath(url)
}

private fun isValidDesktopLocalSubtitlePath(rawPath: String): Boolean {
    if (rawPath.isEmpty() || rawPath != rawPath.trim()) return false
    for (i in rawPath.indices) {
        val ch = rawPath[i]
        if (ch < ' ' || ch == '\u007F') return false
    }
    if (rawPath.startsWith("file:///", ignoreCase = true)) {
        return isSafeLocalFileUriPath(rawPath.substring("file:///".length))
    }
    if (rawPath.startsWith("//") || rawPath.startsWith("/\\") || rawPath.contains("://")) return false
    val isWindowsDrivePath = rawPath.length >= 3 &&
        (rawPath[0] in 'A'..'Z' || rawPath[0] in 'a'..'z') &&
        rawPath[1] == ':' &&
        (rawPath[2] == '\\' || rawPath[2] == '/')
    val isPosixAbsolutePath = rawPath.startsWith("/")
    return isWindowsDrivePath || isPosixAbsolutePath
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
): MediampLoadSession {
    val sourceTarget = parseDesktopMediampSourceTarget(source.uri)
        ?: throw IllegalArgumentException(
            "Playback source URI must be a valid http/https URL without userinfo, a local file:/// URI, or an av://lavfi: source.",
        )
    val checkedHeaders = validateDesktopMediampHttpHeaders(source.requiredHttpHeaders)
    val mergedTracks = mergeMediampTracks(media, source)
    val validatedSubtitles = mergedTracks.subtitles.filter { subtitle ->
        val rawUrl = subtitle.url
        if (rawUrl == null) {
            true
        } else {
            isAllowedDesktopExternalSubtitle(rawUrl, sourceTarget)
        }
    }
    val validatedHeaders = when (sourceTarget) {
        is DesktopMediampSourceTarget.Http -> checkedHeaders
        DesktopMediampSourceTarget.LocalFile, DesktopMediampSourceTarget.LavfiSynthetic -> emptyMap()
    }
    val validatedTracks = mergedTracks.copy(subtitles = validatedSubtitles)
    val validatedExternalSubtitles = validatedSubtitles.filter { it.isMediampExternalSubtitle() }
    val selectedSubtitleId = source.selectedTracks.subtitleTrackId?.takeIf { selectedId ->
        validatedSubtitles.any { it.id == selectedId }
    }
    val initialSelectedTracks = source.selectedTracks.copy(
        sourceId = source.id,
        subtitleTrackId = selectedSubtitleId,
    )
    return MediampLoadSession(
        mediaId = media.id,
        sourceId = source.id,
        uri = source.uri,
        httpHeaders = validatedHeaders,
        tracks = validatedTracks,
        selectedTracks = initialSelectedTracks,
        externalSubtitles = validatedExternalSubtitles,
        videoOrdinals = validatedTracks.video.map { it.id }.datasourceToMpvOrdinalMap(),
        audioOrdinals = validatedTracks.audio.map { it.id }.datasourceToMpvOrdinalMap(),
        subtitleOrdinals = validatedSubtitles
            .filterNot { it.isMediampExternalSubtitle() }
            .map { it.id }
            .datasourceToMpvOrdinalMap(),
        startPosition = startPosition,
        delivery = source.delivery,
        negotiatedTracks = initialSelectedTracks,
    )
}
