package me.paxton.yanamix.videoplayer.backend.mediamp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.videoplayer.api.PlaybackSpeed
import me.paxton.yanamix.videoplayer.api.PlayerBufferingState
import me.paxton.yanamix.videoplayer.api.PlayerError
import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceHandle
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.SelectedTrackState
import me.paxton.yanamix.videoplayer.api.TrackChangeOrigin
import me.paxton.yanamix.videoplayer.api.matchesSessionEpoch

/**
 * Cross-platform unit tests for [MediampEventHub] in `commonTest`:
 * verifies session-epoch isolation, terminal event routing, player-level [PlayerEvent.SurfaceChanged]
 * retention across [MediampEventHub.beginSession], non-dropping overload compaction with out-of-lock
 * diagnostic callbacks, [PlayerSessionSnapshot] handover, and [matchesSessionEpoch] compatibility.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MediampEventHubTest {

    @Test
    fun oldSessionLateCallbacksAreRejectedAfterEndSessionAndBeginSession() = runTest {
        val hub = MediampEventHub()
        val received = mutableListOf<PlayerEvent>()
        val collector = launch(start = CoroutineStart.UNDISPATCHED) {
            hub.events.collect { received += it }
        }

        hub.beginSession(1L)
        assertTrue(hub.emitForSession(1L, MediampSessionEventMapper.stateChanged(1L, PlayerState.Idle, PlayerState.Playing)))
        assertTrue(hub.emitForSession(1L, MediampSessionEventMapper.positionChanged(1L, PlayerPosition(15.seconds))))

        val endedSnapshot = hub.endSession()
        assertEquals(1L, endedSnapshot.sessionEpoch)
        assertEquals(15.seconds, endedSnapshot.latestPosition)
        assertTrue(endedSnapshot.playingObserved)

        // Regular session emissions are rejected once the session has ended.
        assertFalse(hub.emitForSession(1L, MediampSessionEventMapper.positionChanged(1L, PlayerPosition(99.seconds))))

        // Terminal emissions for the just-ended session are still accepted until the next session begins.
        val stopped = MediampSessionEventMapper.stateChanged(1L, PlayerState.Playing, PlayerState.Stopped)
        assertTrue(hub.emitTerminalForSession(1L, stopped))
        assertEquals(stopped, hub.currentSessionSnapshot().terminalEvent)

        // Starting session 2 returns session 1's snapshot and rejects all late callbacks for session 1.
        val outgoing = hub.beginSession(2L)
        assertEquals(1L, outgoing.sessionEpoch)
        assertEquals(15.seconds, outgoing.latestPosition)
        assertEquals(stopped, outgoing.terminalEvent)

        assertFalse(hub.emitForSession(1L, MediampSessionEventMapper.positionChanged(1L, PlayerPosition(120.seconds))))
        assertFalse(hub.emitTerminalForSession(1L, MediampSessionEventMapper.playbackCompleted(1L)))
        assertEquals(2L, hub.currentSessionSnapshot().sessionEpoch)
        assertNull(hub.currentSessionSnapshot().latestPosition)
        assertNull(hub.currentSessionSnapshot().terminalEvent)

        val session2Playing = MediampSessionEventMapper.stateChanged(2L, PlayerState.Loading, PlayerState.Playing)
        assertTrue(hub.emitForSession(2L, session2Playing))

        advanceUntilIdle()
        collector.cancel()

        assertTrue(received.none { it is PlayerEvent.PositionChanged && it.position.position == 99.seconds })
        assertTrue(received.none { it is PlayerEvent.PositionChanged && it.position.position == 120.seconds })
        assertTrue(received.none { it is PlayerEvent.PlaybackCompleted })
        assertEquals(session2Playing, received.last())
    }

    @Test
    fun surfaceChangedSurvivesBeginSessionInReplayAndSubscriberQueuesWithOutOfLockWakeup() = runTest {
        val hub = MediampEventHub()
        val surface = PlayerSurfaceHandle("shared-surface")

        hub.beginSession(1L)
        hub.emitLifecycle(PlayerEvent.SurfaceChanged(surface))
        hub.emitForSession(1L, MediampSessionEventMapper.stateChanged(1L, PlayerState.Loading, PlayerState.Playing))
        hub.emitForSession(1L, MediampSessionEventMapper.positionChanged(1L, PlayerPosition(40.seconds)))

        val pauseGate = CompletableDeferred<Unit>()
        val subscriberReceived = mutableListOf<PlayerEvent>()
        val subscriber = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            hub.events.collect { event ->
                subscriberReceived += event
                if (subscriberReceived.size == 1) {
                    pauseGate.await()
                }
            }
        }

        // Emit a newer SurfaceChanged while the subscriber is paused so it sits in the subscriber queue.
        val updatedSurface = PlayerSurfaceHandle("shared-surface-v2")
        hub.emitLifecycle(PlayerEvent.SurfaceChanged(updatedSurface))
        hub.emitForSession(1L, MediampSessionEventMapper.positionChanged(1L, PlayerPosition(50.seconds)))

        // Begin session 2: old session events are cleared, but updatedSurface survives in both replay and subscriber queue.
        hub.beginSession(2L)
        assertEquals(listOf<PlayerEvent>(PlayerEvent.SurfaceChanged(updatedSurface)), hub.replaySnapshot())

        pauseGate.complete(Unit)
        advanceUntilIdle()
        subscriber.cancel()

        assertEquals(
            listOf<PlayerEvent>(
                PlayerEvent.SurfaceChanged(surface),
                PlayerEvent.SurfaceChanged(updatedSurface),
            ),
            subscriberReceived,
        )

        // A late subscriber joining after beginSession(2L) receives updatedSurface first, before new session events.
        val lateSurface = hub.events.first()
        assertEquals(PlayerEvent.SurfaceChanged(updatedSurface), lateSurface)
    }

    @Test
    fun slowConsumerCompactsOverwritableTelemetryWithoutDroppingCriticalEventsAndInvokesOnOverloadOutOfLock() = runTest {
        val overloadSignals = mutableListOf<SubscriberOverloadSignal>()
        var reentrantSnapshotEpoch: Long? = null
        lateinit var hub: MediampEventHub
        hub = MediampEventHub(
            subscriberCompactionWatermark = 16,
            onOverload = { signal ->
                overloadSignals += signal
                // Calling back into hub inside onOverload proves the callback runs outside MediampLock.
                reentrantSnapshotEpoch = hub.currentSessionSnapshot().sessionEpoch
            },
        )
        hub.beginSession(7L)

        val gate = CompletableDeferred<Unit>()
        val firstSeen = CompletableDeferred<Unit>()
        val received = mutableListOf<PlayerEvent>()
        val collector = launch(start = CoroutineStart.UNDISPATCHED) {
            hub.events.collect { event ->
                received += event
                if (received.size == 1) {
                    firstSeen.complete(Unit)
                    gate.await()
                }
            }
        }

        hub.emitForSession(7L, MediampSessionEventMapper.stateChanged(7L, PlayerState.Idle, PlayerState.Playing))
        firstSeen.await()

        for (i in 1..20) {
            hub.emitForSession(7L, MediampSessionEventMapper.positionChanged(7L, PlayerPosition(i.seconds)))
            hub.emitForSession(7L, MediampSessionEventMapper.bufferingChanged(7L, PlayerBufferingState(isBuffering = i % 2 == 0)))
            hub.emitForSession(
                7L,
                MediampSessionEventMapper.actionFailed(
                    originEpoch = 7L,
                    error = PlayerError.PlaybackFailed("fail-$i"),
                ),
            )
        }

        assertTrue(overloadSignals.isNotEmpty(), "Expected onOverload callback when irreplaceable events exceed watermark")
        assertTrue(overloadSignals.all { it.sessionEpoch == 7L && it.pendingSize >= 16 })
        assertEquals(7L, reentrantSnapshotEpoch)
        assertTrue(hub.replaySnapshot().size <= MediampEventHub.MAX_REPLAY_SLOTS)

        gate.complete(Unit)
        advanceUntilIdle()
        collector.cancel()

        val failures = received.filterIsInstance<PlayerEvent.ActionFailed>()
        assertEquals(20, failures.size, "Compaction must never drop irreplaceable ActionFailed events")
        assertTrue(failures.all { it.sessionEpoch == 7L })
    }

    @Test
    fun sessionSnapshotTracksUserTracksPositionAndTerminalAcrossEndSessionAndResetsOnBeginSession() = runTest {
        val hub = MediampEventHub()
        hub.beginSession(3L)

        val userTracks = MediampSessionEventMapper.tracksChanged(
            originEpoch = 3L,
            tracks = PlayerTracks(),
            selected = SelectedTrackState(audioTrackId = "aud-1", subtitleTrackId = "sub-2"),
            origin = TrackChangeOrigin.User,
        )
        val systemTracks = MediampSessionEventMapper.tracksChanged(
            originEpoch = 3L,
            tracks = PlayerTracks(),
            selected = SelectedTrackState(audioTrackId = "aud-0", subtitleTrackId = null),
            origin = TrackChangeOrigin.System,
        )
        hub.emitForSession(3L, MediampSessionEventMapper.stateChanged(3L, PlayerState.Loading, PlayerState.Playing))
        hub.emitForSession(3L, userTracks)
        hub.emitForSession(3L, systemTracks)
        hub.emitForSession(3L, MediampSessionEventMapper.pauseCheckpoint(3L, PlayerPosition(77.seconds)))

        val ended = hub.endSession()
        assertEquals(3L, ended.sessionEpoch)
        assertTrue(ended.playingObserved)
        assertEquals(77.seconds, ended.latestPosition)
        assertEquals(userTracks, ended.latestUserTrackSelection)
        assertNull(ended.terminalEvent)

        val completed = MediampSessionEventMapper.playbackCompleted(3L)
        assertTrue(hub.emitTerminalForSession(3L, completed))
        assertEquals(completed, hub.currentSessionSnapshot().terminalEvent)

        val outgoing = hub.beginSession(4L)
        assertEquals(3L, outgoing.sessionEpoch)
        assertEquals(completed, outgoing.terminalEvent)
        assertEquals(4L, hub.currentSessionSnapshot().sessionEpoch)
        assertFalse(hub.currentSessionSnapshot().playingObserved)
        assertNull(hub.currentSessionSnapshot().latestPosition)
        assertNull(hub.currentSessionSnapshot().latestUserTrackSelection)
        assertNull(hub.currentSessionSnapshot().terminalEvent)
    }

    @Test
    fun matchesSessionEpochEnforcesActiveEpochAndPreservesTransitionalNullCompatibility() {
        val taggedSession1 = MediampSessionEventMapper.positionChanged(1L, PlayerPosition(10.seconds))
        val taggedSession2 = MediampSessionEventMapper.positionChanged(2L, PlayerPosition(20.seconds))
        val untaggedSessionScoped = PlayerEvent.PositionChanged(PlayerPosition(5.seconds))
        val surface = PlayerEvent.SurfaceChanged(PlayerSurfaceHandle("s"))
        val speed = PlayerEvent.SpeedChanged(PlaybackSpeed(1.5f))

        assertTrue(taggedSession1.matchesSessionEpoch(1L))
        assertFalse(taggedSession1.matchesSessionEpoch(2L))
        assertFalse(taggedSession1.matchesSessionEpoch(null))
        assertTrue(taggedSession2.matchesSessionEpoch(2L))

        // Transitional double-null compatibility for backends/fakes without active session epoch.
        assertTrue(untaggedSessionScoped.matchesSessionEpoch(null))
        assertFalse(untaggedSessionScoped.matchesSessionEpoch(1L))

        // Player-global events always pass regardless of active session epoch.
        assertTrue(surface.matchesSessionEpoch(null))
        assertTrue(surface.matchesSessionEpoch(1L))
        assertTrue(surface.matchesSessionEpoch(2L))
        assertTrue(speed.matchesSessionEpoch(null))
        assertTrue(speed.matchesSessionEpoch(1L))
        assertTrue(speed.matchesSessionEpoch(2L))
    }
}
