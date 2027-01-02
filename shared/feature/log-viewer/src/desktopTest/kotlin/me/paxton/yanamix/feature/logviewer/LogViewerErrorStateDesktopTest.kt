package me.paxton.yanamix.feature.logviewer

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import kotlin.test.assertEquals
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.ui.strings.ProvideAppDisplayLanguage
import org.junit.Rule
import org.junit.Test

class LogViewerErrorStateDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun logViewerScreenRendersErrorStateAndInvokesRetry() {
        var retryClicks = 0
        composeRule.setContent {
            ProvideAppDisplayLanguage(AppDisplayLanguage.English) {
                MaterialTheme {
                    LogViewerScreen(
                        state = LogViewerUiState.Error("Failed to read application log"),
                        onFilterLevelSelected = {},
                        trailingActions = {},
                        onRetry = { retryClicks++ },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Failed to read application log").assertIsDisplayed()
        composeRule.onNodeWithText("Retry").assertIsDisplayed().performClick()
        assertEquals(1, retryClicks)
    }

    @Test
    fun mpvLogViewerScreenRendersErrorStateIndependentlyAndInvokesRetry() {
        var retryClicks = 0
        composeRule.setContent {
            ProvideAppDisplayLanguage(AppDisplayLanguage.English) {
                MaterialTheme {
                    MpvLogViewerScreen(
                        state = MpvLogViewerUiState.Error("Failed to read MPV log"),
                        onQueryChange = {},
                        onMinLevelSelected = {},
                        onToggleModule = {},
                        onClearModuleSelection = {},
                        onRetry = { retryClicks++ },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Failed to read MPV log").assertIsDisplayed()
        composeRule.onNodeWithText("Retry").assertIsDisplayed().performClick()
        assertEquals(1, retryClicks)
    }
}
