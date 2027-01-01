package me.paxton.yanamix.feature.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.data.playback.PlaybackPrepareRequest
import me.paxton.yanamix.data.playback.PlaybackProgressReason
import me.paxton.yanamix.data.playback.PlaybackUseCase
import me.paxton.yanamix.data.playback.PreparedPlayback
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PlaybackSessionId
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.playback.PlaybackSessionRef
import me.paxton.yanamix.domain.playback.UserTrackSelection
import me.paxton.yanamix.domain.repository.TrackSelectionRepository
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.videoplayer.api.MediaPlayer
import me.paxton.yanamix.videoplayer.api.PlaybackSpeed
import me.paxton.yanamix.videoplayer.api.PlayerCapabilities
import me.paxton.yanamix.videoplayer.api.PlayerError
import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerResult
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceHandle
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceRequest

class PlayerBackgroundLifecycleTest {
    @Test
    fun androidLifecycleGateOnlyPausesOnStopWhenNotChangingConfigurations() {
        assertTrue(
            shouldPauseOnAndroidLifecycleEvent(
                isStopEvent = true,
                isChangingConfigurations = false,
            ),
        )
        assertFalse(
            shouldPauseOnAndroidLifecycleEvent(
                isStopEvent = true,
                isChangingConfigurations = true,
            ),
        )
        assertFalse(
            shouldPauseOnAndroidLifecycleEvent(
                isStopEvent = false,
                isChangingConfigurations = false,
            ),
        )
        assertFalse(
            shouldPauseOnAndroidLifecycleEvent(
                isStopEvent = false,
                isChangingConfigurations = true,
            ),
        )
    }

    @Test
    fun backgroundPausePausesPlayingBufferingAndLoadingAndSkipsInactiveStates() = runTest {
        val activeStates = listOf(PlayerState.Playing, PlayerState.Buffering, PlayerState.Loading)
        val inactiveStates = listOf(
            PlayerState.Idle,
            PlayerState.Ready,
            PlayerState.Paused,
            PlayerState.Stopped,
            PlayerState.Completed,
            PlayerState.Error,
            PlayerState.Released,
        )

        for (state in activeStates) {
            assertTrue(shouldPausePlayerForBackground(state), "Expected $state to trigger background pause")
            val player = LifecycleStubMediaPlayer(initialState = state)
            pausePlayerForBackground(player, appLogger = null)
            assertEquals(1, player.pauseCalls, "Expected pause() once for $state")
            assertFalse(player.desiredPlaying, "Expected desiredPlaying cleared for $state")
        }

        for (state in inactiveStates) {
            assertFalse(shouldPausePlayerForBackground(state), "Expected $state to skip background pause")
            val player = LifecycleStubMediaPlayer(initialState = state)
            pausePlayerForBackground(player, appLogger = null)
            assertEquals(0, player.pauseCalls, "Expected no pause() for $state")
        }
    }

    @Test
    fun backgroundPauseDuringLoadingClearsDesiredPlayingSoLoadSettlesPaused() = runTest {
        val player = LifecycleStubMediaPlayer(initialState = PlayerState.Loading, initialDesiredPlaying = true)

        pausePlayerForBackground(player, appLogger = null)

        assertEquals(1, player.pauseCalls)
        assertFalse(player.desiredPlaying)
        assertEquals(PlayerState.Loading, player.state.value)

        // When loading finishes, playback must settle in Paused instead of starting in the background.
        player.finishLoad()
        assertEquals(PlayerState.Paused, player.state.value)
        assertEquals(0, player.playCalls)
    }

    @Test
    fun backgroundPauseDuringPlayingCheckpointsPausedPositionAndDoesNotAutoResume() = runTest {
        val useCase = BackgroundRecordingPlaybackUseCase()
        val bridge = PlayerPlaybackEventBridge(
            playbackUseCase = useCase,
            session = PlaybackSessionRef(PlaybackSessionId("bg-session")),
            ref = MediaRef(ServerId("server-1"), MediaId("media-1")),
            trackSelectionRepository = NoopTrackSelectionRepository(),
        )
        val player = LifecycleStubMediaPlayer(
            initialState = PlayerState.Playing,
            positionOnPause = PlayerPosition(73.seconds, 300.seconds),
        )

        assertIs<DomainResult.Success<Unit>>(
            bridge.onEvent(PlayerEvent.StateChanged(PlayerState.Loading, PlayerState.Playing)),
        )

        pausePlayerForBackground(player, appLogger = null)

        assertEquals(PlayerState.Paused, player.state.value)
        assertEquals(1, player.pauseCalls)
        for (event in player.emittedEvents) {
            assertIs<DomainResult.Success<Unit>>(bridge.onEvent(event))
        }

        assertEquals(listOf(73.seconds), useCase.checkpointPositions)
        assertEquals(listOf(true), useCase.checkpointPausedFlags)

        // Returning to foreground (non-stop lifecycle event) must not trigger resume or another pause.
        assertFalse(
            shouldPauseOnAndroidLifecycleEvent(
                isStopEvent = false,
                isChangingConfigurations = false,
            ),
        )
        assertEquals(PlayerState.Paused, player.state.value)
        assertEquals(0, player.playCalls)
    }

    @Test
    fun backgroundPauseLogsFailureAndRethrowsCancellation() = runTest {
        val logger = RecordingAppLogger()
        val failingPlayer = LifecycleStubMediaPlayer(
            initialState = PlayerState.Playing,
            pauseResult = PlayerResult.Failure(PlayerError.BackendFailure("pause failed")),
        )

        pausePlayerForBackground(failingPlayer, appLogger = logger)
        assertEquals(1, logger.warnings.size)
        assertTrue(logger.warnings.single().contains("pause failed"))

        val cancellingPlayer = LifecycleStubMediaPlayer(
            initialState = PlayerState.Playing,
            pauseThrowable = CancellationException("cancelled"),
        )
        assertFailsWith<CancellationException> {
            pausePlayerForBackground(cancellingPlayer, appLogger = logger)
        }
    }
}

private class LifecycleStubMediaPlayer(
    initialState: PlayerState,
    initialDesiredPlaying: Boolean = true,
    private val positionOnPause: PlayerPosition = PlayerPosition(30.seconds, 120.seconds),
    private val pauseResult: PlayerResult<Unit> = PlayerResult.Success(Unit),
    private val pauseThrowable: Throwable? = null,
) : MediaPlayer {
    override val capabilities: PlayerCapabilities = PlayerCapabilities()

    private val _state = MutableStateFlow(initialState)
    override val state: StateFlow<PlayerState> = _state.asStateFlow()

    private val _events = MutableSharedFlow<PlayerEvent>(extraBufferCapacity = 16)
    override val events: Flow<PlayerEvent> = _events.asSharedFlow()

    var desiredPlaying: Boolean = initialDesiredPlaying
    var pauseCalls: Int = 0
    var playCalls: Int = 0
    val emittedEvents = mutableListOf<PlayerEvent>()

    override suspend fun load(media: PlayerMedia, startPosition: PlayerPosition?): PlayerResult<Unit> =
        PlayerResult.Success(Unit)

    override suspend fun play(): PlayerResult<Unit> {
        playCalls += 1
        desiredPlaying = true
        val previous = _state.value
        _state.value = PlayerState.Playing
        recordEvent(PlayerEvent.StateChanged(previous, PlayerState.Playing))
        return PlayerResult.Success(Unit)
    }

    override suspend fun pause(): PlayerResult<Unit> {
        pauseCalls += 1
        pauseThrowable?.let { throw it }
        desiredPlaying = false
        if (pauseResult is PlayerResult.Failure) return pauseResult
        val previous = _state.value
        if (previous != PlayerState.Loading) {
            recordEvent(PlayerEvent.PositionChanged(positionOnPause))
            _state.value = PlayerState.Paused
            recordEvent(PlayerEvent.StateChanged(previous, PlayerState.Paused))
        }
        return pauseResult
    }

    fun finishLoad() {
        val next = if (desiredPlaying) PlayerState.Playing else PlayerState.Paused
        val previous = _state.value
        _state.value = next
        recordEvent(PlayerEvent.StateChanged(previous, next))
    }

    private fun recordEvent(event: PlayerEvent) {
        emittedEvents.add(event)
        _events.tryEmit(event)
    }

    override suspend fun stop(): PlayerResult<Unit> = PlayerResult.Success(Unit)
    override suspend fun seek(position: PlayerPosition): PlayerResult<Unit> = PlayerResult.Success(Unit)
    override suspend fun selectAudioTrack(trackId: String): PlayerResult<Unit> = PlayerResult.Success(Unit)
    override suspend fun selectSubtitleTrack(trackId: String?): PlayerResult<Unit> = PlayerResult.Success(Unit)
    override suspend fun selectVideoTrack(trackId: String): PlayerResult<Unit> = PlayerResult.Success(Unit)
    override suspend fun selectSource(sourceId: String): PlayerResult<Unit> = PlayerResult.Success(Unit)
    override suspend fun setPlaybackSpeed(speed: PlaybackSpeed): PlayerResult<Unit> = PlayerResult.Success(Unit)
    override suspend fun toggleStatsOverlay(): PlayerResult<Unit> = PlayerResult.Success(Unit)
    override suspend fun bindSurface(request: PlayerSurfaceRequest): PlayerResult<PlayerSurfaceHandle> =
        PlayerResult.Failure(PlayerError.UnsupportedOperation("stub"))
    override suspend fun unbindSurface(handle: PlayerSurfaceHandle): PlayerResult<Unit> = PlayerResult.Success(Unit)
    override suspend fun release(): PlayerResult<Unit> = PlayerResult.Success(Unit)
}

private class BackgroundRecordingPlaybackUseCase : PlaybackUseCase {
    val checkpointPositions = mutableListOf<Duration>()
    val checkpointPausedFlags = mutableListOf<Boolean>()

    override suspend fun prepare(request: PlaybackPrepareRequest): DomainResult<PreparedPlayback> =
        error("unused in test")

    override suspend fun resolvePlayback(ref: MediaRef): DomainResult<PlayerMedia> =
        error("unused in test")

    override suspend fun reportStarted(session: PlaybackSessionRef, position: Duration): DomainResult<Unit> =
        DomainResult.Success(Unit)

    override suspend fun reportProgress(
        session: PlaybackSessionRef,
        position: Duration,
        reason: PlaybackProgressReason,
        isPaused: Boolean,
    ): DomainResult<Unit> {
        if (reason == PlaybackProgressReason.Checkpoint) {
            checkpointPositions.add(position)
            checkpointPausedFlags.add(isPaused)
        }
        return DomainResult.Success(Unit)
    }

    override suspend fun reportCompleted(session: PlaybackSessionRef, finalPosition: Duration): DomainResult<Unit> =
        DomainResult.Success(Unit)

    override suspend fun reportStopped(session: PlaybackSessionRef, finalPosition: Duration): DomainResult<Unit> =
        DomainResult.Success(Unit)

    override suspend fun close(session: PlaybackSessionRef): DomainResult<Unit> = DomainResult.Success(Unit)
}

private class NoopTrackSelectionRepository : TrackSelectionRepository {
    override suspend fun get(ref: MediaRef): DomainResult<UserTrackSelection?> = DomainResult.Success(null)
    override suspend fun set(ref: MediaRef, selection: UserTrackSelection): DomainResult<Unit> = DomainResult.Success(Unit)
    override fun observe(ref: MediaRef): Flow<UserTrackSelection?> = MutableStateFlow(null)
}

private class RecordingAppLogger : AppLogger {
    val warnings = mutableListOf<String>()

    override fun log(
        level: LogLevel,
        tag: String,
        message: String,
        cause: Throwable?,
        context: LogContext?,
    ) {
        if (level == LogLevel.Warning) {
            warnings.add(message)
        }
    }
}
