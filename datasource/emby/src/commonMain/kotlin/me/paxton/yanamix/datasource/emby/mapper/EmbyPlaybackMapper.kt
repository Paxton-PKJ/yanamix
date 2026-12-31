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
import me.paxton.yanamix.datasource.emby.http.scopeEmbySensitiveHeaders
import me.paxton.yanamix.domain.http.HttpHeaderValidationResult
import me.paxton.yanamix.domain.http.validateHttpHeaders
import me.paxton.yanamix.domain.id.MediaRef

internal fun EmbyPlaybackInfoResponseDto.toDatasourcePlayback(
    ref: MediaRef,
    resolveUrl: (String) -> String?,
    originUrl: String? = null,
): DatasourceResult<DatasourcePlayback> {
    errorCode?.takeIf { it.isNotBlank() }?.let { code ->
        return DatasourceResult.Failure(DatasourceError.ResponseFailure("Emby PlaybackInfo returned error code: $code"))
    }
    val sources = mutableListOf<DatasourcePlaybackSource>()
    for (source in mediaSources) {
        when (val mapped = source.toDatasourceSources(resolveUrl, originUrl)) {
            is DatasourceResult.Failure -> return mapped
            is DatasourceResult.Success -> sources += mapped.value
        }
    }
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
            originUrl = originUrl,
        ),
    )
}

private fun EmbyMediaSourceInfoDto.toDatasourceSources(
    resolveUrl: (String) -> String?,
    originUrl: String?,
): DatasourceResult<List<DatasourcePlaybackSource>> {
    val mediaSourceId = id?.takeIf { it.isNotBlank() } ?: return DatasourceResult.Success(emptyList())
    val validatedHeaders = when (val validation = validateHttpHeaders(requiredHttpHeaders)) {
        is HttpHeaderValidationResult.Valid -> validation.headers
        is HttpHeaderValidationResult.Invalid -> {
            return DatasourceResult.Failure(
                DatasourceError.ResponseFailure(
                    "Emby PlaybackInfo media source $mediaSourceId contains invalid required HTTP headers: ${validation.failure.safeReason}",
                ),
            )
        }
    }
    val directSource = directStreamUrl?.takeIf { it.isNotBlank() }?.let(resolveUrl)?.let { resolvedUri ->
        toDatasourceSource(
            id = "$mediaSourceId:direct",
            mediaSourceId = mediaSourceId,
            uri = resolvedUri,
            delivery = PlaybackDelivery.Direct,
            resolveUrl = resolveUrl,
            originUrl = originUrl,
            validatedHeaders = validatedHeaders,
        )
    }
    val transcodedSource = transcodingUrl?.takeIf { it.isNotBlank() }?.let(resolveUrl)?.let { resolvedUri ->
        toDatasourceSource(
            id = "$mediaSourceId:transcoded",
            mediaSourceId = mediaSourceId,
            uri = resolvedUri,
            delivery = PlaybackDelivery.Transcoded,
            resolveUrl = resolveUrl,
            originUrl = originUrl,
            validatedHeaders = validatedHeaders,
        )
    }
    val httpPathSource = path?.takeIf { it.isHttpLikeUrl() }?.let(resolveUrl)?.let { resolvedUri ->
        toDatasourceSource(
            id = "$mediaSourceId:direct",
            mediaSourceId = mediaSourceId,
            uri = resolvedUri,
            delivery = PlaybackDelivery.Direct,
            resolveUrl = resolveUrl,
            originUrl = originUrl,
            validatedHeaders = validatedHeaders,
        )
    }
    return DatasourceResult.Success(listOfNotNull(directSource, transcodedSource).ifEmpty { listOfNotNull(httpPathSource) })
}

private fun EmbyMediaSourceInfoDto.toDatasourceSource(
    id: String,
    mediaSourceId: String,
    uri: String,
    delivery: PlaybackDelivery,
    resolveUrl: (String) -> String?,
    originUrl: String?,
    validatedHeaders: Map<String, String>,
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
    requiredHttpHeaders = scopeEmbySensitiveHeaders(
        headers = validatedHeaders,
        targetUrl = uri,
        allowedOriginUrl = originUrl,
    ),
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

private fun EmbyMediaStreamDto.toSubtitleTrack(resolveUrl: (String) -> String?): DatasourceSubtitleTrack? {
    if (type != "Subtitle") return null
    val streamId = index?.toString() ?: return null
    val rawDeliveryUrl = deliveryUrl?.takeIf { it.isNotBlank() }
    val subtitleUrl = if (rawDeliveryUrl != null) {
        resolveUrl(rawDeliveryUrl) ?: return null
    } else {
        null
    }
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
