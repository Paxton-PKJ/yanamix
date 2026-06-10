package me.paxton.yanamix.playback.resolver

import me.paxton.yanamix.datasource.api.DatasourceAudioTrack
import me.paxton.yanamix.datasource.api.DatasourcePlayback
import me.paxton.yanamix.datasource.api.DatasourcePlaybackSource
import me.paxton.yanamix.datasource.api.DatasourceSubtitleTrack
import me.paxton.yanamix.datasource.api.DatasourceVideoTrack
import me.paxton.yanamix.datasource.api.PlaybackDelivery
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.error.PlaybackError
import me.paxton.yanamix.videoplayer.api.PlayerAudioTrack
import me.paxton.yanamix.videoplayer.api.PlayerCapabilities
import me.paxton.yanamix.videoplayer.api.PlayerMediaDelivery
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerSubtitleTrack
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.PlayerVideoTrack

class DefaultPlaybackResolver : PlaybackResolver {
    override fun resolve(
        playback: DatasourcePlayback,
        preference: PlaybackPreference,
        capabilities: PlayerCapabilities,
    ): DomainResult<PlayerMedia> {
        if (playback.sources.isEmpty()) {
            return DomainResult.Failure(
                PlaybackError.ResolverFailure("Playback source list is empty for media ${playback.mediaId.value}.")
            )
        }

        val sources = playback.sources
            .map { source -> source.toPlayerSource(preference, capabilities) }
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
        tracks = tracks,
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
    displayName = resolutionLabel(),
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
)

private fun DatasourceSubtitleTrack.toPlayerTrack(): PlayerSubtitleTrack = PlayerSubtitleTrack(
    id = id,
    codec = codec,
    language = language,
    displayName = displayName,
    url = url,
    isExternal = external,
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
        .mapIndexed { index, track -> track.copy(isDefault = index == 0) }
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
    return equals(preferred, ignoreCase = true)
}
