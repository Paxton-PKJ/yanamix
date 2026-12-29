package me.paxton.yanamix.appshell

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import me.paxton.yanamix.appshell.navigation.AppNavigationState
import me.paxton.yanamix.appshell.navigation.LocalAppNavigationEntry
import me.paxton.yanamix.appshell.route.AppRoute
import me.paxton.yanamix.domain.repository.IconPackRepository
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.feature.iconmanagement.IconManagementMode
import me.paxton.yanamix.feature.iconmanagement.IconManagementRoute
import me.paxton.yanamix.feature.iconmanagement.IconManagementStateHolder
import me.paxton.yanamix.feature.iconmanagement.IconManagementTopBarActions
import me.paxton.yanamix.feature.servermanagement.ServerManagementRoute
import me.paxton.yanamix.feature.servermanagement.ServerManagementStateHolder
import me.paxton.yanamix.ui.foundation.component.YanamixNavigationLayout
import me.paxton.yanamix.ui.foundation.component.PageBackAction
import androidx.compose.runtime.MutableState

@Composable
internal fun ServerManagementEntryContent(
    pendingServerLoginIdState: MutableState<ServerId?>,
    loggedOutServersState: MutableState<Map<ServerId, String>>,
    nav: AppNavigationState,
    padding: PaddingValues,
    activeServerState: State<ServerProfile?>,
    blockedSyncServers: Set<String>,
    serverManagementHolder: ServerManagementStateHolder,
    requestSidebarServersRefresh: () -> Unit,
) {
    val activeServer by activeServerState
    var pendingServerLoginId by pendingServerLoginIdState
    var loggedOutServers by loggedOutServersState
    Box(Modifier.fillMaxSize().padding(padding)) {
        ServerManagementRoute(
            holder = serverManagementHolder,
            activeServerId = activeServer?.id,
            blockedServerIds = blockedSyncServers.map(::ServerId).toSet(),
            onServerActivated = { server ->
                pendingServerLoginId = null
                loggedOutServers = loggedOutServers - server.id
                nav.setActiveServer(server)
                requestSidebarServersRefresh()
                nav.navigateTo(AppRoute.Library)
            },
            requestedEditServerId = pendingServerLoginId,
            onRequestedEditServerHandled = { pendingServerLoginId = null },
            onSidebarServersChanged = { requestSidebarServersRefresh() },
            onServerLoggedOut = { server ->
                loggedOutServers = loggedOutServers + (server.id to server.name)
                if (activeServer?.id == server.id) {
                    nav.setActiveServer(server.copy(loggedIn = false))
                }
                requestSidebarServersRefresh()
            },
            onServerDeleted = { server ->
                loggedOutServers = loggedOutServers - server.id
                if (activeServer?.id == server.id) nav.clearActiveServer()
                requestSidebarServersRefresh()
            },
            onManageIcons = {
                nav.navigateTo(AppRoute.IconManagement(IconManagementMode.ManageOnly))
            },
            onPickServerIcon = { server ->
                nav.navigateTo(AppRoute.IconManagement(IconManagementMode.PickForServer(server.id)))
            },
        )
    }
}

@Composable
internal fun IconManagementEntryContent(
    route: AppRoute.IconManagement,
    nav: AppNavigationState,
    padding: PaddingValues,
    strings: AppShellStrings,
    serverManagementHolder: ServerManagementStateHolder,
    navigationLayout: YanamixNavigationLayout,
    windowContentTopPadding: Dp,
    iconPackRepo: IconPackRepository,
) {
    val holder = nav.entryHolder(LocalAppNavigationEntry.current) { scope ->
        IconManagementStateHolder(iconPackRepo, route.mode, scope)
    }
    // 页级菜单（添加图标包 / 更新所有图标包）与返回、标题同一行，由顶栏尾部动作承载，
    // 不再在正文顶部单独占一行。
    val iconManagementState by holder.state.collectAsState()
    PageBackAction(
        backLabel = route.backLabel(strings) ?: strings.back,
        onBack = { nav.goBack() },
        layout = navigationLayout,
        contentPadding = padding,
        contentTopInset = windowContentTopPadding,
        title = subPageTitleIconManagement(route.mode),
        trailingAction = { buttonTint ->
            IconManagementTopBarActions(
                state = iconManagementState,
                onImportPack = holder::importPack,
                onUpdateAll = holder::updateAll,
                tint = buttonTint,
            )
        },
    ) { backAwarePadding ->
        Box(Modifier.fillMaxSize().padding(backAwarePadding)) {
            IconManagementRoute(
                mode = route.mode,
                holder = holder,
                onBack = { nav.goBack() },
                onDone = {
                    handleServerIconSelectionDone(
                        refreshServerManagement = serverManagementHolder::refreshAfterExternalChange,
                        goBack = nav::goBack,
                    )
                },
            )
        }
    }
}
