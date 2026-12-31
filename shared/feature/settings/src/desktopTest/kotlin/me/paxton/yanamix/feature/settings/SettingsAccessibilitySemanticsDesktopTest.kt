package me.paxton.yanamix.feature.settings

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import kotlin.test.assertEquals
import me.paxton.yanamix.data.player.PlayerInteractionConfig
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.CrossServerRecommendationPreferences
import me.paxton.yanamix.ui.adaptive.InputProfile
import me.paxton.yanamix.ui.adaptive.LocalInputProfile
import me.paxton.yanamix.ui.strings.ProvideAppDisplayLanguage
import org.junit.Rule
import org.junit.Test

class SettingsAccessibilitySemanticsDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun mpvOptionsEditorFieldHasAccessibleLabel() {
        composeRule.setContent {
            ProvideAppDisplayLanguage(AppDisplayLanguage.English) {
                MaterialTheme {
                    MpvOptionsEditorScreen(text = "hwdec=auto", onTextChanged = {})
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("mpv options")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.EditableText))
    }

    @Test
    fun playerInteractionSettingsMergesSwitchRowsAndLabelsMultiplierSlider() {
        composeRule.setContent {
            ProvideAppDisplayLanguage(AppDisplayLanguage.English) {
                CompositionLocalProvider(LocalInputProfile provides InputProfile.Touch) {
                    MaterialTheme {
                        var config by remember {
                            mutableStateOf(
                                PlayerInteractionConfig(
                                    brightnessGestureEnabled = true,
                                    longPressSpeedEnabled = true,
                                    longPressSpeedMultiplier = 2.5f,
                                ),
                            )
                        }
                        PlayerInteractionSettingsScreen(
                            config = config,
                            onConfigChange = { transform -> config = transform(config) },
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        // Every toggle row is a single merged switch (no duplicate inner switch semantics).
        val switchNodes = composeRule.onAllNodes(hasRole(Role.Switch)).fetchSemanticsNodes()
        assertEquals(9, switchNodes.size)

        composeRule.onNodeWithText("Left-side brightness swipe")
            .assert(hasRole(Role.Switch))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Left-side brightness swipe")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Off))

        composeRule.onNode(
            SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo) and
                SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Speed-up rate")),
        ).assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "2.5x"))
    }

    @Test
    fun aggregationSettingsMergesSwitchRows() {
        composeRule.setContent {
            ProvideAppDisplayLanguage(AppDisplayLanguage.English) {
                MaterialTheme {
                    var enabled by remember { mutableStateOf(true) }
                    AggregationSettingsScreen(
                        state = AggregationSettingsUiState(
                            aggregationEnabled = enabled,
                            preferences = CrossServerRecommendationPreferences(),
                        ),
                        onAggregationEnabledChange = { enabled = it },
                        onAutomaticRecommendationEnabledChange = {},
                        onModeSelected = {},
                        onPresetSelected = {},
                        onDetailedOrderChanged = {},
                        onMoveCriterion = { _, _ -> },
                        onResetDetailedOrder = {},
                        onHdrOrderChanged = {},
                        onAudioCodecOrderChanged = {},
                        onDismissError = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        assertEquals(2, composeRule.onAllNodes(hasRole(Role.Switch)).fetchSemanticsNodes().size)
    }

    private fun hasRole(role: Role): SemanticsMatcher =
        SemanticsMatcher.expectValue(SemanticsProperties.Role, role)
}
