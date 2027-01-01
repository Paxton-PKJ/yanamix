package me.paxton.yanamix.videoplayer.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.ui.adaptive.InputProfile
import me.paxton.yanamix.ui.adaptive.LocalInputProfile
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.resolveAppString
import me.paxton.yanamix.videoplayer.api.PlaybackSpeed
import me.paxton.yanamix.videoplayer.api.PlayerBufferingState
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.SelectedTrackState
import me.paxton.yanamix.videoplayer.api.VideoEnhancementMode

@OptIn(ExperimentalTestApi::class)
class PlayerOverlayRemoteKeyTest {

    private val language = AppLanguageSettings.lockedDisplayLanguage
    private val pauseLabel = "暂停"
    private val playLabel = "播放"
    private val anime4kLabel = resolveAppString(language, AppStrings.player_anime4k_enhancement)
    private val qualityLabel = resolveAppString(language, AppStrings.player_enhancement_quality)

    @Test
    fun dpadKeyWakesHiddenOverlayAndFocusesPlayPauseWithoutTriggeringPlaybackToggle() = runComposeUiTest {
        mainClock.autoAdvance = false
        var playPauseCalls = 0

        setContent {
            RemoteOverlayHarness(
                state = PlayerState.Playing,
                onPlayPause = { playPauseCalls++ },
            )
        }
        mainClock.advanceTimeByFrame()
        waitForIdle()
        onNodeWithContentDescription(pauseLabel).assertIsFocused()

        // 超过 3.3s 自动隐藏阈值（模拟播放 4 秒后控件隐藏并卸载）。
        mainClock.advanceTimeBy((OverlayAutoHideDelay + OverlayFadeDuration + 1.seconds).inWholeMilliseconds)
        waitForIdle()
        onNodeWithContentDescription(pauseLabel).assertDoesNotExist()

        // 隐藏态按 D-pad Center：立即唤醒叠加层并将焦点恢复到 Play/Pause，且不得误触一次暂停。
        onNodeWithTag(PlayerOverlayRootTestTag).performKeyInput { pressKey(Key.DirectionCenter) }
        mainClock.advanceTimeByFrame()
        waitForIdle()

        onNodeWithContentDescription(pauseLabel).assertExists().assertIsFocused()
        assertEquals(0, playPauseCalls, "隐藏态按方向中心键只应唤醒叠加层并聚焦按钮，不得同时触发暂停")
    }

    @Test
    fun mediaTransportKeysControlPlaybackInBothHiddenAndVisibleStates() = runComposeUiTest {
        mainClock.autoAdvance = false
        var playPauseCalls = 0
        var stopCalls = 0
        var nextCalls = 0
        var previousCalls = 0
        val seeks = mutableListOf<Duration>()

        setContent {
            RemoteOverlayHarness(
                state = PlayerState.Playing,
                position = PlayerPosition(position = 30.seconds, duration = 100.seconds),
                onPlayPause = { playPauseCalls++ },
                onStop = { stopCalls++ },
                onSeek = { seeks += it },
                onPlayNext = { nextCalls++ },
                onPlayPrevious = { previousCalls++ },
            )
        }
        mainClock.advanceTimeByFrame()
        waitForIdle()

        // 1. 隐藏态按 MediaPlayPause：触发回调并唤醒叠加层。
        mainClock.advanceTimeBy((OverlayAutoHideDelay + OverlayFadeDuration + 1.seconds).inWholeMilliseconds)
        waitForIdle()
        onNodeWithContentDescription(pauseLabel).assertDoesNotExist()

        onNodeWithTag(PlayerOverlayRootTestTag).performKeyInput { pressKey(Key.MediaPlayPause) }
        mainClock.advanceTimeByFrame()
        waitForIdle()

        assertEquals(1, playPauseCalls)
        onNodeWithContentDescription(pauseLabel).assertExists().assertIsFocused()

        // 2. 可见态测试 Stop / Rewind / FastForward / Next / Previous。
        onNodeWithTag(PlayerOverlayRootTestTag).performKeyInput {
            pressKey(Key.MediaStop)
            pressKey(Key.MediaRewind)
            pressKey(Key.MediaFastForward)
            pressKey(Key.MediaNext)
            pressKey(Key.MediaPrevious)
        }
        mainClock.advanceTimeByFrame()
        waitForIdle()

        assertEquals(1, stopCalls)
        assertEquals(listOf(20.seconds, 40.seconds), seeks)
        assertEquals(1, nextCalls)
        assertEquals(1, previousCalls)
    }

    @Test
    fun timelineDirectionalKeysSeekAndKeepOverlayVisible() = runComposeUiTest {
        mainClock.autoAdvance = false
        val seeks = mutableListOf<Duration>()

        setContent {
            RemoteOverlayHarness(
                state = PlayerState.Playing,
                position = PlayerPosition(position = 30.seconds, duration = 100.seconds),
                onSeek = { seeks += it },
            )
        }
        mainClock.advanceTimeByFrame()
        waitForIdle()

        onNodeWithTag(PlayerTimelineTestTag).requestFocus()
        mainClock.advanceTimeByFrame()
        waitForIdle()

        // 推进 2 秒后按方向右键：快进 10s 并重置自动隐藏计时器。
        mainClock.advanceTimeBy(2.seconds.inWholeMilliseconds)
        waitForIdle()
        onNodeWithTag(PlayerTimelineTestTag).performKeyInput { pressKey(Key.DirectionRight) }
        mainClock.advanceTimeByFrame()
        waitForIdle()

        // 再推进 2 秒（距初始已 4 秒，若未重置自动隐藏此刻应已隐藏）：控件仍须保持可见。
        mainClock.advanceTimeBy(2.seconds.inWholeMilliseconds)
        waitForIdle()
        onNodeWithTag(PlayerTimelineTestTag).assertExists()

        // 按方向左键：从 40s 回退 10s 到 30s。
        onNodeWithTag(PlayerTimelineTestTag).performKeyInput { pressKey(Key.DirectionLeft) }
        mainClock.advanceTimeByFrame()
        waitForIdle()

        assertEquals(listOf(40.seconds, 30.seconds), seeks)
    }

    @Test
    fun focusedTimelineRendersVisibleFocusHighlight() = runComposeUiTest {
        var unfocusedPixels: IntArray? = null
        var focusedPixels: IntArray? = null

        setContent {
            CompositionLocalProvider(LocalInputProfile provides InputProfile.Remote) {
                Box(Modifier.background(Color.Black).width(400.dp)) {
                    TimelineControl(
                        positionProvider = { PlayerPosition(position = 30.seconds, duration = 100.seconds) },
                        cachedRanges = null,
                        onSeek = {},
                        contentColor = Color.White,
                    )
                }
            }
        }
        waitForIdle()

        val unfocusedImage = onRoot().captureToImage()
        unfocusedPixels = IntArray(unfocusedImage.width * unfocusedImage.height).also {
            unfocusedImage.readPixels(it)
        }

        onNodeWithTag(PlayerTimelineTestTag).requestFocus()
        waitForIdle()

        val focusedImage = onRoot().captureToImage()
        focusedPixels = IntArray(focusedImage.width * focusedImage.height).also {
            focusedImage.readPixels(it)
        }

        val diffCount = unfocusedPixels.indices.count { unfocusedPixels[it] != focusedPixels[it] }
        assertTrue(diffCount > 50, "TimelineControl 获得焦点后必须绘制清晰可见的焦点高亮（diff=$diffCount px）")
    }

    @Test
    fun backAndEscapeCollapseExpandedSpeedWheelWithoutExitingPlayback() = runComposeUiTest {
        var exitCalls = 0

        setContent {
            RemoteOverlayHarness(
                state = PlayerState.Paused,
                onSpeedSelected = {},
                onExit = { exitCalls++ },
            )
        }
        waitForIdle()

        // 1. 展开倍速轮盘，按 Escape 收起且不退出播放。
        onNodeWithText("1.00×").assertExists().performClick()
        waitForIdle()
        onNodeWithText("1.25×").assertExists()

        onNodeWithTag(PlayerOverlayRootTestTag).performKeyInput { pressKey(Key.Escape) }
        waitForIdle()

        onNodeWithText("1.25×").assertDoesNotExist()
        onNodeWithContentDescription(playLabel).assertIsFocused()
        assertEquals(0, exitCalls, "倍速轮盘展开时按 Escape 只能收起轮盘，不得触发 onExit")

        // 2. 再次展开倍速轮盘，按 Back 收起且不退出播放。
        onNodeWithText("1.00×").assertExists().performClick()
        waitForIdle()
        onNodeWithText("1.25×").assertExists()

        onNodeWithTag(PlayerOverlayRootTestTag).performKeyInput { pressKey(Key.Back) }
        waitForIdle()

        onNodeWithText("1.25×").assertDoesNotExist()
        onNodeWithContentDescription(playLabel).assertIsFocused()
        assertEquals(0, exitCalls, "倍速轮盘展开时按 Back 只能收起轮盘，不得触发 onExit")
    }

    @Test
    fun backAndEscapeDismissVideoEnhancementMenuWithoutExitingPlayback() = runComposeUiTest {
        var exitCalls = 0
        val selectedModes = mutableListOf<VideoEnhancementMode>()

        setContent {
            RemoteOverlayHarness(
                state = PlayerState.Paused,
                onExit = { exitCalls++ },
                videoEnhancementMode = VideoEnhancementMode.Off,
                onVideoEnhancementModeSelected = { selectedModes += it },
            )
        }
        waitForIdle()

        // 1. 展开画质增强（Anime4K）菜单，在叠加层根节点按 Back 只关闭菜单、不退出播放并恢复焦点。
        onNodeWithContentDescription(anime4kLabel).assertExists().performClick()
        waitForIdle()
        onNodeWithText(qualityLabel).assertExists()

        onNodeWithTag(PlayerOverlayRootTestTag).performKeyInput { pressKey(Key.Back) }
        waitForIdle()

        onNodeWithText(qualityLabel).assertDoesNotExist()
        onNodeWithContentDescription(playLabel).assertIsFocused()
        assertEquals(0, exitCalls, "画质菜单展开时按 Back 只能关闭菜单，不得触发 onExit")

        // 2. 再次展开画质增强菜单，焦点落入菜单项后按 Back，同样只关闭菜单、不退出播放。
        onNodeWithContentDescription(anime4kLabel).assertExists().performClick()
        waitForIdle()
        onNodeWithText(qualityLabel).assertExists().requestFocus()
        waitForIdle()

        onNodeWithText(qualityLabel).performKeyInput { pressKey(Key.Back) }
        waitForIdle()

        onNodeWithText(qualityLabel).assertDoesNotExist()
        onNodeWithContentDescription(playLabel).assertIsFocused()
        assertEquals(0, exitCalls, "画质菜单项聚焦时按 Back 只能关闭菜单，不得触发 onExit")

        // 3. 再次展开画质增强菜单，按 Escape 只关闭菜单、不退出播放。
        onNodeWithContentDescription(anime4kLabel).assertExists().performClick()
        waitForIdle()
        onNodeWithText(qualityLabel).assertExists()

        onNodeWithText(qualityLabel).performKeyInput { pressKey(Key.Escape) }
        waitForIdle()

        onNodeWithText(qualityLabel).assertDoesNotExist()
        onNodeWithContentDescription(playLabel).assertIsFocused()
        assertEquals(0, exitCalls, "画质菜单展开时按 Escape 只能关闭菜单，不得触发 onExit")
        assertEquals(emptyList(), selectedModes, "关闭菜单不应误触发画质模式切换回调")
    }

    @Test
    fun lockedOverlayDoesNotHandleRemoteTransportKeys() = runComposeUiTest {
        var playPauseCalls = 0
        var stopCalls = 0
        val locked = PlayerPageLockState().apply { lock() }

        setContent {
            RemoteOverlayHarness(
                state = PlayerState.Playing,
                pageLock = locked,
                onPlayPause = { playPauseCalls++ },
                onStop = { stopCalls++ },
            )
        }
        waitForIdle()

        onNodeWithTag(PlayerOverlayRootTestTag).assertDoesNotExist()
        onRoot().performKeyInput {
            pressKey(Key.MediaPlayPause)
            pressKey(Key.MediaStop)
            pressKey(Key.DirectionCenter)
        }
        waitForIdle()

        assertEquals(0, playPauseCalls)
        assertEquals(0, stopCalls)
    }

    @Composable
    private fun RemoteOverlayHarness(
        state: PlayerState,
        position: PlayerPosition = PlayerPosition(position = 10.seconds, duration = 100.seconds),
        pageLock: PlayerPageLockState = PlayerPageLockState(),
        onPlayPause: () -> Unit = {},
        onSeek: (Duration) -> Unit = {},
        onStop: () -> Unit = {},
        onExit: () -> Unit = {},
        onPlayPrevious: (() -> Unit)? = null,
        onPlayNext: (() -> Unit)? = null,
        onSpeedSelected: ((Float) -> Unit)? = null,
        videoEnhancementMode: VideoEnhancementMode? = null,
        onVideoEnhancementModeSelected: ((VideoEnhancementMode) -> Unit)? = null,
    ) {
        CompositionLocalProvider(LocalInputProfile provides InputProfile.Remote) {
            Box(Modifier.background(Color.Black).size(width = 900.dp, height = 600.dp)) {
                PlayerOverlayContent(
                    state = state,
                    positionProvider = { position },
                    buffering = PlayerBufferingState(isBuffering = false),
                    tracks = PlayerTracks(),
                    selected = SelectedTrackState(),
                    sources = emptyList(),
                    commandError = null,
                    onPlayPause = onPlayPause,
                    onSeek = onSeek,
                    onStop = onStop,
                    onExit = onExit,
                    onVideoSelected = {},
                    onAudioSelected = {},
                    onSubtitleSelected = {},
                    onSourceSelected = {},
                    showEpisodeNavigation = onPlayNext != null || onPlayPrevious != null,
                    onPlayPrevious = onPlayPrevious,
                    onPlayNext = onPlayNext,
                    currentSpeed = PlaybackSpeed.Normal,
                    onSpeedSelected = onSpeedSelected,
                    pageLock = pageLock,
                    videoEnhancementMode = videoEnhancementMode,
                    onVideoEnhancementModeSelected = onVideoEnhancementModeSelected,
                )
            }
        }
    }
}
