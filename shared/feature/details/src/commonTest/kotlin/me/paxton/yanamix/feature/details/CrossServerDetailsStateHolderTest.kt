package me.paxton.yanamix.feature.details

import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.data.aggregation.EvaluateCrossServerEpisodeCopiesUseCase
import me.paxton.yanamix.data.aggregation.FindSameMediaAcrossServersUseCase
import me.paxton.yanamix.data.aggregation.ServerPartitionUpdate
import me.paxton.yanamix.data.media.MediaUserDataUseCase
import me.paxton.yanamix.data.playback.PlaybackPrepareRequest
import me.paxton.yanamix.data.playback.PlaybackProgressReason
import me.paxton.yanamix.data.playback.PlaybackUseCase
import me.paxton.yanamix.data.playback.PreparedPlayback
import me.paxton.yanamix.data.playback.ResolvePlaybackTargetUseCase
import me.paxton.yanamix.domain.aggregation.CrossServerEpisodeAvailability
import me.paxton.yanamix.domain.aggregation.CrossServerEpisodeCandidate
import me.paxton.yanamix.domain.aggregation.CrossServerEpisodeEvaluation
import me.paxton.yanamix.domain.aggregation.CrossServerEpisodeUnavailableReason
import me.paxton.yanamix.domain.aggregation.EpisodeMediaDelivery
import me.paxton.yanamix.domain.aggregation.EpisodeQualitySummary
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
import me.paxton.yanamix.domain.playback.PlaybackSessionRef
import me.paxton.yanamix.domain.playback.UserTrackSelection
import me.paxton.yanamix.domain.repository.DataChangeBus
import me.paxton.yanamix.domain.repository.DataChangeEvent
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.domain.repository.TrackSelectionRepository
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.domain.settings.CrossServerRecommendationPreferences
import me.paxton.yanamix.domain.settings.CrossServerRecommendationPreset
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.SelectedTrackState

@OptIn(ExperimentalCoroutinesApi::class)
class CrossServerDetailsStateHolderTest {
    private val currentServerId = ServerId("current")
    private val otherServerId = ServerId("other")
    private val seriesRef = MediaRef(currentServerId, MediaId("series"))
    private val episodeOneRef = MediaRef(currentServerId, MediaId("e1"))
    private val episodeTwoRef = MediaRef(currentServerId, MediaId("e2"))
    private val matches = listOf(
        match(seriesRef, "Current", current = true),
        match(MediaRef(otherServerId, MediaId("other-series")), "Other"),
    )

    @Test
    fun evaluationUpdatesOnlyCrossServerDisplayState() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val evaluator = GateEvaluator()
        val holder = holder(scope, evaluator)
        scope.runCurrent()

        val checkingContent = assertIs<DetailsUiState.Content>(holder.state.value)
        val playbackTargetBefore = checkingContent.playbackTargetRef
        val selectedTracksBefore = checkingContent.selectedTracks
        assertEquals(episodeOneRef, playbackTargetBefore)
        assertNull(checkingContent.selectedEpisodeRef)
        assertEquals(episodeOneRef, evaluator.requestedRefs.single())
        assertEquals(1, evaluator.receivedCurrentSources.getValue(episodeOneRef).size)

        evaluator.complete(episodeOneRef, evaluation(episodeOneRef, recommended = true))
        scope.advanceUntilIdle()

        val content = assertIs<DetailsUiState.Content>(holder.state.value)
        val ready = assertIs<CrossServerMatchState.Ready>(content.crossServer)
        assertEquals(episodeOneRef, assertIs<CrossServerEpisodeEvaluationState.Ready>(ready.episodeEvaluation).evaluation.sourceEpisodeRef)
        assertEquals(playbackTargetBefore, content.playbackTargetRef)
        assertEquals(selectedTracksBefore, content.selectedTracks)
    }

    @Test
    fun selectingAnotherEpisodeRejectsCancellationResistantOldResultBySourceIdentity() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val evaluator = GateEvaluator()
        val holder = holder(scope, evaluator)
        scope.runCurrent()
        assertEquals(listOf(episodeOneRef), evaluator.requestedRefs)

        holder.selectEpisode(episodeTwoRef)
        scope.runCurrent()
        assertEquals(listOf(episodeOneRef, episodeTwoRef), evaluator.requestedRefs)

        evaluator.complete(episodeTwoRef, evaluation(episodeTwoRef, recommended = false))
        scope.runCurrent()
        evaluator.complete(episodeOneRef, evaluation(episodeOneRef, recommended = true))
        scope.advanceUntilIdle()

        val content = assertIs<DetailsUiState.Content>(holder.state.value)
        val ready = assertIs<CrossServerMatchState.Ready>(content.crossServer)
        val applied = assertIs<CrossServerEpisodeEvaluationState.Ready>(ready.episodeEvaluation).evaluation
        assertEquals(episodeTwoRef, applied.sourceEpisodeRef)
        assertEquals(episodeTwoRef, content.playbackTargetRef)
        assertEquals(episodeTwoRef, content.selectedEpisodeRef)
        assertNull(applied.recommendedServerId)
    }

    @Test
    fun movieUsesCurrentMediaRefForDisplayEvaluationOnly() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val evaluator = GateEvaluator()
        val movieRef = MediaRef(currentServerId, MediaId("movie"))
        val movieMatches = listOf(
            match(movieRef, "Current movie", current = true),
            match(MediaRef(otherServerId, MediaId("other-movie")), "Other movie"),
        )
        val holder = DetailsStateHolder(
            mediaRepo = FakeMediaRepository(MediaDetail(movieRef, "Movie", MediaType.Movie)),
            playbackUseCase = ReadOnlyPlaybackUseCase(),
            resolvePlaybackTargetUseCase = ResolveTarget(movieRef),
            trackSelectionRepository = EmptyTrackSelectionRepository(),
            mediaUserDataUseCase = NoOpMediaUserDataUseCase(),
            dataChangeBus = EmptyDataChangeBus(),
            ref = movieRef,
            scope = scope,
            aggregationEnabled = true,
            findSameMediaAcrossServersUseCase = FindMatches(movieMatches),
            evaluateCrossServerEpisodeCopiesUseCase = evaluator,
        )
        scope.runCurrent()

        val checking = assertIs<DetailsUiState.Content>(holder.state.value)
        assertEquals(movieRef, evaluator.requestedRefs.single())
        assertEquals(movieRef, checking.playbackTargetRef)
        assertIs<CrossServerEpisodeEvaluationState.Checking>(
            assertIs<CrossServerMatchState.Ready>(checking.crossServer).episodeEvaluation,
        )
    }

    @Test
    fun evaluationWithoutAvailableCandidateDoesNotInventRecommendation() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val evaluator = GateEvaluator()
        val holder = holder(scope, evaluator)
        scope.runCurrent()

        evaluator.complete(episodeOneRef, evaluation(episodeOneRef, recommended = false))
        scope.advanceUntilIdle()

        val content = assertIs<DetailsUiState.Content>(holder.state.value)
        val ready = assertIs<CrossServerMatchState.Ready>(content.crossServer)
        val applied = assertIs<CrossServerEpisodeEvaluationState.Ready>(ready.episodeEvaluation).evaluation
        assertNull(applied.recommendedServerId)
        assertNull(applied.recommendedEpisodeRef)
        assertNull(applied.recommendationReason)
    }

    @Test
    fun evaluationWaitsForCurrentTrackPreviewToReachTerminalState() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val evaluator = GateEvaluator()
        val playback = GatePlaybackUseCase()
        DetailsStateHolder(
            mediaRepo = FakeMediaRepository(seriesDetail()),
            playbackUseCase = playback,
            resolvePlaybackTargetUseCase = ResolveTarget(episodeOneRef),
            trackSelectionRepository = EmptyTrackSelectionRepository(),
            mediaUserDataUseCase = NoOpMediaUserDataUseCase(),
            dataChangeBus = EmptyDataChangeBus(),
            ref = seriesRef,
            scope = scope,
            aggregationEnabled = true,
            findSameMediaAcrossServersUseCase = FindMatches(matches),
            evaluateCrossServerEpisodeCopiesUseCase = evaluator,
        )
        scope.runCurrent()

        assertEquals(emptyList(), evaluator.requestedRefs)

        playback.complete(episodeOneRef)
        scope.runCurrent()
        assertEquals(listOf(episodeOneRef), evaluator.requestedRefs)
    }

    @Test
    fun preferenceChangeReranksReadyCandidatesWithoutEvaluatingAgain() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val evaluator = GateEvaluator()
        val preferences = MutableStateFlow(CrossServerRecommendationPreferences())
        val holder = holder(scope, evaluator, preferences)
        scope.runCurrent()
        evaluator.complete(episodeOneRef, rankableEvaluation(episodeOneRef))
        scope.runCurrent()

        preferences.value = CrossServerRecommendationPreferences(
            basicPreset = CrossServerRecommendationPreset.DirectPlayback,
        )
        scope.runCurrent()

        val content = assertIs<DetailsUiState.Content>(holder.state.value)
        val ready = assertIs<CrossServerMatchState.Ready>(content.crossServer)
        val evaluation = assertIs<CrossServerEpisodeEvaluationState.Ready>(ready.episodeEvaluation).evaluation
        assertEquals(otherServerId, evaluation.recommendedServerId)
        assertEquals(listOf(episodeOneRef), evaluator.requestedRefs)
    }

    @Test
    fun externalFailureStaysLoadingUntilAutomaticSingleServerRetrySucceeds() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val retryingMatches = RetryingFindMatches(matches)
        val holder = DetailsStateHolder(
            mediaRepo = FakeMediaRepository(seriesDetail()),
            playbackUseCase = ReadOnlyPlaybackUseCase(),
            resolvePlaybackTargetUseCase = ResolveTarget(episodeOneRef),
            trackSelectionRepository = EmptyTrackSelectionRepository(),
            mediaUserDataUseCase = NoOpMediaUserDataUseCase(),
            dataChangeBus = EmptyDataChangeBus(),
            ref = seriesRef,
            scope = scope,
            aggregationEnabled = true,
            findSameMediaAcrossServersUseCase = retryingMatches,
        )
        scope.runCurrent()

        val loadingReady = assertIs<CrossServerMatchState.Ready>(
            assertIs<DetailsUiState.Content>(holder.state.value).crossServer,
        )
        assertEquals(PartitionStatus.Loading, loadingReady.partitioned.partitions[1].status)
        assertEquals(0, retryingMatches.partitionCalls)

        scope.advanceUntilIdle()

        val completedReady = assertIs<CrossServerMatchState.Ready>(
            assertIs<DetailsUiState.Content>(holder.state.value).crossServer,
        )
        assertEquals(PartitionStatus.Success, completedReady.partitioned.partitions[1].status)
        assertEquals(1, retryingMatches.partitionCalls)
    }

    @Test
    fun manualRetryOfMissingEpisodeReevaluatesTheSameSeriesMatch() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val evaluator = GateEvaluator()
        val finder = GatePartitionFindMatches(
            initial = ServerPartitioned(
                matches.map { match -> ServerPartition(match.server, listOf(match), PartitionStatus.Success) },
            ),
            retryResult = ServerPartition(matches[1].server, listOf(matches[1]), PartitionStatus.Success),
        )
        val holder = holder(scope, evaluator, finder = finder)
        scope.runCurrent()
        evaluator.complete(episodeOneRef, missingEvaluation(episodeOneRef))
        scope.runCurrent()

        val missingReady = assertIs<CrossServerMatchState.Ready>(
            assertIs<DetailsUiState.Content>(holder.state.value).crossServer,
        )
        assertEquals(
            CrossServerCardState.Missing,
            missingReady.partitioned.partitions[1].crossServerCardState(missingReady.episodeEvaluation),
        )

        holder.retryCrossServerPartition(matches[1].server)
        scope.runCurrent()
        finder.complete()
        scope.runCurrent()

        assertEquals(
            listOf(currentServerId, otherServerId),
            evaluator.receivedSeriesMatchServerIds.last(),
        )
    }

    @Test
    fun manualRetryOfNotFoundStartsEvaluationWhenTheServerBecomesAMatch() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val evaluator = GateEvaluator()
        val finder = GatePartitionFindMatches(
            initial = ServerPartitioned(
                listOf(
                    ServerPartition(matches[0].server, listOf(matches[0]), PartitionStatus.Success),
                    ServerPartition(matches[1].server, emptyList(), PartitionStatus.Success),
                ),
            ),
            retryResult = ServerPartition(matches[1].server, listOf(matches[1]), PartitionStatus.Success),
        )
        val holder = holder(scope, evaluator, finder = finder)
        scope.runCurrent()
        assertEquals(listOf(currentServerId), evaluator.receivedSeriesMatchServerIds.single())

        holder.retryCrossServerPartition(matches[1].server)
        scope.runCurrent()
        finder.complete()
        scope.runCurrent()

        assertEquals(
            listOf(currentServerId, otherServerId),
            evaluator.receivedSeriesMatchServerIds.last(),
        )
    }

    @Test
    fun crossServerPartitionsGroupNonMatchesByStateWhilePreservingServerOrder() {
        val loadingA = ServerProfile(ServerId("loading-a"), "Loading A", "https://loading-a.invalid")
        val loadingB = ServerProfile(ServerId("loading-b"), "Loading B", "https://loading-b.invalid")
        val degradedA = ServerProfile(ServerId("degraded-a"), "Degraded A", "https://degraded-a.invalid")
        val degradedB = ServerProfile(ServerId("degraded-b"), "Degraded B", "https://degraded-b.invalid")
        val notFoundA = serverA()
        val notFoundB = ServerProfile(ServerId("not-found-b"), "Not found B", "https://missing-b.invalid")
        val missingServer = ServerProfile(ServerId("missing"), "Missing", "https://missing-episode.invalid")
        val missingMatch = match(MediaRef(missingServer.id, MediaId("missing-series")), "Missing")
        val degradedMatch = match(MediaRef(degradedA.id, MediaId("stale-match")), "Degraded A")
        val partitions = listOf(
            ServerPartition(notFoundA, emptyList(), PartitionStatus.Success),
            ServerPartition(
                degradedA,
                listOf(degradedMatch),
                PartitionStatus.Degraded(DomainError.ExternalFailure("offline")),
            ),
            ServerPartition(matches[0].server, listOf(matches[0]), PartitionStatus.Success),
            ServerPartition(loadingA, emptyList(), PartitionStatus.Loading),
            ServerPartition(missingServer, listOf(missingMatch), PartitionStatus.Success),
            ServerPartition(notFoundB, emptyList(), PartitionStatus.Success),
            ServerPartition(matches[1].server, listOf(matches[1]), PartitionStatus.Success),
            ServerPartition(
                degradedB,
                emptyList(),
                PartitionStatus.Degraded(DomainError.ExternalFailure("timeout")),
            ),
            ServerPartition(loadingB, emptyList(), PartitionStatus.Loading),
        )
        val evaluationState = CrossServerEpisodeEvaluationState.Ready(
            CrossServerEpisodeEvaluation(
                sourceEpisodeRef = episodeOneRef,
                candidates = listOf(
                    CrossServerEpisodeCandidate(
                        match = missingMatch,
                        episodeRef = null,
                        seasonNumber = 1,
                        episodeNumber = 1,
                        availability = CrossServerEpisodeAvailability.Unavailable(
                            CrossServerEpisodeUnavailableReason.MissingEpisode,
                        ),
                    ),
                ),
            ),
        )
        val ordered = partitions.stableOrderByCrossServerCardState(evaluationState)

        assertEquals(
            listOf(
                currentServerId,
                otherServerId,
                loadingA.id,
                loadingB.id,
                missingServer.id,
                degradedA.id,
                degradedB.id,
                notFoundA.id,
                notFoundB.id,
            ),
            ordered.map { it.server.id },
        )
    }

    @Test
    fun crossServerPartitionGroupingKeepsEmptyAndAllMatchInputsStable() {
        assertEquals(emptyList(), emptyList<ServerPartition<MediaMatch>>().stableOrderByCrossServerCardState())

        val allMatches = matches.map { match ->
            ServerPartition(match.server, listOf(match), PartitionStatus.Success)
        }
        assertEquals(allMatches, allMatches.stableOrderByCrossServerCardState())
    }

    @Test
    fun episodeEvaluationStatesProjectToLoadingMissingAndDegraded() {
        val partition = ServerPartition(matches[1].server, listOf(matches[1]), PartitionStatus.Success)
        assertEquals(
            CrossServerCardState.Loading,
            partition.crossServerCardState(
                CrossServerEpisodeEvaluationState.Checking(episodeOneRef, seasonNumber = 1, episodeNumber = 1),
            ),
        )
        assertEquals(
            CrossServerCardState.Missing,
            partition.crossServerCardState(
                CrossServerEpisodeEvaluationState.Ready(
                    CrossServerEpisodeEvaluation(
                        sourceEpisodeRef = episodeOneRef,
                        candidates = listOf(
                            CrossServerEpisodeCandidate(
                                match = matches[1],
                                episodeRef = null,
                                seasonNumber = 1,
                                episodeNumber = 1,
                                availability = CrossServerEpisodeAvailability.Unavailable(
                                    CrossServerEpisodeUnavailableReason.MissingEpisode,
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )
        assertEquals(
            CrossServerCardState.Degraded,
            partition.crossServerCardState(
                CrossServerEpisodeEvaluationState.Ready(
                    CrossServerEpisodeEvaluation(
                        sourceEpisodeRef = episodeOneRef,
                        candidates = listOf(
                            CrossServerEpisodeCandidate(
                                match = matches[1],
                                episodeRef = null,
                                seasonNumber = 1,
                                episodeNumber = 1,
                                availability = CrossServerEpisodeAvailability.Unavailable(
                                    CrossServerEpisodeUnavailableReason.Network("offline"),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )
    }

    private fun holder(
        scope: TestScope,
        evaluator: EvaluateCrossServerEpisodeCopiesUseCase,
        preferences: MutableStateFlow<CrossServerRecommendationPreferences>? = null,
        finder: FindSameMediaAcrossServersUseCase = FindMatches(matches),
    ) = DetailsStateHolder(
        mediaRepo = FakeMediaRepository(seriesDetail()),
        playbackUseCase = ReadOnlyPlaybackUseCase(),
        resolvePlaybackTargetUseCase = ResolveTarget(episodeOneRef),
        trackSelectionRepository = EmptyTrackSelectionRepository(),
        mediaUserDataUseCase = NoOpMediaUserDataUseCase(),
        dataChangeBus = EmptyDataChangeBus(),
        ref = seriesRef,
        scope = scope,
        aggregationEnabled = true,
        findSameMediaAcrossServersUseCase = finder,
        evaluateCrossServerEpisodeCopiesUseCase = evaluator,
        recommendationPreferences = preferences,
    )

    private fun seriesDetail() = MediaDetail(
        ref = seriesRef,
        title = "Series",
        type = MediaType.Series,
        seasons = listOf(SeasonSummary(MediaId("s1"), "Season 1", seasonNumber = 1)),
        episodes = listOf(
            EpisodeSummary(MediaId("e1"), "Episode 1", seasonNumber = 1, episodeNumber = 1),
            EpisodeSummary(MediaId("e2"), "Episode 2", seasonNumber = 1, episodeNumber = 2),
        ),
    )

    private fun evaluation(source: MediaRef, recommended: Boolean): CrossServerEpisodeEvaluation {
        val otherEpisode = MediaRef(otherServerId, MediaId("other-${source.mediaId.value}"))
        return CrossServerEpisodeEvaluation(
            sourceEpisodeRef = source,
            candidates = matches.map { match ->
                CrossServerEpisodeCandidate(
                    match = match,
                    episodeRef = if (match.isCurrentServer) source else otherEpisode,
                    seasonNumber = 1,
                    episodeNumber = if (source == episodeOneRef) 1 else 2,
                    availability = if (match.isCurrentServer) {
                        CrossServerEpisodeAvailability.CurrentServer(null)
                    } else {
                        CrossServerEpisodeAvailability.Unavailable(
                            me.paxton.yanamix.domain.aggregation.CrossServerEpisodeUnavailableReason.NoMediaSource,
                        )
                    },
                )
            },
            recommendedServerId = otherServerId.takeIf { recommended },
            recommendedEpisodeRef = otherEpisode.takeIf { recommended },
            recommendationReason = me.paxton.yanamix.domain.aggregation.EpisodeRecommendationReason.OnlyAvailable.takeIf { recommended },
        )
    }

    private fun missingEvaluation(source: MediaRef): CrossServerEpisodeEvaluation = CrossServerEpisodeEvaluation(
        sourceEpisodeRef = source,
        candidates = listOf(
            CrossServerEpisodeCandidate(
                match = matches[0],
                episodeRef = source,
                seasonNumber = 1,
                episodeNumber = 1,
                availability = CrossServerEpisodeAvailability.CurrentServer(null),
            ),
            CrossServerEpisodeCandidate(
                match = matches[1],
                episodeRef = null,
                seasonNumber = 1,
                episodeNumber = 1,
                availability = CrossServerEpisodeAvailability.Unavailable(
                    CrossServerEpisodeUnavailableReason.MissingEpisode,
                ),
            ),
        ),
    )

    private fun rankableEvaluation(source: MediaRef): CrossServerEpisodeEvaluation {
        val otherEpisode = MediaRef(otherServerId, MediaId("other-${source.mediaId.value}"))
        return CrossServerEpisodeEvaluation(
            sourceEpisodeRef = source,
            candidates = listOf(
                CrossServerEpisodeCandidate(
                    match = matches[0],
                    episodeRef = source,
                    seasonNumber = 1,
                    episodeNumber = 1,
                    availability = CrossServerEpisodeAvailability.CurrentServer(
                        EpisodeQualitySummary(
                            sourceId = "current",
                            delivery = EpisodeMediaDelivery.Transcoded,
                            width = 3840,
                            height = 2160,
                        ),
                    ),
                ),
                CrossServerEpisodeCandidate(
                    match = matches[1],
                    episodeRef = otherEpisode,
                    seasonNumber = 1,
                    episodeNumber = 1,
                    availability = CrossServerEpisodeAvailability.Available(
                        EpisodeQualitySummary(
                            sourceId = "other",
                            delivery = EpisodeMediaDelivery.Direct,
                            width = 1920,
                            height = 1080,
                        ),
                    ),
                ),
            ),
        )
    }

    private fun match(ref: MediaRef, name: String, current: Boolean = false): MediaMatch = MediaMatch(
        ref = ref,
        server = ServerProfile(ref.serverId, name, "https://example.invalid"),
        item = MediaItem(ref, "Series", MediaType.Series),
        confidence = MatchConfidence.Strong,
        isCurrentServer = current,
    )

    private fun serverA() = ServerProfile(ServerId("not-found"), "Not found", "https://missing.invalid")

    private class GateEvaluator : EvaluateCrossServerEpisodeCopiesUseCase {
        val requestedRefs = mutableListOf<MediaRef>()
        val receivedCurrentSources = mutableMapOf<MediaRef, List<PlayerMediaSource>>()
        val receivedSeriesMatchServerIds = mutableListOf<List<ServerId>>()
        private val continuations = mutableMapOf<MediaRef, Continuation<DomainResult<CrossServerEpisodeEvaluation>>>()

        override suspend fun evaluate(
            currentSeriesRef: MediaRef,
            selectedEpisodeRef: MediaRef,
            seriesMatches: List<MediaMatch>,
            currentSources: List<PlayerMediaSource>,
            currentUserSelection: UserTrackSelection?,
            preferences: CrossServerRecommendationPreferences,
        ): DomainResult<CrossServerEpisodeEvaluation> {
            requestedRefs += selectedEpisodeRef
            receivedCurrentSources[selectedEpisodeRef] = currentSources
            receivedSeriesMatchServerIds += seriesMatches.map { it.server.id }
            // suspendCoroutine 不注册取消处理：旧请求即使 job 已取消仍可返回，用于验证 identity 门禁本身。
            return suspendCoroutine { continuation -> continuations[selectedEpisodeRef] = continuation }
        }

        fun complete(ref: MediaRef, evaluation: CrossServerEpisodeEvaluation) {
            continuations.getValue(ref).resume(DomainResult.Success(evaluation))
        }
    }

    private class GatePartitionFindMatches(
        private val initial: ServerPartitioned<MediaMatch>,
        private val retryResult: ServerPartition<MediaMatch>,
    ) : FindSameMediaAcrossServersUseCase {
        private var continuation: Continuation<ServerPartition<MediaMatch>>? = null

        override fun findSameMedia(currentDetail: MediaDetail) = flowOf(
            DomainResult.Success(ServerPartitionUpdate.Initialized(initial)),
        )

        override suspend fun findSameMediaPartition(
            currentDetail: MediaDetail,
            server: ServerProfile,
        ): ServerPartition<MediaMatch> = suspendCoroutine { continuation = it }

        fun complete() {
            continuation!!.resume(retryResult)
        }
    }

    private class FindMatches(private val matches: List<MediaMatch>) : FindSameMediaAcrossServersUseCase {
        private val partitioned = ServerPartitioned(
            matches.map { match -> ServerPartition(match.server, listOf(match), PartitionStatus.Success) },
        )

        override fun findSameMedia(currentDetail: MediaDetail) = flowOf(
            DomainResult.Success(ServerPartitionUpdate.Initialized(partitioned)),
        )

        override suspend fun findSameMediaPartition(
            currentDetail: MediaDetail,
            server: ServerProfile,
        ): ServerPartition<MediaMatch> = partitioned.partitions.first { it.server.id == server.id }
    }

    private class RetryingFindMatches(private val matches: List<MediaMatch>) : FindSameMediaAcrossServersUseCase {
        var partitionCalls = 0

        override fun findSameMedia(currentDetail: MediaDetail) = flow {
            emit(
                DomainResult.Success(
                    ServerPartitionUpdate.Initialized(
                        ServerPartitioned(
                            listOf(
                                ServerPartition(matches[0].server, listOf(matches[0]), PartitionStatus.Success),
                                ServerPartition(matches[1].server, emptyList(), PartitionStatus.Loading),
                            ),
                        ),
                    ),
                ),
            )
            emit(
                DomainResult.Success(
                    ServerPartitionUpdate.Updated(
                        ServerPartition<MediaMatch>(
                            matches[1].server,
                            emptyList(),
                            PartitionStatus.Degraded(DomainError.ExternalFailure("offline")),
                        ),
                    ),
                ),
            )
        }

        override suspend fun findSameMediaPartition(
            currentDetail: MediaDetail,
            server: ServerProfile,
        ): ServerPartition<MediaMatch> {
            partitionCalls++
            return ServerPartition(server, listOf(matches[1]), PartitionStatus.Success)
        }
    }

    private class ResolveTarget(private val target: MediaRef) : ResolvePlaybackTargetUseCase {
        override suspend fun resolve(ref: MediaRef) = DomainResult.Success(target)
        override fun resolve(detail: MediaDetail, seriesRef: MediaRef) = target
    }

    private class FakeMediaRepository(private val detail: MediaDetail) : MediaRepository {
        override suspend fun libraries(query: me.paxton.yanamix.domain.media.LibraryQuery) = error("not needed")
        override suspend fun latest(query: me.paxton.yanamix.domain.media.MediaQuery) = error("not needed")
        override suspend fun browse(query: me.paxton.yanamix.domain.media.MediaQuery) = error("not needed")
        override suspend fun genres(query: me.paxton.yanamix.domain.media.GenreQuery) = error("not needed")
        override suspend fun search(query: me.paxton.yanamix.domain.media.SearchQuery) = error("not needed")
        override suspend fun details(ref: MediaRef) = DomainResult.Success(detail)
        override suspend fun personDetails(ref: me.paxton.yanamix.domain.id.PersonRef) = error("not needed")
        override suspend fun setFavorite(ref: MediaRef, favorite: Boolean) = DomainResult.Success(Unit)
    }

    private class ReadOnlyPlaybackUseCase : PlaybackUseCase {
        override suspend fun resolvePlayback(ref: MediaRef): DomainResult<PlayerMedia> {
            val tracks = PlayerTracks()
            return DomainResult.Success(
                PlayerMedia(
                    id = ref.mediaId.value,
                    tracks = tracks,
                    sources = listOf(PlayerMediaSource(
                            id = "source",
                            uri = "fake://media",
                            tracks = tracks,
                            selectedTracks = SelectedTrackState(sourceId = "source"),
                        )),
                ),
            )
        }
        override suspend fun prepare(request: PlaybackPrepareRequest): DomainResult<PreparedPlayback> = error("evaluation must not prepare playback")
        override suspend fun reportStarted(session: PlaybackSessionRef, position: kotlin.time.Duration) = error("not needed")
        override suspend fun reportProgress(session: PlaybackSessionRef, position: kotlin.time.Duration, reason: PlaybackProgressReason, isPaused: Boolean) = error("not needed")
        override suspend fun reportCompleted(session: PlaybackSessionRef, position: kotlin.time.Duration) = error("not needed")
        override suspend fun reportStopped(session: PlaybackSessionRef, position: kotlin.time.Duration) = error("not needed")
        override suspend fun close(session: PlaybackSessionRef) = error("not needed")
    }

    private class GatePlaybackUseCase : PlaybackUseCase {
        private val continuations = mutableMapOf<MediaRef, Continuation<DomainResult<PlayerMedia>>>()

        override suspend fun resolvePlayback(ref: MediaRef): DomainResult<PlayerMedia> =
            suspendCoroutine { continuation -> continuations[ref] = continuation }

        fun complete(ref: MediaRef) {
            val tracks = PlayerTracks()
            continuations.getValue(ref).resume(
                DomainResult.Success(
                    PlayerMedia(
                        id = ref.mediaId.value,
                        tracks = tracks,
                        sources = listOf(
                            PlayerMediaSource(
                                id = "source",
                                uri = "fake://media",
                                tracks = tracks,
                                selectedTracks = SelectedTrackState(sourceId = "source"),
                            ),
                        ),
                    ),
                ),
            )
        }

        override suspend fun prepare(request: PlaybackPrepareRequest): DomainResult<PreparedPlayback> = error("not needed")
        override suspend fun reportStarted(session: PlaybackSessionRef, position: kotlin.time.Duration) = error("not needed")
        override suspend fun reportProgress(session: PlaybackSessionRef, position: kotlin.time.Duration, reason: PlaybackProgressReason, isPaused: Boolean) = error("not needed")
        override suspend fun reportCompleted(session: PlaybackSessionRef, position: kotlin.time.Duration) = error("not needed")
        override suspend fun reportStopped(session: PlaybackSessionRef, position: kotlin.time.Duration) = error("not needed")
        override suspend fun close(session: PlaybackSessionRef) = error("not needed")
    }

    private class EmptyTrackSelectionRepository : TrackSelectionRepository {
        override suspend fun get(ref: MediaRef) = DomainResult.Success<UserTrackSelection?>(null)
        override suspend fun set(ref: MediaRef, selection: UserTrackSelection) = DomainResult.Success(Unit)
        override fun observe(ref: MediaRef): Flow<UserTrackSelection?> = flowOf(null)
    }

    private class NoOpMediaUserDataUseCase : MediaUserDataUseCase {
        override suspend fun markWatched(ref: MediaRef) = DomainResult.Success(Unit)
        override suspend fun markUnwatched(ref: MediaRef) = DomainResult.Success(Unit)
    }

    private class EmptyDataChangeBus : DataChangeBus {
        private val mutableEvents = MutableSharedFlow<DataChangeEvent>()
        override val events: SharedFlow<DataChangeEvent> = mutableEvents
        override fun emit(event: DataChangeEvent) = Unit
    }
}
