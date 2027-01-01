package me.paxton.yanamix.feature.details

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.data.playback.CachedPlaybackTracksSource
import me.paxton.yanamix.data.playback.PlaybackPrepareRequest
import me.paxton.yanamix.data.playback.PlaybackProgressReason
import me.paxton.yanamix.data.playback.PlaybackUseCase
import me.paxton.yanamix.data.playback.PreparedPlayback
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.playback.PlaybackSessionRef
import me.paxton.yanamix.domain.playback.UserTrackSelection
import me.paxton.yanamix.domain.repository.TrackSelectionRepository
import me.paxton.yanamix.videoplayer.api.CachedPlaybackSource
import me.paxton.yanamix.videoplayer.api.PlayerAudioTrack
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.SelectedTrackState

@OptIn(ExperimentalCoroutinesApi::class)
class DetailsTrackSelectionCoordinatorTest {
    private val serverId = ServerId("srv-1")
    private val seriesRef = MediaRef(serverId, MediaId("series-1"))
    private val ep1 = MediaRef(serverId, MediaId("ep-1"))
    private val ep2 = MediaRef(serverId, MediaId("ep-2"))

    private fun contentFor(target: MediaRef): DetailsUiState.Content = DetailsUiState.Content(
        detail = MediaDetail(ref = seriesRef, title = "Show", type = MediaType.Series),
        playbackTargetRef = target,
        trackPreviewState = TrackPreviewState.Loading,
    )

    private fun mediaFor(ref: MediaRef, audioId: String): PlayerMedia {
        val tracks = PlayerTracks(audio = listOf(PlayerAudioTrack(id = audioId, codec = "aac", language = "eng")))
        return PlayerMedia(
            id = ref.mediaId.value,
            title = ref.mediaId.value,
            sources = listOf(
                PlayerMediaSource(
                    id = "src-${ref.mediaId.value}",
                    uri = "https://example.test/${ref.mediaId.value}",
                    tracks = tracks,
                    selectedTracks = SelectedTrackState(audioTrackId = audioId),
                ),
            ),
            tracks = tracks,
        )
    }

    @Test
    fun switchingTargetCancelsPreviousResolutionAndDiscardsStaleTracks() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val ep1Gate = CompletableDeferred<DomainResult<PlayerMedia>>()
        val ep2Gate = CompletableDeferred<DomainResult<PlayerMedia>>()
        val state = MutableStateFlow<DetailsUiState>(contentFor(ep1))
        var contextChangedCount = 0

        val playbackUseCase = FakePlaybackUseCase { ref ->
            if (ref == ep1) ep1Gate.await() else ep2Gate.await()
        }
        val repo = InMemoryTrackSelectionRepo()

        val coordinator = DetailsTrackSelectionCoordinator(
            ref = seriesRef,
            scope = scope,
            playbackUseCase = playbackUseCase,
            trackSelectionRepository = repo,
            state = state,
            onTrackContextChanged = { contextChangedCount++ },
        )

        coordinator.resolveTracksFor(ep1)
        scope.runCurrent()

        // Switch target to ep2 before ep1 resolves.
        state.value = contentFor(ep2)
        coordinator.resolveTracksFor(ep2)
        scope.runCurrent()

        // Completing stale ep1 must not overwrite ep2 state.
        ep1Gate.complete(DomainResult.Success(mediaFor(ep1, "audio-ep1")))
        scope.runCurrent()
        assertEquals(TrackPreviewState.Loading, (state.value as DetailsUiState.Content).trackPreviewState)
        assertEquals(0, contextChangedCount)

        // Completing ep2 applies ep2 tracks and notifies cross-server context.
        ep2Gate.complete(DomainResult.Success(mediaFor(ep2, "audio-ep2")))
        scope.advanceUntilIdle()
        val finalContent = state.value as DetailsUiState.Content
        assertEquals(TrackPreviewState.Ready, finalContent.trackPreviewState)
        assertEquals("audio-ep2", finalContent.selectedTracks.audioTrackId)
        assertEquals(1, contextChangedCount)
    }

    @Test
    fun cachedTracksAreDiscardedWhenTargetChangesBeforeCacheReadCompletes() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val cacheGate = CompletableDeferred<DomainResult<List<CachedPlaybackSource>>>()
        val resolveGate = CompletableDeferred<DomainResult<PlayerMedia>>()
        val state = MutableStateFlow<DetailsUiState>(contentFor(ep1))

        val cacheSource = object : CachedPlaybackTracksSource {
            override suspend fun cachedPlaybackTracks(ref: MediaRef): DomainResult<List<CachedPlaybackSource>> =
                if (ref == ep1) cacheGate.await() else DomainResult.Success(emptyList())
        }
        val playbackUseCase = FakePlaybackUseCase { resolveGate.await() }

        val coordinator = DetailsTrackSelectionCoordinator(
            ref = seriesRef,
            scope = scope,
            playbackUseCase = playbackUseCase,
            trackSelectionRepository = InMemoryTrackSelectionRepo(),
            cachedPlaybackTracksSource = cacheSource,
            state = state,
            onTrackContextChanged = {},
        )

        coordinator.resolveTracksFor(ep1)
        scope.runCurrent()

        // Switch state target to ep2 without cancelling ep1 yet to verify target guard.
        state.value = contentFor(ep2)
        cacheGate.complete(
            DomainResult.Success(
                listOf(CachedPlaybackSource(id = "cached-ep1", container = "mkv")),
            ),
        )
        scope.runCurrent()

        assertTrue((state.value as DetailsUiState.Content).cachedSources.isEmpty())
        resolveGate.complete(DomainResult.Success(mediaFor(ep2, "audio-ep2")))
        scope.advanceUntilIdle()
    }

    @Test
    fun externalSelectionObservationUpdatesStateAndNotifiesTrackContextChanged() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val repo = InMemoryTrackSelectionRepo()
        val state = MutableStateFlow<DetailsUiState>(
            contentFor(ep1).copy(
                tracks = PlayerTracks(
                    audio = listOf(PlayerAudioTrack(id = "ja", codec = "aac", language = "jpn")),
                ),
                trackPreviewState = TrackPreviewState.Ready,
            ),
        )
        var contextChangedCount = 0

        val playbackUseCase = FakePlaybackUseCase { ref -> DomainResult.Success(mediaFor(ref, "en")) }

        val coordinator = DetailsTrackSelectionCoordinator(
            ref = seriesRef,
            scope = scope,
            playbackUseCase = playbackUseCase,
            trackSelectionRepository = repo,
            state = state,
            onTrackContextChanged = { contextChangedCount++ },
        )
        coordinator.start()
        coordinator.resolveTracksFor(ep1)
        scope.runCurrent()
        val before = contextChangedCount

        val externalSelection = UserTrackSelection(audioTrackId = "ja", subtitleTrackId = "zh")
        repo.emitObserved(ep1, externalSelection)
        scope.runCurrent()

        val updated = state.value as DetailsUiState.Content
        assertEquals("ja", updated.selectedTracks.audioTrackId)
        assertEquals("zh", updated.selectedTracks.subtitleTrackId)
        assertEquals(externalSelection, updated.persistedTrackSelection)
        assertEquals(before + 1, contextChangedCount)
    }

    private class FakePlaybackUseCase(
        private val onResolve: suspend (MediaRef) -> DomainResult<PlayerMedia>,
    ) : PlaybackUseCase {
        override suspend fun resolvePlayback(ref: MediaRef): DomainResult<PlayerMedia> = onResolve(ref)
        override suspend fun prepare(request: PlaybackPrepareRequest): DomainResult<PreparedPlayback> = error("unused")
        override suspend fun reportStarted(session: PlaybackSessionRef, position: Duration): DomainResult<Unit> = error("unused")
        override suspend fun reportProgress(session: PlaybackSessionRef, position: Duration, reason: PlaybackProgressReason, isPaused: Boolean): DomainResult<Unit> = error("unused")
        override suspend fun reportCompleted(session: PlaybackSessionRef, position: Duration): DomainResult<Unit> = error("unused")
        override suspend fun reportStopped(session: PlaybackSessionRef, position: Duration): DomainResult<Unit> = error("unused")
        override suspend fun close(session: PlaybackSessionRef): DomainResult<Unit> = error("unused")
    }

    private class InMemoryTrackSelectionRepo : TrackSelectionRepository {
        private val stored = mutableMapOf<MediaRef, UserTrackSelection>()
        private val flows = mutableMapOf<MediaRef, MutableSharedFlow<UserTrackSelection?>>()

        fun emitObserved(ref: MediaRef, selection: UserTrackSelection?) {
            flows.getOrPut(ref) { MutableSharedFlow(replay = 1) }.tryEmit(selection)
        }

        override suspend fun get(ref: MediaRef): DomainResult<UserTrackSelection?> =
            DomainResult.Success(stored[ref])

        override suspend fun set(ref: MediaRef, selection: UserTrackSelection): DomainResult<Unit> {
            stored[ref] = selection
            emitObserved(ref, selection)
            return DomainResult.Success(Unit)
        }

        override fun observe(ref: MediaRef): Flow<UserTrackSelection?> =
            flows.getOrPut(ref) { MutableSharedFlow(replay = 1) }
    }
}
