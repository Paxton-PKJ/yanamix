package me.paxton.yanamix.feature.logviewer

import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import org.junit.Rule
import org.junit.Test
import kotlin.test.assertEquals

class LogViewerTrailingActionsDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun revealButtonShownWhenCallbackProvided() {
        var clicked = 0
        composeRule.setContent {
            LogViewerTrailingActions(
                autoRefreshEnabled = true,
                onToggleAutoRefresh = {},
                onFilterLevelSelected = {},
                onClearLogs = {},
                onRevealLogDirectory = { clicked++ },
            )
        }

        composeRule.onNodeWithContentDescription("打开日志目录").assertExists().performClick()
        assertEquals(1, clicked)
    }

    @Test
    fun revealButtonHiddenWhenCallbackNull() {
        composeRule.setContent {
            LogViewerTrailingActions(
                autoRefreshEnabled = true,
                onToggleAutoRefresh = {},
                onFilterLevelSelected = {},
                onClearLogs = {},
                onRevealLogDirectory = null,
            )
        }

        composeRule.onNodeWithContentDescription("打开日志目录").assertDoesNotExist()
    }
}
