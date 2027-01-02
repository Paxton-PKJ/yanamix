package me.paxton.yanamix.feature.details

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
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
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.SeasonSummary
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.ui.strings.resolve
import me.paxton.yanamix.domain.playback.PlaybackPosition
import me.paxton.yanamix.domain.playback.PlaybackSessionRef
import me.paxton.yanamix.domain.playback.UserTrackSelection
import me.paxton.yanamix.domain.playback.WatchStatus
import me.paxton.yanamix.domain.playback.WatchedState
import me.paxton.yanamix.domain.repository.CachedMediaSummarySource
import me.paxton.yanamix.domain.repository.DataChangeBus
import me.paxton.yanamix.domain.repository.DataChangeEvent
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.domain.repository.Resource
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
        assertEquals("继续 季2 - 集1", content.playbackButton.text.resolve(AppDisplayLanguage.SimplifiedChinese))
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
        assertEquals("resolve failed", content.tracksError?.message)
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
    fun toggleWatchedMarksDetailSeriesInsteadOfWatchedPlaybackEpisode() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val targetRef = MediaRef(serverId, MediaId("s2e1"))
        val userData = RecordingMediaUserDataUseCase()
        // 主体（根）未看、当前播放目标集已看：两个状态相反，用来钉住主按钮读的是主体而非播放目标。
        val detail = seriesDetail(
            seasons = listOf(season(2)),
            episodes = listOf(episode("s2e1", 2, 1, WatchStatus.Watched)),
            rootWatched = WatchStatus.Unwatched,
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
        assertEquals(targetRef, before.playbackTargetRef)
        assertEquals(false, before.detailWatched)

        holder.toggleWatched()
        scope.advanceUntilIdle()

        val after = assertIs<DetailsUiState.Content>(holder.state.value)
        assertEquals(true, after.detailWatched)
        // 主按钮写的是详情主体（剧集根 ref），不写当前播放目标集；集自身状态本次不变。
        assertEquals(listOf(seriesRef), userData.markedWatchedRefs)
        assertTrue(userData.markedUnwatchedRefs.isEmpty())
        assertEquals(
            WatchStatus.Watched,
            after.detail.episodes.first { it.id.value == "s2e1" }.watchedState?.status,
        )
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
        // 集级切换作用于该集自身 ref，不动详情主体（根）已看态——即使该集正是播放目标。
        assertEquals(e2Ref, userData.lastMarkedWatched)
        assertEquals(false, after.detailWatched)
    }

    @Test
    fun selectingEpisodesAndSeasonsDoesNotChangeDetailWatched() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val userData = RecordingMediaUserDataUseCase()
        val detail = seriesDetail(
            seasons = listOf(season(1), season(2)),
            episodes = listOf(
                episode("e1", 1, 1, WatchStatus.Watched),
                episode("e2", 2, 1, WatchStatus.Unwatched),
            ),
            rootWatched = WatchStatus.Unwatched,
        )
        val holder = holder(
            scope = scope,
            detail = detail,
            targetEpisodeId = "e1",
            mediaUserDataUseCase = userData,
        )
        scope.advanceUntilIdle()

        val loaded = assertIs<DetailsUiState.Content>(holder.state.value)
        assertEquals(MediaRef(serverId, MediaId("e1")), loaded.playbackTargetRef)
        assertEquals(false, loaded.detailWatched)

        holder.selectEpisode(MediaRef(serverId, MediaId("e2")))
        scope.advanceUntilIdle()
        val switchedEpisode = assertIs<DetailsUiState.Content>(holder.state.value)
        assertEquals(MediaRef(serverId, MediaId("e2")), switchedEpisode.playbackTargetRef)
        assertEquals(false, switchedEpisode.detailWatched)

        holder.selectSeason(1)
        scope.advanceUntilIdle()
        val switchedSeason = assertIs<DetailsUiState.Content>(holder.state.value)
        assertEquals(1, switchedSeason.selectedSeasonNumber)
        assertEquals(false, switchedSeason.detailWatched, "切集 / 切季改的是播放目标，主按钮状态不动")

        assertTrue(userData.markedWatchedRefs.isEmpty(), "选择集 / 季不得触发任何已看写入")
        assertTrue(userData.markedUnwatchedRefs.isEmpty(), "选择集 / 季不得触发任何取消已看写入")
    }

    @Test
    fun successfulDetailWatchedOverrideSurvivesSelectionChanges() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val userData = RecordingMediaUserDataUseCase()
        val detail = seriesDetail(
            seasons = listOf(season(1), season(2)),
            episodes = listOf(
                episode("e1", 1, 1, WatchStatus.Unwatched),
                episode("e2", 2, 1, WatchStatus.Unwatched),
            ),
            rootWatched = WatchStatus.Unwatched,
        )
        val holder = holder(
            scope = scope,
            detail = detail,
            targetEpisodeId = "e1",
            mediaUserDataUseCase = userData,
        )
        scope.advanceUntilIdle()

        holder.toggleWatched()
        scope.advanceUntilIdle()
        assertEquals(true, assertIs<DetailsUiState.Content>(holder.state.value).detailWatched)

        holder.selectEpisode(MediaRef(serverId, MediaId("e2")))
        scope.advanceUntilIdle()
        holder.selectSeason(1)
        scope.advanceUntilIdle()

        val after = assertIs<DetailsUiState.Content>(holder.state.value)
        assertEquals(true, after.detailWatched, "主体写回后的乐观覆盖不得被切集 / 切季清掉")
        assertTrue(after.detail.episodes.none { after.episodeWatched(it) }, "主体标记不得级联到任何集")
        assertEquals(listOf(seriesRef), userData.markedWatchedRefs, "恰好一次主体写入")
        assertTrue(userData.markedUnwatchedRefs.isEmpty())
    }

    @Test
    fun togglingSelectedEpisodeDoesNotChangeDetailWatched() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val userData = RecordingMediaUserDataUseCase()
        val detail = seriesDetail(
            seasons = listOf(season(1)),
            episodes = listOf(
                episode("e1", 1, 1, WatchStatus.Unwatched),
                episode("e2", 1, 2, WatchStatus.Unwatched),
            ),
            rootWatched = WatchStatus.Unwatched,
        )
        val holder = holder(
            scope = scope,
            detail = detail,
            targetEpisodeId = "e1",
            mediaUserDataUseCase = userData,
        )
        scope.advanceUntilIdle()

        val e1Ref = MediaRef(serverId, MediaId("e1"))
        assertEquals(e1Ref, assertIs<DetailsUiState.Content>(holder.state.value).playbackTargetRef)

        holder.toggleEpisodeWatched(e1Ref)
        scope.advanceUntilIdle()

        val after = assertIs<DetailsUiState.Content>(holder.state.value)
        assertTrue(after.episodeWatched(after.seasonEpisodes.first { it.id.value == "e1" }))
        assertEquals(false, after.detailWatched, "集按钮（即使该集正是播放目标）不得改变主体状态")
        assertEquals(listOf(e1Ref), userData.markedWatchedRefs)
        assertTrue(userData.markedUnwatchedRefs.isEmpty())
    }

    @Test
    fun movieDetailWatchedStillRoundTripsOnItsOwnRef() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val userData = RecordingMediaUserDataUseCase()
        val detail = movieDetail(rootWatched = WatchStatus.Unwatched)
        val movieRef = detail.ref
        val holder = holder(
            scope = scope,
            detail = detail,
            targetEpisodeId = null,
            mediaUserDataUseCase = userData,
        )
        scope.advanceUntilIdle()

        assertEquals(movieRef, assertIs<DetailsUiState.Content>(holder.state.value).playbackTargetRef)
        assertEquals(false, assertIs<DetailsUiState.Content>(holder.state.value).detailWatched)

        holder.toggleWatched()
        scope.advanceUntilIdle()
        assertEquals(true, assertIs<DetailsUiState.Content>(holder.state.value).detailWatched)

        holder.toggleWatched()
        scope.advanceUntilIdle()
        assertEquals(false, assertIs<DetailsUiState.Content>(holder.state.value).detailWatched)

        assertEquals(listOf(movieRef), userData.markedWatchedRefs)
        assertEquals(listOf(movieRef), userData.markedUnwatchedRefs)
    }

    @Test
    fun seasonSelectionMadeWhileDetailProjectionSuspendsIsNotRolledBack() = runTest {
        // 缓存资源到达后，投影前要挂起补解析 libraryId。若投影沿用挂起前取的旧快照，
        // 挂起期间用户切到第 2 季的选择会被整体写回打回第 1 季。
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val detail = seriesDetail(
            seasons = listOf(season(1), season(2)),
            episodes = listOf(
                episode("e-1-1", season = 1, number = 1, status = WatchStatus.Unwatched),
                episode("e-2-1", season = 2, number = 1, status = WatchStatus.Unwatched),
            ),
        )
        val repo = MutableMediaRepository(detail)
        val holder = holderWith(scope, repo)
        scope.advanceUntilIdle()
        assertEquals(1, assertIs<DetailsUiState.Content>(holder.state.value).selectedSeasonNumber)

        repo.libraryIdGate = CompletableDeferred()
        scope.launch {
            repo.resourceUpdates.emit(Resource(detail, Resource.Origin.Cache, Instant.fromEpochMilliseconds(3_000L), false, null))
        }
        scope.runCurrent()
        holder.selectSeason(2)
        assertEquals(2, assertIs<DetailsUiState.Content>(holder.state.value).selectedSeasonNumber)

        repo.libraryIdGate?.complete(Unit)
        scope.advanceUntilIdle()

        val final = assertIs<DetailsUiState.Content>(holder.state.value)
        assertEquals(2, final.selectedSeasonNumber)
        assertEquals(listOf("e-2-1"), final.seasonEpisodes.map { it.id.value })
    }

    @Test
    fun movieWatchedDoesNotBounceOnPreWriteResourceReplay() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val initial = movieDetail(rootWatched = WatchStatus.Unwatched)
        val repo = MutableMediaRepository(initial)
        val holder = holderWith(scope, repo)
        scope.advanceUntilIdle()
        val observed = mutableListOf(assertIs<DetailsUiState.Content>(holder.state.value).detailWatched)

        holder.toggleWatched()
        scope.advanceUntilIdle()
        observed += assertIs<DetailsUiState.Content>(holder.state.value).detailWatched

        // Replay the pre-write detail while another resource invalidation is being delivered.
        repo.resourceUpdates.emit(Resource(initial, Resource.Origin.Cache, Instant.fromEpochMilliseconds(1_000L), false, null))
        scope.advanceUntilIdle()
        observed += assertIs<DetailsUiState.Content>(holder.state.value).detailWatched

        val confirmed = movieDetail(rootWatched = WatchStatus.Watched)
        repo.resourceUpdates.emit(Resource(confirmed, Resource.Origin.Cache, Instant.fromEpochMilliseconds(2_000L), false, null))
        scope.advanceUntilIdle()
        observed += assertIs<DetailsUiState.Content>(holder.state.value).detailWatched
        assertEquals(listOf(false, true, true, true), observed, "A successful movie mark must not bounce while local resources catch up")
    }

    @Test
    fun movieUnwatchedDoesNotBounceOnPreWriteResourceReplay() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val initial = movieDetail(rootWatched = WatchStatus.Watched)
        val repo = MutableMediaRepository(initial)
        val holder = holderWith(scope, repo)
        scope.advanceUntilIdle()
        val observed = mutableListOf(assertIs<DetailsUiState.Content>(holder.state.value).detailWatched)

        holder.toggleWatched()
        scope.advanceUntilIdle()
        observed += assertIs<DetailsUiState.Content>(holder.state.value).detailWatched

        // 写前那份「已看」资源回放：不得把刚写成功的取消标记打回 true。
        repo.resourceUpdates.emit(Resource(initial, Resource.Origin.Cache, Instant.fromEpochMilliseconds(1_000L), false, null))
        scope.advanceUntilIdle()
        observed += assertIs<DetailsUiState.Content>(holder.state.value).detailWatched

        val confirmed = movieDetail(rootWatched = WatchStatus.Unwatched)
        repo.resourceUpdates.emit(Resource(confirmed, Resource.Origin.Cache, Instant.fromEpochMilliseconds(2_000L), false, null))
        scope.advanceUntilIdle()
        observed += assertIs<DetailsUiState.Content>(holder.state.value).detailWatched
        assertEquals(listOf(true, false, false, false), observed, "取消标记成功后旧资源回放不得反转主体状态")
    }

    @Test
    fun detailWatchedOverrideReleasesAfterResourceConfirmation() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val initial = movieDetail(rootWatched = WatchStatus.Unwatched)
        val repo = MutableMediaRepository(initial)
        val holder = holderWith(scope, repo)
        scope.advanceUntilIdle()

        holder.toggleWatched()
        scope.advanceUntilIdle()
        assertEquals(true, assertIs<DetailsUiState.Content>(holder.state.value).localDetailWatchedOverride)

        // 旧资源回放不反转；覆盖仍在，因为该资源没有确认这个值。
        repo.resourceUpdates.emit(Resource(initial, Resource.Origin.Cache, Instant.fromEpochMilliseconds(1_000L), false, null))
        scope.advanceUntilIdle()
        assertEquals(true, assertIs<DetailsUiState.Content>(holder.state.value).detailWatched)

        // 资源确认 Watched：覆盖释放；同一份新资源的其它字段照常投影（不是整体冻结旧 Content）。
        val confirmed = movieDetail(rootWatched = WatchStatus.Watched).copy(title = "Movie confirmed")
        repo.resourceUpdates.emit(Resource(confirmed, Resource.Origin.Cache, Instant.fromEpochMilliseconds(2_000L), false, null))
        scope.advanceUntilIdle()
        val afterConfirmed = assertIs<DetailsUiState.Content>(holder.state.value)
        assertEquals("Movie confirmed", afterConfirmed.detail.title, "确认轮仍投影新资源全部字段，不得冻结旧 Content")
        assertEquals(true, afterConfirmed.detailWatched)
        assertNull(afterConfirmed.localDetailWatchedOverride, "详情资源确认后覆盖释放，不再永久压住真值")

        // 释放后收到相反主体状态必须正常显示：不得把乐观值永久锁在按钮上。
        repo.resourceUpdates.emit(Resource(initial, Resource.Origin.Cache, Instant.fromEpochMilliseconds(3_000L), false, null))
        scope.advanceUntilIdle()
        assertEquals(false, assertIs<DetailsUiState.Content>(holder.state.value).detailWatched)
    }

    @Test
    fun detailUnwatchedOverrideIsNotConfirmedByMissingState() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val initial = movieDetail(rootWatched = WatchStatus.Watched)
        val repo = MutableMediaRepository(initial)
        val holder = holderWith(scope, repo)
        scope.advanceUntilIdle()
        assertEquals(true, assertIs<DetailsUiState.Content>(holder.state.value).detailWatched)

        holder.toggleWatched()
        scope.advanceUntilIdle()
        val afterWrite = assertIs<DetailsUiState.Content>(holder.state.value)
        assertEquals(false, afterWrite.detailWatched)
        assertEquals(false, afterWrite.localDetailWatchedOverride)

        // watchedState 为 null 不是确认：UI 本来就可能显示 false，不能据此把覆盖清成 null。
        repo.resourceUpdates.emit(
            Resource(movieDetail(rootWatched = null), Resource.Origin.Cache, Instant.fromEpochMilliseconds(1_000L), false, null),
        )
        scope.advanceUntilIdle()
        val afterMissing = assertIs<DetailsUiState.Content>(holder.state.value)
        assertNull(afterMissing.detail.watchedState)
        assertEquals(false, afterMissing.detailWatched, "null watchedState 不得被当成「资源确认未看」")
        assertEquals(false, afterMissing.localDetailWatchedOverride)

        // 旧 Watched 资源回放同样不得反转：覆盖仍在。
        repo.resourceUpdates.emit(Resource(initial, Resource.Origin.Cache, Instant.fromEpochMilliseconds(2_000L), false, null))
        scope.advanceUntilIdle()
        val afterReplay = assertIs<DetailsUiState.Content>(holder.state.value)
        assertEquals(false, afterReplay.detailWatched, "旧 Watched 资源回放不得反转刚写成功的取消标记")
        assertEquals(false, afterReplay.localDetailWatchedOverride)

        // 显式 Unwatched 资源才构成确认并释放覆盖。
        val confirmed = movieDetail(rootWatched = WatchStatus.Unwatched)
        repo.resourceUpdates.emit(Resource(confirmed, Resource.Origin.Cache, Instant.fromEpochMilliseconds(3_000L), false, null))
        scope.advanceUntilIdle()
        val afterConfirmed = assertIs<DetailsUiState.Content>(holder.state.value)
        assertEquals(false, afterConfirmed.detailWatched)
        assertNull(afterConfirmed.localDetailWatchedOverride, "显式 Unwatched 资源确认后覆盖释放")
    }

    @Test
    fun failedDetailWatchedWriteKeepsStateAndShowsError() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val userData = RecordingMediaUserDataUseCase(failWrites = true)
        val detail = seriesDetail(
            seasons = listOf(season(1)),
            episodes = listOf(episode("e1", 1, 1, WatchStatus.Watched)),
            rootWatched = WatchStatus.Unwatched,
        )
        val holder = holder(
            scope = scope,
            detail = detail,
            targetEpisodeId = "e1",
            mediaUserDataUseCase = userData,
        )
        scope.advanceUntilIdle()

        holder.toggleWatched()
        scope.advanceUntilIdle()

        val after = assertIs<DetailsUiState.Content>(holder.state.value)
        assertEquals(false, after.detailWatched, "写失败不得伪造成功态")
        assertEquals("write failed", after.watchedError?.message)
        assertNull(after.localDetailWatchedOverride, "失败时不得留下任何乐观覆盖")
        assertEquals(WatchStatus.Unwatched, after.detail.watchedState?.status)
        assertEquals(
            WatchStatus.Watched,
            after.detail.episodes.first { it.id.value == "e1" }.watchedState?.status,
            "主体写失败不得改动子集状态",
        )
        assertEquals(listOf(seriesRef), userData.markedWatchedRefs, "写目标仍是主体 ref")
    }

    @Test
    fun delayedDetailWatchedCompletionDoesNotSwitchToNewEpisode() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        // 局部替身：记录写目标 ref，并挡住完成，直到测试显式放行。不用 sleep、不改生产调度。
        val gate = CompletableDeferred<Unit>()
        val writtenRefs = mutableListOf<MediaRef>()
        val userData = object : MediaUserDataUseCase {
            override suspend fun markWatched(ref: MediaRef): DomainResult<Unit> {
                writtenRefs += ref
                gate.await()
                return DomainResult.Success(Unit)
            }

            override suspend fun markUnwatched(ref: MediaRef): DomainResult<Unit> {
                writtenRefs += ref
                gate.await()
                return DomainResult.Success(Unit)
            }
        }
        val detail = seriesDetail(
            seasons = listOf(season(1)),
            episodes = listOf(
                episode("e1", 1, 1, WatchStatus.Unwatched),
                episode("e2", 1, 2, WatchStatus.Unwatched),
            ),
            rootWatched = WatchStatus.Unwatched,
        )
        val holder = holder(
            scope = scope,
            detail = detail,
            targetEpisodeId = "e1",
            mediaUserDataUseCase = userData,
        )
        scope.advanceUntilIdle()

        holder.toggleWatched()
        scope.runCurrent()
        assertEquals(listOf(seriesRef), writtenRefs, "写入必须先落到主体 ref")

        holder.selectEpisode(MediaRef(serverId, MediaId("e2")))
        scope.advanceUntilIdle()
        assertEquals(
            MediaRef(serverId, MediaId("e2")),
            assertIs<DetailsUiState.Content>(holder.state.value).playbackTargetRef,
        )

        gate.complete(Unit)
        scope.advanceUntilIdle()

        val after = assertIs<DetailsUiState.Content>(holder.state.value)
        assertEquals(true, after.detailWatched, "在途完成后落的是主体状态")
        assertEquals(
            MediaRef(serverId, MediaId("e2")),
            after.playbackTargetRef,
            "在途完成不得把播放目标拉回旧集",
        )
        assertTrue(after.detail.episodes.none { after.episodeWatched(it) }, "主体写入不得级联到集")
        assertEquals(listOf(seriesRef), writtenRefs, "整个过程中只写主体 ref")
    }

    @Test
    fun detailWatchedResourceMayArriveBeforeWriteCompletes() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val initial = movieDetail(rootWatched = WatchStatus.Unwatched)
        val repo = MutableMediaRepository(initial)
        // 局部替身挡住写入完成：详情资源可以先于写函数返回到达（资源先确认、写后返回的顺序）。
        val writeGate = CompletableDeferred<Unit>()
        val writtenRefs = mutableListOf<MediaRef>()
        val userData = object : MediaUserDataUseCase {
            override suspend fun markWatched(ref: MediaRef): DomainResult<Unit> {
                writtenRefs += ref
                writeGate.await()
                return DomainResult.Success(Unit)
            }

            override suspend fun markUnwatched(ref: MediaRef): DomainResult<Unit> {
                writtenRefs += ref
                writeGate.await()
                return DomainResult.Success(Unit)
            }
        }
        val holder = holderWith(scope, repo, mediaUserDataUseCase = userData)
        scope.advanceUntilIdle()
        assertEquals(false, assertIs<DetailsUiState.Content>(holder.state.value).detailWatched)

        holder.toggleWatched()
        scope.runCurrent()
        assertEquals(listOf(initial.ref), writtenRefs, "写请求已发出，但尚未完成")

        // 资源先到：此刻还没有覆盖，页面由详情资源显示 true。
        repo.resourceUpdates.emit(
            Resource(movieDetail(rootWatched = WatchStatus.Watched), Resource.Origin.Cache, Instant.fromEpochMilliseconds(1_000L), false, null),
        )
        scope.advanceUntilIdle()
        val afterResource = assertIs<DetailsUiState.Content>(holder.state.value)
        assertEquals(true, afterResource.detailWatched)
        assertNull(afterResource.localDetailWatchedOverride)

        writeGate.complete(Unit)
        scope.advanceUntilIdle()

        val afterWrite = assertIs<DetailsUiState.Content>(holder.state.value)
        assertEquals(true, afterWrite.detailWatched)
        assertNull(afterWrite.localDetailWatchedOverride, "资源已确认该值，写完成后不得再挂上永久覆盖")

        // 释放是真的：之后再收到相反主体状态必须正常显示，而不是被乐观覆盖压住。
        repo.resourceUpdates.emit(Resource(initial, Resource.Origin.Cache, Instant.fromEpochMilliseconds(2_000L), false, null))
        scope.advanceUntilIdle()
        assertEquals(false, assertIs<DetailsUiState.Content>(holder.state.value).detailWatched)
    }

    @Test
    fun detailUnwatchedResourceMayArriveBeforeWriteCompletes() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val initial = movieDetail(rootWatched = WatchStatus.Watched)
        val repo = MutableMediaRepository(initial)
        val writeGate = CompletableDeferred<Unit>()
        val writtenRefs = mutableListOf<MediaRef>()
        val userData = object : MediaUserDataUseCase {
            override suspend fun markWatched(ref: MediaRef): DomainResult<Unit> {
                writtenRefs += ref
                writeGate.await()
                return DomainResult.Success(Unit)
            }

            override suspend fun markUnwatched(ref: MediaRef): DomainResult<Unit> {
                writtenRefs += ref
                writeGate.await()
                return DomainResult.Success(Unit)
            }
        }
        val holder = holderWith(scope, repo, mediaUserDataUseCase = userData)
        scope.advanceUntilIdle()
        assertEquals(true, assertIs<DetailsUiState.Content>(holder.state.value).detailWatched)

        holder.toggleWatched()
        scope.runCurrent()
        assertEquals(listOf(initial.ref), writtenRefs, "取消标记请求已发出，但尚未完成")

        // 对称顺序：Unwatched 资源先到，写完成后不得再挂上 false 覆盖。
        repo.resourceUpdates.emit(
            Resource(movieDetail(rootWatched = WatchStatus.Unwatched), Resource.Origin.Cache, Instant.fromEpochMilliseconds(1_000L), false, null),
        )
        scope.advanceUntilIdle()
        assertEquals(false, assertIs<DetailsUiState.Content>(holder.state.value).detailWatched)

        writeGate.complete(Unit)
        scope.advanceUntilIdle()
        val afterWrite = assertIs<DetailsUiState.Content>(holder.state.value)
        assertEquals(false, afterWrite.detailWatched)
        assertNull(afterWrite.localDetailWatchedOverride, "资源已确认该值，写完成后不得再挂上永久覆盖")

        repo.resourceUpdates.emit(Resource(initial, Resource.Origin.Cache, Instant.fromEpochMilliseconds(2_000L), false, null))
        scope.advanceUntilIdle()
        assertEquals(true, assertIs<DetailsUiState.Content>(holder.state.value).detailWatched)
    }

    @Test
    fun seriesDetailWatchedHandoffIsIndependentOfSelectedEpisode() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        // 主体未看、e1 已看：两个层级状态相反，用来钉住主体覆盖的交接只看主体 ref，与播放目标无关。
        fun detail(rootStatus: WatchStatus) = seriesDetail(
            seasons = listOf(season(1), season(2)),
            episodes = listOf(
                episode("e1", 1, 1, WatchStatus.Watched),
                episode("e2", 2, 1, WatchStatus.Unwatched),
            ),
            rootWatched = rootStatus,
        )
        val initial = detail(WatchStatus.Unwatched)
        val repo = MutableMediaRepository(initial)
        val userData = RecordingMediaUserDataUseCase()
        val holder = holderWith(
            scope = scope,
            repo = repo,
            resolveTargetUseCase = FakeResolvePlaybackTargetUseCase("e1", seriesRef),
            mediaUserDataUseCase = userData,
        )
        scope.advanceUntilIdle()
        assertEquals(MediaRef(serverId, MediaId("e1")), assertIs<DetailsUiState.Content>(holder.state.value).playbackTargetRef)

        holder.toggleWatched()
        scope.advanceUntilIdle()
        assertEquals(listOf(seriesRef), userData.markedWatchedRefs)
        assertEquals(true, assertIs<DetailsUiState.Content>(holder.state.value).detailWatched)

        // 旧资源回放：主体仍是刚写成功的 true，不因资源里主体 Unwatched 而反转。
        repo.resourceUpdates.emit(Resource(initial, Resource.Origin.Cache, Instant.fromEpochMilliseconds(1_000L), false, null))
        scope.advanceUntilIdle()
        assertEquals(true, assertIs<DetailsUiState.Content>(holder.state.value).detailWatched)

        // 切集 / 切季改的是播放目标，主体覆盖不动。
        holder.selectEpisode(MediaRef(serverId, MediaId("e2")))
        scope.advanceUntilIdle()
        holder.selectSeason(1)
        scope.advanceUntilIdle()
        val switched = assertIs<DetailsUiState.Content>(holder.state.value)
        assertEquals(1, switched.selectedSeasonNumber, "选择确实发生了")
        assertEquals(true, switched.detailWatched, "主体覆盖与播放目标无关，切集 / 切季不得清除")

        // 详情资源确认主体 Watched 后交接完成：覆盖释放；集仍只有自己的状态，无级联。
        repo.resourceUpdates.emit(
            Resource(detail(WatchStatus.Watched), Resource.Origin.Cache, Instant.fromEpochMilliseconds(2_000L), false, null),
        )
        scope.advanceUntilIdle()
        val after = assertIs<DetailsUiState.Content>(holder.state.value)
        assertEquals(true, after.detailWatched)
        assertNull(after.localDetailWatchedOverride, "详情资源确认后主体覆盖释放")
        assertEquals(WatchStatus.Watched, after.detail.watchedState?.status)
        assertEquals(emptyMap(), after.episodeWatchedOverrides, "主体交接不得派生任何集级覆盖")
        assertEquals(listOf(seriesRef), userData.markedWatchedRefs, "写入只有根主体 ref，子集不派生")
        assertTrue(userData.markedUnwatchedRefs.isEmpty())
    }

    @Test
    fun summaryEmissionDoesNotRevertSuccessfulMovieWatched() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val initial = movieDetail(rootWatched = WatchStatus.Unwatched)
        val repo = MutableMediaRepository(initial)
        val summarySource = PushingCachedMediaSummarySource()
        val holder = holderWith(scope, repo, cachedSummarySource = summarySource)
        scope.advanceUntilIdle()
        assertEquals(false, assertIs<DetailsUiState.Content>(holder.state.value).detailWatched)

        holder.toggleWatched()
        scope.advanceUntilIdle()
        assertEquals(true, assertIs<DetailsUiState.Content>(holder.state.value).detailWatched)

        // 只推进摘要流（新 title）：combine 会用写前那份详情资源重投影一次，主体不得回退。
        summarySource.summaryUpdates.emit(
            Resource(
                value = summaryItem(initial.ref, MediaType.Movie).copy(title = "Summary after write"),
                origin = Resource.Origin.Cache,
                lastLoadedAt = Instant.fromEpochMilliseconds(2_000L),
                isRevalidating = false,
                lastFailure = null,
            ),
        )
        scope.advanceUntilIdle()
        val afterSummary = assertIs<DetailsUiState.Content>(holder.state.value)
        assertEquals(true, afterSummary.detailWatched, "摘要流触发重投影时旧详情不得把主体打回")
        assertEquals(true, afterSummary.localDetailWatchedOverride)

        // 详情资源确认 Watched 后释放，随后相反状态必须正常显示。
        repo.resourceUpdates.emit(
            Resource(movieDetail(rootWatched = WatchStatus.Watched), Resource.Origin.Cache, Instant.fromEpochMilliseconds(3_000L), false, null),
        )
        scope.advanceUntilIdle()
        val afterConfirmed = assertIs<DetailsUiState.Content>(holder.state.value)
        assertEquals(true, afterConfirmed.detailWatched)
        assertNull(afterConfirmed.localDetailWatchedOverride)

        repo.resourceUpdates.emit(Resource(initial, Resource.Origin.Cache, Instant.fromEpochMilliseconds(4_000L), false, null))
        scope.advanceUntilIdle()
        assertEquals(false, assertIs<DetailsUiState.Content>(holder.state.value).detailWatched, "确认释放后相反状态必须正常显示")
    }

    /**
     * 摘要阶段（完整详情尚未到达、[DetailsUiState.Content.hasFullDetailFields] == false）的 mark：
     * 写成功后摘要分支重投影与旧完整详情回放都不得把覆盖清掉，只有完整详情自己确认 Watched 才释放。
     * 摘要分支是 `applyDetailResources` 里不经 `projectContent` 的另一条提交入口——
     * 本用例专门钉住它也参与「写成功 → 资源确认」交接。
     */
    @Test
    fun summaryStageWatchedOverrideSurvivesSummaryEmissionUntilFullDetailConfirms() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val movieRef = MediaRef(serverId, MediaId("movie-1"))
        val repo = MutableMediaRepository(movieDetail(rootWatched = WatchStatus.Unwatched))
        // 完整详情被挡住：页面只能停在摘要态，摘要分支成为唯一的提交入口。
        val detailGate = CompletableDeferred<Unit>()
        repo.gate = detailGate
        val summarySource = PushingCachedMediaSummarySource()
        val userData = RecordingMediaUserDataUseCase()
        val holder = holderWith(scope, repo, cachedSummarySource = summarySource, mediaUserDataUseCase = userData)
        scope.advanceUntilIdle()

        // 初始摘要（未看）到达：页面进入摘要态。
        summarySource.summaryUpdates.emit(
            Resource(
                value = summaryItemWithWatched(movieRef, WatchStatus.Unwatched),
                origin = Resource.Origin.Cache,
                lastLoadedAt = Instant.fromEpochMilliseconds(1_000L),
                isRevalidating = false,
                lastFailure = null,
            ),
        )
        scope.advanceUntilIdle()
        val summaryStage = assertIs<DetailsUiState.Content>(holder.state.value)
        assertFalse(summaryStage.hasFullDetailFields, "完整详情仍被挡住，页面应停在摘要态")
        assertEquals("Cached Movie", summaryStage.detail.title)
        assertFalse(summaryStage.detailWatched)

        // mark 成功：乐观覆盖挂上，摘要态立即显示已看。
        holder.toggleWatched()
        scope.advanceUntilIdle()
        val afterWrite = assertIs<DetailsUiState.Content>(holder.state.value)
        assertEquals(true, afterWrite.detailWatched)
        assertEquals(true, afterWrite.localDetailWatchedOverride)
        assertEquals(listOf(movieRef), userData.markedWatchedRefs)

        // 写前那份摘要（仍未看）重新推进 combine：摘要分支重投影不得清掉刚写成功的覆盖。
        summarySource.summaryUpdates.emit(
            Resource(
                value = summaryItemWithWatched(movieRef, WatchStatus.Unwatched).copy(title = "Summary after write"),
                origin = Resource.Origin.Cache,
                lastLoadedAt = Instant.fromEpochMilliseconds(2_000L),
                isRevalidating = false,
                lastFailure = null,
            ),
        )
        scope.advanceUntilIdle()
        val afterSummaryReplay = assertIs<DetailsUiState.Content>(holder.state.value)
        assertEquals("Summary after write", afterSummaryReplay.detail.title, "摘要分支确实用新摘要重投影了页面")
        assertEquals(true, afterSummaryReplay.detailWatched, "摘要阶段重投影不得把刚写成功的已看打回")
        assertEquals(true, afterSummaryReplay.localDetailWatchedOverride)

        // 放行写前那份完整详情（仍未看）：fullDetail 交接同样不得反转。
        detailGate.complete(Unit)
        scope.advanceUntilIdle()
        val afterFullDetail = assertIs<DetailsUiState.Content>(holder.state.value)
        assertTrue(afterFullDetail.hasFullDetailFields, "完整详情已到达")
        assertEquals(true, afterFullDetail.detailWatched, "旧完整详情回放不得反转摘要阶段挂上的覆盖")
        assertEquals(true, afterFullDetail.localDetailWatchedOverride)

        // 新完整详情确认 Watched：覆盖释放。
        repo.resourceUpdates.emit(
            Resource(movieDetail(rootWatched = WatchStatus.Watched), Resource.Origin.Cache, Instant.fromEpochMilliseconds(3_000L), false, null),
        )
        scope.advanceUntilIdle()
        val afterConfirmed = assertIs<DetailsUiState.Content>(holder.state.value)
        assertEquals(true, afterConfirmed.detailWatched)
        assertNull(afterConfirmed.localDetailWatchedOverride, "完整详情确认 Watched 后覆盖释放")

        // 释放是真的：后续 Unwatched 资源正常显示未看，而不是被永久覆盖压住。
        repo.resourceUpdates.emit(
            Resource(movieDetail(rootWatched = WatchStatus.Unwatched), Resource.Origin.Cache, Instant.fromEpochMilliseconds(4_000L), false, null),
        )
        scope.advanceUntilIdle()
        assertEquals(false, assertIs<DetailsUiState.Content>(holder.state.value).detailWatched)
    }

    /** [summaryStageWatchedOverrideSurvivesSummaryEmissionUntilFullDetailConfirms] 的 unmark 对称：
     *  摘要初始已看 → 取消标记成功 → 旧 Watched 摘要与旧完整详情都不得反转，显式 Unwatched 确认后释放。 */
    @Test
    fun summaryStageUnwatchedOverrideSurvivesSummaryEmissionUntilFullDetailConfirms() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val movieRef = MediaRef(serverId, MediaId("movie-1"))
        val repo = MutableMediaRepository(movieDetail(rootWatched = WatchStatus.Watched))
        val detailGate = CompletableDeferred<Unit>()
        repo.gate = detailGate
        val summarySource = PushingCachedMediaSummarySource()
        val userData = RecordingMediaUserDataUseCase()
        val holder = holderWith(scope, repo, cachedSummarySource = summarySource, mediaUserDataUseCase = userData)
        scope.advanceUntilIdle()

        // 初始摘要已看：页面进入摘要态即显示已看。
        summarySource.summaryUpdates.emit(
            Resource(
                value = summaryItemWithWatched(movieRef, WatchStatus.Watched),
                origin = Resource.Origin.Cache,
                lastLoadedAt = Instant.fromEpochMilliseconds(1_000L),
                isRevalidating = false,
                lastFailure = null,
            ),
        )
        scope.advanceUntilIdle()
        val summaryStage = assertIs<DetailsUiState.Content>(holder.state.value)
        assertFalse(summaryStage.hasFullDetailFields, "完整详情仍被挡住，页面应停在摘要态")
        assertTrue(summaryStage.detailWatched)

        // unmark 成功：覆盖 false，摘要态立即显示未看。
        holder.toggleWatched()
        scope.advanceUntilIdle()
        val afterWrite = assertIs<DetailsUiState.Content>(holder.state.value)
        assertEquals(false, afterWrite.detailWatched)
        assertEquals(false, afterWrite.localDetailWatchedOverride)
        assertEquals(listOf(movieRef), userData.markedUnwatchedRefs)

        // 写前那份摘要（仍已看）重新推进 combine：不得把刚写成功的取消标记打回已看。
        summarySource.summaryUpdates.emit(
            Resource(
                value = summaryItemWithWatched(movieRef, WatchStatus.Watched).copy(title = "Summary after write"),
                origin = Resource.Origin.Cache,
                lastLoadedAt = Instant.fromEpochMilliseconds(2_000L),
                isRevalidating = false,
                lastFailure = null,
            ),
        )
        scope.advanceUntilIdle()
        val afterSummaryReplay = assertIs<DetailsUiState.Content>(holder.state.value)
        assertEquals("Summary after write", afterSummaryReplay.detail.title, "摘要分支确实用新摘要重投影了页面")
        assertEquals(false, afterSummaryReplay.detailWatched, "摘要阶段重投影不得把刚写成功的取消标记打回已看")
        assertEquals(false, afterSummaryReplay.localDetailWatchedOverride)

        // 放行写前那份完整详情（仍已看）：fullDetail 交接同样不得反转。
        detailGate.complete(Unit)
        scope.advanceUntilIdle()
        val afterFullDetail = assertIs<DetailsUiState.Content>(holder.state.value)
        assertTrue(afterFullDetail.hasFullDetailFields, "完整详情已到达")
        assertEquals(false, afterFullDetail.detailWatched, "旧完整详情回放不得反转摘要阶段挂上的覆盖")
        assertEquals(false, afterFullDetail.localDetailWatchedOverride)

        // 显式 Unwatched 完整详情确认：覆盖释放。
        repo.resourceUpdates.emit(
            Resource(movieDetail(rootWatched = WatchStatus.Unwatched), Resource.Origin.Cache, Instant.fromEpochMilliseconds(3_000L), false, null),
        )
        scope.advanceUntilIdle()
        val afterConfirmed = assertIs<DetailsUiState.Content>(holder.state.value)
        assertEquals(false, afterConfirmed.detailWatched)
        assertNull(afterConfirmed.localDetailWatchedOverride, "完整详情确认 Unwatched 后覆盖释放")

        // 释放是真的：后续 Watched 资源正常显示已看，而不是被永久覆盖压住。
        repo.resourceUpdates.emit(
            Resource(movieDetail(rootWatched = WatchStatus.Watched), Resource.Origin.Cache, Instant.fromEpochMilliseconds(4_000L), false, null),
        )
        scope.advanceUntilIdle()
        assertEquals(true, assertIs<DetailsUiState.Content>(holder.state.value).detailWatched)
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
    fun toggleWatchedUnmarksDetailSeriesInsteadOfUnwatchedPlaybackEpisode() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val targetRef = MediaRef(serverId, MediaId("s2e1"))
        val userData = RecordingMediaUserDataUseCase()
        // 主体（根）已看、当前播放目标集未看：两个状态相反，用来钉住取消标记打的也是主体 ref。
        val detail = seriesDetail(
            seasons = listOf(season(2)),
            episodes = listOf(episode("s2e1", 2, 1, WatchStatus.Unwatched)),
            rootWatched = WatchStatus.Watched,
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
        assertEquals(targetRef, before.playbackTargetRef)
        assertEquals(true, before.detailWatched)

        holder.toggleWatched()
        scope.advanceUntilIdle()

        val after = assertIs<DetailsUiState.Content>(holder.state.value)
        assertEquals(false, after.detailWatched)
        assertEquals(listOf(seriesRef), userData.markedUnwatchedRefs)
        assertTrue(userData.markedWatchedRefs.isEmpty())
        assertEquals(
            WatchStatus.Unwatched,
            after.detail.episodes.first { it.id.value == "s2e1" }.watchedState?.status,
        )
    }

    @Test
    fun toggleSeasonWatchedWritesSeasonRefAndUpdatesOnlyLocalSeasonOverlay() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val initial = seriesDetail(
            seasons = listOf(season(1, status = WatchStatus.Unwatched, unplayedItemCount = 2)),
            episodes = listOf(
                episode("e1", 1, 1, WatchStatus.Unwatched),
                episode("e2", 1, 2, WatchStatus.Unwatched),
            ),
        )
        val repo = MutableMediaRepository(initial)
        val userData = RecordingMediaUserDataUseCase()
        val holder = holderWith(scope, repo, mediaUserDataUseCase = userData)
        scope.advanceUntilIdle()
        val callsBefore = repo.detailsCount

        holder.toggleSeasonWatched(MediaId("season-1"))
        scope.advanceUntilIdle()

        val content = assertIs<DetailsUiState.Content>(holder.state.value)
        assertEquals(listOf(MediaRef(serverId, MediaId("season-1"))), userData.markedWatchedRefs)
        assertTrue(userData.markedUnwatchedRefs.isEmpty(), "Season mark must not write Episode refs")
        assertEquals(callsBefore, repo.detailsCount, "local-first season mark must not issue an immediate detail request")
        assertTrue(content.seasonWatched(content.detail.seasons.single()))
        assertEquals(2, content.detail.seasons.single().unplayedItemCount, "unplayed count remains server-derived")
        assertTrue(content.detail.episodes.all { it.watchedState?.status == WatchStatus.Unwatched })
        assertEquals(emptyMap(), content.episodeWatchedOverrides)
        assertNull(content.seasonWatchedInFlightId)

        repo.resourceUpdates.emit(
            Resource(
                value = repo.detail.copy(title = "Reactive after season mutation"),
                origin = Resource.Origin.Cache,
                lastLoadedAt = Instant.fromEpochMilliseconds(2_000L),
                isRevalidating = false,
                lastFailure = null,
            ),
        )
        scope.advanceUntilIdle()
        assertEquals(
            "Reactive after season mutation",
            assertIs<DetailsUiState.Content>(holder.state.value).detail.title,
            "Season mutation must not permanently cancel the detail Flow subscription",
        )
    }

    @Test
    fun toggleSeasonWatchedUnmarksPlayedSeasonLocallyWithoutRefreshingEpisodes() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val initial = seriesDetail(
            seasons = listOf(season(1, status = WatchStatus.Watched, unplayedItemCount = 0)),
            episodes = listOf(episode("e1", 1, 1, WatchStatus.Watched)),
        )
        val repo = MutableMediaRepository(initial)
        val userData = RecordingMediaUserDataUseCase()
        val holder = holderWith(scope, repo, mediaUserDataUseCase = userData)
        scope.advanceUntilIdle()
        holder.toggleSeasonWatched(MediaId("season-1"))
        scope.advanceUntilIdle()

        assertEquals(listOf(MediaRef(serverId, MediaId("season-1"))), userData.markedUnwatchedRefs)
        assertTrue(userData.markedWatchedRefs.isEmpty())
        val content = assertIs<DetailsUiState.Content>(holder.state.value)
        val season = content.detail.seasons.single()
        assertFalse(content.seasonWatched(season))
        assertEquals(0, season.unplayedItemCount, "local mark does not derive the server unplayed count")
    }

    @Test
    fun seasonWatchedLocalWriteDisablesConcurrentSeasonWritesUntilCommitted() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val initial = seriesDetail(
            seasons = listOf(season(1), season(2)),
            episodes = listOf(
                episode("e1", 1, 1, WatchStatus.Unwatched),
                episode("e2", 2, 1, WatchStatus.Unwatched),
            ),
        )
        val repo = MutableMediaRepository(initial)
        val userData = RecordingMediaUserDataUseCase()
        val holder = holderWith(scope, repo, mediaUserDataUseCase = userData)
        scope.advanceUntilIdle()
        holder.toggleSeasonWatched(MediaId("season-1"))
        scope.runCurrent()
        scope.advanceUntilIdle()
        assertEquals(1, userData.markedWatchedRefs.size)
        assertTrue(
            assertIs<DetailsUiState.Content>(holder.state.value).seasonWatched(
                assertIs<DetailsUiState.Content>(holder.state.value).detail.seasons.first(),
            ),
        )
        holder.toggleSeasonWatched(MediaId("season-2"))
        scope.advanceUntilIdle()
        assertEquals(2, userData.markedWatchedRefs.size)
        assertNull(assertIs<DetailsUiState.Content>(holder.state.value).seasonWatchedInFlightId)
    }

    @Test
    fun seasonWatchedWriteSuccessKeepsLocalOverlayWithoutRefreshFailure() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val initial = seriesDetail(
            seasons = listOf(season(1, status = WatchStatus.Unwatched, unplayedItemCount = 2)),
            episodes = listOf(episode("e1", 1, 1, WatchStatus.Unwatched)),
        )
        val repo = MutableMediaRepository(initial)
        val userData = RecordingMediaUserDataUseCase()
        val holder = holderWith(scope, repo, mediaUserDataUseCase = userData)
        scope.advanceUntilIdle()
        holder.toggleSeasonWatched(MediaId("season-1"))
        scope.advanceUntilIdle()

        val content = assertIs<DetailsUiState.Content>(holder.state.value)
        assertTrue(content.seasonWatched(content.detail.seasons.single()))
        assertNull(content.seasonWatchedRefreshError)
        assertNull(content.seasonWatchedInFlightId)
        assertEquals(1, userData.markedWatchedRefs.size)
        assertEquals(2, content.detail.seasons.single().unplayedItemCount)
        assertEquals(1, repo.detailsCount, "local-first season mark must not refresh details")
    }

    @Test
    fun seasonWatchedWriteFailureKeepsServerStateAndDoesNotRefreshDetails() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val initial = seriesDetail(
            seasons = listOf(season(1, status = WatchStatus.Unwatched, unplayedItemCount = 2)),
            episodes = listOf(episode("e1", 1, 1, WatchStatus.Unwatched)),
        )
        val repo = MutableMediaRepository(initial)
        val userData = RecordingMediaUserDataUseCase(failWrites = true)
        val holder = holderWith(scope, repo, mediaUserDataUseCase = userData)
        scope.advanceUntilIdle()
        val callsBefore = repo.detailsCount

        holder.toggleSeasonWatched(MediaId("season-1"))
        scope.advanceUntilIdle()

        val content = assertIs<DetailsUiState.Content>(holder.state.value)
        assertEquals(WatchStatus.Unwatched, content.detail.seasons.single().watchedState?.status)
        assertEquals("write failed", content.watchedError?.message)
        assertNull(content.seasonWatchedRefreshError)
        assertNull(content.seasonWatchedInFlightId)
        assertEquals(callsBefore, repo.detailsCount)
    }

    @Test
    fun seasonWatchedRefreshMergesLatestSelectionAndConcurrentSeasonFavorite() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val initial = seriesDetail(
            seasons = listOf(season(1), season(2)),
            episodes = listOf(
                episode("e1", 1, 1, WatchStatus.Unwatched),
                episode("e2", 2, 1, WatchStatus.Unwatched),
            ),
        )
        val repo = MutableMediaRepository(initial)
        val holder = holderWith(scope, repo)
        scope.advanceUntilIdle()
        val refreshGate = CompletableDeferred<Unit>()
        repo.gate = refreshGate
        repo.detail = initial.copy(
            seasons = listOf(
                season(1, status = WatchStatus.Watched, unplayedItemCount = 0),
                season(2, favorite = true),
            ),
            episodes = listOf(
                episode("e1", 1, 1, WatchStatus.Watched),
                episode("e2", 2, 1, WatchStatus.Unwatched),
            ),
        )

        holder.toggleSeasonWatched(MediaId("season-1"))
        scope.runCurrent()
        holder.selectEpisode(MediaRef(serverId, MediaId("e2")))
        holder.toggleSeasonFavorite(MediaId("season-2"))
        scope.runCurrent()
        holder.toggleSeasonFavorite(MediaId("season-2"))
        scope.runCurrent()

        refreshGate.complete(Unit)
        scope.advanceUntilIdle()

        val content = assertIs<DetailsUiState.Content>(holder.state.value)
        assertEquals(2, content.selectedSeasonNumber)
        assertEquals(MediaRef(serverId, MediaId("e2")), content.selectedEpisodeRef)
        assertEquals(MediaRef(serverId, MediaId("e2")), content.playbackTargetRef)
        assertEquals(false, content.detail.seasons.first { it.id == MediaId("season-2") }.isFavorite)
        assertEquals(
            listOf(
                MediaRef(serverId, MediaId("season-2")) to true,
                MediaRef(serverId, MediaId("season-2")) to false,
            ),
            repo.favoriteWrites,
        )
    }

    @Test
    fun seasonWatchedRefreshKeepsAnExplicitlySelectedSeasonWithoutEpisodes() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val initial = seriesDetail(
            seasons = listOf(season(1), season(2)),
            episodes = listOf(episode("e1", 1, 1, WatchStatus.Unwatched)),
        )
        val repo = MutableMediaRepository(initial)
        val holder = holderWith(scope, repo)
        scope.advanceUntilIdle()
        holder.selectSeason(2)
        assertNull(assertIs<DetailsUiState.Content>(holder.state.value).playbackTargetRef)
        repo.detail = initial.copy(
            seasons = listOf(
                season(1, status = WatchStatus.Watched, unplayedItemCount = 0),
                season(2),
            ),
            episodes = listOf(episode("e1", 1, 1, WatchStatus.Watched)),
        )

        holder.toggleSeasonWatched(MediaId("season-1"))
        scope.advanceUntilIdle()

        val content = assertIs<DetailsUiState.Content>(holder.state.value)
        assertEquals(2, content.selectedSeasonNumber)
        assertNull(content.playbackTargetRef)
        assertTrue(content.seasonEpisodes.isEmpty())
    }

    @Test
    fun toggleSeasonFavoriteWritesOnlyTheSeasonRef() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val detail = seriesDetail(
            seasons = listOf(season(1, favorite = false)),
            episodes = listOf(episode("e1", 1, 1, WatchStatus.Unwatched)),
        )
        val repo = MutableMediaRepository(detail)
        val holder = holderWith(scope, repo)
        scope.advanceUntilIdle()

        holder.toggleSeasonFavorite(MediaId("season-1"))
        scope.advanceUntilIdle()

        assertEquals(listOf(MediaRef(serverId, MediaId("season-1")) to true), repo.favoriteWrites)
        assertTrue(assertIs<DetailsUiState.Content>(holder.state.value).detail.seasons.single().isFavorite)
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

    @Test
    fun externalEpisodeFavoriteChangeMarksSeriesDetailDirtyAndRereadsOnReturn() = runTest {
        // P5j §.2 缺陷修复：外部页面（如收藏列表）对某一集的收藏变更发出 FavoriteChanged(episodeRef)，
        // 其 ref 是集 ref、不等于剧集详情页自身的 Series ref。修复前 observeDataChanges 只比 event.ref == ref，
        // 集事件匹配不上、不置脏，返回该详情页时 onVisible() 不重读，页面与列表脱节。修复后应命中「本 Holder
        // 已知的任一集/季 ref」并置脏，onVisible() 触发一次重读。
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val detail = seriesDetail(
            seasons = listOf(season(1)),
            episodes = listOf(episode("e1", 1, 1, WatchStatus.Unwatched)),
        )
        val repo = MutableMediaRepository(detail)
        val changeBus = TestDataChangeBus()
        val holder = holderWith(scope, repo, changeBus)
        scope.advanceUntilIdle()
        assertIs<DetailsUiState.Content>(holder.state.value)
        val loadsBefore = repo.detailsCount

        // 外部对本剧某一集的收藏变更：event.ref 是集 ref（不是 Series 页自身 ref）。
        changeBus.emit(DataChangeEvent.FavoriteChanged(MediaRef(serverId, MediaId("e1")), favorite = true))
        scope.runCurrent()
        repo.detail = repo.detail.copy(title = "Updated after external favorite")
        holder.onVisible()
        scope.advanceUntilIdle()

        // 命中 ⇒ 置脏 ⇒ onVisible 重读一次；页面吸收服务器真实态。
        assertEquals(loadsBefore + 1, repo.detailsCount, "external episode FavoriteChanged must mark the series detail dirty")
        assertEquals("Updated after external favorite", assertIs<DetailsUiState.Content>(holder.state.value).detail.title)
    }

    @Test
    fun externalUnrelatedFavoriteChangeDoesNotMarkSeriesDetailDirty() = runTest {
        // 反向护栏：与本剧无关的条目收藏变更（既非自身 ref、也不在本 Holder 的集/季里）不得置脏，
        // 否则 onVisible() 会产生无谓重读。确保匹配条件没有放宽成「任何 FavoriteChanged 都命中」。
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val detail = seriesDetail(
            seasons = listOf(season(1)),
            episodes = listOf(episode("e1", 1, 1, WatchStatus.Unwatched)),
        )
        val repo = MutableMediaRepository(detail)
        val changeBus = TestDataChangeBus()
        val holder = holderWith(scope, repo, changeBus)
        scope.advanceUntilIdle()
        val loadsBefore = repo.detailsCount

        changeBus.emit(DataChangeEvent.FavoriteChanged(MediaRef(serverId, MediaId("unrelated-item")), favorite = true))
        scope.runCurrent()
        holder.onVisible()
        scope.advanceUntilIdle()

        assertEquals(loadsBefore, repo.detailsCount, "unrelated FavoriteChanged must not trigger a re-read")
    }

    // region ADR-0053 首屏先画本地缓存摘要

    @Test
    fun cachedSummaryPaintsFirstFrameBeforeDetailsReturnsAndIsThenReplaced() = runTest {
        // 主诉：「先显示本地已有内容，再在刷新完成后更新页面」。这里把 details() 用闸门卡住，
        // 断言页面在网络还没回来时就已经是 Content（而不是 Loading），且内容来自缓存摘要。
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val detail = seriesDetail(seasons = listOf(season(1)), episodes = listOf(episode("e1", 1, 1, WatchStatus.Unwatched)))
        val repo = MutableMediaRepository(detail)
        val gate = CompletableDeferred<Unit>()
        repo.gate = gate
        val holder = holderWith(
            scope = scope,
            repo = repo,
            cachedSummarySource = StubCachedMediaSummarySource(summaryItem(seriesRef, MediaType.Series)),
        )

        scope.advanceUntilIdle()

        val summaryState = assertIs<DetailsUiState.Content>(holder.state.value)
        assertFalse(summaryState.hasFullDetailFields)
        assertEquals("Cached Series", summaryState.detail.title)
        assertEquals("Cached overview", summaryState.overview)
        assertTrue(summaryState.detail.isFavorite, "收藏态已入缓存（ADR-0053），摘要态必须是真值")
        // 摘要没有集/季/演职人员/章节：为空只表示尚未可得，provenance 就是这层区分的依据。
        assertTrue(summaryState.detail.episodes.isEmpty())
        assertTrue(summaryState.detail.seasons.isEmpty())

        gate.complete(Unit)
        scope.advanceUntilIdle()

        val serverState = assertIs<DetailsUiState.Content>(holder.state.value)
        assertTrue(serverState.hasFullDetailFields)
        assertEquals("Series", serverState.detail.title)
        assertEquals(1, serverState.detail.episodes.size)
    }

    @Test
    fun seriesSummaryPlayButtonReportsResolvingInsteadOfClaimingNoPlayableEpisode() = runTest {
        // 摘要没有集列表 ⇒ 无从得知续播哪一集。此时 playbackButtonState(null) 会返回
        // 「暂无可播放剧集」，那对一部有集的剧集是一句假话。必须是 resolving。
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val detail = seriesDetail(seasons = listOf(season(1)), episodes = listOf(episode("e1", 1, 1, WatchStatus.Unwatched)))
        val repo = MutableMediaRepository(detail)
        repo.gate = CompletableDeferred()
        val holder = holderWith(
            scope = scope,
            repo = repo,
            cachedSummarySource = StubCachedMediaSummarySource(summaryItem(seriesRef, MediaType.Series)),
        )

        scope.advanceUntilIdle()

        val state = assertIs<DetailsUiState.Content>(holder.state.value)
        assertTrue(state.playbackButton.resolving, "剧集摘要态的播放目标未定，必须显式表达为解析中")
        assertEquals(false, state.playbackButton.enabled)
        assertNull(state.playbackTargetRef)
        // 对照：同一份摘要走既有判定会说「暂无可播放剧集」——那正是本用例要挡住的假话。
        assertEquals("暂无可播放剧集", state.detail.playbackButtonState(null).text.resolve(AppDisplayLanguage.SimplifiedChinese))
    }

    @Test
    fun movieSummaryPlayButtonIsImmediatelyPlayableFromCachedWatchedState() = runTest {
        // 影片的播放目标就是条目自身，而按钮文案/进度只需要 watchedState（已入缓存）
        // ⇒ 摘要态就给真值，用户不必等网络就能点播。
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val movieRef = MediaRef(serverId, MediaId("movie-1"))
        val repo = MutableMediaRepository(movieDetail())
        repo.gate = CompletableDeferred()
        val summary = summaryItem(movieRef, MediaType.Movie).copy(
            watchedState = WatchedState(
                serverId = serverId,
                userId = UserId("user-1"),
                mediaId = movieRef.mediaId,
                status = WatchStatus.InProgress,
                position = PlaybackPosition(position = 30.minutes, duration = 60.minutes),
            ),
        )
        val holder = holderWith(scope = scope, repo = repo, cachedSummarySource = StubCachedMediaSummarySource(summary))

        scope.advanceUntilIdle()

        val state = assertIs<DetailsUiState.Content>(holder.state.value)
        assertEquals(false, state.playbackButton.resolving)
        assertTrue(state.playbackButton.enabled)
        assertEquals("继续", state.playbackButton.text.resolve(AppDisplayLanguage.SimplifiedChinese))
        assertEquals(0.5f, state.playbackButton.progressFraction)
        assertEquals(movieRef, state.playbackTargetRef)
    }

    @Test
    fun cacheMissLeavesTheLoadingStateExactlyAsBefore() = runTest {
        // 未命中不得伪造内容：页面停在 Loading，与本轮改动前逐字一致。
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val repo = MutableMediaRepository(movieDetail())
        repo.gate = CompletableDeferred()
        val holder = holderWith(scope = scope, repo = repo, cachedSummarySource = StubCachedMediaSummarySource(null))

        scope.advanceUntilIdle()

        assertIs<DetailsUiState.Loading>(holder.state.value)
    }

    @Test
    fun cachedSummarySurvivesADetailsFailureInsteadOfBeingReplacedByAFullPageError() = runTest {
        // 已经画出来的 hero 不该因为回源失败而被换成整页错误——那会让用户看到的内容变少。
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val repo = MutableMediaRepository(movieDetail(), failFirstLoad = true)
        val holder = holderWith(
            scope = scope,
            repo = repo,
            cachedSummarySource = StubCachedMediaSummarySource(summaryItem(MediaRef(serverId, MediaId("movie-1")), MediaType.Movie)),
        )

        scope.advanceUntilIdle()

        val state = assertIs<DetailsUiState.Content>(holder.state.value)
        assertFalse(state.hasFullDetailFields)
        assertEquals(false, state.isRefreshing)
    }

    @Test
    fun supersededSummaryDoesNotOverwriteANewerLoadIntent() = runTest {
        // request-ownership.md §3：旧订阅的摘要提交必须被 Flow 取消挡住。
        //
        // 装置要点：让**第二**次读未命中，页面因此仍停在 Loading；随后放旧代那次读回来。
        // 旧 upstream 刻意忽略取消，只有取消后的 collector 不再执行才能挡住它。
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val repo = MutableMediaRepository(movieDetail())
        repo.gate = CompletableDeferred()
        val summarySource = StubCachedMediaSummarySource(
            summaryItem(MediaRef(serverId, MediaId("movie-1")), MediaType.Movie).copy(title = "Stale Summary"),
            // 第二次读未命中 ⇒ 新意图不提交内容，页面留在 Loading。
            secondResult = DomainResult.Failure(DomainError.NotFound("no cached row")),
        )
        val summaryGate = CompletableDeferred<Unit>()
        summarySource.firstCallGate = summaryGate
        val holder = holderWith(scope = scope, repo = repo, cachedSummarySource = summarySource)

        scope.advanceUntilIdle()
        // 新意图：自增代号并取消上一个 loadJob。
        holder.retry()
        scope.advanceUntilIdle()
        // 旧代那次缓存读现在才返回——它不得提交。
        summaryGate.complete(Unit)
        scope.advanceUntilIdle()

        assertIs<DetailsUiState.Loading>(holder.state.value)
        assertEquals(2, summarySource.calls, "两个意图各读一次缓存")
    }

    // endregion

    // region ADR-0056 首屏先画本地缓存的整份详情

    @Test
    fun cachedDetailPaintsTheWholePageIncludingSeasonsAndEpisodesBeforeTheNetworkReturns() = runTest {
        // ADR-0056 相对 ADR-0053 的增量：摘要只有上半页，整份详情缓存还带着季 / 集 / 演职人员 /
        // 章节 / 外部链接。本例把 details() 卡住，断言这几块在网络还没回来时就已经在状态里。
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val serverDetail = seriesDetail(
            seasons = listOf(season(1)),
            episodes = listOf(episode("e1", 1, 1, WatchStatus.Unwatched)),
        )
        val cachedDetail = seriesDetail(
            seasons = listOf(season(1), season(2)),
            episodes = listOf(
                episode("e1", 1, 1, WatchStatus.Watched),
                episode("e2", 1, 2, WatchStatus.Unwatched),
            ),
        ).copy(title = "Cached Series From Detail Cache")
        val repo = MutableMediaRepository(serverDetail)
        repo.gate = CompletableDeferred()
        val source = StubCachedMediaSummarySource(item = null, detail = cachedDetail)
        val holder = holderWith(scope = scope, repo = repo, cachedSummarySource = source)

        scope.advanceUntilIdle()

        val cachedState = assertIs<DetailsUiState.Content>(holder.state.value)
        assertTrue(cachedState.hasFullDetailFields)
        assertEquals("Cached Series From Detail Cache", cachedState.detail.title)
        // 这四块是摘要拿不到的，也正是「下半页还要等」的原因（ADR-0056 §1）。
        assertEquals(listOf(1, 2), cachedState.detail.seasons.map { it.seasonNumber })
        assertEquals(listOf("Episode e1", "Episode e2"), cachedState.detail.episodes.map { it.title })
        // 集列表已在手 ⇒ 剧集的播放目标此刻就能定下来，不像摘要态只能置 resolving。
        assertEquals(false, cachedState.playbackButton.resolving)

        repo.gate?.complete(Unit)
        scope.advanceUntilIdle()

        val serverState = assertIs<DetailsUiState.Content>(holder.state.value)
        assertTrue(serverState.hasFullDetailFields)
        assertEquals("Series", serverState.detail.title, "服务器详情到达后必须整份替换缓存内容")
        assertEquals(listOf(1), serverState.detail.seasons.map { it.seasonNumber })
    }

    @Test
    fun cachedDetailWinsOverTheSummaryBecauseItIsAStrictSuperset() = runTest {
        // 两级缓存都命中时必须展示详情那一级。P2b 后两条 Flow 并行订阅，故摘要可以被读，
        // 但显式完整度优先级保证它永远不能覆盖详情。
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val repo = MutableMediaRepository(seriesDetail(seasons = emptyList(), episodes = emptyList()))
        repo.gate = CompletableDeferred()
        val source = StubCachedMediaSummarySource(
            item = summaryItem(seriesRef, MediaType.Series),
            detail = seriesDetail(seasons = listOf(season(1)), episodes = emptyList()),
        )
        val holder = holderWith(scope = scope, repo = repo, cachedSummarySource = source)

        scope.advanceUntilIdle()

        assertTrue(assertIs<DetailsUiState.Content>(holder.state.value).hasFullDetailFields)
        assertEquals(1, source.detailCalls)
        assertEquals(1, source.calls, "两条响应式缓存读各自订阅一次")
    }

    @Test
    fun summaryArrivingAfterFullDetailNeverDowngradesThePage() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val full = seriesDetail(
            seasons = listOf(season(1)),
            episodes = listOf(episode("e1", 1, 1, WatchStatus.Unwatched)),
        ).copy(title = "Full Detail")
        val lateSummary = summaryItem(seriesRef, MediaType.Series).copy(title = "Late Summary")
        val releaseSummary = CompletableDeferred<Unit>()
        val legacy = MutableMediaRepository(full)
        val repo = object : MediaRepository by legacy {
            override suspend fun details(ref: MediaRef): DomainResult<MediaDetail> =
                error("The holder must use observeDetails")

            override fun observeDetails(ref: MediaRef): Flow<Resource<MediaDetail>> = flow {
                emit(
                    Resource(
                        value = full,
                        origin = Resource.Origin.Server,
                        lastLoadedAt = Instant.fromEpochMilliseconds(1_000L),
                        isRevalidating = false,
                        lastFailure = null,
                    ),
                )
            }
        }
        val source = object : CachedMediaSummarySource {
            override suspend fun cachedSummary(ref: MediaRef): DomainResult<MediaItem> =
                error("The holder must use observeCachedSummary")

            override fun observeCachedSummary(ref: MediaRef): Flow<Resource<MediaItem>> = flow {
                emit(Resource(null, Resource.Origin.None, null, true, null))
                releaseSummary.await()
                emit(
                    Resource(
                        value = lateSummary,
                        origin = Resource.Origin.Cache,
                        lastLoadedAt = Instant.fromEpochMilliseconds(500L),
                        isRevalidating = false,
                        lastFailure = null,
                    ),
                )
            }

            override suspend fun cachedDetail(ref: MediaRef): DomainResult<MediaDetail> =
                error("The holder must use observeDetails")

            override suspend fun cachedPersonDetail(
                ref: me.paxton.yanamix.domain.id.PersonRef,
            ): DomainResult<me.paxton.yanamix.domain.media.PersonDetail> = error("not needed")
        }
        val reactiveHolder = DetailsStateHolder(
            mediaRepo = repo,
            playbackUseCase = FakePlaybackUseCase(),
            resolvePlaybackTargetUseCase = FakeResolvePlaybackTargetUseCase(null, full.ref),
            trackSelectionRepository = RecordingTrackSelectionRepository(),
            mediaUserDataUseCase = RecordingMediaUserDataUseCase(),
            dataChangeBus = TestDataChangeBus(),
            ref = full.ref,
            scope = scope,
            cachedMediaSummarySource = source,
        )

        scope.advanceUntilIdle()
        assertEquals("Full Detail", assertIs<DetailsUiState.Content>(reactiveHolder.state.value).detail.title)

        releaseSummary.complete(Unit)
        scope.advanceUntilIdle()

        val final = assertIs<DetailsUiState.Content>(reactiveHolder.state.value)
        assertEquals("Full Detail", final.detail.title)
        assertTrue(final.hasFullDetailFields)
        assertEquals(1, final.detail.episodes.size)
    }

    @Test
    fun detailCacheMissFallsBackToTheSummaryLevel() = runTest {
        // 详情缓存未命中（这一条从没打开过）但摘要在（刚从列表点进来）⇒ 退到摘要那一级，
        // 仍然比整页转圈好。这是「第一次进入某个条目」的正常路径。
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val repo = MutableMediaRepository(seriesDetail(seasons = emptyList(), episodes = emptyList()))
        repo.gate = CompletableDeferred()
        val source = StubCachedMediaSummarySource(item = summaryItem(seriesRef, MediaType.Series), detail = null)
        val holder = holderWith(scope = scope, repo = repo, cachedSummarySource = source)

        scope.advanceUntilIdle()

        val state = assertIs<DetailsUiState.Content>(holder.state.value)
        assertFalse(state.hasFullDetailFields)
        assertEquals(1, source.detailCalls, "先试详情那一级")
        assertEquals(1, source.calls, "未命中才退到摘要那一级")
    }

    @Test
    fun bothCacheLevelsMissingLeavesTheLoadingStateExactlyAsBefore() = runTest {
        // 两级都没有 ⇒ 停在 Loading，不伪造内容。与本轮改动前完全一致。
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val repo = MutableMediaRepository(seriesDetail(seasons = emptyList(), episodes = emptyList()))
        repo.gate = CompletableDeferred()
        val source = StubCachedMediaSummarySource(item = null, detail = null)
        val holder = holderWith(scope = scope, repo = repo, cachedSummarySource = source)

        scope.advanceUntilIdle()

        assertIs<DetailsUiState.Loading>(holder.state.value)
    }

    @Test
    fun cachedDetailSurvivesADetailsFailureInsteadOfBeingReplacedByAFullPageError() = runTest {
        // 与摘要态同一契约（ADR-0041 §4.5）：已经画出来的内容不该因为回源失败被换成整页错误。
        // 详情缓存与摘要都属于“已有内容”，失败保留由 Content 状态本身决定。
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val repo = MutableMediaRepository(seriesDetail(seasons = emptyList(), episodes = emptyList()))
        repo.failNext = true
        val cachedDetail = seriesDetail(seasons = listOf(season(1)), episodes = emptyList())
            .copy(title = "Cached Still Here")
        val holder = holderWith(
            scope = scope,
            repo = repo,
            cachedSummarySource = StubCachedMediaSummarySource(item = null, detail = cachedDetail),
        )

        scope.advanceUntilIdle()

        val state = assertIs<DetailsUiState.Content>(holder.state.value)
        assertEquals("Cached Still Here", state.detail.title)
        assertTrue(state.hasFullDetailFields)
        assertEquals(false, state.isRefreshing)
    }

    @Test
    fun supersededCachedDetailDoesNotOverwriteANewerLoadIntent() = runTest {
        // request-ownership.md：详情缓存 Flow 同样必须让已取消旧订阅失去提交机会。
        // 装置刻意让第二次详情读未命中（页面留在 Loading），避免由已有 Content 偶然挡住旧值。
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val repo = MutableMediaRepository(seriesDetail(seasons = emptyList(), episodes = emptyList()))
        repo.gate = CompletableDeferred()
        val source = StubCachedMediaSummarySource(
            item = null,
            detail = seriesDetail(seasons = listOf(season(1)), episodes = emptyList()).copy(title = "Stale Detail"),
            secondDetailResult = DomainResult.Failure(DomainError.NotFound("no cached detail")),
        )
        val detailGate = CompletableDeferred<Unit>()
        source.firstDetailCallGate = detailGate
        val holder = holderWith(scope = scope, repo = repo, cachedSummarySource = source)

        scope.advanceUntilIdle()
        holder.retry()
        scope.advanceUntilIdle()
        // 旧代那次详情缓存读现在才返回——它不得提交。
        detailGate.complete(Unit)
        scope.advanceUntilIdle()

        assertIs<DetailsUiState.Loading>(holder.state.value)
        assertEquals(2, source.detailCalls, "两个意图各读一次详情缓存")
    }

    // endregion

    // region ADR-0058 选轨字段归选轨轴所有，加载轴不得抹平

    @Test
    fun detailsArrivalNeitherPushesTheCapsuleBackToPlaceholderNorRenegotiates() = runTest {
        // 改动前的两个症状同源，故一个用例同时钉住：详情缓存命中让选轨提前发起，若 resolvePlayback
        // 先于 details() 返回，`projectContent` 会把 tracks/sources/trackPreviewState 抹回默认
        // ⇒ 胶囊从真值退回三段占位，且 shouldResolveTracks 读到被抹平的 `tracks == null` 后
        // 白发第二次 PlaybackInfo。
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val detail = seriesDetail(
            seasons = listOf(season(1)),
            episodes = listOf(episode("e1", 1, 1, WatchStatus.Unwatched)),
        )
        val repo = MutableMediaRepository(detail)
        val detailsGate = CompletableDeferred<Unit>()
        repo.gate = detailsGate
        val playback = FakePlaybackUseCase()
        val holder = holderWith(
            scope = scope,
            repo = repo,
            cachedSummarySource = StubCachedMediaSummarySource(item = null, detail = detail),
            playbackUseCase = playback,
            resolveTargetUseCase = FakeResolvePlaybackTargetUseCase("e1", seriesRef),
        )

        // details() 仍被闸住，但缓存路径已经把选轨跑完。
        scope.advanceUntilIdle()
        val cached = assertIs<DetailsUiState.Content>(holder.state.value)
        assertTrue(cached.hasFullDetailFields)
        assertEquals(TrackPreviewState.Ready, cached.trackPreviewState)
        assertTrue(cached.sources.isNotEmpty())
        assertEquals(1, playback.resolveCount)

        detailsGate.complete(Unit)
        scope.advanceUntilIdle()

        val server = assertIs<DetailsUiState.Content>(holder.state.value)
        assertTrue(server.hasFullDetailFields, "详情已换成完整字段载荷")
        // ↓ 本用例的全部要点：内容轴换了，选轨轴一动不动。
        assertEquals(TrackPreviewState.Ready, server.trackPreviewState, "胶囊不得从真值退回占位")
        assertEquals(cached.tracks, server.tracks)
        assertEquals(cached.sources, server.sources)
        assertTrue(server.trackSelectionEnabled, "已协商完就该可点，不得退回只读")
        assertEquals(1, playback.resolveCount, "同一个播放目标不得重新协商")
    }

    @Test
    fun forceRefreshOptionsDoNotLeakIntoLaterCacheEmissions() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val repo = MutableMediaRepository(movieDetail())
        val playback = FakePlaybackUseCase()
        val holder = holderWith(scope = scope, repo = repo, playbackUseCase = playback)
        scope.advanceUntilIdle()
        assertEquals(1, playback.resolveCount)

        holder.forceRefresh()
        scope.advanceUntilIdle()
        assertEquals(2, playback.resolveCount, "Manual refresh renegotiates tracks exactly once")

        repo.resourceUpdates.emit(
            Resource(
                value = repo.detail.copy(isFavorite = true),
                origin = Resource.Origin.Cache,
                lastLoadedAt = Instant.fromEpochMilliseconds(2_000L),
                isRevalidating = false,
                lastFailure = null,
            ),
        )
        scope.advanceUntilIdle()

        val updated = assertIs<DetailsUiState.Content>(holder.state.value)
        assertTrue(updated.detail.isFavorite)
        assertEquals(false, updated.isRefreshing)
        assertEquals(2, playback.resolveCount, "Later cache writes are not part of the old manual-refresh intent")
    }

    @Test
    fun dirtyRereadOnReturnFromPlayerDoesNotRenegotiateTracks() = runTest {
        // 从播放器返回走 onVisible 携脏重读。它不是冲着胶囊来的手势，选轨结果必须原样保留，
        // 且不得产生第二次 PlaybackInfo（改动前必然产生：抹平后 tracks == null）。
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val repo = MutableMediaRepository(movieDetail())
        val changeBus = TestDataChangeBus()
        val playback = FakePlaybackUseCase()
        val holder = holderWith(scope, repo, changeBus, playbackUseCase = playback)

        scope.advanceUntilIdle()
        val before = assertIs<DetailsUiState.Content>(holder.state.value)
        assertEquals(TrackPreviewState.Ready, before.trackPreviewState)
        assertEquals(1, playback.resolveCount)

        changeBus.emit(DataChangeEvent.PlaybackProgressChanged(repo.detail.ref))
        scope.runCurrent()
        holder.onVisible()
        scope.advanceUntilIdle()

        val after = assertIs<DetailsUiState.Content>(holder.state.value)
        assertEquals(TrackPreviewState.Ready, after.trackPreviewState)
        assertEquals(before.sources, after.sources)
        assertEquals(1, playback.resolveCount, "携脏重读不得重新协商选轨")
    }

    @Test
    fun manualRefreshRenegotiatesButKeepsTheCurrentTracksVisibleMeanwhile() = runTest {
        // 手动刷新是选项 A：显式重新协商（「刷新」这个手势承诺重读一遍，否则胶囊停在 Unavailable 时
        // 那个按钮对它毫无作用），但**协商期间保持当前真值可见可点**，拿到新结果再原子替换。
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val repo = MutableMediaRepository(movieDetail())
        val playback = FakePlaybackUseCase()
        val holder = holderWith(scope = scope, repo = repo, playbackUseCase = playback)

        scope.advanceUntilIdle()
        val before = assertIs<DetailsUiState.Content>(holder.state.value)
        assertEquals(1, playback.resolveCount)

        // 把第二次协商闸住，好观察「协商在途」这一刻页面是什么样。
        val playbackGate = CompletableDeferred<Unit>()
        playback.gate = playbackGate
        holder.forceRefresh()
        scope.advanceUntilIdle()

        val during = assertIs<DetailsUiState.Content>(holder.state.value)
        assertEquals(TrackPreviewState.Ready, during.trackPreviewState, "刷新期间胶囊不得倒退")
        assertEquals(before.sources, during.sources)
        assertTrue(during.trackSelectionEnabled)

        playbackGate.complete(Unit)
        scope.advanceUntilIdle()

        assertEquals(2, playback.resolveCount, "手动刷新必须真的重新协商一次")
        val after = assertIs<DetailsUiState.Content>(holder.state.value)
        assertEquals(TrackPreviewState.Ready, after.trackPreviewState)
    }

    @Test
    fun aChangedPlaybackTargetStillRenegotiatesInsteadOfInheritingAnotherEpisodesTracks() = runTest {
        // 反向门：继承的前提是目标没变。这里让缓存陈旧（只有 e1）而服务器详情含 e2 且续播目标是 e2
        // ⇒ 目标 e1→e2，必须清空并重新协商。继承一份属于别的集的轨道比多转一圈严重得多。
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val staleCached = seriesDetail(
            seasons = listOf(season(1)),
            episodes = listOf(episode("e1", 1, 1, WatchStatus.Unwatched)),
        )
        val fresh = seriesDetail(
            seasons = listOf(season(1)),
            episodes = listOf(
                episode("e1", 1, 1, WatchStatus.Watched),
                episode("e2", 1, 2, WatchStatus.Unwatched),
            ),
        )
        val repo = MutableMediaRepository(fresh)
        val detailsGate = CompletableDeferred<Unit>()
        repo.gate = detailsGate
        val playback = FakePlaybackUseCase()
        val holder = holderWith(
            scope = scope,
            repo = repo,
            // 缓存里没有 e2 ⇒ resolveInitialTarget 判定该目标无效，回落到 e1。
            cachedSummarySource = StubCachedMediaSummarySource(item = null, detail = staleCached),
            playbackUseCase = playback,
            resolveTargetUseCase = FakeResolvePlaybackTargetUseCase("e2", seriesRef),
        )

        scope.advanceUntilIdle()
        val cached = assertIs<DetailsUiState.Content>(holder.state.value)
        assertEquals(MediaRef(serverId, MediaId("e1")), cached.playbackTargetRef)
        assertEquals(1, playback.resolveCount)
        assertTrue(cached.sources.isNotEmpty(), "e1 的轨道此刻已在状态里，正是不该被继承给 e2 的那份")

        // 把 e2 的协商闸住，好观察「目标刚变、新协商还没回来」这一刻页面是什么样——
        // 本用例的要点全在这个窗口里。
        val secondResolve = CompletableDeferred<Unit>()
        playback.gate = secondResolve
        detailsGate.complete(Unit)
        scope.advanceUntilIdle()

        val server = assertIs<DetailsUiState.Content>(holder.state.value)
        assertEquals(MediaRef(serverId, MediaId("e2")), server.playbackTargetRef, "续播目标已变")
        // ↓ 目标变了就必须清空。继承一份属于 e1 的轨道，会让胶囊拿别的集的编码/语言/文件大小
        // 冒充当前目标的属性——那比多转一圈严重得多，且用户无从察觉。
        assertNull(server.tracks, "目标已变，不得继承 e1 的轨道")
        assertTrue(server.sources.isEmpty(), "目标已变，不得继承 e1 的版本列表")
        assertEquals(TrackPreviewState.Loading, server.trackPreviewState, "新目标的协商在途，相位回到加载中")
        assertEquals(false, server.trackSelectionEnabled, "没有当前目标的真值就不许选")

        secondResolve.complete(Unit)
        scope.advanceUntilIdle()

        assertEquals(2, playback.resolveCount, "目标变了必须重新协商")
        assertEquals(MediaRef(serverId, MediaId("e2")), playback.lastResolvedRef)
        assertEquals(TrackPreviewState.Ready, assertIs<DetailsUiState.Content>(holder.state.value).trackPreviewState)
    }

    // endregion

    private fun holderWith(
        scope: TestScope,
        repo: MutableMediaRepository,
        dataChangeBus: DataChangeBus = TestDataChangeBus(),
        cachedSummarySource: CachedMediaSummarySource? = null,
        playbackUseCase: FakePlaybackUseCase = FakePlaybackUseCase(),
        resolveTargetUseCase: FakeResolvePlaybackTargetUseCase =
            FakeResolvePlaybackTargetUseCase(null, repo.detail.ref),
        mediaUserDataUseCase: MediaUserDataUseCase = RecordingMediaUserDataUseCase(),
    ): DetailsStateHolder {
        repo.cachedDetailSource = cachedSummarySource
        return DetailsStateHolder(
            mediaRepo = repo,
            playbackUseCase = playbackUseCase,
            resolvePlaybackTargetUseCase = resolveTargetUseCase,
            trackSelectionRepository = RecordingTrackSelectionRepository(),
            mediaUserDataUseCase = mediaUserDataUseCase,
            dataChangeBus = dataChangeBus,
            ref = repo.detail.ref,
            requestedPlaybackTargetRef = null,
            scope = scope,
            cachedMediaSummarySource = cachedSummarySource,
        )
    }

    private fun summaryItem(ref: MediaRef, type: MediaType): MediaItem = MediaItem(
        ref = ref,
        title = if (type == MediaType.Series) "Cached Series" else "Cached Movie",
        type = type,
        overview = "Cached overview",
        isFavorite = true,
    )

    /**
     * 带观看态的摘要条目：`toSummaryDetail` 会把摘要的 watchedState 逐字映射成
     * `MediaDetail.watchedState`，用来构造「摘要资源自己确认 / 不确认乐观覆盖」两种到达。
     * 身份口径与 [movieDetail] 一致（根自身 mediaId、userId = user-1），不复制其它条目身份。
     */
    private fun summaryItemWithWatched(ref: MediaRef, status: WatchStatus): MediaItem =
        summaryItem(ref, MediaType.Movie).copy(
            watchedState = WatchedState(
                serverId = serverId,
                userId = UserId("user-1"),
                mediaId = ref.mediaId,
                status = status,
            ),
        )

    /**
     * 条目级缓存读的替身。构造参数为**第一次**读的结果（null = 未命中，即显式 NotFound、零网络），
     * [secondResult] 为第二次及之后的结果（缺省同为未命中）。
     */
    private class StubCachedMediaSummarySource(
        private val item: MediaItem?,
        private val secondResult: DomainResult<MediaItem> = DomainResult.Failure(DomainError.NotFound("no cached row")),
        /**
         * 整份详情缓存（ADR-0056）。**缺省 null = 未命中**，故既有的摘要用例照旧走摘要那一级——
         * 详情缓存命中时会抢先提交并跳过摘要（见 `DetailsStateHolder.load`），若这里缺省命中，
         * 那些用例考察的路径就被悄悄换掉了。
         */
        private val detail: MediaDetail? = null,
        /** 详情缓存第二次及之后的结果（缺省同为未命中）。与 [secondResult] 对称。 */
        private val secondDetailResult: DomainResult<MediaDetail> =
            DomainResult.Failure(DomainError.NotFound("no cached detail")),
    ) : CachedMediaSummarySource {
        /** 只挡住第一次读，用来把旧代的缓存结果推到新意图之后才返回。 */
        var firstCallGate: CompletableDeferred<Unit>? = null

        /** 同 [firstCallGate]，但挡的是详情那一级（ADR-0056 的提交点）。 */
        var firstDetailCallGate: CompletableDeferred<Unit>? = null
        var calls: Int = 0
            private set
        var detailCalls: Int = 0
            private set

        override suspend fun cachedDetail(ref: MediaRef): DomainResult<MediaDetail> {
            val index = detailCalls++
            if (index == 0) {
                // 与 cachedSummary 同理，fake 必须「抗取消」：旧请求要能在新请求之后完成，
                // 否则被 cancel 的旧加载会在 await 处直接抛停，取消 collector 的红检就成了假绿。
                firstDetailCallGate?.let { gate -> withContext(NonCancellable) { gate.await() } }
                return detail?.let { DomainResult.Success(it) }
                    ?: DomainResult.Failure(DomainError.NotFound("no cached detail"))
            }
            return secondDetailResult
        }

        // 人物详情缓存（ADR-0059）与媒体详情页无关：本替身服务的是 DetailsStateHolder，
        // 它从不读人物缓存。给 error 而不是 NotFound——若哪天它真被调用了，应当直接失败暴露出来，
        // 而不是返回一个看起来合理的「本地没有」。
        override suspend fun cachedPersonDetail(
            ref: me.paxton.yanamix.domain.id.PersonRef,
        ): DomainResult<me.paxton.yanamix.domain.media.PersonDetail> = error("not needed")

        override fun observeCachedSummary(ref: MediaRef): Flow<Resource<MediaItem>> = flow {
            when (val result = cachedSummary(ref)) {
                is DomainResult.Success -> emit(
                    Resource(
                        value = result.value,
                        origin = Resource.Origin.Cache,
                        lastLoadedAt = null,
                        isRevalidating = false,
                        lastFailure = null,
                    ),
                )
                is DomainResult.Failure -> emit(
                    Resource(
                        value = null,
                        origin = Resource.Origin.None,
                        lastLoadedAt = null,
                        isRevalidating = false,
                        lastFailure = result.error,
                    ),
                )
            }
        }

        override suspend fun cachedSummary(ref: MediaRef): DomainResult<MediaItem> {
            val index = calls++
            if (index == 0) {
                // request-ownership.md §6 要求 fake「抗取消」：旧请求必须能在新请求之后完成。
                // 否则被 cancel 掉的旧加载会在 await 处直接抛 CancellationException 停下——
                // 那样即使旧 collector 仍可能提交，superseded 测试也会假绿。
                firstCallGate?.let { gate -> withContext(NonCancellable) { gate.await() } }
                return item?.let { DomainResult.Success(it) }
                    ?: DomainResult.Failure(DomainError.NotFound("no cached row"))
            }
            return secondResult
        }
    }

    /**
     * 供 combine 回放用例使用的摘要源：摘要流由测试显式推进（[summaryUpdates]），详情缓存恒为未命中，
     * 于是 `DetailsStateHolder.load` 的 combine 另一路始终是仓库自己的详情流——用生产同一条合流入口
     * 构造「摘要更新、详情还旧」的那一刻，而不是绕过 combine 直接 emit 详情资源。
     */
    private class PushingCachedMediaSummarySource : CachedMediaSummarySource {
        val summaryUpdates = MutableSharedFlow<Resource<MediaItem>>()

        override fun observeCachedSummary(ref: MediaRef): Flow<Resource<MediaItem>> = summaryUpdates

        override suspend fun cachedSummary(ref: MediaRef): DomainResult<MediaItem> =
            DomainResult.Failure(DomainError.NotFound("no cached row"))

        override suspend fun cachedDetail(ref: MediaRef): DomainResult<MediaDetail> =
            DomainResult.Failure(DomainError.NotFound("no cached detail"))

        override suspend fun cachedPersonDetail(
            ref: me.paxton.yanamix.domain.id.PersonRef,
        ): DomainResult<me.paxton.yanamix.domain.media.PersonDetail> = error("not needed")
    }

    private class MutableMediaRepository(
        var detail: MediaDetail,
        failFirstLoad: Boolean = false,
    ) : MediaRepository {
        var cachedDetailSource: CachedMediaSummarySource? = null
        var failNext: Boolean = failFirstLoad
        var detailsCount: Int = 0
        var gate: CompletableDeferred<Unit>? = null
        var libraryIdGate: CompletableDeferred<Unit>? = null
        val resourceUpdates = MutableSharedFlow<Resource<MediaDetail>>()
        val favoriteWrites = mutableListOf<Pair<MediaRef, Boolean>>()
        override suspend fun resolveItemLibraryId(ref: MediaRef): DomainResult<me.paxton.yanamix.domain.id.LibraryId?> {
            libraryIdGate?.await()
            return DomainResult.Success(null)
        }
        override suspend fun libraries(query: me.paxton.yanamix.domain.media.LibraryQuery) = error("not needed")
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
        override fun observeDetails(ref: MediaRef): Flow<Resource<MediaDetail>> = flow {
            val cached = cachedDetailSource?.cachedDetail(ref) as? DomainResult.Success
            emit(
                Resource(
                    value = cached?.value,
                    origin = if (cached == null) Resource.Origin.None else Resource.Origin.Cache,
                    lastLoadedAt = null,
                    isRevalidating = true,
                    lastFailure = null,
                ),
            )
            when (val result = details(ref)) {
                is DomainResult.Success -> emit(
                    Resource(
                        value = result.value,
                        origin = Resource.Origin.Server,
                        lastLoadedAt = Instant.fromEpochMilliseconds(1_000L),
                        isRevalidating = false,
                        lastFailure = null,
                    ),
                )
                is DomainResult.Failure -> emit(
                    Resource(
                        value = cached?.value,
                        origin = if (cached == null) Resource.Origin.None else Resource.Origin.Cache,
                        lastLoadedAt = null,
                        isRevalidating = false,
                        lastFailure = result.error,
                    ),
                )
            }
            emitAll(resourceUpdates)
        }
        override suspend fun personDetails(ref: me.paxton.yanamix.domain.id.PersonRef) = error("not needed")
        override suspend fun setFavorite(ref: MediaRef, favorite: Boolean): DomainResult<Unit> {
            favoriteWrites += ref to favorite
            return DomainResult.Success(Unit)
        }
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

    private fun seriesDetail(
        seasons: List<SeasonSummary>,
        episodes: List<EpisodeSummary>,
        /**
         * 详情主体（剧集根）自身的 watchedState。null = 服务器未给（既有用例的默认口径）；
         * 主按钮语义用例必须显式给出，且 mediaId 必须是根自身、userId 为 user-1，
         * 不得复制某一集的身份——那正是主按钮语义要区分开的东西。
         */
        rootWatched: WatchStatus? = null,
    ): MediaDetail = MediaDetail(
        ref = seriesRef,
        title = "Series",
        type = MediaType.Series,
        overview = "Series overview",
        seasons = seasons,
        episodes = episodes,
        watchedState = rootWatched?.let {
            WatchedState(serverId = serverId, userId = UserId("user-1"), mediaId = seriesRef.mediaId, status = it)
        },
    )

    private fun movieDetail(rootWatched: WatchStatus? = null): MediaDetail = MediaDetail(
        ref = MediaRef(serverId, MediaId("movie-1")),
        title = "Movie",
        type = MediaType.Movie,
        watchedState = rootWatched?.let {
            WatchedState(serverId = serverId, userId = UserId("user-1"), mediaId = MediaId("movie-1"), status = it)
        },
    )

    private fun season(
        number: Int,
        overview: String? = null,
        status: WatchStatus = WatchStatus.Unwatched,
        unplayedItemCount: Int? = null,
        favorite: Boolean = false,
    ): SeasonSummary = SeasonSummary(
        MediaId("season-$number"),
        "Season $number",
        seasonNumber = number,
        overview = overview,
        watchedState = WatchedState(
            serverId = serverId,
            userId = UserId("user-1"),
            mediaId = MediaId("season-$number"),
            status = status,
        ),
        isFavorite = favorite,
        unplayedItemCount = unplayedItemCount,
    )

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
        override suspend fun genres(query: me.paxton.yanamix.domain.media.GenreQuery) = error("not needed")
        override suspend fun search(query: me.paxton.yanamix.domain.media.SearchQuery) = error("not needed")
        override suspend fun details(ref: MediaRef): DomainResult<MediaDetail> = DomainResult.Success(detail)
        override fun observeDetails(ref: MediaRef): Flow<Resource<MediaDetail>> = flow {
            emit(Resource(detail, Resource.Origin.Server, Instant.fromEpochMilliseconds(1_000L), false, null))
        }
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

        /**
         * 挡住**下一次**协商，用来控制「details() 与 resolvePlayback() 谁先返回」这场赛跑（ADR-0058）。
         * 与 [MutableMediaRepository.gate] 配合即可分别构造两种到达顺序。
         *
         * 语义是「下一次」而非「第一次」：手动刷新那一例要观察的是**第二次**协商在途时页面什么样，
         * 只能挡第一次的话那一刻根本构造不出来。消费即清空，后续调用不受影响。
         */
        var gate: CompletableDeferred<Unit>? = null

        override suspend fun prepare(request: PlaybackPrepareRequest): DomainResult<PreparedPlayback> = error("not needed")
        override suspend fun resolvePlayback(ref: MediaRef): DomainResult<PlayerMedia> {
            lastResolvedRef = ref
            // 抗取消：旧请求要能在新请求之后完成，否则被 cancel 的那次会在 await 处直接抛停，
            // 让「不得重复协商」这类断言变成假绿（与 StubCachedMediaSummarySource 同一纪律）。
            gate?.let { pending ->
                gate = null
                withContext(NonCancellable) { pending.await() }
            }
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

    private class RecordingMediaUserDataUseCase(
        private val failWrites: Boolean = false,
    ) : MediaUserDataUseCase {
        var lastMarkedWatched: MediaRef? = null
        var lastMarkedUnwatched: MediaRef? = null
        val markedWatchedRefs = mutableListOf<MediaRef>()
        val markedUnwatchedRefs = mutableListOf<MediaRef>()
        override suspend fun markWatched(ref: MediaRef): DomainResult<Unit> {
            lastMarkedWatched = ref
            markedWatchedRefs += ref
            return if (failWrites) {
                DomainResult.Failure(DomainError.ExternalFailure("write failed"))
            } else {
                DomainResult.Success(Unit)
            }
        }
        override suspend fun markUnwatched(ref: MediaRef): DomainResult<Unit> {
            lastMarkedUnwatched = ref
            markedUnwatchedRefs += ref
            return if (failWrites) {
                DomainResult.Failure(DomainError.ExternalFailure("write failed"))
            } else {
                DomainResult.Success(Unit)
            }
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
