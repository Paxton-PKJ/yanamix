package me.paxton.yanamix.feature.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import me.paxton.yanamix.data.playback.PlaybackPrepareRequest
import me.paxton.yanamix.data.playback.PlaybackProgressReason
import me.paxton.yanamix.data.playback.PlaybackUseCase
import me.paxton.yanamix.data.playback.PreparedPlayback
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.PlaybackSessionId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.playback.PlaybackSessionRef
import me.paxton.yanamix.domain.playback.UserTrackSelection
import me.paxton.yanamix.domain.repository.TrackSelectionRepository
import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.SelectedTrackState
import me.paxton.yanamix.videoplayer.api.TrackChangeOrigin
import me.paxton.yanamix.videoplayer.backend.fake.FakeMediaPlayer

class PlayerPlaybackEventBridgeTest {
    private val session = PlaybackSessionRef(PlaybackSessionId("session-1"))
    private val ref = MediaRef(ServerId("server-1"), MediaId("media-1"))

    private fun bridge(
        useCase: PlaybackUseCase,
        trackSelectionRepository: TrackSelectionRepository = RecordingTrackSelectionRepository(),
        initialPosition: Duration = Duration.ZERO,
    ): PlayerPlaybackEventBridge = PlayerPlaybackEventBridge(
        playbackUseCase = useCase,
        session = session,
        ref = ref,
        trackSelectionRepository = trackSelectionRepository,
        initialPosition = initialPosition,
    )

    @Test
    fun loadEventsDoNotReportPlaybackStart() = runTest {
        val useCase = RecordingPlaybackUseCase()
        val bridge = bridge(useCase)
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
        val bridge = bridge(useCase)
        val player = FakeMediaPlayer(duration = 250.milliseconds)

        player.load(fakeMedia())
        player.play()
        // load() emits StateChanged(Ready), TracksChanged, FirstFrameRendered; play() emits
        // StateChanged(Playing); progress emits PositionChanged, StateChanged(Completed),
        // PlaybackCompleted. Collect through PlaybackCompleted to drive the full lifecycle.
        player.events.take(7).collect { event ->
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
        val bridge = bridge(useCase, initialPosition = 12.seconds)

        assertIs<DomainResult.Success<Unit>>(bridge.onEvent(PlayerEvent.StateChanged(PlayerState.Ready, PlayerState.Playing)))
        assertIs<DomainResult.Success<Unit>>(bridge.onEvent(PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Stopped)))
        assertIs<DomainResult.Success<Unit>>(bridge.onEvent(PlayerEvent.PlaybackCompleted()))

        assertEquals(listOf(12.seconds), useCase.startedPositions)
        assertEquals(listOf(12.seconds), useCase.stoppedPositions)
        assertEquals(0, useCase.completedPositions.size)
    }

    @Test
    fun failedStartThenStoppedReturnsFailureAndProgressIsStillForwarded() = runTest {
        val useCase = RecordingPlaybackUseCase(
            startResult = DomainResult.Failure(me.paxton.yanamix.domain.error.PlaybackError.NetworkFailure("offline")),
            stopResult = DomainResult.Failure(me.paxton.yanamix.domain.error.PlaybackError.NetworkFailure("offline")),
        )
        val bridge = bridge(useCase)

        assertIs<DomainResult.Failure>(bridge.onEvent(PlayerEvent.StateChanged(PlayerState.Ready, PlayerState.Playing)))
        assertIs<DomainResult.Success<Unit>>(bridge.onEvent(PlayerEvent.PositionChanged(PlayerPosition(12.seconds))))
        val terminal = bridge.onEvent(PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Stopped))

        assertIs<DomainResult.Failure>(terminal)
        assertEquals(listOf(12.seconds), useCase.progressPositions)
    }

    @Test
    fun startedStatePreservesFractionalResumePosition() = runTest {
        val useCase = RecordingPlaybackUseCase()
        val resumePosition = 12.seconds + 345.milliseconds
        val bridge = bridge(useCase, initialPosition = resumePosition)

        assertIs<DomainResult.Success<Unit>>(bridge.onEvent(PlayerEvent.StateChanged(PlayerState.Ready, PlayerState.Playing)))

        assertEquals(listOf(resumePosition), useCase.startedPositions)
    }

    @Test
    fun pausedStateReportsCheckpointProgress() = runTest {
        val useCase = RecordingPlaybackUseCase()
        val bridge = bridge(useCase, initialPosition = 12.seconds)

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
        val bridge = bridge(useCase)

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
        val bridge = bridge(useCase)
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
        val bridge = bridge(useCase, initialPosition = 12.seconds)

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
        val bridge = bridge(useCase)

        assertIs<DomainResult.Success<Unit>>(bridge.close())

        assertEquals(listOf(session), useCase.closedSessions)
        assertEquals(0, useCase.startedPositions.size)
        assertEquals(0, useCase.stoppedPositions.size)
        assertEquals(0, useCase.completedPositions.size)
    }

    @Test
    fun closePersistsFinalPositionWhenPlaybackWasObserved() = runTest {
        val useCase = RecordingPlaybackUseCase()
        val bridge = bridge(useCase, initialPosition = 5.seconds)

        assertIs<DomainResult.Success<Unit>>(bridge.onEvent(PlayerEvent.StateChanged(PlayerState.Ready, PlayerState.Playing)))
        assertIs<DomainResult.Success<Unit>>(bridge.close(finalPosition = 95.seconds, playbackStarted = true))

        assertEquals(listOf(5.seconds), useCase.startedPositions)
        assertEquals(listOf(95.seconds), useCase.stoppedPositions)
        assertEquals(0, useCase.closedSessions.size)
    }

    @Test
    fun closeFailureRollsBackTerminalReportedSoRetryDoesNotReturnFalseSuccess() = runTest {
        val useCase = RecordingPlaybackUseCase(
            stopResult = DomainResult.Failure(me.paxton.yanamix.domain.error.PlaybackError.NetworkFailure("offline")),
        )
        val bridge = bridge(useCase, initialPosition = 5.seconds)

        assertIs<DomainResult.Success<Unit>>(bridge.onEvent(PlayerEvent.StateChanged(PlayerState.Ready, PlayerState.Playing)))
        assertIs<DomainResult.Failure>(bridge.close(finalPosition = 95.seconds, playbackStarted = true))
        assertIs<DomainResult.Failure>(bridge.close(finalPosition = 95.seconds, playbackStarted = true))
        assertEquals(listOf(95.seconds, 95.seconds), useCase.stoppedPositions)
    }

    @Test
    fun userTrackChangeWithMappedTracksWritesSelection() = runTest {
        val useCase = RecordingPlaybackUseCase()
        val trackRepo = RecordingTrackSelectionRepository()
        val bridge = bridge(useCase, trackSelectionRepository = trackRepo)

        assertIs<DomainResult.Success<Unit>>(
            bridge.onEvent(
                PlayerEvent.TracksChanged(
                    tracks = PlayerTracks(),
                    selected = SelectedTrackState(audioTrackId = "2", subtitleTrackId = "5"),
                    origin = TrackChangeOrigin.User,
                ),
            ),
        )

        assertEquals(
            listOf(ref to UserTrackSelection(audioTrackId = "2", subtitleTrackId = "5")),
            trackRepo.writes,
        )
    }

    @Test
    fun userTrackChangePreservesPreferredSourceIdAndAppliesClearedTrackIds() = runTest {
        val useCase = RecordingPlaybackUseCase()
        val trackRepo = RecordingTrackSelectionRepository()
        trackRepo.set(
            ref,
            UserTrackSelection(
                videoTrackId = "0",
                audioTrackId = "1",
                subtitleTrackId = "4",
                preferredSourceId = "source-2",
            ),
        )
        val bridge = bridge(useCase, trackSelectionRepository = trackRepo)

        assertIs<DomainResult.Success<Unit>>(
            bridge.onEvent(
                PlayerEvent.TracksChanged(
                    tracks = PlayerTracks(),
                    selected = SelectedTrackState(
                        videoTrackId = "0",
                        audioTrackId = "2",
                        subtitleTrackId = null,
                    ),
                    origin = TrackChangeOrigin.User,
                ),
            ),
        )

        val expected = UserTrackSelection(
            videoTrackId = "0",
            audioTrackId = "2",
            subtitleTrackId = null,
            preferredSourceId = "source-2",
        )
        assertEquals(DomainResult.Success(expected), trackRepo.get(ref))
        assertEquals(ref to expected, trackRepo.writes.last())
    }

    @Test
    fun systemTrackChangeDoesNotWriteSelection() = runTest {
        val useCase = RecordingPlaybackUseCase()
        val trackRepo = RecordingTrackSelectionRepository()
        val bridge = bridge(useCase, trackSelectionRepository = trackRepo)

        assertIs<DomainResult.Success<Unit>>(
            bridge.onEvent(
                PlayerEvent.TracksChanged(
                    tracks = PlayerTracks(),
                    selected = SelectedTrackState(audioTrackId = "2"),
                    origin = TrackChangeOrigin.System,
                ),
            ),
        )

        assertEquals(0, trackRepo.writes.size)
    }

    @Test
    fun failedStopLeavesTerminalUnlatchedSoCloseRetries() = runTest {
        val results = ArrayDeque<DomainResult<Unit>>(
            listOf(
                DomainResult.Failure(me.paxton.yanamix.domain.error.PlaybackError.NetworkFailure("offline")),
                DomainResult.Success(Unit),
            ),
        )
        val useCase = RecordingPlaybackUseCase(
            stopResultProvider = { results.removeFirst() },
        )
        val bridge = bridge(useCase, initialPosition = 20.seconds)

        assertIs<DomainResult.Success<Unit>>(bridge.onEvent(PlayerEvent.StateChanged(PlayerState.Ready, PlayerState.Playing)))
        assertIs<DomainResult.Failure>(bridge.onEvent(PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Stopped)))
        assertIs<DomainResult.Success<Unit>>(bridge.close())
        // Once close succeeds, subsequent terminal calls are suppressed.
        assertIs<DomainResult.Success<Unit>>(bridge.close())

        assertEquals(listOf(20.seconds, 20.seconds), useCase.stoppedPositions)
        assertEquals(0, useCase.closedSessions.size)
    }

    @Test
    fun failedCompletedLeavesTerminalUnlatchedSoCloseRetries() = runTest {
        val useCase = RecordingPlaybackUseCase(
            completedResult = DomainResult.Failure(me.paxton.yanamix.domain.error.PlaybackError.NetworkFailure("offline")),
        )
        val bridge = bridge(useCase, initialPosition = 30.seconds)

        assertIs<DomainResult.Success<Unit>>(bridge.onEvent(PlayerEvent.StateChanged(PlayerState.Ready, PlayerState.Playing)))
        assertIs<DomainResult.Failure>(bridge.onEvent(PlayerEvent.PlaybackCompleted()))
        assertIs<DomainResult.Success<Unit>>(bridge.close())

        assertEquals(listOf(30.seconds), useCase.completedPositions)
        assertEquals(listOf(30.seconds), useCase.stoppedPositions)
        assertEquals(0, useCase.closedSessions.size)
    }

    @Test
    fun concurrentStopAndClosePreventsDuplicateTerminalCallsWhenFirstSucceeds() = runTest {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val useCase = RecordingPlaybackUseCase(
            onStop = {
                entered.complete(Unit)
                release.await()
            },
        )
        val bridge = bridge(useCase, initialPosition = 15.seconds)
        assertIs<DomainResult.Success<Unit>>(bridge.onEvent(PlayerEvent.StateChanged(PlayerState.Ready, PlayerState.Playing)))

        val stopJob = async { bridge.onEvent(PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Stopped)) }
        entered.await()
        val closeJob = async { bridge.close() }
        yield()
        assertEquals(0, useCase.stoppedPositions.size)

        release.complete(Unit)
        assertIs<DomainResult.Success<Unit>>(stopJob.await())
        assertIs<DomainResult.Success<Unit>>(closeJob.await())

        assertEquals(listOf(15.seconds), useCase.stoppedPositions)
        assertEquals(0, useCase.closedSessions.size)
    }

    @Test
    fun concurrentStopAndCloseAllowsCloseRetryWhenFirstFails() = runTest {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var stopCalls = 0
        val useCase = RecordingPlaybackUseCase(
            stopResultProvider = {
                if (stopCalls == 1) {
                    DomainResult.Failure(me.paxton.yanamix.domain.error.PlaybackError.NetworkFailure("offline"))
                } else {
                    DomainResult.Success(Unit)
                }
            },
            onStop = {
                stopCalls++
                if (stopCalls == 1) {
                    entered.complete(Unit)
                    release.await()
                }
            },
        )
        val bridge = bridge(useCase, initialPosition = 15.seconds)
        assertIs<DomainResult.Success<Unit>>(bridge.onEvent(PlayerEvent.StateChanged(PlayerState.Ready, PlayerState.Playing)))

        val stopJob = async { bridge.onEvent(PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Stopped)) }
        entered.await()
        val closeJob = async { bridge.close() }
        yield()
        assertEquals(0, useCase.stoppedPositions.size)

        release.complete(Unit)
        assertIs<DomainResult.Failure>(stopJob.await())
        assertIs<DomainResult.Success<Unit>>(closeJob.await())

        assertEquals(listOf(15.seconds, 15.seconds), useCase.stoppedPositions)
        assertEquals(0, useCase.closedSessions.size)
    }

    @Test
    fun closeDoesNotBlockWhileReportCompletedIsAwaitingRemoteConfirmation() = runTest {
        val completedEntered = CompletableDeferred<Unit>()
        val completedRelease = CompletableDeferred<Unit>()
        val useCase = RecordingPlaybackUseCase(
            onCompleted = {
                completedEntered.complete(Unit)
                completedRelease.await()
            },
        )
        val bridge = bridge(useCase, initialPosition = 90.seconds)
        assertIs<DomainResult.Success<Unit>>(bridge.onEvent(PlayerEvent.StateChanged(PlayerState.Ready, PlayerState.Playing)))

        val completedJob = async { bridge.onEvent(PlayerEvent.PlaybackCompleted()) }
        completedEntered.await()

        // Manual exit / episode switch while natural-completion confirmation is in flight must not block.
        assertIs<DomainResult.Success<Unit>>(bridge.close())
        assertEquals(listOf(90.seconds), useCase.stoppedPositions)

        completedRelease.complete(Unit)
        assertIs<DomainResult.Success<Unit>>(completedJob.await())
    }

    @Test
    fun failedCloseDuringInFlightReportCompletedKeepsProgressSuppressedUntilCompletionFinishes() = runTest {
        val completedEntered = CompletableDeferred<Unit>()
        val completedRelease = CompletableDeferred<Unit>()
        val useCase = RecordingPlaybackUseCase(
            stopResult = DomainResult.Failure(me.paxton.yanamix.domain.error.PlaybackError.StorageFailure("busy")),
            onCompleted = {
                completedEntered.complete(Unit)
                completedRelease.await()
            },
        )
        val bridge = bridge(useCase, initialPosition = 90.seconds)
        assertIs<DomainResult.Success<Unit>>(bridge.onEvent(PlayerEvent.StateChanged(PlayerState.Ready, PlayerState.Playing)))

        val completedJob = async { bridge.onEvent(PlayerEvent.PlaybackCompleted()) }
        completedEntered.await()

        // Concurrent close() fails without latching terminalReported; terminalInFlightCount must
        // stay > 0 until completedJob finishes so stray PositionChanged events stay suppressed.
        assertIs<DomainResult.Failure>(bridge.close())
        assertIs<DomainResult.Success<Unit>>(bridge.onEvent(PlayerEvent.PositionChanged(PlayerPosition(10.seconds))))
        assertEquals(0, useCase.progressPositions.size, "Stray progress must remain suppressed while reportCompleted is in flight")

        completedRelease.complete(Unit)
        assertIs<DomainResult.Success<Unit>>(completedJob.await())
    }

    @Test
    fun errorOccurredEventReturnsSuccessWithoutReportingFailure() = runTest {
        val useCase = RecordingPlaybackUseCase()
        val bridge = bridge(useCase)

        val result = bridge.onEvent(
            PlayerEvent.ErrorOccurred(
                me.paxton.yanamix.videoplayer.api.PlayerError.PlaybackFailed("stream dropped"),
            ),
        )

        assertIs<DomainResult.Success<Unit>>(result)
        assertEquals(0, useCase.startedPositions.size)
        assertEquals(0, useCase.progressPositions.size)
        assertEquals(0, useCase.stoppedPositions.size)
        assertEquals(0, useCase.completedPositions.size)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun onEventWithOutcomeRollsBackTerminalReportedOnCancellationAndMarksDuplicateNoOp() = runTest {
        val gate = CompletableDeferred<Unit>()
        val useCase = RecordingPlaybackUseCase(completedGate = gate)
        val bridge = bridge(useCase, initialPosition = 20.seconds)

        assertIs<DomainResult.Success<Unit>>(bridge.onEvent(PlayerEvent.StateChanged(PlayerState.Ready, PlayerState.Playing)))

        val cancelledJob = launch {
            bridge.onEventWithOutcome(PlayerEvent.PlaybackCompleted())
        }
        advanceUntilIdle()
        assertEquals(listOf(20.seconds), useCase.completedPositions)
        cancelledJob.cancel()
        advanceUntilIdle()

        // 取消回滚 terminalReported 后，再次调用仍应执行真实上报且返回 completionReported == true。
        gate.complete(Unit)
        val reported = bridge.onEventWithOutcome(PlayerEvent.PlaybackCompleted())
        assertIs<DomainResult.Success<Unit>>(reported.result)
        assertTrue(reported.completionReported)
        assertEquals(2, useCase.completedPositions.size)

        // 已完成后的重复 PlaybackCompleted 走 no-op，completionReported 必须为 false。
        val duplicate = bridge.onEventWithOutcome(PlayerEvent.PlaybackCompleted())
        assertIs<DomainResult.Success<Unit>>(duplicate.result)
        assertFalse(duplicate.completionReported)
        assertEquals(2, useCase.completedPositions.size)
    }

    @Test
    fun lateReportStartSuccessAndFailureAfterCloseOrStopAreIgnoredSafely() = runTest {
        // Case 1: late reportStart Success after close() must be ignored and must not latch started.
        run {
            val startEntered = CompletableDeferred<Unit>()
            val startRelease = CompletableDeferred<Unit>()
            val useCase = RecordingPlaybackUseCase(
                onStart = {
                    startEntered.complete(Unit)
                    startRelease.await()
                },
            )
            val bridge = bridge(useCase, initialPosition = 5.seconds)
            val startPos = bridge.markPlayingObserved()
            val startJob = async { bridge.reportStartedWithOutcome(startPos) }
            startEntered.await()

            assertIs<DomainResult.Success<Unit>>(bridge.onEvent(PlayerEvent.PositionChanged(PlayerPosition(30.seconds))))
            assertIs<DomainResult.Success<Unit>>(bridge.close(finalPosition = 30.seconds, playbackStarted = true, progressObserved = true))

            startRelease.complete(Unit)
            val lateOutcome = startJob.await()
            assertIs<DomainResult.Success<Unit>>(lateOutcome.result)
            assertTrue(lateOutcome.ignoredAfterTerminal)

            // Post-close progress remains suppressed.
            assertIs<DomainResult.Success<Unit>>(bridge.onEvent(PlayerEvent.PositionChanged(PlayerPosition(45.seconds))))
            assertEquals(listOf(30.seconds), useCase.progressPositions)
            assertEquals(listOf(30.seconds), useCase.stoppedPositions)
        }

        // Case 2: late reportStart Failure after reportStopped() must be ignored safely.
        run {
            val startEntered = CompletableDeferred<Unit>()
            val startRelease = CompletableDeferred<Unit>()
            val useCase = RecordingPlaybackUseCase(
                startResult = DomainResult.Failure(me.paxton.yanamix.domain.error.PlaybackError.NetworkFailure("offline")),
                onStart = {
                    startEntered.complete(Unit)
                    startRelease.await()
                },
            )
            val bridge = bridge(useCase, initialPosition = 5.seconds)
            val startPos = bridge.markPlayingObserved()
            val startJob = async { bridge.reportStartedWithOutcome(startPos) }
            startEntered.await()

            assertIs<DomainResult.Success<Unit>>(bridge.onEvent(PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Stopped)))

            startRelease.complete(Unit)
            val lateOutcome = startJob.await()
            assertIs<DomainResult.Success<Unit>>(lateOutcome.result)
            assertTrue(lateOutcome.ignoredAfterTerminal)
        }
    }

    @Test
    fun closeRecordsLocalProgressBeforeStopOnlyWhenObservedAndNotYetReported() = runTest {
        // Case 1: progressObserved = true, neither started nor progressReported -> records Checkpoint before stop.
        run {
            val useCase = RecordingPlaybackUseCase()
            val bridge = bridge(useCase, initialPosition = 0.seconds)
            assertIs<DomainResult.Success<Unit>>(
                bridge.close(finalPosition = 42.seconds, playbackStarted = true, progressObserved = true),
            )
            assertEquals(listOf(42.seconds), useCase.progressPositions)
            assertEquals(listOf(PlaybackProgressReason.Checkpoint), useCase.progressReasons)
            assertEquals(listOf(42.seconds), useCase.stoppedPositions)
        }

        // Case 2: progressObserved = false (Playing only, no progress event) -> skips reportProgress.
        run {
            val useCase = RecordingPlaybackUseCase()
            val bridge = bridge(useCase, initialPosition = 10.seconds)
            assertIs<DomainResult.Success<Unit>>(
                bridge.close(finalPosition = 10.seconds, playbackStarted = true, progressObserved = false),
            )
            assertTrue(useCase.progressPositions.isEmpty())
            assertEquals(listOf(10.seconds), useCase.stoppedPositions)
        }

        // Case 3: progress already reported -> skips duplicate reportProgress on close.
        run {
            val useCase = RecordingPlaybackUseCase()
            val bridge = bridge(useCase, initialPosition = 0.seconds)
            bridge.markPlayingObserved()
            assertIs<DomainResult.Success<Unit>>(bridge.onEvent(PlayerEvent.PositionChanged(PlayerPosition(42.seconds))))
            assertIs<DomainResult.Success<Unit>>(
                bridge.close(finalPosition = 42.seconds, playbackStarted = true, progressObserved = true),
            )
            assertEquals(listOf(42.seconds), useCase.progressPositions)
            assertEquals(listOf(42.seconds), useCase.stoppedPositions)
        }
    }

    @Test
    fun concurrentReportCompletedConfirmationRunsWhileReportStartIsInFlight() = runTest {
        val startEntered = CompletableDeferred<Unit>()
        val startRelease = CompletableDeferred<Unit>()
        val completedEntered = CompletableDeferred<Unit>()
        val completedRelease = CompletableDeferred<Unit>()
        val useCase = RecordingPlaybackUseCase(
            onStart = {
                startEntered.complete(Unit)
                startRelease.await()
            },
            onCompleted = {
                completedEntered.complete(Unit)
                completedRelease.await()
            },
        )
        val bridge = bridge(useCase, initialPosition = 0.seconds)
        val startPos = bridge.markPlayingObserved()
        val startJob = async { bridge.reportStartedWithOutcome(startPos) }
        startEntered.await()

        assertIs<DomainResult.Success<Unit>>(bridge.onEvent(PlayerEvent.PositionChanged(PlayerPosition(90.seconds))))
        val completedJob = async { bridge.onEventWithOutcome(PlayerEvent.PlaybackCompleted()) }
        completedEntered.await()

        // Late reportStart finishes while reportCompleted confirmation is in flight -> ignored safely.
        startRelease.complete(Unit)
        val lateStart = startJob.await()
        assertTrue(lateStart.ignoredAfterTerminal)

        completedRelease.complete(Unit)
        val completedOutcome = completedJob.await()
        assertIs<DomainResult.Success<Unit>>(completedOutcome.result)
        assertTrue(completedOutcome.completionReported)
        assertEquals(listOf(90.seconds), useCase.completedPositions)
    }

    @Test
    fun closeClearsPreparedSessionWithoutProgressOrStopEvenWithInitialPositionOrProgressObservedFlag() = runTest {
        // Case 1: Ready + initial PositionChanged (non-zero resume position) without Playing -> close() only.
        run {
            val useCase = RecordingPlaybackUseCase()
            val bridge = bridge(useCase, initialPosition = 120.seconds)

            assertIs<DomainResult.Success<Unit>>(bridge.onEvent(PlayerEvent.StateChanged(PlayerState.Loading, PlayerState.Ready)))
            assertIs<DomainResult.Success<Unit>>(bridge.onEvent(PlayerEvent.PositionChanged(PlayerPosition(120.seconds))))
            assertIs<DomainResult.Success<Unit>>(
                bridge.close(finalPosition = 120.seconds, playbackStarted = false, progressObserved = false),
            )

            assertEquals(listOf(session), useCase.closedSessions)
            assertTrue(useCase.progressPositions.isEmpty())
            assertTrue(useCase.stoppedPositions.isEmpty())
        }

        // Case 2: playbackStarted = false and bridge never saw Playing -> even if progressObserved = true,
        //         hasPlaybackActivity must stay false so only playbackUseCase.close(session) is invoked.
        run {
            val useCase = RecordingPlaybackUseCase()
            val bridge = bridge(useCase, initialPosition = 120.seconds)

            assertIs<DomainResult.Success<Unit>>(
                bridge.close(finalPosition = 120.seconds, playbackStarted = false, progressObserved = true),
            )

            assertEquals(listOf(session), useCase.closedSessions)
            assertTrue(useCase.progressPositions.isEmpty())
            assertTrue(useCase.stoppedPositions.isEmpty())
        }
    }

    private fun fakeMedia(): PlayerMedia = PlayerMedia(
        id = "media-1",
        title = "Movie",
        duration = 250.milliseconds,
        sources = listOf(PlayerMediaSource(id = "source-1", uri = "fake://media-1")),
    )

    private class RecordingTrackSelectionRepository : TrackSelectionRepository {
        val writes = mutableListOf<Pair<MediaRef, UserTrackSelection>>()
        private val storage = mutableMapOf<MediaRef, UserTrackSelection>()

        override suspend fun get(ref: MediaRef): DomainResult<UserTrackSelection?> =
            DomainResult.Success(storage[ref])

        override suspend fun set(ref: MediaRef, selection: UserTrackSelection): DomainResult<Unit> {
            writes += ref to selection
            storage[ref] = selection
            return DomainResult.Success(Unit)
        }

        override fun observe(ref: MediaRef): Flow<UserTrackSelection?> = flow { emit(storage[ref]) }
    }

    private class RecordingPlaybackUseCase(
        private val startResult: DomainResult<Unit> = DomainResult.Success(Unit),
        private val stopResult: DomainResult<Unit> = DomainResult.Success(Unit),
        private val stopResultProvider: (() -> DomainResult<Unit>)? = null,
        private val completedResult: DomainResult<Unit> = DomainResult.Success(Unit),
        private val closeResult: DomainResult<Unit> = DomainResult.Success(Unit),
        private val onStart: (suspend () -> Unit)? = null,
        private val onStop: (suspend () -> Unit)? = null,
        private val onCompleted: (suspend () -> Unit)? = null,
        private val completedGate: CompletableDeferred<Unit>? = null,
    ) : PlaybackUseCase {
        val startedPositions = mutableListOf<Duration>()
        val progressPositions = mutableListOf<Duration>()
        val progressReasons = mutableListOf<PlaybackProgressReason>()
        val progressPausedStates = mutableListOf<Boolean>()
        val completedPositions = mutableListOf<Duration>()
        val stoppedPositions = mutableListOf<Duration>()
        val closedSessions = mutableListOf<PlaybackSessionRef>()

        override suspend fun prepare(request: PlaybackPrepareRequest): DomainResult<PreparedPlayback> = error("not needed")

        override suspend fun resolvePlayback(ref: MediaRef): DomainResult<PlayerMedia> = error("not needed")

        override suspend fun reportStarted(session: PlaybackSessionRef, position: Duration): DomainResult<Unit> {
            onStart?.invoke()
            startedPositions += position
            return startResult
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
            onCompleted?.invoke()
            completedPositions += position
            completedGate?.await()
            return completedResult
        }

        override suspend fun reportStopped(session: PlaybackSessionRef, position: Duration): DomainResult<Unit> {
            onStop?.invoke()
            stoppedPositions += position
            return stopResultProvider?.invoke() ?: stopResult
        }

        override suspend fun close(session: PlaybackSessionRef): DomainResult<Unit> {
            closedSessions += session
            return closeResult
        }
    }
}
