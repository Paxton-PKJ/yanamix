package me.paxton.yanamix.data.aggregation

import me.paxton.yanamix.domain.aggregation.EpisodeMediaDelivery
import me.paxton.yanamix.domain.aggregation.EpisodeQualitySummary
import me.paxton.yanamix.domain.playback.UserTrackSelection
import me.paxton.yanamix.domain.settings.CrossServerComparisonCriterion
import me.paxton.yanamix.playback.resolver.languagePreferenceRank
import me.paxton.yanamix.videoplayer.api.PlayerAudioTrack
import me.paxton.yanamix.videoplayer.api.PlayerMediaDelivery
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerVideoTrack

internal fun selectBestEpisodeQuality(
    sources: List<PlayerMediaSource>,
    userSelection: UserTrackSelection?,
    preferredAudioLanguage: String?,
): EpisodeQualitySummary? {
    val summaries = sources.map { source ->
        source.toEpisodeQualitySummary(
            userSelection = userSelection,
            preferredAudioLanguage = preferredAudioLanguage,
        )
    }
    return summaries.firstOrNull()?.let { initial ->
        summaries.drop(1).fold(initial) { best, challenger ->
            if (compareQuality(challenger, best, internalSourceCriteria).order > 0) challenger else best
        }
    }
}

private val internalSourceCriteria = listOf(
    CrossServerComparisonCriterion.Resolution,
    CrossServerComparisonCriterion.Hdr,
    CrossServerComparisonCriterion.FrameRate,
    CrossServerComparisonCriterion.VideoBitrate,
    CrossServerComparisonCriterion.AudioCodec,
    CrossServerComparisonCriterion.AudioChannels,
    CrossServerComparisonCriterion.AudioBitrate,
    CrossServerComparisonCriterion.Delivery,
)

private fun PlayerMediaSource.toEpisodeQualitySummary(
    userSelection: UserTrackSelection?,
    preferredAudioLanguage: String?,
): EpisodeQualitySummary {
    val video = primaryVideo()
    val audio = representativeAudio(userSelection, preferredAudioLanguage)
    return EpisodeQualitySummary(
        sourceId = id,
        delivery = when (delivery) {
            PlayerMediaDelivery.Direct -> EpisodeMediaDelivery.Direct
            PlayerMediaDelivery.Transcoded -> EpisodeMediaDelivery.Transcoded
            null -> EpisodeMediaDelivery.Unknown
        },
        width = video?.width,
        height = video?.height,
        videoBitrate = video?.bitrate,
        videoCodec = video?.codec,
        frameRate = video?.frameRate,
        bitDepth = video?.bitDepth,
        videoRange = video?.videoRange,
        videoRangeType = video?.videoRangeType,
        container = container,
        sizeBytes = sizeBytes,
        audioCodec = audio?.codec,
        audioProfile = audio?.profile,
        audioChannels = audio?.channels,
        audioChannelLayout = audio?.channelLayout,
        audioBitrate = audio?.bitrate,
        subtitleCount = tracks.subtitles.size,
    )
}

private fun PlayerMediaSource.primaryVideo(): PlayerVideoTrack? =
    tracks.video.firstOrNull { it.id == selectedTracks.videoTrackId } ?: tracks.video.firstOrNull()

private fun PlayerMediaSource.representativeAudio(
    userSelection: UserTrackSelection?,
    preferredAudioLanguage: String?,
): PlayerAudioTrack? {
    tracks.audio.firstOrNull { it.id == userSelection?.audioTrackId }?.let { return it }
    // 先取语言最接近的一档（脚本一致优先于简繁互配，见 languagePreferenceRank），再在档内比编码质量。
    val languageMatches = tracks.audio.mapNotNull { track ->
        track.language.languagePreferenceRank(preferredAudioLanguage)?.let { rank -> rank to track }
    }
    languageMatches.minOfOrNull { it.first }
        ?.let { best -> languageMatches.filter { it.first == best }.map { it.second } }
        ?.bestAudioTrack()
        ?.let { return it }
    tracks.audio.filter(PlayerAudioTrack::isDefault).bestAudioTrack()?.let { return it }
    return tracks.audio.firstOrNull()
}

private fun List<PlayerAudioTrack>.bestAudioTrack(): PlayerAudioTrack? = firstOrNull()?.let { initial ->
    drop(1).fold(initial) { best, challenger ->
        if (compareAudioTracks(challenger, best) > 0) challenger else best
    }
}

private fun compareAudioTracks(left: PlayerAudioTrack, right: PlayerAudioTrack): Int {
    compareKnown(audioCodecRank(left.codec, left.profile), audioCodecRank(right.codec, right.profile))
        .takeIf { it != 0 }
        ?.let { return it }
    comparePositive(left.channels, right.channels).takeIf { it != 0 }?.let { return it }
    return comparePositive(left.bitrate, right.bitrate)
}

private fun <T : Comparable<T>> compareKnown(left: T?, right: T?): Int = when {
    left != null && right != null -> left.compareTo(right)
    left != null -> 1
    right != null -> -1
    else -> 0
}

private fun comparePositive(left: Int?, right: Int?): Int =
    compareKnown(left?.takeIf { it > 0 }, right?.takeIf { it > 0 })

private fun comparePositive(left: Long?, right: Long?): Int =
    compareKnown(left?.takeIf { it > 0L }, right?.takeIf { it > 0L })
