package me.paxton.yanamix.feature.logviewer

import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import me.paxton.yanamix.ui.foundation.i18n.currentLocalizedAppText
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

        composeRule.onNodeWithContentDescription(currentLocalizedAppText("打开日志目录", "Open log folder"))
            .assertExists()
            .performClick()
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

        composeRule.onNodeWithContentDescription(currentLocalizedAppText("打开日志目录", "Open log folder"))
            .assertDoesNotExist()
        composeRule.onNodeWithContentDescription(currentLocalizedAppText("筛选日志等级", "Filter log level"))
            .assertExists()
    }

    /**
     * 清空日志是不可撤销操作，必须先确认。
     *
     * 9318e74b 把清空按钮移到顶栏时改成直接调用 onClearLogs，页面里的确认对话框从此不可达（没有任何地方
     * 再把 showClearDialog 置 true）。修复前点一下按钮就会清空，本用例在第一处断言失败。
     */
    @Test
    fun clearAsksForConfirmationAndOnlyConfirmClears() {
        var cleared = 0
        composeRule.setContent {
            LogViewerTrailingActions(
                autoRefreshEnabled = true,
                onToggleAutoRefresh = {},
                onFilterLevelSelected = {},
                onClearLogs = { cleared++ },
            )
        }

        val clearLogsDescription = currentLocalizedAppText("清空日志", "Clear logs")
        composeRule.onNodeWithContentDescription(clearLogsDescription).performClick()
        composeRule.waitForIdle()
        assertEquals(0, cleared, "点清空按钮只应弹出确认，不应直接清空")
        composeRule.onNodeWithText("确定要清空所有日志吗？此操作不可撤销。").assertExists()

        composeRule.onNodeWithText("取消").performClick()
        composeRule.waitForIdle()
        assertEquals(0, cleared, "取消确认不应清空")
        composeRule.onNodeWithText("确定要清空所有日志吗？此操作不可撤销。").assertDoesNotExist()

        composeRule.onNodeWithContentDescription(clearLogsDescription).performClick()
        composeRule.onNodeWithText("确认清空").performClick()
        composeRule.waitForIdle()
        assertEquals(1, cleared, "确认后应清空一次")
    }
}
