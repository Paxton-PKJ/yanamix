package me.paxton.yanamix.feature.details

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.data.media.MediaUserDataUseCase
import me.paxton.yanamix.data.playback.PlaybackPrepareRequest
import me.paxton.yanamix.data.playback.PlaybackProgressReason
import me.paxton.yanamix.data.playback.PlaybackUseCase
import me.paxton.yanamix.data.playback.PreparedPlayback
import me.paxton.yanamix.data.playback.ResolvePlaybackTargetUseCase
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.media.EpisodeSummary
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.SeasonSummary
import me.paxton.yanamix.domain.playback.PlaybackPosition
import me.paxton.yanamix.domain.playback.PlaybackSessionRef
import me.paxton.yanamix.domain.playback.UserTrackSelection
import me.paxton.yanamix.domain.playback.WatchStatus
import me.paxton.yanamix.domain.playback.WatchedState
import me.paxton.yanamix.domain.repository.DataChangeBus
import me.paxton.yanamix.domain.repository.DataChangeEvent
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.domain.repository.TrackSelectionRepository
import me.paxton.yanamix.videoplayer.api.PlayerAudioTrack
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.SelectedTrackState

@OptIn(ExperimentalCoroutinesApi::class)
class DetailsStateHolderTest {
    private val serverId = ServerId("server-1")
    private val seriesRef = MediaRef(serverId, MediaId("series-1"))

    @Test
    fun seriesFirstLoadResolvesResumeTargetFromTheDetailItAlreadyHas() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val detail = seriesDetail(
            seasons = listOf(season(1)),
            episodes = listOf(
                episode("e1", 1, 1, WatchStatus.Watched),
                episode("e2", 1, 2, WatchStatus.InProgress, lastPlayed = "2026-03-01T00:00:00Z"),
            ),
        )
        val resolveTarget = FakeResolvePlaybackTargetUseCase("e2", detail.ref)
        val holder = holder(scope, detail, targetEpisodeId = "e2", resolveTargetUseCase = resolveTarget)

        scope.advanceUntilIdle()

        val content = assertIs<DetailsUiState.Content>(holder.state.value)
        assertEquals(MediaRef(serverId, MediaId("e2")), content.playbackTargetRef)
        // 首屏必须用手里那份 detail 算续播目标。走 fetching 重载即意味着又整拉了一份详情——
        // details 是实时端点、无缓存，剧集一次 3 个串行 HTTP，首屏延迟直接翻倍。
        assertEquals(0, resolveTarget.fetchingResolveCount)
    }

    @Test
    fun defaultSeasonIsTheSeasonOfTheResumeTarget() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val detail = seriesDetail(
            seasons = listOf(season(1), season(2)),
            episodes = listOf(
                episode("e1", 1, 1, WatchStatus.Watched),
                episode("s2e1", 2, 1, WatchStatus.InProgress, lastPlayed = "2026-03-01T00:00:00Z"),
            ),
        )
        val holder = holder(scope, detail, targetEpisodeId = "s2e1")

        scope.advanceUntilIdle()

        val content = assertIs<DetailsUiState.Content>(holder.state.value)
        assertEquals(2, content.selectedSeasonNumber)
        assertEquals(listOf("s2e1"), content.seasonEpisodes.map { it.id.value })
        assertEquals(MediaRef(serverId, MediaId("s2e1")), content.playbackTargetRef)
        assertEquals(MediaRef(serverId, MediaId("s2e1")), content.selectedEpisodeRef)
    }

    @Test
    fun seriesWithoutResumeDefaultsToFirstSeasonPreviewWithoutSelectedEpisode() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val detail = seriesDetail(
            seasons = listOf(
                season(1, overview = "Season one overview"),
                season(2, overview = "Season two overview"),
            ),
            episodes = listOf(
                episode("s2e1", 2, 1, WatchStatus.Unwatched),
                episode("e1", 1, 1, WatchStatus.Unwatched),
            ),
        )
        val holder = holder(scope, detail, targetEpisodeId = null)

        scope.advanceUntilIdle()

        val content = assertIs<DetailsUiState.Content>(holder.state.value)
        assertEquals(1, content.selectedSeasonNumber)
        assertEquals("Season one overview", content.overview)
        assertEquals(MediaRef(serverId, MediaId("e1")), content.playbackTargetRef)
        assertNull(content.selectedEpisodeRef)
    }

    @Test
    fun selectSeasonRecomputesEpisodesOverviewAndTarget() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val detail = seriesDetail(
            seasons = listOf(
                season(1, overview = "Season one overview"),
                season(2, overview = "Season two overview"),
            ),
            episodes = listOf(
                episode("e1", 1, 1, WatchStatus.Unwatched),
                episode("s2e1", 2, 1, WatchStatus.Unwatched),
            ),
        )
        val holder = holder(scope, detail, targetEpisodeId = "e1")
        scope.advanceUntilIdle()

        holder.selectSeason(2)
        scope.advanceUntilIdle()

        val content = assertIs<DetailsUiState.Content>(holder.state.value)
        assertEquals(2, content.selectedSeasonNumber)
        assertEquals(listOf("s2e1"), content.seasonEpisodes.map { it.id.value })
        assertEquals("Season two overview", content.overview)
        assertEquals(MediaRef(serverId, MediaId("s2e1")), content.playbackTargetRef)
        assertNull(content.selectedEpisodeRef)
    }

    @Test
    fun selectEpisodeSwitchesToEpisodeOverviewAndSelectedEpisode() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val detail = seriesDetail(
            seasons = listOf(season(1, overview = "Season one overview")),
            episodes = listOf(
                episode("e1", 1, 1, WatchStatus.Unwatched, overview = "Episode one overview"),
                episode("e2", 1, 2, WatchStatus.Unwatched),
            ),
        )
        val holder = holder(scope, detail, targetEpisodeId = null)
        scope.advanceUntilIdle()

        val episodeRef = MediaRef(serverId, MediaId("e1"))
        holder.selectEpisode(episodeRef)
        scope.advanceUntilIdle()

        val content = assertIs<DetailsUiState.Content>(holder.state.value)
        assertEquals(episodeRef, content.playbackTargetRef)
        assertEquals(episodeRef, content.selectedEpisodeRef)
        assertEquals("Episode one overview", content.overview)
    }

    @Test
    fun selectSeasonClearsSelectedEpisodeAndUsesSeasonOverview() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val detail = seriesDetail(
            seasons = listOf(
                season(1, overview = "Season one overview"),
                season(2, overview = "Season two overview"),
            ),
            episodes = listOf(
                episode("e1", 1, 1, WatchStatus.Unwatched, overview = "Episode one overview"),
                episode("s2e1", 2, 1, WatchStatus.Unwatched),
            ),
        )
        val holder = holder(scope, detail, targetEpisodeId = null)
        scope.advanceUntilIdle()

        holder.selectEpisode(MediaRef(serverId, MediaId("e1")))
        scope.advanceUntilIdle()
        holder.selectSeason(1)
        scope.advanceUntilIdle()

        val content = assertIs<DetailsUiState.Content>(holder.state.value)
        assertEquals(1, content.selectedSeasonNumber)
        assertEquals("Season one overview", content.overview)
        assertEquals(MediaRef(serverId, MediaId("e1")), content.playbackTargetRef)
        assertNull(content.selectedEpisodeRef)
    }

    @Test
    fun resolvePlaybackPopulatesTracksFromSelectedSource() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val detail = movieDetail()
        val holder = holder(scope, detail, targetEpisodeId = null)

        scope.advanceUntilIdle()

        val content = assertIs<DetailsUiState.Content>(holder.state.value)
        assertNull(content.tracksError)
        assertEquals("a1", content.selectedTracks.audioTrackId)
        assertTrue(content.tracks!!.audio.isNotEmpty())
    }

    @Test
    fun requestedPlaybackTargetUsesThatEpisodeForButtonSeasonAndTracks() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val requestedTarget = MediaRef(serverId, MediaId("s2e1"))
        val playbackUseCase = FakePlaybackUseCase()
        val detail = seriesDetail(
            seasons = listOf(season(1), season(2)),
            episodes = listOf(
                episode("e1", 1, 1, WatchStatus.InProgress, lastPlayed = "2026-03-01T00:00:00Z"),
                episode("s2e1", 2, 1, WatchStatus.InProgress, lastPlayed = "2026-02-01T00:00:00Z"),
            ),
        )
        val holder = holder(
            scope = scope,
            detail = detail,
            targetEpisodeId = "e1",
            playbackUseCase = playbackUseCase,
            requestedPlaybackTargetRef = requestedTarget,
        )

        scope.advanceUntilIdle()

        val content = assertIs<DetailsUiState.Content>(holder.state.value)
        assertEquals(2, content.selectedSeasonNumber)
        assertEquals(requestedTarget, content.playbackTargetRef)
        assertEquals("继续 季2 - 集1", content.playbackButton.text)
        assertEquals(requestedTarget, playbackUseCase.lastResolvedRef)
    }

    @Test
    fun resolvePlaybackFailureRetriesAndKeepsErrorStateWithoutFabricatingTracks() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val detail = movieDetail()
        val playbackUseCase = FakePlaybackUseCase(failuresBeforeSuccess = Int.MAX_VALUE)
        val holder = holder(scope, detail, targetEpisodeId = null, playbackUseCase = playbackUseCase)

        scope.advanceUntilIdle()

        val content = assertIs<DetailsUiState.Content>(holder.state.value)
        assertNull(content.tracks)
        assertEquals(TrackPreviewState.Unavailable, content.trackPreviewState)
        assertEquals("resolve failed", content.tracksError)
        assertEquals(3, playbackUseCase.resolveCount)
    }

    @Test
    fun selectAudioTrackPersistsSelection() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val trackRepo = RecordingTrackSelectionRepository()
        val holder = holder(scope, movieDetail(), targetEpisodeId = null, trackRepo = trackRepo)
        scope.advanceUntilIdle()

        holder.selectAudioTrack("a2")
        scope.advanceUntilIdle()

        val content = assertIs<DetailsUiState.Content>(holder.state.value)
        assertEquals("a2", content.selectedTracks.audioTrackId)
        assertEquals("a2", trackRepo.lastWritten?.audioTrackId)
    }

    @Test
    fun selectAudioTrackPersistsSelectionForPlaybackTarget() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val targetRef = MediaRef(serverId, MediaId("s2e1"))
        val trackRepo = RecordingTrackSelectionRepository()
        val detail = seriesDetail(
            seasons = listOf(season(2)),
            episodes = listOf(episode("s2e1", 2, 1, WatchStatus.InProgress)),
        )
        val holder = holder(
            scope = scope,
            detail = detail,
            targetEpisodeId = "s2e1",
            requestedPlaybackTargetRef = targetRef,
            trackRepo = trackRepo,
        )
        scope.advanceUntilIdle()

        holder.selectAudioTrack("a2")
        scope.advanceUntilIdle()

        assertEquals(targetRef, trackRepo.lastWrittenRef)
        assertEquals("a2", trackRepo.lastWritten?.audioTrackId)
    }

    @Test
    fun externalTrackSelectionWriteSyncsIntoDetailsAfterTracksResolved() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val trackRepo = RecordingTrackSelectionRepository()
        val holder = holder(scope, movieDetail(), targetEpisodeId = null, trackRepo = trackRepo)
        scope.advanceUntilIdle()

        // Simulate the player overlay persisting a different audio track to the same repository.
        trackRepo.set(MediaRef(serverId, MediaId("movie-1")), UserTrackSelection(audioTrackId = "a2"))
        scope.advanceUntilIdle()

        val content = assertIs<DetailsUiState.Content>(holder.state.value)
        assertEquals("a2", content.selectedTracks.audioTrackId)
    }

    @Test
    fun selectAudioTrackPersistsToPlaybackTargetEpisodeRefForSeries() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val trackRepo = RecordingTrackSelectionRepository()
        val detail = seriesDetail(
            seasons = listOf(season(1)),
            episodes = listOf(episode("s1e1", 1, 1, WatchStatus.InProgress, lastPlayed = "2026-03-01T00:00:00Z")),
        )
        val holder = holder(scope, detail, targetEpisodeId = "s1e1", trackRepo = trackRepo)
        scope.advanceUntilIdle()

        holder.selectAudioTrack("a2")
        scope.advanceUntilIdle()

        // The player prepares with the episode ref, so the selection must be keyed by that episode —
        // not the series ref (the bug: written to series, read back by episode, never applied).
        assertEquals(MediaRef(serverId, MediaId("s1e1")), trackRepo.lastWrittenRef)
        assertEquals("a2", trackRepo.lastWritten?.audioTrackId)
    }

    @Test
    fun toggleWatchedMarksPlaybackTargetEpisodeWatchedAndRoundTrips() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val targetRef = MediaRef(serverId, MediaId("s2e1"))
        val userData = RecordingMediaUserDataUseCase()
        val detail = seriesDetail(
            seasons = listOf(season(2)),
            episodes = listOf(episode("s2e1", 2, 1, WatchStatus.Unwatched)),
        )
        val holder = holder(
            scope = scope,
            detail = detail,
            targetEpisodeId = "s2e1",
            requestedPlaybackTargetRef = targetRef,
            mediaUserDataUseCase = userData,
        )
        scope.advanceUntilIdle()

        val before = assertIs<DetailsUiState.Content>(holder.state.value)
        assertEquals(false, before.currentTargetWatched)

        holder.toggleWatched()
        scope.advanceUntilIdle()

        val after = assertIs<DetailsUiState.Content>(holder.state.value)
        assertEquals(true, after.currentTargetWatched)
        assertEquals(targetRef, userData.lastMarkedWatched)
        assertNull(userData.lastMarkedUnwatched)
    }

    @Test
    fun toggleEpisodeWatchedMarksThatEpisodeIndependentlyOfPlaybackTarget() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val userData = RecordingMediaUserDataUseCase()
        val detail = seriesDetail(
            seasons = listOf(season(1)),
            episodes = listOf(
                episode("e1", 1, 1, WatchStatus.Unwatched),
                episode("e2", 1, 2, WatchStatus.Unwatched),
            ),
        )
        val holder = holder(
            scope = scope,
            detail = detail,
            targetEpisodeId = "e1",
            mediaUserDataUseCase = userData,
        )
        scope.advanceUntilIdle()

        val e2Ref = MediaRef(serverId, MediaId("e2"))
        val before = assertIs<DetailsUiState.Content>(holder.state.value)
        assertEquals(false, before.episodeWatched(before.seasonEpisodes.first { it.id.value == "e2" }))

        holder.toggleEpisodeWatched(e2Ref)
        scope.advanceUntilIdle()

        val after = assertIs<DetailsUiState.Content>(holder.state.value)
        assertEquals(true, after.episodeWatched(after.seasonEpisodes.first { it.id.value == "e2" }))
        // 集级切换作用于该集自身 ref，不动播放目标（e1）已看态。
        assertEquals(e2Ref, userData.lastMarkedWatched)
        assertEquals(false, after.currentTargetWatched)
    }

    @Test
    fun toggleEpisodeFavoriteFlipsThatEpisodeFavoriteOptimistically() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val detail = seriesDetail(
            seasons = listOf(season(1)),
            episodes = listOf(episode("e1", 1, 1, WatchStatus.Unwatched)),
        )
        val holder = holder(scope = scope, detail = detail, targetEpisodeId = "e1")
        scope.advanceUntilIdle()

        val e1Ref = MediaRef(serverId, MediaId("e1"))
        val before = assertIs<DetailsUiState.Content>(holder.state.value)
        assertEquals(false, before.seasonEpisodes.first().isFavorite)

        holder.toggleEpisodeFavorite(e1Ref)
        scope.advanceUntilIdle()

        val after = assertIs<DetailsUiState.Content>(holder.state.value)
        assertEquals(true, after.seasonEpisodes.first().isFavorite)
        assertEquals(true, after.detail.episodes.first().isFavorite)
    }

    @Test
    fun toggleWatchedUnmarksWhenAlreadyWatched() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val targetRef = MediaRef(serverId, MediaId("s2e1"))
        val userData = RecordingMediaUserDataUseCase()
        val detail = seriesDetail(
            seasons = listOf(season(2)),
            episodes = listOf(episode("s2e1", 2, 1, WatchStatus.Watched)),
        )
        val holder = holder(
            scope = scope,
            detail = detail,
            targetEpisodeId = "s2e1",
            requestedPlaybackTargetRef = targetRef,
            mediaUserDataUseCase = userData,
        )
        scope.advanceUntilIdle()

        val before = assertIs<DetailsUiState.Content>(holder.state.value)
        assertEquals(true, before.currentTargetWatched)

        holder.toggleWatched()
        scope.advanceUntilIdle()

        val after = assertIs<DetailsUiState.Content>(holder.state.value)
        assertEquals(false, after.currentTargetWatched)
        assertEquals(targetRef, userData.lastMarkedUnwatched)
        assertNull(userData.lastMarkedWatched)
    }

    @Test
    fun forceRefreshShowsRefreshingWhileReloadingThenClearsOnSuccess() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val repo = MutableMediaRepository(movieDetail())
        val holder = holderWith(scope, repo)
        scope.advanceUntilIdle()
        assertIs<DetailsUiState.Content>(holder.state.value)
        val callsBefore = repo.detailsCount

        // 门闩挂住重读，观察刷新进行中：Content 保留、isRefreshing 置真、不闪 Loading。
        val gate = CompletableDeferred<Unit>()
        repo.gate = gate
        holder.forceRefresh()
        scope.advanceUntilIdle()
        holder.forceRefresh()
        scope.runCurrent()

        val mid = assertIs<DetailsUiState.Content>(holder.state.value)
        assertTrue(mid.isRefreshing)
        assertEquals(callsBefore + 1, repo.detailsCount)

        gate.complete(Unit)
        scope.advanceUntilIdle()

        val done = assertIs<DetailsUiState.Content>(holder.state.value)
        assertEquals(false, done.isRefreshing)
    }

    @Test
    fun forceRefreshFailureKeepsOldContentAndClearsRefreshing() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val repo = MutableMediaRepository(movieDetail())
        val holder = holderWith(scope, repo)
        scope.advanceUntilIdle()
        val before = assertIs<DetailsUiState.Content>(holder.state.value)

        // ADR-0041 §4.5：重读失败保留旧内容、仅清 isRefreshing，不覆盖为 Error、不伪造成功。
        repo.failNext = true
        holder.forceRefresh()
        scope.advanceUntilIdle()

        val after = assertIs<DetailsUiState.Content>(holder.state.value)
        assertEquals(false, after.isRefreshing)
        assertEquals(before.detail.title, after.detail.title)
    }

    @Test
    fun forceRefreshFromErrorStateFallsBackToFullLoad() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val repo = MutableMediaRepository(movieDetail(), failFirstLoad = true)
        val holder = holderWith(scope, repo)
        scope.advanceUntilIdle()
        assertIs<DetailsUiState.Error>(holder.state.value)

        // 非 Content 态（Error）退化为整页 load，可从错误恢复到 Content。
        repo.failNext = false
        holder.forceRefresh()
        scope.advanceUntilIdle()

        assertIs<DetailsUiState.Content>(holder.state.value)
    }

    @Test
    fun playbackProgressRefreshOnReturnKeepsExistingDetailsVisible() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val repo = MutableMediaRepository(movieDetail())
        val changeBus = TestDataChangeBus()
        val holder = holderWith(scope, repo, changeBus)
        scope.advanceUntilIdle()
        val before = assertIs<DetailsUiState.Content>(holder.state.value)

        val gate = CompletableDeferred<Unit>()
        repo.detail = repo.detail.copy(title = "Updated after playback")
        repo.gate = gate
        changeBus.emit(DataChangeEvent.PlaybackProgressChanged(repo.detail.ref))
        scope.runCurrent()
        holder.onVisible()
        scope.runCurrent()

        val refreshing = assertIs<DetailsUiState.Content>(holder.state.value)
        assertEquals(before.detail.title, refreshing.detail.title)
        assertTrue(refreshing.isRefreshing)

        gate.complete(Unit)
        scope.advanceUntilIdle()

        val updated = assertIs<DetailsUiState.Content>(holder.state.value)
        assertEquals("Updated after playback", updated.detail.title)
        assertEquals(false, updated.isRefreshing)
    }

    private fun holderWith(
        scope: TestScope,
        repo: MutableMediaRepository,
        dataChangeBus: DataChangeBus = TestDataChangeBus(),
    ): DetailsStateHolder =
        DetailsStateHolder(
            mediaRepo = repo,
            playbackUseCase = FakePlaybackUseCase(),
            resolvePlaybackTargetUseCase = FakeResolvePlaybackTargetUseCase(null, repo.detail.ref),
            trackSelectionRepository = RecordingTrackSelectionRepository(),
            mediaUserDataUseCase = RecordingMediaUserDataUseCase(),
            dataChangeBus = dataChangeBus,
            ref = repo.detail.ref,
            requestedPlaybackTargetRef = null,
            scope = scope,
        )

    private class MutableMediaRepository(
        var detail: MediaDetail,
        failFirstLoad: Boolean = false,
    ) : MediaRepository {
        var failNext: Boolean = failFirstLoad
        var detailsCount: Int = 0
        var gate: CompletableDeferred<Unit>? = null
        override suspend fun libraries(query: me.paxton.yanamix.domain.media.LibraryQuery) = error("not needed")
        override suspend fun latest(query: me.paxton.yanamix.domain.media.MediaQuery) = error("not needed")
        override suspend fun browse(query: me.paxton.yanamix.domain.media.MediaQuery) = error("not needed")
        override suspend fun genres(query: me.paxton.yanamix.domain.media.GenreQuery) = error("not needed")
        override suspend fun search(query: me.paxton.yanamix.domain.media.SearchQuery) = error("not needed")
        override suspend fun details(ref: MediaRef): DomainResult<MediaDetail> {
            detailsCount++
            gate?.await()
            return if (failNext) {
                DomainResult.Failure(DomainError.ExternalFailure("refresh failed"))
            } else {
                DomainResult.Success(detail)
            }
        }
        override suspend fun personDetails(ref: me.paxton.yanamix.domain.id.PersonRef) = error("not needed")
        override suspend fun setFavorite(ref: MediaRef, favorite: Boolean): DomainResult<Unit> = DomainResult.Success(Unit)
    }

    private fun holder(
        scope: TestScope,
        detail: MediaDetail,
        targetEpisodeId: String?,
        resolvePlaybackFails: Boolean = false,
        playbackUseCase: FakePlaybackUseCase = FakePlaybackUseCase(resolvePlaybackFails),
        requestedPlaybackTargetRef: MediaRef? = null,
        trackRepo: TrackSelectionRepository = RecordingTrackSelectionRepository(),
        mediaUserDataUseCase: MediaUserDataUseCase = RecordingMediaUserDataUseCase(),
        resolveTargetUseCase: FakeResolvePlaybackTargetUseCase =
            FakeResolvePlaybackTargetUseCase(targetEpisodeId, detail.ref),
    ): DetailsStateHolder = DetailsStateHolder(
        mediaRepo = FakeMediaRepository(detail),
        playbackUseCase = playbackUseCase,
        resolvePlaybackTargetUseCase = resolveTargetUseCase,
        trackSelectionRepository = trackRepo,
        mediaUserDataUseCase = mediaUserDataUseCase,
        dataChangeBus = TestDataChangeBus(),
        ref = detail.ref,
        requestedPlaybackTargetRef = requestedPlaybackTargetRef,
        scope = scope,
    )

    private fun seriesDetail(seasons: List<SeasonSummary>, episodes: List<EpisodeSummary>): MediaDetail = MediaDetail(
        ref = seriesRef,
        title = "Series",
        type = MediaType.Series,
        overview = "Series overview",
        seasons = seasons,
        episodes = episodes,
    )

    private fun movieDetail(): MediaDetail = MediaDetail(
        ref = MediaRef(serverId, MediaId("movie-1")),
        title = "Movie",
        type = MediaType.Movie,
    )

    private fun season(number: Int, overview: String? = null): SeasonSummary =
        SeasonSummary(MediaId("season-$number"), "Season $number", seasonNumber = number, overview = overview)

    private fun episode(
        id: String,
        season: Int,
        number: Int,
        status: WatchStatus,
        lastPlayed: String? = null,
        overview: String? = null,
    ): EpisodeSummary = EpisodeSummary(
        id = MediaId(id),
        title = "Episode $id",
        overview = overview,
        seasonNumber = season,
        episodeNumber = number,
        watchedState = WatchedState(
            serverId = serverId,
            userId = UserId("user-1"),
            mediaId = MediaId(id),
            status = status,
            position = if (status == WatchStatus.InProgress) PlaybackPosition(5.minutes, 40.minutes) else null,
            lastPlayedDate = lastPlayed?.let { Instant.parse(it) },
        ),
    )

    private class FakeMediaRepository(private val detail: MediaDetail) : MediaRepository {
        override suspend fun libraries(query: me.paxton.yanamix.domain.media.LibraryQuery) = error("not needed")
        override suspend fun latest(query: me.paxton.yanamix.domain.media.MediaQuery) = error("not needed")
        override suspend fun browse(query: me.paxton.yanamix.domain.media.MediaQuery) = error("not needed")
        override suspend fun genres(query: me.paxton.yanamix.domain.media.GenreQuery) = error("not needed")
        override suspend fun search(query: me.paxton.yanamix.domain.media.SearchQuery) = error("not needed")
        override suspend fun details(ref: MediaRef): DomainResult<MediaDetail> = DomainResult.Success(detail)
        override suspend fun personDetails(ref: me.paxton.yanamix.domain.id.PersonRef) = error("not needed")
        override suspend fun setFavorite(ref: MediaRef, favorite: Boolean): DomainResult<Unit> = DomainResult.Success(Unit)
    }

    private class FakeResolvePlaybackTargetUseCase(
        private val targetEpisodeId: String?,
        private val selfRef: MediaRef,
    ) : ResolvePlaybackTargetUseCase {
        /** 详情页现在只走纯函数重载；此计数用于钉住「首屏不再为算续播目标重拉详情」。 */
        var fetchingResolveCount: Int = 0

        override suspend fun resolve(ref: MediaRef): DomainResult<MediaRef> {
            fetchingResolveCount++
            return DomainResult.Success(target(ref))
        }

        override fun resolve(detail: MediaDetail, seriesRef: MediaRef): MediaRef = target(seriesRef)

        private fun target(ref: MediaRef): MediaRef =
            targetEpisodeId?.let { MediaRef(ref.serverId, MediaId(it)) } ?: selfRef
    }

    private class FakePlaybackUseCase(
        private val fails: Boolean = false,
        private val failuresBeforeSuccess: Int = if (fails) Int.MAX_VALUE else 0,
    ) : PlaybackUseCase {
        var lastResolvedRef: MediaRef? = null
        var resolveCount: Int = 0

        override suspend fun prepare(request: PlaybackPrepareRequest): DomainResult<PreparedPlayback> = error("not needed")
        override suspend fun resolvePlayback(ref: MediaRef): DomainResult<PlayerMedia> {
            lastResolvedRef = ref
            resolveCount++
            if (resolveCount <= failuresBeforeSuccess) return DomainResult.Failure(DomainError.ExternalFailure("resolve failed"))
            val tracks = PlayerTracks(
                audio = listOf(PlayerAudioTrack("a1", "aac", "eng"), PlayerAudioTrack("a2", "aac", "jpn")),
            )
            return DomainResult.Success(
                PlayerMedia(
                    id = ref.mediaId.value,
                    tracks = tracks,
                    sources = listOf(
                        PlayerMediaSource(
                            id = "src",
                            uri = "fake://x",
                            tracks = tracks,
                            selectedTracks = SelectedTrackState(audioTrackId = "a1", sourceId = "src"),
                        ),
                    ),
                ),
            )
        }
        override suspend fun reportStarted(session: PlaybackSessionRef, position: kotlin.time.Duration): DomainResult<Unit> = error("not needed")
        override suspend fun reportProgress(session: PlaybackSessionRef, position: kotlin.time.Duration, reason: PlaybackProgressReason, isPaused: Boolean): DomainResult<Unit> = error("not needed")
        override suspend fun reportCompleted(session: PlaybackSessionRef, position: kotlin.time.Duration): DomainResult<Unit> = error("not needed")
        override suspend fun reportStopped(session: PlaybackSessionRef, position: kotlin.time.Duration): DomainResult<Unit> = error("not needed")
        override suspend fun close(session: PlaybackSessionRef): DomainResult<Unit> = error("not needed")
    }

    private class RecordingTrackSelectionRepository : TrackSelectionRepository {
        var lastWrittenRef: MediaRef? = null
        var lastWritten: UserTrackSelection? = null
        private val storage = mutableMapOf<MediaRef, UserTrackSelection>()
        private val writes = MutableSharedFlow<MediaRef>(extraBufferCapacity = 64)
        override suspend fun get(ref: MediaRef): DomainResult<UserTrackSelection?> = DomainResult.Success(storage[ref])
        override suspend fun set(ref: MediaRef, selection: UserTrackSelection): DomainResult<Unit> {
            lastWrittenRef = ref
            lastWritten = selection
            storage[ref] = selection
            writes.tryEmit(ref)
            return DomainResult.Success(Unit)
        }
        override fun observe(ref: MediaRef): Flow<UserTrackSelection?> =
            merge(flow { emit(storage[ref]) }, writes.filter { it == ref }.map { storage[ref] })
    }

    private class RecordingMediaUserDataUseCase : MediaUserDataUseCase {
        var lastMarkedWatched: MediaRef? = null
        var lastMarkedUnwatched: MediaRef? = null
        override suspend fun markWatched(ref: MediaRef): DomainResult<Unit> {
            lastMarkedWatched = ref
            return DomainResult.Success(Unit)
        }
        override suspend fun markUnwatched(ref: MediaRef): DomainResult<Unit> {
            lastMarkedUnwatched = ref
            return DomainResult.Success(Unit)
        }
    }

    private class TestDataChangeBus : DataChangeBus {
        // DataChangeBus.emit 是非挂起 API；测试总线需要与生产总线一样提供即时发送缓冲，避免 tryEmit
        // 在 StandardTestDispatcher 尚未恢复 collector 的同一调度片内丢弃事件。
        private val _events = MutableSharedFlow<DataChangeEvent>(extraBufferCapacity = 1)
        override val events: SharedFlow<DataChangeEvent> = _events
        override fun emit(event: DataChangeEvent) {
            _events.tryEmit(event)
        }
    }
}
