package me.paxton.yanamix.appshell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import me.paxton.yanamix.data.sync.PendingOperationStore
import me.paxton.yanamix.data.sync.PendingOperationSynchronizer
import me.paxton.yanamix.data.sync.SyncQueueObserver
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.repository.ServerRepository
import me.paxton.yanamix.feature.synccenter.SyncCenterContent
import me.paxton.yanamix.feature.synccenter.SyncCenterStateHolder
import me.paxton.yanamix.ui.foundation.accessibility.DebouncedStatusRegion
import me.paxton.yanamix.ui.foundation.accessibility.DefaultStatusDebounceMillis
import me.paxton.yanamix.ui.foundation.accessibility.StatusLiveRegionRole
import me.paxton.yanamix.ui.foundation.component.YanamixSideSheet
import me.paxton.yanamix.ui.foundation.component.AppSnackbarManager
import me.paxton.yanamix.ui.foundation.component.AppSnackbarMessage
import me.paxton.yanamix.ui.foundation.component.YanamixNavigationServerItem
import androidx.compose.runtime.State
import androidx.compose.runtime.MutableState
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.testTag

internal const val AppSyncStatusLiveRegionTag = "app-sync-status-live-region"

internal class AppSyncQueue(
    val blockedSyncServers: Set<String>,
    val shellUiState: SyncQueueShellUiState?,
    val centerHolder: SyncCenterStateHolder?,
)

@Composable
internal fun rememberAppSyncQueue(
    pendingOperationSynchronizer: PendingOperationSynchronizer?,
    syncQueueObserver: SyncQueueObserver?,
    pendingOperationStore: PendingOperationStore?,
    serverRepo: ServerRepository,
    appScope: CoroutineScope,
): AppSyncQueue {
    val blockedSyncServers = pendingOperationSynchronizer?.blockedServers?.collectAsState()?.value ?: emptySet()
    // 同步中心的队列快照。直接收 observer.state（`replay = 1` 的 SharedFlow）：**首次发射之前没有值**，
    // 故初值给 null —— 它对应 .3 的 Loading（「未读到」），不是「队列为空」（ADR-0072 决策 C 同一考虑）。
    //
    // 但壳层**不再读整份快照**：它只需要「同步项角标 + 失败行 id 集合」两样（[SyncQueueShellUiState]），
    // 于是没有壳层 UI 意义的原字段变化（标题 / attemptCount / 摘要…）不再让 AppShell 重新执行。
    // 业务上报、SyncQueueObserver 与 SyncCenterStateHolder 的订阅、快照形状**均不变**；源仍是同一个 observer。
    val syncShellUiState: SyncQueueShellUiState? = rememberSyncQueueShellUiState(syncQueueObserver?.state).value
    // 同步中心内容 holder：在壳层记住**一次**（切标签不重建，同聚合历史 holder 的策略）——holder 内部对
    // 队列的订阅只建一次，若随标签重建，「订阅建立次数」就会随切换标签增长（.3 的 SubscriptionCount 判据）。
    // 使用独立受监督子作用域隔离异常与取消，不直接挂在 appScope 上。
    val syncCenterScope = remember(syncQueueObserver, pendingOperationStore, serverRepo, appScope) {
        if (syncQueueObserver != null && pendingOperationStore != null) {
            isolatedSupervisedChildScope(appScope)
        } else {
            null
        }
    }
    DisposableEffect(syncCenterScope) {
        onDispose {
            syncCenterScope?.cancel()
        }
    }
    val syncCenterHolder = remember(syncQueueObserver, pendingOperationStore, serverRepo, syncCenterScope) {
        if (syncQueueObserver != null && pendingOperationStore != null && syncCenterScope != null) {
            SyncCenterStateHolder(
                observations = syncQueueObserver.observation,
                actions = PendingOperationStoreSyncQueueActions(pendingOperationStore),
                serverRepository = serverRepo,
                scope = syncCenterScope,
                onRefreshQueue = syncQueueObserver::refresh,
            )
        } else {
            null
        }
    }
    return AppSyncQueue(blockedSyncServers, syncShellUiState, syncCenterHolder)
}

internal fun isolatedSupervisedChildScope(parentScope: CoroutineScope): CoroutineScope =
    CoroutineScope(parentScope.coroutineContext + SupervisorJob(parentScope.coroutineContext[Job]))

@Composable
internal fun ObserveAppSyncFeedback(
    blockedSyncServers: Set<String>,
    syncShellUiState: SyncQueueShellUiState?,
    sidebarServersState: State<List<YanamixNavigationServerItem>>,
    loggedOutServersState: State<Map<ServerId, String>>,
    syncSheetOpenState: MutableState<Boolean>,
    snackbarManager: AppSnackbarManager,
    strings: AppShellStrings,
) {
    val sidebarServers by sidebarServersState
    val loggedOutServers by loggedOutServersState
    var syncSheetOpen by syncSheetOpenState
    var announcedBlockedServers by remember { mutableStateOf(emptySet<String>()) }
    LaunchedEffect(blockedSyncServers, sidebarServers, loggedOutServers) {
        val newlyBlocked = blockedSyncServers - announcedBlockedServers
        announcedBlockedServers = blockedSyncServers
        newlyBlocked.forEach { serverId ->
            val serverName = sidebarServers.firstOrNull { it.id == serverId }?.name
                ?: loggedOutServers.entries.firstOrNull { it.key.value == serverId }?.value
                ?: serverId
            snackbarManager.show(
                AppSnackbarMessage(
                    text = strings.syncBlockedServer(serverName),
                    severity = me.paxton.yanamix.ui.foundation.component.AppSnackbarSeverity.Error,
                    // ADR-0072 决策 F：动作「查看」→ 开同步中心；重新登录入口在 sheet 的分组头。
                    actionLabel = strings.view,
                    duration = androidx.compose.material3.SnackbarDuration.Long,
                    dedupeKey = "sync-blocked:$serverId",
                    onAction = { syncSheetOpen = true },
                ),
            )
        }
    }

    // 新出现的 Failed 行一次性提示（ADR-0072 决策 F）：去重按 **id 集合差集**，与上面的 Blocked 提示
    // 同形——反复重组不会重复弹，且不依赖任何时间窗。集合来自壳层投影（与角标同源同帧）；
    // 未读到（首次发射前）或无源时为空集，与原先 `syncSnapshot ?: emptySet()` 的落点一致。
    val failedSyncIds = syncShellUiState?.failedIds ?: emptySet<Long>()
    var announcedFailedIds by remember { mutableStateOf(emptySet<Long>()) }
    LaunchedEffect(failedSyncIds) {
        val newlyFailed = newlyFailed(announced = announcedFailedIds, current = failedSyncIds)
        announcedFailedIds = failedSyncIds
        if (newlyFailed.isNotEmpty()) {
            snackbarManager.show(
                AppSnackbarMessage(
                    text = strings.syncFailed(newlyFailed.size),
                    severity = me.paxton.yanamix.ui.foundation.component.AppSnackbarSeverity.Error,
                    actionLabel = strings.view,
                    duration = androidx.compose.material3.SnackbarDuration.Long,
                    dedupeKey = "sync-failed",
                    onAction = { syncSheetOpen = true },
                ),
            )
        }
    }

    // Non-snackbar sync queue badge status (e.g. pending/retrying count changes):
    // announced politely via a mounted debounced live region without altering snackbar queuing.
    val syncStatusAnnouncement = syncShellUiState?.badge?.takeIf { it.count > 0 }?.let { badge ->
        "${strings.sync}: ${badge.count}"
    }
    DebouncedStatusRegion(
        message = syncStatusAnnouncement,
        role = StatusLiveRegionRole.Status,
        debounceMillis = DefaultStatusDebounceMillis,
        clearImmediatelyOnNull = true,
        modifier = Modifier.testTag(AppSyncStatusLiveRegionTag),
    )
}

@Composable
internal fun AppSyncSideSheet(
    syncCenterHolder: SyncCenterStateHolder?,
    syncSheetOpenState: MutableState<Boolean>,
    showNavigation: Boolean,
    strings: AppShellStrings,
    requestServerLogin: (ServerId) -> Unit,
    restoreFocusRequester: FocusRequester? = null,
) {
    var syncSheetOpen by syncSheetOpenState
    if (syncCenterHolder != null) {
        YanamixSideSheet(
            open = syncSheetOpen && showNavigation,
            onDismissRequest = { syncSheetOpen = false },
            scrimContentDescription = strings.syncSheetClose,
            restoreFocusRequester = restoreFocusRequester,
        ) {
            SyncCenterContent(
                state = syncCenterHolder.state.collectAsState().value,
                onCancel = syncCenterHolder::cancel,
                onRetry = syncCenterHolder::retry,
                onDiscard = syncCenterHolder::discard,
                onClearAll = syncCenterHolder::clearAll,
                onConfirmClear = syncCenterHolder::confirmClear,
                onDismissClear = syncCenterHolder::dismissClear,
                // 重新登录：走既有的内联登录流（与服务器卡片 / Blocked 提示同一入口），
                // 并显式关掉 sheet——那是导航切换，下面那条 LaunchedEffect 也会关，
                // 这里关一次不依赖时序。
                onReLogin = { serverId ->
                    syncSheetOpen = false
                    requestServerLogin(ServerId(serverId))
                },
                onRetryLoad = syncCenterHolder::retryLoad,
                onDismissActionError = syncCenterHolder::dismissActionError,
            )
        }
    }
}
