package me.paxton.yanamix.videoplayer.backend.fake

import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import me.paxton.yanamix.videoplayer.api.PlayerError
import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerResult
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.PlayerAudioTrack
import me.paxton.yanamix.videoplayer.api.PlayerSubtitleTrack
import me.paxton.yanamix.videoplayer.api.SelectedTrackState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class FakeMediaPlayerTest {

    private fun fakeMedia() = PlayerMedia(
        id = "test-1",
        sources = listOf(PlayerMediaSource("src-1", "http://fake/stream")),
        title = "Test Media",
    )

    @Test
    fun `load transitions from Idle to Ready`() = runTest {
        val player = FakeMediaPlayer()
        assertEquals(PlayerState.Idle, player.state.value)

        val result = player.load(fakeMedia())
        assertIs<PlayerResult.Success<Unit>>(result)
        assertEquals(PlayerState.Ready, player.state.value)

        player.release()
    }

    @Test
    fun `load emits tracks on success`() = runTest {
        val player = FakeMediaPlayer()
        player.load(fakeMedia())

        val tracks = player.events
            .first { it is PlayerEvent.TracksChanged }
            .let { (it as PlayerEvent.TracksChanged).tracks }
        assertTrue(tracks.audio.isNotEmpty())
        assertTrue(tracks.video.isNotEmpty())
        assertTrue(tracks.subtitles.isNotEmpty())

        player.release()
    }

    @Test
    fun `load emits media selected tracks`() = runTest {
        val player = FakeMediaPlayer()
        player.load(
            PlayerMedia(
                id = "test-1",
                sources = listOf(
                    PlayerMediaSource(
                        id = "src-1",
                        uri = "http://fake/stream",
                        tracks = PlayerTracks(
                            audio = listOf(PlayerAudioTrack("a-jpn", language = "jpn")),
                            subtitles = listOf(PlayerSubtitleTrack("s-zho", language = "zho")),
                        ),
                        selectedTracks = SelectedTrackState(
                            audioTrackId = "a-jpn",
                            subtitleTrackId = "s-zho",
                            sourceId = "src-1",
                        ),
                    ),
                ),
                tracks = PlayerTracks(
                    audio = listOf(PlayerAudioTrack("a-jpn", language = "jpn")),
                    subtitles = listOf(PlayerSubtitleTrack("s-zho", language = "zho")),
                ),
            ),
        )

        val selected = player.events
            .first { it is PlayerEvent.TracksChanged }
            .let { (it as PlayerEvent.TracksChanged).selected }

        assertEquals("a-jpn", selected.audioTrackId)
        assertEquals("s-zho", selected.subtitleTrackId)

        player.release()
    }

    @Test
    fun `play from Ready transitions to Playing`() = runTest {
        val player = FakeMediaPlayer()
        player.load(fakeMedia())

        val result = player.play()
        assertIs<PlayerResult.Success<Unit>>(result)
        assertEquals(PlayerState.Playing, player.state.value)

        player.release()
    }

    @Test
    fun `play from Paused transitions to Playing`() = runTest {
        val player = FakeMediaPlayer()
        player.load(fakeMedia())
        player.play()
        player.pause()

        val result = player.play()
        assertIs<PlayerResult.Success<Unit>>(result)
        assertEquals(PlayerState.Playing, player.state.value)

        player.release()
    }

    @Test
    fun `position advances while playing`() = runTest {
        val player = FakeMediaPlayer(duration = 10.seconds)
        player.load(fakeMedia())
        player.play()

        val event = player.events.first { it is PlayerEvent.PositionChanged }
        val position = (event as PlayerEvent.PositionChanged).position.position
        assertTrue(position > kotlin.time.Duration.ZERO)

        player.release()
    }

    @Test
    fun `pause transitions to Paused`() = runTest {
        val player = FakeMediaPlayer(duration = 10.seconds)
        player.load(fakeMedia())
        player.play()

        val result = player.pause()
        assertIs<PlayerResult.Success<Unit>>(result)
        assertEquals(PlayerState.Paused, player.state.value)

        player.release()
    }

    @Test
    fun `seek updates position`() = runTest {
        val player = FakeMediaPlayer()
        player.load(fakeMedia())

        val target = PlayerPosition(3.seconds)
        val result = player.seek(target)
        assertIs<PlayerResult.Success<Unit>>(result)

        val events = player.events
            .filterIsInstance<PlayerEvent.PositionChanged>()
            .take(1)
            .toList()
        assertEquals(3.seconds, events.last().position.position)

        player.release()
    }

    @Test
    fun `stop transitions to Stopped`() = runTest {
        val player = FakeMediaPlayer(duration = 10.seconds)
        player.load(fakeMedia())
        player.play()

        val result = player.stop()
        assertIs<PlayerResult.Success<Unit>>(result)
        assertEquals(PlayerState.Stopped, player.state.value)

        player.release()
    }

    @Test
    fun `release transitions to Released`() = runTest {
        val player = FakeMediaPlayer()
        player.load(fakeMedia())

        val result = player.release()
        assertIs<PlayerResult.Success<Unit>>(result)
        assertEquals(PlayerState.Released, player.state.value)
    }

    @Test
    fun `load after release returns error`() = runTest {
        val player = FakeMediaPlayer()
        player.load(fakeMedia())
        player.release()

        val result = player.load(fakeMedia())
        assertIs<PlayerResult.Failure>(result)
        assertEquals("Cannot load: player is released", result.error.message)
    }

    @Test
    fun `triggerErrorOnNextLoad causes load to fail`() = runTest {
        val player = FakeMediaPlayer()
        val error = PlayerError.MediaLoadFailed("simulated load failure")
        player.triggerErrorOnNextLoad(error)

        val result = player.load(fakeMedia())
        assertIs<PlayerResult.Failure>(result)
        assertEquals(PlayerState.Error, player.state.value)
        assertEquals("simulated load failure", result.error.message)
    }

    @Test
    fun `triggerFatalError emits error event and transitions to Error`() = runTest {
        val player = FakeMediaPlayer()
        player.load(fakeMedia())

        val error = PlayerError.PlaybackFailed("simulated playback failure")
        player.triggerFatalError(error)

        assertEquals(PlayerState.Error, player.state.value)

        val events = player.events
            .filterIsInstance<PlayerEvent.ErrorOccurred>()
            .take(1)
            .toList()
        assertEquals("simulated playback failure", events.last().error.message)

        player.release()
    }

    @Test
    fun `play from Idle returns error`() = runTest {
        val player = FakeMediaPlayer()

        val result = player.play()
        assertIs<PlayerResult.Failure>(result)
    }

    @Test
    fun `pause from Ready returns error`() = runTest {
        val player = FakeMediaPlayer()
        player.load(fakeMedia())

        val result = player.pause()
        assertIs<PlayerResult.Failure>(result)

        player.release()
    }

    @Test
    fun `selectAudioTrack changes selection`() = runTest {
        val player = FakeMediaPlayer()
        player.load(fakeMedia())

        player.selectAudioTrack("a2")

        val tracksEvents = player.events
            .filterIsInstance<PlayerEvent.TracksChanged>()
            .take(2)
            .toList()
        assertEquals("a2", tracksEvents.last().selected.audioTrackId)

        player.release()
    }

    @Test
    fun `selectSubtitleTrack with null turns off subtitles`() = runTest {
        val player = FakeMediaPlayer()
        player.load(fakeMedia())

        player.selectSubtitleTrack(null)

        val tracksEvents = player.events
            .filterIsInstance<PlayerEvent.TracksChanged>()
            .take(2)
            .toList()
        assertEquals(null, tracksEvents.last().selected.subtitleTrackId)

        player.release()
    }

    @Test
    fun `bindSurface returns fake handle`() = runTest {
        val player = FakeMediaPlayer()
        player.load(fakeMedia())

        val result = player.bindSurface(
            me.paxton.yanamix.videoplayer.api.PlayerSurfaceRequest(
                surface = object : me.paxton.yanamix.videoplayer.api.PlayerSurface {}
            )
        )
        assertIs<PlayerResult.Success<*>>(result)

        player.release()
    }

    @Test
    fun `playback completes at end of duration`() = runTest {
        val player = FakeMediaPlayer(duration = 1.seconds)
        player.load(fakeMedia())
        player.play()

        // Replay buffer has all events; look for PlaybackCompleted
        val completed = player.events.first { it is PlayerEvent.PlaybackCompleted }
        assertTrue(completed is PlayerEvent.PlaybackCompleted)

        player.release()
    }

    @Test
    fun `setPlaybackSpeed succeeds`() = runTest {
        val player = FakeMediaPlayer()
        player.load(fakeMedia())

        val result = player.setPlaybackSpeed(
            me.paxton.yanamix.videoplayer.api.PlaybackSpeed(2.0f)
        )
        assertIs<PlayerResult.Success<Unit>>(result)

        player.release()
    }
}
