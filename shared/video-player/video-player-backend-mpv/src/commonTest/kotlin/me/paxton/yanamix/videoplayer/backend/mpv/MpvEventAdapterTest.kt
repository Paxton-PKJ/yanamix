package me.paxton.yanamix.videoplayer.backend.mpv

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.videoplayer.api.CachedRange
import me.paxton.yanamix.videoplayer.api.PlayerBufferingState
import me.paxton.yanamix.videoplayer.api.PlayerError
import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.SelectedTrackState

class MpvEventAdapterTest {
    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun engineEventsAreBridgedThroughInjectedDispatcher() = runTest {
        val upstream = MutableSharedFlow<MpvEngineEvent>()
        val adapter = MpvEventAdapter(
            engine = EventOnlyEngine(upstream),
            eventDispatcher = StandardTestDispatcher(testScheduler),
        )

        val event = async { adapter.events.first() }
        advanceUntilIdle()
        upstream.emit(MpvEngineEvent.Player(PlayerEvent.PlaybackCompleted))
        advanceUntilIdle()

        assertEquals(PlayerEvent.PlaybackCompleted, event.await())
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun rawMpvEventsMapToPlayerEventsWithoutInferringPlayPauseFromBuffering() = runTest {
        val upstream = MutableSharedFlow<MpvEngineEvent>()
        val adapter = MpvEventAdapter(
            engine = EventOnlyEngine(upstream),
            eventDispatcher = StandardTestDispatcher(testScheduler),
        )
        val tracks = PlayerTracks()
        val selected = SelectedTrackState(sourceId = "direct")
        val seekPosition = PlayerPosition(42.seconds, duration = 600.seconds)
        val completedPosition = PlayerPosition(600.seconds, duration = 600.seconds)

        val events = async { adapter.events.take(10).toList() }
        advanceUntilIdle()
        upstream.emit(MpvEngineEvent.State(PlayerState.Playing))
        upstream.emit(MpvEngineEvent.Position(PlayerPosition(10.seconds, duration = 600.seconds)))
        upstream.emit(MpvEngineEvent.State(PlayerState.Paused))
        upstream.emit(MpvEngineEvent.Buffering(PlayerBufferingState(isBuffering = true, cachedRanges = listOf(CachedRange(Duration.ZERO, 30.seconds)))))
        upstream.emit(MpvEngineEvent.Tracks(tracks, selected))
        upstream.emit(MpvEngineEvent.SeekCompleted(seekPosition))
        upstream.emit(MpvEngineEvent.EndFile(MpvEndFileReason.Completed, completedPosition))
        advanceUntilIdle()

        val mapped = events.await()
        assertEquals(PlayerEvent.StateChanged(PlayerState.Idle, PlayerState.Playing), mapped[0])
        assertIs<PlayerEvent.PositionChanged>(mapped[1])
        assertEquals(PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Paused), mapped[2])
        assertEquals(PlayerEvent.BufferingChanged(PlayerBufferingState(true, listOf(CachedRange(Duration.ZERO, 30.seconds)))), mapped[3])
        assertEquals(PlayerEvent.TracksChanged(tracks, selected), mapped[4])
        assertEquals(PlayerEvent.PositionChanged(seekPosition), mapped[5])
        assertEquals(PlayerEvent.SeekCompleted(seekPosition), mapped[6])
        assertEquals(PlayerEvent.PositionChanged(completedPosition), mapped[7])
        assertEquals(PlayerEvent.StateChanged(PlayerState.Paused, PlayerState.Completed), mapped[8])
        assertEquals(PlayerEvent.PlaybackCompleted, mapped[9])
        assertTrue(mapped.none { it == PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Buffering) })
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun rawMpvErrorMapsToPlayerErrorAndErrorState() = runTest {
        val upstream = MutableSharedFlow<MpvEngineEvent>()
        val adapter = MpvEventAdapter(
            engine = EventOnlyEngine(upstream),
            initialState = { PlayerState.Playing },
            eventDispatcher = StandardTestDispatcher(testScheduler),
        )

        val events = async { adapter.events.take(2).toList() }
        advanceUntilIdle()
        upstream.emit(
            MpvEngineEvent.Error(
                MpvEngineFailure(
                    operation = MpvEngineOperation.Load,
                    message = "mpv failed to load media",
                    cause = "file not found",
                ),
            ),
        )
        advanceUntilIdle()

        val mapped = events.await()
        assertEquals(PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Error), mapped[0])
        val error = assertIs<PlayerEvent.ErrorOccurred>(mapped[1]).error
        assertIs<PlayerError.MediaLoadFailed>(error)
        assertEquals("file not found", error.cause)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun mediaPlayerStateFollowsRawEngineStateEventsWhenCollected() = runTest {
        val upstream = MutableSharedFlow<MpvEngineEvent>(replay = 1)
        val player = MpvMediaPlayer(
            engine = EventOnlyEngine(upstream),
            capabilities = mpvPlayerCapabilities(windowsMpvRuntimeProfile()),
        )

        upstream.emit(MpvEngineEvent.State(PlayerState.Buffering))
        val event = player.events.first()
        advanceUntilIdle()

        assertEquals(PlayerEvent.StateChanged(PlayerState.Idle, PlayerState.Buffering), event)
        assertEquals(PlayerState.Buffering, player.state.value)
    }

    private class EventOnlyEngine(
        override val events: Flow<MpvEngineEvent>,
    ) : MpvEngine by noOpMpvEngine()
}

private fun noOpMpvEngine(): MpvEngine = object : MpvEngine {
    override val events: Flow<MpvEngineEvent> = MutableSharedFlow()
    override suspend fun initialize(): MpvEngineResult<Unit> = success()
    override suspend fun load(request: MpvLoadRequest): MpvEngineResult<Unit> = success()
    override suspend fun play(): MpvEngineResult<Unit> = success()
    override suspend fun pause(): MpvEngineResult<Unit> = success()
    override suspend fun stop(): MpvEngineResult<Unit> = success()
    override suspend fun seek(request: MpvSeekRequest): MpvEngineResult<Unit> = success()
    override suspend fun selectAudioTrack(selection: MpvTrackSelection): MpvEngineResult<Unit> = success()
    override suspend fun selectSubtitleTrack(selection: MpvSubtitleSelection): MpvEngineResult<Unit> = success()
    override suspend fun selectVideoTrack(selection: MpvTrackSelection): MpvEngineResult<Unit> = success()
    override suspend fun selectSource(selection: MpvSourceSelection): MpvEngineResult<Unit> = success()
    override suspend fun setPlaybackSpeed(speed: me.paxton.yanamix.videoplayer.api.PlaybackSpeed): MpvEngineResult<Unit> =
        success()
    override suspend fun toggleStatsOverlay(): MpvEngineResult<Unit> = success()
    override suspend fun bindSurface(request: me.paxton.yanamix.videoplayer.api.PlayerSurfaceRequest): MpvEngineResult<me.paxton.yanamix.videoplayer.api.PlayerSurfaceHandle> =
        MpvEngineResult.Success(me.paxton.yanamix.videoplayer.api.PlayerSurfaceHandle("noop"))
    override suspend fun unbindSurface(handle: me.paxton.yanamix.videoplayer.api.PlayerSurfaceHandle): MpvEngineResult<Unit> =
        success()
    override suspend fun release(): MpvEngineResult<Unit> = success()

    private fun success(): MpvEngineResult.Success<Unit> = MpvEngineResult.Success(Unit)
}
