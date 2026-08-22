package me.paxton.yanamix.feature.servermanagement

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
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
                    Box(Modifier.width(600.dp).height(420.dp).testTag(ViewportTag)) {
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
