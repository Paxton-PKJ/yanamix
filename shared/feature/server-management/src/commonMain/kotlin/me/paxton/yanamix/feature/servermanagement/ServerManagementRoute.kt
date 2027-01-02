package me.paxton.yanamix.feature.servermanagement

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import me.paxton.yanamix.domain.server.ServerProfile

@Composable
fun ServerManagementRoute(
    holder: ServerManagementStateHolder,
    onServerActivated: (ServerProfile) -> Unit,
    onManageIcons: () -> Unit,
    onPickServerIcon: (ServerProfile) -> Unit,
    activeServerId: me.paxton.yanamix.domain.id.ServerId? = null,
    blockedServerIds: Set<me.paxton.yanamix.domain.id.ServerId> = emptySet(),
    requestedEditServerId: me.paxton.yanamix.domain.id.ServerId? = null,
    onRequestedEditServerHandled: () -> Unit = {},
    onSidebarServersChanged: () -> Unit = {},
    onServerLoggedOut: (ServerProfile) -> Unit = {},
    onServerDeleted: (ServerProfile) -> Unit = {},
) {
    val state by holder.state.collectAsState()

    ServerManagementScreen(
        state = state,
        activeServerId = activeServerId,
        blockedServerIds = blockedServerIds,
        requestedEditServerId = requestedEditServerId,
        onRequestedEditServerHandled = onRequestedEditServerHandled,
        onRetry = { holder.retry() },
        onMessageCleared = { holder.clearMessage() },
        onTagEditorMessageCleared = { holder.clearTagEditorMessage() },
        onDialogMessageCleared = { holder.clearDialogMessage() },
        onTestConnection = { serverUrl -> holder.testConnection(serverUrl) },
        onLogin = { serverName, url, alternateLines, username, password ->
            holder.login(serverName, url, alternateLines, username, password, onServerActivated)
        },
        onLogout = { server ->
            holder.logout(server) {
                onSidebarServersChanged()
                onServerLoggedOut(server)
            }
        },
        onServerActivated = { server -> holder.activateServer(server, onServerActivated) },
        onDeleteServer = { server ->
            holder.deleteServer(server) { deleted ->
                onSidebarServersChanged()
                onServerDeleted(deleted)
            }
        },
        onServerPinnedToSidebarChanged = { server, pinned ->
            holder.updateServerPinnedToSidebar(server, pinned, onSidebarServersChanged)
        },
        onUsernameVisibleChanged = { serverId, visible -> holder.setUsernameVisible(serverId, visible) },
        onLastPlayedVisibleChanged = { serverId, visible -> holder.setLastPlayedVisible(serverId, visible) },
        onDisplayModeChanged = { mode -> holder.setDisplayMode(mode) },
        onIconPresentationChanged = { presentation -> holder.setIconPresentation(presentation) },
        onServerOrderChanged = { serverIds -> holder.reorderServers(serverIds) },
        onManageIcons = onManageIcons,
        onPickServerIcon = onPickServerIcon,
        onOpenCategoryManager = { server -> holder.openCategoryManager(server) },
        onOpenTagEditor = { server -> holder.openTagEditor(server) },
        onCloseTagEditor = { holder.closeTagEditor() },
        onServerCustomTagsChanged = { serverId, tags -> holder.replaceServerCustomTags(serverId, tags) },
        onCloseCategoryManager = { holder.closeCategoryManager() },
        onRetryCategoryManager = { holder.retryCategoryManager() },
        onCategoryVisibleChange = { libraryId, visible -> holder.setCategoryVisible(libraryId, visible) },
        onCategoryReorder = { orderedIds -> holder.reorderCategories(orderedIds) },
        onOpenAggregationManager = { holder.openAggregationManager() },
        onCloseAggregationManager = { holder.closeAggregationManager() },
        onServerParticipatesInAggregationChange = { serverId, participates ->
            holder.setServerParticipatesInAggregation(serverId, participates)
        },
        onRefreshServer = { serverId -> holder.refreshServer(serverId) },
        onRefreshAllServers = { holder.refreshAllServers() },
    )
}
