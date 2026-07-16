package me.paxton.yanamix.data.aggregation

import me.paxton.yanamix.domain.aggregation.CrossServerEpisodeEvaluation
import me.paxton.yanamix.domain.aggregation.MediaMatch
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.playback.UserTrackSelection
import me.paxton.yanamix.domain.settings.CrossServerRecommendationPreferences
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource

/** Resolves quality for matching copies strictly for cross-server detail-card display. */
interface EvaluateCrossServerEpisodeCopiesUseCase {
    suspend fun evaluate(
        currentSeriesRef: MediaRef,
        selectedEpisodeRef: MediaRef,
        seriesMatches: List<MediaMatch>,
        currentSources: List<PlayerMediaSource> = emptyList(),
        currentUserSelection: UserTrackSelection? = null,
        preferences: CrossServerRecommendationPreferences = CrossServerRecommendationPreferences(),
    ): DomainResult<CrossServerEpisodeEvaluation>

    fun rerank(
        evaluation: CrossServerEpisodeEvaluation,
        preferences: CrossServerRecommendationPreferences,
    ): CrossServerEpisodeEvaluation = rankCrossServerEpisodeEvaluation(evaluation, preferences)
}
