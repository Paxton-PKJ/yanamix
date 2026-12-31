package me.paxton.yanamix.data.aggregation

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import me.paxton.yanamix.data.playback.PlaybackLanguageSettings
import me.paxton.yanamix.data.playback.PlaybackUseCase
import me.paxton.yanamix.domain.aggregation.CrossServerEpisodeAvailability
import me.paxton.yanamix.domain.aggregation.CrossServerEpisodeCandidate
import me.paxton.yanamix.domain.aggregation.CrossServerEpisodeEvaluation
import me.paxton.yanamix.domain.aggregation.CrossServerEpisodeUnavailableReason
import me.paxton.yanamix.domain.aggregation.MediaMatch
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.error.PlaybackError
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.media.EpisodeSummary
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.playback.UserTrackSelection
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.domain.repository.TrackSelectionRepository
import me.paxton.yanamix.domain.settings.CrossServerRecommendationPreferences
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.system.SystemLanguageProvider
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource

class RealEvaluateCrossServerEpisodeCopiesUseCase(
    private val mediaRepository: MediaRepository,
    private val playbackUseCase: PlaybackUseCase,
    private val trackSelectionRepository: TrackSelectionRepository,
    private val settingsStore: SettingsStore,
    private val systemLanguageProvider: SystemLanguageProvider,
) : EvaluateCrossServerEpisodeCopiesUseCase {

    override val supportsIncrementalEvaluation: Boolean = true

    override suspend fun evaluate(
        currentSeriesRef: MediaRef,
        selectedEpisodeRef: MediaRef,
        seriesMatches: List<MediaMatch>,
        currentSources: List<PlayerMediaSource>,
        currentUserSelection: UserTrackSelection?,
        preferences: CrossServerRecommendationPreferences,
    ): DomainResult<CrossServerEpisodeEvaluation> {
        val sourceDetail = when (val result = mediaRepository.details(currentSeriesRef)) {
            is DomainResult.Success -> result.value
            is DomainResult.Failure -> return result
        }
        val sourceContext = when (val result = resolveSourceContext(sourceDetail, selectedEpisodeRef)) {
            is DomainResult.Success -> result.value
            is DomainResult.Failure -> return result
        }
        val preferredAudioLanguage = effectivePreferredAudioLanguage()

        val candidates = coroutineScope {
            seriesMatches.map { match ->
                async {
                    evaluateMatchWithContext(
                        sourceContext = sourceContext,
                        selectedEpisodeRef = selectedEpisodeRef,
                        match = match,
                        currentSources = currentSources,
                        currentUserSelection = currentUserSelection,
                        preferredAudioLanguage = preferredAudioLanguage,
                    )
                }
            }.awaitAll()
        }
        return DomainResult.Success(
            rankCrossServerEpisodeEvaluation(
                evaluation = CrossServerEpisodeEvaluation(
                    sourceEpisodeRef = selectedEpisodeRef,
                    candidates = candidates,
                ),
                preferences = preferences,
            ),
        )
    }

    override suspend fun evaluateMatch(
        sourceDetail: MediaDetail,
        selectedEpisodeRef: MediaRef,
        match: MediaMatch,
        currentSources: List<PlayerMediaSource>,
        currentUserSelection: UserTrackSelection?,
    ): DomainResult<CrossServerEpisodeCandidate> {
        val sourceContext = when (val result = resolveSourceContext(sourceDetail, selectedEpisodeRef)) {
            is DomainResult.Success -> result.value
            is DomainResult.Failure -> return result
        }
        val preferredAudioLanguage = effectivePreferredAudioLanguage()
        return DomainResult.Success(
            evaluateMatchWithContext(
                sourceContext = sourceContext,
                selectedEpisodeRef = selectedEpisodeRef,
                match = match,
                currentSources = currentSources,
                currentUserSelection = currentUserSelection,
                preferredAudioLanguage = preferredAudioLanguage,
            ),
        )
    }

    private fun resolveSourceContext(
        sourceDetail: MediaDetail,
        selectedEpisodeRef: MediaRef,
    ): DomainResult<SourceEvaluationContext> {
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
        return DomainResult.Success(
            SourceEvaluationContext(
                sourceType = sourceDetail.type,
                seasonNumber = seasonNumber,
                episodeNumber = episodeNumber,
            ),
        )
    }

    private suspend fun evaluateMatchWithContext(
        sourceContext: SourceEvaluationContext,
        selectedEpisodeRef: MediaRef,
        match: MediaMatch,
        currentSources: List<PlayerMediaSource>,
        currentUserSelection: UserTrackSelection?,
        preferredAudioLanguage: String?,
    ): CrossServerEpisodeCandidate = when {
        match.isCurrentServer -> CrossServerEpisodeCandidate(
            match = match,
            episodeRef = selectedEpisodeRef,
            seasonNumber = sourceContext.seasonNumber,
            episodeNumber = sourceContext.episodeNumber,
            availability = CrossServerEpisodeAvailability.CurrentServer(
                selectBestEpisodeQuality(
                    sources = currentSources,
                    userSelection = currentUserSelection,
                    preferredAudioLanguage = preferredAudioLanguage,
                ),
            ),
        )
        sourceContext.sourceType == MediaType.Series -> evaluateOtherServer(
            match = match,
            seasonNumber = requireNotNull(sourceContext.seasonNumber),
            episodeNumber = requireNotNull(sourceContext.episodeNumber),
            preferredAudioLanguage = preferredAudioLanguage,
        )
        else -> evaluateDirectMedia(match, preferredAudioLanguage)
    }

    private data class SourceEvaluationContext(
        val sourceType: MediaType,
        val seasonNumber: Int?,
        val episodeNumber: Int?,
    )

    private suspend fun evaluateDirectMedia(
        match: MediaMatch,
        preferredAudioLanguage: String?,
    ): CrossServerEpisodeCandidate {
        val selection = when (val result = trackSelectionRepository.get(match.ref)) {
            is DomainResult.Success -> result.value
            is DomainResult.Failure -> return unavailable(
                match = match,
                seasonNumber = null,
                episodeNumber = null,
                reason = result.error.toUnavailableReason(),
                episodeRef = match.ref,
            )
        }
        return when (val result = playbackUseCase.resolvePlayback(match.ref)) {
            is DomainResult.Success -> result.value.toCandidate(match, match.ref, null, selection, preferredAudioLanguage)
            is DomainResult.Failure -> unavailable(
                match = match,
                seasonNumber = null,
                episodeNumber = null,
                reason = result.error.toUnavailableReason(),
                episodeRef = match.ref,
            )
        }
    }

    private suspend fun evaluateOtherServer(
        match: MediaMatch,
        seasonNumber: Int,
        episodeNumber: Int,
        preferredAudioLanguage: String?,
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
        val selection = when (val result = trackSelectionRepository.get(episodeRef)) {
            is DomainResult.Success -> result.value
            is DomainResult.Failure -> return unavailable(
                match,
                seasonNumber,
                episodeNumber,
                result.error.toUnavailableReason(),
                episodeRef,
            )
        }
        return when (val result = playbackUseCase.resolvePlayback(episodeRef)) {
            is DomainResult.Success -> result.value.toCandidate(
                match,
                episodeRef,
                episode,
                selection,
                preferredAudioLanguage,
            )
            is DomainResult.Failure -> unavailable(
                match,
                seasonNumber,
                episodeNumber,
                result.error.toUnavailableReason(),
                episodeRef,
            )
        }
    }

    private suspend fun effectivePreferredAudioLanguage(): String? =
        settingsStore.readString(PlaybackLanguageSettings.preferredAudioLanguageKey)
            ?.takeIf { it.isNotBlank() }
            ?: systemLanguageProvider.currentLanguageTag()?.takeIf { it.isNotBlank() }
}

private fun PlayerMedia.toCandidate(
    match: MediaMatch,
    episodeRef: MediaRef,
    episode: EpisodeSummary?,
    userSelection: UserTrackSelection?,
    preferredAudioLanguage: String?,
): CrossServerEpisodeCandidate {
    val quality = selectBestEpisodeQuality(sources, userSelection, preferredAudioLanguage)
    return CrossServerEpisodeCandidate(
        match = match,
        episodeRef = episodeRef,
        seasonNumber = episode?.seasonNumber,
        episodeNumber = episode?.episodeNumber,
        availability = quality?.let(CrossServerEpisodeAvailability::Available)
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

private fun DomainError.toUnavailableReason(): CrossServerEpisodeUnavailableReason = when (this) {
    is DomainError.Unauthorized,
    is PlaybackError.AuthenticationExpired,
    is PlaybackError.MissingSession,
    -> CrossServerEpisodeUnavailableReason.Authentication(message)
    is PlaybackError.NetworkFailure -> CrossServerEpisodeUnavailableReason.Network(message)
    // 403：服务器拒绝了这次请求，重新登录不会改变结果，归为响应类而非认证类原因。
    is DomainError.PermissionDenied,
    is PlaybackError.ResponseFailure,
    -> CrossServerEpisodeUnavailableReason.Response(message)
    is PlaybackError.ResolverFailure,
    is PlaybackError.StorageFailure,
    is PlaybackError.ReporterUnsupported,
    is DomainError.ExternalFailure,
    is DomainError.NetworkFailure,
    is DomainError.ResponseFailure,
    is DomainError.StorageFailure,
    is DomainError.NotFound,
    is DomainError.Unsupported,
    is DomainError.Validation,
    -> CrossServerEpisodeUnavailableReason.Server(message)
}
