package me.paxton.yanamix.videoplayer.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.ui.adaptive.InputProfile
import me.paxton.yanamix.ui.adaptive.LocalInputProfile
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.resolveAppString
import me.paxton.yanamix.videoplayer.api.PlayerBufferingState
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.SelectedTrackState
import me.paxton.yanamix.videoplayer.api.VideoEnhancementMode

@OptIn(ExperimentalTestApi::class)
class PlayerOverlayVideoEnhancementMenuTest {
    private val language = AppLanguageSettings.lockedDisplayLanguage
    private val anime4kLabel = resolveAppString(language, AppStrings.player_anime4k_enhancement)
    private val performanceLabel = resolveAppString(language, AppStrings.player_enhancement_performance)
    private val qualityLabel = resolveAppString(language, AppStrings.player_enhancement_quality)

    @Test
    fun anime4kButtonAutoHidesDuringPlaybackAndReturnsOnMouseMove() = runComposeUiTest {
        setContent {
            Harness(
                state = PlayerState.Playing,
                videoEnhancementMode = VideoEnhancementMode.Off,
                onVideoEnhancementModeSelected = {},
            )
        }

        onNodeWithContentDescription(anime4kLabel).assertExists()

        idlePastAutoHide()
        onNodeWithContentDescription(anime4kLabel).assertDoesNotExist()

        onNodeWithTag(OverlayRootTag).performMouseInput {
            enter(Offset(100f, 100f))
            moveTo(Offset(120f, 120f))
        }
        waitForIdle()
        onNodeWithContentDescription(anime4kLabel).assertExists()
    }

    @Test
    fun expandingAnime4kMenuPausesAutoHideUntilSelectionClosesIt() = runComposeUiTest {
        var mode by mutableStateOf(VideoEnhancementMode.Off)
        val selectedModes = mutableListOf<VideoEnhancementMode>()
        setContent {
            Harness(
                state = PlayerState.Playing,
                videoEnhancementMode = mode,
                onVideoEnhancementModeSelected = { next ->
                    mode = next
                    selectedModes += next
                },
            )
        }

        onNodeWithContentDescription(anime4kLabel).assertExists().performClick()
        waitForIdle()
        onNodeWithText(qualityLabel).assertExists()

        // 菜单展开期间暂停自动隐藏，超过自动隐藏 + 淡出时长仍保持可见。
        idlePastAutoHide()
        onNodeWithContentDescription(anime4kLabel).assertExists()
        onNodeWithText(qualityLabel).assertExists()

        // 选择画质模式后关闭菜单并触发回调，随后恢复自动隐藏计时。
        onNodeWithText(qualityLabel).performClick()
        waitForIdle()
        assertEquals(listOf(VideoEnhancementMode.Quality), selectedModes)
        onNodeWithText(qualityLabel).assertDoesNotExist()

        idlePastAutoHide()
        onNodeWithContentDescription(anime4kLabel).assertDoesNotExist()
    }

    @Test
    fun anime4kButtonDoesNotOverlapTopRightInfoCluster() = runComposeUiTest {
        val downloadRateBytesPerSec = 2L * 1024L * 1024L
        val expectedSpeedText = formatDownloadRate(downloadRateBytesPerSec)
        setContent {
            Harness(
                state = PlayerState.Paused,
                buffering = PlayerBufferingState(
                    isBuffering = false,
                    downloadRateBytesPerSec = downloadRateBytesPerSec,
                ),
                interactionOptions = PlayerOverlayInteractionOptions(
                    showSystemTime = true,
                    showBufferSpeed = true,
                ),
                videoEnhancementMode = VideoEnhancementMode.Off,
                onVideoEnhancementModeSelected = {},
            )
        }

        val anime4kBounds = onNodeWithContentDescription(anime4kLabel).fetchSemanticsNode().boundsInRoot
        val speedBounds = onNodeWithText(expectedSpeedText).fetchSemanticsNode().boundsInRoot

        assertFalse(
            anime4kBounds.overlaps(speedBounds),
            "Anime4K 按钮 ($anime4kBounds) 不得与右上角信息簇 ($speedBounds) 重叠",
        )
        assertTrue(
            anime4kBounds.top >= speedBounds.bottom,
            "Anime4K 按钮应位于底栏而非右上角信息簇区域 (anime4k=$anime4kBounds, infoCluster=$speedBounds)",
        )
    }

    @Test
    fun anime4kButtonIsOmittedWhenEnhancementSupportIsAbsent() = runComposeUiTest {
        setContent {
            Harness(
                state = PlayerState.Paused,
                videoEnhancementMode = null,
                onVideoEnhancementModeSelected = null,
            )
        }

        onNodeWithContentDescription(anime4kLabel).assertDoesNotExist()
    }

    @Test
    fun anime4kButtonIsDisabledWhenPlayerIsReleased() = runComposeUiTest {
        val selectedModes = mutableListOf<VideoEnhancementMode>()
        setContent {
            Harness(
                state = PlayerState.Released,
                videoEnhancementMode = VideoEnhancementMode.Off,
                onVideoEnhancementModeSelected = { selectedModes += it },
            )
        }

        val node = onNodeWithContentDescription(anime4kLabel)
        node.assertExists()
        node.assertIsNotEnabled()
        node.performClick()
        waitForIdle()
        onNodeWithText(performanceLabel).assertDoesNotExist()
        assertEquals(emptyList(), selectedModes)
    }

    @Test
    fun anime4kButtonIsHiddenWhenPageIsLocked() = runComposeUiTest {
        val lock = PlayerPageLockState()
        setContent {
            Harness(
                state = PlayerState.Paused,
                pageLock = lock,
                videoEnhancementMode = VideoEnhancementMode.Off,
                onVideoEnhancementModeSelected = {},
            )
        }

        onNodeWithContentDescription(anime4kLabel).assertExists()

        lock.lock()
        waitForIdle()
        onNodeWithContentDescription(anime4kLabel).assertDoesNotExist()
    }

    private fun ComposeUiTest.idlePastAutoHide() {
        val totalMs = OverlayAutoHideDelay.inWholeMilliseconds + OverlayFadeDuration.inWholeMilliseconds + 200L
        mainClock.advanceTimeBy(totalMs)
        waitForIdle()
    }

    @Composable
    private fun Harness(
        state: PlayerState,
        buffering: PlayerBufferingState = PlayerBufferingState(isBuffering = false),
        interactionOptions: PlayerOverlayInteractionOptions = PlayerOverlayInteractionOptions(),
        pageLock: PlayerPageLockState = PlayerPageLockState(),
        videoEnhancementMode: VideoEnhancementMode?,
        onVideoEnhancementModeSelected: ((VideoEnhancementMode) -> Unit)?,
    ) {
        CompositionLocalProvider(LocalInputProfile provides InputProfile.Pointer) {
            MaterialTheme {
                Box(
                    Modifier
                        .background(Color.Black)
                        .size(width = 900.dp, height = 600.dp),
                ) {
                    PlayerOverlayContent(
                        state = state,
                        positionProvider = { PlayerPosition(position = 10.seconds, duration = 100.seconds) },
                        buffering = buffering,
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
                        onToggleStats = {},
                        isFullscreen = false,
                        onToggleFullscreen = {},
                        interactionOptions = interactionOptions,
                        pageLock = pageLock,
                        videoEnhancementMode = videoEnhancementMode,
                        onVideoEnhancementModeSelected = onVideoEnhancementModeSelected,
                        modifier = Modifier.testTag(OverlayRootTag),
                    )
                }
            }
        }
    }

    private companion object {
        const val OverlayRootTag = "player-overlay-root"
    }
}
