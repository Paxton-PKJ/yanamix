package me.paxton.yanamix.feature.details

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.data.aggregation.EvaluateCrossServerEpisodeCopiesUseCase
import me.paxton.yanamix.data.aggregation.FindSameMediaAcrossServersUseCase
import me.paxton.yanamix.data.aggregation.ServerPartitionUpdate
import me.paxton.yanamix.domain.aggregation.CrossServerEpisodeAvailability
import me.paxton.yanamix.domain.aggregation.CrossServerEpisodeCandidate
import me.paxton.yanamix.domain.aggregation.CrossServerEpisodeEvaluation
import me.paxton.yanamix.domain.aggregation.MediaMatch
import me.paxton.yanamix.domain.aggregation.MatchConfidence
import me.paxton.yanamix.domain.aggregation.PartitionStatus
import me.paxton.yanamix.domain.aggregation.ServerPartition
import me.paxton.yanamix.domain.aggregation.ServerPartitioned
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.EpisodeSummary
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.SeasonSummary
import me.paxton.yanamix.domain.playback.UserTrackSelection
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.domain.server.ServerType
import me.paxton.yanamix.domain.settings.CrossServerRecommendationPreferences
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource

@OptIn(ExperimentalCoroutinesApi::class)
class DetailsCrossServerCoordinatorTest {
    private val currentServer = ServerProfile(
        id = ServerId("srv-a"),
        name = "Server A",
        baseUrl = "https://a.example.test",
        type = ServerType.Emby,
        participatesInAggregation = true,
    )
    private val remoteServer = ServerProfile(
        id = ServerId("srv-b"),
        name = "Server B",
        baseUrl = "https://b.example.test",
        type = ServerType.Emby,
        participatesInAggregation = true,
    )
    private val seriesRef = MediaRef(currentServer.id, MediaId("series-1"))
    private val episodeOneRef = MediaRef(currentServer.id, MediaId("ep-1"))

    private fun baseContent(
        crossServer: CrossServerMatchState = CrossServerMatchState.Idle,
        trackPreviewState: TrackPreviewState = TrackPreviewState.Ready,
    ): DetailsUiState.Content {
        val detail = MediaDetail(
            ref = seriesRef,
            title = "Show",
            type = MediaType.Series,
            seasons = listOf(SeasonSummary(MediaId("s1"), "Season 1", seasonNumber = 1)),
            episodes = listOf(
                EpisodeSummary(MediaId("ep-1"), "Ep 1", seasonNumber = 1, episodeNumber = 1),
            ),
        )
        return DetailsUiState.Content(
            detail = detail,
            selectedSeasonNumber = 1,
            seasonEpisodes = detail.episodes,
            playbackTargetRef = episodeOneRef,
            trackPreviewState = trackPreviewState,
            crossServer = crossServer,
        )
    }

    @Test
    fun togglingAggregationOffCancelsInFlightLookupAndDiscardsLatePartitionUpdate() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val updates = MutableSharedFlow<DomainResult<ServerPartitionUpdate<MediaMatch>>>(extraBufferCapacity = 8)
        val aggregationEnabled = MutableStateFlow(true)
        val state = MutableStateFlow<DetailsUiState>(baseContent(CrossServerMatchState.Idle))
        var cancelled = false
        val useCase = object : FindSameMediaAcrossServersUseCase {
            override fun findSameMedia(currentDetail: MediaDetail): Flow<DomainResult<ServerPartitionUpdate<MediaMatch>>> =
                flow {
                    try {
                        updates.collect { emit(it) }
                    } finally {
                        cancelled = true
                    }
                }

            override suspend fun findSameMediaPartition(
                currentDetail: MediaDetail,
                server: ServerProfile,
            ): ServerPartition<MediaMatch> = error("unused")
        }

        val coordinator = DetailsCrossServerCoordinator(
            ref = seriesRef,
            scope = scope,
            state = state,
            aggregationEnabled = true,
            findSameMediaAcrossServersUseCase = useCase,
            aggregationEnabledState = aggregationEnabled,
        )
        coordinator.start()
        scope.runCurrent()

        coordinator.findSameMediaAcrossServers()
        scope.runCurrent()
        assertEquals(CrossServerMatchState.Loading, (state.value as DetailsUiState.Content).crossServer)

        // Toggle aggregation off while lookup is still collecting.
        aggregationEnabled.value = false
        scope.runCurrent()

        assertTrue(cancelled)
        assertEquals(CrossServerMatchState.Hidden, (state.value as DetailsUiState.Content).crossServer)

        // Late emission must not overwrite Hidden.
        updates.tryEmit(
            DomainResult.Success(
                ServerPartitionUpdate.Initialized(
                    ServerPartitioned(
                        listOf(
                            ServerPartition(currentServer, emptyList(), PartitionStatus.Success),
                            ServerPartition(remoteServer, emptyList(), PartitionStatus.Loading),
                        ),
                    ),
                ),
            ),
        )
        scope.advanceUntilIdle()
        assertEquals(CrossServerMatchState.Hidden, (state.value as DetailsUiState.Content).crossServer)
    }

    @Test
    fun staleGenerationPartitionRetryResultIsDiscardedAfterAggregationCycle() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val firstRetryGate = CompletableDeferred<ServerPartition<MediaMatch>>()
        val remoteRef = MediaRef(remoteServer.id, MediaId("remote-series"))
        val remoteMatch = MediaMatch(
            server = remoteServer,
            ref = remoteRef,
            item = MediaItem(remoteRef, "Show", MediaType.Series),
            confidence = MatchConfidence.Strong,
            isCurrentServer = false,
        )
        val initialPartitioned = ServerPartitioned<MediaMatch>(
            listOf(
                ServerPartition(currentServer, emptyList(), PartitionStatus.Success),
                ServerPartition(
                    remoteServer,
                    emptyList(),
                    PartitionStatus.Degraded(DomainError.NetworkFailure("timeout")),
                ),
            ),
        )
        val aggregationEnabled = MutableStateFlow(true)
        val state = MutableStateFlow<DetailsUiState>(
            baseContent(
                CrossServerMatchState.Ready(
                    partitioned = initialPartitioned,
                    singleServerFallback = false,
                ),
            ),
        )
        val useCase = object : FindSameMediaAcrossServersUseCase {
            override fun findSameMedia(currentDetail: MediaDetail): Flow<DomainResult<ServerPartitionUpdate<MediaMatch>>> =
                flow {
                    emit(DomainResult.Success(ServerPartitionUpdate.Initialized(initialPartitioned)))
                }

            override suspend fun findSameMediaPartition(
                currentDetail: MediaDetail,
                server: ServerProfile,
            ): ServerPartition<MediaMatch> = firstRetryGate.await()
        }

        val coordinator = DetailsCrossServerCoordinator(
            ref = seriesRef,
            scope = scope,
            state = state,
            aggregationEnabled = true,
            findSameMediaAcrossServersUseCase = useCase,
            aggregationEnabledState = aggregationEnabled,
        )
        coordinator.start()
        scope.runCurrent()

        coordinator.retryCrossServerPartition(remoteServer)
        scope.runCurrent()

        // Toggling aggregation off increments crossServerMatchesGeneration and cancels retries.
        aggregationEnabled.value = false
        scope.runCurrent()
        assertEquals(CrossServerMatchState.Hidden, (state.value as DetailsUiState.Content).crossServer)

        // Completing the stale retry gate must not resurrect Ready state.
        firstRetryGate.complete(ServerPartition(remoteServer, listOf(remoteMatch), PartitionStatus.Success))
        scope.advanceUntilIdle()
        assertEquals(CrossServerMatchState.Hidden, (state.value as DetailsUiState.Content).crossServer)
    }

    @Test
    fun cancelingEpisodeEvaluationsDiscardsLateIncrementalCandidate() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val evalGate = CompletableDeferred<DomainResult<CrossServerEpisodeCandidate>>()
        val remoteRef = MediaRef(remoteServer.id, MediaId("remote-series"))
        val remoteMatch = MediaMatch(
            server = remoteServer,
            ref = remoteRef,
            item = MediaItem(remoteRef, "Show", MediaType.Series),
            confidence = MatchConfidence.Strong,
            isCurrentServer = false,
        )
        val readyState = CrossServerMatchState.Ready(
            partitioned = ServerPartitioned(
                listOf(
                    ServerPartition(remoteServer, listOf(remoteMatch), PartitionStatus.Success),
                ),
            ),
            singleServerFallback = false,
        )
        val state = MutableStateFlow<DetailsUiState>(baseContent(readyState))
        val evaluator = object : EvaluateCrossServerEpisodeCopiesUseCase {
            override val supportsIncrementalEvaluation: Boolean = true

            override suspend fun evaluate(
                currentSeriesRef: MediaRef,
                selectedEpisodeRef: MediaRef,
                seriesMatches: List<MediaMatch>,
                currentSources: List<PlayerMediaSource>,
                currentUserSelection: UserTrackSelection?,
                preferences: CrossServerRecommendationPreferences,
            ): DomainResult<CrossServerEpisodeEvaluation> = error("unused")

            override suspend fun evaluateMatch(
                sourceDetail: MediaDetail,
                selectedEpisodeRef: MediaRef,
                match: MediaMatch,
                currentSources: List<PlayerMediaSource>,
                currentUserSelection: UserTrackSelection?,
            ): DomainResult<CrossServerEpisodeCandidate> = evalGate.await()

            override fun rerank(
                evaluation: CrossServerEpisodeEvaluation,
                preferences: CrossServerRecommendationPreferences,
            ): CrossServerEpisodeEvaluation = evaluation
        }

        val coordinator = DetailsCrossServerCoordinator(
            ref = seriesRef,
            scope = scope,
            state = state,
            aggregationEnabled = true,
            evaluateCrossServerEpisodeCopiesUseCase = evaluator,
        )
        coordinator.resolveEpisodeForCurrentTarget()
        scope.runCurrent()
        val checking = assertIs<CrossServerMatchState.Ready>((state.value as DetailsUiState.Content).crossServer)
        assertIs<CrossServerEpisodeEvaluationState.Checking>(checking.episodeEvaluation)

        coordinator.cancelEpisodeEvaluations()
        state.value = (state.value as DetailsUiState.Content).copy(
            crossServer = checking.copy(episodeEvaluation = CrossServerEpisodeEvaluationState.NotApplicable),
        )
        evalGate.complete(
            DomainResult.Success(
                CrossServerEpisodeCandidate(
                    match = remoteMatch,
                    episodeRef = null,
                    seasonNumber = 1,
                    episodeNumber = 1,
                    availability = CrossServerEpisodeAvailability.Unavailable(
                        me.paxton.yanamix.domain.aggregation.CrossServerEpisodeUnavailableReason.MissingEpisode,
                    ),
                ),
            ),
        )
        scope.advanceUntilIdle()

        val finalReady = assertIs<CrossServerMatchState.Ready>((state.value as DetailsUiState.Content).crossServer)
        assertEquals(CrossServerEpisodeEvaluationState.NotApplicable, finalReady.episodeEvaluation)
    }
}
