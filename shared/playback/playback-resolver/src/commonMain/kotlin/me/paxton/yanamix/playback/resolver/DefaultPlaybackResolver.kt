package me.paxton.yanamix.playback.resolver

import me.paxton.yanamix.datasource.api.DatasourceAudioTrack
import me.paxton.yanamix.datasource.api.DatasourcePlayback
import me.paxton.yanamix.datasource.api.DatasourcePlaybackSource
import me.paxton.yanamix.datasource.api.DatasourceSubtitleTrack
import me.paxton.yanamix.datasource.api.DatasourceVideoTrack
import me.paxton.yanamix.datasource.api.PlaybackDelivery
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.error.PlaybackError
import me.paxton.yanamix.domain.http.HttpHeaderValidationResult
import me.paxton.yanamix.domain.http.validateHttpHeaders
import me.paxton.yanamix.domain.playback.UserTrackSelection
import me.paxton.yanamix.videoplayer.api.PlayerAudioTrack
import me.paxton.yanamix.videoplayer.api.PlayerCapabilities
import me.paxton.yanamix.videoplayer.api.PlayerMediaDelivery
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerSubtitleTrack
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.PlayerVideoTrack
import me.paxton.yanamix.videoplayer.api.SelectedTrackState

class DefaultPlaybackResolver : PlaybackResolver {
    override fun resolve(
        playback: DatasourcePlayback,
        preference: PlaybackPreference,
        capabilities: PlayerCapabilities,
        userSelection: UserTrackSelection?,
    ): DomainResult<PlayerMedia> {
        if (playback.sources.isEmpty()) {
            return DomainResult.Failure(
                PlaybackError.ResolverFailure("Playback source list is empty for media ${playback.mediaId.value}.")
            )
        }

        val expectedOrigin = playback.originUrl?.let { rawOrigin ->
            parsePlaybackHttpOrigin(rawOrigin) ?: return DomainResult.Failure(
                PlaybackError.ResolverFailure("Playback origin URL is invalid for media ${playback.mediaId.value}.")
            )
        }

        val mappedSources = mutableListOf<PlayerMediaSource>()
        for (source in playback.sources) {
            val validatedHeaders = when (val validation = validateHttpHeaders(source.requiredHttpHeaders)) {
                is HttpHeaderValidationResult.Valid -> validation.headers
                is HttpHeaderValidationResult.Invalid -> {
                    return DomainResult.Failure(
                        PlaybackError.ResolverFailure(
                            "Playback source ${source.id} for media ${playback.mediaId.value} has invalid HTTP headers: ${validation.failure.safeReason}"
                        )
                    )
                }
            }
            source.toPlayerSourceOrNull(preference, capabilities, userSelection, expectedOrigin, validatedHeaders)
                ?.let { mappedSources += it }
        }
        val sources = mappedSources.orderByPreference(preference, capabilities)
        if (sources.isEmpty()) {
            return DomainResult.Failure(
                PlaybackError.ResolverFailure("No valid playback sources remain for media ${playback.mediaId.value}.")
            )
        }
        val mediaTracks = sources.first().tracks

        return DomainResult.Success(
            PlayerMedia(
                id = playback.mediaId.value,
                duration = playback.duration,
                sources = sources,
                tracks = mediaTracks,
                metadata = playback.toPlayerMetadata(),
            )
        )
    }
}
private fun DatasourcePlaybackSource.toPlayerSourceOrNull(
    preference: PlaybackPreference,
    capabilities: PlayerCapabilities,
    userSelection: UserTrackSelection?,
    expectedOrigin: PlaybackHttpOrigin?,
    validatedHeaders: Map<String, String>,
): PlayerMediaSource? {
    val sourceOrigin = parsePlaybackHttpOrigin(uri) ?: return null
    if (expectedOrigin != null && sourceOrigin != expectedOrigin) return null
    val validatedSubtitles = subtitleTracks
        .mapNotNull { subtitle ->
            val rawUrl = subtitle.url
            if (rawUrl != null) {
                val subtitleOrigin = parsePlaybackHttpOrigin(rawUrl) ?: return@mapNotNull null
                if (expectedOrigin != null && subtitleOrigin != expectedOrigin) return@mapNotNull null
            }
            subtitle.toPlayerTrack()
        }
        .orderSubtitleTracks(preference, capabilities)
    val tracks = PlayerTracks(
        video = videoTracks.map { it.toPlayerTrack() },
        audio = audioTracks
            .map { it.toPlayerTrack() }
            .orderAudioTracks(preference, capabilities),
        subtitles = validatedSubtitles,
    )
    return PlayerMediaSource(
        id = id,
        uri = uri,
        delivery = delivery.toPlayerDelivery(),
        container = container,
        path = path,
        sizeBytes = sizeBytes,
        tracks = tracks,
        selectedTracks = tracks.selectedTrackState(id, preference, capabilities, userSelection),
        requiredHttpHeaders = scopePlaybackSensitiveHeaders(
            headers = validatedHeaders,
            targetOrigin = sourceOrigin,
            allowedOrigin = expectedOrigin,
        ),
    )
}

private fun DatasourcePlayback.toPlayerMetadata(): Map<String, String> = buildMap {
    put("serverId", serverId.value)
    playSessionId?.let { put("playSessionId", it) }
}

private fun PlaybackDelivery.toPlayerDelivery(): PlayerMediaDelivery = when (this) {
    PlaybackDelivery.Direct -> PlayerMediaDelivery.Direct
    PlaybackDelivery.Transcoded -> PlayerMediaDelivery.Transcoded
}

private fun DatasourceVideoTrack.toPlayerTrack(): PlayerVideoTrack = PlayerVideoTrack(
    id = id,
    codec = codec,
    language = language,
    width = width,
    height = height,
    bitrate = bitRate?.toLong(),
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
    frameRate = frameRate,
    isAvc = isAvc,
    isInterlaced = isInterlaced,
    refFrames = refFrames,
    title = title,
    displayName = displayName ?: resolutionLabel(),
)

private fun DatasourceVideoTrack.resolutionLabel(): String? = when {
    width != null && height != null -> "${width}x${height}"
    height != null -> "${height}p"
    else -> null
}

private fun DatasourceAudioTrack.toPlayerTrack(): PlayerAudioTrack = PlayerAudioTrack(
    id = id,
    codec = codec,
    language = language,
    displayName = displayName,
    channels = channels,
    channelLayout = channelLayout,
    sampleRate = sampleRate,
    bitrate = bitRate?.toLong(),
    profile = profile,
    level = level,
    bitDepth = bitDepth,
    isDefault = isDefault,
)

private fun DatasourceSubtitleTrack.toPlayerTrack(): PlayerSubtitleTrack = PlayerSubtitleTrack(
    id = id,
    codec = codec,
    language = language,
    displayName = displayName,
    url = url,
    isExternal = external,
    title = title,
    isDefault = isDefault,
)

private fun List<PlayerMediaSource>.orderByPreference(
    preference: PlaybackPreference,
    capabilities: PlayerCapabilities,
): List<PlayerMediaSource> {
    if (!capabilities.supportsSourceSelection) return this
    return sortedWith(compareBy<PlayerMediaSource> { it.id != preference.preferredSourceId })
}

private fun List<PlayerAudioTrack>.orderAudioTracks(
    preference: PlaybackPreference,
    capabilities: PlayerCapabilities,
): List<PlayerAudioTrack> {
    if (!capabilities.supportsMultipleAudioTracks) return this
    return sortedWith(compareBy<PlayerAudioTrack> { it.language.preferenceSortKey(preference.preferredAudioLanguage) })
}

// 稳定排序键：命中的按接近程度（languagePreferenceRank）在前，不命中的排最后；同键保持原轨道顺序。
private fun String?.preferenceSortKey(preferred: String?): Int = languagePreferenceRank(preferred) ?: Int.MAX_VALUE

private fun <T> List<T>.bestLanguageMatch(preferred: String?, language: (T) -> String?): T? =
    filter { language(it).languagePreferenceRank(preferred) != null }
        .minByOrNull { language(it).preferenceSortKey(preferred) }

private fun List<PlayerSubtitleTrack>.orderSubtitleTracks(
    preference: PlaybackPreference,
    capabilities: PlayerCapabilities,
): List<PlayerSubtitleTrack> {
    if (!capabilities.supportsMultipleSubtitleTracks) return this
    val ordered = sortedWith(compareBy<PlayerSubtitleTrack> { it.language.preferenceSortKey(preference.preferredSubtitleLanguage) })
    return if (capabilities.supportsExternalSubtitles) {
        ordered
    } else {
        ordered.sortedWith(compareBy<PlayerSubtitleTrack> { it.isExternal })
    }
}

private fun PlayerTracks.selectedTrackState(
    sourceId: String,
    preference: PlaybackPreference,
    capabilities: PlayerCapabilities,
    userSelection: UserTrackSelection?,
): SelectedTrackState {
    // A persisted user selection wins outright: use its ids directly, bypassing language
    // preference / isDefault auto-selection (see ADR-0023). Null subtitleTrackId is a deliberate
    // "subtitles off" choice and must be preserved.
    if (userSelection != null) {
        return SelectedTrackState(
            videoTrackId = userSelection.videoTrackId,
            audioTrackId = userSelection.audioTrackId,
            subtitleTrackId = userSelection.subtitleTrackId,
            sourceId = sourceId,
        )
    }
    // Language preferences can miss a media source; the datasource default flag is the explicit fallback signal.
    val audioTrackId = if (capabilities.supportsMultipleAudioTracks) {
        audio.bestLanguageMatch(preference.preferredAudioLanguage) { it.language }?.id
            ?: audio.firstOrNull { it.isDefault }?.id
    } else {
        null
    }
    val subtitleTrackId = if (capabilities.supportsMultipleSubtitleTracks || capabilities.supportsExternalSubtitles) {
        val selectableSubtitles = if (capabilities.supportsExternalSubtitles) {
            subtitles
        } else {
            subtitles.filterNot { it.isExternal }
        }
        selectableSubtitles.bestLanguageMatch(preference.preferredSubtitleLanguage) { it.language }?.id
            ?: selectableSubtitles.firstOrNull { it.isDefault }?.id
    } else {
        null
    }
    return SelectedTrackState(
        audioTrackId = audioTrackId,
        subtitleTrackId = subtitleTrackId,
        sourceId = sourceId,
    )
}
