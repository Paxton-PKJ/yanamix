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
 * 后台来源（同步 / 会话恢复）的 chip 呈现：首位用中性色，并紧随一个**功能 chip**（业务域）。
 *
 * 覆盖的是本轮真正新增的可观察行为——功能 chip 此前不存在。中性色本身是纯视觉，语义树上观察不到
 * 差异，故不为它写空测（与 [LogViewerServerChipDesktopTest] 同一取舍），配色交真机核验。
 */
class LogViewerOriginChipDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun entry(
        pageScope: String?,
        domain: LogDomain?,
        traceId: String?,
    ) = LogEntry(
        timestamp = 10_000L,
        level = LogLevel.Info,
        tag = "Test",
        message = "log-body",
        context = LogContext(domain = domain, operation = "同步收藏队列操作"),
        traceId = traceId,
        pageScope = pageScope,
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
    fun syncOriginNodeShowsOriginAndFunctionChips() {
        setContent(entry(pageScope = LogEntry.PAGE_SCOPE_SYNC, domain = LogDomain.Favorites, traceId = "trace-1"))

        composeRule.onNodeWithText("同步").assertExists()
        composeRule.onNodeWithText("收藏").assertExists()
    }

    /**
     * 反向护栏（最重要）：功能 chip 只对两个保留取值放开。页面节点的域标注并不可靠——缓存层多处硬写
     * `LogDomain.Library`，给它加功能 chip 会显出「收藏页 [收藏][媒体库]」这类用户可见的矛盾。
     */
    @Test
    fun pageScopedNodeDoesNotGetAFunctionChip() {
        setContent(entry(pageScope = "Details", domain = LogDomain.Library, traceId = "trace-1"))

        composeRule.onNodeWithText("媒体详情").assertExists()
        composeRule.onNodeWithText("媒体库").assertDoesNotExist()
    }

    /**
     * 素行侧的**镜像**反向护栏（ADR-0048 决策 19d「两处口径一致」）：素行同样不得为非页面归属的
     * pageScope 显示功能 chip——否则「同一条日志在树里没有功能 chip、平铺时却多出一个」，会显得像
     * 两处口径不一致。
     */
    @Test
    fun standaloneRowWithPageScopeDoesNotGetAFunctionChip() {
        setContent(entry(pageScope = "Details", domain = LogDomain.Library, traceId = null))

        composeRule.onNodeWithText("媒体详情").assertExists()
        composeRule.onNodeWithText("媒体库").assertDoesNotExist()
    }

    @Test
    fun sessionRestoreOriginNodeShowsBothChips() {
        setContent(
            entry(pageScope = LogEntry.PAGE_SCOPE_SESSION_RESTORE, domain = LogDomain.Server, traceId = "trace-1"),
        )

        composeRule.onNodeWithText("会话恢复").assertExists()
        composeRule.onNodeWithText("服务器").assertExists()
    }

    /** 素行侧同口径（ADR-0048 决策 19d）：同一条日志在树里与平铺时必须显示同一组 chip。 */
    @Test
    fun standaloneRowFollowsTheSameOriginRule() {
        setContent(entry(pageScope = LogEntry.PAGE_SCOPE_SYNC, domain = LogDomain.Favorites, traceId = null))

        composeRule.onNodeWithText("同步").assertExists()
        composeRule.onNodeWithText("收藏").assertExists()
    }
}
