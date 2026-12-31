package me.paxton.yanamix.ui.foundation.component

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import kotlin.test.assertEquals
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.ui.strings.ProvideAppDisplayLanguage
import org.junit.Rule
import org.junit.Test

class FoundationAccessibilitySemanticsDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun titlePrimitivesExposeHeadingSemanticsAndClickableSectionHeaderKeepsButtonRole() {
        composeRule.setContent {
            ProvideAppDisplayLanguage(AppDisplayLanguage.English) {
                MaterialTheme {
                    Column {
                        SectionHeader(title = "Static Section")
                        SectionHeader(title = "Clickable Section", onTitleClick = {})
                        PageBackAction(
                            backLabel = "Back",
                            onBack = {},
                            layout = YanamixNavigationLayout.Rail,
                            contentPadding = PaddingValues(0.dp),
                            contentTopInset = 0.dp,
                            title = "Page Heading",
                        ) {
                            Text("Body")
                        }
                        YanamixDialogTitle(title = "Dialog Heading")
                        YanamixPanelHeader(
                            title = "Panel Heading",
                            onClose = {},
                            closeContentDescription = "Close",
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Static Section")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        composeRule.onNodeWithText("Clickable Section")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
            .assert(hasRole(Role.Button))
        composeRule.onNodeWithText("Page Heading")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        composeRule.onNodeWithText("Dialog Heading")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        composeRule.onNodeWithText("Panel Heading")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
    }

    @Test
    fun actionSurfaceExposesOptionalTabSelectedToggleableAndStateSemantics() {
        composeRule.setContent {
            ProvideAppDisplayLanguage(AppDisplayLanguage.English) {
                MaterialTheme {
                    Column {
                        YanamixActionSurface(
                            onClick = {},
                            role = Role.Tab,
                            selected = true,
                            stateDescription = "Loading",
                        ) {
                            Text("Pack Tab")
                        }
                        YanamixActionSurface(
                            onClick = {},
                            selected = true,
                            toggleableState = ToggleableState.On,
                        ) {
                            Text("Scope Toggle")
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Pack Tab")
            .assert(hasRole(Role.Tab))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, true))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Loading"))

        composeRule.onNodeWithText("Scope Toggle")
            .assert(hasRole(Role.Button))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, true))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))
    }

    @Test
    fun switchCheckboxAndSelectionRowsMergeToSingleFocusableControl() {
        composeRule.setContent {
            ProvideAppDisplayLanguage(AppDisplayLanguage.English) {
                MaterialTheme {
                    var switchChecked by remember { mutableStateOf(false) }
                    var checkboxChecked by remember { mutableStateOf(true) }
                    var selectedOption by remember { mutableStateOf("A") }
                    Column {
                        YanamixSwitchRow(
                            title = "Auto Play",
                            summary = "Play next episode automatically",
                            checked = switchChecked,
                            onCheckedChange = { switchChecked = it },
                        )
                        YanamixCheckboxRow(
                            title = "Include Extras",
                            checked = checkboxChecked,
                            onCheckedChange = { checkboxChecked = it },
                        )
                        Column(modifier = Modifier.selectableGroup()) {
                            YanamixSelectionRow(
                                title = "Option A",
                                selected = selectedOption == "A",
                                onClick = { selectedOption = "A" },
                            )
                            YanamixSelectionRow(
                                title = "Option B",
                                selected = selectedOption == "B",
                                onClick = { selectedOption = "B" },
                            )
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()

        assertEquals(1, composeRule.onAllNodes(hasRole(Role.Switch)).fetchSemanticsNodes().size)
        assertEquals(1, composeRule.onAllNodes(hasRole(Role.Checkbox)).fetchSemanticsNodes().size)
        assertEquals(2, composeRule.onAllNodes(hasRole(Role.RadioButton)).fetchSemanticsNodes().size)
        assertEquals(1, composeRule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup)).fetchSemanticsNodes().size)

        composeRule.onNodeWithText("Auto Play")
            .assert(hasRole(Role.Switch))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Off))
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Auto Play")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))

        composeRule.onNodeWithText("Include Extras")
            .assert(hasRole(Role.Checkbox))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))

        composeRule.onNodeWithText("Option A")
            .assert(hasRole(Role.RadioButton))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, true))
        composeRule.onNodeWithText("Option B")
            .assert(hasRole(Role.RadioButton))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, false))
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Option B")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, true))
    }

    @Test
    fun sliderRowAndDropdownSelectRowExposeLabelsAndLocalizedStates() {
        composeRule.setContent {
            ProvideAppDisplayLanguage(AppDisplayLanguage.English) {
                MaterialTheme {
                    var sliderValue by remember { mutableStateOf(0.5f) }
                    var selectedOption by remember { mutableStateOf("128 MB") }
                    Column {
                        YanamixSliderRow(
                            title = "Blur Radius",
                            value = sliderValue,
                            onValueChange = { sliderValue = it },
                            valueRange = 0f..1f,
                            valueLabel = "50%",
                        )
                        YanamixDropdownSelectRow(
                            title = "Cache Size",
                            options = listOf("64 MB", "128 MB", "256 MB"),
                            selected = selectedOption,
                            label = { it },
                            onSelected = { selectedOption = it },
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNode(
            SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo) and
                SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Blur Radius")),
        ).assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "50%"))

        composeRule.onNodeWithText("Cache Size")
            .assert(hasRole(Role.DropdownList))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "128 MB, collapsed"))
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Cache Size")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "128 MB, expanded"))

        composeRule.onAllNodesWithText("128 MB")
            .fetchSemanticsNodes()
            .any { it.config.getOrNull(SemanticsProperties.Selected) == true }
            .let { hasSelected -> assertEquals(true, hasSelected) }

        composeRule.onNodeWithText("256 MB").assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, false))
    }

    private fun hasRole(role: Role): SemanticsMatcher =
        SemanticsMatcher.expectValue(SemanticsProperties.Role, role)
}
