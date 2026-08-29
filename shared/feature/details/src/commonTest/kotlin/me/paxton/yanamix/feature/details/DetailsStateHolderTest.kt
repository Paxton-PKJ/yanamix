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
import kotlinx.coroutines.NonCancellable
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
import me.paxton.yanamix.domain.playback.PlaybackPosition
import me.paxton.yanamix.domain.playback.PlaybackSessionRef
import me.paxton.yanamix.domain.playback.UserTrackSelection
import me.paxton.yanamix.domain.playback.WatchStatus
import me.paxton.yanamix.domain.playback.WatchedState
import me.paxton.yanamix.domain.repository.CachedMediaSummarySource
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
    fun toggleSeasonWatchedWritesSeasonRefThenCommitsServerSeasonAndEpisodeTruth() = runTest {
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
        repo.detail = initial.copy(
            seasons = listOf(season(1, status = WatchStatus.Watched, unplayedItemCount = 0)),
            episodes = listOf(
                episode("e1", 1, 1, WatchStatus.Watched),
                episode("e2", 1, 2, WatchStatus.Watched),
            ),
        )

        holder.toggleSeasonWatched(MediaId("season-1"))
        scope.advanceUntilIdle()

        val content = assertIs<DetailsUiState.Content>(holder.state.value)
        assertEquals(listOf(MediaRef(serverId, MediaId("season-1"))), userData.markedWatchedRefs)
        assertTrue(userData.markedUnwatchedRefs.isEmpty(), "Season mark must not write Episode refs")
        assertEquals(callsBefore + 1, repo.detailsCount)
        assertEquals(WatchStatus.Watched, content.detail.seasons.single().watchedState?.status)
        assertEquals(0, content.detail.seasons.single().unplayedItemCount)
        assertTrue(content.detail.episodes.all { it.watchedState?.status == WatchStatus.Watched })
        assertTrue(content.episodeWatchedOverrides.isEmpty(), "Server refresh is the watched source of truth")
        assertNull(content.seasonWatchedInFlightId)
    }

    @Test
    fun toggleSeasonWatchedUnmarksPlayedSeasonWithOneDelete() = runTest {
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
        repo.detail = initial.copy(
            seasons = listOf(season(1, status = WatchStatus.Unwatched, unplayedItemCount = 1)),
            episodes = listOf(episode("e1", 1, 1, WatchStatus.Unwatched)),
        )

        holder.toggleSeasonWatched(MediaId("season-1"))
        scope.advanceUntilIdle()

        assertEquals(listOf(MediaRef(serverId, MediaId("season-1"))), userData.markedUnwatchedRefs)
        assertTrue(userData.markedWatchedRefs.isEmpty())
        val season = assertIs<DetailsUiState.Content>(holder.state.value).detail.seasons.single()
        assertEquals(WatchStatus.Unwatched, season.watchedState?.status)
        assertEquals(1, season.unplayedItemCount)
    }

    @Test
    fun seasonWatchedRefreshDisablesAllSeasonWritesAndShowsOnlyTargetInFlight() = runTest {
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
        repo.gate = CompletableDeferred()

        holder.toggleSeasonWatched(MediaId("season-1"))
        scope.runCurrent()
        assertEquals(MediaId("season-1"), assertIs<DetailsUiState.Content>(holder.state.value).seasonWatchedInFlightId)

        holder.toggleSeasonWatched(MediaId("season-2"))
        holder.forceRefresh()
        scope.runCurrent()
        assertEquals(1, userData.markedWatchedRefs.size)
        assertEquals(2, repo.detailsCount, "Manual refresh must not compete with the Season truth refresh")

        repo.gate?.complete(Unit)
        scope.advanceUntilIdle()
        assertNull(assertIs<DetailsUiState.Content>(holder.state.value).seasonWatchedInFlightId)
    }

    @Test
    fun seasonWatchedWriteSuccessRefreshFailureKeepsOldTruthAndRetriesOnlyRead() = runTest {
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
        repo.failNext = true

        holder.toggleSeasonWatched(MediaId("season-1"))
        scope.advanceUntilIdle()

        val failed = assertIs<DetailsUiState.Content>(holder.state.value)
        assertEquals(WatchStatus.Unwatched, failed.detail.seasons.single().watchedState?.status)
        assertEquals("refresh failed", failed.seasonWatchedRefreshError)
        assertNull(failed.seasonWatchedInFlightId)
        assertEquals(1, userData.markedWatchedRefs.size)

        repo.failNext = false
        repo.detail = initial.copy(
            seasons = listOf(season(1, status = WatchStatus.Watched, unplayedItemCount = 0)),
            episodes = listOf(episode("e1", 1, 1, WatchStatus.Watched)),
        )
        holder.onVisible()
        scope.advanceUntilIdle()

        val recovered = assertIs<DetailsUiState.Content>(holder.state.value)
        assertEquals(WatchStatus.Watched, recovered.detail.seasons.single().watchedState?.status)
        assertEquals(1, userData.markedWatchedRefs.size, "Dirty recovery must retry only the read")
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
        assertEquals("write failed", content.watchedError)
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
        assertEquals(DetailProvenance.CachedSummary, summaryState.provenance)
        assertEquals("Cached Series", summaryState.detail.title)
        assertEquals("Cached overview", summaryState.overview)
        assertTrue(summaryState.detail.isFavorite, "收藏态已入缓存（ADR-0053），摘要态必须是真值")
        // 摘要没有集/季/演职人员/章节：为空只表示尚未可得，provenance 就是这层区分的依据。
        assertTrue(summaryState.detail.episodes.isEmpty())
        assertTrue(summaryState.detail.seasons.isEmpty())

        gate.complete(Unit)
        scope.advanceUntilIdle()

        val serverState = assertIs<DetailsUiState.Content>(holder.state.value)
        assertEquals(DetailProvenance.Server, serverState.provenance)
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
        assertEquals("暂无可播放剧集", state.detail.playbackButtonState(null).text)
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
        assertEquals("继续", state.playbackButton.text)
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
        assertEquals(DetailProvenance.CachedSummary, state.provenance)
        assertEquals(false, state.isRefreshing)
    }

    @Test
    fun supersededSummaryDoesNotOverwriteANewerLoadIntent() = runTest {
        // request-ownership.md §3：旧代加载的摘要提交必须被代号校验挡住。
        //
        // 装置要点：让**第二**次读未命中，页面因此仍停在 Loading；随后放旧代那次读回来。
        // 这样「代号校验」是唯一挡得住它的东西——若只靠 commitCachedSummary 里
        // 「state 不是 Loading 就不提交」那道判断，本例会漏过去（state 确实还是 Loading）。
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
        assertEquals(DetailProvenance.CachedDetail, cachedState.provenance)
        assertEquals("Cached Series From Detail Cache", cachedState.detail.title)
        // 这四块是摘要拿不到的，也正是「下半页还要等」的原因（ADR-0056 §1）。
        assertEquals(listOf(1, 2), cachedState.detail.seasons.map { it.seasonNumber })
        assertEquals(listOf("Episode e1", "Episode e2"), cachedState.detail.episodes.map { it.title })
        // 集列表已在手 ⇒ 剧集的播放目标此刻就能定下来，不像摘要态只能置 resolving。
        assertEquals(false, cachedState.playbackButton.resolving)

        repo.gate?.complete(Unit)
        scope.advanceUntilIdle()

        val serverState = assertIs<DetailsUiState.Content>(holder.state.value)
        assertEquals(DetailProvenance.Server, serverState.provenance)
        assertEquals("Series", serverState.detail.title, "服务器详情到达后必须整份替换缓存内容")
        assertEquals(listOf(1), serverState.detail.seasons.map { it.seasonNumber })
    }

    @Test
    fun cachedDetailWinsOverTheSummaryBecauseItIsAStrictSuperset() = runTest {
        // 两级缓存都命中时必须走详情那一级：先画摘要再画详情等于白渲染一帧，且下半页多闪一次。
        // 断言方式是「摘要那一级根本没被读」——顺序错了这个计数就不是 0。
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val repo = MutableMediaRepository(seriesDetail(seasons = emptyList(), episodes = emptyList()))
        repo.gate = CompletableDeferred()
        val source = StubCachedMediaSummarySource(
            item = summaryItem(seriesRef, MediaType.Series),
            detail = seriesDetail(seasons = listOf(season(1)), episodes = emptyList()),
        )
        val holder = holderWith(scope = scope, repo = repo, cachedSummarySource = source)

        scope.advanceUntilIdle()

        assertEquals(DetailProvenance.CachedDetail, assertIs<DetailsUiState.Content>(holder.state.value).provenance)
        assertEquals(1, source.detailCalls)
        assertEquals(0, source.calls, "详情缓存命中时不该再读摘要——它是严格子集")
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
        assertEquals(DetailProvenance.CachedSummary, state.provenance)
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
        // 这条靠 DetailProvenance.isFromCache 覆盖两种缓存态——只判 CachedSummary 会漏掉详情缓存态。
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
        assertEquals(DetailProvenance.CachedDetail, state.provenance)
        assertEquals(false, state.isRefreshing)
    }

    @Test
    fun supersededCachedDetailDoesNotOverwriteANewerLoadIntent() = runTest {
        // request-ownership.md：详情缓存又多一个提交点，同样必须校验代号。
        // 装置刻意让第二次详情读未命中（页面留在 Loading），使「代号校验」是唯一挡得住旧代提交的东西——
        // 否则 commitCachedDetail 里那道「state 不是 Loading 就不提交」会替它挡住、测试变成假绿。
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
        assertEquals(DetailProvenance.CachedDetail, cached.provenance)
        assertEquals(TrackPreviewState.Ready, cached.trackPreviewState)
        assertTrue(cached.sources.isNotEmpty())
        assertEquals(1, playback.resolveCount)

        detailsGate.complete(Unit)
        scope.advanceUntilIdle()

        val server = assertIs<DetailsUiState.Content>(holder.state.value)
        assertEquals(DetailProvenance.Server, server.provenance, "详情已换成服务器真值")
        // ↓ 本用例的全部要点：内容轴换了，选轨轴一动不动。
        assertEquals(TrackPreviewState.Ready, server.trackPreviewState, "胶囊不得从真值退回占位")
        assertEquals(cached.tracks, server.tracks)
        assertEquals(cached.sources, server.sources)
        assertTrue(server.trackSelectionEnabled, "已协商完就该可点，不得退回只读")
        assertEquals(1, playback.resolveCount, "同一个播放目标不得重新协商")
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
    ): DetailsStateHolder =
        DetailsStateHolder(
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

    private fun summaryItem(ref: MediaRef, type: MediaType): MediaItem = MediaItem(
        ref = ref,
        title = if (type == MediaType.Series) "Cached Series" else "Cached Movie",
        type = type,
        overview = "Cached overview",
        isFavorite = true,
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
                // 否则被 cancel 的旧加载会在 await 处直接抛停，代号校验的红检就成了假绿。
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

        override suspend fun cachedSummary(ref: MediaRef): DomainResult<MediaItem> {
            val index = calls++
            if (index == 0) {
                // request-ownership.md §6 要求 fake「抗取消」：旧请求必须能在新请求之后完成。
                // 否则被 cancel 掉的旧加载会在 await 处直接抛 CancellationException 停下——
                // 那样即使删掉 loadGeneration 校验，superseded 测试也会假绿。
                firstCallGate?.let { gate -> withContext(NonCancellable) { gate.await() } }
                return item?.let { DomainResult.Success(it) }
                    ?: DomainResult.Failure(DomainError.NotFound("no cached row"))
            }
            return secondResult
        }
    }

    private class MutableMediaRepository(
        var detail: MediaDetail,
        failFirstLoad: Boolean = false,
    ) : MediaRepository {
        var failNext: Boolean = failFirstLoad
        var detailsCount: Int = 0
        var gate: CompletableDeferred<Unit>? = null
        val favoriteWrites = mutableListOf<Pair<MediaRef, Boolean>>()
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
