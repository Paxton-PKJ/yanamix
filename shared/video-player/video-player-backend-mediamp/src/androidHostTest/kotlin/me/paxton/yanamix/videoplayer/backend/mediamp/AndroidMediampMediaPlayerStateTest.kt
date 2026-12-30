package me.paxton.yanamix.videoplayer.backend.mediamp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.videoplayer.api.PlaybackSpeed
import me.paxton.yanamix.videoplayer.api.PlayerAudioTrack
import me.paxton.yanamix.videoplayer.api.PlayerBufferingState
import me.paxton.yanamix.videoplayer.api.PlayerError
import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerResult
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.api.PlayerSubtitleTrack
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.PlayerVideoTrack
import me.paxton.yanamix.videoplayer.api.SelectedTrackState
import me.paxton.yanamix.videoplayer.api.TrackChangeOrigin
import org.openani.mediamp.MediaStatus
import org.openani.mediamp.PlaybackErrorCode
import org.openani.mediamp.PlaybackException
import org.openani.mediamp.PlayerState as MediampState

/** Pure production gates: no Context/Looper/Surface or Android stub is constructed. */
class AndroidMediampMediaPlayerStateTest {
    @Test
    fun bufferingWinsOverBothPlayingAndPausedIntent() {
        for (playing in listOf(true, false)) {
            assertEquals(
                PlayerState.Buffering,
                androidMediampState(MediampState(MediaStatus.Ready, playing, isBuffering = true)),
            )
        }
    }

    @Test
    fun readyMapsIntentWithoutClaimingFirstFrame() {
        assertEquals(PlayerState.Playing, androidMediampState(MediampState(MediaStatus.Ready, true, false)))
        assertEquals(PlayerState.Paused, androidMediampState(MediampState(MediaStatus.Ready, false, false)))
        val gate = AndroidMediampMediaPlayerEpoch()
        val epoch = gate.begin()
        assertFalse(gate.ready(epoch, setOf("period")))
    }

    @Test
    fun openingIdleEndedAndReleasedKeepTheirLifecycleMeaning() {
        assertEquals(PlayerState.Idle, androidMediampState(MediampState.Initial))
        assertEquals(PlayerState.Loading, androidMediampState(MediampState(MediaStatus.Opening, true, false)))
        assertEquals(PlayerState.Completed, androidMediampState(MediampState(MediaStatus.Ended, false, false)))
        assertEquals(PlayerState.Released, androidMediampState(MediampState(MediaStatus.Released, false, false)))
    }

    @Test
    fun fatalEngineErrorMapsToErrorInsteadOfCompletion() {
        val snapshot = MediampState(
            MediaStatus.Error(PlaybackException(PlaybackErrorCode.INTERNAL, "synthetic failure")),
            playWhenReady = false,
            isBuffering = false,
        )
        assertEquals(PlayerState.Error, androidMediampState(snapshot))
    }

    @Test
    fun trackMergePreservesDatasourceIdsAndSourceMetadataInEveryCategory() {
        val source = PlayerMediaSource(
            id = "source",
            uri = "https://example.invalid/media",
            tracks = PlayerTracks(
                video = listOf(PlayerVideoTrack("v", width = 1920)),
                audio = listOf(PlayerAudioTrack("a", language = "ja")),
                subtitles = listOf(PlayerSubtitleTrack("s", url = "https://example.invalid/new.srt", isExternal = true)),
            ),
        )
        val media = PlayerMedia(
            id = "media",
            sources = listOf(source),
            tracks = PlayerTracks(
                video = listOf(PlayerVideoTrack("v", width = 640), PlayerVideoTrack("v2")),
                audio = listOf(PlayerAudioTrack("a", language = "en"), PlayerAudioTrack("a2")),
                subtitles = listOf(PlayerSubtitleTrack("s"), PlayerSubtitleTrack("s2")),
            ),
        )
        val actual = androidMediampTracks(media, source)
        assertEquals(listOf("v", "v2"), actual.video.map { it.id })
        assertEquals(listOf("a", "a2"), actual.audio.map { it.id })
        assertEquals(listOf("s", "s2"), actual.subtitles.map { it.id })
        assertEquals(source.tracks.video.first(), actual.video.first())
        assertEquals(source.tracks.audio.first(), actual.audio.first())
        assertEquals(source.tracks.subtitles.first(), actual.subtitles.first())
    }

    @Test
    fun sourceWithoutTracksRetainsMediaMetadata() {
        val source = PlayerMediaSource("source", "file:///media.mkv")
        val tracks = PlayerTracks(audio = listOf(PlayerAudioTrack("12", language = "ja")))
        assertEquals(tracks, androidMediampTracks(PlayerMedia("media", listOf(source), tracks = tracks), source))
    }

    @Test
    fun frameBeforeReadyIsHeldUntilItsOwnPeriodIsConfirmed() {
        val gate = AndroidMediampMediaPlayerEpoch()
        val epoch = gate.begin()
        assertFalse(gate.rendered(epoch, "current-period"))
        assertTrue(gate.loading)
        assertTrue(gate.ready(epoch, setOf("current-period")))
        assertFalse(gate.loading)
        assertFalse(gate.rendered(epoch, "current-period"))
    }

    @Test
    fun queuedOldPeriodCannotOpenNewMediasFirstFrameMask() {
        val gate = AndroidMediampMediaPlayerEpoch()
        val first = gate.begin()
        assertFalse(gate.ready(first, setOf("old-period")))
        val second = gate.begin()
        assertNotEquals(first, second)
        // The new listener can receive an old renderer callback. The epoch alone is insufficient.
        assertFalse(gate.rendered(second, "old-period"))
        assertFalse(gate.ready(second, setOf("new-period")))
        assertFalse(gate.rendered(first, "old-period"))
        assertTrue(gate.rendered(second, "new-period"))
        assertFalse(gate.rendered(second, "new-period"))
    }

    @Test
    fun replacementCannotBeMarkedReadyByOldSuspendingLoad() {
        val gate = AndroidMediampMediaPlayerEpoch()
        val first = gate.begin()
        val second = gate.begin()
        assertFalse(gate.ready(first, setOf("old")))
        assertTrue(gate.loading)
        assertEquals(second, gate.current)
        assertFalse(gate.owns(first))
        assertTrue(gate.owns(second))
    }

    @Test
    fun stopInvalidatesPendingReadyAndAllFrameCallbacks() {
        val gate = AndroidMediampMediaPlayerEpoch()
        val active = gate.begin()
        gate.rendered(active, "period")
        gate.invalidate()
        assertNull(gate.current)
        assertFalse(gate.loading)
        assertFalse(gate.ready(active, setOf("period")))
        assertFalse(gate.rendered(active, "period"))
        val next = gate.begin()
        assertFalse(gate.ready(next, setOf("period")))
        assertTrue(gate.rendered(next, "period"))
    }

    @Test
    fun releaseRejectsOldCompletionAndRenderedCallbacksPermanently() {
        val gate = AndroidMediampMediaPlayerEpoch()
        val active = gate.begin()
        gate.release()
        assertTrue(gate.released)
        assertNull(gate.current)
        assertFalse(gate.owns(active))
        assertFalse(gate.ready(active, setOf("period")))
        assertFalse(gate.rendered(active, "period"))
        assertFailsWith<IllegalStateException> { gate.begin() }
    }

    @Test
    fun errorCleanupRemovesListenerClearsTracksAndCancelsObserversAfterPublishingError() = runTest {
        val attachments = AndroidMediampAttachments<String>()
        val removedListeners = mutableListOf<String>()
        val order = mutableListOf<String>()
        val observerJob = launch(start = CoroutineStart.UNDISPATCHED) {
            awaitCancellation()
        }
        attachments.installFrameListener("frame-listener")
        attachments.attachObservers(observerJob)

        val expectedError = PlayerError.MediaLoadFailed("MediaMP failed to open media.", "404")
        val result = attachments.clearForFailure(
            error = expectedError,
            removeListener = {
                removedListeners += it
                order += "removeListener"
            },
            clearTracks = { order += "clearTracks" },
            onErrorReady = { reported ->
                assertEquals(expectedError, reported)
                assertFalse(observerJob.isCancelled)
                order += "onErrorReady"
            },
        )

        assertEquals(PlayerResult.Failure(expectedError), result)
        assertEquals(listOf("frame-listener"), removedListeners)
        assertEquals(listOf("removeListener", "clearTracks", "onErrorReady"), order)
        assertNull(attachments.frameListener)
        assertNull(attachments.observers)
        assertTrue(observerJob.isCancelled)
        observerJob.join()

        // Subsequent detach must not attempt to remove the listener a second time.
        attachments.detach { removedListeners += it }
        assertEquals(listOf("frame-listener"), removedListeners)
    }

    @Test
    fun listenerRemovalFailureStillReportsErrorAndCancelsObservers() = runTest {
        val attachments = AndroidMediampAttachments<String>()
        val observerJob = launch(start = CoroutineStart.UNDISPATCHED) {
            awaitCancellation()
        }
        attachments.installFrameListener("broken-listener")
        attachments.attachObservers(observerJob)

        var publishedError: PlayerError? = null
        val originalError = PlayerError.PlaybackFailed("MediaMP playback failed.", "decoder")
        val result = attachments.clearForFailure(
            error = originalError,
            removeListener = { throw IllegalStateException("listener removal failed") },
            clearTracks = {},
            onErrorReady = { publishedError = it },
        )

        val reported = assertIs<PlayerError.BackendFailure>(result.error)
        assertEquals(reported, publishedError)
        assertTrue(reported.cause?.contains("listener removal failed") == true)
        assertNull(attachments.frameListener)
        assertNull(attachments.observers)
        assertTrue(observerJob.isCancelled)
        observerJob.join()
    }

    @Test
    fun selfCancellationFromObserveDoesNotDeadlockAndCancelsSiblingObservers() = runTest {
        val attachments = AndroidMediampAttachments<String>()
        val dispatcher = AndroidMediampEventDispatcher()
        val epoch = AndroidMediampMediaPlayerEpoch()
        val activeEpoch = epoch.begin()
        dispatcher.beginSession(activeEpoch)
        val upstreamEvents = MutableSharedFlow<String>(extraBufferCapacity = 1)
        val siblingCancelled = CompletableDeferred<Unit>()
        val removedListeners = mutableListOf<String>()
        var tracksCleared = false

        attachments.installFrameListener("frame-listener")
        val observersJob = launch(start = CoroutineStart.UNDISPATCHED) {
            launch(start = CoroutineStart.UNDISPATCHED) {
                upstreamEvents.collect { event ->
                    if (event == "error") {
                        epoch.invalidate()
                        dispatcher.endSession()
                        attachments.clearForFailure(
                            error = PlayerError.PlaybackFailed("MediaMP playback failed.", "io"),
                            removeListener = { removedListeners += it },
                            clearTracks = { tracksCleared = true },
                            onErrorReady = { reported ->
                                dispatcher.emitLifecycle(PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Error))
                                dispatcher.emitLifecycle(PlayerEvent.ErrorOccurred(reported))
                                dispatcher.emitLifecycle(
                                    PlayerEvent.BufferingChanged(
                                        PlayerBufferingState(isBuffering = false, cachedRanges = null, downloadRateBytesPerSec = null),
                                    ),
                                )
                            },
                        )
                    }
                }
            }
            launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    awaitCancellation()
                } finally {
                    siblingCancelled.complete(Unit)
                }
            }
        }
        attachments.attachObservers(observersJob)

        assertTrue(upstreamEvents.tryEmit("error"))
        observersJob.join()
        siblingCancelled.await()

        assertEquals(listOf("frame-listener"), removedListeners)
        assertTrue(tracksCleared)
        assertNull(attachments.frameListener)
        assertNull(attachments.observers)
        val emitted = dispatcher.replaySnapshot()
        assertEquals(3, emitted.size)
        assertIs<PlayerEvent.StateChanged>(emitted[0])
        assertEquals(PlayerState.Error, (emitted[0] as PlayerEvent.StateChanged).to)
        assertIs<PlayerEvent.ErrorOccurred>(emitted[1])
        assertIs<PlayerEvent.BufferingChanged>(emitted[2])
    }

    @Test
    fun highFrequencyPositionAndBufferingCoalesceWithoutDroppingCriticalEventsOrGrowingBacklog() = runTest {
        val dispatcher = AndroidMediampEventDispatcher()
        val sessionEpoch = 1L
        dispatcher.beginSession(sessionEpoch)

        val gate = CompletableDeferred<Unit>()
        val firstReceived = CompletableDeferred<Unit>()
        val collected = mutableListOf<PlayerEvent>()

        val collector = launch(start = CoroutineStart.UNDISPATCHED) {
            dispatcher.events.collect { event ->
                collected += event
                if (collected.size == 1) {
                    firstReceived.complete(Unit)
                    gate.await()
                }
            }
        }

        // First critical event enters the collector and stalls it on gate.await().
        assertTrue(dispatcher.emitForSession(sessionEpoch, PlayerEvent.StateChanged(PlayerState.Loading, PlayerState.Playing)))
        firstReceived.await()

        // Flood 1,000 interleaved PositionChanged + BufferingChanged ticks while collector is stalled.
        for (i in 1..1_000) {
            assertTrue(dispatcher.emitForSession(sessionEpoch, PlayerEvent.PositionChanged(PlayerPosition(i.milliseconds))))
            assertTrue(
                dispatcher.emitForSession(
                    sessionEpoch,
                    PlayerEvent.BufferingChanged(
                        PlayerBufferingState(isBuffering = false, cachedRanges = null, downloadRateBytesPerSec = i.toLong()),
                    ),
                ),
            )
        }

        // Backlog must remain O(1): only 1 coalesced PositionChanged + 1 coalesced BufferingChanged.
        assertEquals(2, dispatcher.maxSubscriberQueueSize())

        // Now emit critical events interleaved with more high-frequency position bursts.
        val seekEvent = PlayerEvent.SeekCompleted(PlayerPosition(2_000.milliseconds))
        assertTrue(dispatcher.emitForSession(sessionEpoch, seekEvent))
        for (i in 2_001..2_500) {
            assertTrue(dispatcher.emitForSession(sessionEpoch, PlayerEvent.PositionChanged(PlayerPosition(i.milliseconds))))
        }
        val pauseEvent = PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Paused)
        assertTrue(dispatcher.emitForSession(sessionEpoch, pauseEvent))
        val resumeEvent = PlayerEvent.StateChanged(PlayerState.Paused, PlayerState.Playing)
        assertTrue(dispatcher.emitForSession(sessionEpoch, resumeEvent))
        for (i in 2_501..3_000) {
            assertTrue(dispatcher.emitForSession(sessionEpoch, PlayerEvent.PositionChanged(PlayerPosition(i.milliseconds))))
        }
        val completedState = PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Completed)
        assertTrue(dispatcher.emitForSession(sessionEpoch, completedState))
        assertTrue(dispatcher.emitForSession(sessionEpoch, PlayerEvent.PlaybackCompleted))

        // Unblock the slow collector and drain all events.
        gate.complete(Unit)
        testScheduler.advanceUntilIdle()
        collector.cancel()

        // Every critical event must be delivered reliably, with coalesced latest snapshots in causal order.
        assertEquals(
            listOf(
                PlayerEvent.StateChanged(PlayerState.Loading, PlayerState.Playing),
                PlayerEvent.PositionChanged(PlayerPosition(1_000.milliseconds)),
                PlayerEvent.BufferingChanged(
                    PlayerBufferingState(isBuffering = false, cachedRanges = null, downloadRateBytesPerSec = 1_000L),
                ),
                seekEvent,
                PlayerEvent.PositionChanged(PlayerPosition(2_500.milliseconds)),
                pauseEvent,
                resumeEvent,
                PlayerEvent.PositionChanged(PlayerPosition(3_000.milliseconds)),
                completedState,
                PlayerEvent.PlaybackCompleted,
            ),
            collected,
        )
    }

    @Test
    fun causalOrderingDeliversFinalPositionStrictlyBeforePausedStoppedAndCompleted() = runTest {
        val dispatcher = AndroidMediampEventDispatcher()
        val sessionEpoch = 1L
        dispatcher.beginSession(sessionEpoch)

        val gate = CompletableDeferred<Unit>()
        val firstReceived = CompletableDeferred<Unit>()
        val collected = mutableListOf<PlayerEvent>()

        val collector = launch(start = CoroutineStart.UNDISPATCHED) {
            dispatcher.events.collect { event ->
                collected += event
                if (collected.size == 1) {
                    firstReceived.complete(Unit)
                    gate.await()
                }
            }
        }

        dispatcher.emitForSession(sessionEpoch, PlayerEvent.StateChanged(PlayerState.Loading, PlayerState.Playing))
        firstReceived.await()

        // Simulate ticks up to pause checkpoint (exit path).
        for (ms in 100L..5_000L step 100L) {
            dispatcher.emitForSession(sessionEpoch, PlayerEvent.PositionChanged(PlayerPosition(ms.milliseconds)))
        }
        // Final position before pause + Paused state.
        dispatcher.emitForSession(sessionEpoch, PlayerEvent.PositionChanged(PlayerPosition(5_432.milliseconds)))
        dispatcher.emitForSession(sessionEpoch, PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Paused))

        // Resume and tick up to stop (episode switch path).
        dispatcher.emitForSession(sessionEpoch, PlayerEvent.StateChanged(PlayerState.Paused, PlayerState.Playing))
        for (ms in 6_000L..9_000L step 500L) {
            dispatcher.emitForSession(sessionEpoch, PlayerEvent.PositionChanged(PlayerPosition(ms.milliseconds)))
        }
        // Final position before stop + endSession + Stopped lifecycle event.
        dispatcher.emitForSession(sessionEpoch, PlayerEvent.PositionChanged(PlayerPosition(9_876.milliseconds)))
        dispatcher.endSession()
        dispatcher.emitLifecycle(PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Stopped))

        gate.complete(Unit)
        testScheduler.advanceUntilIdle()
        collector.cancel()

        val pauseIndex = collected.indexOf(PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Paused))
        val stopIndex = collected.indexOf(PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Stopped))
        assertTrue(pauseIndex > 0)
        assertTrue(stopIndex > pauseIndex)
        assertEquals(
            PlayerEvent.PositionChanged(PlayerPosition(5_432.milliseconds)),
            collected[pauseIndex - 1],
            "Final position before pause must be delivered strictly before Paused",
        )
        assertEquals(
            PlayerEvent.PositionChanged(PlayerPosition(9_876.milliseconds)),
            collected[stopIndex - 1],
            "Final position before stop must be delivered strictly before Stopped",
        )
    }

    @Test
    fun lateEventsFromSupersededSessionNeverPolluteNewSessionOrReplay() = runTest {
        val dispatcher = AndroidMediampEventDispatcher()
        val epoch = AndroidMediampMediaPlayerEpoch()

        val liveCollected = mutableListOf<PlayerEvent>()
        val liveCollector = launch(start = CoroutineStart.UNDISPATCHED) {
            dispatcher.events.collect { liveCollected += it }
        }

        // Session 1 starts and plays.
        val session1 = epoch.begin()
        dispatcher.beginSession(session1)
        assertTrue(dispatcher.emitForSession(session1, PlayerEvent.StateChanged(PlayerState.Idle, PlayerState.Loading)))
        assertTrue(dispatcher.emitForSession(session1, PlayerEvent.StateChanged(PlayerState.Loading, PlayerState.Playing)))
        assertTrue(dispatcher.emitForSession(session1, PlayerEvent.PositionChanged(PlayerPosition(10_000.milliseconds))))

        // Stop Session 1 and verify late Session 1 events are rejected immediately after endSession().
        epoch.invalidate()
        dispatcher.endSession()
        assertFalse(dispatcher.emitForSession(session1, PlayerEvent.PositionChanged(PlayerPosition(11_000.milliseconds))))
        assertFalse(dispatcher.emitForSession(session1, PlayerEvent.PlaybackCompleted))
        dispatcher.emitLifecycle(PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Stopped))
        // Drain Session 1 + Stopped on the caught-up live collector before switching to Session 2.
        testScheduler.advanceUntilIdle()

        // Start Session 2.
        val session2 = epoch.begin()
        dispatcher.beginSession(session2)
        assertTrue(dispatcher.emitForSession(session2, PlayerEvent.StateChanged(PlayerState.Stopped, PlayerState.Loading)))
        assertTrue(dispatcher.emitForSession(session2, PlayerEvent.StateChanged(PlayerState.Loading, PlayerState.Playing)))
        assertTrue(dispatcher.emitForSession(session2, PlayerEvent.PositionChanged(PlayerPosition(0.milliseconds))))

        // Late callbacks from superseded Session 1 must be rejected and never reach live or late collectors.
        assertFalse(dispatcher.emitForSession(session1, PlayerEvent.PositionChanged(PlayerPosition(99_000.milliseconds))))
        assertFalse(dispatcher.emitForSession(session1, PlayerEvent.SeekCompleted(PlayerPosition(50_000.milliseconds))))
        assertFalse(dispatcher.emitForSession(session1, PlayerEvent.PlaybackCompleted))
        assertFalse(
            dispatcher.emitForSession(
                session1,
                PlayerEvent.ErrorOccurred(PlayerError.PlaybackFailed("stale session error")),
            ),
        )

        testScheduler.advanceUntilIdle()
        liveCollector.cancel()

        // Verify live collector saw Session 1 -> Stopped -> Session 2 with zero stale Session 1 events after Stopped.
        val secondLoadingIndex = liveCollected.indexOf(PlayerEvent.StateChanged(PlayerState.Stopped, PlayerState.Loading))
        assertTrue(secondLoadingIndex > 0)
        val afterSwitch = liveCollected.subList(secondLoadingIndex, liveCollected.size)
        assertEquals(
            listOf(
                PlayerEvent.StateChanged(PlayerState.Stopped, PlayerState.Loading),
                PlayerEvent.StateChanged(PlayerState.Loading, PlayerState.Playing),
                PlayerEvent.PositionChanged(PlayerPosition(0.milliseconds)),
            ),
            afterSwitch,
        )

        // A late subscriber joining during Session 2 must only receive Session 2's replay, never Session 1's.
        val lateCollected = mutableListOf<PlayerEvent>()
        val lateCollector = launch(start = CoroutineStart.UNDISPATCHED) {
            dispatcher.events.collect { lateCollected += it }
        }
        testScheduler.advanceUntilIdle()
        lateCollector.cancel()

        assertEquals(
            listOf(
                PlayerEvent.StateChanged(PlayerState.Stopped, PlayerState.Loading),
                PlayerEvent.StateChanged(PlayerState.Loading, PlayerState.Playing),
                PlayerEvent.PositionChanged(PlayerPosition(0.milliseconds)),
            ),
            lateCollected,
        )
    }

    @Test
    fun errorDetachmentAndReleaseNeverBlockOnStalledNetworkCollector() = runTest {
        val attachments = AndroidMediampAttachments<String>()
        val dispatcher = AndroidMediampEventDispatcher()
        val epoch = AndroidMediampMediaPlayerEpoch()
        val activeEpoch = epoch.begin()
        dispatcher.beginSession(activeEpoch)

        val collectorGate = CompletableDeferred<Unit>()
        val firstEventReceived = CompletableDeferred<Unit>()
        val collected = mutableListOf<PlayerEvent>()
        val removedListeners = mutableListOf<String>()
        val siblingCancelled = CompletableDeferred<Unit>()
        var tracksCleared = false

        val slowCollector = launch(start = CoroutineStart.UNDISPATCHED) {
            dispatcher.events.collect { event ->
                collected += event
                if (collected.size == 1) {
                    firstEventReceived.complete(Unit)
                    // Simulate slow Emby HTTP reporting stalling the collector.
                    collectorGate.await()
                }
            }
        }

        // Enter Playing and stall the collector.
        assertTrue(dispatcher.emitForSession(activeEpoch, PlayerEvent.StateChanged(PlayerState.Loading, PlayerState.Playing)))
        firstEventReceived.await()

        // Emit rapid position ticks while stalled.
        for (i in 1..200) {
            assertTrue(dispatcher.emitForSession(activeEpoch, PlayerEvent.PositionChanged(PlayerPosition(i.milliseconds))))
        }

        attachments.installFrameListener("exo-analytics")
        val observersJob = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                // Late tick attempted during cancellation must be rejected after endSession().
                assertFalse(dispatcher.emitForSession(activeEpoch, PlayerEvent.PositionChanged(PlayerPosition(999.milliseconds))))
                siblingCancelled.complete(Unit)
            }
        }
        attachments.attachObservers(observersJob)

        // Error path executes while collector is still stalled: must complete non-blockingly.
        val playbackError = PlayerError.PlaybackFailed("MediaMP playback failed.", "network timeout")
        epoch.invalidate()
        dispatcher.endSession()
        val failure = attachments.clearForFailure(
            error = playbackError,
            removeListener = { removedListeners += it },
            clearTracks = { tracksCleared = true },
            onErrorReady = { reported ->
                dispatcher.emitLifecycle(PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Error))
                dispatcher.emitLifecycle(PlayerEvent.ErrorOccurred(reported))
                dispatcher.emitLifecycle(
                    PlayerEvent.BufferingChanged(
                        PlayerBufferingState(isBuffering = false, cachedRanges = null, downloadRateBytesPerSec = null),
                    ),
                )
            },
        )

        assertEquals(PlayerResult.Failure(playbackError), failure)
        assertEquals(listOf("exo-analytics"), removedListeners)
        assertTrue(tracksCleared)
        assertNull(attachments.frameListener)
        assertNull(attachments.observers)
        observersJob.join()
        siblingCancelled.await()

        // Unblock the stalled collector: verify coalesced position + critical Error events arrive intact.
        collectorGate.complete(Unit)
        testScheduler.advanceUntilIdle()
        slowCollector.cancel()

        assertEquals(
            listOf(
                PlayerEvent.StateChanged(PlayerState.Loading, PlayerState.Playing),
                PlayerEvent.PositionChanged(PlayerPosition(200.milliseconds)),
                PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Error),
                PlayerEvent.ErrorOccurred(playbackError),
                PlayerEvent.BufferingChanged(
                    PlayerBufferingState(isBuffering = false, cachedRanges = null, downloadRateBytesPerSec = null),
                ),
            ),
            collected,
        )
    }

    @Test
    fun pausedExistingSubscriberDoesNotDeliverOldSessionEventsToNewBridgeAfterEpisodeSwitch() = runTest {
        val dispatcher = AndroidMediampEventDispatcher()
        val epoch = AndroidMediampMediaPlayerEpoch()

        val gate = CompletableDeferred<Unit>()
        val firstSession1EventReceived = CompletableDeferred<Unit>()
        val bridge1Events = mutableListOf<PlayerEvent>()
        val bridge2Events = mutableListOf<PlayerEvent>()
        var activeBridge: MutableList<PlayerEvent> = bridge1Events

        val collector = launch(start = CoroutineStart.UNDISPATCHED) {
            dispatcher.events.collect { event ->
                activeBridge += event
                if (activeBridge === bridge1Events && bridge1Events.size == 1) {
                    firstSession1EventReceived.complete(Unit)
                    gate.await()
                }
            }
        }

        val session1 = epoch.begin()
        dispatcher.beginSession(session1)
        assertTrue(dispatcher.emitForSession(session1, PlayerEvent.StateChanged(PlayerState.Loading, PlayerState.Playing)))
        firstSession1EventReceived.await()

        // Backlog old session position, seek, completion, and error events while consumer is paused.
        val oldError = PlayerError.PlaybackFailed("old episode error")
        assertTrue(dispatcher.emitForSession(session1, PlayerEvent.PositionChanged(PlayerPosition(10_000.milliseconds))))
        assertTrue(dispatcher.emitForSession(session1, PlayerEvent.SeekCompleted(PlayerPosition(15_000.milliseconds))))
        assertTrue(dispatcher.emitForSession(session1, PlayerEvent.PositionChanged(PlayerPosition(20_000.milliseconds))))
        assertTrue(dispatcher.emitForSession(session1, PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Completed)))
        assertTrue(dispatcher.emitForSession(session1, PlayerEvent.PlaybackCompleted))

        // End session 1 and emit session 1's terminal error/stopped callbacks before switching.
        epoch.invalidate()
        val endedBeforeError = dispatcher.endSession()
        assertEquals(PlayerPosition(20_000.milliseconds), endedBeforeError?.finalPosition)
        assertEquals(PlayerState.Completed, endedBeforeError?.terminalState)
        assertTrue(endedBeforeError?.playbackCompleted == true)
        assertTrue(dispatcher.emitTerminalForSession(session1, PlayerEvent.StateChanged(PlayerState.Completed, PlayerState.Error)))
        assertTrue(dispatcher.emitTerminalForSession(session1, PlayerEvent.ErrorOccurred(oldError)))

        // Switch and activate episode 2 before resuming the paused consumer.
        activeBridge = bridge2Events
        val session2 = epoch.begin()
        val supersededTerminal = dispatcher.beginSession(session2)
        // Late terminal event from session 1 after session 2 has begun must be rejected.
        assertFalse(dispatcher.emitTerminalForSession(session1, PlayerEvent.StateChanged(PlayerState.Error, PlayerState.Stopped)))

        val ep2Loading = PlayerEvent.StateChanged(PlayerState.Error, PlayerState.Loading)
        val ep2Playing = PlayerEvent.StateChanged(PlayerState.Loading, PlayerState.Playing)
        val ep2Pos0 = PlayerEvent.PositionChanged(PlayerPosition(0.milliseconds))
        assertTrue(dispatcher.emitForSession(session2, ep2Loading))
        assertTrue(dispatcher.emitForSession(session2, ep2Playing))
        assertTrue(dispatcher.emitForSession(session2, ep2Pos0))

        // Resume consumption: new bridge must only receive session 2 events, never backlogged session 1 events.
        gate.complete(Unit)
        testScheduler.advanceUntilIdle()
        collector.cancel()

        assertEquals(listOf(ep2Loading, ep2Playing, ep2Pos0), bridge2Events)

        // Old session's terminal state must still be preserved after superseding switch.
        assertEquals(
            AndroidMediampEventDispatcher.SessionTerminalState(
                sessionEpoch = session1,
                finalPosition = PlayerPosition(20_000.milliseconds),
                terminalState = PlayerState.Error,
                playbackCompleted = true,
                error = oldError,
            ),
            supersededTerminal,
        )
        assertEquals(supersededTerminal, dispatcher.terminalState(session1))
    }

    @Test
    fun pausedExistingSubscriberReceivesOldSessionTerminalStateWhenNotSupersededByNewSession() = runTest {
        val dispatcher = AndroidMediampEventDispatcher()
        val session1 = 1L
        dispatcher.beginSession(session1)

        val gate = CompletableDeferred<Unit>()
        val firstReceived = CompletableDeferred<Unit>()
        val collected = mutableListOf<PlayerEvent>()

        val collector = launch(start = CoroutineStart.UNDISPATCHED) {
            dispatcher.events.collect { event ->
                collected += event
                if (collected.size == 1) {
                    firstReceived.complete(Unit)
                    gate.await()
                }
            }
        }

        assertTrue(dispatcher.emitForSession(session1, PlayerEvent.StateChanged(PlayerState.Loading, PlayerState.Playing)))
        firstReceived.await()

        val finalPos = PlayerEvent.PositionChanged(PlayerPosition(42_000.milliseconds))
        val completedState = PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Completed)
        assertTrue(dispatcher.emitForSession(session1, finalPos))
        assertTrue(dispatcher.emitForSession(session1, completedState))
        assertTrue(dispatcher.emitForSession(session1, PlayerEvent.PlaybackCompleted))
        dispatcher.endSession()
        val stoppedState = PlayerEvent.StateChanged(PlayerState.Completed, PlayerState.Stopped)
        assertTrue(dispatcher.emitTerminalForSession(session1, stoppedState))

        gate.complete(Unit)
        testScheduler.advanceUntilIdle()
        collector.cancel()

        assertEquals(
            listOf(
                PlayerEvent.StateChanged(PlayerState.Loading, PlayerState.Playing),
                finalPos,
                completedState,
                PlayerEvent.PlaybackCompleted,
                stoppedState,
            ),
            collected,
        )
    }

    @Test
    fun sustainedInterleavedPositionAndCriticalEventsStayBoundedInQueueAndReplay() = runTest {
        val dispatcher = AndroidMediampEventDispatcher()
        val sessionEpoch = 1L
        dispatcher.beginSession(sessionEpoch)

        val gate = CompletableDeferred<Unit>()
        val firstReceived = CompletableDeferred<Unit>()
        val collected = mutableListOf<PlayerEvent>()

        val collector = launch(start = CoroutineStart.UNDISPATCHED) {
            dispatcher.events.collect { event ->
                collected += event
                if (collected.size == 1) {
                    firstReceived.complete(Unit)
                    gate.await()
                }
            }
        }

        assertTrue(dispatcher.emitForSession(sessionEpoch, PlayerEvent.StateChanged(PlayerState.Loading, PlayerState.Playing)))
        firstReceived.await()

        val tracks = PlayerTracks(audio = listOf(PlayerAudioTrack("a1", language = "ja")))
        val userSelection = SelectedTrackState(sourceId = "s1", audioTrackId = "a1")

        // Sustained interleaved high-frequency position/buffering + critical events while stalled.
        for (i in 1..200) {
            assertTrue(dispatcher.emitForSession(sessionEpoch, PlayerEvent.PositionChanged(PlayerPosition((i * 100L).milliseconds))))
            assertTrue(
                dispatcher.emitForSession(
                    sessionEpoch,
                    PlayerEvent.BufferingChanged(PlayerBufferingState(isBuffering = true, cachedRanges = null, downloadRateBytesPerSec = i.toLong())),
                ),
            )
            assertTrue(dispatcher.emitForSession(sessionEpoch, PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Buffering)))
            assertTrue(dispatcher.emitForSession(sessionEpoch, PlayerEvent.StateChanged(PlayerState.Buffering, PlayerState.Playing)))
            assertTrue(dispatcher.emitForSession(sessionEpoch, PlayerEvent.SeekCompleted(PlayerPosition((i * 100L + 50L).milliseconds))))
            assertTrue(dispatcher.emitForSession(sessionEpoch, PlayerEvent.SpeedChanged(PlaybackSpeed(1.0f + (i % 4) * 0.25f))))
            if (i == 50) {
                assertTrue(
                    dispatcher.emitForSession(
                        sessionEpoch,
                        PlayerEvent.TracksChanged(tracks, userSelection, TrackChangeOrigin.User),
                    ),
                )
            }
        }

        val finalPosition = PlayerEvent.PositionChanged(PlayerPosition(99_999.milliseconds))
        val completedState = PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Completed)
        val terminalError = PlayerError.PlaybackFailed("terminal io failure")
        assertTrue(dispatcher.emitForSession(sessionEpoch, finalPosition))
        assertTrue(dispatcher.emitForSession(sessionEpoch, completedState))
        assertTrue(dispatcher.emitForSession(sessionEpoch, PlayerEvent.PlaybackCompleted))
        assertTrue(dispatcher.emitForSession(sessionEpoch, PlayerEvent.ErrorOccurred(terminalError)))

        assertTrue(
            dispatcher.maxSubscriberQueueSize() <= AndroidMediampEventDispatcher.DEFAULT_SUBSCRIBER_COMPACTION_WATERMARK,
            "Subscriber queue grew unbounded: ${dispatcher.maxSubscriberQueueSize()}",
        )
        assertTrue(
            dispatcher.replaySnapshot().size <= AndroidMediampEventDispatcher.DEFAULT_REPLAY_COMPACTION_WATERMARK,
            "Replay buffer grew unbounded: ${dispatcher.replaySnapshot().size}",
        )
        assertTrue(dispatcher.replayCompactionCount() > 0, "Expected replay compaction to run under sustained load")
        assertTrue(dispatcher.totalSubscriberCompactionCount() > 0, "Expected subscriber compaction to run under sustained load")

        gate.complete(Unit)
        testScheduler.advanceUntilIdle()
        collector.cancel()

        // Irreplaceable critical & terminal facts must still be delivered in causal order (never DROP_OLDEST).
        assertTrue(collected.contains(PlayerEvent.TracksChanged(tracks, userSelection, TrackChangeOrigin.User)))
        assertTrue(collected.contains(PlayerEvent.SeekCompleted(PlayerPosition(20_050.milliseconds))))
        assertTrue(collected.contains(PlayerEvent.PlaybackCompleted))
        assertTrue(collected.contains(PlayerEvent.ErrorOccurred(terminalError)))
        val completedIndex = collected.indexOf(completedState)
        assertTrue(completedIndex > 0)
        assertEquals(finalPosition, collected[completedIndex - 1])

        // Late subscriber joining after sustained load must observe bounded replay with critical facts intact.
        val lateCollected = mutableListOf<PlayerEvent>()
        val lateCollector = launch(start = CoroutineStart.UNDISPATCHED) {
            dispatcher.events.collect { lateCollected += it }
        }
        testScheduler.advanceUntilIdle()
        lateCollector.cancel()

        assertTrue(lateCollected.size <= AndroidMediampEventDispatcher.DEFAULT_REPLAY_COMPACTION_WATERMARK)
        assertTrue(lateCollected.contains(PlayerEvent.StateChanged(PlayerState.Loading, PlayerState.Playing)))
        assertTrue(lateCollected.contains(PlayerEvent.TracksChanged(tracks, userSelection, TrackChangeOrigin.User)))
        assertTrue(lateCollected.contains(PlayerEvent.PlaybackCompleted))
        assertTrue(lateCollected.contains(PlayerEvent.ErrorOccurred(terminalError)))
    }
}
