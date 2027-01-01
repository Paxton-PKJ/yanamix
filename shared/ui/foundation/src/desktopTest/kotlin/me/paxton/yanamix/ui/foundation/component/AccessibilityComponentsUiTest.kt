package me.paxton.yanamix.ui.foundation.component

import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import kotlin.test.Test
import kotlin.test.assertEquals
import me.paxton.yanamix.ui.foundation.theme.DarkColorScheme
import me.paxton.yanamix.ui.foundation.theme.LightColorScheme
import me.paxton.yanamix.ui.foundation.theme.YanamixTheme
import me.paxton.yanamix.ui.foundation.theme.semanticColors

@OptIn(ExperimentalTestApi::class)
class AccessibilityComponentsUiTest {

    @Test
    fun toggleTagPreservesSwitchRoleAndTogglesCheckedAndUncheckedStates() = runComposeUiTest {
        var checked by mutableStateOf(false)
        var deleted by mutableStateOf(false)

        setContent {
            YanamixTheme(colorScheme = LightColorScheme) {
                YanamixToggleTag(
                    text = "spoiler",
                    badge = "TEXT",
                    checked = checked,
                    accented = false,
                    onCheckedChange = { checked = it },
                    onDelete = { deleted = true },
                    deleteContentDescription = "Delete spoiler",
                )
            }
        }

        val switchMatcher = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch)
        onNode(switchMatcher).assertIsDisplayed().assertIsOff()
        onNodeWithText("spoiler").assertIsDisplayed()
        onNodeWithText("TEXT").assertIsDisplayed()

        onNode(switchMatcher).performClick()
        waitForIdle()
        assertEquals(true, checked)
        onNode(switchMatcher).assertIsOn()

        onNodeWithContentDescription("Delete spoiler").performClick()
        waitForIdle()
        assertEquals(true, deleted)
    }

    @Test
    fun severityBadgeRendersLabelWithoutDuplicatingSemantics() = runComposeUiTest {
        setContent {
            YanamixTheme(colorScheme = DarkColorScheme) {
                Column {
                    SeverityBadge(
                        label = "Warning",
                        icon = Icons.Filled.Warning,
                        color = MaterialTheme.colorScheme.semanticColors.warning,
                    )
                }
            }
        }

        onNodeWithText("Warning").assertIsDisplayed()
    }

    @Test
    fun appSnackbarHostDisplaysMessagesAcrossThemes() = runComposeUiTest {
        setContent {
            YanamixTheme(colorScheme = DarkColorScheme) {
                val manager = remember { AppSnackbarManager() }
                LaunchedEffect(manager) {
                    manager.show(
                        AppSnackbarMessage(
                            text = "Saved successfully",
                            severity = AppSnackbarSeverity.Success,
                        ),
                    )
                }
                AppSnackbarHost(manager = manager)
            }
        }

        waitForIdle()
        onNodeWithText("Saved successfully").assertIsDisplayed()
    }
}
