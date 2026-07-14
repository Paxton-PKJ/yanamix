package me.paxton.yanamix.data.aggregation

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import me.paxton.yanamix.data.playback.PlaybackUseCase
import me.paxton.yanamix.domain.aggregation.CrossServerEpisodeAvailability
import me.paxton.yanamix.domain.aggregation.CrossServerEpisodeCandidate
import me.paxton.yanamix.domain.aggregation.CrossServerEpisodeEvaluation
import me.paxton.yanamix.domain.aggregation.CrossServerEpisodeUnavailableReason
import me.paxton.yanamix.domain.aggregation.EpisodeMediaDelivery
import me.paxton.yanamix.domain.aggregation.EpisodeQualitySummary
import me.paxton.yanamix.domain.aggregation.EpisodeRecommendationReason
import me.paxton.yanamix.domain.aggregation.MediaMatch
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.error.PlaybackError
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.media.EpisodeSummary
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.videoplayer.api.PlayerAudioTrack
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerMediaDelivery
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerVideoTrack

class RealEvaluateCrossServerEpisodeCopiesUseCase(
    private val mediaRepository: MediaRepository,
    private val playbackUseCase: PlaybackUseCase,
) : EvaluateCrossServerEpisodeCopiesUseCase {

    override suspend fun evaluate(
        currentSeriesRef: MediaRef,
        selectedEpisodeRef: MediaRef,
        seriesMatches: List<MediaMatch>,
    ): DomainResult<CrossServerEpisodeEvaluation> {
        val sourceDetail = when (val result = mediaRepository.details(currentSeriesRef)) {
            is DomainResult.Success -> result.value
            is DomainResult.Failure -> return result
        }
        val sourceEpisode = if (sourceDetail.type == MediaType.Series) {
            sourceDetail.episodes.firstOrNull { episode -> episode.id == selectedEpisodeRef.mediaId }
                ?: return DomainResult.Failure(
                    DomainError.NotFound("Selected episode is not present in the current series."),
                )
        } else {
            null
        }
        val seasonNumber = sourceEpisode?.seasonNumber
        val episodeNumber = sourceEpisode?.episodeNumber
        if (sourceDetail.type == MediaType.Series && seasonNumber == null) {
            return DomainResult.Failure(DomainError.Validation("Selected episode has no season number."))
        }
        if (sourceDetail.type == MediaType.Series && episodeNumber == null) {
            return DomainResult.Failure(DomainError.Validation("Selected episode has no episode number."))
        }

        val candidates = coroutineScope {
            seriesMatches.map { match ->
                async {
                    when {
                        match.isCurrentServer -> CrossServerEpisodeCandidate(
                            match = match,
                            episodeRef = selectedEpisodeRef,
                            seasonNumber = seasonNumber,
                            episodeNumber = episodeNumber,
                            availability = CrossServerEpisodeAvailability.CurrentServer,
                        )
                        sourceDetail.type == MediaType.Series -> evaluateOtherServer(
                            match = match,
                            seasonNumber = requireNotNull(seasonNumber),
                            episodeNumber = requireNotNull(episodeNumber),
                        )
                        else -> evaluateDirectMedia(match)
                    }
                }
            }.awaitAll()
        }
        val recommendation = recommend(candidates)
        return DomainResult.Success(
            CrossServerEpisodeEvaluation(
                sourceEpisodeRef = selectedEpisodeRef,
                candidates = candidates,
                recommendedServerId = recommendation?.candidate?.match?.server?.id,
                recommendedEpisodeRef = recommendation?.candidate?.episodeRef,
                recommendationReason = recommendation?.reason,
            ),
        )
    }

    private suspend fun evaluateDirectMedia(match: MediaMatch): CrossServerEpisodeCandidate =
        when (val result = playbackUseCase.resolvePlayback(match.ref)) {
            is DomainResult.Success -> result.value.toCandidate(match, match.ref, episode = null)
            is DomainResult.Failure -> unavailable(
                match = match,
                seasonNumber = null,
                episodeNumber = null,
                reason = result.error.toUnavailableReason(),
                episodeRef = match.ref,
            )
        }

    private suspend fun evaluateOtherServer(
        match: MediaMatch,
        seasonNumber: Int,
        episodeNumber: Int,
    ): CrossServerEpisodeCandidate {
        val detail = when (val result = mediaRepository.details(match.ref)) {
            is DomainResult.Success -> result.value
            is DomainResult.Failure -> return unavailable(match, seasonNumber, episodeNumber, result.error.toUnavailableReason())
        }
        val episode = detail.episodes.firstOrNull {
            it.seasonNumber == seasonNumber && it.episodeNumber == episodeNumber
        } ?: return unavailable(
            match,
            seasonNumber,
            episodeNumber,
            CrossServerEpisodeUnavailableReason.MissingEpisode,
        )
        val episodeRef = MediaRef(match.server.id, episode.id)
        return when (val result = playbackUseCase.resolvePlayback(episodeRef)) {
            is DomainResult.Success -> result.value.toCandidate(match, episodeRef, episode)
            is DomainResult.Failure -> unavailable(
                match,
                seasonNumber,
                episodeNumber,
                result.error.toUnavailableReason(),
                episodeRef,
            )
        }
    }
}

private fun PlayerMedia.toCandidate(
    match: MediaMatch,
    episodeRef: MediaRef,
    episode: EpisodeSummary?,
): CrossServerEpisodeCandidate {
    val bestSource = sources.firstOrNull()?.let { initial ->
        sources.drop(1).fold(initial) { best, challenger ->
            if (compareSources(challenger, best) > 0) challenger else best
        }
    }
    return CrossServerEpisodeCandidate(
        match = match,
        episodeRef = episodeRef,
        seasonNumber = episode?.seasonNumber,
        episodeNumber = episode?.episodeNumber,
        availability = bestSource?.let { CrossServerEpisodeAvailability.Available(it.toQualitySummary()) }
            ?: CrossServerEpisodeAvailability.Unavailable(CrossServerEpisodeUnavailableReason.NoMediaSource),
    )
}

private fun unavailable(
    match: MediaMatch,
    seasonNumber: Int?,
    episodeNumber: Int?,
    reason: CrossServerEpisodeUnavailableReason,
    episodeRef: MediaRef? = null,
) = CrossServerEpisodeCandidate(
    match = match,
    episodeRef = episodeRef,
    seasonNumber = seasonNumber,
    episodeNumber = episodeNumber,
    availability = CrossServerEpisodeAvailability.Unavailable(reason),
)

private data class Recommendation(
    val candidate: CrossServerEpisodeCandidate,
    val reason: EpisodeRecommendationReason,
)

private fun recommend(candidates: List<CrossServerEpisodeCandidate>): Recommendation? {
    val available = candidates.filter { it.availability is CrossServerEpisodeAvailability.Available }
    if (available.isEmpty()) return null
    if (available.size == 1) return Recommendation(available.single(), EpisodeRecommendationReason.OnlyAvailable)

    var winner = available.first()
    available.drop(1).forEach { challenger ->
        if (compareCandidates(challenger, winner).order > 0) {
            winner = challenger
        }
    }
    val winningReasons = available
        .asSequence()
        .filterNot { it === winner }
        .map { competitor -> compareCandidates(winner, competitor) }
        .filter { it.order > 0 }
        .map { it.reason }
        .toSet()
    val reason = listOf(
        EpisodeRecommendationReason.DirectPlayback,
        EpisodeRecommendationReason.HigherResolution,
        EpisodeRecommendationReason.HigherBitrate,
    ).firstOrNull { it in winningReasons } ?: EpisodeRecommendationReason.ServerOrder
    return Recommendation(winner, reason)
}

private data class CandidateComparison(val order: Int, val reason: EpisodeRecommendationReason)

private fun compareCandidates(
    left: CrossServerEpisodeCandidate,
    right: CrossServerEpisodeCandidate,
): CandidateComparison {
    val leftQuality = (left.availability as CrossServerEpisodeAvailability.Available).quality
    val rightQuality = (right.availability as CrossServerEpisodeAvailability.Available).quality
    compareValues(leftQuality.delivery.rank, rightQuality.delivery.rank).takeIf { it != 0 }?.let {
        return CandidateComparison(it, EpisodeRecommendationReason.DirectPlayback)
    }
    compareNullableWhenBoth(leftQuality.pixelCount(), rightQuality.pixelCount()).takeIf { it != 0 }?.let {
        return CandidateComparison(it, EpisodeRecommendationReason.HigherResolution)
    }
    compareNullableWhenBoth(leftQuality.videoBitrate, rightQuality.videoBitrate).takeIf { it != 0 }?.let {
        return CandidateComparison(it, EpisodeRecommendationReason.HigherBitrate)
    }
    return CandidateComparison(0, EpisodeRecommendationReason.ServerOrder)
}

private fun compareSources(left: PlayerMediaSource, right: PlayerMediaSource): Int {
    compareValues(left.delivery.rank, right.delivery.rank).takeIf { it != 0 }?.let { return it }
    compareNullableWhenBoth(left.primaryVideo()?.pixelCount(), right.primaryVideo()?.pixelCount()).takeIf { it != 0 }?.let { return it }
    return compareNullableWhenBoth(left.primaryVideo()?.bitrate, right.primaryVideo()?.bitrate)
}

private fun <T : Comparable<T>> compareNullableWhenBoth(left: T?, right: T?): Int =
    if (left != null && right != null) left.compareTo(right) else 0

private val EpisodeMediaDelivery.rank: Int
    get() = when (this) {
        EpisodeMediaDelivery.Direct -> 2
        EpisodeMediaDelivery.Transcoded -> 1
        EpisodeMediaDelivery.Unknown -> 0
    }

private val PlayerMediaDelivery?.rank: Int
    get() = when (this) {
        PlayerMediaDelivery.Direct -> 2
        PlayerMediaDelivery.Transcoded -> 1
        null -> 0
    }

private fun EpisodeQualitySummary.pixelCount(): Long? {
    val resolvedWidth = width ?: return null
    val resolvedHeight = height ?: return null
    return resolvedWidth.toLong() * resolvedHeight.toLong()
}

private fun PlayerVideoTrack.pixelCount(): Long? {
    val resolvedWidth = width ?: return null
    val resolvedHeight = height ?: return null
    return resolvedWidth.toLong() * resolvedHeight.toLong()
}

private fun PlayerMediaSource.primaryVideo(): PlayerVideoTrack? =
    tracks.video.firstOrNull { it.id == selectedTracks.videoTrackId } ?: tracks.video.firstOrNull()

private fun PlayerMediaSource.primaryAudio(): PlayerAudioTrack? =
    tracks.audio.firstOrNull { it.id == selectedTracks.audioTrackId }
        ?: tracks.audio.firstOrNull { it.isDefault }
        ?: tracks.audio.firstOrNull()

private fun PlayerMediaSource.toQualitySummary(): EpisodeQualitySummary {
    val video = primaryVideo()
    val audio = primaryAudio()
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
        audioChannels = audio?.channels,
        audioChannelLayout = audio?.channelLayout,
        audioBitrate = audio?.bitrate,
        subtitleCount = tracks.subtitles.size,
    )
}

private fun DomainError.toUnavailableReason(): CrossServerEpisodeUnavailableReason = when (this) {
    is DomainError.Unauthorized,
    is PlaybackError.AuthenticationExpired,
    is PlaybackError.MissingSession,
    -> CrossServerEpisodeUnavailableReason.Authentication(message)
    is PlaybackError.NetworkFailure -> CrossServerEpisodeUnavailableReason.Network(message)
    is PlaybackError.ResponseFailure -> CrossServerEpisodeUnavailableReason.Response(message)
    is PlaybackError.ResolverFailure,
    is PlaybackError.StorageFailure,
    is PlaybackError.ReporterUnsupported,
    is DomainError.ExternalFailure,
    is DomainError.NotFound,
    is DomainError.Unsupported,
    is DomainError.Validation,
    -> CrossServerEpisodeUnavailableReason.Server(message)
}


