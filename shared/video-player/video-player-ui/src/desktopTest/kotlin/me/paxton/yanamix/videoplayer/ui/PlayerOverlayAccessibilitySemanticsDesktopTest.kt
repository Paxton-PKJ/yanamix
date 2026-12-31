package me.paxton.yanamix.videoplayer.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.IntSize
import kotlin.test.Test
import kotlin.time.Duration.Companion.seconds
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.ui.mediaselect.MediaVersionNameContext
import me.paxton.yanamix.ui.mediaselect.versionDisplayNames
import me.paxton.yanamix.ui.mediaselect.versionTitle
import me.paxton.yanamix.ui.strings.ProvideAppDisplayLanguage
import me.paxton.yanamix.videoplayer.api.PlayerEpisode
import me.paxton.yanamix.videoplayer.api.PlayerEpisodeContext
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.SelectedTrackState

@OptIn(ExperimentalTestApi::class)
class PlayerOverlayAccessibilitySemanticsDesktopTest {
    @Test
    fun timelineSliderExposesPlaybackLabelAndClockStateDescription() = runComposeUiTest {
        setContent {
            ProvideAppDisplayLanguage(AppDisplayLanguage.English) {
                MaterialTheme {
                    TimelineControlForTest(
                        position = PlayerPosition(position = 65.seconds, duration = 600.seconds),
                        cachedRanges = null,
                        contentColor = Color.White,
                    )
                }
            }
        }
        waitForIdle()

        onNode(
            SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo) and
                SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Playback progress")),
        ).assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "01:05 of 10:00"))
    }

    @Test
    fun sourceMenuAndEpisodeDrawerExposeSelectedAndHeadingSemantics() = runComposeUiTest {
        val sources = listOf(
            PlayerMediaSource(id = "s1", uri = "https://example.invalid/s1", path = "/movies/My Series - 4K.mkv"),
            PlayerMediaSource(id = "s2", uri = "https://example.invalid/s2", path = "/movies/My Series - 1080p.mkv"),
        )
        val episodes = PlayerEpisodeContext(
            seriesTitle = "My Series",
            episodes = listOf(
                PlayerEpisode(id = "ep1", title = "Episode One", seasonNumber = 1, episodeNumber = 1),
                PlayerEpisode(id = "ep2", title = "Episode Two", seasonNumber = 1, episodeNumber = 2),
            ),
            currentIndex = 0,
        )
        val versionContext = MediaVersionNameContext(mediaTitle = "My Series")
        val displayNames = versionDisplayNames(sources, versionContext)
        setContent {
            ProvideAppDisplayLanguage(AppDisplayLanguage.English) {
                MaterialTheme {
                    val strings = playerOverlayStrings()
                    SourceMenu(
                        sources = sources,
                        selected = SelectedTrackState(sourceId = "s1"),
                        versionNameContext = versionContext,
                        strings = strings,
                        contentColor = Color.White,
                        expanded = true,
                        onSourceSelected = {},
                        onExpandedChange = {},
                        overlayViewportSize = IntSize(1280, 720),
                    )
                    EpisodeSelectionButton(
                        episodeContext = episodes,
                        strings = strings,
                        contentColor = Color.White,
                        expanded = true,
                        onExpandedChange = {},
                        overlayViewportSize = IntSize(1280, 720),
                        onPlayEpisode = {},
                    )
                }
            }
        }
        waitForIdle()

        onNodeWithText(sources[0].versionTitle(displayNames))
            .assert(hasRole(Role.Button))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, true))
        onNodeWithText(sources[1].versionTitle(displayNames))
            .assert(hasRole(Role.Button))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, false))

        onNodeWithContentDescription("Close episode list")
            .assert(hasRole(Role.Button))
        onNodeWithText("My Series")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        onNodeWithText("Season 1")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        onNodeWithText("S01E01 · Episode One")
            .assert(hasRole(Role.Button))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, true))
        onNodeWithText("S01E02 · Episode Two")
            .assert(hasRole(Role.Button))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, false))
    }

    private fun hasRole(role: Role): SemanticsMatcher =
        SemanticsMatcher.expectValue(SemanticsProperties.Role, role)
}
