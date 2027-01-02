package me.paxton.yanamix.videoplayer.backend.mediamp

import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.paxton.yanamix.videoplayer.api.PlaybackSpeed
import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerResult
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.api.PlayerSurface
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceDescriptor
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceHandle
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceHost
import me.paxton.yanamix.videoplayer.api.PlayerSurfacePlatform
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceRequest
import me.paxton.yanamix.videoplayer.api.matchesSessionEpoch
import org.junit.Test
import org.openani.mediamp.MediaStatus
import org.openani.mediamp.PlayerState as MediampState

/**
 * Integration and concurrency regression tests for [DesktopMediampMediaPlayer]'s unified
 * [MediampEventHub] wiring and `currentSessionEpoch` tagging.
 */
class DesktopMediampSessionEpochIntegrationTest {

    @Test(timeout = 30_000)
    fun loadExposesCurrentSessionEpochTagsSessionEventsAndPreservesGlobalEventsAcrossEpisodeSwitch() {
        runBlocking {
            val fake = FakeMediampPlayer()
            val player = DesktopMediampMediaPlayer(fake, mediampWindowsCapabilities())
            try {
                assertNull(player.currentSessionEpoch, "Before first load, currentSessionEpoch must be null")

                val desktopSurface = object : PlayerSurface {
                    override val descriptor = PlayerSurfaceDescriptor(
                        platform = PlayerSurfacePlatform.Desktop,
                        host = PlayerSurfaceHost.DesktopComposeCanvas,
                    )
                }
                val surfaceResult = assertIs<PlayerResult.Success<PlayerSurfaceHandle>>(
                    player.bindSurface(PlayerSurfaceRequest(surface = desktopSurface)),
                )
                val surface = surfaceResult.value

                val collected = mutableListOf<PlayerEvent>()
                val ep1PlayingCollected = CompletableDeferred<Unit>()
                val ep1PositionCollected = CompletableDeferred<Unit>()
                var expectedEpoch1: Long? = null
                val collector = launch(start = CoroutineStart.UNDISPATCHED) {
                    player.events.collect { event ->
                        collected += event
                        val targetEpoch = expectedEpoch1
                        if (targetEpoch != null && event.sessionEpoch == targetEpoch) {
                            if (event is PlayerEvent.StateChanged && event.to == PlayerState.Playing) {
                                ep1PlayingCollected.complete(Unit)
                            }
                            if (event is PlayerEvent.PositionChanged && event.position.position == 30.seconds) {
                                ep1PositionCollected.complete(Unit)
                            }
                        }
                    }
                }
                try {
                    // Load episode 1.
                    assertIs<PlayerResult.Success<Unit>>(player.load(sampleMedia("ep1", "s1"), null))
                    val epoch1 = assertNotNull(player.currentSessionEpoch)
                    expectedEpoch1 = epoch1
                    assertEquals(epoch1, player.currentSessionSnapshot().sessionEpoch)

                    fake.stateFlow.value = MediampState(MediaStatus.Ready, playWhenReady = true, isBuffering = false)
                    withTimeout(5_000) {
                        ep1PlayingCollected.await()
                    }
                    fake.positionFlow.value = 30_000L
                    withTimeout(5_000) {
                        ep1PositionCollected.await()
                    }

                    // Switch to episode 2.
                    assertIs<PlayerResult.Success<Unit>>(player.load(sampleMedia("ep2", "s2"), null))
                    val epoch2 = assertNotNull(player.currentSessionEpoch)
                    assertEquals(epoch1 + 1L, epoch2)
                    assertEquals(epoch2, player.currentSessionSnapshot().sessionEpoch)

                    // Late subscriber after episode switch still receives the retained untagged SurfaceChanged.
                    val lateSurface = withTimeout(5_000) {
                        player.events.first { it is PlayerEvent.SurfaceChanged }
                    }
                    assertEquals(PlayerEvent.SurfaceChanged(surface), lateSurface)
                    assertNull(lateSurface.sessionEpoch)
                    assertTrue(lateSurface.matchesSessionEpoch(epoch2))

                    // Verify every session-scoped event emitted for epoch1/epoch2 carries a non-null sessionEpoch.
                    collector.cancelAndJoin()
                    val sessionScopedEvents = collected.filter {
                        it !is PlayerEvent.SurfaceChanged && it !is PlayerEvent.SpeedChanged
                    }
                    assertTrue(sessionScopedEvents.isNotEmpty())
                    assertTrue(
                        sessionScopedEvents.all { it.sessionEpoch == epoch1 || it.sessionEpoch == epoch2 },
                        "All session-scoped events must be tagged with their origin epoch, got: $sessionScopedEvents",
                    )
                } finally {
                    collector.cancelAndJoin()
                }
            } finally {
                player.release()
                fake.shutdown()
            }
        }
    }

    @Test(timeout = 30_000)
    fun stopCapturesOriginEpochBeforeInvalidateAndDeliversFinalPositionAndStopped() {
        runBlocking {
            val fake = FakeMediampPlayer()
            val player = DesktopMediampMediaPlayer(fake, mediampWindowsCapabilities())
            try {
                assertIs<PlayerResult.Success<Unit>>(player.load(sampleMedia("ep1", "s1"), null))
                val epoch1 = assertNotNull(player.currentSessionEpoch)

                fake.stateFlow.value = MediampState(MediaStatus.Ready, playWhenReady = true, isBuffering = false)
                withTimeout(5_000) {
                    player.events.first { it is PlayerEvent.StateChanged && it.to == PlayerState.Playing && it.sessionEpoch == epoch1 }
                }
                fake.positionFlow.value = 45_000L
                withTimeout(5_000) {
                    player.events.first { it is PlayerEvent.PositionChanged && it.position.position == 45.seconds && it.sessionEpoch == epoch1 }
                }

                // Advance delegate position right before stop() so stop() captures and emits it under epoch1.
                fake.positionFlow.value = 52_000L
                assertIs<PlayerResult.Success<Unit>>(player.stop())
                assertNull(player.currentSessionEpoch, "stop() must invalidate currentSessionEpoch")

                val snapshot = player.currentSessionSnapshot()
                assertEquals(epoch1, snapshot.sessionEpoch)
                assertEquals(52.seconds, snapshot.latestPosition)
                val terminal = assertIs<PlayerEvent.StateChanged>(snapshot.terminalEvent)
                assertEquals(PlayerState.Stopped, terminal.to)
                assertEquals(epoch1, terminal.sessionEpoch)

                // A late position tick from the stopped backend cannot mutate the stopped session snapshot.
                fake.positionFlow.value = 99_000L
                assertEquals(52.seconds, player.currentSessionSnapshot().latestPosition)
            } finally {
                player.release()
                fake.shutdown()
            }
        }
    }

    private fun sampleMedia(id: String, sourceId: String): PlayerMedia = PlayerMedia(
        id = id,
        title = "Title $id",
        sources = listOf(
            PlayerMediaSource(
                id = sourceId,
                uri = "https://example.invalid/$id.mkv",
            ),
        ),
    )
}
