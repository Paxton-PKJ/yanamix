package me.paxton.yanamix.feature.servermanagement

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.domain.server.ServerType
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.resolveAppString
import me.paxton.yanamix.domain.settings.AppLanguageSettings

class ServerCardOptionsMenuDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun checkboxOptionsKeepTheMenuExpandedAfterEachToggle() {
        val server = ServerProfile(
            id = ServerId("server-a"),
            name = "家庭服务器",
            baseUrl = "https://example.test",
            type = ServerType.Emby,
            loggedIn = true,
        )
        val content = mutableStateOf(
            ServerManagementUiState.Content(
                servers = listOf(server),
                usernameVisibility = ServerUsernameVisibilityState.Ready(emptySet()),
                lastPlayedVisibility = ServerLastPlayedVisibilityState.Ready(emptySet()),
            ),
        )

        composeRule.setContent {
            MaterialTheme {
                Box(Modifier.width(600.dp).height(480.dp)) {
                    ServerManagementScreen(
                        state = content.value,
                        activeServerId = server.id,
                        onRetry = {},
                        onDialogMessageCleared = {},
                        onTestConnection = {},
                        onLogin = { _, _, _, _, _ -> },
                        onLogout = {},
                        onServerActivated = {},
                        onDeleteServer = {},
                        onServerPinnedToSidebarChanged = { target, pinned ->
                            content.value = content.value.copy(
                                servers = content.value.servers.map { current ->
                                    if (current.id == target.id) current.copy(pinnedToSidebar = pinned) else current
                                },
                            )
                        },
                        onUsernameVisibleChanged = { serverId, visible ->
                            content.value = content.value.copy(
                                usernameVisibility = ServerUsernameVisibilityState.Ready(
                                    content.value.usernameVisibility.readyIds().toggle(serverId, visible),
                                ),
                            )
                        },
                        onLastPlayedVisibleChanged = { serverId, visible ->
                            content.value = content.value.copy(
                                lastPlayedVisibility = ServerLastPlayedVisibilityState.Ready(
                                    content.value.lastPlayedVisibility.readyIds().toggle(serverId, visible),
                                ),
                            )
                        },
                        onDisplayModeChanged = {},
                        onIconPresentationChanged = {},
                        onServerOrderChanged = {},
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

        val serverOptionsDescription = resolveAppString(AppLanguageSettings.lockedDisplayLanguage, AppStrings.server_card_options)
        composeRule.onAllNodesWithContentDescription(
            serverOptionsDescription,
            useUnmergedTree = true,
        ).assertCountEquals(1)
        composeRule.onNodeWithContentDescription(serverOptionsDescription).performClick()

        composeRule.onNodeWithText("钉在侧边栏").performClick()
        composeRule.onNodeWithText("删除").assertExists()
        assertTrue(content.value.servers.single().pinnedToSidebar)

        composeRule.onNodeWithText("显示用户名").performClick()
        composeRule.onNodeWithText("删除").assertExists()
        assertTrue(server.id in content.value.usernameVisibility.readyIds())

        composeRule.onNodeWithText("显示上次观看时间").performClick()
        composeRule.onNodeWithText("删除").assertExists()
        assertTrue(server.id in content.value.lastPlayedVisibility.readyIds())

        composeRule.onNodeWithText("显示用户名").performClick()
        composeRule.onNodeWithText("删除").assertExists()
        assertFalse(server.id in content.value.usernameVisibility.readyIds())
    }

    @Test
    fun listModeStepMoveKeepsMenuOpenDisablesBoundariesAnchorsIndexZeroAndExposesCustomActions() {
        val serverA = testServer("server-a", "服务器甲")
        val serverB = testServer("server-b", "服务器乙")
        val serverC = testServer("server-c", "服务器丙")
        val commits = mutableListOf<List<ServerId>>()
        val content = mutableStateOf(
            ServerManagementUiState.Content(
                servers = listOf(serverA, serverB, serverC),
                displayMode = ServerDisplayMode.List,
            ),
        )

        setServerListContent(content, commits)

        val moveUp = resolveAppString(AppLanguageSettings.lockedDisplayLanguage, AppStrings.common_move_up)
        val moveDown = resolveAppString(AppLanguageSettings.lockedDisplayLanguage, AppStrings.common_move_down)
        val optionsDesc = resolveAppString(AppLanguageSettings.lockedDisplayLanguage, AppStrings.server_card_options)

        // Custom accessibility actions omit invalid boundary directions.
        assertEquals(
            listOf(moveDown),
            customActionLabels(serverCardSharedBoundsTestTag(serverA.id, ServerDisplayMode.List)),
        )
        assertEquals(
            listOf(moveUp, moveDown),
            customActionLabels(serverCardSharedBoundsTestTag(serverB.id, ServerDisplayMode.List)),
        )
        assertEquals(
            listOf(moveUp),
            customActionLabels(serverCardSharedBoundsTestTag(serverC.id, ServerDisplayMode.List)),
        )

        // Open options menu on first server (serverA): Move up disabled, Move down enabled.
        composeRule.onAllNodesWithContentDescription(optionsDesc)[0].performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(moveUp).assertIsNotEnabled()
        composeRule.onNodeWithText(moveDown).assertIsEnabled()

        // Move serverA from index 0 -> 1: menu stays open, new first item (serverB) stays visible in viewport.
        composeRule.onNodeWithText(moveDown).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("删除").assertExists()
        composeRule.onNodeWithText(moveUp).assertIsEnabled()
        composeRule.onNodeWithText(moveDown).assertIsEnabled()
        assertEquals(listOf(serverB.id, serverA.id, serverC.id), commits.last())
        val firstCardBounds = composeRule.onNodeWithTag(serverCardReorderTestTag(serverB.id)).getUnclippedBoundsInRoot()
        assertTrue(firstCardBounds.top >= 0.dp, "交换首项后新首项应留在视口内: $firstCardBounds")

        // Move serverA from index 1 -> 2: menu stays open and Move down disables at last index.
        composeRule.onNodeWithText(moveDown).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("删除").assertExists()
        composeRule.onNodeWithText(moveUp).assertIsEnabled()
        composeRule.onNodeWithText(moveDown).assertIsNotEnabled()
        assertEquals(listOf(serverB.id, serverC.id, serverA.id), commits.last())

        // Invoke custom accessibility action Move up on serverA (now last) to move back to index 1.
        val actions = composeRule.onNodeWithTag(serverCardSharedBoundsTestTag(serverA.id, ServerDisplayMode.List))
            .fetchSemanticsNode().config[SemanticsActions.CustomActions]
        assertEquals(listOf(moveUp), actions.map { it.label })
        composeRule.runOnIdle { actions.single().action() }
        composeRule.waitForIdle()
        assertEquals(listOf(serverB.id, serverA.id, serverC.id), commits.last())
    }

    @Test
    fun gridModeUsesMoveEarlierAndMoveLaterInMenuAndCustomActions() {
        val serverA = testServer("server-a", "服务器甲")
        val serverB = testServer("server-b", "服务器乙")
        val commits = mutableListOf<List<ServerId>>()
        val content = mutableStateOf(
            ServerManagementUiState.Content(
                servers = listOf(serverA, serverB),
                displayMode = ServerDisplayMode.Grid,
            ),
        )

        setServerListContent(content, commits)

        val moveEarlier = resolveAppString(AppLanguageSettings.lockedDisplayLanguage, AppStrings.common_move_earlier)
        val moveLater = resolveAppString(AppLanguageSettings.lockedDisplayLanguage, AppStrings.common_move_later)
        val optionsDesc = resolveAppString(AppLanguageSettings.lockedDisplayLanguage, AppStrings.server_card_options)

        assertEquals(
            listOf(moveLater),
            customActionLabels(serverCardSharedBoundsTestTag(serverA.id, ServerDisplayMode.Grid)),
        )
        assertEquals(
            listOf(moveEarlier),
            customActionLabels(serverCardSharedBoundsTestTag(serverB.id, ServerDisplayMode.Grid)),
        )

        composeRule.onAllNodesWithContentDescription(optionsDesc)[1].performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(moveEarlier).assertIsEnabled()
        composeRule.onNodeWithText(moveLater).assertIsNotEnabled()

        composeRule.onNodeWithText(moveEarlier).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("删除").assertExists()
        composeRule.onNodeWithText(moveEarlier).assertIsNotEnabled()
        composeRule.onNodeWithText(moveLater).assertIsEnabled()
        assertEquals(listOf(listOf(serverB.id, serverA.id)), commits)
    }

    private fun setServerListContent(
        content: androidx.compose.runtime.MutableState<ServerManagementUiState.Content>,
        commits: MutableList<List<ServerId>>,
    ) {
        composeRule.setContent {
            MaterialTheme {
                Box(Modifier.width(600.dp).height(480.dp)) {
                    ServerManagementScreen(
                        state = content.value,
                        activeServerId = content.value.servers.firstOrNull()?.id,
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
                        onServerOrderChanged = { ids ->
                            commits += ids
                            val byId = content.value.servers.associateBy { it.id }
                            content.value = content.value.copy(servers = ids.mapNotNull(byId::get))
                        },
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
        composeRule.waitForIdle()
    }

    private fun customActionLabels(tag: String): List<String> =
        composeRule.onNodeWithTag(tag)
            .fetchSemanticsNode()
            .config[SemanticsActions.CustomActions]
            .map { it.label }

    private fun testServer(id: String, name: String): ServerProfile = ServerProfile(
        id = ServerId(id),
        name = name,
        baseUrl = "https://$id.example.test",
        type = ServerType.Emby,
        loggedIn = true,
    )

    private fun ServerUsernameVisibilityState.readyIds(): Set<ServerId> =
        (this as ServerUsernameVisibilityState.Ready).serverIds

    private fun ServerLastPlayedVisibilityState.readyIds(): Set<ServerId> =
        (this as ServerLastPlayedVisibilityState.Ready).serverIds

    private fun Set<ServerId>.toggle(serverId: ServerId, visible: Boolean): Set<ServerId> =
        if (visible) this + serverId else this - serverId
}
