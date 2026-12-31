package me.paxton.yanamix.appshell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import me.paxton.yanamix.appshell.navigation.AppNavigationState
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.feature.servermanagement.ServerLoginDialog
import me.paxton.yanamix.feature.servermanagement.ServerManagementOperation
import me.paxton.yanamix.feature.servermanagement.ServerManagementStateHolder
import me.paxton.yanamix.feature.servermanagement.ServerManagementUiState

@Composable
internal fun AppInlineReloginDialog(
    showDialog: Boolean,
    inlineLoginServerIdState: MutableState<ServerId?>,
    loggedOutServersState: MutableState<Map<ServerId, String>>,
    activeServerState: State<ServerProfile?>,
    serverManagementHolder: ServerManagementStateHolder,
    serverManagementState: ServerManagementUiState,
    nav: AppNavigationState,
    strings: AppShellStrings,
    requestSidebarServersRefresh: () -> Unit,
) {
    val activeServer by activeServerState
    var inlineLoginServerId by inlineLoginServerIdState
    var loggedOutServers by loggedOutServersState
    // 登录弹窗（重新登录）的呈现门控：锁定播放页时不呈现（登录状态本身不变，仅不显示）。
    val inlineServer = if (showDialog) {
        inlineLoginServerId?.let { requestedId ->
            (serverManagementState as? ServerManagementUiState.Content)
                ?.servers
                ?.firstOrNull { it.id == requestedId }
        }
    } else {
        null
    }
    inlineServer?.let { server ->
        ServerLoginDialog(
            title = strings.relogin,
            initialServerUrl = server.baseUrl,
            initialServerName = server.name,
            initialAlternateLines = server.alternateLines,
            operation = (serverManagementState as? ServerManagementUiState.Content)
                ?.operation
                ?: ServerManagementOperation.Idle,
            message = (serverManagementState as? ServerManagementUiState.Content)?.dialogMessage,
            confirmText = strings.relogin,
            onDismiss = {
                inlineLoginServerId = null
                serverManagementHolder.clearDialogMessage()
            },
            onDialogMessageCleared = serverManagementHolder::clearDialogMessage,
            onTestConnection = serverManagementHolder::testConnection,
            onLogin = { serverName, url, alternateLines, username, password ->
                serverManagementHolder.login(
                    serverName = serverName,
                    serverUrl = url,
                    alternateLines = alternateLines,
                    username = username,
                    password = password,
                ) { authenticated ->
                    inlineLoginServerId = null
                    loggedOutServers = loggedOutServers - authenticated.id
                    if (activeServer?.id == authenticated.id) {
                        nav.setActiveServer(authenticated)
                    }
                    requestSidebarServersRefresh()
                }
            },
        )
    }
}
