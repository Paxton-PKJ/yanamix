package me.paxton.yanamix.feature.servermanagement

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import kotlin.test.assertTrue
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.domain.server.ServerType
import org.junit.Rule
import org.junit.Test
import sh.calvin.reorderable.DragGestureDetector

class ServerDragAutoScrollDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    private var stealPointer = false

    @Test
    fun productionLongPressDetectorReordersVisibleListItem() {
        val servers = servers(count = 5)
        var committedOrder: List<ServerId>? = null
        renderScreen(
            servers = servers,
            displayMode = ServerDisplayMode.List,
            onOrderChanged = { committedOrder = it },
            dragGestureDetector = DragGestureDetector.LongPress,
        )

        serverCard(servers.first().name).performTouchInput {
            down(center)
            repeat(40) { moveTo(center) }
            repeat(25) { moveBy(Offset(0f, 8f)) }
            up()
        }
        composeRule.waitForIdle()

        assertTrue(
            committedOrder?.indexOf(servers.first().id)?.let { it > 0 } == true,
            "生产 LongPress detector 应完成可见项换位并提交：$committedOrder",
        )
    }

    /**
     * 取消的拖拽不提交、并恢复原顺序。修复前取消回调先交给库：库同步调用 onDragStopped → finishDrag，
     * 顺序已变即提交，并把回滚用的快照清空，随后的回滚读到 null 不执行。
     *
     * 桌面测试的 `cancel()` 不派发事件（SkikoInputDispatcher.enqueueCancel 为空实现），故由祖先在
     * Initial 阶段吞掉后续事件触发 onDragCancel，与上层抢走手势时的生产路径相同。
     */
    @Test
    fun cancelledListDragRestoresOrderWithoutCommitting() {
        val servers = servers(count = 5)
        val commits = mutableListOf<List<ServerId>>()
        renderScreen(
            servers = servers,
            displayMode = ServerDisplayMode.List,
            onOrderChanged = { commits += it },
        )

        // 分段注入（段间 waitForIdle），使库的拖拽开始与换位协程在结束前执行，见 dragServerTowardBottomAndHold。
        val card = serverCard(servers.first().name)
        card.performTouchInput {
            down(center)
            moveBy(Offset(0f, 12f))
        }
        composeRule.waitForIdle()
        repeat(4) {
            card.performTouchInput { repeat(5) { moveBy(Offset(0f, 8f)) } }
            composeRule.waitForIdle()
        }
        val draggedTop = serverCard(servers[0].name).fetchSemanticsNode().boundsInRoot.top
        val passedTop = serverCard(servers[1].name).fetchSemanticsNode().boundsInRoot.top
        assertTrue(passedTop < draggedTop, "拖拽中应已越过下一张卡片：dragged=$draggedTop next=$passedTop")
        stealPointer = true
        card.performTouchInput { moveBy(Offset(0f, 8f)) }
        composeRule.waitForIdle()
        card.performTouchInput { up() }
        stealPointer = false
        composeRule.waitForIdle()

        assertTrue(commits.isEmpty(), "取消的拖拽不应提交顺序：$commits")
        val firstTop = serverCard(servers[0].name).fetchSemanticsNode().boundsInRoot.top
        val secondTop = serverCard(servers[1].name).fetchSemanticsNode().boundsInRoot.top
        assertTrue(firstTop < secondTop, "取消后应恢复原顺序：first=$firstTop second=$secondTop")
    }

    @Test
    fun listDragAtBottomEdgeScrollsToInitiallyInvisibleServers() {
        val servers = servers(count = 12)
        var committedOrder: List<ServerId>? = null
        renderScreen(
            servers = servers,
            displayMode = ServerDisplayMode.List,
            onOrderChanged = { committedOrder = it },
        )

        try {
            dragServerTowardBottomAndHold(servers.first().name)
            val visibleServers = visibleServerNames(servers)
            assertTrue(
                visibleServers.any { name -> name in servers.drop(6).map(ServerProfile::name) },
                "列表拖拽停在底部边缘后应滚动并显示初始视口外的服务器：$visibleServers",
            )
        } finally {
            releaseServer(servers.first().name)
        }
        assertTrue(
            committedOrder?.indexOf(servers.first().id)?.let { it > 0 } == true,
            "列表长距离拖拽结束后应提交移动后的顺序：$committedOrder",
        )
    }

    @Test
    fun gridDragAtBottomEdgeScrollsAcrossInitiallyInvisibleRows() {
        val servers = servers(count = 14)
        var committedOrder: List<ServerId>? = null
        renderScreen(
            servers = servers,
            displayMode = ServerDisplayMode.Grid,
            onOrderChanged = { committedOrder = it },
        )

        try {
            dragServerTowardBottomAndHold(servers.first().name)
            val visibleServers = visibleServerNames(servers)
            assertTrue(
                visibleServers.any { name -> name in servers.drop(8).map(ServerProfile::name) },
                "网格拖拽停在底部边缘后应滚动并显示初始视口外的行：$visibleServers",
            )
        } finally {
            releaseServer(servers.first().name)
        }
        assertTrue(
            committedOrder?.indexOf(servers.first().id)?.let { it > 0 } == true,
            "网格长距离拖拽结束后应提交移动后的顺序：$committedOrder",
        )
    }

    private fun dragServerTowardBottomAndHold(serverName: String) {
        val firstCard = serverCard(serverName)
        startLongPress(firstCard)
        firstCard.performTouchInput {
            moveBy(Offset(0f, 280f))
            repeat(120) { moveBy(Offset(0f, 0.1f)) }
        }
    }

    private fun releaseServer(serverName: String) {
        serverCard(serverName).performTouchInput { up() }
        composeRule.waitForIdle()
    }

    private fun startLongPress(card: SemanticsNodeInteraction) {
        card.performTouchInput {
            down(center)
            repeat(40) { moveTo(center) }
            moveBy(Offset(0f, 1f))
        }
        composeRule.waitForIdle()
    }

    private fun visibleServerNames(servers: List<ServerProfile>): List<String> {
        val viewport = composeRule.onNodeWithTag(ViewportTag).fetchSemanticsNode().boundsInRoot
        return servers.mapNotNull { server ->
            val visible = composeRule.onAllNodesWithText(server.name, useUnmergedTree = true)
                .fetchSemanticsNodes()
                .any { node -> node.boundsInRoot.intersects(viewport) }
            server.name.takeIf { visible }
        }
    }

    private fun Rect.intersects(other: Rect): Boolean =
        right > other.left && left < other.right && bottom > other.top && top < other.bottom

    private fun serverCard(name: String): SemanticsNodeInteraction = composeRule.onNodeWithTag(
        serverCardReorderTestTag(ServerId(name)),
        useUnmergedTree = true,
    )

    private fun renderScreen(
        servers: List<ServerProfile>,
        displayMode: ServerDisplayMode,
        onOrderChanged: (List<ServerId>) -> Unit,
        dragGestureDetector: DragGestureDetector = DragGestureDetector.Press,
    ) {
        composeRule.setContent {
            MaterialTheme {
                CompositionLocalProvider(
                    LocalServerCardDragGestureDetector provides dragGestureDetector,
                ) {
                    Box(
                        Modifier
                            .width(600.dp)
                            .height(420.dp)
                            .testTag(ViewportTag)
                            .pointerInput(Unit) {
                                // 取消用例：置 stealPointer 后在 Initial 阶段吞掉事件，子级拖拽走 onDragCancel。
                                awaitPointerEventScope {
                                    while (true) {
                                        val event = awaitPointerEvent(PointerEventPass.Initial)
                                        if (stealPointer) event.changes.forEach { it.consume() }
                                    }
                                }
                            },
                    ) {
                        ServerManagementScreen(
                            state = ServerManagementUiState.Content(
                                servers = servers,
                                displayMode = displayMode,
                                iconPresentation = ServerIconPresentation.Background,
                                usernameVisibility = ServerUsernameVisibilityState.Ready(emptySet()),
                                lastPlayedVisibility = ServerLastPlayedVisibilityState.Ready(emptySet()),
                            ),
                            activeServerId = servers.first().id,
                            onRetry = {},
                            onDialogMessageCleared = {},
                            onTestConnection = {},
                            onLogin = { _, _, _, _, _ -> },
                            onLogout = {},
                            onServerActivated = {},
                            onDeleteServer = {},
                            onServerPinnedToSidebarChanged = { _, _ -> },
                            onUsernameVisibleChanged = { _, _ -> },
                            onLastPlayedVisibleChanged = { _, _ -> },
                            onDisplayModeChanged = {},
                            onIconPresentationChanged = {},
                            onServerOrderChanged = onOrderChanged,
                            onManageIcons = {},
                            onPickServerIcon = {},
                            onOpenCategoryManager = {},
                            onOpenTagEditor = {},
                            onCloseTagEditor = {},
                            onServerCustomTagsChanged = { _, _ -> },
                            onCloseCategoryManager = {},
                            onCategoryVisibleChange = { _, _ -> },
                            onCategoryReorder = {},
                            onOpenAggregationManager = {},
                            onCloseAggregationManager = {},
                            onServerParticipatesInAggregationChange = { _, _ -> },
                            onRefreshServer = {},
                            onRefreshAllServers = {},
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()
    }

    private fun servers(count: Int): List<ServerProfile> = List(count) { index ->
        ServerProfile(
            id = ServerId("server-$index"),
            name = "server-$index",
            baseUrl = "https://server-$index.example.test",
            type = ServerType.Emby,
            loggedIn = true,
        )
    }

    private companion object {
        const val ViewportTag = "server-drag-auto-scroll-viewport"
    }
}
