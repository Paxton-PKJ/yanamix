package me.paxton.yanamix.videoplayer.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.IntSize
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds
import me.paxton.yanamix.ui.foundation.component.AppSnackbarSeverity
import me.paxton.yanamix.ui.foundation.component.PlayerFeedbackBannerDismissTag
import me.paxton.yanamix.ui.foundation.component.PlayerFeedbackBannerTag
import me.paxton.yanamix.ui.foundation.component.playerFeedbackSeverityIconTag
import me.paxton.yanamix.ui.foundation.i18n.presentPlayerError
import me.paxton.yanamix.videoplayer.api.PlayerBufferingState
import me.paxton.yanamix.videoplayer.api.PlayerError
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.SelectedTrackState

@OptIn(ExperimentalTestApi::class)
class PlayerOverlayLiveRegionDesktopTest {

    private fun hasLiveRegion(mode: LiveRegionMode): SemanticsMatcher =
        SemanticsMatcher("liveRegion == $mode") { node ->
            node.config.getOrNull(SemanticsProperties.LiveRegion) == mode
        }

    @Test
    fun quantizeGesturePercentRoundsToTenPercentSteps() {
        assertEquals(0, quantizeGesturePercent(0.00f))
        assertEquals(0, quantizeGesturePercent(0.04f))
        assertEquals(10, quantizeGesturePercent(0.05f))
        assertEquals(40, quantizeGesturePercent(0.44f))
        assertEquals(50, quantizeGesturePercent(0.46f))
        assertEquals(100, quantizeGesturePercent(0.96f))
        assertEquals(100, quantizeGesturePercent(1.2f))
    }

    @Test
    fun playbackStateBannerSuppressesSub400msBlipsAndAnnouncesSustainedBuffering() = runComposeUiTest {
        mainClock.autoAdvance = false
        var buffering by mutableStateOf(false)
        lateinit var strings: PlayerOverlayStrings

        setContent {
            MaterialTheme {
                strings = playerOverlayStrings()
                PlaybackStateBanner(
                    state = if (buffering) PlayerState.Buffering else PlayerState.Playing,
                    buffering = PlayerBufferingState(isBuffering = buffering),
                    strings = strings,
                )
            }
        }

        // Live-region node remains mounted even when not buffering.
        onNodeWithTag(PlaybackBufferingLiveRegionTag)
            .assert(hasLiveRegion(LiveRegionMode.Polite))
            .assert(hasContentDescription(""))

        // Short 200 ms buffering blip must not announce.
        buffering = true
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy(200L)
        onNodeWithTag(PlaybackBufferingLiveRegionTag)
            .assert(hasContentDescription(""))

        buffering = false
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy(500L)
        onNodeWithTag(PlaybackBufferingLiveRegionTag)
            .assert(hasContentDescription(""))

        // Sustained >= 400 ms buffering announces politely.
        buffering = true
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy(400L)
        mainClock.advanceTimeByFrame()
        onNodeWithTag(PlaybackBufferingLiveRegionTag)
            .assert(hasContentDescription(strings.buffering))

        // Exiting buffering clears announcement immediately.
        buffering = false
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeByFrame()
        onNodeWithTag(PlaybackBufferingLiveRegionTag)
            .assert(hasContentDescription(""))
    }

    @Test
    fun playerGestureHudLayerQuantizesVolumeAndDebouncesSeekPreview() = runComposeUiTest {
        mainClock.autoAdvance = false
        var activeGesture by mutableStateOf<PlayerGestureKind?>(PlayerGestureKind.Volume)
        var volumeFraction by mutableStateOf<Float?>(0.42f)
        var seekPreview by mutableStateOf<PlayerSeekPreview?>(null)
        lateinit var strings: PlayerOverlayStrings

        setContent {
            MaterialTheme {
                strings = playerOverlayStrings()
                Box(modifier = Modifier.fillMaxSize()) {
                    PlayerGestureHudLayer(
                        activeGesture = activeGesture,
                        seekPreview = seekPreview,
                        brightnessFraction = null,
                        volumeFraction = volumeFraction,
                        longPressSpeedLabel = null,
                        strings = strings,
                    )
                }
            }
        }

        // Rapid 60 fps updates within 10% bucket do not announce until settled.
        mainClock.advanceTimeBy(150L)
        volumeFraction = 0.44f
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy(150L)
        mainClock.advanceTimeByFrame()
        // Quantized value stayed 40%, so total elapsed >= 300ms for "Volume 40%".
        onNodeWithTag(PlayerGestureHudLiveRegionTag)
            .assert(hasLiveRegion(LiveRegionMode.Polite))
            .assert(hasContentDescription("${strings.volume} 40%"))

        // Switch to rapid seek previews: intermediate values do not announce.
        activeGesture = PlayerGestureKind.Seek
        volumeFraction = null
        seekPreview = PlayerSeekPreview(targetMillis = 15_000L, durationMillis = 120_000L, deltaMillis = 5_000L)
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy(150L)
        seekPreview = PlayerSeekPreview(targetMillis = 30_000L, durationMillis = 120_000L, deltaMillis = 20_000L)
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy(300L)
        mainClock.advanceTimeByFrame()
        onNodeWithTag(PlayerGestureHudLiveRegionTag)
            .assert(hasContentDescription("00:30 / 02:00 (+00:20)"))
    }

    @Test
    fun playerOverlayControlsKeepsCommandErrorLiveRegionMountedAndSupportsDismiss() = runComposeUiTest {
        var commandError by mutableStateOf<PlayerError?>(null)

        setContent {
            MaterialTheme {
                PlayerOverlayControls(
                    state = PlayerState.Playing,
                    positionProvider = { PlayerPosition(position = 10.seconds, duration = 60.seconds) },
                    cachedRanges = emptyList(),
                    tracks = PlayerTracks(),
                    selected = SelectedTrackState(),
                    sources = emptyList(),
                    commandError = commandError,
                    onDismissCommandError = { commandError = null },
                    onPlayPause = {},
                    onSeek = {},
                    onVideoSelected = {},
                    onAudioSelected = {},
                    onSubtitleSelected = {},
                    onSourceSelected = {},
                    overlayViewportSize = IntSize(1280, 720),
                )
            }
        }

        // Mounted even when commandError is null.
        onNodeWithTag(PlayerCommandErrorLiveRegionTag)
            .assert(hasLiveRegion(LiveRegionMode.Polite))
        onNodeWithTag(PlayerFeedbackBannerTag).assertDoesNotExist()

        val error = PlayerError.BackendFailure(
            message = "Seek failed",
            cause = "FFmpeg av_seek_frame errno=-5",
        )
        val expectedText = presentPlayerError(error)
        commandError = error
        waitForIdle()

        onNodeWithTag(PlayerCommandErrorLiveRegionTag)
            .assert(hasLiveRegion(LiveRegionMode.Polite))
            .assert(hasText(expectedText))
        onNodeWithTag(PlayerFeedbackBannerTag, useUnmergedTree = true).assertExists()
        onNodeWithTag(playerFeedbackSeverityIconTag(AppSnackbarSeverity.Error), useUnmergedTree = true).assertExists()
        onNodeWithText("Seek failed", substring = true).assertDoesNotExist()
        onNodeWithText("FFmpeg", substring = true).assertDoesNotExist()

        onNodeWithTag(PlayerFeedbackBannerDismissTag).assertExists().performClick()
        waitForIdle()
        onNodeWithTag(PlayerFeedbackBannerTag, useUnmergedTree = true).assertDoesNotExist()
    }
}
