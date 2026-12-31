package me.paxton.yanamix.feature.servermanagement

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.resolveAppString
import me.paxton.yanamix.domain.settings.AppLanguageSettings

class ServerAddressHintLayoutDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun defaultPortHintReusesReservedGapWithoutShiftingFollowingFields() {
        composeRule.setContent {
            MaterialTheme {
                Box(Modifier.width(720.dp).height(720.dp)) {
                    ServerManagementScreen(
                        state = ServerManagementUiState.Content(
                            servers = emptyList(),
                            usernameVisibility = ServerUsernameVisibilityState.Ready(emptySet()),
                            lastPlayedVisibility = ServerLastPlayedVisibilityState.Ready(emptySet()),
                        ),
                        activeServerId = null,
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

        composeRule.onNodeWithContentDescription(resolveAppString(AppLanguageSettings.lockedDisplayLanguage, AppStrings.server_management_add)).performClick()
        composeRule.waitForIdle()

        val hint = composeRule.onNodeWithText("默认 443，可覆盖")
        hint.assertDoesNotExist()
        val pathBefore = composeRule.onNodeWithText("路径").getUnclippedBoundsInRoot()
        val usernameBefore = composeRule.onNodeWithText("用户名").getUnclippedBoundsInRoot()

        composeRule.onNodeWithText("服务器地址").performTextInput("https://example.test")
        composeRule.waitForIdle()

        hint.assertIsDisplayed()
        assertEquals(
            pathBefore,
            composeRule.onNodeWithText("路径").getUnclippedBoundsInRoot(),
            "默认端口提示应占用地址框恒定保留的 supporting text 间隙，不得把「路径」输入框推下去",
        )
        assertEquals(
            usernameBefore,
            composeRule.onNodeWithText("用户名").getUnclippedBoundsInRoot(),
            "默认端口提示出现不得改变弹窗后续内容位置（即不得撑高弹窗）",
        )
    }
}
