package me.paxton.yanamix.feature.logviewer

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.Test

/**
 * mpv 搜索框的文本由 UI 层同步持有，不等筛选结果回流。
 *
 * 修复前输入框 `value = state.filter.query`：筛选要经后台建树后才回到 state，回流之前的每次重组都把
 * 输入框打回旧值，快速输入会丢字。这里让 state 永不更新（等价于结果尚未回流），修复前输入框
 * 始终显示空串。
 */
class MpvLogSearchFieldDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun typedTextStaysVisibleBeforeFilteredResultReturns() {
        val queries = mutableListOf<String>()
        val frozen = MpvLogViewerUiState.Content(
            sessions = emptyList(),
            totalCount = 0,
            matchedCount = 0,
            availableModules = emptyList(),
            filter = MpvLogFilter(),
        )
        composeRule.setContent {
            MaterialTheme {
                MpvLogViewerScreen(
                    state = frozen,
                    onQueryChange = { queries += it },
                    onMinLevelSelected = {},
                    onToggleModule = {},
                    onClearModuleSelection = {},
                )
            }
        }

        val field = composeRule.onNode(hasSetTextAction())
        field.performTextInput("vo")
        composeRule.waitForIdle()
        field.performTextInput("/gpu")
        composeRule.waitForIdle()

        field.assert(
            SemanticsMatcher("EditableText == vo/gpu") { node ->
                node.config.getOrNull(SemanticsProperties.EditableText)?.toString() == "vo/gpu"
            },
        )
        assertEquals("vo/gpu", queries.last(), "每次输入都应把完整文本交给筛选")
    }
}
