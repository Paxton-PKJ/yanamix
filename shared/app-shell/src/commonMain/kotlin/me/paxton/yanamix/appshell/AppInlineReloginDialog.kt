package me.paxton.yanamix.appshell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import me.paxton.yanamix.appshell.navigation.AppNavigationState
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.feature.servermanagement.ServerLoginDialog
import me.paxton.yanamix.feature.servermanagement.ServerManagementDialogMessage
import me.paxton.yanamix.feature.servermanagement.ServerManagementDialogMessageType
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
    inlineLoginBlockedReasonState: MutableState<String?> = remember { mutableStateOf(null) },
    onBlockedReloginDismissed: (ServerId) -> Unit = {},
) {
    val activeServer by activeServerState
    var inlineLoginServerId by inlineLoginServerIdState
    var inlineLoginBlockedReason by inlineLoginBlockedReasonState
    var loggedOutServers by loggedOutServersState
    val contentState = serverManagementState as? ServerManagementUiState.Content
    // 登录弹窗（重新登录）的呈现门控：锁定播放页时不呈现（登录状态本身不变，仅不显示）。
    val inlineServer = if (showDialog) {
        inlineLoginServerId?.let { requestedId ->
            contentState
                ?.servers
                ?.firstOrNull { it.id == requestedId }
        }
    } else {
        null
    }
    LaunchedEffect(showDialog, inlineLoginServerId, contentState, inlineServer) {
        val requestedId = inlineLoginServerId
        if (showDialog && requestedId != null && contentState != null && inlineServer == null) {
            val hadBlockedReason = inlineLoginBlockedReason != null
            inlineLoginServerId = null
            inlineLoginBlockedReason = null
            if (hadBlockedReason) {
                onBlockedReloginDismissed(requestedId)
            }
        }
    }
    inlineServer?.let { server ->
        var showBlockedReason by remember(server.id, inlineLoginBlockedReason) {
            mutableStateOf(inlineLoginBlockedReason != null)
        }
        val effectiveMessage = contentState?.dialogMessage
            ?: inlineLoginBlockedReason
                ?.takeIf { showBlockedReason }
                ?.let { reason ->
                    ServerManagementDialogMessage(
                        text = reason,
                        type = ServerManagementDialogMessageType.Error,
                    )
                }
        ServerLoginDialog(
            title = strings.relogin,
            initialServerUrl = server.baseUrl,
            initialServerName = server.name,
            initialAlternateLines = server.alternateLines,
            operation = contentState?.operation ?: ServerManagementOperation.Idle,
            message = effectiveMessage,
            confirmText = strings.relogin,
            onDismiss = {
                val dismissedBlockedServerId = if (inlineLoginBlockedReason != null) server.id else null
                inlineLoginServerId = null
                inlineLoginBlockedReason = null
                serverManagementHolder.clearDialogMessage()
                if (dismissedBlockedServerId != null) {
                    onBlockedReloginDismissed(dismissedBlockedServerId)
                }
            },
            onDialogMessageCleared = {
                showBlockedReason = false
                serverManagementHolder.clearDialogMessage()
            },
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
                    inlineLoginBlockedReason = null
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
