package me.paxton.yanamix.feature.logviewer

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogDomain
import me.paxton.yanamix.platform.api.logging.LogEntry
import me.paxton.yanamix.platform.api.logging.LogLevel
import org.junit.Rule
import org.junit.Test

/**
 * 服务器名标签：日志对应的服务器须作为一个 chip 呈现，两级节点同口径。
 *
 * 覆盖的是本轮**新增的可观察行为**——散日志素行此前完全不显示服务器名（只有操作节点显示，且是无底
 * 弱化文字）。操作节点那侧的改动是「无底文字 → 带底 chip」，纯视觉、文本不变，语义树上观察不到差异，
 * 故不为它写文本断言（那会是空测）；这里锁定的是真正从「没有」变成「有」的那一侧。
 */
class LogViewerServerChipDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    /** 无 traceId → buildLogTree 归为 Standalone 素行。 */
    private fun standaloneWithServer(serverName: String?) = LogEntry(
        timestamp = 10_000L,
        level = LogLevel.Info,
        tag = "Test",
        message = "log-body",
        context = LogContext(
            domain = LogDomain.Library,
            operation = "浏览媒体内容",
            extras = serverName?.let { mapOf(LogContext.EXTRA_SERVER_NAME to it) },
        ),
        traceId = null,
    )

    private fun setContent(entry: LogEntry) {
        val nodes = buildLogTree(listOf(entry))
        composeRule.setContent {
            MaterialTheme {
                Box(Modifier.width(600.dp).height(400.dp)) {
                    LogViewerScreen(
                        state = LogViewerUiState.Content(
                            nodes = nodes,
                            totalCount = nodes.size.toLong(),
                            filterLevel = null,
                        ),
                        onFilterLevelSelected = {},
                        onClearLogs = {},
                        trailingActions = {},
                    )
                }
            }
        }
    }

    @Test
    fun standaloneRowShowsServerName() {
        setContent(standaloneWithServer("家庭影院"))

        composeRule.onNodeWithText("家庭影院").assertExists()
    }

    /**
     * 反向约束：拿不到服务器名时不得显示任何占位（如「未知服务器」）。
     *
     * 连接/认证类操作在会话建立前本就没有服务器名，编一个占位会让用户以为存在一台叫那个名字的服务器。
     */
    @Test
    fun standaloneRowWithoutServerNameShowsNoPlaceholder() {
        setContent(standaloneWithServer(null))

        // 本条日志自身的文本仍应渲染，证明确实渲染到了这一行、而非整体没显示。
        composeRule.onNodeWithText("log-body").assertExists()
        composeRule.onNodeWithText("家庭影院").assertDoesNotExist()
    }
}
