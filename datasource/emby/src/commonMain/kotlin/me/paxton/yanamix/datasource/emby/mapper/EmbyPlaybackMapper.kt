package me.paxton.yanamix.datasource.emby.mapper

import me.paxton.yanamix.datasource.api.DatasourceAudioTrack
import me.paxton.yanamix.datasource.api.DatasourceError
import me.paxton.yanamix.datasource.api.DatasourcePlayback
import me.paxton.yanamix.datasource.api.DatasourcePlaybackSource
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.api.DatasourceSubtitleTrack
import me.paxton.yanamix.datasource.api.DatasourceVideoTrack
import me.paxton.yanamix.datasource.api.PlaybackDelivery
import me.paxton.yanamix.datasource.emby.dto.EmbyMediaSourceInfoDto
import me.paxton.yanamix.datasource.emby.dto.EmbyMediaStreamDto
import me.paxton.yanamix.datasource.emby.dto.EmbyPlaybackInfoResponseDto
import me.paxton.yanamix.domain.id.MediaRef

internal fun EmbyPlaybackInfoResponseDto.toDatasourcePlayback(
    ref: MediaRef,
    resolveUrl: (String) -> String,
): DatasourceResult<DatasourcePlayback> {
    errorCode?.takeIf { it.isNotBlank() }?.let { code ->
        return DatasourceResult.Failure(DatasourceError.ResponseFailure("Emby PlaybackInfo returned error code: $code"))
    }
    val sources = mediaSources.flatMap { source -> source.toDatasourceSources(resolveUrl) }
    if (sources.isEmpty()) {
        return DatasourceResult.Failure(DatasourceError.ResponseFailure("Emby PlaybackInfo response does not contain a playable stream URL."))
    }
    return DatasourceResult.Success(
        DatasourcePlayback(
            serverId = ref.serverId,
            mediaId = ref.mediaId,
            sources = sources,
            duration = mediaSources.firstNotNullOfOrNull { it.runTimeTicks.toDuration() },
            playSessionId = playSessionId?.takeIf { it.isNotBlank() },
        ),
    )
}

private fun EmbyMediaSourceInfoDto.toDatasourceSources(resolveUrl: (String) -> String): List<DatasourcePlaybackSource> {
    val mediaSourceId = id?.takeIf { it.isNotBlank() } ?: return emptyList()
    val directSource = directStreamUrl?.takeIf { it.isNotBlank() }?.let { url ->
        toDatasourceSource(
            id = "$mediaSourceId:direct",
            mediaSourceId = mediaSourceId,
            uri = resolveUrl(url),
            delivery = PlaybackDelivery.Direct,
            resolveUrl = resolveUrl,
        )
    }
    val transcodedSource = transcodingUrl?.takeIf { it.isNotBlank() }?.let { url ->
        toDatasourceSource(
            id = "$mediaSourceId:transcoded",
            mediaSourceId = mediaSourceId,
            uri = resolveUrl(url),
            delivery = PlaybackDelivery.Transcoded,
            resolveUrl = resolveUrl,
        )
    }
    val httpPathSource = path?.takeIf { it.isHttpLikeUrl() }?.let { url ->
        toDatasourceSource(
            id = "$mediaSourceId:direct",
            mediaSourceId = mediaSourceId,
            uri = resolveUrl(url),
            delivery = PlaybackDelivery.Direct,
            resolveUrl = resolveUrl,
        )
    }
    return listOfNotNull(directSource, transcodedSource).ifEmpty { listOfNotNull(httpPathSource) }
}

private fun EmbyMediaSourceInfoDto.toDatasourceSource(
    id: String,
    mediaSourceId: String,
    uri: String,
    delivery: PlaybackDelivery,
    resolveUrl: (String) -> String,
): DatasourcePlaybackSource = DatasourcePlaybackSource(
    id = id,
    mediaSourceId = mediaSourceId,
    uri = uri,
    delivery = delivery,
    container = container,
    path = path?.takeIf { it.isNotBlank() },
    sizeBytes = size,
    videoTracks = mediaStreams.mapNotNull { it.toVideoTrack() },
    audioTracks = mediaStreams.mapNotNull { it.toAudioTrack() },
    subtitleTracks = mediaStreams.mapNotNull { it.toSubtitleTrack(resolveUrl) },
    requiredHttpHeaders = requiredHttpHeaders,
)

private fun EmbyMediaStreamDto.toVideoTrack(): DatasourceVideoTrack? {
    if (type != "Video") return null
    val streamId = index?.toString() ?: return null
    return DatasourceVideoTrack(
        id = streamId,
        codec = codec,
        language = language,
        width = width,
        height = height,
        displayName = displayTitle,
        title = title,
        bitRate = bitRate,
        videoRange = videoRange,
        profile = profile,
        level = level,
        bitDepth = bitDepth,
        aspectRatio = aspectRatio,
        pixelFormat = pixelFormat,
        colorSpace = colorSpace,
        colorTransfer = colorTransfer,
        colorPrimaries = colorPrimaries,
        videoRangeType = videoRangeType,
        // 真实帧率优先，缺失才回退平均帧率；两者皆空则保持 null（不伪造数值）。
        frameRate = realFrameRate ?: averageFrameRate,
        isAvc = isAvc == true,
        isInterlaced = isInterlaced == true,
        refFrames = refFrames,
    )
}

private fun EmbyMediaStreamDto.toAudioTrack(): DatasourceAudioTrack? {
    if (type != "Audio") return null
    val streamId = index?.toString() ?: return null
    return DatasourceAudioTrack(
        id = streamId,
        codec = codec,
        language = language,
        displayName = displayTitle,
        channels = channels,
        channelLayout = channelLayout,
        sampleRate = sampleRate,
        bitRate = bitRate,
        profile = profile,
        level = level,
        bitDepth = bitDepth,
        isDefault = isDefault == true,
    )
}

private fun EmbyMediaStreamDto.toSubtitleTrack(resolveUrl: (String) -> String): DatasourceSubtitleTrack? {
    if (type != "Subtitle") return null
    val streamId = index?.toString() ?: return null
    val subtitleUrl = deliveryUrl?.takeIf { it.isNotBlank() }?.let(resolveUrl)
    return DatasourceSubtitleTrack(
        id = streamId,
        codec = codec,
        language = language,
        displayName = displayTitle,
        url = subtitleUrl,
        external = isExternal == true || subtitleUrl != null,
        title = title.takeIfNotBlank(),
        isDefault = isDefault == true,
    )
}

private fun String.isHttpLikeUrl(): Boolean =
    startsWith("http://") || startsWith("https://") || startsWith("/")

private fun String?.takeIfNotBlank(): String? = this?.takeIf { it.isNotBlank() }
