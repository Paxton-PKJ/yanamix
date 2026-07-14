package me.paxton.yanamix.data.aggregation

import me.paxton.yanamix.domain.aggregation.CrossServerEpisodeEvaluation
import me.paxton.yanamix.domain.aggregation.MediaMatch
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaRef

/** Resolves quality for matching copies strictly for cross-server detail-card display. */
interface EvaluateCrossServerEpisodeCopiesUseCase {
    suspend fun evaluate(
        currentSeriesRef: MediaRef,
        selectedEpisodeRef: MediaRef,
        seriesMatches: List<MediaMatch>,
    ): DomainResult<CrossServerEpisodeEvaluation>
}
