package me.paxton.yanamix.feature.servermanagement

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import kotlin.test.assertEquals
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.resolveAppString
import org.junit.Rule
import org.junit.Test

class ServerTagEditorReorderDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun tagChipMenuMovesTagsWithBoundaryDisablingKeepsMenuOpenAndSupportsRemoval() {
        val commits = mutableListOf<List<String>>()
        val editor = mutableStateOf(
            ServerTagEditorUiState(
                serverId = ServerId("server-1"),
                serverName = "家庭服务器",
                tags = listOf("4K", "家庭", "动漫"),
                lastPersistedTags = listOf("4K", "家庭", "动漫"),
            ),
        )

        composeRule.setContent {
            MaterialTheme {
                Box(Modifier.width(640.dp).height(480.dp)) {
                    ServerTagEditorPanel(
                        editor = editor.value,
                        systemTags = listOf("聚合"),
                        onTagsChanged = { updated ->
                            commits += updated
                            editor.value = editor.value.copy(tags = updated)
                        },
                        onDismiss = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val moveLeft = resolveAppString(AppLanguageSettings.lockedDisplayLanguage, AppStrings.common_move_left)
        val moveRight = resolveAppString(AppLanguageSettings.lockedDisplayLanguage, AppStrings.common_move_right)
        val remove = resolveAppString(AppLanguageSettings.lockedDisplayLanguage, AppStrings.common_remove)

        // Custom accessibility actions omit invalid boundary directions.
        assertEquals(
            listOf(moveRight),
            composeRule.onNodeWithText("4K").fetchSemanticsNode().config[SemanticsActions.CustomActions].map { it.label },
        )
        assertEquals(
            listOf(moveLeft, moveRight),
            composeRule.onNodeWithText("家庭").fetchSemanticsNode().config[SemanticsActions.CustomActions].map { it.label },
        )
        assertEquals(
            listOf(moveLeft),
            composeRule.onNodeWithText("动漫").fetchSemanticsNode().config[SemanticsActions.CustomActions].map { it.label },
        )

        // Click first user chip to open its menu: Move left disabled, Move right enabled.
        composeRule.onNodeWithText("4K").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(moveLeft).assertIsNotEnabled()
        composeRule.onNodeWithText(moveRight).assertIsEnabled()
        composeRule.onNodeWithText(remove).assertIsEnabled()

        // Move "4K" right twice while menu stays open.
        composeRule.onNodeWithText(moveRight).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(remove).assertExists()
        composeRule.onNodeWithText(moveLeft).assertIsEnabled()
        composeRule.onNodeWithText(moveRight).assertIsEnabled()
        assertEquals(listOf("家庭", "4K", "动漫"), commits.last())

        composeRule.onNodeWithText(moveRight).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(remove).assertExists()
        composeRule.onNodeWithText(moveLeft).assertIsEnabled()
        composeRule.onNodeWithText(moveRight).assertIsNotEnabled()
        assertEquals(listOf("家庭", "动漫", "4K"), commits.last())

        // Remove "4K" from the menu: closes menu and updates tags.
        composeRule.onNodeWithText(remove).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(remove).assertDoesNotExist()
        assertEquals(listOf("家庭", "动漫"), commits.last())

        // Custom accessibility action Move left on "动漫" swaps it before "家庭".
        val actions = composeRule.onNodeWithText("动漫").fetchSemanticsNode().config[SemanticsActions.CustomActions]
        assertEquals(listOf(moveLeft), actions.map { it.label })
        composeRule.runOnIdle { actions.single().action() }
        composeRule.waitForIdle()
        assertEquals(listOf("动漫", "家庭"), commits.last())

        // Existing one-tap Close icon button still removes a tag directly.
        val removeFamilyDesc = resolveAppString(
            AppLanguageSettings.lockedDisplayLanguage,
            AppStrings.server_tag_editor_remove_tag,
            "家庭",
        )
        composeRule.onNodeWithContentDescription(removeFamilyDesc).performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("动漫"), commits.last())
    }
}
