package me.paxton.yanamix.feature.logviewer

import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import kotlin.test.assertEquals
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.resolveAppString
import me.paxton.yanamix.domain.settings.AppLanguageSettings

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

        composeRule.onNodeWithContentDescription(resolveAppString(AppLanguageSettings.lockedDisplayLanguage, AppStrings.log_viewer_open_folder))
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

        composeRule.onNodeWithContentDescription(resolveAppString(AppLanguageSettings.lockedDisplayLanguage, AppStrings.log_viewer_open_folder))
            .assertDoesNotExist()
        composeRule.onNodeWithContentDescription(resolveAppString(AppLanguageSettings.lockedDisplayLanguage, AppStrings.log_viewer_filter_level_cd))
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

        val clearLogsDescription = resolveAppString(AppLanguageSettings.lockedDisplayLanguage, AppStrings.log_viewer_clear_logs)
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

    @Test
    fun copyAndExportButtonsInvokeCallbacksWhenProvided() {
        var copied = 0
        var exported = 0
        composeRule.setContent {
            LogViewerTrailingActions(
                autoRefreshEnabled = true,
                onToggleAutoRefresh = {},
                onFilterLevelSelected = {},
                onClearLogs = {},
                onCopyLogs = { copied++ },
                onExportLogs = { exported++ },
            )
        }

        composeRule.onNodeWithContentDescription(
            resolveAppString(AppLanguageSettings.lockedDisplayLanguage, AppStrings.log_viewer_copy_logs),
        )
            .assertExists()
            .performClick()
        composeRule.onNodeWithContentDescription(
            resolveAppString(AppLanguageSettings.lockedDisplayLanguage, AppStrings.log_viewer_export_bundle),
        )
            .assertExists()
            .performClick()

        assertEquals(1, copied)
        assertEquals(1, exported)
    }

    @Test
    fun filterMenuMarksLevelsBelowActiveCaptureMinLevelAsNotCaptured() {
        var selectedLevel: LogLevel? = null
        composeRule.setContent {
            LogViewerTrailingActions(
                autoRefreshEnabled = true,
                onToggleAutoRefresh = {},
                onFilterLevelSelected = { selectedLevel = it },
                onClearLogs = {},
                activeCaptureMinLevel = LogLevel.Info,
            )
        }

        val lang = AppLanguageSettings.lockedDisplayLanguage
        composeRule.onNodeWithContentDescription(
            resolveAppString(lang, AppStrings.log_viewer_filter_level_cd),
        ).performClick()
        composeRule.waitForIdle()

        val verboseLabel = resolveAppString(
            lang,
            AppStrings.log_viewer_level_not_captured,
            resolveAppString(lang, AppStrings.log_viewer_level_verbose),
        )
        val debugLabel = resolveAppString(
            lang,
            AppStrings.log_viewer_level_not_captured,
            resolveAppString(lang, AppStrings.log_viewer_level_debug),
        )
        val infoLabel = resolveAppString(lang, AppStrings.log_viewer_level_info)

        composeRule.onNodeWithText(verboseLabel).assertExists()
        composeRule.onNodeWithText(debugLabel).assertExists()
        composeRule.onNodeWithText(infoLabel).assertExists()

        composeRule.onNodeWithText(debugLabel).performClick()
        composeRule.waitForIdle()
        assertEquals(LogLevel.Debug, selectedLevel)
    }
}
