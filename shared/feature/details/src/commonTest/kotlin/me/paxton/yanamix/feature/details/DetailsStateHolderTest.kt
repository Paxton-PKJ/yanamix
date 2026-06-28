package me.paxton.yanamix.feature.details

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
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
    fun resolvePlaybackFailureSurfacesTracksErrorWithoutFabricatingTracks() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val detail = movieDetail()
        val holder = holder(scope, detail, targetEpisodeId = null, resolvePlaybackFails = true)

        scope.advanceUntilIdle()

        val content = assertIs<DetailsUiState.Content>(holder.state.value)
        assertNull(content.tracks)
        assertEquals("resolve failed", content.tracksError)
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

    private fun holder(
        scope: TestScope,
        detail: MediaDetail,
        targetEpisodeId: String?,
        resolvePlaybackFails: Boolean = false,
        trackRepo: TrackSelectionRepository = RecordingTrackSelectionRepository(),
    ): DetailsStateHolder = DetailsStateHolder(
        mediaRepo = FakeMediaRepository(detail),
        playbackUseCase = FakePlaybackUseCase(resolvePlaybackFails),
        resolvePlaybackTargetUseCase = FakeResolvePlaybackTargetUseCase(targetEpisodeId, detail.ref),
        trackSelectionRepository = trackRepo,
        ref = detail.ref,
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
    ): EpisodeSummary = EpisodeSummary(
        id = MediaId(id),
        title = "Episode $id",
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
        override suspend fun resolve(ref: MediaRef): DomainResult<MediaRef> = DomainResult.Success(
            targetEpisodeId?.let { MediaRef(ref.serverId, MediaId(it)) } ?: selfRef,
        )
    }

    private class FakePlaybackUseCase(private val fails: Boolean) : PlaybackUseCase {
        override suspend fun prepare(request: PlaybackPrepareRequest): DomainResult<PreparedPlayback> = error("not needed")
        override suspend fun resolvePlayback(ref: MediaRef): DomainResult<PlayerMedia> {
            if (fails) return DomainResult.Failure(DomainError.ExternalFailure("resolve failed"))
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
        var lastWritten: UserTrackSelection? = null
        var lastWrittenRef: MediaRef? = null
        private val storage = mutableMapOf<MediaRef, UserTrackSelection>()
        private val writes = MutableSharedFlow<MediaRef>(extraBufferCapacity = 64)
        override suspend fun get(ref: MediaRef): DomainResult<UserTrackSelection?> = DomainResult.Success(storage[ref])
        override suspend fun set(ref: MediaRef, selection: UserTrackSelection): DomainResult<Unit> {
            lastWritten = selection
            lastWrittenRef = ref
            storage[ref] = selection
            writes.tryEmit(ref)
            return DomainResult.Success(Unit)
        }
        override fun observe(ref: MediaRef): Flow<UserTrackSelection?> =
            merge(flow { emit(storage[ref]) }, writes.filter { it == ref }.map { storage[ref] })
    }
}
