package me.paxton.yanamix.videoplayer.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import me.paxton.yanamix.ui.adaptive.InputProfile
import me.paxton.yanamix.ui.adaptive.LocalInputProfile
import me.paxton.yanamix.videoplayer.api.PlaybackSpeed
import me.paxton.yanamix.videoplayer.api.PlayerBufferingState
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.SelectedTrackState

@OptIn(ExperimentalTestApi::class)
class PlayerOverlayAccessibleControlsTest {
    private val playLabel = "播放"
    private val skipBackLabel = "快退 10 秒"
    private val skipForwardLabel = "快进 10 秒"
    private val volumeLabel = "音量"
    private val increaseVolumeLabel = "提高音量"
    private val decreaseVolumeLabel = "降低音量"
    private val muteVolumeLabel = "静音"
    private val unmuteVolumeLabel = "取消静音"
    private val brightnessLabel = "亮度"
    private val increaseBrightnessLabel = "提高亮度"
    private val resetBrightnessLabel = "重置亮度"
    private val playbackSpeedLabel = "播放倍速"
    private val increaseSpeedLabel = "加快倍速"
    private val decreaseSpeedLabel = "减慢倍速"
    private val speedBoostLabel = "倍速加速"
    private val speedBoostOnLabel = "已开启"
    private val speedBoostOffLabel = "已关闭"
    private val speedSelectedLabel = "已选中"
    private val speedUnselectedLabel = "未选中"

    @Test
    fun skipButtonsSeekBackwardAndForwardWithClamping() {
        var position by mutableStateOf(PlayerPosition(position = 5.seconds, duration = 100.seconds))
        val seeks = mutableListOf<Duration>()

        runComposeUiTest {
            setContent {
                Box(Modifier.background(Color.Black).size(width = 960.dp, height = 600.dp)) {
                    PlayerOverlayContent(
                        state = PlayerState.Paused,
                        positionProvider = { position },
                        buffering = PlayerBufferingState(isBuffering = false),
                        tracks = PlayerTracks(),
                        selected = SelectedTrackState(),
                        sources = emptyList(),
                        commandError = null,
                        onPlayPause = {},
                        onSeek = { seeks += it },
                        onStop = {},
                        onExit = {},
                        onVideoSelected = {},
                        onAudioSelected = {},
                        onSubtitleSelected = {},
                        onSourceSelected = {},
                        pageLock = PlayerPageLockState(),
                    )
                }
            }

            onNodeWithContentDescription(skipBackLabel).assertIsEnabled().performClick()
            waitForIdle()
            assertEquals(listOf(Duration.ZERO), seeks)

            position = PlayerPosition(position = 95.seconds, duration = 100.seconds)
            waitForIdle()
            onNodeWithContentDescription(skipForwardLabel).assertIsEnabled().performClick()
            waitForIdle()
            assertEquals(listOf(Duration.ZERO, 100.seconds), seeks)

            position = PlayerPosition(position = 20.seconds, duration = null)
            waitForIdle()
            onNodeWithContentDescription(skipBackLabel).assertIsNotEnabled()
            onNodeWithContentDescription(skipForwardLabel).assertIsNotEnabled()
        }
    }

    @Test
    fun volumeAndBrightnessPopoversRenderOnPointerProfileAndAdjustLevels() {
        var volume by mutableFloatStateOf(0.5f)
        var brightness by mutableFloatStateOf(0.4f)

        runComposeUiTest {
            setContent {
                CompositionLocalProvider(LocalInputProfile provides InputProfile.Pointer) {
                    Box(Modifier.background(Color.Black).size(width = 960.dp, height = 600.dp)) {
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
                            volumeFraction = volume,
                            onVolumeChange = { volume = it },
                            brightnessFraction = brightness,
                            onBrightnessChange = { brightness = it },
                            pageLock = PlayerPageLockState(),
                        )
                    }
                }
            }

            onNodeWithContentDescription(volumeLabel).assertExists().performClick()
            waitForIdle()
            onNodeWithText("50%").assertExists()

            onNodeWithContentDescription(increaseVolumeLabel).performClick()
            waitForIdle()
            assertEquals(0.6f, volume)
            onNodeWithText("60%").assertExists()

            onNodeWithContentDescription(decreaseVolumeLabel).performClick()
            waitForIdle()
            assertEquals(0.5f, volume)

            onNodeWithText(muteVolumeLabel).performClick()
            waitForIdle()
            assertEquals(0f, volume)
            onNodeWithText("0%").assertExists()

            onNodeWithText(unmuteVolumeLabel).performClick()
            waitForIdle()
            assertEquals(0.5f, volume)

            // Dismiss volume popup before opening brightness popover.
            onNode(
                hasContentDescription(volumeLabel) and
                    SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button),
            ).performClick()
            waitForIdle()

            onNodeWithContentDescription(brightnessLabel).assertExists().performClick()
            waitForIdle()
            onNodeWithText("40%").assertExists()

            onNodeWithContentDescription(increaseBrightnessLabel).performClick()
            waitForIdle()
            assertEquals(0.5f, brightness)

            onNodeWithContentDescription(increaseBrightnessLabel).performClick()
            waitForIdle()
            assertEquals(0.6f, brightness)

            onNodeWithText(resetBrightnessLabel).performClick()
            waitForIdle()
            assertEquals(PlayerDefaultBrightness, brightness)
        }
    }

    @Test
    fun volumeAndBrightnessTriggersHideWhenCallbacksAreNull() {
        runComposeUiTest {
            setContent {
                Box(Modifier.background(Color.Black).size(width = 960.dp, height = 600.dp)) {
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
                    )
                }
            }

            onNodeWithContentDescription(volumeLabel).assertDoesNotExist()
            onNodeWithContentDescription(brightnessLabel).assertDoesNotExist()
            onNodeWithContentDescription(speedBoostLabel).assertDoesNotExist()
        }
    }

    @Test
    fun speedControlsExposeButtonRoleStateDescriptionAndBoostToggle() {
        var speed by mutableStateOf(PlaybackSpeed.Normal)
        val boostStarts = mutableListOf<Float>()
        var boostEnds = 0

        runComposeUiTest {
            setContent {
                Box(Modifier.background(Color.Black).size(width = 960.dp, height = 600.dp)) {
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
                        currentSpeed = speed,
                        onSpeedSelected = { speed = PlaybackSpeed(it) },
                        speedBoost = PlayerSpeedBoostController(
                            onStart = { boostStarts += it },
                            onAdjust = {},
                            onEnd = { boostEnds++ },
                        ),
                        pageLock = PlayerPageLockState(),
                    )
                }
            }

            val buttonRole = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
            val state1x = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "1.00×")

            onNodeWithContentDescription(increaseSpeedLabel).assert(buttonRole).assert(state1x)
            onNodeWithContentDescription(playbackSpeedLabel).assert(buttonRole).assert(state1x)
            onNodeWithContentDescription(decreaseSpeedLabel).assert(buttonRole).assert(state1x)

            onNodeWithContentDescription(speedBoostLabel)
                .assert(buttonRole)
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, speedBoostOffLabel))
                .performClick()
            waitForIdle()
            assertEquals(listOf(2.0f), boostStarts)
            onNodeWithContentDescription(speedBoostLabel)
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, speedBoostOnLabel))
                .performClick()
            waitForIdle()
            assertEquals(1, boostEnds)

            onNodeWithContentDescription(playbackSpeedLabel).performClick()
            waitForIdle()
            onNodeWithContentDescription("$playbackSpeedLabel 1.00×")
                .assert(buttonRole)
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, speedSelectedLabel))
            onNodeWithContentDescription("$playbackSpeedLabel 1.25×")
                .assert(buttonRole)
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, speedUnselectedLabel))
        }
    }

    @Test
    fun keyboardShortcutsOperateControlsWakeOverlayAndRespectMenusAndLock() {
        var position by mutableStateOf(PlayerPosition(30.seconds, 100.seconds))
        var volume by mutableFloatStateOf(0.5f)
        var speed by mutableStateOf(PlaybackSpeed.Normal)
        val seeks = mutableListOf<Duration>()
        val boostStarts = mutableListOf<Float>()
        var boostEnds = 0
        val lockState = PlayerPageLockState()
        val focusRequester = FocusRequester()

        runComposeUiTest {
            mainClock.autoAdvance = false
            setContent {
                Box(Modifier.background(Color.Black).size(width = 960.dp, height = 600.dp)) {
                    PlayerOverlayContent(
                        state = PlayerState.Playing,
                        positionProvider = { position },
                        buffering = PlayerBufferingState(isBuffering = false),
                        tracks = PlayerTracks(),
                        selected = SelectedTrackState(),
                        sources = emptyList(),
                        commandError = null,
                        onPlayPause = {},
                        onSeek = { target ->
                            seeks += target
                            position = position.copy(position = target)
                        },
                        onStop = {},
                        onExit = {},
                        onVideoSelected = {},
                        onAudioSelected = {},
                        onSubtitleSelected = {},
                        onSourceSelected = {},
                        volumeFraction = volume,
                        onVolumeChange = { volume = it },
                        currentSpeed = speed,
                        onSpeedSelected = { speed = PlaybackSpeed(it) },
                        speedBoost = PlayerSpeedBoostController(
                            onStart = { boostStarts += it },
                            onAdjust = {},
                            onEnd = { boostEnds++ },
                        ),
                        pageLock = lockState,
                        modifier = Modifier
                            .testTag("player_overlay_root")
                            .focusRequester(focusRequester),
                    )
                }
            }

            runOnUiThread { focusRequester.requestFocus() }
            waitForIdle()

            // Let overlay auto-hide while playing, then wake it via keyboard seek shortcut.
            mainClock.advanceTimeBy((OverlayAutoHideDelay + OverlayFadeDuration + 1.seconds).inWholeMilliseconds)
            waitForIdle()
            onNodeWithContentDescription(skipForwardLabel).assertDoesNotExist()

            onNodeWithTag("player_overlay_root").performKeyInput { pressKey(Key.DirectionRight) }
            waitForIdle()
            assertEquals(listOf(40.seconds), seeks)
            onNodeWithContentDescription(skipForwardLabel).assertExists()

            onNodeWithTag("player_overlay_root").performKeyInput { pressKey(Key.DirectionLeft) }
            waitForIdle()
            assertEquals(listOf(40.seconds, 30.seconds), seeks)

            onNodeWithTag("player_overlay_root").performKeyInput { pressKey(Key.DirectionUp) }
            waitForIdle()
            assertEquals(0.6f, volume)

            onNodeWithTag("player_overlay_root").performKeyInput { pressKey(Key.DirectionDown) }
            waitForIdle()
            assertEquals(0.5f, volume)

            onNodeWithTag("player_overlay_root").performKeyInput { pressKey(Key.RightBracket) }
            waitForIdle()
            assertEquals(PlaybackSpeed(1.25f), speed)

            onNodeWithTag("player_overlay_root").performKeyInput { pressKey(Key.LeftBracket) }
            waitForIdle()
            assertEquals(PlaybackSpeed(1.0f), speed)

            onNodeWithTag("player_overlay_root").performKeyInput { pressKey(Key.B) }
            waitForIdle()
            assertEquals(listOf(2.0f), boostStarts)

            onNodeWithTag("player_overlay_root").performKeyInput { pressKey(Key.B) }
            waitForIdle()
            assertEquals(1, boostEnds)

            // Open volume menu: arrow keys must not trigger overlay seek/volume shortcuts.
            onNodeWithContentDescription(volumeLabel).performClick()
            waitForIdle()
            val seeksBeforeMenu = seeks.size
            val volumeBeforeMenu = volume
            onNodeWithTag("player_overlay_root").performKeyInput { pressKey(Key.DirectionRight) }
            waitForIdle()
            assertEquals(seeksBeforeMenu, seeks.size)
            assertEquals(volumeBeforeMenu, volume)

            // Lock page: overlay unmounts and shortcuts no longer run.
            lockState.lock()
            mainClock.advanceTimeByFrame()
            waitForIdle()
            onNodeWithTag("player_overlay_root").assertDoesNotExist()
            assertEquals(seeksBeforeMenu, seeks.size)
        }
    }

    @Test
    fun remoteProfileLeavesDirectionalKeysForFocusNavigationAndTimelineWhenProgressAndVolumeAvailable() {
        val position = PlayerPosition(position = 30.seconds, duration = 100.seconds)
        val seeks = mutableListOf<Duration>()
        var volume by mutableFloatStateOf(0.5f)
        val volumeChanges = mutableListOf<Float>()
        val unhandledDirectionalKeys = mutableListOf<Key>()
        val timelineObservedKeyDowns = mutableListOf<Key>()

        runComposeUiTest {
            setContent {
                val focusManager = LocalFocusManager.current
                CompositionLocalProvider(
                    LocalInputProfile provides InputProfile.Remote,
                    LocalTimelineKeyEventObserver provides { event ->
                        if (event.type == KeyEventType.KeyDown) {
                            timelineObservedKeyDowns += event.key
                        }
                    },
                ) {
                    // Simulate Android TV host D-pad focus traversal for directional keys not consumed
                    // by PlayerOverlayContent or its focused child controls.
                    Box(
                        Modifier
                            .background(Color.Black)
                            .size(width = 960.dp, height = 600.dp)
                            .onKeyEvent { event ->
                                if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
                                val direction = when (event.key) {
                                    Key.DirectionLeft -> FocusDirection.Left
                                    Key.DirectionRight -> FocusDirection.Right
                                    Key.DirectionUp -> FocusDirection.Up
                                    Key.DirectionDown -> FocusDirection.Down
                                    else -> return@onKeyEvent false
                                }
                                unhandledDirectionalKeys += event.key
                                focusManager.moveFocus(direction)
                            },
                    ) {
                        PlayerOverlayContent(
                            state = PlayerState.Paused,
                            positionProvider = { position },
                            buffering = PlayerBufferingState(isBuffering = false),
                            tracks = PlayerTracks(),
                            selected = SelectedTrackState(),
                            sources = emptyList(),
                            commandError = null,
                            onPlayPause = {},
                            onSeek = { seeks += it },
                            onStop = {},
                            onExit = {},
                            onVideoSelected = {},
                            onAudioSelected = {},
                            onSubtitleSelected = {},
                            onSourceSelected = {},
                            volumeFraction = volume,
                            onVolumeChange = {
                                volume = it
                                volumeChanges += it
                            },
                            pageLock = PlayerPageLockState(),
                        )
                    }
                }
            }

            // Focus Play button with available progress and volume callback.
            onNodeWithContentDescription(playLabel).requestFocus()
            waitForIdle()
            onNodeWithContentDescription(playLabel).assertIsFocused()

            // Left/Right on Remote must not be intercepted at root; focus moves to adjacent controls.
            onNodeWithContentDescription(playLabel).performKeyInput { pressKey(Key.DirectionLeft) }
            waitForIdle()
            onNodeWithContentDescription(skipBackLabel).assertIsFocused()
            assertEquals(emptyList(), seeks)

            onNodeWithContentDescription(skipBackLabel).performKeyInput { pressKey(Key.DirectionRight) }
            waitForIdle()
            onNodeWithContentDescription(playLabel).assertIsFocused()
            assertEquals(emptyList(), seeks)

            onNodeWithContentDescription(playLabel).performKeyInput { pressKey(Key.DirectionRight) }
            waitForIdle()
            onNodeWithContentDescription(skipForwardLabel).assertIsFocused()
            assertEquals(emptyList(), seeks)

            // Up/Down on Remote must not intercept volume; focus moves to/from the timeline.
            val timelineSlider = SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)
            onNodeWithContentDescription(skipForwardLabel).performKeyInput { pressKey(Key.DirectionUp) }
            waitForIdle()
            onNode(timelineSlider).assertIsFocused()
            assertEquals(0.5f, volume)
            assertEquals(emptyList(), volumeChanges)
            assertEquals(emptyList(), timelineObservedKeyDowns)

            // Directional Left/Right while timeline is focused must pass past the root to the timeline child
            // rather than being intercepted by root's onPreviewKeyEvent (regardless of whether the timeline
            // itself seeks by 10s as in #121 or steps via Slider).
            val unhandledBeforeTimelineKeys = unhandledDirectionalKeys.size
            onNode(timelineSlider).performKeyInput { pressKey(Key.DirectionRight) }
            waitForIdle()
            onNode(timelineSlider).performKeyInput { pressKey(Key.DirectionLeft) }
            waitForIdle()
            assertEquals(
                listOf(Key.DirectionRight, Key.DirectionLeft),
                timelineObservedKeyDowns,
            )
            assertEquals(listOf(40.seconds, 30.seconds), seeks)
            assertEquals(unhandledBeforeTimelineKeys, unhandledDirectionalKeys.size)

            onNode(timelineSlider).performKeyInput { pressKey(Key.DirectionDown) }
            waitForIdle()
            onNode(timelineSlider).assertIsNotFocused()
            assertEquals(0.5f, volume)
            assertEquals(emptyList(), volumeChanges)
            assertEquals(
                listOf(Key.DirectionRight, Key.DirectionLeft, Key.DirectionDown),
                timelineObservedKeyDowns,
            )
            assertEquals(
                listOf(
                    Key.DirectionLeft,
                    Key.DirectionRight,
                    Key.DirectionRight,
                    Key.DirectionUp,
                    Key.DirectionDown,
                ),
                unhandledDirectionalKeys,
            )
        }
    }

    @Test
    fun pointerFocusedTimelineHandlesDirectionalKeyOnceWithoutDuplicateSeek() {
        var position by mutableStateOf(PlayerPosition(position = 30.seconds, duration = 100.seconds))
        val seeks = mutableListOf<Duration>()

        runComposeUiTest {
            setContent {
                CompositionLocalProvider(LocalInputProfile provides InputProfile.Pointer) {
                    Box(Modifier.background(Color.Black).size(width = 960.dp, height = 600.dp)) {
                        PlayerOverlayContent(
                            state = PlayerState.Paused,
                            positionProvider = { position },
                            buffering = PlayerBufferingState(isBuffering = false),
                            tracks = PlayerTracks(),
                            selected = SelectedTrackState(),
                            sources = emptyList(),
                            commandError = null,
                            onPlayPause = {},
                            onSeek = { target ->
                                seeks += target
                                position = position.copy(position = target)
                            },
                            onStop = {},
                            onExit = {},
                            onVideoSelected = {},
                            onAudioSelected = {},
                            onSubtitleSelected = {},
                            onSourceSelected = {},
                            pageLock = PlayerPageLockState(),
                        )
                    }
                }
            }

            onNodeWithTag(PlayerTimelineTestTag).requestFocus()
            waitForIdle()
            onNodeWithTag(PlayerTimelineTestTag).assertIsFocused()

            onNodeWithTag(PlayerTimelineTestTag).performKeyInput { pressKey(Key.DirectionRight) }
            waitForIdle()
            assertEquals(listOf(40.seconds), seeks)

            onNodeWithTag(PlayerTimelineTestTag).performKeyInput { pressKey(Key.DirectionLeft) }
            waitForIdle()
            assertEquals(listOf(40.seconds, 30.seconds), seeks)
        }
    }

    @Test
    fun remoteBackAndEscapeDismissVolumeAdjustMenuAndRestorePlayPauseFocus() {
        var volume by mutableFloatStateOf(0.5f)
        var exitCalls = 0

        runComposeUiTest {
            setContent {
                CompositionLocalProvider(LocalInputProfile provides InputProfile.Remote) {
                    Box(Modifier.background(Color.Black).size(width = 960.dp, height = 600.dp)) {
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
                            onExit = { exitCalls++ },
                            onVideoSelected = {},
                            onAudioSelected = {},
                            onSubtitleSelected = {},
                            onSourceSelected = {},
                            volumeFraction = volume,
                            onVolumeChange = { volume = it },
                            pageLock = PlayerPageLockState(),
                        )
                    }
                }
            }

            waitForIdle()
            onNodeWithContentDescription(volumeLabel).assertExists().performClick()
            waitForIdle()
            onNodeWithContentDescription(increaseVolumeLabel).assertExists().requestFocus()
            waitForIdle()

            onNodeWithContentDescription(increaseVolumeLabel).performKeyInput { pressKey(Key.Back) }
            waitForIdle()
            onNodeWithContentDescription(increaseVolumeLabel).assertDoesNotExist()
            onNodeWithContentDescription(playLabel).assertIsFocused()
            assertEquals(0, exitCalls)

            onNodeWithContentDescription(volumeLabel).performClick()
            waitForIdle()
            onNodeWithContentDescription(increaseVolumeLabel).assertExists().requestFocus()
            waitForIdle()

            onNodeWithContentDescription(increaseVolumeLabel).performKeyInput { pressKey(Key.Escape) }
            waitForIdle()
            onNodeWithContentDescription(increaseVolumeLabel).assertDoesNotExist()
            onNodeWithContentDescription(playLabel).assertIsFocused()
            assertEquals(0, exitCalls)
        }
    }
}
