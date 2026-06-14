package me.paxton.yanamix.feature.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.data.playback.PlaybackPrepareRequest
import me.paxton.yanamix.data.playback.PlaybackProgressReason
import me.paxton.yanamix.data.playback.PlaybackUseCase
import me.paxton.yanamix.data.playback.PreparedPlayback
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.PlaybackSessionId
import me.paxton.yanamix.domain.playback.PlaybackSessionRef
import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.backend.fake.FakeMediaPlayer

class PlayerPlaybackEventBridgeTest {
    private val session = PlaybackSessionRef(PlaybackSessionId("session-1"))

    @Test
    fun loadEventsDoNotReportPlaybackStart() = runTest {
        val useCase = RecordingPlaybackUseCase()
        val bridge = PlayerPlaybackEventBridge(useCase, session)
        val player = FakeMediaPlayer(duration = 500.milliseconds)

        player.load(fakeMedia())
        player.events.take(2).collect { event -> bridge.onEvent(event) }

        assertEquals(0, useCase.startedPositions.size)
        assertEquals(0, useCase.progressPositions.size)
        assertEquals(0, useCase.completedPositions.size)
        assertEquals(0, useCase.stoppedPositions.size)

        player.release()
    }

    @Test
    fun fakePlayerStartedProgressAndCompletedDrivePlaybackUseCase() = runTest {
        val useCase = RecordingPlaybackUseCase()
        val bridge = PlayerPlaybackEventBridge(useCase, session)
        val player = FakeMediaPlayer(duration = 250.milliseconds)

        player.load(fakeMedia())
        player.play()
        player.events.take(6).collect { event ->
            assertIs<DomainResult.Success<Unit>>(bridge.onEvent(event))
        }

        assertEquals(listOf(Duration.ZERO), useCase.startedPositions)
        assertEquals(listOf(250.milliseconds), useCase.progressPositions)
        assertEquals(listOf(PlaybackProgressReason.Periodic), useCase.progressReasons)
        assertEquals(listOf(250.milliseconds), useCase.completedPositions)
        assertEquals(0, useCase.stoppedPositions.size)
        assertEquals(0, useCase.closedSessions.size)

        player.release()
    }

    @Test
    fun stoppedStateReportsStopOnce() = runTest {
        val useCase = RecordingPlaybackUseCase()
        val bridge = PlayerPlaybackEventBridge(useCase, session, initialPosition = 12.seconds)

        assertIs<DomainResult.Success<Unit>>(bridge.onEvent(PlayerEvent.StateChanged(PlayerState.Ready, PlayerState.Playing)))
        assertIs<DomainResult.Success<Unit>>(bridge.onEvent(PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Stopped)))
        assertIs<DomainResult.Success<Unit>>(bridge.onEvent(PlayerEvent.PlaybackCompleted))

        assertEquals(listOf(12.seconds), useCase.startedPositions)
        assertEquals(listOf(12.seconds), useCase.stoppedPositions)
        assertEquals(0, useCase.completedPositions.size)
    }

    @Test
    fun startedStatePreservesFractionalResumePosition() = runTest {
        val useCase = RecordingPlaybackUseCase()
        val resumePosition = 12.seconds + 345.milliseconds
        val bridge = PlayerPlaybackEventBridge(useCase, session, initialPosition = resumePosition)

        assertIs<DomainResult.Success<Unit>>(bridge.onEvent(PlayerEvent.StateChanged(PlayerState.Ready, PlayerState.Playing)))

        assertEquals(listOf(resumePosition), useCase.startedPositions)
    }

    @Test
    fun pausedStateReportsCheckpointProgress() = runTest {
        val useCase = RecordingPlaybackUseCase()
        val bridge = PlayerPlaybackEventBridge(useCase, session, initialPosition = 12.seconds)

        assertIs<DomainResult.Success<Unit>>(bridge.onEvent(PlayerEvent.StateChanged(PlayerState.Ready, PlayerState.Playing)))
        assertIs<DomainResult.Success<Unit>>(bridge.onEvent(PlayerEvent.PositionChanged(PlayerPosition(14.seconds))))
        assertIs<DomainResult.Success<Unit>>(bridge.onEvent(PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Paused)))

        assertEquals(listOf(12.seconds), useCase.startedPositions)
        assertEquals(listOf(14.seconds, 14.seconds), useCase.progressPositions)
        assertEquals(
            listOf(PlaybackProgressReason.Periodic, PlaybackProgressReason.Checkpoint),
            useCase.progressReasons,
        )
        assertEquals(listOf(false, true), useCase.progressPausedStates)
    }

    @Test
    fun seekCompletedReportsCheckpointAtSeekPosition() = runTest {
        val useCase = RecordingPlaybackUseCase()
        val bridge = PlayerPlaybackEventBridge(useCase, session)

        assertIs<DomainResult.Success<Unit>>(bridge.onEvent(PlayerEvent.StateChanged(PlayerState.Ready, PlayerState.Playing)))
        assertIs<DomainResult.Success<Unit>>(bridge.onEvent(PlayerEvent.SeekCompleted(PlayerPosition(42.seconds))))

        assertEquals(listOf(Duration.ZERO), useCase.startedPositions)
        assertEquals(listOf(42.seconds), useCase.progressPositions)
        assertEquals(listOf(PlaybackProgressReason.Checkpoint), useCase.progressReasons)
        assertEquals(listOf(false), useCase.progressPausedStates)
    }

    @Test
    fun seekCompletedPreservesFractionalMillisecondPosition() = runTest {
        val useCase = RecordingPlaybackUseCase()
        val bridge = PlayerPlaybackEventBridge(useCase, session)
        val seekPosition = 42.seconds + 123.milliseconds

        assertIs<DomainResult.Success<Unit>>(bridge.onEvent(PlayerEvent.StateChanged(PlayerState.Ready, PlayerState.Playing)))
        assertIs<DomainResult.Success<Unit>>(bridge.onEvent(PlayerEvent.SeekCompleted(PlayerPosition(seekPosition))))

        assertEquals(listOf(Duration.ZERO), useCase.startedPositions)
        assertEquals(listOf(seekPosition), useCase.progressPositions)
        assertEquals(listOf(PlaybackProgressReason.Checkpoint), useCase.progressReasons)
    }

    @Test
    fun pauseCheckpointReportsCheckpointAtEventPosition() = runTest {
        val useCase = RecordingPlaybackUseCase()
        val bridge = PlayerPlaybackEventBridge(useCase, session, initialPosition = 12.seconds)

        assertIs<DomainResult.Success<Unit>>(bridge.onEvent(PlayerEvent.StateChanged(PlayerState.Ready, PlayerState.Playing)))
        assertIs<DomainResult.Success<Unit>>(bridge.onEvent(PlayerEvent.PauseCheckpoint(PlayerPosition(18.seconds))))

        assertEquals(listOf(12.seconds), useCase.startedPositions)
        assertEquals(listOf(18.seconds), useCase.progressPositions)
        assertEquals(listOf(PlaybackProgressReason.Checkpoint), useCase.progressReasons)
        assertEquals(listOf(true), useCase.progressPausedStates)
    }

    @Test
    fun closeClearsPreparedSessionWithoutReportingStop() = runTest {
        val useCase = RecordingPlaybackUseCase()
        val bridge = PlayerPlaybackEventBridge(useCase, session)

        assertIs<DomainResult.Success<Unit>>(bridge.close())

        assertEquals(listOf(session), useCase.closedSessions)
        assertEquals(0, useCase.startedPositions.size)
        assertEquals(0, useCase.stoppedPositions.size)
        assertEquals(0, useCase.completedPositions.size)
    }

    private fun fakeMedia(): PlayerMedia = PlayerMedia(
        id = "media-1",
        title = "Movie",
        duration = 250.milliseconds,
        sources = listOf(PlayerMediaSource(id = "source-1", uri = "fake://media-1")),
    )

    private class RecordingPlaybackUseCase : PlaybackUseCase {
        val startedPositions = mutableListOf<Duration>()
        val progressPositions = mutableListOf<Duration>()
        val progressReasons = mutableListOf<PlaybackProgressReason>()
        val progressPausedStates = mutableListOf<Boolean>()
        val completedPositions = mutableListOf<Duration>()
        val stoppedPositions = mutableListOf<Duration>()
        val closedSessions = mutableListOf<PlaybackSessionRef>()

        override suspend fun prepare(request: PlaybackPrepareRequest): DomainResult<PreparedPlayback> = error("not needed")

        override suspend fun reportStarted(session: PlaybackSessionRef, position: Duration): DomainResult<Unit> {
            startedPositions += position
            return DomainResult.Success(Unit)
        }

        override suspend fun reportProgress(
            session: PlaybackSessionRef,
            position: Duration,
            reason: PlaybackProgressReason,
            isPaused: Boolean,
        ): DomainResult<Unit> {
            progressPositions += position
            progressReasons += reason
            progressPausedStates += isPaused
            return DomainResult.Success(Unit)
        }

        override suspend fun reportCompleted(session: PlaybackSessionRef, position: Duration): DomainResult<Unit> {
            completedPositions += position
            return DomainResult.Success(Unit)
        }

        override suspend fun reportStopped(session: PlaybackSessionRef, position: Duration): DomainResult<Unit> {
            stoppedPositions += position
            return DomainResult.Success(Unit)
        }

        override suspend fun close(session: PlaybackSessionRef): DomainResult<Unit> {
            closedSessions += session
            return DomainResult.Success(Unit)
        }
    }
}
