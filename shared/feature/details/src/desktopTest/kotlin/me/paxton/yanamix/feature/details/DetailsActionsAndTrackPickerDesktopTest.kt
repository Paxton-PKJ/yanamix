package me.paxton.yanamix.feature.details

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.assertTrue
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.ui.foundation.theme.DarkColorScheme
import me.paxton.yanamix.ui.foundation.theme.buttonMinHeight
import me.paxton.yanamix.videoplayer.api.CachedPlaybackSource
import me.paxton.yanamix.videoplayer.api.PlayerAudioTrack
import me.paxton.yanamix.videoplayer.api.PlayerSubtitleTrack
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import org.junit.Rule
import org.junit.Test

class DetailsActionsAndTrackPickerDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun playButtonExpandsForLongEnglishLabelAndCapsAtParentWidthWithEllipsis() {
        composeRule.setContent {
            MaterialTheme(colorScheme = DarkColorScheme) {
                Surface(modifier = Modifier.width(360.dp).padding(16.dp)) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        PlayButton(
                            button = PlaybackButtonState(text = "Play", enabled = true),
                            onClick = {},
                            modifier = Modifier.widthIn(min = 144.dp).testTag("short-play"),
                        )
                        PlayButton(
                            button = PlaybackButtonState(
                                text = "Continue watching S01E02",
                                progressFraction = 0.45f,
                                enabled = true,
                            ),
                            onClick = {},
                            modifier = Modifier.widthIn(min = 144.dp).testTag("long-play"),
                        )
                        PlayButton(
                            button = PlaybackButtonState(
                                text = "Continue watching Season 01 Episode 02 Extended Director Cut",
                                enabled = true,
                            ),
                            onClick = {},
                            modifier = Modifier.widthIn(min = 144.dp).testTag("extreme-play"),
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val shortBounds = composeRule.onNodeWithTag("short-play").getUnclippedBoundsInRoot()
        val longBounds = composeRule.onNodeWithTag("long-play").getUnclippedBoundsInRoot()
        val extremeBounds = composeRule.onNodeWithTag("extreme-play").getUnclippedBoundsInRoot()

        val shortWidth = shortBounds.right - shortBounds.left
        val longWidth = longBounds.right - longBounds.left
        val extremeWidth = extremeBounds.right - extremeBounds.left

        assertTrue(shortWidth >= 144.dp, "Short play button must keep 144dp minimum width, got $shortWidth")
        assertTrue(longWidth > 144.dp, "Long English play label should expand beyond 144dp, got $longWidth")
        assertTrue(extremeWidth <= 328.dp, "Extreme play label must not overflow 328dp container, got $extremeWidth")
        assertTrue(longBounds.bottom - longBounds.top >= buttonMinHeight)
        maybeSaveScreenshot("details-play-button-360dp.png")
    }

    @Test
    fun portraitTrackPickerKeepsSelectedValuesReadableAt360dp() {
        val sources = listOf(
            CachedPlaybackSource(id = "src-1"),
        )
        val tracks = PlayerTracks(
            audio = listOf(PlayerAudioTrack(id = "aud-1", displayName = "Japanese 5.1")),
            subtitles = listOf(PlayerSubtitleTrack(id = "sub-1", displayName = "English (SRT)")),
        )
        composeRule.setContent {
            MaterialTheme(colorScheme = DarkColorScheme) {
                Surface(modifier = Modifier.width(360.dp).padding(16.dp)) {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        TrackSegmentedPicker(
                            sources = sources,
                            versionDisplayNames = mapOf("src-1" to "4K HDR"),
                            selectedSourceId = "src-1",
                            tracks = tracks,
                            previewState = TrackPreviewState.Ready,
                            appDisplayLanguage = AppDisplayLanguage.English,
                            selectedAudioTrackId = "aud-1",
                            selectedSubtitleTrackId = "sub-1",
                            selectionEnabled = true,
                            onSelectSource = {},
                            onSelectAudioTrack = {},
                            onSelectSubtitleTrack = {},
                            fillWidth = true,
                            modifier = Modifier.testTag("portrait-picker"),
                        )
                        Box {
                            TrackSegmentedPicker(
                                sources = sources,
                                versionDisplayNames = mapOf("src-1" to "4K HDR"),
                                selectedSourceId = "src-1",
                                tracks = tracks,
                                previewState = TrackPreviewState.Ready,
                                appDisplayLanguage = AppDisplayLanguage.English,
                                selectedAudioTrackId = "aud-1",
                                selectedSubtitleTrackId = "sub-1",
                                selectionEnabled = true,
                                onSelectSource = {},
                                onSelectAudioTrack = {},
                                onSelectSubtitleTrack = {},
                                fillWidth = false,
                                modifier = Modifier.testTag("inline-picker"),
                            )
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val portraitBounds = composeRule.onNodeWithTag("portrait-picker").getUnclippedBoundsInRoot()
        assertTrue(
            portraitBounds.bottom - portraitBounds.top >= buttonMinHeight,
            "Portrait track picker must preserve 48dp minimum touch height",
        )
        // Portrait stacked segments render selected track values on their own readable line.
        composeRule.onNodeWithText("4K HDR").assertIsDisplayed()
        composeRule.onNodeWithText("Japanese 5.1").assertIsDisplayed()
        composeRule.onNodeWithText("English (SRT)").assertIsDisplayed()
        // Inline non-CJK segments use ASCII colon with space instead of fullwidth CJK colon.
        assertTrue(
            composeRule.onAllNodesWithText("版本: 4K HDR").fetchSemanticsNodes().isNotEmpty(),
            "Inline English track picker should format segment with ': '",
        )
        maybeSaveScreenshot("details-track-picker-360dp.png")
    }

    private fun maybeSaveScreenshot(fileName: String) {
        val dir = System.getenv("YANAMIX_SCREENSHOT_DIR") ?: return
        val image = composeRule.onRoot().captureToImage().toAwtImage()
        val output = File(dir, fileName)
        output.parentFile?.mkdirs()
        assertTrue(ImageIO.write(image, "png", output), "failed to write $output")
    }
}
