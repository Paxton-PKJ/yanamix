package me.paxton.yanamix.data.aggregation

import me.paxton.yanamix.domain.aggregation.CrossServerEpisodeCandidate
import me.paxton.yanamix.domain.aggregation.CrossServerEpisodeEvaluation
import me.paxton.yanamix.domain.aggregation.MediaMatch
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.playback.UserTrackSelection
import me.paxton.yanamix.domain.settings.CrossServerRecommendationPreferences
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource

/** Resolves quality for matching copies strictly for cross-server detail-card display. */
interface EvaluateCrossServerEpisodeCopiesUseCase {
    /**
     * Whether this implementation supports incremental per-match evaluation via [evaluateMatch]
     * using an already-loaded [MediaDetail] without re-evaluating sibling servers.
     *
     * Legacy/test implementations that only override [evaluate] keep this false so callers
     * continue to drive them via the whole-list [evaluate] contract.
     */
    val supportsIncrementalEvaluation: Boolean get() = false

    suspend fun evaluate(
        currentSeriesRef: MediaRef,
        selectedEpisodeRef: MediaRef,
        seriesMatches: List<MediaMatch>,
        currentSources: List<PlayerMediaSource> = emptyList(),
        currentUserSelection: UserTrackSelection? = null,
        preferences: CrossServerRecommendationPreferences = CrossServerRecommendationPreferences(),
    ): DomainResult<CrossServerEpisodeEvaluation>

    /**
     * Evaluates a single [match] against an already-loaded [sourceDetail] without re-fetching
     * `sourceDetail` from the repository.
     */
    suspend fun evaluateMatch(
        sourceDetail: MediaDetail,
        selectedEpisodeRef: MediaRef,
        match: MediaMatch,
        currentSources: List<PlayerMediaSource> = emptyList(),
        currentUserSelection: UserTrackSelection? = null,
    ): DomainResult<CrossServerEpisodeCandidate> {
        val result = evaluate(
            currentSeriesRef = sourceDetail.ref,
            selectedEpisodeRef = selectedEpisodeRef,
            seriesMatches = listOf(match),
            currentSources = currentSources,
            currentUserSelection = currentUserSelection,
        )
        return when (result) {
            is DomainResult.Success -> result.value.candidates
                .firstOrNull { it.match.ref == match.ref }
                ?.let(DomainResult<CrossServerEpisodeCandidate>::Success)
                ?: DomainResult.Failure(
                    DomainError.NotFound("Evaluated candidate for ${match.server.id.value} was missing."),
                )
            is DomainResult.Failure -> result
        }
    }

    fun rerank(
        evaluation: CrossServerEpisodeEvaluation,
        preferences: CrossServerRecommendationPreferences,
    ): CrossServerEpisodeEvaluation = rankCrossServerEpisodeEvaluation(evaluation, preferences)
}
