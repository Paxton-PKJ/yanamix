package me.paxton.yanamix.feature.settings

import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import me.paxton.yanamix.ui.adaptive.LocalUiFormFactor
import me.paxton.yanamix.ui.adaptive.UiFormFactor
import org.junit.Rule
import org.junit.Test

class DanmakuFontManagerTvDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun fontManagerHidesAddFontActionOnTvFormFactor() {
        setDanmakuSettingsContent(UiFormFactor.Tv)

        composeRule.onNodeWithText("字体管理").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("使用应用内置默认字体").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("添加字体").assertDoesNotExist()
    }

    @Test
    fun fontManagerShowsAddFontActionOnHandheldFormFactor() {
        setDanmakuSettingsContent(UiFormFactor.Handheld)

        composeRule.onNodeWithText("字体管理").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("使用应用内置默认字体").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("添加字体").assertIsDisplayed()
    }

    private fun setDanmakuSettingsContent(formFactor: UiFormFactor) {
        composeRule.setContent {
            CompositionLocalProvider(LocalUiFormFactor provides formFactor) {
                MaterialTheme {
                    Surface(modifier = Modifier.size(width = 640.dp, height = 640.dp)) {
                        DanmakuSettingsScreen(
                            state = DanmakuSettingsUiState(),
                            onToggleEnabled = {},
                            onToggleSource = { _, _ -> },
                            onDeleteSource = {},
                            onAddSource = { _, _ -> },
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
        }
        composeRule.waitForIdle()
    }
}
