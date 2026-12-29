package me.paxton.yanamix.data.aggregation

import me.paxton.yanamix.domain.aggregation.EpisodeMediaDelivery
import me.paxton.yanamix.domain.aggregation.EpisodeQualitySummary
import me.paxton.yanamix.domain.aggregation.progressiveResolution
import me.paxton.yanamix.domain.playback.UserTrackSelection
import me.paxton.yanamix.domain.settings.CrossServerAudioCodec
import me.paxton.yanamix.domain.settings.CrossServerComparisonCriterion
import me.paxton.yanamix.domain.settings.CrossServerHdrType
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

internal data class QualityComparison(
    val order: Int,
    val decisiveCriterion: CrossServerComparisonCriterion?,
)

internal fun compareQuality(
    left: EpisodeQualitySummary,
    right: EpisodeQualitySummary,
    criteria: List<CrossServerComparisonCriterion>,
    hdrOrder: List<CrossServerHdrType>? = null,
    audioCodecOrder: List<CrossServerAudioCodec>? = null,
): QualityComparison {
    criteria.forEach { criterion ->
        val order = when (criterion) {
            CrossServerComparisonCriterion.Delivery -> compareKnown(left.delivery.rank(), right.delivery.rank())
            CrossServerComparisonCriterion.Resolution ->
                compareKnown(left.progressiveResolution(), right.progressiveResolution())
            CrossServerComparisonCriterion.Hdr -> compareKnown(left.hdrRank(hdrOrder), right.hdrRank(hdrOrder))
            CrossServerComparisonCriterion.FrameRate -> comparePositive(left.frameRate, right.frameRate)
            CrossServerComparisonCriterion.VideoBitrate -> comparePositive(left.videoBitrate, right.videoBitrate)
            CrossServerComparisonCriterion.AudioCodec -> compareKnown(
                audioCodecRank(left.audioCodec, left.audioProfile, audioCodecOrder),
                audioCodecRank(right.audioCodec, right.audioProfile, audioCodecOrder),
            )
            CrossServerComparisonCriterion.AudioChannels -> comparePositive(left.audioChannels, right.audioChannels)
            CrossServerComparisonCriterion.AudioBitrate -> comparePositive(left.audioBitrate, right.audioBitrate)
        }
        if (order != 0) return QualityComparison(order, criterion)
    }
    return QualityComparison(0, null)
}

private fun EpisodeMediaDelivery.rank(): Int? = when (this) {
    EpisodeMediaDelivery.Direct -> 2
    EpisodeMediaDelivery.Transcoded -> 1
    EpisodeMediaDelivery.Unknown -> null
}

private fun EpisodeQualitySummary.hdrRank(customOrder: List<CrossServerHdrType>?): Int? {
    val type = listOfNotNull(videoRangeType, videoRange)
        .mapNotNull(::classifyHdrType)
        .maxByOrNull(CrossServerHdrType::metadataSpecificity)
        ?: return null
    return customOrder?.rankOf(type) ?: if (type == CrossServerHdrType.Sdr) 1 else 2
}

private fun classifyHdrType(value: String): CrossServerHdrType? {
    val raw = value.trim().lowercase()
    val normalized = value.normalizedCodecToken() ?: return null
    val compact = normalized.replace(" ", "")
    return when {
        compact == "dv" || compact.contains("dolbyvision") || compact.contains("dovi") || compact.contains("dvhe") ->
            CrossServerHdrType.DolbyVision
        raw.contains("hdr10+") || compact.contains("hdr10plus") -> CrossServerHdrType.Hdr10Plus
        compact.contains("hdr10") -> CrossServerHdrType.Hdr10
        compact.contains("hlg") -> CrossServerHdrType.Hlg
        compact.contains("hdr") -> CrossServerHdrType.Hdr
        compact.contains("sdr") -> CrossServerHdrType.Sdr
        else -> null
    }
}

private fun CrossServerHdrType.metadataSpecificity(): Int = when (this) {
    CrossServerHdrType.DolbyVision -> 6
    CrossServerHdrType.Hdr10Plus -> 5
    CrossServerHdrType.Hdr10 -> 4
    CrossServerHdrType.Hlg -> 3
    CrossServerHdrType.Hdr -> 2
    CrossServerHdrType.Sdr -> 1
}

private fun audioCodecRank(
    codec: String?,
    profile: String?,
    customOrder: List<CrossServerAudioCodec>? = null,
): Int? {
    val normalizedCodec = codec.normalizedCodecToken()
    val normalizedProfile = profile.normalizedCodecToken()
    val combined = listOfNotNull(normalizedCodec, normalizedProfile).joinToString(" ")
    if (combined.isBlank()) return null
    val type = classifyAudioCodec(combined) ?: return 1
    return customOrder?.rankOf(type)?.plus(1) ?: type.defaultRank()
}

private fun classifyAudioCodec(normalized: String): CrossServerAudioCodec? {
    val compact = normalized.replace(" ", "")
    return when {
        compact.contains("truehd") -> CrossServerAudioCodec.TrueHd
        compact.contains("flac") -> CrossServerAudioCodec.Flac
        compact.contains("alac") -> CrossServerAudioCodec.Alac
        compact.contains("lpcm") || compact.contains("pcm") -> CrossServerAudioCodec.Pcm
        compact.contains("mlp") -> CrossServerAudioCodec.Mlp
        compact.contains("dtshdma") || compact.contains("dtshdmaster") || compact.contains("dtsmasteraudio") ->
            CrossServerAudioCodec.DtsHdMaster
        compact.contains("eac3") || compact.contains("ec3") -> CrossServerAudioCodec.EAc3
        compact.contains("aac") -> CrossServerAudioCodec.Aac
        compact.contains("opus") -> CrossServerAudioCodec.Opus
        compact.contains("dtshdhra") || compact.contains("dtshighresolution") -> CrossServerAudioCodec.DtsHdHra
        compact.contains("dts") -> CrossServerAudioCodec.DtsCore
        compact.contains("vorbis") -> CrossServerAudioCodec.Vorbis
        compact.contains("ac3") -> CrossServerAudioCodec.Ac3
        compact.contains("mp3") -> CrossServerAudioCodec.Mp3
        compact.contains("mpegaudio") || compact == "mp2" -> CrossServerAudioCodec.MpegAudio
        else -> null
    }
}

private fun CrossServerAudioCodec.defaultRank(): Int = when (this) {
    CrossServerAudioCodec.TrueHd,
    CrossServerAudioCodec.Flac,
    CrossServerAudioCodec.Alac,
    CrossServerAudioCodec.Pcm,
    CrossServerAudioCodec.Mlp,
    CrossServerAudioCodec.DtsHdMaster,
    -> 5
    CrossServerAudioCodec.EAc3,
    CrossServerAudioCodec.Aac,
    CrossServerAudioCodec.Opus,
    -> 4
    CrossServerAudioCodec.DtsHdHra,
    CrossServerAudioCodec.DtsCore,
    CrossServerAudioCodec.Vorbis,
    -> 3
    CrossServerAudioCodec.Ac3,
    CrossServerAudioCodec.Mp3,
    CrossServerAudioCodec.MpegAudio,
    -> 2
}

private fun <T> List<T>.rankOf(value: T): Int = size - indexOf(value)

private fun String?.normalizedCodecToken(): String? = this
    ?.trim()
    ?.lowercase()
    ?.replace(Regex("[^a-z0-9]+"), " ")
    ?.trim()
    ?.takeIf(String::isNotEmpty)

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

private fun comparePositive(left: Double?, right: Double?): Int =
    compareKnown(left?.takeIf { it > 0.0 }, right?.takeIf { it > 0.0 })
