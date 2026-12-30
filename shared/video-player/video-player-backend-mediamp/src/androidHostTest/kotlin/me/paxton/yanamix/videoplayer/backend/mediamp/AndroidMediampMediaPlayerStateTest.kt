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
        val eventSink = createAndroidMediampEventSink()
        val upstreamEvents = MutableSharedFlow<String>(extraBufferCapacity = 1)
        val siblingCancelled = CompletableDeferred<Unit>()
        val removedListeners = mutableListOf<String>()
        var tracksCleared = false

        attachments.installFrameListener("frame-listener")
        val observersJob = launch(start = CoroutineStart.UNDISPATCHED) {
            launch(start = CoroutineStart.UNDISPATCHED) {
                upstreamEvents.collect { event ->
                    if (event == "error") {
                        attachments.clearForFailure(
                            error = PlayerError.PlaybackFailed("MediaMP playback failed.", "io"),
                            removeListener = { removedListeners += it },
                            clearTracks = { tracksCleared = true },
                            onErrorReady = { reported ->
                                assertTrue(eventSink.tryEmit(PlayerEvent.StateChanged(PlayerState.Playing, PlayerState.Error)))
                                assertTrue(eventSink.tryEmit(PlayerEvent.ErrorOccurred(reported)))
                                assertTrue(
                                    eventSink.tryEmit(
                                        PlayerEvent.BufferingChanged(
                                            PlayerBufferingState(isBuffering = false, cachedRanges = null, downloadRateBytesPerSec = null),
                                        ),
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
        val emitted = eventSink.replayCache
        assertEquals(3, emitted.size)
        assertIs<PlayerEvent.StateChanged>(emitted[0])
        assertEquals(PlayerState.Error, (emitted[0] as PlayerEvent.StateChanged).to)
        assertIs<PlayerEvent.ErrorOccurred>(emitted[1])
        assertIs<PlayerEvent.BufferingChanged>(emitted[2])
    }

    @Test
    fun boundedEventSinkDropsOldestUnderSlowCollectorWithoutBlockingTryEmit() = runTest {
        val sink = createAndroidMediampEventSink()
        val totalCapacity = ANDROID_MEDIAMP_EVENT_REPLAY + ANDROID_MEDIAMP_EVENT_EXTRA_BUFFER_CAPACITY
        val totalEvents = totalCapacity + 100
        val gate = CompletableDeferred<Unit>()
        val firstReceived = CompletableDeferred<Unit>()
        val collected = mutableListOf<Long>()

        val collector = launch(start = CoroutineStart.UNDISPATCHED) {
            sink.collect { event ->
                val ms = (event as PlayerEvent.PositionChanged).position.position.inWholeMilliseconds
                collected += ms
                if (collected.size == 1) {
                    firstReceived.complete(Unit)
                    gate.await()
                }
                if (ms == totalEvents.toLong()) {
                    return@collect
                }
            }
        }

        // First event enters the collector and stalls it on gate.await().
        assertTrue(sink.tryEmit(PlayerEvent.PositionChanged(PlayerPosition(0.milliseconds))))
        firstReceived.await()

        // Emit more events than the total bounded capacity while the collector is stalled.
        for (i in 1..totalEvents) {
            assertTrue(sink.tryEmit(PlayerEvent.PositionChanged(PlayerPosition(i.milliseconds))))
        }

        // Unblock the slow collector and drain the remaining buffered events.
        gate.complete(Unit)
        testScheduler.advanceUntilIdle()
        collector.cancel()

        assertEquals(0L, collected.first())
        assertEquals(totalEvents.toLong(), collected.last())
        assertEquals(1 + totalCapacity, collected.size)
        // Oldest overflowed events (1..100) were dropped; newest totalCapacity events were retained.
        assertEquals(101L, collected[1])
    }

    @Test
    fun boundedEventSinkDeliversNormalBurstWithoutDrops() = runTest {
        val sink = createAndroidMediampEventSink()
        val burstSize = 64
        val gate = CompletableDeferred<Unit>()
        val firstReceived = CompletableDeferred<Unit>()
        val collected = mutableListOf<Long>()

        val collector = launch(start = CoroutineStart.UNDISPATCHED) {
            sink.collect { event ->
                collected += (event as PlayerEvent.PositionChanged).position.position.inWholeMilliseconds
                if (collected.size == 1) {
                    firstReceived.complete(Unit)
                    gate.await()
                }
            }
        }

        assertTrue(sink.tryEmit(PlayerEvent.PositionChanged(PlayerPosition(0.milliseconds))))
        firstReceived.await()
        for (i in 1..burstSize) {
            assertTrue(sink.tryEmit(PlayerEvent.PositionChanged(PlayerPosition(i.milliseconds))))
        }
        gate.complete(Unit)
        testScheduler.advanceUntilIdle()
        collector.cancel()

        assertEquals((0L..burstSize.toLong()).toList(), collected)
    }
}
