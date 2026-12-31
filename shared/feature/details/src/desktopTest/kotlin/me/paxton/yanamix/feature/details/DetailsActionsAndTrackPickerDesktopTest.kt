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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.ui.adaptive.LocalOrientationUi
import me.paxton.yanamix.ui.adaptive.OrientationUi
import me.paxton.yanamix.ui.foundation.theme.DarkColorScheme
import me.paxton.yanamix.ui.foundation.theme.buttonMinHeight
import me.paxton.yanamix.ui.strings.ProvideAppDisplayLanguage
import me.paxton.yanamix.ui.strings.UiText
import me.paxton.yanamix.videoplayer.api.CachedPlaybackSource
import me.paxton.yanamix.videoplayer.api.PlayerAudioTrack
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerSubtitleTrack
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import org.junit.Rule
import org.junit.Test

class DetailsActionsAndTrackPickerDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun playButtonPreservesZhHansBaselineExpandsForLongLabelAndCapsAtParentWidth() {
        var clicks = 0
        composeRule.setContent {
            MaterialTheme(colorScheme = DarkColorScheme) {
                Surface(modifier = Modifier.width(360.dp).padding(16.dp)) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        PlayButton(
                            button = PlaybackButtonState(text = UiText.Raw("播放"), enabled = true),
                            onClick = { clicks++ },
                            modifier = Modifier.widthIn(min = 144.dp).testTag("zh-play"),
                        )
                        PlayButton(
                            button = PlaybackButtonState(
                                text = UiText.Raw("Continue watching S01E02"),
                                progressFraction = 0.45f,
                                enabled = true,
                            ),
                            onClick = { clicks++ },
                            modifier = Modifier.widthIn(min = 144.dp).testTag("long-play"),
                        )
                        PlayButton(
                            button = PlaybackButtonState(
                                text = UiText.Raw("Continue watching Season 01 Episode 02 Extended Director Cut"),
                                enabled = true,
                            ),
                            onClick = { clicks++ },
                            modifier = Modifier.widthIn(min = 144.dp).testTag("extreme-play"),
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val zhBounds = composeRule.onNodeWithTag("zh-play").getUnclippedBoundsInRoot()
        val longBounds = composeRule.onNodeWithTag("long-play").getUnclippedBoundsInRoot()
        val extremeBounds = composeRule.onNodeWithTag("extreme-play").getUnclippedBoundsInRoot()

        val zhWidth = zhBounds.right - zhBounds.left
        val longWidth = longBounds.right - longBounds.left
        val extremeWidth = extremeBounds.right - extremeBounds.left

        assertEquals(144.dp, zhWidth, "zh-Hans short play button must preserve exact 144dp baseline")
        assertEquals(buttonMinHeight, zhBounds.bottom - zhBounds.top, "zh-Hans play button must preserve 48dp height")
        assertTrue(longWidth > 144.dp, "Long English play label should expand beyond 144dp, got $longWidth")
        assertTrue(extremeWidth <= 328.dp, "Extreme play label must not overflow 328dp container, got $extremeWidth")
        assertTrue(longBounds.bottom - longBounds.top >= buttonMinHeight)

        composeRule.onNodeWithTag("zh-play").performClick()
        composeRule.onNodeWithTag("long-play").performClick()
        assertEquals(2, clicks)
        maybeSaveScreenshot("details-play-button-360dp.png")
    }

    @Test
    fun playButtonSupportsLargeFontRtlProgressAndTvFocus() {
        val focusRequester = FocusRequester()
        var clicks = 0
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(baseDensity.density, fontScale = 2.0f),
                LocalLayoutDirection provides LayoutDirection.Rtl,
            ) {
                MaterialTheme(colorScheme = DarkColorScheme) {
                    Surface(modifier = Modifier.width(360.dp).padding(16.dp)) {
                        PlayButton(
                            button = PlaybackButtonState(
                                text = UiText.Raw("متابعة المشاهدة"),
                                progressFraction = 0.5f,
                                enabled = true,
                            ),
                            onClick = { clicks++ },
                            modifier = Modifier
                                .widthIn(min = 144.dp)
                                .focusRequester(focusRequester)
                                .testTag("rtl-large-play"),
                        )
                    }
                }
            }
        }
        composeRule.runOnIdle { focusRequester.requestFocus() }
        composeRule.waitForIdle()

        val bounds = composeRule.onNodeWithTag("rtl-large-play").getUnclippedBoundsInRoot()
        assertTrue(
            bounds.bottom - bounds.top >= buttonMinHeight,
            "Large-font RTL play button must preserve >= 48dp height",
        )
        assertTrue(
            bounds.right - bounds.left <= 328.dp,
            "Large-font RTL play button must stay within container width",
        )
        composeRule.onNodeWithTag("rtl-large-play").assertIsDisplayed().assertIsFocused().performClick()
        assertEquals(1, clicks)
    }

    @Test
    fun landscapeActionLayoutStacksControlsInsteadOfSwallowingSpaceWhenPlayButtonExpands() {
        val sources = listOf(CachedPlaybackSource(id = "src-1"))
        val tracks = PlayerTracks(
            audio = listOf(PlayerAudioTrack(id = "aud-1", displayName = "Japanese 5.1")),
            subtitles = listOf(PlayerSubtitleTrack(id = "sub-1", displayName = "English (SRT)")),
        )
        composeRule.setContent {
            MaterialTheme(colorScheme = DarkColorScheme) {
                Surface(modifier = Modifier.width(520.dp).padding(16.dp)) {
                    LandscapeActionLayout(
                        modifier = Modifier.fillMaxWidth(),
                        playButton = {
                            PlayButton(
                                button = PlaybackButtonState(
                                    text = UiText.Raw("Continue watching Season 01 Episode 02"),
                                    enabled = true,
                                ),
                                onClick = {},
                                modifier = Modifier.widthIn(min = 144.dp).testTag("landscape-play"),
                            )
                        },
                        controls = { stacked, _ ->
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
                                fillWidth = stacked,
                                modifier = Modifier.testTag(if (stacked) "landscape-picker-stacked" else "landscape-picker-inline"),
                            )
                        },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val playBounds = composeRule.onNodeWithTag("landscape-play").getUnclippedBoundsInRoot()
        val pickerBounds = composeRule.onNodeWithTag("landscape-picker-stacked").getUnclippedBoundsInRoot()
        // When play button expands past inline budget, controls stack below at full width instead of being crushed.
        assertTrue(
            pickerBounds.top >= playBounds.bottom,
            "Track picker should stack cleanly below expanded PlayButton when one-line width exceeds container",
        )
        assertTrue(
            pickerBounds.right - pickerBounds.left >= 480.dp,
            "Stacked track picker must receive full container width instead of being swallowed, got ${pickerBounds.right - pickerBounds.left}",
        )
        composeRule.onNodeWithText("4K HDR").assertIsDisplayed()
        composeRule.onNodeWithText("Japanese 5.1").assertIsDisplayed()
        composeRule.onNodeWithText("English (SRT)").assertIsDisplayed()
    }

    @Test
    fun portraitTrackPickerKeepsSelectedValuesReadableAt360dpAndPreservesZhHansInlineFormat() {
        val sources = listOf(
            CachedPlaybackSource(id = "src-1"),
        )
        val tracks = PlayerTracks(
            audio = listOf(PlayerAudioTrack(id = "aud-1", displayName = "Japanese 5.1")),
            subtitles = listOf(PlayerSubtitleTrack(id = "sub-1", displayName = "English (SRT)")),
        )
        composeRule.setContent {
            ProvideAppDisplayLanguage(AppDisplayLanguage.SimplifiedChinese) {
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
                                modifier = Modifier.testTag("inline-en-picker"),
                            )
                        }
                        Box {
                            TrackSegmentedPicker(
                                sources = sources,
                                versionDisplayNames = mapOf("src-1" to "原盘"),
                                selectedSourceId = "src-1",
                                tracks = tracks,
                                previewState = TrackPreviewState.Ready,
                                appDisplayLanguage = AppDisplayLanguage.SimplifiedChinese,
                                selectedAudioTrackId = "aud-1",
                                selectedSubtitleTrackId = "sub-1",
                                selectionEnabled = true,
                                onSelectSource = {},
                                onSelectAudioTrack = {},
                                onSelectSubtitleTrack = {},
                                fillWidth = false,
                                modifier = Modifier.testTag("inline-zh-picker"),
                            )
                        }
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
        // Inline non-CJK segments use ASCII colon with space; zh-Hans preserves fullwidth colon.
        assertTrue(
            composeRule.onAllNodesWithText("版本: 4K HDR").fetchSemanticsNodes().isNotEmpty(),
            "Inline English track picker should format segment with ': '",
        )
        assertTrue(
            composeRule.onAllNodesWithText("版本：原盘").fetchSemanticsNodes().isNotEmpty(),
            "Inline zh-Hans track picker must preserve fullwidth colon '：'",
        )
        maybeSaveScreenshot("details-track-picker-360dp.png")
    }

    @Test
    fun actionRowUsesPassedMemoizedVersionDisplayNamesInPortraitAndLandscape() {
        val source1 = PlayerMediaSource(
            id = "src-1",
            uri = "https://example.com/src-1",
            path = "/media/Show.S01E01.1080p.WEB-DL.mkv",
            tracks = PlayerTracks(
                audio = listOf(PlayerAudioTrack(id = "aud-1", displayName = "Japanese 5.1")),
            ),
        )
        val source2 = PlayerMediaSource(
            id = "src-2",
            uri = "https://example.com/src-2",
            path = "/media/Show.S01E01.2160p.WEB-DL.mkv",
            tracks = PlayerTracks(
                audio = listOf(PlayerAudioTrack(id = "aud-1", displayName = "Japanese 5.1")),
            ),
        )
        val contentState = DetailsUiState.Content(
            detail = MediaDetail(
                ref = MediaRef(ServerId("srv-1"), MediaId("movie-1")),
                title = "Show",
                type = MediaType.Movie,
            ),
            sources = listOf(source1, source2),
            selectedTracks = me.paxton.yanamix.domain.playback.UserTrackSelection(
                preferredSourceId = "src-1",
                audioTrackId = "aud-1",
            ),
            trackPreviewState = TrackPreviewState.Ready,
            playbackButton = PlaybackButtonState(text = UiText.Raw("播放"), enabled = true),
            playbackTargetRef = MediaRef(ServerId("srv-1"), MediaId("movie-1")),
        )
        val memoizedNames = mapOf(
            "src-1" to "Memoized-1080p",
            "src-2" to "Memoized-2160p",
        )

        composeRule.setContent {
            ProvideAppDisplayLanguage(AppDisplayLanguage.SimplifiedChinese) {
                MaterialTheme(colorScheme = DarkColorScheme) {
                    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        CompositionLocalProvider(LocalOrientationUi provides OrientationUi.PortraitUi) {
                            Surface(modifier = Modifier.width(360.dp).padding(8.dp)) {
                                ActionRow(
                                    state = contentState,
                                    versionDisplayNames = memoizedNames,
                                    onPlay = { _, _, _ -> },
                                    onSelectAudioTrack = {},
                                    onSelectSubtitleTrack = {},
                                    onSelectSource = {},
                                )
                            }
                        }
                        CompositionLocalProvider(LocalOrientationUi provides OrientationUi.LandscapeUi) {
                            Surface(modifier = Modifier.width(720.dp).padding(8.dp)) {
                                ActionRow(
                                    state = contentState,
                                    versionDisplayNames = memoizedNames,
                                    onPlay = { _, _, _ -> },
                                    onSelectAudioTrack = {},
                                    onSelectSubtitleTrack = {},
                                    onSelectSource = {},
                                )
                            }
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()

        assertTrue(
            composeRule.onAllNodesWithText("Memoized-1080p").fetchSemanticsNodes().isNotEmpty(),
            "Portrait ActionRow must display the passed memoized version display name",
        )
        assertTrue(
            composeRule.onAllNodesWithText("版本：Memoized-1080p").fetchSemanticsNodes().isNotEmpty(),
            "Landscape ActionRow must display the passed memoized version display name",
        )
    }

    private fun maybeSaveScreenshot(fileName: String) {
        val dir = System.getenv("YANAMIX_SCREENSHOT_DIR") ?: return
        val image = composeRule.onRoot().captureToImage().toAwtImage()
        val output = File(dir, fileName)
        output.parentFile?.mkdirs()
        assertTrue(ImageIO.write(image, "png", output), "failed to write $output")
    }
}
