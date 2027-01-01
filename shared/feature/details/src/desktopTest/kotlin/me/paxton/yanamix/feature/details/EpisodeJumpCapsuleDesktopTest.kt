package me.paxton.yanamix.feature.details

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import kotlin.test.assertEquals
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.EpisodeSummary
import org.junit.Rule
import org.junit.Test

class EpisodeJumpCapsuleDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val serverId = ServerId("server-1")
    private val episodes = (1..8).map { number ->
        EpisodeSummary(
            id = MediaId("e$number"),
            title = "Episode $number",
            seasonNumber = 1,
            episodeNumber = number,
        )
    }

    @Test
    fun firstButtonJumpsToFirstEpisodeNotPrevious() {
        val selected = mutableStateOf(episodes[3])
        setCapsule(selected)

        tag(EpisodeJumpTags.First).performClick()
        composeRule.runOnIdle {
            assertEquals("e1", selected.value.id.value)
        }
    }

    @Test
    fun lastButtonJumpsToLastEpisodeNotNext() {
        val selected = mutableStateOf(episodes[3])
        setCapsule(selected)

        tag(EpisodeJumpTags.Last).performClick()
        composeRule.runOnIdle {
            assertEquals("e8", selected.value.id.value)
        }
    }

    @Test
    fun clickingCurrentEpisodeOpensPicker() {
        setCapsule(mutableStateOf(episodes[3]))

        tag(EpisodeJumpTags.Middle).performClick()
        composeRule.waitForIdle()
        tag(EpisodeJumpTags.Picker).assertIsDisplayed()
        tag(EpisodeJumpTags.item(4)).assertIsDisplayed()
        composeRule.onNodeWithText("S1E4. Episode 4", substring = true, useUnmergedTree = true)
            .assertIsDisplayed()
    }

    @Test
    fun clickingPickerItemSelectsThatEpisode() {
        val selected = mutableStateOf(episodes[3])
        setCapsule(selected)

        tag(EpisodeJumpTags.Middle).performClick()
        composeRule.waitForIdle()
        tag(EpisodeJumpTags.item(6)).performClick()
        composeRule.runOnIdle {
            assertEquals("e6", selected.value.id.value)
        }
        composeRule.onNodeWithText("S1E6. Episode 6", substring = true, useUnmergedTree = true)
            .assertIsDisplayed()
    }

    @Test
    fun secondClickOnCurrentEpisodeEntersInputAndValidNumberJumps() {
        val selected = mutableStateOf(episodes[3])
        setCapsule(selected)

        openInput()
        tag(EpisodeJumpTags.Input).performTextReplacement("2")
        tag(EpisodeJumpTags.Input).performImeAction()
        composeRule.runOnIdle {
            assertEquals("e2", selected.value.id.value)
        }
    }

    @Test
    fun inputBelowOneClampsToFirst() {
        val selected = mutableStateOf(episodes[3])
        setCapsule(selected)

        openInput()
        tag(EpisodeJumpTags.Input).performTextReplacement("0")
        tag(EpisodeJumpTags.Input).performImeAction()
        composeRule.runOnIdle {
            assertEquals("e1", selected.value.id.value)
        }
    }

    @Test
    fun inputAboveMaxClampsToLast() {
        val selected = mutableStateOf(episodes[3])
        setCapsule(selected)

        openInput()
        tag(EpisodeJumpTags.Input).performTextReplacement("99")
        tag(EpisodeJumpTags.Input).performImeAction()
        composeRule.runOnIdle {
            assertEquals("e8", selected.value.id.value)
        }
    }

    @Test
    fun emptyInputKeepsCurrentSelection() {
        val selected = mutableStateOf(episodes[3])
        setCapsule(selected)

        openInput()
        tag(EpisodeJumpTags.Input).performTextClearance()
        tag(EpisodeJumpTags.Input).performImeAction()
        composeRule.runOnIdle {
            assertEquals("e4", selected.value.id.value)
        }
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun directionCenterKeySubmitsEnteredEpisodeNumber() {
        val selected = mutableStateOf(episodes[3])
        setCapsule(selected)

        openInput()
        tag(EpisodeJumpTags.Input).performTextReplacement("6")
        tag(EpisodeJumpTags.Input).performKeyInput {
            pressKey(Key.DirectionCenter)
        }
        composeRule.runOnIdle {
            assertEquals("e6", selected.value.id.value)
        }
    }

    private fun openInput() {
        tag(EpisodeJumpTags.Middle).performClick()
        composeRule.waitForIdle()
        tag(EpisodeJumpTags.OverlayMiddle).performClick()
        composeRule.waitForIdle()
    }

    private fun tag(value: String) = composeRule.onNodeWithTag(value, useUnmergedTree = true)

    private fun setCapsule(selected: MutableState<EpisodeSummary>) {
        composeRule.setContent {
            MaterialTheme {
                EpisodeJumpCapsule(
                    episodes = episodes,
                    selectedEpisodeRef = MediaRef(serverId, selected.value.id),
                    playbackTargetRef = MediaRef(serverId, selected.value.id),
                    onSelectEpisode = { selected.value = it },
                )
            }
        }
        composeRule.waitForIdle()
    }
}
