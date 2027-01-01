package me.paxton.yanamix.feature.settings

import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test

class AddDanmakuSourceDialogDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun submittingBothBlankFieldsShowsIndependentFieldErrorsAndClearsEachOnEdit() {
        var submitted: Pair<String, String>? = null
        openAddSourceDialog(onAddSource = { name, address -> submitted = name to address })

        composeRule.onNodeWithText("添加").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("名称不能为空").assertIsDisplayed()
        composeRule.onNodeWithText("地址不能为空").assertIsDisplayed()
        assertEquals(
            "名称不能为空",
            composeRule.onNode(hasSetTextAction() and hasText("显示名称"))
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.Error),
        )
        assertEquals(
            "地址不能为空",
            composeRule.onNode(hasSetTextAction() and hasText("源地址"))
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.Error),
        )
        maybeSaveEnvScreenshot("danmaku-add-source-both-errors.png", dialogTitle = "添加弹幕源")

        composeRule.onNode(hasSetTextAction() and hasText("显示名称")).performTextInput("My Source")
        composeRule.waitForIdle()

        composeRule.onNodeWithText("名称不能为空").assertDoesNotExist()
        assertNull(
            composeRule.onNode(hasSetTextAction() and hasText("显示名称"))
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.Error),
        )
        composeRule.onNodeWithText("地址不能为空").assertIsDisplayed()
        assertEquals(
            "地址不能为空",
            composeRule.onNode(hasSetTextAction() and hasText("源地址"))
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.Error),
        )

        composeRule.onNode(hasSetTextAction() and hasText("源地址")).performTextInput("https://danmaku.example.test")
        composeRule.waitForIdle()

        composeRule.onNodeWithText("地址不能为空").assertDoesNotExist()
        assertNull(
            composeRule.onNode(hasSetTextAction() and hasText("源地址"))
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.Error),
        )

        composeRule.onNodeWithText("添加").performClick()
        composeRule.waitForIdle()

        assertEquals("My Source" to "https://danmaku.example.test", submitted)
    }

    @Test
    fun submittingBlankAddressOnlyMarksAddressFieldNotDisplayName() {
        var submitted: Pair<String, String>? = null
        openAddSourceDialog(onAddSource = { name, address -> submitted = name to address })

        composeRule.onNode(hasSetTextAction() and hasText("显示名称")).performTextInput("Custom Source")
        composeRule.onNodeWithText("添加").performClick()
        composeRule.waitForIdle()

        assertNull(submitted)
        composeRule.onNodeWithText("名称不能为空").assertDoesNotExist()
        assertNull(
            composeRule.onNode(hasSetTextAction() and hasText("显示名称"))
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.Error),
        )
        composeRule.onNodeWithText("地址不能为空").assertIsDisplayed()
        assertEquals(
            "地址不能为空",
            composeRule.onNode(hasSetTextAction() and hasText("源地址"))
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.Error),
        )
    }

    private fun openAddSourceDialog(
        onAddSource: (name: String, address: String) -> Unit,
    ) {
        composeRule.setContent {
            MaterialTheme {
                Surface(modifier = Modifier.size(width = 640.dp, height = 480.dp)) {
                    DanmakuSettingsScreen(
                        state = DanmakuSettingsUiState(sources = emptyList()),
                        onToggleEnabled = {},
                        onToggleSource = { _, _ -> },
                        onDeleteSource = {},
                        onAddSource = onAddSource,
                        onAddBlocklistEntry = { _, _ -> },
                        onRemoveBlocklistEntry = {},
                        onToggleBlocklistEntry = { _, _ -> },
                        onImportFont = { _, _ -> },
                        onDeleteFont = {},
                        onSelectFont = {},
                        onDismissFontError = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("管理弹幕源").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("添加弹幕源").performClick()
        composeRule.waitForIdle()
    }

    private fun maybeSaveEnvScreenshot(fileName: String, dialogTitle: String) {
        val dir = System.getenv("YANAMIX_SCREENSHOT_DIR") ?: return
        val image = composeRule.onNode(
            isRoot() and hasAnyDescendant(hasText(dialogTitle)),
        ).captureToImage().toAwtImage()
        val output = File(dir, fileName)
        output.parentFile?.mkdirs()
        assertTrue(ImageIO.write(image, "png", output), "failed to write $output")
    }
}
