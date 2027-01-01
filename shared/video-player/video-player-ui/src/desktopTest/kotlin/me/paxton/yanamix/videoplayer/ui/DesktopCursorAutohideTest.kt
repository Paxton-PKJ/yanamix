package me.paxton.yanamix.videoplayer.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import java.awt.Cursor
import java.awt.HeadlessException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertSame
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
import me.paxton.yanamix.videoplayer.api.SelectedTrackState

@OptIn(ExperimentalTestApi::class)
class DesktopCursorAutohideTest {

    @Test
    fun headlessSafeCursorFallsBackToDefaultWithoutThrowing() {
        val headlessIcon = createHeadlessSafeHiddenPointerIcon(
            isHeadless = { true },
            createBlankCursor = { error("must not invoke AWT Toolkit in headless mode") },
        )
        assertSame(PointerIcon.Default, headlessIcon)

        val fallbackOnException = createHeadlessSafeHiddenPointerIcon(
            isHeadless = { false },
            createBlankCursor = { throw HeadlessException("headless") },
        )
        assertSame(PointerIcon.Default, fallbackOnException)

        val customCursor = Cursor(Cursor.CROSSHAIR_CURSOR)
        val nonHeadlessIcon = createHeadlessSafeHiddenPointerIcon(
            isHeadless = { false },
            createBlankCursor = { customCursor },
        )
        assertNotEquals(PointerIcon.Default, nonHeadlessIcon)
    }

    @Test
    fun desktopSurfaceHidesCursorWhenOverlayHidesDuringPlayingAndRestoresOnMovePauseOrDispose() = runComposeUiTest {
        val blankSentinel = PointerIcon(Cursor(Cursor.CROSSHAIR_CURSOR))
        var observedIcon: PointerIcon = PointerIcon.Default
        val player = CursorTestMediaPlayer(PlayerState.Playing)
        var state by mutableStateOf<PlayerState>(PlayerState.Playing)
        var mounted by mutableStateOf(true)
        val pageLock = PlayerPageLockState()

        setContent {
            CompositionLocalProvider(
                LocalInputProfile provides InputProfile.Pointer,
                LocalDesktopHiddenPointerIcon provides blankSentinel,
                LocalDesktopPointerIconObserver provides { observedIcon = it },
            ) {
                Box(Modifier.size(width = 900.dp, height = 600.dp).testTag("surface-root")) {
                    if (mounted) {
                        PlatformPlayerSurfaceContent(
                            player = player,
                            media = sampleMedia(),
                            state = state,
                            positionProvider = { PlayerPosition(0.seconds, 120.seconds) },
                            buffering = PlayerBufferingState(isBuffering = false),
                            tracks = PlayerTracks(),
                            selected = SelectedTrackState(),
                            commandError = null,
                            hasRenderedFirstFrame = true,
                            onSurfaceError = {},
                            onExit = {},
                            onPlayPause = {},
                            onSeek = {},
                            onStop = {},
                            onVideoSelected = {},
                            onAudioSelected = {},
                            onSubtitleSelected = {},
                            onSourceSelected = {},
                            onToggleStats = null,
                            isFullscreen = false,
                            onToggleFullscreen = null,
                            logoUrl = null,
                            episodeLabel = null,
                            showEpisodeNavigation = false,
                            onPlayPrevious = null,
                            onPlayNext = null,
                            episodeContext = null,
                            onPlayEpisode = null,
                            danmakuContent = null,
                            danmakuPanelContent = null,
                            danmakuIconState = PlayerDanmakuIconState.Disabled,
                            interactionOptions = PlayerOverlayInteractionOptions(),
                            seekPreviewImageUrl = null,
                            speedBoost = null,
                            batteryPercent = null,
                            currentSpeed = PlaybackSpeed(1.0f),
                            onSpeedSelected = null,
                            onScreenshot = null,
                            screenshotEnabled = false,
                            pageLock = pageLock,
                            onRequestLock = null,
                            desktopVolumeState = null,
                            onDesktopVolumeChange = null,
                            onDesktopMuteToggle = null,
                            videoEnhancementMode = null,
                            onVideoEnhancementModeSelected = null,
                            videoSurface = { _, _ -> },
                        )
                    }
                }
            }
        }

        // Initially visible -> Default cursor.
        waitForIdle()
        assertEquals(PointerIcon.Default, observedIcon)

        // Advance past 3s auto-hide + 300ms fade -> Hidden during Playing -> blank cursor.
        mainClock.advanceTimeBy(OverlayAutoHideDelay.inWholeMilliseconds + OverlayFadeDuration.inWholeMilliseconds + 100L)
        waitForIdle()
        assertEquals(blankSentinel, observedIcon)

        // Mouse move reveals controls -> restores Default cursor.
        onNodeWithTag("surface-root").performMouseInput {
            enter(Offset(80f, 80f))
            moveTo(Offset(100f, 100f))
        }
        waitForIdle()
        assertEquals(PointerIcon.Default, observedIcon)

        // Hide again during Playing.
        mainClock.advanceTimeBy(OverlayAutoHideDelay.inWholeMilliseconds + OverlayFadeDuration.inWholeMilliseconds + 100L)
        waitForIdle()
        assertEquals(blankSentinel, observedIcon)

        // Leaving Playing (Paused) restores Default cursor immediately.
        state = PlayerState.Paused
        waitForIdle()
        assertEquals(PointerIcon.Default, observedIcon)

        // Resume Playing, hide again, then dispose -> restores Default cursor on dispose.
        state = PlayerState.Playing
        waitForIdle()
        mainClock.advanceTimeBy(OverlayAutoHideDelay.inWholeMilliseconds + OverlayFadeDuration.inWholeMilliseconds + 100L)
        waitForIdle()
        assertEquals(blankSentinel, observedIcon)

        mounted = false
        waitForIdle()
        assertEquals(PointerIcon.Default, observedIcon)
    }

    @Test
    fun pageLockOverlayHidesCursorWhenUnlockButtonAutoHidesDuringPlaying() = runComposeUiTest {
        val blankSentinel = PointerIcon(Cursor(Cursor.CROSSHAIR_CURSOR))
        var observedIcon: PointerIcon = PointerIcon.Default
        val lockState = PlayerPageLockState().apply { lock() }
        var isPlaying by mutableStateOf(true)

        setContent {
            CompositionLocalProvider(
                LocalInputProfile provides InputProfile.Pointer,
                LocalDesktopHiddenPointerIcon provides blankSentinel,
                LocalDesktopPointerIconObserver provides { observedIcon = it },
            ) {
                Box(Modifier.size(width = 900.dp, height = 600.dp).testTag("lock-root")) {
                    PlayerPageLockOverlay(
                        onUnlock = {},
                        lockState = lockState,
                        hideCursorWhenHidden = isPlaying,
                    )
                }
            }
        }

        waitForIdle()
        assertEquals(PointerIcon.Default, observedIcon)

        mainClock.advanceTimeBy(OverlayAutoHideDelay.inWholeMilliseconds + OverlayFadeDuration.inWholeMilliseconds + 100L)
        waitForIdle()
        assertEquals(OverlayVisibilityState.Hidden, lockState.overlayVisibilityState)
        assertEquals(blankSentinel, observedIcon)

        // Pointer move wakes lock overlay and restores cursor.
        onNodeWithTag("lock-root").performMouseInput { moveTo(Offset(120f, 120f)) }
        waitForIdle()
        assertEquals(OverlayVisibilityState.Visible, lockState.overlayVisibilityState)
        assertEquals(PointerIcon.Default, observedIcon)

        // Hide again, then pause -> cursor restores even while lock button stays hidden.
        mainClock.advanceTimeBy(OverlayAutoHideDelay.inWholeMilliseconds + OverlayFadeDuration.inWholeMilliseconds + 100L)
        waitForIdle()
        assertEquals(blankSentinel, observedIcon)

        isPlaying = false
        waitForIdle()
        assertEquals(PointerIcon.Default, observedIcon)
    }

    private fun sampleMedia(): PlayerMedia = PlayerMedia(
        id = "ep-cursor",
        title = "Cursor Test",
        sources = listOf(PlayerMediaSource(id = "s1", uri = "https://example.com/v.mkv")),
    )
}

private class CursorTestMediaPlayer(initialState: PlayerState) : MediaPlayer {
    private val mutableState = MutableStateFlow(initialState)
    override val state: StateFlow<PlayerState> = mutableState.asStateFlow()
    override val events: Flow<PlayerEvent> = emptyFlow()
    override val capabilities: PlayerCapabilities = PlayerCapabilities()

    fun setState(next: PlayerState) {
        mutableState.value = next
    }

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
        PlayerResult.Success(PlayerSurfaceHandle("cursor-surface"))
    override suspend fun unbindSurface(handle: PlayerSurfaceHandle): PlayerResult<Unit> = PlayerResult.Success(Unit)
    override suspend fun release(): PlayerResult<Unit> = PlayerResult.Success(Unit)
}
