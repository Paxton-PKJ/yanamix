package me.paxton.yanamix.appshell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import me.paxton.yanamix.appshell.navigation.AppNavigationState
import me.paxton.yanamix.appshell.route.AppRoute
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.repository.ServerRepository
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.ui.foundation.component.YanamixNavigationServerItem
import me.paxton.yanamix.ui.foundation.component.serverCardIconSource
import me.paxton.yanamix.ui.foundation.image.ImageSourceResolutionCache

internal sealed interface SidebarServerError {
    data class General(val error: DomainError) : SidebarServerError
    data class RemoveFailed(val error: DomainError) : SidebarServerError
    data class ReorderFailed(val error: DomainError) : SidebarServerError
}

internal fun SidebarServerError.toDisplayMessage(
    strings: AppShellStrings,
    language: AppDisplayLanguage,
): String = when (this) {
    is SidebarServerError.General -> error.toDisplayMessage(language)
    is SidebarServerError.RemoveFailed -> strings.sidebarRemoveFailed(error.toDisplayMessage(language))
    is SidebarServerError.ReorderFailed -> strings.sidebarReorderFailed(error.toDisplayMessage(language))
}

internal class AppSidebarServersState(
    val serversState: MutableState<List<YanamixNavigationServerItem>>,
    val loadingState: MutableState<Boolean>,
    val errorState: MutableState<SidebarServerError?>,
    private val revisionState: MutableState<Int>,
    val pendingServerLoginIdState: MutableState<ServerId?>,
    val inlineLoginServerIdState: MutableState<ServerId?>,
    val inlineLoginBlockedReasonState: MutableState<String?>,
    val loggedOutServersState: MutableState<Map<ServerId, String>>,
    val sortingState: MutableState<Boolean>,
    val sortingExitSignalState: MutableState<Int>,
    val mutations: SidebarServerMutationQueue,
) {
    val servers: List<YanamixNavigationServerItem>
        get() = serversState.value

    val loading: Boolean
        get() = loadingState.value

    val error: SidebarServerError?
        get() = errorState.value

    val revision: Int
        get() = revisionState.value

    var sorting: Boolean
        get() = sortingState.value
        set(value) {
            sortingState.value = value
        }

    val sortingExitSignal: Int
        get() = sortingExitSignalState.value

    fun requestRefresh() {
        revisionState.value += 1
    }

    fun retryRefresh() {
        errorState.value = null
        requestRefresh()
    }

    fun requestLogin(serverId: ServerId) {
        inlineLoginBlockedReasonState.value = null
        inlineLoginServerIdState.value = serverId
    }

    fun requestBlockedLogin(serverId: ServerId, blockedReason: String) {
        inlineLoginBlockedReasonState.value = blockedReason
        inlineLoginServerIdState.value = serverId
    }

    fun exitSorting() {
        sortingExitSignalState.value += 1
    }

    fun isServerLoggedIn(activeServer: ServerProfile?, serverId: ServerId): Boolean =
        activeServer?.takeIf { it.id == serverId }?.loggedIn ?: (serverId !in loggedOutServersState.value)

    fun serverDisplayName(serverId: ServerId): String =
        serversState.value.firstOrNull { it.id == serverId.value }?.name
            ?: loggedOutServersState.value[serverId]
            ?: serverId.value
}

@Composable
internal fun rememberAppSidebarServersState(
    serverRepo: ServerRepository,
    appScope: CoroutineScope,
    activeServerState: State<ServerProfile?>,
    imageSourceResolutionCache: ImageSourceResolutionCache,
): AppSidebarServersState {
    // 侧边栏服务器由仓库中的显式有序钉选列表驱动。首次失败保留 Error；已有成功快照后的失败
    // 保留最后快照并叠加错误，绝不回退旧频率算法或服务器管理卡片顺序（ADR-0044 v2.0）。
    val serversState = remember { mutableStateOf<List<YanamixNavigationServerItem>>(emptyList()) }
    val loadedState = remember { mutableStateOf(false) }
    val loadingState = remember { mutableStateOf(true) }
    val errorState = remember { mutableStateOf<SidebarServerError?>(null) }
    val revisionState = remember { mutableStateOf(0) }
    val pendingServerLoginIdState = remember { mutableStateOf<ServerId?>(null) }
    val inlineLoginServerIdState = remember { mutableStateOf<ServerId?>(null) }
    val inlineLoginBlockedReasonState = remember { mutableStateOf<String?>(null) }
    val loggedOutServersState = remember { mutableStateOf<Map<ServerId, String>>(emptyMap()) }
    val sortingState = remember { mutableStateOf(false) }
    val sortingExitSignalState = remember { mutableStateOf(0) }
    val mutations = remember(serverRepo, appScope) {
        SidebarServerMutationQueue(appScope)
    }
    imageSourceResolutionCache.activateRevision(revisionState.value)
    ObserveAppSidebarServers(
        serverRepo = serverRepo,
        activeServerState = activeServerState,
        sidebarServersRevision = revisionState.value,
        sidebarServersState = serversState,
        sidebarServersLoadedState = loadedState,
        sidebarServersLoadingState = loadingState,
        sidebarServersErrorState = errorState,
        loggedOutServersState = loggedOutServersState,
    )
    return remember(
        serversState,
        loadingState,
        errorState,
        revisionState,
        pendingServerLoginIdState,
        inlineLoginServerIdState,
        inlineLoginBlockedReasonState,
        loggedOutServersState,
        sortingState,
        sortingExitSignalState,
        mutations,
    ) {
        AppSidebarServersState(
            serversState = serversState,
            loadingState = loadingState,
            errorState = errorState,
            revisionState = revisionState,
            pendingServerLoginIdState = pendingServerLoginIdState,
            inlineLoginServerIdState = inlineLoginServerIdState,
            inlineLoginBlockedReasonState = inlineLoginBlockedReasonState,
            loggedOutServersState = loggedOutServersState,
            sortingState = sortingState,
            sortingExitSignalState = sortingExitSignalState,
            mutations = mutations,
        )
    }
}

@Composable
internal fun ObserveAppSidebarServers(
    serverRepo: ServerRepository,
    activeServerState: State<ServerProfile?>,
    sidebarServersRevision: Int,
    sidebarServersState: MutableState<List<YanamixNavigationServerItem>>,
    sidebarServersLoadedState: MutableState<Boolean>,
    sidebarServersLoadingState: MutableState<Boolean>,
    sidebarServersErrorState: MutableState<SidebarServerError?>,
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
                sidebarServersError = SidebarServerError.General(result.error)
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
    sidebarServersErrorState: MutableState<SidebarServerError?>,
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
                                    sidebarServersError = SidebarServerError.General(activateResult.error)
                                }
                            }
                        }
                    }
                    is DomainResult.Failure -> sidebarServersError = SidebarServerError.General(serverResult.error)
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
                    sidebarServersError = SidebarServerError.RemoveFailed(error)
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
                    sidebarServersError = SidebarServerError.ReorderFailed(error)
                },
            ),
        )
    }
}
