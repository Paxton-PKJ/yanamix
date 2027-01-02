package me.paxton.yanamix.feature.servermanagement

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.BoundsTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.ViewList
import androidx.compose.material.icons.filled.Wallpaper
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlin.time.Duration.Companion.milliseconds
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.server.ServerConnectionLine
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.ui.foundation.component.AppSnackbarMessage
import me.paxton.yanamix.ui.foundation.component.AppSnackbarSeverity
import me.paxton.yanamix.ui.foundation.component.LocalAppSnackbarManager
import me.paxton.yanamix.ui.foundation.component.YanamixDialog
import me.paxton.yanamix.ui.foundation.component.YanamixDialogActions
import me.paxton.yanamix.ui.foundation.component.YanamixDropdownMenu
import me.paxton.yanamix.ui.foundation.component.YanamixDropdownMenuItem
import me.paxton.yanamix.ui.foundation.component.YanamixIconButton
import me.paxton.yanamix.ui.foundation.component.rememberReorderableDraft
import me.paxton.yanamix.ui.foundation.component.reorderableAccessibilityActions
import me.paxton.yanamix.ui.foundation.state.EmptyState
import me.paxton.yanamix.ui.foundation.state.ErrorState
import me.paxton.yanamix.ui.foundation.state.LoadingState
import sh.calvin.reorderable.DragGestureDetector
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyGridState
import sh.calvin.reorderable.rememberReorderableLazyListState
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.appStringResource

// Product requirement: short server-management loads should not flash a loading indicator
// during tab switches. This only delays the visual spinner; data loading and errors remain unchanged.
private val ServerManagementLoadingIndicatorDelay = 150.milliseconds
private const val ServerListCardDraggingScale = 1.02f
private const val ServerGridCardDraggingScale = 1.08f
// Production cards keep the existing long-press gesture. Desktop interaction tests override this
// with Press so edge auto-scroll can be verified independently from long-press timing.
internal val LocalServerCardDragGestureDetector = compositionLocalOf<DragGestureDetector> {
    DragGestureDetector.LongPress
}

private val ServerGridMinCellWidth = 220.dp
private val ServerListHorizontalPadding = 16.dp

internal val ServerCardDraggingScaleAnimation = spring<Float>(
    dampingRatio = Spring.DampingRatioMediumBouncy,
    stiffness = Spring.StiffnessMediumLow,
)
private val ServerCardLayoutBoundsTransform = BoundsTransform { _, _ ->
    spring(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = Spring.StiffnessMediumLow,
    )
}

@Composable
fun ServerManagementScreen(
    state: ServerManagementUiState,
    activeServerId: ServerId? = null,
    blockedServerIds: Set<ServerId> = emptySet(),
    requestedEditServerId: ServerId? = null,
    onRequestedEditServerHandled: () -> Unit = {},
    onRetry: () -> Unit,
    onMessageCleared: () -> Unit = {},
    onTagEditorMessageCleared: () -> Unit = {},
    onDialogMessageCleared: () -> Unit,
    onTestConnection: (String) -> Unit,
    onLogin: (String, String, List<ServerConnectionLine>, String, String) -> Unit,
    onLogout: (ServerProfile) -> Unit,
    onServerActivated: (ServerProfile) -> Unit,
    onDeleteServer: (ServerProfile) -> Unit,
    onServerPinnedToSidebarChanged: (ServerProfile, Boolean) -> Unit,
    onUsernameVisibleChanged: (ServerId, Boolean) -> Unit,
    onLastPlayedVisibleChanged: (ServerId, Boolean) -> Unit,
    onDisplayModeChanged: (ServerDisplayMode) -> Unit,
    onIconPresentationChanged: (ServerIconPresentation) -> Unit,
    onServerOrderChanged: (List<ServerId>) -> Unit,
    onManageIcons: () -> Unit,
    onPickServerIcon: (ServerProfile) -> Unit,
    onOpenCategoryManager: (ServerProfile) -> Unit,
    onOpenTagEditor: (ServerProfile) -> Unit,
    onCloseTagEditor: () -> Unit,
    onServerCustomTagsChanged: (ServerId, List<String>) -> Unit,
    onCloseCategoryManager: () -> Unit,
    onRetryCategoryManager: () -> Unit = {},
    onCategoryVisibleChange: (LibraryId, Boolean) -> Unit,
    onCategoryReorder: (List<LibraryId>) -> Unit,
    onOpenAggregationManager: () -> Unit,
    onCloseAggregationManager: () -> Unit,
    onServerParticipatesInAggregationChange: (ServerId, Boolean) -> Unit,
    onRefreshServer: (ServerId) -> Unit,
    onRefreshAllServers: () -> Unit,
) {
    when (state) {
        is ServerManagementUiState.Loading -> LoadingState(
            message = appStringResource(AppStrings.server_management_loading),
            visibilityDelay = ServerManagementLoadingIndicatorDelay,
        )
        is ServerManagementUiState.Error -> ErrorState(
            message = state.message,
            onRetry = onRetry,
        )
        is ServerManagementUiState.Content -> {
            ServerListContent(
                servers = state.servers,
                activeServerId = activeServerId,
                blockedServerIds = blockedServerIds,
                requestedEditServerId = requestedEditServerId,
                onRequestedEditServerHandled = onRequestedEditServerHandled,
                sidebarPinUpdatesInProgress = state.sidebarPinUpdatesInProgress,
                cardDetails = state.cardDetails,
                usernameVisibility = state.usernameVisibility,
                usernameVisibilityUpdatesInProgress = state.usernameVisibilityUpdatesInProgress,
                lastPlayedVisibility = state.lastPlayedVisibility,
                lastPlayedVisibilityUpdatesInProgress = state.lastPlayedVisibilityUpdatesInProgress,
                displayMode = state.displayMode,
                iconPresentation = state.iconPresentation,
                operation = state.operation,
                message = state.message,
                messageSeverity = state.messageSeverity,
                onMessageCleared = onMessageCleared,
                dialogMessage = state.dialogMessage,
                onDialogMessageCleared = onDialogMessageCleared,
                onTestConnection = onTestConnection,
                onLogin = onLogin,
                onLogout = onLogout,
                onServerActivated = onServerActivated,
                onDeleteServer = onDeleteServer,
                onServerPinnedToSidebarChanged = onServerPinnedToSidebarChanged,
                onUsernameVisibleChanged = onUsernameVisibleChanged,
                onLastPlayedVisibleChanged = onLastPlayedVisibleChanged,
                onDisplayModeChanged = onDisplayModeChanged,
                onIconPresentationChanged = onIconPresentationChanged,
                onServerOrderChanged = onServerOrderChanged,
                onManageIcons = onManageIcons,
                onPickServerIcon = onPickServerIcon,
                onOpenCategoryManager = onOpenCategoryManager,
                onOpenTagEditor = onOpenTagEditor,
                onOpenAggregationManager = onOpenAggregationManager,
                onRefreshServer = onRefreshServer,
                onRefreshAllServers = onRefreshAllServers,
            )
            // 服务器选项「媒体库管理」弹窗（ADR-0034），随子状态出现/消失。
            state.categoryManager?.let { manager ->
                ServerCategoryManagerSheet(
                    manager = manager,
                    onVisibleChange = onCategoryVisibleChange,
                    onReorder = onCategoryReorder,
                    onRetry = onRetryCategoryManager,
                    onDismiss = onCloseCategoryManager,
                )
            }
            state.tagEditor?.let { editor ->
                val editorServer = state.servers.first { server -> server.id == editor.serverId }
                ServerTagEditorPanel(
                    editor = editor,
                    systemTags = serverCardLabels(editorServer, serverCardStatusStrings()),
                    onTagsChanged = { tags -> onServerCustomTagsChanged(editor.serverId, tags) },
                    onClearMessage = onTagEditorMessageCleared,
                    onDismiss = onCloseTagEditor,
                )
            }
            // 「聚合服务器管理」弹窗（ADR-0042），随 aggregationManagerOpen 出现/消失。
            if (state.aggregationManagerOpen) {
                AggregationServerManagerSheet(
                    servers = state.servers,
                    onParticipatesChange = onServerParticipatesInAggregationChange,
                    onDismiss = onCloseAggregationManager,
                )
            }
        }
    }
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
private fun ServerListContent(
    servers: List<ServerProfile>,
    activeServerId: ServerId?,
    blockedServerIds: Set<ServerId>,
    requestedEditServerId: ServerId?,
    onRequestedEditServerHandled: () -> Unit,
    sidebarPinUpdatesInProgress: Set<ServerId>,
    cardDetails: Map<ServerId, ServerCardDetails>,
    usernameVisibility: ServerUsernameVisibilityState,
    usernameVisibilityUpdatesInProgress: Set<ServerId>,
    lastPlayedVisibility: ServerLastPlayedVisibilityState,
    lastPlayedVisibilityUpdatesInProgress: Set<ServerId>,
    displayMode: ServerDisplayMode,
    iconPresentation: ServerIconPresentation,
    operation: ServerManagementOperation,
    message: String?,
    messageSeverity: ServerManagementMessageSeverity,
    onMessageCleared: () -> Unit,
    dialogMessage: ServerManagementDialogMessage?,
    onDialogMessageCleared: () -> Unit,
    onTestConnection: (String) -> Unit,
    onLogin: (String, String, List<ServerConnectionLine>, String, String) -> Unit,
    onLogout: (ServerProfile) -> Unit,
    onServerActivated: (ServerProfile) -> Unit,
    onDeleteServer: (ServerProfile) -> Unit,
    onServerPinnedToSidebarChanged: (ServerProfile, Boolean) -> Unit,
    onUsernameVisibleChanged: (ServerId, Boolean) -> Unit,
    onLastPlayedVisibleChanged: (ServerId, Boolean) -> Unit,
    onDisplayModeChanged: (ServerDisplayMode) -> Unit,
    onIconPresentationChanged: (ServerIconPresentation) -> Unit,
    onServerOrderChanged: (List<ServerId>) -> Unit,
    onManageIcons: () -> Unit,
    onPickServerIcon: (ServerProfile) -> Unit,
    onOpenCategoryManager: (ServerProfile) -> Unit,
    onOpenTagEditor: (ServerProfile) -> Unit,
    onOpenAggregationManager: () -> Unit,
    onRefreshServer: (ServerId) -> Unit,
    onRefreshAllServers: () -> Unit,
) {
    var editTarget by remember { mutableStateOf<ServerProfile?>(null) }
    var showAddDialog by remember { mutableStateOf(false) }
    var deleteConfirmTarget by remember { mutableStateOf<ServerProfile?>(null) }
    val snackbarManager = LocalAppSnackbarManager.current
    val showPageMessage = !showAddDialog && editTarget == null && deleteConfirmTarget == null
    LaunchedEffect(snackbarManager, showPageMessage, message, messageSeverity) {
        if (showPageMessage && message != null && snackbarManager != null) {
            snackbarManager.show(
                AppSnackbarMessage(
                    text = message,
                    severity = when (messageSeverity) {
                        ServerManagementMessageSeverity.Info -> AppSnackbarSeverity.Info
                        ServerManagementMessageSeverity.Success -> AppSnackbarSeverity.Success
                        ServerManagementMessageSeverity.Error -> AppSnackbarSeverity.Error
                    },
                    dedupeKey = "server-management-message:${messageSeverity.name}:$message",
                ),
            )
            onMessageCleared()
        }
    }
    val iconStrings = serverManagementIconStrings()
    val sidebarPinStrings = serverSidebarPinStrings()
    // 列表与网格共用一份拖拽草稿：正常结束且顺序变化才提交，取消恢复（见 ReorderableDraft）。
    // 旧实现在取消回调里先交给库、再按快照回滚，但库的取消会同步调用 onDragStopped 把快照清空，
    // 回滚读到 null 从不执行；草稿改为在交给库之前记下「取消」。
    val draft = rememberReorderableDraft(servers, orderKey = { it.id })
    val orderedServers = draft.items
    val lazyListState = rememberLazyListState()
    val lazyGridState = rememberLazyGridState()
    val listReorderableState = rememberReorderableLazyListState(lazyListState) { from, to ->
        draft.move(from.index, to.index)
    }
    val gridReorderableState = rememberReorderableLazyGridState(lazyGridState) { from, to ->
        draft.move(from.index, to.index)
    }
    val baseDragGestureDetector = LocalServerCardDragGestureDetector.current
    val dragGestureDetector = remember(draft, baseDragGestureDetector) {
        draft.wrapDetector(baseDragGestureDetector)
    }

    LaunchedEffect(servers, editTarget?.id) {
        val editingId = editTarget?.id ?: return@LaunchedEffect
        editTarget = servers.firstOrNull { it.id == editingId }
    }
    LaunchedEffect(requestedEditServerId, servers) {
        val requestedId = requestedEditServerId ?: return@LaunchedEffect
        val requestedServer = servers.firstOrNull { it.id == requestedId } ?: return@LaunchedEffect
        showAddDialog = false
        deleteConfirmTarget = null
        onDialogMessageCleared()
        editTarget = requestedServer
        onRequestedEditServerHandled()
    }

    fun startDrag() {
        draft.onDragStarted()
    }

    fun finishDrag() {
        draft.onDragStopped { committed -> onServerOrderChanged(committed.map { it.id }) }
    }

    fun moveServer(serverId: ServerId, delta: Int, mode: ServerDisplayMode) {
        val fromIndex = draft.items.indexOfFirst { it.id == serverId }
        if (fromIndex < 0) return
        val toIndex = fromIndex + delta
        if (!draft.moveStep(fromIndex, delta) { committed -> onServerOrderChanged(committed.map { it.id }) }) {
            return
        }
        // LazyList / LazyGrid 按视口首项 key 锚定滚动位置；触及 index 0 时在本次布局前显式请求归位，避免新首项被挤出视口。
        if (fromIndex == 0 || toIndex == 0) {
            when (mode) {
                ServerDisplayMode.List -> lazyListState.requestScrollToItem(0)
                ServerDisplayMode.Grid -> lazyGridState.requestScrollToItem(0)
            }
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        // Main content area
        Column(modifier = Modifier.fillMaxSize()) {
            // Header: title + menu button
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = appStringResource(AppStrings.server_management_title),
                    style = MaterialTheme.typography.headlineMedium,
                    modifier = Modifier.weight(1f),
                )
                ServerMenuButton(
                    displayMode = displayMode,
                    iconPresentation = iconPresentation,
                    strings = iconStrings,
                    onDisplayModeChanged = onDisplayModeChanged,
                    onIconPresentationChanged = onIconPresentationChanged,
                    onManageIcons = onManageIcons,
                    onManageAggregation = onOpenAggregationManager,
                    onRefreshAllServers = onRefreshAllServers,
                )
            }

            if (servers.isEmpty()) {
                EmptyState(message = appStringResource(AppStrings.server_management_empty))
                return@Column
            }

            SharedTransitionLayout(
                modifier = Modifier.fillMaxSize(),
            ) sharedTransition@ {
                AnimatedContent(
                    targetState = displayMode,
                    transitionSpec = { EnterTransition.None togetherWith ExitTransition.None },
                    modifier = Modifier.fillMaxSize(),
                    label = "server-card-display-mode",
                ) displayTransition@ { targetDisplayMode ->
                    val moveBackwardLabel = when (targetDisplayMode) {
                        ServerDisplayMode.List -> appStringResource(AppStrings.common_move_up)
                        ServerDisplayMode.Grid -> appStringResource(AppStrings.common_move_earlier)
                    }
                    val moveForwardLabel = when (targetDisplayMode) {
                        ServerDisplayMode.List -> appStringResource(AppStrings.common_move_down)
                        ServerDisplayMode.Grid -> appStringResource(AppStrings.common_move_later)
                    }
                    val cardContent: @Composable (Int, ServerProfile) -> Unit = { index, server ->
                        val canMoveBackward = index > 0
                        val canMoveForward = index < orderedServers.lastIndex
                        val moveBackward: () -> Unit = { moveServer(server.id, -1, targetDisplayMode) }
                        val moveForward: () -> Unit = { moveServer(server.id, +1, targetDisplayMode) }
                        ServerCardItem(
                            server = server,
                            displayMode = targetDisplayMode,
                            isActive = server.id == activeServerId,
                            onEdit = {
                                onDialogMessageCleared()
                                editTarget = server
                            },
                            onClick = { onServerActivated(server) },
                            onDeleteRequested = { deleteConfirmTarget = server },
                            onPickServerIcon = { onPickServerIcon(server) },
                            onManageCategories = { onOpenCategoryManager(server) },
                            onEditTags = { onOpenTagEditor(server) },
                            onRefresh = { onRefreshServer(server.id) },
                            canMoveBackward = canMoveBackward,
                            canMoveForward = canMoveForward,
                            moveBackwardLabel = moveBackwardLabel,
                            moveForwardLabel = moveForwardLabel,
                            onMoveBackward = moveBackward,
                            onMoveForward = moveForward,
                            pinnedToSidebar = server.pinnedToSidebar,
                            pinUpdateInProgress = server.id in sidebarPinUpdatesInProgress,
                            onPinnedToSidebarChanged = { pinned ->
                                onServerPinnedToSidebarChanged(server, pinned)
                            },
                            details = cardDetails[server.id] ?: ServerCardDetails(),
                            blocked = server.id in blockedServerIds,
                            usernameVisible =
                                (usernameVisibility as? ServerUsernameVisibilityState.Ready)
                                    ?.serverIds?.contains(server.id) == true,
                            usernameVisibilityEnabled =
                                usernameVisibility is ServerUsernameVisibilityState.Ready &&
                                    server.id !in usernameVisibilityUpdatesInProgress,
                            onUsernameVisibleChanged = { visible ->
                                onUsernameVisibleChanged(server.id, visible)
                            },
                            lastPlayedVisible =
                                (lastPlayedVisibility as? ServerLastPlayedVisibilityState.Ready)
                                    ?.serverIds?.contains(server.id) == true,
                            lastPlayedVisibilityEnabled =
                                lastPlayedVisibility is ServerLastPlayedVisibilityState.Ready &&
                                    server.id !in lastPlayedVisibilityUpdatesInProgress,
                            onLastPlayedVisibleChanged = { visible ->
                                onLastPlayedVisibleChanged(server.id, visible)
                            },
                            iconPresentation = iconPresentation,
                            iconStrings = iconStrings,
                            sidebarPinStrings = sidebarPinStrings,
                            modifier = with(this@sharedTransition) {
                                Modifier
                                    .fillMaxWidth()
                                    .reorderableAccessibilityActions(
                                        canMoveBackward = canMoveBackward,
                                        canMoveForward = canMoveForward,
                                        moveBackwardLabel = moveBackwardLabel,
                                        moveForwardLabel = moveForwardLabel,
                                        onMoveBackward = moveBackward,
                                        onMoveForward = moveForward,
                                    )
                                    .sharedBounds(
                                        sharedContentState = rememberSharedContentState(
                                            key = "server-card-${server.id.value}",
                                        ),
                                        animatedVisibilityScope = this@displayTransition,
                                        boundsTransform = ServerCardLayoutBoundsTransform,
                                        resizeMode = SharedTransitionScope.ResizeMode.RemeasureToBounds,
                                    )
                                    .testTag(
                                        serverCardSharedBoundsTestTag(
                                            server.id,
                                            targetDisplayMode,
                                        ),
                                    )
                            },
                        )
                    }
                    when (targetDisplayMode) {
                        ServerDisplayMode.List -> {
                            LazyColumn(
                                state = lazyListState,
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(horizontal = ServerListHorizontalPadding)
                                    .testTag(serverDisplayModeContentTestTag(ServerDisplayMode.List)),
                            ) {
                                itemsIndexed(orderedServers, key = { _, it -> it.id.value }) { index, server ->
                                    ReorderableItem(
                                        state = listReorderableState,
                                        key = server.id.value,
                                    ) { isServerDragging ->
                                        ServerReorderableCard(
                                            serverId = server.id,
                                            displayMode = targetDisplayMode,
                                            isDragging = isServerDragging,
                                            itemPlacementModifier = Modifier.animateItem(),
                                            dragHandleModifier = Modifier.draggableHandle(
                                                onDragStarted = { startDrag() },
                                                onDragStopped = { finishDrag() },
                                                dragGestureDetector = dragGestureDetector,
                                            ),
                                        ) {
                                            cardContent(index, server)
                                        }
                                    }
                                }
                            }
                        }

                        ServerDisplayMode.Grid -> {
                            LazyVerticalGrid(
                                // 用户确认：Grid 缩为 160dp 高、220dp 最小列宽；List 不使用该尺寸契约。
                                columns = GridCells.Adaptive(minSize = ServerGridMinCellWidth),
                                state = lazyGridState,
                                contentPadding = PaddingValues(horizontal = 16.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier
                                    .fillMaxSize()
                                    .testTag(serverDisplayModeContentTestTag(ServerDisplayMode.Grid)),
                            ) {
                                itemsIndexed(orderedServers, key = { _, it -> it.id.value }) { index, server ->
                                    ReorderableItem(
                                        state = gridReorderableState,
                                        key = server.id.value,
                                    ) { isServerDragging ->
                                        ServerReorderableCard(
                                            serverId = server.id,
                                            displayMode = targetDisplayMode,
                                            isDragging = isServerDragging,
                                            itemPlacementModifier = Modifier.animateItem(),
                                            dragHandleModifier = Modifier.draggableHandle(
                                                onDragStarted = { startDrag() },
                                                onDragStopped = { finishDrag() },
                                                dragGestureDetector = dragGestureDetector,
                                            ),
                                        ) {
                                            cardContent(index, server)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // FAB in bottom-end corner
        FloatingActionButton(
            onClick = {
                onDialogMessageCleared()
                showAddDialog = true
            },
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(16.dp),
            containerColor = MaterialTheme.colorScheme.primaryContainer,
        ) {
            Icon(
                imageVector = Icons.Filled.Add,
                contentDescription = appStringResource(AppStrings.server_management_add),
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        }
    }

    // Delete confirmation dialog
    deleteConfirmTarget?.let { server ->
        YanamixDialog(
            title = appStringResource(AppStrings.server_management_delete_title),
            onDismissRequest = { deleteConfirmTarget = null },
            confirmButton = {
                YanamixDialogActions(
                    primaryText = appStringResource(AppStrings.common_delete),
                    onPrimaryClick = {
                        onDeleteServer(server)
                        deleteConfirmTarget = null
                    },
                    dismissText = appStringResource(AppStrings.common_cancel),
                    onDismissClick = { deleteConfirmTarget = null },
                )
            },
        ) {
            Text(
                text = appStringResource(AppStrings.server_management_delete_message, server.name),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }

    if (showAddDialog) {
        ServerLoginDialog(
            title = appStringResource(AppStrings.server_management_add),
            initialServerUrl = "",
            initialServerName = "",
            operation = operation,
            message = dialogMessage,
            confirmText = appStringResource(AppStrings.common_add),
            onDismiss = {
                showAddDialog = false
                onDialogMessageCleared()
            },
            onDialogMessageCleared = onDialogMessageCleared,
            onTestConnection = onTestConnection,
            onLogin = { serverName, url, alternateLines, username, password ->
                onLogin(serverName, url, alternateLines, username, password)
            },
        )
    }

    editTarget?.let { server ->
        ServerLoginDialog(
            title = appStringResource(AppStrings.server_management_edit),
            initialServerUrl = server.baseUrl,
            initialServerName = server.name,
            initialAlternateLines = server.alternateLines,
            operation = operation,
            message = dialogMessage,
            confirmText = appStringResource(AppStrings.common_save),
            onDismiss = {
                editTarget = null
                onDialogMessageCleared()
            },
            onDialogMessageCleared = onDialogMessageCleared,
            onTestConnection = onTestConnection,
            onLogin = { serverName, url, alternateLines, username, password ->
                onLogin(serverName, url, alternateLines, username, password)
            },
        )
    }
}

@Composable
private fun ServerReorderableCard(
    serverId: ServerId,
    displayMode: ServerDisplayMode,
    isDragging: Boolean,
    itemPlacementModifier: Modifier,
    dragHandleModifier: Modifier,
    content: @Composable () -> Unit,
) {
    val draggingScale by animateFloatAsState(
        targetValue = if (isDragging) serverCardDraggingScale(displayMode) else 1f,
        animationSpec = ServerCardDraggingScaleAnimation,
        label = "server-card-dragging-scale",
    )
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .then(itemPlacementModifier)
            .testTag(serverCardReorderTestTag(serverId))
            .zIndex(if (isDragging) 1f else 0f)
            .graphicsLayer {
                val scale = when (displayMode) {
                    ServerDisplayMode.List -> serverListCardDraggingScale(
                        requestedScale = draggingScale,
                        cardWidth = size.width,
                        horizontalPadding = ServerListHorizontalPadding.toPx(),
                    )
                    ServerDisplayMode.Grid -> draggingScale
                }
                scaleX = scale
                scaleY = scale
            }
            .then(dragHandleModifier),
    ) {
        content()
    }
}

@Composable
private fun ServerMenuButton(
    displayMode: ServerDisplayMode,
    iconPresentation: ServerIconPresentation,
    strings: ServerManagementIconStrings,
    onDisplayModeChanged: (ServerDisplayMode) -> Unit,
    onIconPresentationChanged: (ServerIconPresentation) -> Unit,
    onManageIcons: () -> Unit,
    onManageAggregation: () -> Unit,
    onRefreshAllServers: () -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val targetIconPresentation = when (iconPresentation) {
        ServerIconPresentation.Leading -> ServerIconPresentation.Background
        ServerIconPresentation.Background -> ServerIconPresentation.Leading
    }

    val optionsMenuDescription = appStringResource(AppStrings.server_management_options_menu)

    Box {
        YanamixIconButton(
            onClick = { expanded = true },
            contentDescription = optionsMenuDescription,
        ) {
            Icon(
                imageVector = Icons.Filled.MoreVert,
                contentDescription = null,
            )
        }
        YanamixDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
        ) {
            YanamixDropdownMenuItem(
                text = appStringResource(AppStrings.server_management_refresh_all),
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Filled.Refresh,
                        contentDescription = null,
                    )
                },
                onClick = {
                    expanded = false
                    onRefreshAllServers()
                },
            )
            YanamixDropdownMenuItem(
                text = strings.iconManagement,
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Filled.Image,
                        contentDescription = null,
                    )
                },
                onClick = {
                    expanded = false
                    onManageIcons()
                },
            )
            YanamixDropdownMenuItem(
                text = strings.aggregationManagement,
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Filled.Hub,
                        contentDescription = null,
                    )
                },
                onClick = {
                    expanded = false
                    onManageAggregation()
                },
            )
            YanamixDropdownMenuItem(
                text = when (targetIconPresentation) {
                    ServerIconPresentation.Leading -> strings.switchToLeadingIconPresentation
                    ServerIconPresentation.Background -> strings.switchToBackgroundIconPresentation
                },
                leadingIcon = {
                    Icon(
                        imageVector = when (targetIconPresentation) {
                            ServerIconPresentation.Leading -> Icons.Filled.ViewList
                            ServerIconPresentation.Background -> Icons.Filled.Wallpaper
                        },
                        contentDescription = null,
                    )
                },
                onClick = {
                    expanded = false
                    onIconPresentationChanged(targetIconPresentation)
                },
            )
            YanamixDropdownMenuItem(
                text = when (displayMode) {
                    ServerDisplayMode.List -> appStringResource(AppStrings.server_management_switch_to_grid)
                    ServerDisplayMode.Grid -> appStringResource(AppStrings.server_management_switch_to_list)
                },
                leadingIcon = {
                    Icon(
                        imageVector = when (displayMode) {
                            ServerDisplayMode.List -> Icons.Filled.GridView
                            ServerDisplayMode.Grid -> Icons.Filled.ViewList
                        },
                        contentDescription = null,
                    )
                },
                onClick = {
                    expanded = false
                    onDisplayModeChanged(
                        when (displayMode) {
                            ServerDisplayMode.List -> ServerDisplayMode.Grid
                            ServerDisplayMode.Grid -> ServerDisplayMode.List
                        },
                    )
                },
            )
        }
    }
}

internal fun serverCardDraggingScale(displayMode: ServerDisplayMode): Float =
    when (displayMode) {
        // List cards are almost viewport-wide, so the stronger Grid scale would cross horizontal bounds.
        ServerDisplayMode.List -> ServerListCardDraggingScale
        ServerDisplayMode.Grid -> ServerGridCardDraggingScale
    }

internal fun serverListCardDraggingScale(
    requestedScale: Float,
    cardWidth: Float,
    horizontalPadding: Float,
): Float {
    if (cardWidth <= 0f) return requestedScale
    // Keep the uniformly scaled List card inside the viewport at every window width.
    val maximumScaleInsidePadding = 1f + horizontalPadding * 2f / cardWidth
    return requestedScale.coerceAtMost(maximumScaleInsidePadding)
}

internal fun serverCardReorderTestTag(serverId: ServerId): String = "server-card-reorder-${serverId.value}"

internal fun serverCardSharedBoundsTestTag(
    serverId: ServerId,
    displayMode: ServerDisplayMode,
): String = "server-card-shared-bounds-${serverId.value}-${displayMode.name}"

internal fun serverDisplayModeContentTestTag(displayMode: ServerDisplayMode): String =
    "server-display-mode-${displayMode.name}"

@Composable
private fun serverManagementIconStrings(): ServerManagementIconStrings =
    ServerManagementIconStrings(
        iconManagement = appStringResource(AppStrings.server_management_icon_management),
        customIcon = appStringResource(AppStrings.server_management_custom_icon),
        editTags = appStringResource(AppStrings.server_management_edit_tags),
        switchToLeadingIconPresentation = appStringResource(AppStrings.server_management_switch_to_leading_icon),
        switchToBackgroundIconPresentation = appStringResource(AppStrings.server_management_switch_to_background_icon),
        manageLibraries = appStringResource(AppStrings.server_category_manager_title),
        aggregationManagement = appStringResource(AppStrings.server_aggregation_manager_title),
    )

internal data class ServerManagementIconStrings(
    val iconManagement: String,
    val customIcon: String,
    val editTags: String,
    val switchToLeadingIconPresentation: String,
    val switchToBackgroundIconPresentation: String,
    val manageLibraries: String,
    val aggregationManagement: String,
)

internal data class ServerSidebarPinStrings(
    val pinToSidebar: String,
)

@Composable
private fun serverSidebarPinStrings(): ServerSidebarPinStrings =
    ServerSidebarPinStrings(pinToSidebar = appStringResource(AppStrings.server_management_pin_to_sidebar))
