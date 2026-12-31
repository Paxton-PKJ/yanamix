package me.paxton.yanamix.feature.logviewer

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import me.paxton.yanamix.platform.api.logging.LogDomain
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.videoplayer.api.diagnostics.MpvLogEntry
import me.paxton.yanamix.videoplayer.api.diagnostics.MpvLogLevel
import org.junit.Rule
import org.junit.Test

/**
 * Business-level UI acceptance tests for log entry and MPV session/module counts rendered by
 * [LogViewerScreen] and [MpvLogViewerScreen].
 */
class LogViewerCountAcceptanceDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun appLogViewerOperationNodesCoverZeroOneTwoEntryCounts() {
        val nodes = listOf(0, 1, 2).map { count ->
            LogNode.Operation(
                traceId = "trace-$count",
                title = "操作-$count",
                domain = LogDomain.Library,
                pageScope = null,
                operation = "op-$count",
                children = emptyList(),
                entryCount = count,
                maxLevel = LogLevel.Info,
                sortTimestamp = 10_000L + count,
            )
        }

        composeRule.setContent {
            MaterialTheme {
                Box(Modifier.width(720.dp).height(480.dp)) {
                    LogViewerScreen(
                        state = LogViewerUiState.Content(
                            nodes = nodes,
                            totalCount = 3L,
                            filterLevel = null,
                        ),
                        onFilterLevelSelected = {},
                        trailingActions = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("0 条").assertExists()
        composeRule.onNodeWithText("1 条").assertExists()
        composeRule.onNodeWithText("2 条").assertExists()
    }

    @Test
    fun mpvLogViewerSessionAndModuleCountsCoverZeroOneTwoAndDistinctTotals() {
        val moduleA = MpvModuleNode(
            prefix = "vo/gpu-next",
            entries = listOf(mpvEntry(sequence = 1L, sessionId = 3L, prefix = "vo/gpu-next", line = "init 100% %s")),
            maxLevel = MpvLogLevel.Info,
        )
        val moduleB = MpvModuleNode(
            prefix = "ffmpeg/demuxer",
            entries = listOf(
                mpvEntry(sequence = 2L, sessionId = 3L, prefix = "ffmpeg/demuxer", line = "open 50% %d"),
                mpvEntry(sequence = 3L, sessionId = 3L, prefix = "ffmpeg/demuxer", line = "ready %1\$s"),
            ),
            maxLevel = MpvLogLevel.Warn,
        )
        val sessions = listOf(
            MpvSessionNode(
                sessionId = 1L,
                label = "空会话",
                startedAt = 10_000L,
                entryCount = 0,
                maxLevel = MpvLogLevel.Info,
                modules = emptyList(),
                sortTimestamp = 10_000L,
            ),
            MpvSessionNode(
                sessionId = 2L,
                label = "单模块会话",
                startedAt = 20_000L,
                entryCount = 1,
                maxLevel = MpvLogLevel.Info,
                modules = listOf(moduleA.copy(entries = listOf(mpvEntry(sequence = 4L, sessionId = 2L, prefix = "cplayer", line = "ok")))),
                sortTimestamp = 20_000L,
            ),
            // Distinct module count (2) vs entry count (3) verifies argument placement (%1$d vs %2$d).
            MpvSessionNode(
                sessionId = 3L,
                label = "多模块会话",
                startedAt = 30_000L,
                entryCount = 3,
                maxLevel = MpvLogLevel.Warn,
                modules = listOf(moduleA, moduleB),
                sortTimestamp = 30_000L,
            ),
        )

        composeRule.setContent {
            MaterialTheme {
                Box(Modifier.width(720.dp).height(640.dp)) {
                    MpvLogViewerScreen(
                        state = MpvLogViewerUiState.Content(
                            sessions = sessions,
                            totalCount = 4,
                            matchedCount = 4,
                            availableModules = emptyList(),
                            filter = MpvLogFilter(),
                        ),
                        onQueryChange = {},
                        onMinLevelSelected = {},
                        onToggleModule = {},
                        onClearModuleSelection = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("0 模块 · 0 条").assertExists()
        composeRule.onNodeWithText("1 模块 · 1 条").assertExists()
        composeRule.onNodeWithText("2 模块 · 3 条").assertExists()

        // Expand session 3 to verify per-module log counts (1 and 2) and percent-containing preview line.
        composeRule.onNodeWithText("多模块会话").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("1 条").assertExists()
        composeRule.onNodeWithText("2 条").assertExists()
        composeRule.onNodeWithText("init 100% %s").assertExists()
    }

    private fun mpvEntry(
        sequence: Long,
        sessionId: Long,
        prefix: String,
        line: String,
    ) = MpvLogEntry(
        sequence = sequence,
        timestamp = 30_000L + sequence,
        sessionId = sessionId,
        level = MpvLogLevel.Info,
        rawLevel = 30,
        prefix = prefix,
        line = line,
        instanceHandle = 1L,
    )
}
