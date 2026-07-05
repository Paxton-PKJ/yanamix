package me.paxton.yanamix.playback.resolver

import me.paxton.yanamix.datasource.api.DatasourceAudioTrack
import me.paxton.yanamix.datasource.api.DatasourcePlayback
import me.paxton.yanamix.datasource.api.DatasourcePlaybackSource
import me.paxton.yanamix.datasource.api.DatasourceSubtitleTrack
import me.paxton.yanamix.datasource.api.DatasourceVideoTrack
import me.paxton.yanamix.datasource.api.PlaybackDelivery
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.error.PlaybackError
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

        val sources = playback.sources
            .map { source -> source.toPlayerSource(preference, capabilities, userSelection) }
            .orderByPreference(preference, capabilities)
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

private fun DatasourcePlaybackSource.toPlayerSource(
    preference: PlaybackPreference,
    capabilities: PlayerCapabilities,
    userSelection: UserTrackSelection?,
): PlayerMediaSource {
    val tracks = PlayerTracks(
        video = videoTracks.map { it.toPlayerTrack() },
        audio = audioTracks
            .map { it.toPlayerTrack() }
            .orderAudioTracks(preference, capabilities),
        subtitles = subtitleTracks
            .map { it.toPlayerTrack() }
            .orderSubtitleTracks(preference, capabilities),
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
        requiredHttpHeaders = requiredHttpHeaders,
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
    return sortedWith(compareBy<PlayerAudioTrack> { !it.language.matchesPreference(preference.preferredAudioLanguage) })
}

private fun List<PlayerSubtitleTrack>.orderSubtitleTracks(
    preference: PlaybackPreference,
    capabilities: PlayerCapabilities,
): List<PlayerSubtitleTrack> {
    if (!capabilities.supportsMultipleSubtitleTracks) return this
    val ordered = sortedWith(compareBy<PlayerSubtitleTrack> { !it.language.matchesPreference(preference.preferredSubtitleLanguage) })
    return if (capabilities.supportsExternalSubtitles) {
        ordered
    } else {
        ordered.sortedWith(compareBy<PlayerSubtitleTrack> { it.isExternal })
    }
}

private fun String?.matchesPreference(preferred: String?): Boolean {
    if (this == null || preferred == null) return false
    val current = normalizedLanguageCodes(this)
    val preferredCodes = normalizedLanguageCodes(preferred)
    return current.any { it in preferredCodes }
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
        audio.firstOrNull { it.language.matchesPreference(preference.preferredAudioLanguage) }?.id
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
        selectableSubtitles.firstOrNull { it.language.matchesPreference(preference.preferredSubtitleLanguage) }?.id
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

private fun normalizedLanguageCodes(language: String): Set<String> {
    val normalized = language.trim().lowercase().replace('_', '-')
    val base = normalized.substringBefore('-')
    if (base.isBlank()) return emptySet()
    return languageAliases[normalized] ?: languageAliases[base] ?: setOf(normalized, base)
}

private val languageAliases: Map<String, Set<String>> = mapOf(
    "zh" to setOf("zh", "zho", "chi", "cmn", "zh-hans", "zh-hant"),
    "zh-cn" to setOf("zh", "zho", "chi", "cmn", "zh-hans"),
    "zh-sg" to setOf("zh", "zho", "chi", "cmn", "zh-hans"),
    "zh-hans" to setOf("zh", "zho", "chi", "cmn", "zh-hans"),
    "cmn-hans" to setOf("zh", "zho", "chi", "cmn", "zh-hans"),
    "chs" to setOf("zh", "zho", "chi", "cmn", "zh-hans"),
    "zh-tw" to setOf("zh", "zho", "chi", "cmn", "zh-hant"),
    "zh-hk" to setOf("zh", "zho", "chi", "cmn", "zh-hant"),
    "zh-mo" to setOf("zh", "zho", "chi", "cmn", "zh-hant"),
    "zh-hant" to setOf("zh", "zho", "chi", "cmn", "zh-hant"),
    "cmn-hant" to setOf("zh", "zho", "chi", "cmn", "zh-hant"),
    "cht" to setOf("zh", "zho", "chi", "cmn", "zh-hant"),
    "zho" to setOf("zh", "zho", "chi", "cmn", "zh-hans", "zh-hant"),
    "chi" to setOf("zh", "zho", "chi", "cmn", "zh-hans", "zh-hant"),
    "cmn" to setOf("zh", "zho", "chi", "cmn", "zh-hans", "zh-hant"),
    "en" to setOf("en", "eng"),
    "eng" to setOf("en", "eng"),
    "ja" to setOf("ja", "jpn", "jp"),
    "jpn" to setOf("ja", "jpn", "jp"),
    "jp" to setOf("ja", "jpn", "jp"),
    "ko" to setOf("ko", "kor"),
    "kor" to setOf("ko", "kor"),
    "fr" to setOf("fr", "fra", "fre"),
    "fra" to setOf("fr", "fra", "fre"),
    "fre" to setOf("fr", "fra", "fre"),
    "de" to setOf("de", "deu", "ger"),
    "deu" to setOf("de", "deu", "ger"),
    "ger" to setOf("de", "deu", "ger"),
    "es" to setOf("es", "spa"),
    "spa" to setOf("es", "spa"),
    "pt" to setOf("pt", "por"),
    "por" to setOf("pt", "por"),
    "ru" to setOf("ru", "rus"),
    "rus" to setOf("ru", "rus"),
    "it" to setOf("it", "ita"),
    "ita" to setOf("it", "ita"),
)
