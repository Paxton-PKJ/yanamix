package me.paxton.yanamix.feature.details

import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.take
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
import me.paxton.yanamix.domain.repository.Resource
import me.paxton.yanamix.domain.repository.TrackSelectionRepository
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.domain.settings.CrossServerRecommendationPreferences
import me.paxton.yanamix.domain.settings.CrossServerRecommendationPreset
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerMediaDelivery
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.PlayerVideoTrack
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
        // 查找自 ADR-0055 起只由用户点击触发。
        holder.findSameMediaAcrossServers()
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
        val holder = DetailsStateHolder(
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
        // 查找自 ADR-0055 起只由用户点击触发；本例考察的是「匹配已就位、但选轨未到终态时评估不得开跑」，
        // 故必须先把 Ready 建起来，否则 Idle 本身就会让评估不发生、断言变成假绿。
        holder.findSameMediaAcrossServers()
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
        // 查找自 ADR-0055 起只由用户点击触发。单服务器失败后的自动退避重试**不受影响**：
        // 它是「已发起的这一趟查找」内部的事，本例正是钉这一点。
        holder.findSameMediaAcrossServers()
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

    // region ADR-0055：跨服判同改手动触发

    @Test
    fun crossServerLookupIsIdleOnEntryAndFansOutNothing() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val evaluator = GateEvaluator()
        val finder = CountingFindMatches(matches)
        // 刻意不走 holder(...) 辅助函数——它替调用方点了那一下（见其 KDoc）。本例正是要看「没人点」时的样子。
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
            findSameMediaAcrossServersUseCase = finder,
            evaluateCrossServerEpisodeCopiesUseCase = evaluator,
        )
        scope.advanceUntilIdle()

        val content = assertIs<DetailsUiState.Content>(holder.state.value)
        // Idle 而非 Loading：页面已经画完，卡片区只是一个按钮。
        assertEquals(CrossServerMatchState.Idle, content.crossServer)
        // 零扇出：这才是本 ADR 的全部目的。
        assertEquals(0, finder.findCalls)
        assertEquals(emptyList(), evaluator.requestedRefs)
    }

    @Test
    fun explicitLookupFansOutExactlyOnceEvenWhenClickedRepeatedly() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val evaluator = GateEvaluator()
        val finder = CountingFindMatches(matches)
        val holder = holderWithoutLookup(scope, evaluator, finder)
        scope.advanceUntilIdle()
        assertEquals(0, finder.findCalls)

        holder.findSameMediaAcrossServers()
        scope.runCurrent()
        assertIs<CrossServerMatchState.Ready>(
            assertIs<DetailsUiState.Content>(holder.state.value).crossServer,
        )
        assertEquals(1, finder.findCalls)

        // 连点：Loading / Ready 都提前返回，不得重复扇出（每次扇出都是「每台服务器各一次搜索」）。
        holder.findSameMediaAcrossServers()
        holder.findSameMediaAcrossServers()
        scope.advanceUntilIdle()
        assertEquals(1, finder.findCalls)
    }

    @Test
    fun manualRefreshKeepsTheLookupTheUserAlreadyAskedForInsteadOfFallingBackToTheButton() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val evaluator = GateEvaluator()
        // 必须用带闸的装置：CountingFindMatches 同一轮就提交 Ready，刷新后那段中间状态不可观察，
        // 于是本例断言不到 `crossServerLookupRequested -> Loading` 那条分支（删掉它测试仍全绿，已实测）。
        val finder = GateFindMatches(matches)
        val holder = holderWithoutLookup(scope, evaluator, finder)
        scope.advanceUntilIdle()
        holder.findSameMediaAcrossServers()
        scope.advanceUntilIdle()
        assertEquals(1, finder.findCalls)
        finder.openLatest()
        scope.advanceUntilIdle()
        assertIs<CrossServerMatchState.Ready>(
            assertIs<DetailsUiState.Content>(holder.state.value).crossServer,
        )

        // 手动刷新整份替换 Content。结果还没回来的这一刻是本例的观察点：
        // 必须是 Loading（「还在查」），而不是 Idle（把用户已经要来的东西打回一个按钮）。
        holder.forceRefresh()
        scope.advanceUntilIdle()
        assertEquals(
            CrossServerMatchState.Loading,
            assertIs<DetailsUiState.Content>(holder.state.value).crossServer,
        )
        // 且确实重新扇出了一次（结果跟着新详情走），而不是停在原地等用户再点。
        assertEquals(2, finder.findCalls)

        finder.openLatest()
        scope.advanceUntilIdle()
        assertIs<CrossServerMatchState.Ready>(
            assertIs<DetailsUiState.Content>(holder.state.value).crossServer,
        )
    }

    @Test
    fun aggregationOffStillHidesTheWholeSectionWithoutOfferingTheButton() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val evaluator = GateEvaluator()
        val finder = CountingFindMatches(matches)
        val holder = DetailsStateHolder(
            mediaRepo = FakeMediaRepository(seriesDetail()),
            playbackUseCase = ReadOnlyPlaybackUseCase(),
            resolvePlaybackTargetUseCase = ResolveTarget(episodeOneRef),
            trackSelectionRepository = EmptyTrackSelectionRepository(),
            mediaUserDataUseCase = NoOpMediaUserDataUseCase(),
            dataChangeBus = EmptyDataChangeBus(),
            ref = seriesRef,
            scope = scope,
            aggregationEnabled = false,
            findSameMediaAcrossServersUseCase = finder,
            evaluateCrossServerEpisodeCopiesUseCase = evaluator,
        )
        scope.advanceUntilIdle()

        // Hidden 仍是唯一的隐藏入口（ADR-0042 §7 未改）：聚合关就整栏不存在，不是「有个按钮但点不动」。
        assertEquals(
            CrossServerMatchState.Hidden,
            assertIs<DetailsUiState.Content>(holder.state.value).crossServer,
        )
        // 且此时点也不发请求（UI 根本不渲染按钮，这里守的是 holder 自身的门）。
        holder.findSameMediaAcrossServers()
        scope.advanceUntilIdle()
        assertEquals(0, finder.findCalls)
    }

    // endregion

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

    // region Incremental per-server quality evaluation concurrency regressions

    @Test
    fun staggeredServerArrivalsEvaluateEachRemoteOnceAndNeverRevertReadyCardsToLoading() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val serverA = ServerId("remote-a")
        val serverB = ServerId("remote-b")
        val serverC = ServerId("remote-c")
        val currentMatch = match(seriesRef, "Current", current = true)
        val matchA = match(MediaRef(serverA, MediaId("series-a")), "Remote A")
        val matchB = match(MediaRef(serverB, MediaId("series-b")), "Remote B")
        val matchC = match(MediaRef(serverC, MediaId("series-c")), "Remote C")
        val finder = StaggeredFindMatches(currentMatch, listOf(matchA, matchB, matchC))
        val mediaRepo = FakeMediaRepository(seriesDetail())
        val evaluator = IncrementalGateEvaluator()
        val holder = DetailsStateHolder(
            mediaRepo = mediaRepo,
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
        )
        scope.runCurrent()
        holder.findSameMediaAcrossServers()
        scope.runCurrent()

        // Initialized arrives: current server is evaluated locally without remote calls.
        assertEquals(0, mediaRepo.detailsCalls)
        assertEquals(listOf(currentServerId), evaluator.evaluatedMatchServers)

        // Remote A arrives and finishes first.
        finder.emitPartition(ServerPartition(matchA.server, listOf(matchA), PartitionStatus.Success))
        scope.runCurrent()
        assertEquals(listOf(currentServerId, serverA), evaluator.evaluatedMatchServers)
        evaluator.complete(
            episodeOneRef,
            serverA,
            availableCandidate(matchA, episodeOneRef, EpisodeMediaDelivery.Direct, 1920, 1080),
        )
        scope.runCurrent()

        val afterA = assertIs<CrossServerMatchState.Ready>(
            assertIs<DetailsUiState.Content>(holder.state.value).crossServer,
        )
        assertEquals(
            CrossServerCardState.Match,
            afterA.partitioned.partitions.first { it.server.id == serverA }.crossServerCardState(afterA.episodeEvaluation),
        )

        // Remote B arrives: Remote A must stay Match with its quality metadata while Remote B is Loading.
        finder.emitPartition(ServerPartition(matchB.server, listOf(matchB), PartitionStatus.Success))
        scope.runCurrent()
        val whileBChecking = assertIs<CrossServerMatchState.Ready>(
            assertIs<DetailsUiState.Content>(holder.state.value).crossServer,
        )
        assertEquals(
            CrossServerCardState.Match,
            whileBChecking.partitioned.partitions.first { it.server.id == serverA }
                .crossServerCardState(whileBChecking.episodeEvaluation),
        )
        assertEquals(
            CrossServerCardState.Loading,
            whileBChecking.partitioned.partitions.first { it.server.id == serverB }
                .crossServerCardState(whileBChecking.episodeEvaluation),
        )
        val presentationAWhileBChecking = crossServerCardPresentation(matchA, whileBChecking.episodeEvaluation)
        assertNull(presentationAWhileBChecking.statusKind)
        assertEquals(1, presentationAWhileBChecking.mediaInfoRows.size)

        // Remote C arrives while Remote B is still checking: Remote A still stays Match, no re-evaluation.
        finder.emitPartition(ServerPartition(matchC.server, listOf(matchC), PartitionStatus.Success))
        scope.runCurrent()
        val whileBCChecking = assertIs<CrossServerMatchState.Ready>(
            assertIs<DetailsUiState.Content>(holder.state.value).crossServer,
        )
        assertEquals(
            CrossServerCardState.Match,
            whileBCChecking.partitioned.partitions.first { it.server.id == serverA }
                .crossServerCardState(whileBCChecking.episodeEvaluation),
        )
        assertEquals(
            CrossServerCardState.Loading,
            whileBCChecking.partitioned.partitions.first { it.server.id == serverB }
                .crossServerCardState(whileBCChecking.episodeEvaluation),
        )
        assertEquals(
            CrossServerCardState.Loading,
            whileBCChecking.partitioned.partitions.first { it.server.id == serverC }
                .crossServerCardState(whileBCChecking.episodeEvaluation),
        )

        // Complete Remote B and Remote C.
        evaluator.complete(
            episodeOneRef,
            serverB,
            availableCandidate(matchB, episodeOneRef, EpisodeMediaDelivery.Transcoded, 3840, 2160),
        )
        evaluator.complete(
            episodeOneRef,
            serverC,
            CrossServerEpisodeCandidate(
                match = matchC,
                episodeRef = null,
                seasonNumber = 1,
                episodeNumber = 1,
                availability = CrossServerEpisodeAvailability.Unavailable(
                    CrossServerEpisodeUnavailableReason.MissingEpisode,
                ),
            ),
        )
        scope.advanceUntilIdle()

        val finalReady = assertIs<CrossServerMatchState.Ready>(
            assertIs<DetailsUiState.Content>(holder.state.value).crossServer,
        )
        val finalEvaluation = assertIs<CrossServerEpisodeEvaluationState.Ready>(finalReady.episodeEvaluation).evaluation
        assertEquals(listOf(currentServerId, serverA, serverB, serverC), evaluator.evaluatedMatchServers)
        assertEquals(0, evaluator.wholeListEvaluateCalls)
        assertEquals(0, mediaRepo.detailsCalls)
        assertEquals(listOf(currentServerId, serverA, serverB, serverC), finalEvaluation.candidates.map { it.match.server.id })
        assertEquals(serverB, finalEvaluation.recommendedServerId)
        assertEquals(
            CrossServerCardState.Missing,
            finalReady.partitioned.partitions.first { it.server.id == serverC }
                .crossServerCardState(finalReady.episodeEvaluation),
        )
    }

    @Test
    fun switchingEpisodesMidIncrementalEvaluationCancelsPerServerJobsAndRejectsLateOldResults() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val serverA = ServerId("remote-a")
        val serverB = ServerId("remote-b")
        val currentMatch = match(seriesRef, "Current", current = true)
        val matchA = match(MediaRef(serverA, MediaId("series-a")), "Remote A")
        val matchB = match(MediaRef(serverB, MediaId("series-b")), "Remote B")
        val finder = StaggeredFindMatches(currentMatch, listOf(matchA, matchB))
        val evaluator = IncrementalGateEvaluator(
            cancellationResistantServers = setOf(serverB),
        )
        val holder = holder(scope, evaluator, finder = finder)
        scope.runCurrent()

        finder.emitPartition(ServerPartition(matchA.server, listOf(matchA), PartitionStatus.Success))
        finder.emitPartition(ServerPartition(matchB.server, listOf(matchB), PartitionStatus.Success))
        scope.runCurrent()
        assertEquals(listOf(currentServerId, serverA, serverB), evaluator.evaluatedMatchServers)

        // Switch episodes while both remote jobs for episode 1 are in flight.
        holder.selectEpisode(episodeTwoRef)
        scope.runCurrent()

        // Cancellable job for episode 1 was cancelled immediately.
        assertEquals(listOf(episodeOneRef to serverA), evaluator.cancelledKeys)

        // Complete episode 2 evaluations.
        evaluator.complete(
            episodeTwoRef,
            serverA,
            availableCandidate(matchA, episodeTwoRef, EpisodeMediaDelivery.Direct, 1920, 1080),
        )
        evaluator.complete(
            episodeTwoRef,
            serverB,
            availableCandidate(matchB, episodeTwoRef, EpisodeMediaDelivery.Direct, 1280, 720),
        )
        scope.runCurrent()

        // Late cancellation-resistant result from episode 1 arrives after episode 2 is ready.
        evaluator.complete(
            episodeOneRef,
            serverB,
            availableCandidate(matchB, episodeOneRef, EpisodeMediaDelivery.Direct, 3840, 2160),
        )
        scope.advanceUntilIdle()

        val finalReady = assertIs<CrossServerMatchState.Ready>(
            assertIs<DetailsUiState.Content>(holder.state.value).crossServer,
        )
        val finalEvaluation = assertIs<CrossServerEpisodeEvaluationState.Ready>(finalReady.episodeEvaluation).evaluation
        assertEquals(episodeTwoRef, finalEvaluation.sourceEpisodeRef)
        assertEquals(serverA, finalEvaluation.recommendedServerId)
        val candidateB = finalEvaluation.candidates.first { it.match.server.id == serverB }
        assertEquals(1280, assertIs<CrossServerEpisodeAvailability.Available>(candidateB.availability).quality.width)
    }

    @Test
    fun retryingOneDegradedServerCancelsAndReevaluatesOnlyThatServerKeepingSiblingsIntact() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val serverA = ServerId("remote-a")
        val serverB = ServerId("remote-b")
        val currentMatch = match(seriesRef, "Current", current = true)
        val matchA = match(MediaRef(serverA, MediaId("series-a")), "Remote A")
        val matchB = match(MediaRef(serverB, MediaId("series-b")), "Remote B")
        val finder = StaggeredFindMatches(currentMatch, listOf(matchA, matchB))
        val evaluator = IncrementalGateEvaluator()
        val holder = holder(scope, evaluator, finder = finder)
        scope.runCurrent()

        finder.emitPartition(ServerPartition(matchA.server, listOf(matchA), PartitionStatus.Success))
        finder.emitPartition(ServerPartition(matchB.server, listOf(matchB), PartitionStatus.Success))
        scope.runCurrent()

        evaluator.complete(
            episodeOneRef,
            serverA,
            availableCandidate(matchA, episodeOneRef, EpisodeMediaDelivery.Direct, 1920, 1080),
        )
        evaluator.complete(
            episodeOneRef,
            serverB,
            CrossServerEpisodeCandidate(
                match = matchB,
                episodeRef = null,
                seasonNumber = 1,
                episodeNumber = 1,
                availability = CrossServerEpisodeAvailability.Unavailable(
                    CrossServerEpisodeUnavailableReason.Network("offline"),
                ),
            ),
        )
        scope.runCurrent()

        // Retry only degraded server B.
        holder.retryCrossServerPartition(matchB.server)
        scope.runCurrent()

        val duringPartitionRetry = assertIs<CrossServerMatchState.Ready>(
            assertIs<DetailsUiState.Content>(holder.state.value).crossServer,
        )
        assertEquals(
            CrossServerCardState.Match,
            duringPartitionRetry.partitioned.partitions.first { it.server.id == serverA }
                .crossServerCardState(duringPartitionRetry.episodeEvaluation),
        )
        assertEquals(
            CrossServerCardState.Loading,
            duringPartitionRetry.partitioned.partitions.first { it.server.id == serverB }
                .crossServerCardState(duringPartitionRetry.episodeEvaluation),
        )

        // Complete server B's partition retry; only server B should be re-evaluated.
        finder.completeRetry(serverB, ServerPartition(matchB.server, listOf(matchB), PartitionStatus.Success))
        scope.runCurrent()

        val duringEvalRetry = assertIs<CrossServerMatchState.Ready>(
            assertIs<DetailsUiState.Content>(holder.state.value).crossServer,
        )
        assertEquals(
            CrossServerCardState.Match,
            duringEvalRetry.partitioned.partitions.first { it.server.id == serverA }
                .crossServerCardState(duringEvalRetry.episodeEvaluation),
        )
        assertEquals(
            CrossServerCardState.Loading,
            duringEvalRetry.partitioned.partitions.first { it.server.id == serverB }
                .crossServerCardState(duringEvalRetry.episodeEvaluation),
        )

        evaluator.complete(
            episodeOneRef,
            serverB,
            availableCandidate(matchB, episodeOneRef, EpisodeMediaDelivery.Direct, 3840, 2160),
        )
        scope.advanceUntilIdle()

        val finalReady = assertIs<CrossServerMatchState.Ready>(
            assertIs<DetailsUiState.Content>(holder.state.value).crossServer,
        )
        val finalEvaluation = assertIs<CrossServerEpisodeEvaluationState.Ready>(finalReady.episodeEvaluation).evaluation
        assertEquals(1, evaluator.evaluatedMatchServers.count { it == serverA })
        assertEquals(2, evaluator.evaluatedMatchServers.count { it == serverB })
        assertEquals(serverB, finalEvaluation.recommendedServerId)
    }

    @Test
    fun changingRecommendationPreferencesReranksIncrementalCandidatesLocallyWithoutNewEvaluations() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val serverA = ServerId("remote-a")
        val serverB = ServerId("remote-b")
        val currentMatch = match(seriesRef, "Current", current = true)
        val matchA = match(MediaRef(serverA, MediaId("series-a")), "Remote A")
        val matchB = match(MediaRef(serverB, MediaId("series-b")), "Remote B")
        val finder = StaggeredFindMatches(currentMatch, listOf(matchA, matchB))
        val preferences = MutableStateFlow(CrossServerRecommendationPreferences())
        val evaluator = IncrementalGateEvaluator(
            currentQuality = EpisodeQualitySummary(
                sourceId = "current",
                delivery = EpisodeMediaDelivery.Transcoded,
                width = 3840,
                height = 2160,
            ),
        )
        val holder = holder(scope, evaluator, preferences = preferences, finder = finder)
        scope.runCurrent()

        finder.emitPartition(ServerPartition(matchA.server, listOf(matchA), PartitionStatus.Success))
        finder.emitPartition(ServerPartition(matchB.server, listOf(matchB), PartitionStatus.Success))
        scope.runCurrent()

        // Complete server A while server B is still checking.
        evaluator.complete(
            episodeOneRef,
            serverA,
            availableCandidate(matchA, episodeOneRef, EpisodeMediaDelivery.Direct, 1920, 1080),
        )
        scope.runCurrent()

        val checkingBefore = assertIs<CrossServerEpisodeEvaluationState.Checking>(
            assertIs<CrossServerMatchState.Ready>(
                assertIs<DetailsUiState.Content>(holder.state.value).crossServer,
            ).episodeEvaluation,
        )
        assertEquals(currentServerId, checkingBefore.evaluation?.recommendedServerId)
        val callsBeforePrefChange = evaluator.evaluatedMatchServers.size

        // Switch preset to DirectPlayback while server B is still checking.
        preferences.value = CrossServerRecommendationPreferences(
            basicPreset = CrossServerRecommendationPreset.DirectPlayback,
        )
        scope.runCurrent()

        val checkingAfter = assertIs<CrossServerEpisodeEvaluationState.Checking>(
            assertIs<CrossServerMatchState.Ready>(
                assertIs<DetailsUiState.Content>(holder.state.value).crossServer,
            ).episodeEvaluation,
        )
        assertEquals(serverA, checkingAfter.evaluation?.recommendedServerId)
        assertEquals(callsBeforePrefChange, evaluator.evaluatedMatchServers.size)
    }

    @Test
    fun forceRefreshReevaluatesOnlyCurrentServerWhenTracksRenegotiateAfterInitializedAndPreservesRemoteWork() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val serverA = ServerId("remote-a")
        val serverB = ServerId("remote-b")
        val currentMatch = match(seriesRef, "Current", current = true)
        val matchA = match(MediaRef(serverA, MediaId("series-a")), "Remote A")
        val matchB = match(MediaRef(serverB, MediaId("series-b")), "Remote B")
        val finder = MultiRoundStaggeredFindMatches(currentMatch, listOf(matchA, matchB))
        val playback = SequencedGatePlaybackUseCase()
        val evaluator = IncrementalGateEvaluator(
            currentQualityFromSources = { sources, _ ->
                val source = sources.firstOrNull() ?: return@IncrementalGateEvaluator null
                val video = source.tracks.video.firstOrNull()
                EpisodeQualitySummary(
                    sourceId = source.id,
                    delivery = EpisodeMediaDelivery.Direct,
                    width = video?.width,
                    height = video?.height,
                )
            },
        )
        val holder = DetailsStateHolder(
            mediaRepo = FakeMediaRepository(seriesDetail()),
            playbackUseCase = playback,
            resolvePlaybackTargetUseCase = ResolveTarget(episodeOneRef),
            trackSelectionRepository = EmptyTrackSelectionRepository(),
            mediaUserDataUseCase = NoOpMediaUserDataUseCase(),
            dataChangeBus = EmptyDataChangeBus(),
            ref = seriesRef,
            scope = scope,
            aggregationEnabled = true,
            findSameMediaAcrossServersUseCase = finder,
            evaluateCrossServerEpisodeCopiesUseCase = evaluator,
        )
        scope.runCurrent()

        // Round 1: initial load completes with 1080p on current server and cross-server lookup completes.
        playback.completeCall(0, mediaWithResolution(episodeOneRef, "src-1080", 1920, 1080))
        scope.runCurrent()
        holder.findSameMediaAcrossServers()
        scope.runCurrent()
        finder.openInitialized(round = 0)
        scope.runCurrent()
        finder.emitPartition(round = 0, ServerPartition(matchA.server, listOf(matchA), PartitionStatus.Success))
        finder.emitPartition(round = 0, ServerPartition(matchB.server, listOf(matchB), PartitionStatus.Success))
        scope.runCurrent()
        evaluator.complete(
            episodeOneRef,
            serverA,
            availableCandidate(matchA, episodeOneRef, EpisodeMediaDelivery.Direct, 2560, 1440),
        )
        evaluator.complete(
            episodeOneRef,
            serverB,
            availableCandidate(matchB, episodeOneRef, EpisodeMediaDelivery.Direct, 1280, 720),
        )
        scope.runCurrent()

        val initialEvaluation = assertIs<CrossServerEpisodeEvaluationState.Ready>(
            assertIs<CrossServerMatchState.Ready>(
                assertIs<DetailsUiState.Content>(holder.state.value).crossServer,
            ).episodeEvaluation,
        ).evaluation
        assertEquals(serverA, initialEvaluation.recommendedServerId)

        // Reset recorded calls before forceRefresh so Round 2 counts are isolated.
        evaluator.evaluatedMatchServers.clear()
        evaluator.cancelledKeys.clear()

        // Round 2: forceRefresh preserves old 1080p sources + TrackPreviewState.Ready while renegotiating tracks.
        holder.forceRefresh()
        scope.runCurrent()

        // 1) Initialized returns BEFORE track renegotiation finishes -> current server evaluates with stale 1080p.
        finder.openInitialized(round = 1)
        scope.runCurrent()

        // 2) Remote B arrives and finishes (720p); Remote A arrives and stays in flight.
        finder.emitPartition(round = 1, ServerPartition(matchB.server, listOf(matchB), PartitionStatus.Success))
        finder.emitPartition(round = 1, ServerPartition(matchA.server, listOf(matchA), PartitionStatus.Success))
        scope.runCurrent()
        evaluator.complete(
            episodeOneRef,
            serverB,
            availableCandidate(matchB, episodeOneRef, EpisodeMediaDelivery.Direct, 1280, 720),
        )
        scope.runCurrent()

        assertEquals(1, evaluator.evaluatedMatchServers.count { it == currentServerId })
        assertEquals(1, evaluator.evaluatedMatchServers.count { it == serverA })
        assertEquals(1, evaluator.evaluatedMatchServers.count { it == serverB })

        // 3) Track renegotiation now completes with upgraded 2160p sources -> applyResolvedTracks runs.
        playback.completeCall(1, mediaWithResolution(episodeOneRef, "src-2160", 3840, 2160))
        scope.runCurrent()

        // Only current server should be re-evaluated; Remote A stays in flight and Remote B is untouched.
        assertEquals(2, evaluator.evaluatedMatchServers.count { it == currentServerId })
        assertEquals(1, evaluator.evaluatedMatchServers.count { it == serverA })
        assertEquals(1, evaluator.evaluatedMatchServers.count { it == serverB })
        assertEquals(emptyList(), evaluator.cancelledKeys)

        // 4) Remote A (1440p) arrives last; ranking must use current server's refreshed 2160p, not stale 1080p.
        evaluator.complete(
            episodeOneRef,
            serverA,
            availableCandidate(matchA, episodeOneRef, EpisodeMediaDelivery.Direct, 2560, 1440),
        )
        scope.advanceUntilIdle()

        val finalReady = assertIs<CrossServerMatchState.Ready>(
            assertIs<DetailsUiState.Content>(holder.state.value).crossServer,
        )
        val finalEvaluation = assertIs<CrossServerEpisodeEvaluationState.Ready>(finalReady.episodeEvaluation).evaluation
        val currentCandidate = finalEvaluation.candidates.first { it.match.isCurrentServer }
        val currentAvailability = assertIs<CrossServerEpisodeAvailability.CurrentServer>(currentCandidate.availability)
        assertEquals(2160, currentAvailability.quality?.height)
        assertEquals(currentServerId, finalEvaluation.recommendedServerId)
        assertEquals(1, evaluator.evaluatedMatchServers.count { it == serverA })
        assertEquals(1, evaluator.evaluatedMatchServers.count { it == serverB })
    }

    @Test
    fun staleCurrentServerEvaluationCannotOverwriteNewerTrackRenegotiationResult() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val serverA = ServerId("remote-a")
        val currentMatch = match(seriesRef, "Current", current = true)
        val matchA = match(MediaRef(serverA, MediaId("series-a")), "Remote A")
        val finder = MultiRoundStaggeredFindMatches(currentMatch, listOf(matchA))
        val playback = SequencedGatePlaybackUseCase()
        val evaluator = IncrementalGateEvaluator(
            gateCurrentServer = true,
            currentQualityFromSources = { sources, _ ->
                val source = sources.firstOrNull() ?: return@IncrementalGateEvaluator null
                val video = source.tracks.video.firstOrNull()
                EpisodeQualitySummary(
                    sourceId = source.id,
                    delivery = EpisodeMediaDelivery.Direct,
                    width = video?.width,
                    height = video?.height,
                )
            },
        )
        val holder = DetailsStateHolder(
            mediaRepo = FakeMediaRepository(seriesDetail()),
            playbackUseCase = playback,
            resolvePlaybackTargetUseCase = ResolveTarget(episodeOneRef),
            trackSelectionRepository = EmptyTrackSelectionRepository(),
            mediaUserDataUseCase = NoOpMediaUserDataUseCase(),
            dataChangeBus = EmptyDataChangeBus(),
            ref = seriesRef,
            scope = scope,
            aggregationEnabled = true,
            findSameMediaAcrossServersUseCase = finder,
            evaluateCrossServerEpisodeCopiesUseCase = evaluator,
        )
        scope.runCurrent()

        // Round 1: initial 1080p load + lookup.
        playback.completeCall(0, mediaWithResolution(episodeOneRef, "src-1080", 1920, 1080))
        scope.runCurrent()
        holder.findSameMediaAcrossServers()
        scope.runCurrent()
        finder.openInitialized(round = 0)
        scope.runCurrent()
        evaluator.completeCurrentServerCall(0)
        finder.emitPartition(round = 0, ServerPartition(matchA.server, listOf(matchA), PartitionStatus.Success))
        scope.runCurrent()
        evaluator.complete(
            episodeOneRef,
            serverA,
            availableCandidate(matchA, episodeOneRef, EpisodeMediaDelivery.Direct, 2560, 1440),
        )
        scope.runCurrent()

        // Round 2: forceRefresh -> Initialized starts stale 1080p current-server eval (call index 1), left in flight.
        holder.forceRefresh()
        scope.runCurrent()
        finder.openInitialized(round = 1)
        scope.runCurrent()
        finder.emitPartition(round = 1, ServerPartition(matchA.server, listOf(matchA), PartitionStatus.Success))
        scope.runCurrent()
        evaluator.complete(
            episodeOneRef,
            serverA,
            availableCandidate(matchA, episodeOneRef, EpisodeMediaDelivery.Direct, 2560, 1440),
        )
        scope.runCurrent()

        // Track renegotiation completes with 2160p -> starts newer current-server eval (call index 2).
        playback.completeCall(1, mediaWithResolution(episodeOneRef, "src-2160", 3840, 2160))
        scope.runCurrent()

        // Complete newer 2160p eval first, then resume stale cancellation-resistant 1080p eval.
        evaluator.completeCurrentServerCall(2)
        scope.runCurrent()
        evaluator.completeCurrentServerCall(1)
        scope.advanceUntilIdle()

        val finalEvaluation = assertIs<CrossServerEpisodeEvaluationState.Ready>(
            assertIs<CrossServerMatchState.Ready>(
                assertIs<DetailsUiState.Content>(holder.state.value).crossServer,
            ).episodeEvaluation,
        ).evaluation
        val currentCandidate = finalEvaluation.candidates.first { it.match.isCurrentServer }
        val currentAvailability = assertIs<CrossServerEpisodeAvailability.CurrentServer>(currentCandidate.availability)
        assertEquals(2160, currentAvailability.quality?.height)
        assertEquals(currentServerId, finalEvaluation.recommendedServerId)
    }

    private fun mediaWithResolution(
        targetRef: MediaRef,
        sourceId: String,
        width: Int,
        height: Int,
    ): PlayerMedia {
        val tracks = PlayerTracks(
            video = listOf(PlayerVideoTrack(id = "v-$sourceId", width = width, height = height)),
        )
        return PlayerMedia(
            id = targetRef.mediaId.value,
            tracks = tracks,
            sources = listOf(
                PlayerMediaSource(
                    id = sourceId,
                    uri = "fake://$sourceId",
                    delivery = PlayerMediaDelivery.Direct,
                    tracks = tracks,
                    selectedTracks = SelectedTrackState(sourceId = sourceId),
                ),
            ),
        )
    }

    private fun availableCandidate(
        match: MediaMatch,
        sourceEpisodeRef: MediaRef,
        delivery: EpisodeMediaDelivery,
        width: Int,
        height: Int,
    ): CrossServerEpisodeCandidate = CrossServerEpisodeCandidate(
        match = match,
        episodeRef = MediaRef(match.server.id, MediaId("ep-${sourceEpisodeRef.mediaId.value}")),
        seasonNumber = 1,
        episodeNumber = if (sourceEpisodeRef == episodeOneRef) 1 else 2,
        availability = CrossServerEpisodeAvailability.Available(
            EpisodeQualitySummary(
                sourceId = "src-${match.server.id.value}",
                delivery = delivery,
                width = width,
                height = height,
            ),
        ),
    )

    // endregion

    /**
     * 本类绝大多数用例考察的是「查找已发起之后」的分区 / 评估行为，故这里替调用方走完 ADR-0055 的
     * 显式触发：先 [TestScope.runCurrent] 让 `load()` 提交 `Content`（此时卡片区是
     * [CrossServerMatchState.Idle]、零请求），再调 [DetailsStateHolder.findSameMediaAcrossServers]。
     * 「进页面不自动扇出」本身由 `crossServerLookupIsIdleOnEntryAndFansOutNothing` 单独钉住。
     */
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
    ).also { holder ->
        scope.runCurrent()
        holder.findSameMediaAcrossServers()
    }

    /**
     * 同 [holder] 但**不**替调用方点那一下，供 ADR-0055 一组用例自己控制触发时机。
     */
    private fun holderWithoutLookup(
        scope: TestScope,
        evaluator: EvaluateCrossServerEpisodeCopiesUseCase,
        finder: FindSameMediaAcrossServersUseCase,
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

    /**
     * 与 [FindMatches] 行为一致，额外数一下**扇出次数**（ADR-0055）。计数放在 `findSameMedia` 函数体里
     * 而非 flow 内部：这里要答的是「holder 有没有去要一次跨服查找」，而不是「flow 被收集了几次」。
     */
    private class CountingFindMatches(matches: List<MediaMatch>) : FindSameMediaAcrossServersUseCase {
        private val partitioned = ServerPartitioned(
            matches.map { match -> ServerPartition(match.server, listOf(match), PartitionStatus.Success) },
        )

        var findCalls = 0
            private set

        override fun findSameMedia(currentDetail: MediaDetail): Flow<DomainResult<ServerPartitionUpdate<MediaMatch>>> {
            findCalls++
            return flowOf(DomainResult.Success(ServerPartitionUpdate.Initialized(partitioned)))
        }

        override suspend fun findSameMediaPartition(
            currentDetail: MediaDetail,
            server: ServerProfile,
        ): ServerPartition<MediaMatch> = partitioned.partitions.first { it.server.id == server.id }
    }

    /**
     * 扇出后**挂在那里不出结果**，直到 [openLatest] 被调用（ADR-0055）。
     *
     * 为什么需要它：[CountingFindMatches] 用 `flowOf` 同一轮就把 `Ready` 提交了，于是「提交 Content 那一刻
     * 卡片区是什么」根本不可观察——`initialCrossServerState()` 里那条 `crossServerLookupRequested -> Loading`
     * 分支删掉后测试依然全绿（已实测）。有了这个装置，刷新后到结果回来之前的那段状态才看得见，
     * 也才钉得住「刷新不把用户已经要来的结果打回一个按钮」。
     */
    private class GateFindMatches(matches: List<MediaMatch>) : FindSameMediaAcrossServersUseCase {
        private val partitioned = ServerPartitioned(
            matches.map { match -> ServerPartition(match.server, listOf(match), PartitionStatus.Success) },
        )

        // 每次扇出各自一道闸：本装置要服务「查一次 → 刷新 → 再查一次」这种多趟场景，共用一道闸的话
        // 第一趟开闸后第二趟就直接放行，刷新后那段中间状态又变回不可观察。
        private val gates = mutableListOf<CompletableDeferred<Unit>>()

        var findCalls = 0
            private set

        override fun findSameMedia(currentDetail: MediaDetail): Flow<DomainResult<ServerPartitionUpdate<MediaMatch>>> {
            findCalls++
            val gate = CompletableDeferred<Unit>()
            gates += gate
            return flow {
                gate.await()
                emit(DomainResult.Success(ServerPartitionUpdate.Initialized(partitioned)))
            }
        }

        override suspend fun findSameMediaPartition(
            currentDetail: MediaDetail,
            server: ServerProfile,
        ): ServerPartition<MediaMatch> = partitioned.partitions.first { it.server.id == server.id }

        /** 放行最近一次扇出。 */
        fun openLatest() {
            gates.last().complete(Unit)
        }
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
                            PartitionStatus.Degraded(DomainError.NetworkFailure("offline")),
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
        var detailsCalls = 0
            private set

        override suspend fun libraries(query: me.paxton.yanamix.domain.media.LibraryQuery) = error("not needed")
        override suspend fun genres(query: me.paxton.yanamix.domain.media.GenreQuery) = error("not needed")
        override suspend fun search(query: me.paxton.yanamix.domain.media.SearchQuery) = error("not needed")
        override suspend fun details(ref: MediaRef): DomainResult<MediaDetail> {
            detailsCalls++
            return DomainResult.Success(detail)
        }
        override fun observeDetails(ref: MediaRef): Flow<Resource<MediaDetail>> = flowOf(
            Resource(
                value = detail,
                origin = Resource.Origin.Server,
                lastLoadedAt = Instant.fromEpochMilliseconds(1_000L),
                isRevalidating = false,
                lastFailure = null,
            ),
        )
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

    private class IncrementalGateEvaluator(
        private val currentQuality: EpisodeQualitySummary? = null,
        private val cancellationResistantServers: Set<ServerId> = emptySet(),
        private val currentQualityFromSources: ((List<PlayerMediaSource>, UserTrackSelection?) -> EpisodeQualitySummary?)? = null,
        private val gateCurrentServer: Boolean = false,
    ) : EvaluateCrossServerEpisodeCopiesUseCase {
        override val supportsIncrementalEvaluation: Boolean = true

        val evaluatedMatchServers = mutableListOf<ServerId>()
        val cancelledKeys = mutableListOf<Pair<MediaRef, ServerId>>()
        var wholeListEvaluateCalls = 0
            private set
        private val continuations = mutableMapOf<Pair<MediaRef, ServerId>, Continuation<DomainResult<CrossServerEpisodeCandidate>>>()
        private val currentServerContinuations =
            mutableListOf<Pair<Continuation<DomainResult<CrossServerEpisodeCandidate>>, CrossServerEpisodeCandidate>>()

        override suspend fun evaluate(
            currentSeriesRef: MediaRef,
            selectedEpisodeRef: MediaRef,
            seriesMatches: List<MediaMatch>,
            currentSources: List<PlayerMediaSource>,
            currentUserSelection: UserTrackSelection?,
            preferences: CrossServerRecommendationPreferences,
        ): DomainResult<CrossServerEpisodeEvaluation> {
            wholeListEvaluateCalls++
            error("incremental evaluation must not fall back to whole-list evaluate")
        }

        override suspend fun evaluateMatch(
            sourceDetail: MediaDetail,
            selectedEpisodeRef: MediaRef,
            match: MediaMatch,
            currentSources: List<PlayerMediaSource>,
            currentUserSelection: UserTrackSelection?,
        ): DomainResult<CrossServerEpisodeCandidate> {
            evaluatedMatchServers += match.server.id
            if (match.isCurrentServer) {
                val episode = sourceDetail.episodes.firstOrNull { it.id == selectedEpisodeRef.mediaId }
                val quality = currentQualityFromSources?.invoke(currentSources, currentUserSelection) ?: currentQuality
                val candidate = CrossServerEpisodeCandidate(
                    match = match,
                    episodeRef = selectedEpisodeRef,
                    seasonNumber = episode?.seasonNumber,
                    episodeNumber = episode?.episodeNumber,
                    availability = CrossServerEpisodeAvailability.CurrentServer(quality),
                )
                if (gateCurrentServer) {
                    return suspendCoroutine { continuation ->
                        currentServerContinuations += continuation to candidate
                    }
                }
                return DomainResult.Success(candidate)
            }
            val key = selectedEpisodeRef to match.server.id
            return if (match.server.id in cancellationResistantServers) {
                suspendCoroutine { continuation -> continuations[key] = continuation }
            } else {
                suspendCancellableCoroutine { continuation ->
                    continuations[key] = continuation
                    continuation.invokeOnCancellation { cancelledKeys += key }
                }
            }
        }

        fun complete(
            sourceEpisodeRef: MediaRef,
            serverId: ServerId,
            candidate: CrossServerEpisodeCandidate,
        ) {
            continuations.remove(sourceEpisodeRef to serverId)!!.resume(DomainResult.Success(candidate))
        }

        fun completeCurrentServerCall(index: Int) {
            val (continuation, candidate) = currentServerContinuations[index]
            continuation.resume(DomainResult.Success(candidate))
        }
    }

    private class SequencedGatePlaybackUseCase : PlaybackUseCase {
        private val gates = mutableListOf<CompletableDeferred<DomainResult<PlayerMedia>>>()

        override suspend fun resolvePlayback(ref: MediaRef): DomainResult<PlayerMedia> {
            val deferred = CompletableDeferred<DomainResult<PlayerMedia>>()
            gates += deferred
            return deferred.await()
        }

        fun completeCall(index: Int, media: PlayerMedia) {
            gates[index].complete(DomainResult.Success(media))
        }

        override suspend fun prepare(request: PlaybackPrepareRequest): DomainResult<PreparedPlayback> = error("not needed")
        override suspend fun reportStarted(session: PlaybackSessionRef, position: kotlin.time.Duration) = error("not needed")
        override suspend fun reportProgress(session: PlaybackSessionRef, position: kotlin.time.Duration, reason: PlaybackProgressReason, isPaused: Boolean) = error("not needed")
        override suspend fun reportCompleted(session: PlaybackSessionRef, position: kotlin.time.Duration) = error("not needed")
        override suspend fun reportStopped(session: PlaybackSessionRef, position: kotlin.time.Duration) = error("not needed")
        override suspend fun close(session: PlaybackSessionRef) = error("not needed")
    }

    private class MultiRoundStaggeredFindMatches(
        private val currentMatch: MediaMatch,
        private val remoteMatches: List<MediaMatch>,
    ) : FindSameMediaAcrossServersUseCase {
        private val initializedGates = mutableListOf<CompletableDeferred<Unit>>()
        private val roundUpdates = mutableListOf<MutableSharedFlow<ServerPartitionUpdate<MediaMatch>>>()

        override fun findSameMedia(currentDetail: MediaDetail): Flow<DomainResult<ServerPartitionUpdate<MediaMatch>>> {
            val initializedGate = CompletableDeferred<Unit>()
            val updates = MutableSharedFlow<ServerPartitionUpdate<MediaMatch>>(extraBufferCapacity = 16)
            initializedGates += initializedGate
            roundUpdates += updates
            return flow {
                initializedGate.await()
                emit(
                    DomainResult.Success(
                        ServerPartitionUpdate.Initialized(
                            ServerPartitioned(
                                listOf(ServerPartition(currentMatch.server, listOf(currentMatch), PartitionStatus.Success)) +
                                    remoteMatches.map { ServerPartition(it.server, emptyList(), PartitionStatus.Loading) },
                            ),
                        ),
                    ),
                )
                updates.take(remoteMatches.size).collect { emit(DomainResult.Success(it)) }
            }
        }

        override suspend fun findSameMediaPartition(
            currentDetail: MediaDetail,
            server: ServerProfile,
        ): ServerPartition<MediaMatch> = error("not needed")

        fun openInitialized(round: Int) {
            initializedGates[round].complete(Unit)
        }

        fun emitPartition(round: Int, partition: ServerPartition<MediaMatch>) {
            roundUpdates[round].tryEmit(ServerPartitionUpdate.Updated(partition))
        }
    }

    private class StaggeredFindMatches(
        private val currentMatch: MediaMatch,
        private val remoteMatches: List<MediaMatch>,
    ) : FindSameMediaAcrossServersUseCase {
        private val updates = MutableSharedFlow<ServerPartitionUpdate<MediaMatch>>(extraBufferCapacity = 16)
        private val retryContinuations = mutableMapOf<ServerId, Continuation<ServerPartition<MediaMatch>>>()

        override fun findSameMedia(currentDetail: MediaDetail): Flow<DomainResult<ServerPartitionUpdate<MediaMatch>>> = flow {
            emit(
                DomainResult.Success(
                    ServerPartitionUpdate.Initialized(
                        ServerPartitioned(
                            listOf(ServerPartition(currentMatch.server, listOf(currentMatch), PartitionStatus.Success)) +
                                remoteMatches.map { ServerPartition(it.server, emptyList(), PartitionStatus.Loading) },
                        ),
                    ),
                ),
            )
            updates.collect { emit(DomainResult.Success(it)) }
        }

        override suspend fun findSameMediaPartition(
            currentDetail: MediaDetail,
            server: ServerProfile,
        ): ServerPartition<MediaMatch> = suspendCoroutine { continuation ->
            retryContinuations[server.id] = continuation
        }

        fun emitPartition(partition: ServerPartition<MediaMatch>) {
            updates.tryEmit(ServerPartitionUpdate.Updated(partition))
        }

        fun completeRetry(serverId: ServerId, partition: ServerPartition<MediaMatch>) {
            retryContinuations.remove(serverId)!!.resume(partition)
        }
    }

    private class EmptyDataChangeBus : DataChangeBus {
        private val mutableEvents = MutableSharedFlow<DataChangeEvent>()
        override val events: SharedFlow<DataChangeEvent> = mutableEvents
        override fun emit(event: DataChangeEvent) = Unit
    }
}
