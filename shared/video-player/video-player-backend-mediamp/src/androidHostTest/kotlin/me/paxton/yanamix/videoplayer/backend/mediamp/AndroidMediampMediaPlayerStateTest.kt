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
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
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
import me.paxton.yanamix.videoplayer.api.PlayerSessionSnapshot
import me.paxton.yanamix.videoplayer.api.PlayerSessionSnapshotSupport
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
        assertTrue(dispatcher.emitForSession(sessionEpoch, PlayerEvent.PlaybackCompleted()))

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
                PlayerEvent.PlaybackCompleted(),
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
        assertFalse(dispatcher.emitForSession(session1, PlayerEvent.PlaybackCompleted()))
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
        assertFalse(dispatcher.emitForSession(session1, PlayerEvent.PlaybackCompleted()))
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
        assertTrue(dispatcher.emitForSession(session1, PlayerEvent.PlaybackCompleted()))

        // End session 1 and emit session 1's terminal error/stopped callbacks before switching.
        epoch.invalidate()
        val endedBeforeError = dispatcher.endSession()
        assertEquals(20_000.milliseconds, endedBeforeError.latestPosition)
        assertEquals(PlayerEvent.PlaybackCompleted(), endedBeforeError.terminalEvent)
        assertTrue(endedBeforeError.playingObserved)
        assertTrue(dispatcher.emitTerminalForSession(session1, PlayerEvent.StateChanged(PlayerState.Completed, PlayerState.Error)))
        assertTrue(dispatcher.emitTerminalForSession(session1, PlayerEvent.ErrorOccurred(oldError)))

        // Before episode 2 starts, currentSessionSnapshot() exposes episode 1's full terminal snapshot for handover.
        assertEquals(
            PlayerSessionSnapshot(
                sessionEpoch = session1,
                playingObserved = true,
                latestPosition = 20_000.milliseconds,
                latestUserTrackSelection = null,
                terminalEvent = PlayerEvent.ErrorOccurred(oldError),
            ),
            dispatcher.currentSessionSnapshot(),
        )

        // Switch and activate episode 2 before resuming the paused consumer.
        activeBridge = bridge2Events
        val session2 = epoch.begin()
        dispatcher.beginSession(session2)
        // As soon as episode 2 begins, currentSessionSnapshot() MUST be episode 2's fresh snapshot (never episode 1's).
        assertEquals(PlayerSessionSnapshot(sessionEpoch = session2), dispatcher.currentSessionSnapshot())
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
        assertEquals(
            PlayerSessionSnapshot(
                sessionEpoch = session2,
                playingObserved = true,
                latestPosition = 0.milliseconds,
                latestUserTrackSelection = null,
                terminalEvent = null,
            ),
            dispatcher.currentSessionSnapshot(),
        )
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
        assertTrue(dispatcher.emitForSession(session1, PlayerEvent.PlaybackCompleted()))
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
                PlayerEvent.PlaybackCompleted(),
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

        // Sustained interleaved high-frequency telemetry (position, buffering, Playing<->Buffering
        // jitter, speed) + critical events while stalled.
        val seekCheckpoint = PlayerEvent.SeekCompleted(PlayerPosition(5_050.milliseconds))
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
            assertTrue(dispatcher.emitForSession(sessionEpoch, PlayerEvent.SpeedChanged(PlaybackSpeed(1.0f + (i % 4) * 0.25f))))
            if (i == 50) {
                assertTrue(dispatcher.emitForSession(sessionEpoch, seekCheckpoint))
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
        assertTrue(dispatcher.emitForSession(sessionEpoch, PlayerEvent.PlaybackCompleted()))
        assertTrue(dispatcher.emitForSession(sessionEpoch, PlayerEvent.ErrorOccurred(terminalError)))

        assertTrue(
            dispatcher.maxSubscriberQueueSize() <= AndroidMediampEventDispatcher.DEFAULT_SUBSCRIBER_COMPACTION_WATERMARK,
            "Subscriber queue grew unbounded: ${dispatcher.maxSubscriberQueueSize()}",
        )
        assertTrue(
            dispatcher.replaySnapshot().size <= AndroidMediampEventDispatcher.MAX_REPLAY_SLOTS,
            "Replay buffer grew unbounded: ${dispatcher.replaySnapshot().size}",
        )
        assertTrue(dispatcher.totalSubscriberCompactionCount() > 0, "Expected subscriber compaction to run under sustained load")

        gate.complete(Unit)
        testScheduler.advanceUntilIdle()
        collector.cancel()

        // Irreplaceable critical & terminal facts must still be delivered in causal order (never DROP_OLDEST).
        assertTrue(collected.contains(PlayerEvent.TracksChanged(tracks, userSelection, TrackChangeOrigin.User)))
        assertTrue(collected.contains(seekCheckpoint))
        assertTrue(collected.contains(PlayerEvent.PlaybackCompleted()))
        assertTrue(collected.contains(PlayerEvent.ErrorOccurred(terminalError)))
        val completedIndex = collected.indexOf(completedState)
        assertTrue(completedIndex > 0)
        assertEquals(finalPosition, collected[completedIndex - 1])

        // Late subscriber joining after sustained load must observe bounded O(1) state replay with critical facts intact.
        val lateCollected = mutableListOf<PlayerEvent>()
        val lateCollector = launch(start = CoroutineStart.UNDISPATCHED) {
            dispatcher.events.collect { lateCollected += it }
        }
        testScheduler.advanceUntilIdle()
        lateCollector.cancel()

        assertTrue(lateCollected.size <= AndroidMediampEventDispatcher.MAX_REPLAY_SLOTS)
        assertTrue(lateCollected.contains(PlayerEvent.StateChanged(PlayerState.Loading, PlayerState.Playing)))
        assertTrue(lateCollected.contains(PlayerEvent.TracksChanged(tracks, userSelection, TrackChangeOrigin.User)))
        assertTrue(lateCollected.contains(PlayerEvent.PlaybackCompleted()))
        assertTrue(lateCollected.contains(PlayerEvent.ErrorOccurred(terminalError)))
    }

    @Test
    fun pausedExistingSubscriberPreservesAllDistinctSeekPauseAndResumeCheckpointsInCausalOrderAcrossCompaction() = runTest {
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

        val expectedCheckpoints = mutableListOf<PlayerEvent>()
        val expectedPausePositions = mutableListOf<PlayerPosition>()
        for (round in 1..20) {
            val baseMs = round * 10_000L
            // Position ticks before seek
            assertTrue(dispatcher.emitForSession(sessionEpoch, PlayerEvent.PositionChanged(PlayerPosition((baseMs + 100L).milliseconds))))
            assertTrue(
                dispatcher.emitForSession(
                    sessionEpoch,
                    PlayerEvent.BufferingChanged(PlayerBufferingState(isBuffering = false, cachedRanges = null, downloadRateBytesPerSec = round.toLong())),
                ),
            )
            val seek = PlayerEvent.SeekCompleted(PlayerPosition((baseMs + 500L).milliseconds))
            assertTrue(dispatcher.emitForSession(sessionEpoch, seek))
            expectedCheckpoints += seek

            // Position ticks before pause
            assertTrue(dispatcher.emitForSession(sessionEpoch, PlayerEvent.PositionChanged(PlayerPosition((baseMs + 1_000L).milliseconds))))
            val pausePos = PlayerPosition((baseMs + 1_500L).milliseconds)
            assertTrue(dispatcher.emitForSession(sessionEpoch, PlayerEvent.PositionChanged(pausePos)))
            val pauseState = PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Paused)
            assertTrue(dispatcher.emitForSession(sessionEpoch, pauseState))
            val pauseCheckpoint = PlayerEvent.PauseCheckpoint(pausePos)
            assertTrue(dispatcher.emitForSession(sessionEpoch, pauseCheckpoint))
            expectedCheckpoints += pauseState
            expectedCheckpoints += pauseCheckpoint
            expectedPausePositions += pausePos

            // Resume playback + trailing position updates
            val resumeState = PlayerEvent.StateChanged(PlayerState.Paused, PlayerState.Playing)
            assertTrue(dispatcher.emitForSession(sessionEpoch, resumeState))
            expectedCheckpoints += resumeState
            assertTrue(dispatcher.emitForSession(sessionEpoch, PlayerEvent.PositionChanged(PlayerPosition((baseMs + 2_000L).milliseconds))))
            assertTrue(dispatcher.emitForSession(sessionEpoch, PlayerEvent.PositionChanged(PlayerPosition((baseMs + 2_500L).milliseconds))))
        }

        assertTrue(dispatcher.totalSubscriberCompactionCount() > 0, "Expected subscriber compaction to trigger")

        // New subscriber state replay is strictly O(1) bounded and separate from existing subscriber reliable delivery.
        assertTrue(
            dispatcher.replaySnapshot().size <= AndroidMediampEventDispatcher.MAX_REPLAY_SLOTS,
            "New-subscriber state replay grew unbounded: ${dispatcher.replaySnapshot().size}",
        )

        gate.complete(Unit)
        testScheduler.advanceUntilIdle()
        collector.cancel()

        // Existing subscriber must receive ALL irreplaceable checkpoints in exact causal order.
        val actualCheckpoints = collected.filter {
            it is PlayerEvent.SeekCompleted ||
                it is PlayerEvent.PauseCheckpoint ||
                it == PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Paused) ||
                it == PlayerEvent.StateChanged(PlayerState.Paused, PlayerState.Playing)
        }
        assertEquals(expectedCheckpoints, actualCheckpoints)

        // Every Paused transition must remain immediately preceded by its causal PositionChanged.
        val actualPausePrecedingPositions = collected.indices
            .filter { collected[it] == PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Paused) }
            .map { idx -> (collected[idx - 1] as PlayerEvent.PositionChanged).position }
        assertEquals(expectedPausePositions, actualPausePrecedingPositions)
    }

    @Test
    fun productionPauseWithInterleavedBufferingPreservesExactConsumedPositionsAcrossCompaction() = runTest {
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

        val expectedPausePositions = mutableListOf<PlayerPosition>()
        // Exact production sequence from AndroidMediampMediaPlayer.pause() (no synthetic PauseCheckpoint):
        // Position(10s) -> BufferingChanged -> Position(10.5s) -> StateChanged(Playing -> Paused) -> StateChanged(Paused -> Playing)
        for (round in 1..20) {
            val baseMs = round * 10_000L
            val prePosition = PlayerPosition(baseMs.milliseconds)
            val pausePosition = PlayerPosition((baseMs + 500L).milliseconds)
            assertTrue(dispatcher.emitForSession(sessionEpoch, PlayerEvent.PositionChanged(prePosition)))
            assertTrue(
                dispatcher.emitForSession(
                    sessionEpoch,
                    PlayerEvent.BufferingChanged(
                        PlayerBufferingState(isBuffering = false, cachedRanges = null, downloadRateBytesPerSec = round.toLong()),
                    ),
                ),
            )
            assertTrue(dispatcher.emitForSession(sessionEpoch, PlayerEvent.PositionChanged(pausePosition)))
            assertTrue(dispatcher.emitForSession(sessionEpoch, PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Paused)))
            assertTrue(dispatcher.emitForSession(sessionEpoch, PlayerEvent.StateChanged(PlayerState.Paused, PlayerState.Playing)))
            expectedPausePositions += pausePosition
        }
        // One more position tick to cross the default 64 compaction watermark and supersede earlier unpinned positions.
        assertTrue(dispatcher.emitForSession(sessionEpoch, PlayerEvent.PositionChanged(PlayerPosition(999_000.milliseconds))))
        assertTrue(dispatcher.totalSubscriberCompactionCount() > 0, "Expected compaction to trigger")

        gate.complete(Unit)
        testScheduler.advanceUntilIdle()
        collector.cancel()

        // Track actual consumed position at every Paused transition just like PlayerPlaybackEventBridge.
        var currentPosition: PlayerPosition? = null
        val consumedPausePositions = mutableListOf<PlayerPosition?>()
        for (event in collected) {
            when (event) {
                is PlayerEvent.PositionChanged -> currentPosition = event.position
                is PlayerEvent.SeekCompleted -> currentPosition = event.position
                is PlayerEvent.PauseCheckpoint -> currentPosition = event.position
                is PlayerEvent.StateChanged -> if (event.to == PlayerState.Paused) {
                    consumedPausePositions += currentPosition
                }
                else -> Unit
            }
        }
        assertEquals<List<PlayerPosition?>>(expectedPausePositions, consumedPausePositions)
    }

    @Test
    fun bufferingBetweenFinalPositionAndPauseStopCompleteStillPreservesExactConsumedPositions() = runTest {
        // Case A: BufferingChanged arrives AFTER final PositionChanged and BEFORE Paused / Completed
        val dispatcherA = AndroidMediampEventDispatcher()
        dispatcherA.beginSession(1L)
        val gateA = CompletableDeferred<Unit>()
        val firstA = CompletableDeferred<Unit>()
        val collectedA = mutableListOf<PlayerEvent>()
        val collectorA = launch(start = CoroutineStart.UNDISPATCHED) {
            dispatcherA.events.collect { event ->
                collectedA += event
                if (collectedA.size == 1) {
                    firstA.complete(Unit)
                    gateA.await()
                }
            }
        }
        assertTrue(dispatcherA.emitForSession(1L, PlayerEvent.StateChanged(PlayerState.Loading, PlayerState.Playing)))
        firstA.await()

        val expectedPausesA = mutableListOf<PlayerPosition>()
        for (round in 1..18) {
            val pausePos = PlayerPosition((round * 5_000L + 250L).milliseconds)
            assertTrue(dispatcherA.emitForSession(1L, PlayerEvent.PositionChanged(pausePos)))
            assertTrue(
                dispatcherA.emitForSession(
                    1L,
                    PlayerEvent.BufferingChanged(PlayerBufferingState(isBuffering = true, cachedRanges = null, downloadRateBytesPerSec = round.toLong())),
                ),
            )
            assertTrue(dispatcherA.emitForSession(1L, PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Paused)))
            assertTrue(dispatcherA.emitForSession(1L, PlayerEvent.StateChanged(PlayerState.Paused, PlayerState.Playing)))
            expectedPausesA += pausePos
        }
        val finalCompletedPos = PlayerPosition(120_000.milliseconds)
        assertTrue(dispatcherA.emitForSession(1L, PlayerEvent.PositionChanged(finalCompletedPos)))
        assertTrue(
            dispatcherA.emitForSession(
                1L,
                PlayerEvent.BufferingChanged(PlayerBufferingState(isBuffering = false, cachedRanges = null, downloadRateBytesPerSec = null)),
            ),
        )
        assertTrue(dispatcherA.emitForSession(1L, PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Completed)))
        assertTrue(dispatcherA.emitForSession(1L, PlayerEvent.PlaybackCompleted()))
        assertTrue(dispatcherA.totalSubscriberCompactionCount() > 0)

        gateA.complete(Unit)
        testScheduler.advanceUntilIdle()
        collectorA.cancel()

        var posA: PlayerPosition? = null
        val consumedPausesA = mutableListOf<PlayerPosition?>()
        var consumedCompletedPos: PlayerPosition? = null
        for (event in collectedA) {
            when (event) {
                is PlayerEvent.PositionChanged -> posA = event.position
                is PlayerEvent.StateChanged -> if (event.to == PlayerState.Paused) consumedPausesA += posA
                is PlayerEvent.PlaybackCompleted -> consumedCompletedPos = posA
                else -> Unit
            }
        }
        assertEquals<List<PlayerPosition?>>(expectedPausesA, consumedPausesA)
        assertEquals(finalCompletedPos, consumedCompletedPos)

        // Case B: BufferingChanged arrives AFTER final PositionChanged and BEFORE Stopped
        val dispatcherB = AndroidMediampEventDispatcher()
        dispatcherB.beginSession(1L)
        val gateB = CompletableDeferred<Unit>()
        val firstB = CompletableDeferred<Unit>()
        val collectedB = mutableListOf<PlayerEvent>()
        val collectorB = launch(start = CoroutineStart.UNDISPATCHED) {
            dispatcherB.events.collect { event ->
                collectedB += event
                if (collectedB.size == 1) {
                    firstB.complete(Unit)
                    gateB.await()
                }
            }
        }
        assertTrue(dispatcherB.emitForSession(1L, PlayerEvent.StateChanged(PlayerState.Loading, PlayerState.Playing)))
        firstB.await()

        for (round in 1..20) {
            assertTrue(dispatcherB.emitForSession(1L, PlayerEvent.PositionChanged(PlayerPosition((round * 1_000L).milliseconds))))
            assertTrue(dispatcherB.emitForSession(1L, PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Paused)))
            assertTrue(dispatcherB.emitForSession(1L, PlayerEvent.StateChanged(PlayerState.Paused, PlayerState.Playing)))
        }
        val finalStoppedPos = PlayerPosition(77_777.milliseconds)
        assertTrue(dispatcherB.emitForSession(1L, PlayerEvent.PositionChanged(finalStoppedPos)))
        assertTrue(
            dispatcherB.emitForSession(
                1L,
                PlayerEvent.BufferingChanged(PlayerBufferingState(isBuffering = false, cachedRanges = null, downloadRateBytesPerSec = null)),
            ),
        )
        dispatcherB.endSession()
        assertTrue(dispatcherB.emitTerminalForSession(1L, PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Stopped)))

        gateB.complete(Unit)
        testScheduler.advanceUntilIdle()
        collectorB.cancel()

        var posB: PlayerPosition? = null
        var consumedStoppedPos: PlayerPosition? = null
        for (event in collectedB) {
            when (event) {
                is PlayerEvent.PositionChanged -> posB = event.position
                is PlayerEvent.StateChanged -> if (event.to == PlayerState.Stopped) consumedStoppedPos = posB
                else -> Unit
            }
        }
        assertEquals(finalStoppedPos, consumedStoppedPos)
    }

    @Test
    fun purePositionAndBufferingInterleavingStaysAtTwoSlotsWithZeroCompactions() = runTest {
        val dispatcher = AndroidMediampEventDispatcher()
        dispatcher.beginSession(1L)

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

        assertTrue(dispatcher.emitForSession(1L, PlayerEvent.StateChanged(PlayerState.Loading, PlayerState.Playing)))
        firstReceived.await()

        for (i in 1..500) {
            assertTrue(dispatcher.emitForSession(1L, PlayerEvent.PositionChanged(PlayerPosition((i * 100L).milliseconds))))
            assertTrue(
                dispatcher.emitForSession(
                    1L,
                    PlayerEvent.BufferingChanged(PlayerBufferingState(isBuffering = i % 2 == 0, cachedRanges = null, downloadRateBytesPerSec = i.toLong())),
                ),
            )
        }

        assertEquals(2, dispatcher.maxSubscriberQueueSize(), "Pure Position/Buffering stream must coalesce to 2 trailing slots")
        assertEquals(0, dispatcher.totalSubscriberCompactionCount(), "Pure Position/Buffering coalescing must not trigger compaction")

        gate.complete(Unit)
        testScheduler.advanceUntilIdle()
        collector.cancel()

        assertEquals(
            listOf(
                PlayerEvent.StateChanged(PlayerState.Loading, PlayerState.Playing),
                PlayerEvent.PositionChanged(PlayerPosition(50_000.milliseconds)),
                PlayerEvent.BufferingChanged(PlayerBufferingState(isBuffering = true, cachedRanges = null, downloadRateBytesPerSec = 500L)),
            ),
            collected,
        )
    }

    @Test
    fun distinctActionFailedFloodDoesNotRescanOnEveryAppendAndKeepsReplayBounded() = runTest {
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

        val expectedFailures = (1..200).map { i ->
            PlayerEvent.ActionFailed(PlayerError.BackendFailure("action-failed-$i", "detail-$i"))
        }
        for (failure in expectedFailures) {
            assertTrue(dispatcher.emitForSession(sessionEpoch, failure))
        }

        // Replay for new subscribers must stay strictly O(1) bounded even under distinct ActionFailed flood.
        assertTrue(
            dispatcher.replaySnapshot().size <= AndroidMediampEventDispatcher.MAX_REPLAY_SLOTS,
            "Replay buffer grew unbounded under distinct ActionFailed flood: ${dispatcher.replaySnapshot().size}",
        )
        // Subscriber compaction must NOT rescan on every append (geometric backoff -> O(log N) scans).
        assertTrue(
            dispatcher.totalSubscriberCompactionCount() <= 10,
            "Subscriber queue rescanned on every append: compactions=${dispatcher.totalSubscriberCompactionCount()}",
        )
        // Explicit overload telemetry must be raised while stalled irreplaceable backlog exceeds watermark.
        assertTrue(dispatcher.hasOverloadedSubscriber(), "Expected overload flag to be raised")
        assertTrue(dispatcher.totalSubscriberOverloadCount() > 0, "Expected overload count > 0")

        gate.complete(Unit)
        testScheduler.advanceUntilIdle()
        collector.cancel()

        // Existing subscriber must still receive every ActionFailed in exact causal order (zero drops).
        assertEquals(expectedFailures, collected.filterIsInstance<PlayerEvent.ActionFailed>())
        assertFalse(dispatcher.hasOverloadedSubscriber(), "Expected overload flag to clear after drain/unsubscribe")
    }

    @Test
    fun androidMediampMediaPlayerImplementsUnifiedPlayerSessionSnapshotSupport() {
        assertTrue(
            PlayerSessionSnapshotSupport::class.java.isAssignableFrom(AndroidMediampMediaPlayer::class.java),
            "AndroidMediampMediaPlayer must implement PR #22's PlayerSessionSnapshotSupport",
        )
        val method = AndroidMediampMediaPlayer::class.java.getMethod("currentSessionSnapshot")
        assertEquals(PlayerSessionSnapshot::class.java, method.returnType)
    }

    @Test
    fun currentSessionSnapshotCoversNormalPlaybackCompletionFailureStopReleaseAndEpisodeBIsolation() = runTest {
        val dispatcher = AndroidMediampEventDispatcher()
        val epoch = AndroidMediampMediaPlayerEpoch()
        val tracks = PlayerTracks(audio = listOf(PlayerAudioTrack("a1", language = "ja")))
        val userTrackEvent = PlayerEvent.TracksChanged(
            tracks = tracks,
            selected = SelectedTrackState(sourceId = "s1", audioTrackId = "a1"),
            origin = TrackChangeOrigin.User,
        )
        val systemTrackEvent = PlayerEvent.TracksChanged(
            tracks = tracks,
            selected = SelectedTrackState(sourceId = "s1", audioTrackId = "a1"),
            origin = TrackChangeOrigin.System,
        )

        // Initial pre-load state
        assertEquals(PlayerSessionSnapshot(sessionEpoch = 0L), dispatcher.currentSessionSnapshot())

        // 1. Normal playback with stalled collector (unconsumed user track selection + latest position)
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

        val sessionA = epoch.begin()
        dispatcher.beginSession(sessionA)
        assertEquals(PlayerSessionSnapshot(sessionEpoch = sessionA), dispatcher.currentSessionSnapshot())

        assertTrue(dispatcher.emitForSession(sessionA, PlayerEvent.StateChanged(PlayerState.Idle, PlayerState.Loading)))
        firstReceived.await()
        assertTrue(dispatcher.emitForSession(sessionA, PlayerEvent.StateChanged(PlayerState.Loading, PlayerState.Playing)))
        assertTrue(dispatcher.emitForSession(sessionA, systemTrackEvent))
        assertTrue(dispatcher.emitForSession(sessionA, PlayerEvent.PositionChanged(PlayerPosition(12_345.milliseconds))))
        assertTrue(dispatcher.emitForSession(sessionA, userTrackEvent))
        assertTrue(dispatcher.emitForSession(sessionA, PlayerEvent.PositionChanged(PlayerPosition(34_567.milliseconds))))

        // Snapshot before stop(): reflects session A's epoch, playingObserved, latestPosition, unconsumed user track, no terminal.
        assertEquals(
            PlayerSessionSnapshot(
                sessionEpoch = sessionA,
                playingObserved = true,
                latestPosition = 34_567.milliseconds,
                latestUserTrackSelection = userTrackEvent,
                terminalEvent = null,
            ),
            dispatcher.currentSessionSnapshot(),
        )

        // 2. Completion path
        assertTrue(dispatcher.emitForSession(sessionA, PlayerEvent.PositionChanged(PlayerPosition(90_000.milliseconds))))
        assertTrue(dispatcher.emitForSession(sessionA, PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Completed)))
        assertTrue(dispatcher.emitForSession(sessionA, PlayerEvent.PlaybackCompleted()))
        assertEquals(
            PlayerSessionSnapshot(
                sessionEpoch = sessionA,
                playingObserved = true,
                latestPosition = 90_000.milliseconds,
                latestUserTrackSelection = userTrackEvent,
                terminalEvent = PlayerEvent.PlaybackCompleted(),
            ),
            dispatcher.currentSessionSnapshot(),
        )

        // 3. Stop path (before and after stop)
        val stoppedEvent = PlayerEvent.StateChanged(PlayerState.Completed, PlayerState.Stopped)
        epoch.invalidate()
        dispatcher.endSession()
        assertTrue(dispatcher.emitTerminalForSession(sessionA, stoppedEvent))
        assertEquals(
            PlayerSessionSnapshot(
                sessionEpoch = sessionA,
                playingObserved = true,
                latestPosition = 90_000.milliseconds,
                latestUserTrackSelection = userTrackEvent,
                terminalEvent = stoppedEvent,
            ),
            dispatcher.currentSessionSnapshot(),
        )

        // 4. Episode B just started: MUST NOT read Episode A's snapshot, and late A events cannot mutate B's snapshot.
        val sessionB = epoch.begin()
        dispatcher.beginSession(sessionB)
        assertEquals(
            PlayerSessionSnapshot(
                sessionEpoch = sessionB,
                playingObserved = false,
                latestPosition = null,
                latestUserTrackSelection = null,
                terminalEvent = null,
            ),
            dispatcher.currentSessionSnapshot(),
        )
        assertFalse(dispatcher.emitForSession(sessionA, PlayerEvent.PositionChanged(PlayerPosition(99_999.milliseconds))))
        assertFalse(dispatcher.emitTerminalForSession(sessionA, PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Stopped)))
        assertEquals(PlayerSessionSnapshot(sessionEpoch = sessionB), dispatcher.currentSessionSnapshot())

        // 5. Failure path on session B
        assertTrue(dispatcher.emitForSession(sessionB, PlayerEvent.StateChanged(PlayerState.Stopped, PlayerState.Loading)))
        assertTrue(dispatcher.emitForSession(sessionB, PlayerEvent.StateChanged(PlayerState.Loading, PlayerState.Playing)))
        assertTrue(dispatcher.emitForSession(sessionB, PlayerEvent.PositionChanged(PlayerPosition(8_000.milliseconds))))
        val failureError = PlayerError.PlaybackFailed("decode failure")
        epoch.invalidate()
        dispatcher.endSession()
        assertTrue(dispatcher.emitTerminalForSession(sessionB, PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Error)))
        assertTrue(dispatcher.emitTerminalForSession(sessionB, PlayerEvent.ErrorOccurred(failureError)))
        assertEquals(
            PlayerSessionSnapshot(
                sessionEpoch = sessionB,
                playingObserved = true,
                latestPosition = 8_000.milliseconds,
                latestUserTrackSelection = null,
                terminalEvent = PlayerEvent.ErrorOccurred(failureError),
            ),
            dispatcher.currentSessionSnapshot(),
        )

        // 6. Release path (before and after release) on session C
        val sessionC = epoch.begin()
        dispatcher.beginSession(sessionC)
        assertTrue(dispatcher.emitForSession(sessionC, PlayerEvent.StateChanged(PlayerState.Error, PlayerState.Loading)))
        assertTrue(dispatcher.emitForSession(sessionC, PlayerEvent.StateChanged(PlayerState.Loading, PlayerState.Playing)))
        assertTrue(dispatcher.emitForSession(sessionC, userTrackEvent))
        assertTrue(dispatcher.emitForSession(sessionC, PlayerEvent.PositionChanged(PlayerPosition(21_000.milliseconds))))
        // Before release()
        assertEquals(
            PlayerSessionSnapshot(
                sessionEpoch = sessionC,
                playingObserved = true,
                latestPosition = 21_000.milliseconds,
                latestUserTrackSelection = userTrackEvent,
                terminalEvent = null,
            ),
            dispatcher.currentSessionSnapshot(),
        )
        // Release: emitFinalPosition -> endSession -> emitLifecycle(Released)
        assertTrue(dispatcher.emitForSession(sessionC, PlayerEvent.PositionChanged(PlayerPosition(21_500.milliseconds))))
        epoch.release()
        dispatcher.endSession()
        val releasedEvent = PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Released)
        dispatcher.emitLifecycle(releasedEvent)
        // After release()
        assertEquals(
            PlayerSessionSnapshot(
                sessionEpoch = sessionC,
                playingObserved = true,
                latestPosition = 21_500.milliseconds,
                latestUserTrackSelection = userTrackEvent,
                terminalEvent = releasedEvent,
            ),
            dispatcher.currentSessionSnapshot(),
        )

        gate.complete(Unit)
        testScheduler.advanceUntilIdle()
        collector.cancel()
    }

    @Test
    fun continuousProductionSeekAndPauseOverloadSignalsAndReclaimsOnRecoverySwitchAndExit() = runTest {
        val overloadSignals = mutableListOf<SubscriberOverloadSignal>()
        val dispatcher = AndroidMediampEventDispatcher(onOverload = { overloadSignals += it })
        val epoch = AndroidMediampMediaPlayerEpoch()
        val session1 = epoch.begin()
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

        // Phase 1 (Stall): 40 production-reachable rounds of seek + pause + resume with interleaved telemetry.
        val expectedSeeks = mutableListOf<PlayerPosition>()
        val expectedPauses = mutableListOf<PlayerPosition>()
        for (round in 1..40) {
            val baseMs = round * 10_000L
            val seekPos = PlayerPosition((baseMs + 500L).milliseconds)
            val pausePos = PlayerPosition((baseMs + 1_500L).milliseconds)
            assertTrue(dispatcher.emitForSession(session1, PlayerEvent.PositionChanged(PlayerPosition(baseMs.milliseconds))))
            assertTrue(
                dispatcher.emitForSession(
                    session1,
                    PlayerEvent.BufferingChanged(PlayerBufferingState(isBuffering = true, cachedRanges = null, downloadRateBytesPerSec = round.toLong())),
                ),
            )
            assertTrue(dispatcher.emitForSession(session1, PlayerEvent.SeekCompleted(seekPos)))
            assertTrue(dispatcher.emitForSession(session1, PlayerEvent.PositionChanged(pausePos)))
            assertTrue(dispatcher.emitForSession(session1, PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Paused)))
            assertTrue(dispatcher.emitForSession(session1, PlayerEvent.StateChanged(PlayerState.Paused, PlayerState.Playing)))
            expectedSeeks += seekPos
            expectedPauses += pausePos
        }

        // Overload callback must fire outside lock with accurate session/backlog diagnostics, while replay stays O(1)
        // and compaction stays logarithmic (no O(N^2) rescanning).
        assertTrue(overloadSignals.isNotEmpty(), "Expected executable onOverload signal during sustained seek/pause stall")
        assertTrue(overloadSignals.all { it.sessionEpoch == session1 && it.pendingSize >= AndroidMediampEventDispatcher.DEFAULT_SUBSCRIBER_COMPACTION_WATERMARK })
        assertTrue(dispatcher.hasOverloadedSubscriber())
        assertTrue(dispatcher.replaySnapshot().size <= AndroidMediampEventDispatcher.MAX_REPLAY_SLOTS)
        assertTrue(dispatcher.totalSubscriberCompactionCount() <= 8)

        // Phase 2 (Recovery): unblocking consumer drains every seek & pause with exact positions and clears overload.
        gate.complete(Unit)
        testScheduler.advanceUntilIdle()

        var currentPos: PlayerPosition? = null
        val consumedSeeks = mutableListOf<PlayerPosition>()
        val consumedPauses = mutableListOf<PlayerPosition?>()
        for (event in collected) {
            when (event) {
                is PlayerEvent.PositionChanged -> currentPos = event.position
                is PlayerEvent.SeekCompleted -> {
                    currentPos = event.position
                    consumedSeeks += event.position
                }
                is PlayerEvent.StateChanged -> if (event.to == PlayerState.Paused) consumedPauses += currentPos
                else -> Unit
            }
        }
        assertEquals(expectedSeeks, consumedSeeks)
        assertEquals<List<PlayerPosition?>>(expectedPauses, consumedPauses)
        assertEquals(0, dispatcher.maxSubscriberQueueSize())
        assertFalse(dispatcher.hasOverloadedSubscriber())
        collector.cancel()

        // Phase 3 (Switch & Exit while stalled): backlog is reclaimed to 0 immediately on beginSession / unsubscribe,
        // while currentSessionSnapshot retains the outgoing session's latest position before switch.
        val stallGate2 = CompletableDeferred<Unit>()
        val firstReceived2 = CompletableDeferred<Unit>()
        val collector2 = launch(start = CoroutineStart.UNDISPATCHED) {
            dispatcher.events.collect {
                if (firstReceived2.complete(Unit)) {
                    stallGate2.await()
                }
            }
        }
        firstReceived2.await()
        for (round in 1..30) {
            val pos = PlayerPosition((round * 2_000L).milliseconds)
            assertTrue(dispatcher.emitForSession(session1, PlayerEvent.PositionChanged(pos)))
            assertTrue(dispatcher.emitForSession(session1, PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Paused)))
            assertTrue(dispatcher.emitForSession(session1, PlayerEvent.StateChanged(PlayerState.Paused, PlayerState.Playing)))
        }
        assertTrue(dispatcher.maxSubscriberQueueSize() >= AndroidMediampEventDispatcher.DEFAULT_SUBSCRIBER_COMPACTION_WATERMARK)
        assertEquals(60_000.milliseconds, dispatcher.currentSessionSnapshot().latestPosition)

        // Episode switch reclaims stalled queue immediately.
        val session2 = epoch.begin()
        dispatcher.beginSession(session2)
        assertEquals(0, dispatcher.maxSubscriberQueueSize())
        assertFalse(dispatcher.hasOverloadedSubscriber())
        assertEquals(PlayerSessionSnapshot(sessionEpoch = session2), dispatcher.currentSessionSnapshot())

        // Exit (unsubscribe) reclaims stalled queue immediately.
        for (round in 1..30) {
            assertTrue(dispatcher.emitForSession(session2, PlayerEvent.SeekCompleted(PlayerPosition((round * 1_000L).milliseconds))))
        }
        assertTrue(dispatcher.maxSubscriberQueueSize() > 0)
        collector2.cancel()
        testScheduler.advanceUntilIdle()
        assertEquals(0, dispatcher.maxSubscriberQueueSize())
        assertFalse(dispatcher.hasOverloadedSubscriber())
    }

    @Test
    fun unconfinedSubscriberSynchronousUnsubscribeDoesNotThrowOrDropSubsequentSubscriberEvents() = runTest {
        val dispatcher = AndroidMediampEventDispatcher()
        dispatcher.beginSession(1L)

        val other = mutableListOf<PlayerEvent>()
        val firstEvent = async(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            dispatcher.events.first()
        }
        val otherCollector = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            dispatcher.events.collect { other.add(it) }
        }

        val playingEvent = PlayerEvent.StateChanged(PlayerState.Loading, PlayerState.Playing)
        assertTrue(dispatcher.emitForSession(1L, playingEvent))

        assertEquals(playingEvent, firstEvent.await())
        assertEquals<List<PlayerEvent>>(listOf(playingEvent), other)

        val positionEvent = PlayerEvent.PositionChanged(PlayerPosition(1.seconds))
        assertTrue(dispatcher.emitForSession(1L, positionEvent))
        assertEquals<List<PlayerEvent>>(listOf(playingEvent, positionEvent), other)

        otherCollector.cancel()
    }

    @Test
    fun unconfinedSubscriberReentrantEmitAndUnsubscribePreservesExactlyOnceCausalOrder() = runTest {
        val dispatcher = AndroidMediampEventDispatcher()
        dispatcher.beginSession(1L)

        val event1 = PlayerEvent.StateChanged(PlayerState.Loading, PlayerState.Playing)
        val event2 = PlayerEvent.SeekCompleted(PlayerPosition(10.seconds))
        val event3 = PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Paused)

        val remainingA = mutableListOf<PlayerEvent>()
        val remainingB = mutableListOf<PlayerEvent>()

        val firstAndReentrant = async(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            dispatcher.events
                .onEach { received ->
                    if (received == event1) {
                        assertTrue(dispatcher.emitForSession(1L, event2))
                        assertTrue(dispatcher.emitForSession(1L, event3))
                    }
                }
                .first()
        }
        val collectorA = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            dispatcher.events.collect { remainingA.add(it) }
        }
        val collectorB = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            dispatcher.events.collect { remainingB.add(it) }
        }

        assertTrue(dispatcher.emitForSession(1L, event1))

        assertEquals(event1, firstAndReentrant.await())
        assertEquals(listOf(event1, event2, event3), remainingA)
        assertEquals(listOf(event1, event2, event3), remainingB)

        val event4 = PlayerEvent.StateChanged(PlayerState.Paused, PlayerState.Playing)
        assertTrue(dispatcher.emitForSession(1L, event4))
        assertEquals(listOf(event1, event2, event3, event4), remainingA)
        assertEquals(listOf(event1, event2, event3, event4), remainingB)

        collectorA.cancel()
        collectorB.cancel()
    }

    @Test
    fun pausedToBufferingToPlayingResumePreservesEveryPauseResumeAndPositionAcrossCompaction() = runTest {
        val dispatcher = AndroidMediampEventDispatcher()
        dispatcher.beginSession(1L)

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

        assertTrue(dispatcher.emitForSession(1L, PlayerEvent.StateChanged(PlayerState.Loading, PlayerState.Playing)))
        firstReceived.await()

        val expectedPausePositions = mutableListOf<PlayerPosition>()
        val expectedPauseResumeSequence = mutableListOf<PlayerState>()
        for (i in 1..40) {
            val pos = PlayerPosition(i.seconds)
            assertTrue(dispatcher.emitForSession(1L, PlayerEvent.PositionChanged(pos)))
            assertTrue(dispatcher.emitForSession(1L, PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Paused)))
            assertTrue(dispatcher.emitForSession(1L, PlayerEvent.StateChanged(PlayerState.Paused, PlayerState.Buffering)))
            assertTrue(dispatcher.emitForSession(1L, PlayerEvent.StateChanged(PlayerState.Buffering, PlayerState.Playing)))
            expectedPausePositions += pos
            expectedPauseResumeSequence += PlayerState.Paused
            expectedPauseResumeSequence += PlayerState.Playing
        }

        assertTrue(dispatcher.totalSubscriberCompactionCount() > 0, "Expected compaction to trigger")

        gate.complete(Unit)
        testScheduler.advanceUntilIdle()
        collector.cancel()

        var currentPosition: PlayerPosition? = null
        val consumedPausePositions = mutableListOf<PlayerPosition?>()
        val consumedPauseResumeSequence = mutableListOf<PlayerState>()
        for (event in collected.drop(1)) {
            when (event) {
                is PlayerEvent.PositionChanged -> currentPosition = event.position
                is PlayerEvent.StateChanged -> when (event.to) {
                    PlayerState.Paused -> {
                        consumedPausePositions += currentPosition
                        consumedPauseResumeSequence += PlayerState.Paused
                    }
                    PlayerState.Playing -> {
                        consumedPauseResumeSequence += PlayerState.Playing
                    }
                    else -> Unit
                }
                else -> Unit
            }
        }

        assertEquals(40, consumedPauseResumeSequence.count { it == PlayerState.Paused })
        assertEquals(40, consumedPauseResumeSequence.count { it == PlayerState.Playing })
        assertEquals(expectedPauseResumeSequence, consumedPauseResumeSequence)
        assertEquals<List<PlayerPosition?>>(expectedPausePositions, consumedPausePositions)
    }

    @Test
    fun purePlayingBufferingJitterStillCompactsWithinSinglePlaybackInterval() = runTest {
        val dispatcher = AndroidMediampEventDispatcher()
        dispatcher.beginSession(1L)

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

        assertTrue(dispatcher.emitForSession(1L, PlayerEvent.StateChanged(PlayerState.Loading, PlayerState.Playing)))
        firstReceived.await()

        // Pure Playing <-> Buffering jitter within the same playing interval must still compact tightly.
        for (i in 1..200) {
            assertTrue(dispatcher.emitForSession(1L, PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Buffering)))
            assertTrue(dispatcher.emitForSession(1L, PlayerEvent.StateChanged(PlayerState.Buffering, PlayerState.Playing)))
        }
        assertTrue(dispatcher.totalSubscriberCompactionCount() > 0, "Expected jitter compaction to trigger")
        assertTrue(
            dispatcher.maxSubscriberQueueSize() <= AndroidMediampEventDispatcher.DEFAULT_SUBSCRIBER_COMPACTION_WATERMARK,
            "Pure Playing <-> Buffering jitter was not compacted: size=${dispatcher.maxSubscriberQueueSize()}",
        )

        // Mixed: real pause -> buffering -> playing resume followed by intra-interval Playing <-> Buffering jitter.
        val expectedPausePositions = mutableListOf<PlayerPosition>()
        for (round in 1..10) {
            val pos = PlayerPosition((round * 5).seconds)
            assertTrue(dispatcher.emitForSession(1L, PlayerEvent.PositionChanged(pos)))
            assertTrue(dispatcher.emitForSession(1L, PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Paused)))
            assertTrue(dispatcher.emitForSession(1L, PlayerEvent.StateChanged(PlayerState.Paused, PlayerState.Buffering)))
            assertTrue(dispatcher.emitForSession(1L, PlayerEvent.StateChanged(PlayerState.Buffering, PlayerState.Playing)))
            expectedPausePositions += pos
            repeat(20) {
                assertTrue(dispatcher.emitForSession(1L, PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Buffering)))
                assertTrue(dispatcher.emitForSession(1L, PlayerEvent.StateChanged(PlayerState.Buffering, PlayerState.Playing)))
            }
        }

        assertTrue(
            dispatcher.maxSubscriberQueueSize() <= AndroidMediampEventDispatcher.DEFAULT_SUBSCRIBER_COMPACTION_WATERMARK,
            "Mixed pause/resume + jitter backlog exceeded watermark: ${dispatcher.maxSubscriberQueueSize()}",
        )

        gate.complete(Unit)
        testScheduler.advanceUntilIdle()
        collector.cancel()

        // The 10 real pauses and 10 real resumes must be preserved in alternating order without keeping all 210+ Playing transitions.
        var currentPosition: PlayerPosition? = null
        val consumedPausePositions = mutableListOf<PlayerPosition?>()
        val pauseResumeAfterFirst = mutableListOf<PlayerState>()
        var seenFirstPause = false
        for (event in collected.drop(1)) {
            when (event) {
                is PlayerEvent.PositionChanged -> currentPosition = event.position
                is PlayerEvent.StateChanged -> when (event.to) {
                    PlayerState.Paused -> {
                        seenFirstPause = true
                        consumedPausePositions += currentPosition
                        pauseResumeAfterFirst += PlayerState.Paused
                    }
                    PlayerState.Playing -> if (seenFirstPause) {
                        pauseResumeAfterFirst += PlayerState.Playing
                    }
                    else -> Unit
                }
                else -> Unit
            }
        }
        assertEquals<List<PlayerPosition?>>(expectedPausePositions, consumedPausePositions)
        assertEquals(10, pauseResumeAfterFirst.count { it == PlayerState.Paused })
        val playingCount = pauseResumeAfterFirst.count { it == PlayerState.Playing }
        assertTrue(
            playingCount in 10..40,
            "Expected 10 real resumes with intra-interval jitter compacted (out of 210 emitted), got $playingCount",
        )
        // Verify no consecutive Paused transitions occurred.
        for (idx in 1 until pauseResumeAfterFirst.size) {
            assertFalse(
                pauseResumeAfterFirst[idx - 1] == PlayerState.Paused && pauseResumeAfterFirst[idx] == PlayerState.Paused,
                "Found consecutive Paused without intervening Playing resume at index $idx: $pauseResumeAfterFirst",
            )
        }
    }

    @Test
    fun pausedToBufferingToPlayingResumePreservesEveryConsumedResumePositionAcrossCompaction() = runTest {
        val dispatcher = AndroidMediampEventDispatcher()
        dispatcher.beginSession(1L)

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

        assertTrue(dispatcher.emitForSession(1L, PlayerEvent.StateChanged(PlayerState.Loading, PlayerState.Playing)))
        firstReceived.await()

        val expectedPausePositions = mutableListOf<PlayerPosition>()
        val expectedResumePositions = mutableListOf<PlayerPosition>()
        val expectedPauseResumeSequence = mutableListOf<PlayerState>()
        for (i in 1..40) {
            val pausePos = PlayerPosition(i.seconds)
            val resumePos = PlayerPosition(i.seconds + 500.milliseconds)
            assertTrue(dispatcher.emitForSession(1L, PlayerEvent.PositionChanged(pausePos)))
            assertTrue(dispatcher.emitForSession(1L, PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Paused)))
            assertTrue(dispatcher.emitForSession(1L, PlayerEvent.StateChanged(PlayerState.Paused, PlayerState.Buffering)))
            assertTrue(dispatcher.emitForSession(1L, PlayerEvent.PositionChanged(resumePos)))
            assertTrue(dispatcher.emitForSession(1L, PlayerEvent.StateChanged(PlayerState.Buffering, PlayerState.Playing)))
            expectedPausePositions += pausePos
            expectedResumePositions += resumePos
            expectedPauseResumeSequence += PlayerState.Paused
            expectedPauseResumeSequence += PlayerState.Playing
        }

        assertTrue(dispatcher.totalSubscriberCompactionCount() > 0, "Expected compaction to trigger")

        gate.complete(Unit)
        testScheduler.advanceUntilIdle()
        collector.cancel()

        var currentPosition: PlayerPosition? = null
        val consumedPausePositions = mutableListOf<PlayerPosition?>()
        val consumedResumePositions = mutableListOf<PlayerPosition?>()
        val consumedPauseResumeSequence = mutableListOf<PlayerState>()
        for (event in collected.drop(1)) {
            when (event) {
                is PlayerEvent.PositionChanged -> currentPosition = event.position
                is PlayerEvent.StateChanged -> when (event.to) {
                    PlayerState.Paused -> {
                        consumedPausePositions += currentPosition
                        consumedPauseResumeSequence += PlayerState.Paused
                    }
                    PlayerState.Playing -> {
                        consumedResumePositions += currentPosition
                        consumedPauseResumeSequence += PlayerState.Playing
                    }
                    else -> Unit
                }
                else -> Unit
            }
        }

        assertEquals(40, consumedPauseResumeSequence.count { it == PlayerState.Paused })
        assertEquals(40, consumedPauseResumeSequence.count { it == PlayerState.Playing })
        assertEquals(expectedPauseResumeSequence, consumedPauseResumeSequence)
        assertEquals<List<PlayerPosition?>>(expectedPausePositions, consumedPausePositions)
        val matchedResumeCount = expectedResumePositions.indices.count { idx ->
            consumedResumePositions.getOrNull(idx) == expectedResumePositions[idx]
        }
        assertEquals<List<PlayerPosition?>>(
            expectedResumePositions,
            consumedResumePositions,
            "Expected all 40/40 resume positions to match, got $matchedResumeCount/40",
        )
    }

    @Test
    fun purePlayingBufferingJitterWithPositionTicksStillCompactsWithinSinglePlaybackInterval() = runTest {
        val dispatcher = AndroidMediampEventDispatcher()
        dispatcher.beginSession(1L)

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

        assertTrue(dispatcher.emitForSession(1L, PlayerEvent.StateChanged(PlayerState.Loading, PlayerState.Playing)))
        firstReceived.await()

        for (i in 1..200) {
            assertTrue(dispatcher.emitForSession(1L, PlayerEvent.PositionChanged(PlayerPosition((i * 100).milliseconds))))
            assertTrue(dispatcher.emitForSession(1L, PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Buffering)))
            assertTrue(dispatcher.emitForSession(1L, PlayerEvent.PositionChanged(PlayerPosition((i * 100 + 50).milliseconds))))
            assertTrue(dispatcher.emitForSession(1L, PlayerEvent.StateChanged(PlayerState.Buffering, PlayerState.Playing)))
        }

        assertTrue(dispatcher.totalSubscriberCompactionCount() > 0, "Expected jitter compaction to trigger")
        assertTrue(
            dispatcher.maxSubscriberQueueSize() <= AndroidMediampEventDispatcher.DEFAULT_SUBSCRIBER_COMPACTION_WATERMARK,
            "Pure Playing <-> Buffering jitter with position ticks exceeded watermark: size=${dispatcher.maxSubscriberQueueSize()}",
        )

        gate.complete(Unit)
        testScheduler.advanceUntilIdle()
        collector.cancel()

        val positionEvents = collected.drop(1).filterIsInstance<PlayerEvent.PositionChanged>()
        assertEquals(PlayerPosition(20_050.milliseconds), positionEvents.last().position)
        assertTrue(
            positionEvents.size <= AndroidMediampEventDispatcher.DEFAULT_SUBSCRIBER_COMPACTION_WATERMARK,
            "Expected intermediate jitter positions to be compacted, got ${positionEvents.size}",
        )
    }

    @Test
    fun forwardCachedRangesEmitsOnlyAheadOfPlayheadWhenLoaded() {
        val loaded = androidMediampForwardCachedRanges(
            isLoaded = true,
            currentPositionMillis = 12_000L,
            bufferedPositionMillis = 45_000L,
        )
        assertEquals(
            listOf(
                me.paxton.yanamix.videoplayer.api.CachedRange(
                    start = 12_000.milliseconds,
                    end = 45_000.milliseconds,
                ),
            ),
            loaded,
        )

        // Never advertise behind-playhead segments or invalid/empty forward spans.
        assertNull(androidMediampForwardCachedRanges(isLoaded = true, currentPositionMillis = 12_000L, bufferedPositionMillis = 12_000L))
        assertNull(androidMediampForwardCachedRanges(isLoaded = true, currentPositionMillis = 12_000L, bufferedPositionMillis = 10_000L))
        assertNull(androidMediampForwardCachedRanges(isLoaded = true, currentPositionMillis = -1L, bufferedPositionMillis = 20_000L))
        assertNull(androidMediampForwardCachedRanges(isLoaded = true, currentPositionMillis = 0L, bufferedPositionMillis = Long.MIN_VALUE + 1))

        // Idle, loading, stopped, error, or released (isLoaded == false) must emit null.
        assertNull(androidMediampForwardCachedRanges(isLoaded = false, currentPositionMillis = 12_000L, bufferedPositionMillis = 45_000L))
    }

    @Test
    fun bufferingTrackerAdvancesForwardRangeAndClearsOnStopAndRelease() = runTest {
        val tracker = AndroidMediampBufferingTracker()
        val dispatcher = AndroidMediampEventDispatcher()
        val epoch = AndroidMediampMediaPlayerEpoch()

        val collected = mutableListOf<PlayerBufferingState>()
        val collector = launch(start = CoroutineStart.UNDISPATCHED) {
            dispatcher.events.collect { event ->
                if (event is PlayerEvent.BufferingChanged) {
                    collected += event.buffering
                }
            }
        }

        // Loading state: cachedRanges must be null.
        val sessionEpoch = epoch.begin()
        dispatcher.beginSession(sessionEpoch)
        val loadingState = tracker.buildState(
            isLoading = true,
            hasActiveEpoch = true,
            isLoaded = false,
            engineIsBuffering = false,
            currentPositionMillis = 0L,
            bufferedPositionMillis = 10_000L,
            downloadRateBytesPerSec = null,
        )
        tracker.record(loadingState)
        dispatcher.emitForSession(sessionEpoch, PlayerEvent.BufferingChanged(loadingState))
        testScheduler.advanceUntilIdle()

        // Loaded with forward buffer 5s..20s.
        epoch.ready(sessionEpoch, setOf("p1"))
        val firstBuffered = tracker.buildState(
            isLoading = false,
            hasActiveEpoch = true,
            isLoaded = true,
            engineIsBuffering = false,
            currentPositionMillis = 5_000L,
            bufferedPositionMillis = 20_000L,
            downloadRateBytesPerSec = 512_000L,
        )
        assertEquals(firstBuffered, tracker.takeIfChanged(firstBuffered))
        dispatcher.emitForSession(sessionEpoch, PlayerEvent.BufferingChanged(firstBuffered))
        testScheduler.advanceUntilIdle()

        // Duplicate unchanged snapshot is suppressed.
        assertNull(tracker.takeIfChanged(firstBuffered))

        // Advancing bufferedPosition emits updated forward CachedRange.
        val advancedBuffered = tracker.buildState(
            isLoading = false,
            hasActiveEpoch = true,
            isLoaded = true,
            engineIsBuffering = false,
            currentPositionMillis = 6_000L,
            bufferedPositionMillis = 35_000L,
            downloadRateBytesPerSec = 512_000L,
        )
        assertEquals(advancedBuffered, tracker.takeIfChanged(advancedBuffered))
        dispatcher.emitForSession(sessionEpoch, PlayerEvent.BufferingChanged(advancedBuffered))
        testScheduler.advanceUntilIdle()

        // Stop -> reset tracker and emit null cachedRanges.
        epoch.invalidate()
        dispatcher.endSession()
        tracker.reset()
        val stoppedState = tracker.buildState(
            isLoading = false,
            hasActiveEpoch = false,
            isLoaded = false,
            engineIsBuffering = false,
            currentPositionMillis = 6_000L,
            bufferedPositionMillis = 35_000L,
            downloadRateBytesPerSec = null,
        )
        tracker.record(stoppedState)
        dispatcher.emitTerminalForSession(sessionEpoch, PlayerEvent.BufferingChanged(stoppedState))
        testScheduler.advanceUntilIdle()

        // Release -> emit null cachedRanges.
        epoch.release()
        tracker.reset()
        val releasedState = tracker.buildState(
            isLoading = false,
            hasActiveEpoch = false,
            isLoaded = false,
            engineIsBuffering = false,
            currentPositionMillis = Long.MIN_VALUE + 1,
            bufferedPositionMillis = Long.MIN_VALUE + 1,
            downloadRateBytesPerSec = null,
        )
        tracker.record(releasedState)
        dispatcher.emitLifecycle(PlayerEvent.BufferingChanged(releasedState))
        testScheduler.advanceUntilIdle()
        collector.cancel()

        assertEquals(5, collected.size)
        assertNull(collected[0].cachedRanges)
        assertEquals(
            listOf(me.paxton.yanamix.videoplayer.api.CachedRange(5_000.milliseconds, 20_000.milliseconds)),
            collected[1].cachedRanges,
        )
        assertEquals(
            listOf(me.paxton.yanamix.videoplayer.api.CachedRange(6_000.milliseconds, 35_000.milliseconds)),
            collected[2].cachedRanges,
        )
        assertNull(collected[3].cachedRanges)
        assertNull(collected[4].cachedRanges)
    }
}
