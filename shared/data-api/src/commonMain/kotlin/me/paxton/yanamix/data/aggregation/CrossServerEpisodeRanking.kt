package me.paxton.yanamix.data.aggregation

import me.paxton.yanamix.domain.aggregation.CrossServerEpisodeAvailability
import me.paxton.yanamix.domain.aggregation.CrossServerEpisodeCandidate
import me.paxton.yanamix.domain.aggregation.CrossServerEpisodeEvaluation
import me.paxton.yanamix.domain.aggregation.EpisodeQualitySummary
import me.paxton.yanamix.domain.aggregation.EpisodeRecommendationReason
import me.paxton.yanamix.domain.settings.CrossServerComparisonCriterion
import me.paxton.yanamix.domain.settings.CrossServerRecommendationPreferences
import me.paxton.yanamix.domain.settings.CrossServerRecommendationMode
import me.paxton.yanamix.domain.settings.comparisonOrder

fun rankCrossServerEpisodeEvaluation(
    evaluation: CrossServerEpisodeEvaluation,
    preferences: CrossServerRecommendationPreferences,
): CrossServerEpisodeEvaluation {
    if (!preferences.automaticServerRecommendationEnabled) return evaluation.withoutRecommendation()
    val available = evaluation.candidates.mapNotNull { candidate ->
        candidate.qualityOrNull()?.let { RankedCandidate(candidate, it) }
    }
    if (available.isEmpty()) return evaluation.withoutRecommendation()
    if (available.size == 1) return evaluation.withRecommendation(
        candidate = available.single().candidate,
        reason = EpisodeRecommendationReason.OnlyAvailable,
    )

    val criteria = preferences.comparisonOrder()
    val hdrOrder = preferences.hdrOrder.takeIf { preferences.mode == CrossServerRecommendationMode.Detailed }
    val audioCodecOrder = preferences.audioCodecOrder.takeIf { preferences.mode == CrossServerRecommendationMode.Detailed }
    val ordered = available.sortedWith { left, right ->
        -compareQuality(left.quality, right.quality, criteria, hdrOrder, audioCodecOrder).order
    }
    val winner = ordered[0]
    val runnerUp = ordered[1]
    val comparison = compareQuality(winner.quality, runnerUp.quality, criteria, hdrOrder, audioCodecOrder)
    return evaluation.withRecommendation(
        candidate = winner.candidate,
        reason = comparison.decisiveCriterion?.toRecommendationReason()
            ?: EpisodeRecommendationReason.ServerOrder,
    )
}

private data class RankedCandidate(
    val candidate: CrossServerEpisodeCandidate,
    val quality: EpisodeQualitySummary,
)

internal fun CrossServerEpisodeCandidate.qualityOrNull(): EpisodeQualitySummary? = when (val state = availability) {
    is CrossServerEpisodeAvailability.CurrentServer -> state.quality
    is CrossServerEpisodeAvailability.Available -> state.quality
    is CrossServerEpisodeAvailability.Unavailable -> null
}

private fun CrossServerEpisodeEvaluation.withoutRecommendation() = copy(
    recommendedServerId = null,
    recommendedEpisodeRef = null,
    recommendationReason = null,
)

private fun CrossServerEpisodeEvaluation.withRecommendation(
    candidate: CrossServerEpisodeCandidate,
    reason: EpisodeRecommendationReason,
) = copy(
    recommendedServerId = candidate.match.server.id,
    recommendedEpisodeRef = candidate.episodeRef,
    recommendationReason = reason,
)

private fun CrossServerComparisonCriterion.toRecommendationReason(): EpisodeRecommendationReason = when (this) {
    CrossServerComparisonCriterion.Delivery -> EpisodeRecommendationReason.DirectPlayback
    CrossServerComparisonCriterion.Resolution -> EpisodeRecommendationReason.HigherResolution
    CrossServerComparisonCriterion.Hdr -> EpisodeRecommendationReason.Hdr
    CrossServerComparisonCriterion.FrameRate -> EpisodeRecommendationReason.HigherFrameRate
    CrossServerComparisonCriterion.VideoBitrate -> EpisodeRecommendationReason.HigherVideoBitrate
    CrossServerComparisonCriterion.AudioCodec -> EpisodeRecommendationReason.BetterAudioCodec
    CrossServerComparisonCriterion.AudioChannels -> EpisodeRecommendationReason.MoreAudioChannels
    CrossServerComparisonCriterion.AudioBitrate -> EpisodeRecommendationReason.HigherAudioBitrate
}
