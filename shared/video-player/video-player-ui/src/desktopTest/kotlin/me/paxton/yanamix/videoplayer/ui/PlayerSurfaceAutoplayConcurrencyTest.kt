package me.paxton.yanamix.videoplayer.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.runComposeUiTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import me.paxton.yanamix.videoplayer.api.MediaPlayer
import me.paxton.yanamix.videoplayer.api.PlayerCapabilities
import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerRenderPath
import me.paxton.yanamix.videoplayer.api.PlayerResult
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceCapabilities
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceHandle
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceHost
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceRequest
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.PlayerVideoTrack
import me.paxton.yanamix.videoplayer.api.PlaybackSpeed
import me.paxton.yanamix.videoplayer.backend.fake.FakeMediaPlayer

/**
 * 验证 [VideoPlayerUi] 的 `SurfaceChanged` 自动起播是异步派发的：当 `player.play()` 挂起时，
 * `player.events.collect` 不得被阻塞，仍能持续消费后续事件（如 `PositionChanged` / `SpeedChanged`）。
 */
@OptIn(ExperimentalTestApi::class)
class PlayerSurfaceAutoplayConcurrencyTest {
    @Test
    fun surfaceChangedDispatchesPlayAsynchronouslyWithoutBlockingEventCollection() = runComposeUiTest {
        val playGate = CompletableDeferred<Unit>()
        val player = GatedPlayMediaPlayer(playGate)
        val lock = PlayerPageLockState()

        setContent {
            MaterialTheme {
                VideoPlayerUi(
                    player = player,
                    media = sampleMedia(),
                    onExit = {},
                    pageLock = lock,
                )
            }
        }
        waitUntil { player.playStarted }

        // play() 仍在挂起：连发超过 32 条事件（含一条 PositionChanged 更新到 01:23），收集器必须持续消费不卡死。
        repeat(35) { index ->
            player.emitEvent(PlayerEvent.PositionChanged(PlayerPosition((index + 1).seconds, 300.seconds)))
        }
        player.emitEvent(PlayerEvent.PositionChanged(PlayerPosition(83.seconds, 300.seconds)))
        waitForIdle()

        assertEquals(1, player.playCalls, "重复事件不得重复触发 SurfaceChanged 自动起播")
        onNodeWithText("01:23", substring = true).assertExists(
            "play() 挂起期间，UI 事件收集器仍应持续消费后续 PositionChanged 事件",
        )

        playGate.complete(Unit)
        waitForIdle()
    }

    private fun sampleMedia(): PlayerMedia = PlayerMedia(
        id = "m1",
        title = "Sample",
        duration = 300.seconds,
        sources = listOf(PlayerMediaSource("src-1", "fake://m1")),
        tracks = PlayerTracks(video = listOf(PlayerVideoTrack("v1", "h264", width = 640, height = 360))),
    )

    private class GatedPlayMediaPlayer(
        private val playGate: CompletableDeferred<Unit>,
        private val delegate: FakeMediaPlayer = FakeMediaPlayer(),
    ) : MediaPlayer by delegate {
        private val _state = MutableStateFlow(PlayerState.Ready)
        override val state: StateFlow<PlayerState> = _state.asStateFlow()

        private val _events = MutableSharedFlow<PlayerEvent>(replay = 32, extraBufferCapacity = Int.MAX_VALUE)
        override val events: Flow<PlayerEvent> = _events.asSharedFlow()

        override val capabilities = PlayerCapabilities(
            supportsSurfaceBinding = true,
            surfaceCapabilities = PlayerSurfaceCapabilities(
                supportedHosts = setOf(PlayerSurfaceHost.DesktopComposeCanvas),
                renderPaths = setOf(PlayerRenderPath.ComposeCanvas),
            ),
        )

        var playStarted = false
        var playCalls = 0

        override suspend fun bindSurface(request: PlayerSurfaceRequest): PlayerResult<PlayerSurfaceHandle> {
            val handle = PlayerSurfaceHandle("test-surface")
            _events.tryEmit(PlayerEvent.SurfaceChanged(handle))
            return PlayerResult.Success(handle)
        }

        override suspend fun play(): PlayerResult<Unit> {
            playCalls++
            playStarted = true
            playGate.await()
            return PlayerResult.Success(Unit)
        }

        override suspend fun setPlaybackSpeed(speed: PlaybackSpeed): PlayerResult<Unit> =
            PlayerResult.Success(Unit)

        fun emitEvent(event: PlayerEvent) {
            check(_events.tryEmit(event))
        }
    }
}
