package me.paxton.yanamix.appshell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import me.paxton.yanamix.appshell.navigation.AppNavigationState
import me.paxton.yanamix.appshell.route.AppRoute
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.repository.ServerRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import me.paxton.yanamix.ui.foundation.component.YanamixNavigationServerItem
import me.paxton.yanamix.ui.foundation.component.serverCardIconSource
import androidx.compose.runtime.State
import androidx.compose.runtime.MutableState
import me.paxton.yanamix.domain.server.ServerProfile

@Composable
internal fun ObserveAppSidebarServers(
    serverRepo: ServerRepository,
    activeServerState: State<ServerProfile?>,
    sidebarServersRevision: Int,
    sidebarServersState: MutableState<List<YanamixNavigationServerItem>>,
    sidebarServersLoadedState: MutableState<Boolean>,
    sidebarServersLoadingState: MutableState<Boolean>,
    sidebarServersErrorState: MutableState<String?>,
    loggedOutServersState: MutableState<Map<ServerId, String>>,
) {
    val activeServer by activeServerState
    var sidebarServers by sidebarServersState
    var sidebarServersLoaded by sidebarServersLoadedState
    var sidebarServersLoading by sidebarServersLoadingState
    var sidebarServersError by sidebarServersErrorState
    var loggedOutServers by loggedOutServersState
    LaunchedEffect(sidebarServersRevision, activeServer?.id, activeServer?.loggedIn) {
        if (!sidebarServersLoaded) sidebarServersLoading = true
        when (val result = serverRepo.sidebarServers()) {
            is DomainResult.Success -> {
                val activeId = activeServer?.id
                val pinnedIds = result.value.mapTo(mutableSetOf()) { it.id }
                loggedOutServers = (loggedOutServers - pinnedIds) +
                    result.value.filterNot { it.loggedIn }.associate { it.id to it.name }
                sidebarServers = result.value.map { server ->
                    YanamixNavigationServerItem(
                        id = server.id.value,
                        name = server.name,
                        icon = serverCardIconSource(server),
                        selected = server.id == activeId,
                        loggedIn = server.loggedIn,
                    )
                }
                sidebarServersLoaded = true
                sidebarServersLoading = false
                sidebarServersError = null
            }
            is DomainResult.Failure -> {
                sidebarServersLoading = false
                sidebarServersError = result.error.toDisplayMessage()
            }
        }
    }
}

internal class AppSidebarServerActions(
    private val serverRepo: ServerRepository,
    private val appScope: CoroutineScope,
    private val nav: AppNavigationState,
    private val sidebarServerMutations: SidebarServerMutationQueue,
    private val strings: AppShellStrings,
    private val requestServerLogin: (ServerId) -> Unit,
    private val refreshServerManagement: () -> Unit,
    sidebarServersState: MutableState<List<YanamixNavigationServerItem>>,
    sidebarServersErrorState: MutableState<String?>,
    loggedOutServersState: MutableState<Map<ServerId, String>>,
    sidebarSortingExitSignalState: MutableState<Int>,
) {
    private var sidebarServers by sidebarServersState
    private var sidebarServersError by sidebarServersErrorState
    private var loggedOutServers by loggedOutServersState
    private var sidebarSortingExitSignal by sidebarSortingExitSignalState

    fun select(serverId: String) {
        val target = sidebarServers.firstOrNull { it.id == serverId }
            ?: return
        if (!target.loggedIn) {
            requestServerLogin(ServerId(serverId))
        } else {
            appScope.launch {
                when (val serverResult = serverRepo.server(ServerId(serverId))) {
                    is DomainResult.Success -> {
                        val server = serverResult.value
                        if (!server.loggedIn) {
                            loggedOutServers = loggedOutServers + (server.id to server.name)
                            requestServerLogin(server.id)
                        } else {
                            when (val activateResult = serverRepo.activateServer(server.id)) {
                                is DomainResult.Success -> {
                                    loggedOutServers = loggedOutServers - server.id
                                    nav.setActiveServer(server)
                                    nav.navigateTo(AppRoute.Library)
                                }
                                is DomainResult.Failure -> {
                                    sidebarServersError = activateResult.error.toDisplayMessage()
                                }
                            }
                        }
                    }
                    is DomainResult.Failure -> sidebarServersError = serverResult.error.toDisplayMessage()
                }
            }
        }
    }

    fun remove(serverId: String) {
        val previous = sidebarServers
        val updated = previous.filterNot { it.id == serverId }
        sidebarServers = updated
        sidebarServersError = null
        sidebarServerMutations.submit(
            SidebarServerMutationCommand(
                execute = {
                    serverRepo.updateServerPinnedToSidebar(
                        serverId = ServerId(serverId),
                        pinned = false,
                    )
                },
                onSuccess = {
                    if (updated.isEmpty() && sidebarServers.isEmpty()) {
                        sidebarSortingExitSignal += 1
                    }
                    refreshServerManagement()
                },
                onFailure = { error ->
                    sidebarServers = previous
                    val detail = error.toDisplayMessage()
                    appScope.launch {
                        sidebarServersError = formatSidebarRemoveFailed(detail)
                    }
                },
            ),
        )
    }

    fun reorder(orderedIds: List<String>) {
        val previous = sidebarServers
        val previousById = previous.associateBy { it.id }
        sidebarServers = orderedIds.mapNotNull(previousById::get)
        sidebarServersError = null
        sidebarServerMutations.submit(
            SidebarServerMutationCommand(
                execute = { serverRepo.reorderSidebarServers(orderedIds.map(::ServerId)) },
                onSuccess = {},
                onFailure = { error ->
                    sidebarServers = previous
                    val detail = error.toDisplayMessage()
                    appScope.launch {
                        sidebarServersError = formatSidebarReorderFailed(detail)
                    }
                },
            ),
        )
    }
}
