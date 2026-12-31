package me.paxton.yanamix.feature.servermanagement

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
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

    private fun ServerUsernameVisibilityState.readyIds(): Set<ServerId> =
        (this as ServerUsernameVisibilityState.Ready).serverIds

    private fun ServerLastPlayedVisibilityState.readyIds(): Set<ServerId> =
        (this as ServerLastPlayedVisibilityState.Ready).serverIds

    private fun Set<ServerId>.toggle(serverId: ServerId, visible: Boolean): Set<ServerId> =
        if (visible) this + serverId else this - serverId
}
