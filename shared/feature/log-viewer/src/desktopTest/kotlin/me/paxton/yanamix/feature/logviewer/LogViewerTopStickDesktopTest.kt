package me.paxton.yanamix.feature.logviewer

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.dp
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogEntry
import me.paxton.yanamix.platform.api.logging.LogLevel
import org.junit.Rule
import org.junit.Test

/**
 * 列表在顶端时，新日志加入必须让视口**保持在顶端**（跟着最新一条走），而不是停在原先那条顶端日志上。
 *
 * 为什么会错：新日志追加到列表**头部**（`buildLogTree` 按时间倒序，最新在前）。Compose 的 LazyColumn 有
 * 「保持首个可见项」的锚定行为——插入到当前首个可见项之前的内容会把它往下推，视口相对那条旧项不动，
 * 于是用户看到的是列表自己往下滚，新日志被顶到看不见的上方。这与日志查看器「实时追加」的语义正相反。
 */
class LogViewerTopStickDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun entry(message: String, timestamp: Long) = LogEntry(
        timestamp = timestamp,
        level = LogLevel.Info,
        tag = "Test",
        message = message,
        context = LogContext(operation = message),
        traceId = "trace-$message",
    )

    /** 造 n 条独立日志，时间倒序（最新在前），与 buildLogTree 的输出口径一致。 */
    private fun nodesOf(messages: List<String>): List<LogNode> =
        buildLogTree(messages.mapIndexed { index, m -> entry(m, timestamp = 10_000L - index) })

    @Test
    fun newestLogStaysVisibleWhenListIsAtTop() {
        val initial = (1..30).map { "log-$it" }
        // newest-1 排在最前（时间最大）；其后是原来的 log-1..log-30。
        val afterAppend = listOf("newest-1") + initial

        var nodes by mutableStateOf(nodesOf(initial))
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

        // 初始：列表在顶端，第一条可见。
        composeRule.onNodeWithText("log-1").assertExists()
        val topBefore = composeRule.onNodeWithText("log-1").fetchSemanticsNode()
            .boundsInRoot.top

        // 追加一条更新的日志到头部。
        nodes = nodesOf(afterAppend)
        composeRule.waitForIdle()

        // 期望：最新一条出现在视口内，且占据原先顶端项的位置（列表仍贴顶）。
        val newestNode = composeRule.onNodeWithText("newest-1").fetchSemanticsNode()
        val newestTop = newestNode.boundsInRoot.top
        assertTrue(
            newestTop < topBefore + 1f,
            "最新日志应出现在原顶端位置（贴顶），实际 top=$newestTop，原顶端 top=$topBefore",
        )
    }

    /**
     * 反向约束：用户已向下翻看历史时，新日志到达**不得**把他拽回顶端。
     *
     * 没有这一条，「无条件 scrollToItem(0)」也能通过上面那个用例，但会造成「翻历史时每来一条日志就被弹回
     * 顶部」——比原 bug 更难用。
     */
    @Test
    fun scrolledAwayFromTopIsNotYankedBack() {
        val initial = (1..30).map { "log-$it" }
        val afterAppend = listOf("newest-1") + initial

        var nodes by mutableStateOf(nodesOf(initial))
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

        // 向下翻看历史：用语义滚动把靠后的项带进视口（比坐标滑动稳定，不受节点边界裁剪影响）。
        composeRule.onNodeWithTag(LogViewerListTestTag)
            .performScrollToNode(hasText("log-20", substring = true))
        composeRule.waitForIdle()
        // 确认确实已离开顶端。
        composeRule.onNodeWithText("log-1").assertDoesNotExist()

        nodes = nodesOf(afterAppend)
        composeRule.waitForIdle()

        // 期望：仍停在历史位置，没有被拽回顶端。这是本用例的核心断言——
        // 若实现改成无条件 scrollToItem(0)，最新一条会出现在视口内，此处即失败。
        composeRule.onNodeWithText("newest-1").assertDoesNotExist()
        composeRule.onNodeWithText("log-1").assertDoesNotExist()
    }
}
