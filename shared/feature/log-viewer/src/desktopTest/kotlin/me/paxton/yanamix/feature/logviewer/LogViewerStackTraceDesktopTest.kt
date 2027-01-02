package me.paxton.yanamix.feature.logviewer

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogDomain
import me.paxton.yanamix.platform.api.logging.LogEntry
import me.paxton.yanamix.platform.api.logging.LogLevel
import org.junit.Rule
import org.junit.Test

class LogViewerStackTraceDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun setContent(vararg entries: LogEntry) {
        val nodes = buildLogTree(entries.toList())
        composeRule.setContent {
            MaterialTheme {
                Box(Modifier.width(700.dp).height(600.dp)) {
                    LogViewerScreen(
                        state = LogViewerUiState.Content(
                            nodes = nodes,
                            totalCount = entries.size.toLong(),
                            filterLevel = null,
                        ),
                        onFilterLevelSelected = {},
                        trailingActions = {},
                    )
                }
            }
        }
    }

    @Test
    fun standaloneRowShowsCollapsedStackTraceToggleAndExpandsOnClick() {
        val trace = "java.lang.IllegalStateException: boom\n\tat me.paxton.StandaloneFrame(Test.kt:12)"
        setContent(
            LogEntry(
                timestamp = 10_000L,
                level = LogLevel.Error,
                tag = "StandaloneTag",
                message = "Standalone failure",
                throwableMessage = "IllegalStateException: boom",
                stackTrace = trace,
                traceId = null,
            ),
        )

        // Default state: throwable message visible, stack trace collapsed with button & state semantics.
        composeRule.onNodeWithText("IllegalStateException: boom").assertExists()
        composeRule.onNodeWithText(trace).assertDoesNotExist()
        composeRule.onNodeWithText("显示堆栈跟踪")
            .assertExists()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "已折叠"))
            .performClick()

        // Expanded state: stack trace rendered, toggle label & stateDescription updated.
        composeRule.onNodeWithText(trace).assertExists()
        composeRule.onNodeWithText("隐藏堆栈跟踪")
            .assertExists()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "已展开"))
            .performClick()

        // Collapsed again.
        composeRule.onNodeWithText(trace).assertDoesNotExist()
        composeRule.onNodeWithText("显示堆栈跟踪")
            .assertExists()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "已折叠"))
    }

    @Test
    fun standaloneRowShowsToggleWhenThrowableMessageIsNullButStackTraceIsNonBlank() {
        val trace = "java.lang.RuntimeException\n\tat me.paxton.NullMessageFrame(Test.kt:34)"
        setContent(
            LogEntry(
                timestamp = 10_000L,
                level = LogLevel.Error,
                tag = "NoMsgTag",
                message = "Failure without throwableMessage",
                throwableMessage = null,
                stackTrace = trace,
                traceId = null,
            ),
        )

        composeRule.onNodeWithText(trace).assertDoesNotExist()
        composeRule.onNodeWithText("显示堆栈跟踪")
            .assertExists()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "已折叠"))
            .performClick()

        composeRule.onNodeWithText(trace).assertExists()
        composeRule.onNodeWithText("隐藏堆栈跟踪").assertExists()
    }

    @Test
    fun standaloneRowOmitsToggleWhenStackTraceIsNullOrBlank() {
        setContent(
            LogEntry(
                timestamp = 10_000L,
                level = LogLevel.Error,
                tag = "NullTraceTag",
                message = "Failure with null trace",
                throwableMessage = "IOException: offline",
                stackTrace = null,
                traceId = null,
                sequence = 1L,
            ),
            LogEntry(
                timestamp = 11_000L,
                level = LogLevel.Warning,
                tag = "BlankTraceTag",
                message = "Failure with blank trace",
                throwableMessage = "IOException: blank",
                stackTrace = "   \n  ",
                traceId = null,
                sequence = 2L,
            ),
        )

        composeRule.onNodeWithText("IOException: offline").assertExists()
        composeRule.onNodeWithText("IOException: blank").assertExists()
        composeRule.onNodeWithText("显示堆栈跟踪").assertDoesNotExist()
        composeRule.onNodeWithText("隐藏堆栈跟踪").assertDoesNotExist()
    }

    @Test
    fun logEntryCardInsideOperationShowsCollapsedToggleAndExpandsOnClick() {
        val trace = "java.io.IOException: reset\n\tat me.paxton.OperationCardFrame(Repo.kt:99)"
        setContent(
            LogEntry(
                timestamp = 20_000L,
                level = LogLevel.Error,
                tag = "RepoTag",
                message = "Operation failed",
                throwableMessage = "IOException: reset",
                stackTrace = trace,
                context = LogContext(domain = LogDomain.Library, operation = "加载媒体库"),
                traceId = "trace-op-stack",
            ),
        )

        // Expand the parent OperationCard first.
        composeRule.onNodeWithText("加载媒体库").assertExists().performClick()

        // Inside LogEntryCard: throwable message visible, stack trace collapsed by default.
        composeRule.onNodeWithText("IOException: reset").assertExists()
        composeRule.onNodeWithText(trace).assertDoesNotExist()
        composeRule.onNodeWithText("显示堆栈跟踪")
            .assertExists()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "已折叠"))
            .performClick()

        // Expanded inside LogEntryCard.
        composeRule.onNodeWithText(trace).assertExists()
        composeRule.onNodeWithText("隐藏堆栈跟踪")
            .assertExists()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "已展开"))
    }

    @Test
    fun logEntryCardInsideOperationOmitsToggleWhenStackTraceIsNull() {
        setContent(
            LogEntry(
                timestamp = 20_000L,
                level = LogLevel.Error,
                tag = "RepoTag",
                message = "Operation failed without trace",
                throwableMessage = "IOException: no trace",
                stackTrace = null,
                context = LogContext(domain = LogDomain.Library, operation = "同步数据"),
                traceId = "trace-op-notrace",
            ),
        )

        composeRule.onNodeWithText("同步数据").assertExists().performClick()

        composeRule.onNodeWithText("IOException: no trace").assertExists()
        composeRule.onNodeWithText("显示堆栈跟踪").assertDoesNotExist()
        composeRule.onNodeWithText("隐藏堆栈跟踪").assertDoesNotExist()
    }
}
