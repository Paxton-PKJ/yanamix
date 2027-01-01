package me.paxton.yanamix.videoplayer.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import me.paxton.yanamix.ui.adaptive.InputProfile
import me.paxton.yanamix.ui.adaptive.LocalInputProfile
import me.paxton.yanamix.videoplayer.api.MediaPlayer
import me.paxton.yanamix.videoplayer.api.PlaybackSpeed
import me.paxton.yanamix.videoplayer.api.PlayerBufferingState
import me.paxton.yanamix.videoplayer.api.PlayerCapabilities
import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerResult
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceHandle
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceRequest
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.PlayerVolumeState
import me.paxton.yanamix.videoplayer.api.PlayerVolumeSupport
import me.paxton.yanamix.videoplayer.api.SelectedTrackState

@OptIn(ExperimentalTestApi::class)
class PlayerOverlayVolumeControlsTest {
    private val muteLabel = "静音"
    private val unmuteLabel = "取消静音"
    private val volumeLabel = "音量"

    @Test
    fun pointerProfileWithVolumeSupportRendersMuteToggleAndVolumeSlider() = runComposeUiTest {
        val player = FakeVolumeCapablePlayer(PlayerVolumeState(volumePercent = 80, isMuted = false))
        var persistedMuted: Boolean? = null

        setContent {
            CompositionLocalProvider(LocalInputProfile provides InputProfile.Pointer) {
                Box(Modifier.size(width = 1000.dp, height = 600.dp)) {
                    VideoPlayerUi(
                        player = player,
                        media = sampleMedia(),
                        onExit = {},
                        pageLock = PlayerPageLockState(),
                        onMutedChanged = { persistedMuted = it },
                    )
                }
            }
        }

        onNodeWithContentDescription(muteLabel).assertExists()
        onNodeWithContentDescription(volumeLabel).assertExists()

        onNodeWithContentDescription(muteLabel).performClick()
        waitForIdle()

        assertTrue(player.volumeState.value.isMuted)
        assertEquals(true, persistedMuted)
        onNodeWithContentDescription(unmuteLabel).assertExists()
    }

    @Test
    fun omitsVolumeControlsWhenPlayerDoesNotImplementVolumeSupport() = runComposeUiTest {
        val player = FakeNonVolumePlayer()

        setContent {
            CompositionLocalProvider(LocalInputProfile provides InputProfile.Pointer) {
                Box(Modifier.size(width = 1000.dp, height = 600.dp)) {
                    VideoPlayerUi(
                        player = player,
                        media = sampleMedia(),
                        onExit = {},
                        pageLock = PlayerPageLockState(),
                    )
                }
            }
        }

        onNodeWithContentDescription(muteLabel).assertDoesNotExist()
        onNodeWithContentDescription(unmuteLabel).assertDoesNotExist()
        onNodeWithContentDescription(volumeLabel).assertDoesNotExist()
    }

    @Test
    fun omitsDesktopVolumeControlsOnTouchAndRemoteInputProfiles() = runComposeUiTest {
        var profile by mutableStateOf(InputProfile.Touch)
        setContent {
            CompositionLocalProvider(LocalInputProfile provides profile) {
                OverlayHarness(
                    volumeState = PlayerVolumeState(volumePercent = 70, isMuted = false),
                    onVolumeChange = {},
                    onMuteToggle = {},
                )
            }
        }

        onNodeWithContentDescription(muteLabel).assertDoesNotExist()
        onNodeWithContentDescription(volumeLabel).assertDoesNotExist()

        profile = InputProfile.Remote
        waitForIdle()

        onNodeWithContentDescription(muteLabel).assertDoesNotExist()
        onNodeWithContentDescription(volumeLabel).assertDoesNotExist()
    }

    @Test
    fun pointerProfileWithDesktopVolumeDoesNotRenderDuplicatePopoverVolumeEntry() = runComposeUiTest {
        var profile by mutableStateOf(InputProfile.Pointer)
        setContent {
            CompositionLocalProvider(LocalInputProfile provides profile) {
                Box(Modifier.background(Color.Black).size(width = 1000.dp, height = 600.dp)) {
                    PlayerOverlayContent(
                        state = PlayerState.Paused,
                        positionProvider = { PlayerPosition(10.seconds, 100.seconds) },
                        buffering = PlayerBufferingState(isBuffering = false),
                        tracks = PlayerTracks(),
                        selected = SelectedTrackState(),
                        sources = emptyList(),
                        commandError = null,
                        onPlayPause = {},
                        onSeek = {},
                        onStop = {},
                        onExit = {},
                        onVideoSelected = {},
                        onAudioSelected = {},
                        onSubtitleSelected = {},
                        onSourceSelected = {},
                        pageLock = PlayerPageLockState(),
                        desktopVolumeState = PlayerVolumeState(volumePercent = 70, isMuted = false),
                        onDesktopVolumeChange = {},
                        onDesktopMuteToggle = {},
                        volumeFraction = 0.7f,
                        onVolumeChange = {},
                        brightnessFraction = 0.5f,
                        onBrightnessChange = {},
                    )
                }
            }
        }

        // On Pointer with desktop volume support, only the inline slider + mute toggle appear (single volume entry).
        onNodeWithContentDescription(muteLabel).assertExists()
        onNodeWithContentDescription(volumeLabel).assertExists()
        onNodeWithContentDescription("亮度").assertExists()

        // On Touch, desktop inline volume is omitted and the #122 volume/brightness popovers remain available.
        profile = InputProfile.Touch
        waitForIdle()
        onNodeWithContentDescription(muteLabel).assertDoesNotExist()
        onNodeWithContentDescription(volumeLabel).assertExists()
        onNodeWithContentDescription("亮度").assertExists()
    }

    @Test
    fun draggingVolumeSliderUpdatesVolumeAndPausesOverlayAutoHide() = runComposeUiTest {
        var volumeState by mutableStateOf(PlayerVolumeState(volumePercent = 50, isMuted = false))
        val reportedVolumes = mutableListOf<Int>()
        var latestVisibility: OverlayVisibilityState = OverlayVisibilityState.Visible

        setContent {
            CompositionLocalProvider(LocalInputProfile provides InputProfile.Pointer) {
                OverlayHarness(
                    state = PlayerState.Playing,
                    volumeState = volumeState,
                    onVolumeChange = { next ->
                        reportedVolumes += next
                        volumeState = volumeState.copy(volumePercent = next)
                    },
                    onMuteToggle = {},
                    onOverlayVisibilityChanged = { latestVisibility = it },
                )
            }
        }

        waitForIdle()
        assertEquals(OverlayVisibilityState.Visible, latestVisibility)

        // Start dragging the volume slider without releasing.
        onNodeWithContentDescription(volumeLabel).performTouchInput {
            down(center)
            moveBy(Offset(x = 24f, y = 0f))
        }
        waitForIdle()
        assertTrue(reportedVolumes.isNotEmpty(), "Expected slider drag to emit volume updates")

        // Advance past normal auto-hide delay while still holding the slider -> overlay must stay visible.
        mainClock.advanceTimeBy(OverlayAutoHideDelay.inWholeMilliseconds + OverlayFadeDuration.inWholeMilliseconds + 500L)
        waitForIdle()
        assertEquals(OverlayVisibilityState.Visible, latestVisibility)

        // Release slider -> auto-hide resumes and hides the overlay after delay.
        onNodeWithContentDescription(volumeLabel).performTouchInput { up() }
        waitForIdle()
        mainClock.advanceTimeBy(OverlayAutoHideDelay.inWholeMilliseconds + OverlayFadeDuration.inWholeMilliseconds + 200L)
        waitForIdle()
        assertEquals(OverlayVisibilityState.Hidden, latestVisibility)
    }

    @Composable
    private fun OverlayHarness(
        state: PlayerState = PlayerState.Paused,
        volumeState: PlayerVolumeState?,
        onVolumeChange: ((Int) -> Unit)?,
        onMuteToggle: (() -> Unit)?,
        onOverlayVisibilityChanged: ((OverlayVisibilityState) -> Unit)? = null,
    ) {
        Box(Modifier.background(Color.Black).size(width = 1000.dp, height = 600.dp)) {
            PlayerOverlayContent(
                state = state,
                positionProvider = { PlayerPosition(10.seconds, 100.seconds) },
                buffering = PlayerBufferingState(isBuffering = false),
                tracks = PlayerTracks(),
                selected = SelectedTrackState(),
                sources = emptyList(),
                commandError = null,
                onPlayPause = {},
                onSeek = {},
                onStop = {},
                onExit = {},
                onVideoSelected = {},
                onAudioSelected = {},
                onSubtitleSelected = {},
                onSourceSelected = {},
                pageLock = PlayerPageLockState(),
                desktopVolumeState = volumeState,
                onDesktopVolumeChange = onVolumeChange,
                onDesktopMuteToggle = onMuteToggle,
                onVisibilityStateChange = onOverlayVisibilityChanged,
            )
        }
    }

    private fun sampleMedia(): PlayerMedia = PlayerMedia(
        id = "ep-ui-vol",
        title = "UI Volume Test",
        sources = listOf(PlayerMediaSource(id = "s1", uri = "https://example.com/v.mkv")),
    )
}

private open class FakeNonVolumePlayer(
    initialState: PlayerState = PlayerState.Paused,
) : MediaPlayer {
    protected val mutableState = MutableStateFlow(initialState)
    override val state: StateFlow<PlayerState> = mutableState.asStateFlow()
    override val events: Flow<PlayerEvent> = emptyFlow()
    override val capabilities: PlayerCapabilities = PlayerCapabilities()

    override suspend fun load(media: PlayerMedia, startPosition: PlayerPosition?): PlayerResult<Unit> =
        PlayerResult.Success(Unit)
    override suspend fun play(): PlayerResult<Unit> = PlayerResult.Success(Unit)
    override suspend fun pause(): PlayerResult<Unit> = PlayerResult.Success(Unit)
    override suspend fun stop(): PlayerResult<Unit> = PlayerResult.Success(Unit)
    override suspend fun seek(position: PlayerPosition): PlayerResult<Unit> = PlayerResult.Success(Unit)
    override suspend fun selectAudioTrack(trackId: String): PlayerResult<Unit> = PlayerResult.Success(Unit)
    override suspend fun selectSubtitleTrack(trackId: String?): PlayerResult<Unit> = PlayerResult.Success(Unit)
    override suspend fun selectVideoTrack(trackId: String): PlayerResult<Unit> = PlayerResult.Success(Unit)
    override suspend fun selectSource(sourceId: String): PlayerResult<Unit> = PlayerResult.Success(Unit)
    override suspend fun setPlaybackSpeed(speed: PlaybackSpeed): PlayerResult<Unit> = PlayerResult.Success(Unit)
    override suspend fun toggleStatsOverlay(): PlayerResult<Unit> = PlayerResult.Success(Unit)
    override suspend fun bindSurface(request: PlayerSurfaceRequest): PlayerResult<PlayerSurfaceHandle> =
        PlayerResult.Success(PlayerSurfaceHandle("fake-surface"))
    override suspend fun unbindSurface(handle: PlayerSurfaceHandle): PlayerResult<Unit> = PlayerResult.Success(Unit)
    override suspend fun release(): PlayerResult<Unit> = PlayerResult.Success(Unit)
}

private class FakeVolumeCapablePlayer(
    initialVolume: PlayerVolumeState,
    initialState: PlayerState = PlayerState.Paused,
) : FakeNonVolumePlayer(initialState), PlayerVolumeSupport {
    private val _volumeState = MutableStateFlow(initialVolume)
    override val volumeState: StateFlow<PlayerVolumeState> = _volumeState.asStateFlow()

    override suspend fun setVolumePercent(percent: Int): PlayerResult<Unit> {
        _volumeState.value = _volumeState.value.copy(volumePercent = percent.coerceIn(0, 100))
        return PlayerResult.Success(Unit)
    }

    override suspend fun setMuted(muted: Boolean): PlayerResult<Unit> {
        _volumeState.value = _volumeState.value.copy(isMuted = muted)
        return PlayerResult.Success(Unit)
    }
}
