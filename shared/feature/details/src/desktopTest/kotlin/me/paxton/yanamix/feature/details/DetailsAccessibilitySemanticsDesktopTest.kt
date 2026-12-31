package me.paxton.yanamix.feature.details

import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import kotlin.test.assertEquals
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.EpisodeSummary
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.ui.strings.ProvideAppDisplayLanguage
import me.paxton.yanamix.ui.strings.UiText
import me.paxton.yanamix.videoplayer.api.PlayerAudioTrack
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import org.junit.Rule
import org.junit.Test

class DetailsAccessibilitySemanticsDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun playButtonDeduplicatesLabelAndExposesLoadingDescription() {
        composeRule.setContent {
            ProvideAppDisplayLanguage(AppDisplayLanguage.English) {
                MaterialTheme {
                    Column {
                        PlayButton(
                            button = PlaybackButtonState(
                                text = UiText.Raw("Resume S01E01"),
                                progressFraction = 0.4f,
                                enabled = true,
                            ),
                            onClick = {},
                        )
                        PlayButton(
                            button = PlaybackButtonState(
                                text = UiText.Raw("Loading"),
                                enabled = false,
                                resolving = true,
                            ),
                            onClick = {},
                        )
                        SectionTitle("Episodes")
                        DetailsCardCornerButton(
                            onClick = {},
                            focusReturnRequester = remember { FocusRequester() },
                            contentDescription = "Favorite",
                            icon = Icons.Filled.Favorite,
                            tint = Color.White,
                            loading = true,
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        // Second clipped PlayButtonLabel clears semantics, leaving a single button node with the text.
        composeRule.onAllNodesWithText("Resume S01E01").assertCountEquals(1)
        composeRule.onNodeWithText("Resume S01E01").assert(hasRole(Role.Button))

        composeRule.onNodeWithContentDescription("Loading").assert(hasRole(Role.Button))
        composeRule.onNodeWithText("Episodes")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        composeRule.onNodeWithContentDescription("Favorite")
            .assert(hasRole(Role.Button))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Loading"))
    }

    @Test
    fun trackPickerExposesDropdownRoleStatesAndSelectedOptions() {
        val sources = listOf(
            PlayerMediaSource(id = "src-1", uri = "https://example.invalid/src-1"),
            PlayerMediaSource(id = "src-2", uri = "https://example.invalid/src-2"),
        )
        val tracks = PlayerTracks(
            audio = listOf(
                PlayerAudioTrack(id = "a1", displayName = "Japanese"),
                PlayerAudioTrack(id = "a2", displayName = "English"),
            ),
            subtitles = emptyList(),
        )
        composeRule.setContent {
            ProvideAppDisplayLanguage(AppDisplayLanguage.English) {
                MaterialTheme {
                    Column {
                        TrackSegmentedPicker(
                            sources = sources,
                            versionDisplayNames = mapOf("src-1" to "4K HDR", "src-2" to "1080p SDR"),
                            selectedSourceId = "src-1",
                            tracks = tracks,
                            previewState = TrackPreviewState.Ready,
                            selectedAudioTrackId = "a1",
                            selectedSubtitleTrackId = null,
                            selectionEnabled = true,
                            onSelectSource = {},
                            onSelectAudioTrack = {},
                            onSelectSubtitleTrack = {},
                            fillWidth = false,
                        )
                        ReservedSourceTagRow(source = null)
                    }
                }
            }
        }
        composeRule.waitForIdle()

        // ReservedSourceTagRow hidden placeholder must not emit blank text semantics.
        composeRule.onAllNodesWithText(" ").assertCountEquals(0)

        composeRule.onNodeWithText("Version: 4K HDR")
            .assert(hasRole(Role.DropdownList))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"))
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Version: 4K HDR")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Expanded"))
        composeRule.onNodeWithText("4K HDR")
            .assert(hasRole(Role.Button))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, true))
        composeRule.onNodeWithText("1080p SDR")
            .assert(hasRole(Role.Button))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, false))
    }

    @Test
    fun episodeJumpCapsuleExposesRolesSelectedItemAndClearsHiddenAnchor() {
        val serverId = ServerId("srv")
        val episodes = listOf(
            EpisodeSummary(id = MediaId("e1"), title = "Pilot", seasonNumber = 1, episodeNumber = 1),
            EpisodeSummary(id = MediaId("e2"), title = "Second", seasonNumber = 1, episodeNumber = 2),
        )
        composeRule.setContent {
            ProvideAppDisplayLanguage(AppDisplayLanguage.English) {
                MaterialTheme {
                    var selected by remember { mutableStateOf(MediaRef(serverId, MediaId("e1"))) }
                    EpisodeJumpCapsule(
                        episodes = episodes,
                        selectedEpisodeRef = selected,
                        playbackTargetRef = selected,
                        onSelectEpisode = { selected = MediaRef(serverId, it.id) },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(EpisodeJumpTags.First).assert(hasRole(Role.Button))
        composeRule.onNodeWithTag(EpisodeJumpTags.Middle).assert(hasRole(Role.Button)).performClick()
        composeRule.waitForIdle()

        // Hidden anchor cleared semantics; popup overlay segments and dismiss scrim carry semantics.
        composeRule.onNodeWithTag(EpisodeJumpTags.OverlayMiddle).assert(hasRole(Role.Button))
        composeRule.onNodeWithContentDescription("Close episode jump picker").assert(hasRole(Role.Button))
        composeRule.onNodeWithTag(EpisodeJumpTags.item(1))
            .assert(hasRole(Role.Button))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, true))
        composeRule.onNodeWithTag(EpisodeJumpTags.item(2))
            .assert(hasRole(Role.Button))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, false))
    }

    private fun hasRole(role: Role): SemanticsMatcher =
        SemanticsMatcher.expectValue(SemanticsProperties.Role, role)
}
