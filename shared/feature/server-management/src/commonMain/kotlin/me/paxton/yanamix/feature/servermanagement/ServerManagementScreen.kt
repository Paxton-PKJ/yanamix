package me.paxton.yanamix.feature.servermanagement

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.BoundsTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateOffsetAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ContextualFlowRow
import androidx.compose.foundation.layout.ContextualFlowRowOverflow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Label
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material.icons.filled.ViewList
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Wallpaper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.zIndex
import me.paxton.yanamix.domain.icon.ServerCustomIcon
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.domain.server.ServerConnectionLine
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.domain.server.ServerType
import me.paxton.yanamix.ui.foundation.component.LibraryCategoryManager
import me.paxton.yanamix.ui.foundation.component.LibraryCategoryManagerItem
import me.paxton.yanamix.ui.foundation.component.ServerCardIconSource
import me.paxton.yanamix.ui.foundation.component.ServerDefaultIcon
import me.paxton.yanamix.ui.foundation.component.ServerLogo
import me.paxton.yanamix.ui.foundation.component.YanamixButton
import me.paxton.yanamix.ui.foundation.component.YanamixCard
import me.paxton.yanamix.ui.foundation.component.YanamixDialog
import me.paxton.yanamix.ui.foundation.component.YanamixDialogActions
import me.paxton.yanamix.ui.foundation.component.YanamixDropdownMenu
import me.paxton.yanamix.ui.foundation.component.YanamixDropdownMenuItem
import me.paxton.yanamix.ui.foundation.component.YanamixIconButton
import me.paxton.yanamix.ui.foundation.component.YanamixSwitchRow
import me.paxton.yanamix.ui.foundation.component.YanamixTextButton
import me.paxton.yanamix.ui.foundation.component.YanamixTextField
import me.paxton.yanamix.ui.foundation.component.serverCardIconSource
import me.paxton.yanamix.ui.foundation.component.toLocalImageModel
import me.paxton.yanamix.ui.foundation.image.AsyncMediaImage
import me.paxton.yanamix.ui.foundation.image.ImageLogScope
import me.paxton.yanamix.ui.foundation.state.EmptyState
import me.paxton.yanamix.ui.foundation.state.ErrorState
import me.paxton.yanamix.ui.foundation.state.LoadingState
import me.paxton.yanamix.ui.foundation.theme.ColorSuccess
import me.paxton.yanamix.ui.foundation.theme.cardTitleFontWeight
import me.paxton.yanamix.ui.foundation.theme.spacingL
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.ui.foundation.theme.spacingS
import kotlin.time.Clock
import sh.calvin.reorderable.DragGestureDetector
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyGridState
import sh.calvin.reorderable.rememberReorderableLazyListState
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant
import kotlin.math.roundToInt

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
private const val TagEditorDraggingScale = 1.06f
private val ServerGridCardHeight = 160.dp
private val ServerListCardHeight = 96.dp
private val ServerGridMinCellWidth = 220.dp
private val ServerListHorizontalPadding = 16.dp
// Product requirement: List cards share one information-column slot so every tag column aligns.
// The existing 65% responsive cap below only compresses this preferred width on narrow layouts.
internal val ServerListInformationColumnWidth = 140.dp
internal val ServerListCollectionCountColumnWidth = 70.dp
private val ServerListTagColumnMaxWidth = 280.dp
private val ServerListColumnSpacing = 4.dp
private val ServerListTagColumnEndSpacing = 4.dp
// The count placeable already reaches the content boundary; this compensates the remaining
// rounded-card visual inset reported in the real List rendering without changing Grid spacing.
private val ServerListCollectionCountBottomOffset = 4.dp
private val TagEditorHorizontalPadding = 12.dp
private val TagEditorVerticalPadding = 8.dp
private val TagEditorRemoveButtonSize = 32.dp
private val TagEditorRemoveIconSize = 16.dp
private val TagEditorItemSpacing = 6.dp
private const val TagEditorPlacementAnimationDurationMillis = 180
private val ServerCardDraggingScaleAnimation = spring<Float>(
    dampingRatio = Spring.DampingRatioMediumBouncy,
    stiffness = Spring.StiffnessMediumLow,
)
private val ServerCardLayoutBoundsTransform = BoundsTransform { _, _ ->
    spring(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = Spring.StiffnessMediumLow,
    )
}
private val ServerCardDraggingReturnAnimation = spring<Offset>(
    dampingRatio = Spring.DampingRatioNoBouncy,
    stiffness = Spring.StiffnessMediumLow,
)


@Composable
fun ServerManagementScreen(
    state: ServerManagementUiState,
    activeServerId: ServerId? = null,
    blockedServerIds: Set<ServerId> = emptySet(),
    requestedEditServerId: ServerId? = null,
    onRequestedEditServerHandled: () -> Unit = {},
    onRetry: () -> Unit,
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
            message = "正在加载服务器…",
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
                    onDismiss = onCloseCategoryManager,
                )
            }
            state.tagEditor?.let { editor ->
                val editorServer = state.servers.first { server -> server.id == editor.serverId }
                ServerTagEditorPanel(
                    editor = editor,
                    systemTags = serverCardLabels(editorServer, serverCardStatusStrings()),
                    onTagsChanged = { tags -> onServerCustomTagsChanged(editor.serverId, tags) },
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
    val iconStrings = serverManagementIconStrings()
    val sidebarPinStrings = serverSidebarPinStrings()
    var orderedServers by remember { mutableStateOf(servers) }
    var dragInitialServers by remember { mutableStateOf<List<ServerProfile>?>(null) }
    val lazyListState = rememberLazyListState()
    val lazyGridState = rememberLazyGridState()
    val listReorderableState = rememberReorderableLazyListState(lazyListState) { from, to ->
        orderedServers = orderedServers.moved(from.index, to.index)
    }
    val gridReorderableState = rememberReorderableLazyGridState(lazyGridState) { from, to ->
        orderedServers = orderedServers.moved(from.index, to.index)
    }
    val baseDragGestureDetector = LocalServerCardDragGestureDetector.current
    val dragGestureDetector = remember(baseDragGestureDetector) {
        object : DragGestureDetector {
            override suspend fun PointerInputScope.detect(
                onDragStart: (Offset) -> Unit,
                onDragEnd: () -> Unit,
                onDragCancel: () -> Unit,
                onDrag: (PointerInputChange, Offset) -> Unit,
            ) {
                val pointerScope = this
                with(baseDragGestureDetector) {
                    pointerScope.detect(
                        onDragStart = onDragStart,
                        onDragEnd = onDragEnd,
                        onDragCancel = {
                            onDragCancel()
                            dragInitialServers?.let { initialServers ->
                                orderedServers = initialServers
                            }
                            dragInitialServers = null
                        },
                        onDrag = onDrag,
                    )
                }
            }
        }
    }

    LaunchedEffect(servers) {
        if (!listReorderableState.isAnyItemDragging && !gridReorderableState.isAnyItemDragging) {
            orderedServers = servers
        }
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
        dragInitialServers = orderedServers
    }

    fun finishDrag() {
        val initialServers = dragInitialServers
        val nextServers = orderedServers
        if (initialServers != null && nextServers.map { it.id } != initialServers.map { it.id }) {
            onServerOrderChanged(nextServers.map { it.id })
        }
        dragInitialServers = null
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
                    text = "服务器管理",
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

            if (!showAddDialog && editTarget == null && deleteConfirmTarget == null) {
                message?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp),
                    )
                }
            }

            if (servers.isEmpty()) {
                EmptyState(message = "没有已配置的服务器")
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
                                items(orderedServers, key = { it.id.value }) { server ->
                                    ReorderableItem(
                                        state = listReorderableState,
                                        key = server.id.value,
                                    ) { isServerDragging ->
                                        val draggingScale by animateFloatAsState(
                                            targetValue = if (isServerDragging) {
                                                serverCardDraggingScale(ServerDisplayMode.List)
                                            } else {
                                                1f
                                            },
                                            animationSpec = ServerCardDraggingScaleAnimation,
                                            label = "server-card-dragging-scale",
                                        )
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .animateItem()
                                                .testTag(serverCardReorderTestTag(server.id))
                                                .zIndex(if (isServerDragging) 1f else 0f)
                                                .graphicsLayer {
                                                    val safeDraggingScale = serverListCardDraggingScale(
                                                        requestedScale = draggingScale,
                                                        cardWidth = size.width,
                                                        horizontalPadding = ServerListHorizontalPadding.toPx(),
                                                    )
                                                    scaleX = safeDraggingScale
                                                    scaleY = safeDraggingScale
                                                }
                                                .draggableHandle(
                                                    onDragStarted = { startDrag() },
                                                    onDragStopped = { finishDrag() },
                                                    dragGestureDetector = dragGestureDetector,
                                                ),
                                        ) {
                                            ServerCardItem(
                                                server = server,
                                                displayMode = ServerDisplayMode.List,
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
                                                                ServerDisplayMode.List,
                                                            ),
                                                        )
                                                },
                                            )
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
                                items(orderedServers, key = { it.id.value }) { server ->
                                    ReorderableItem(
                                        state = gridReorderableState,
                                        key = server.id.value,
                                    ) { isServerDragging ->
                                        val draggingScale by animateFloatAsState(
                                            targetValue = if (isServerDragging) {
                                                serverCardDraggingScale(ServerDisplayMode.Grid)
                                            } else {
                                                1f
                                            },
                                            animationSpec = ServerCardDraggingScaleAnimation,
                                            label = "server-card-dragging-scale",
                                        )
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .animateItem()
                                                .testTag(serverCardReorderTestTag(server.id))
                                                .zIndex(if (isServerDragging) 1f else 0f)
                                                .graphicsLayer {
                                                    scaleX = draggingScale
                                                    scaleY = draggingScale
                                                }
                                                .draggableHandle(
                                                    onDragStarted = { startDrag() },
                                                    onDragStopped = { finishDrag() },
                                                    dragGestureDetector = dragGestureDetector,
                                                ),
                                        ) {
                                            ServerCardItem(
                                                server = server,
                                                displayMode = ServerDisplayMode.Grid,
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
                                                                ServerDisplayMode.Grid,
                                                            ),
                                                        )
                                                },
                                            )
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
                contentDescription = "添加服务器",
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        }
    }

    // Delete confirmation dialog
    deleteConfirmTarget?.let { server ->
        YanamixDialog(
            title = "删除服务器",
            onDismissRequest = { deleteConfirmTarget = null },
            confirmButton = {
                YanamixDialogActions(
                    primaryText = "删除",
                    onPrimaryClick = {
                        onDeleteServer(server)
                        deleteConfirmTarget = null
                    },
                    dismissText = "取消",
                    onDismissClick = { deleteConfirmTarget = null },
                )
            },
        ) {
            Text(
                text = "确定要删除服务器「${server.name}」吗？\n该操作不可撤销。",
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }

    if (showAddDialog) {
        ServerLoginDialog(
            title = "添加服务器",
            initialServerUrl = "",
            initialServerName = "",
            operation = operation,
            message = dialogMessage,
            confirmText = "添加",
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
            title = "编辑服务器",
            initialServerUrl = server.baseUrl,
            initialServerName = server.name,
            initialAlternateLines = server.alternateLines,
            operation = operation,
            message = dialogMessage,
            confirmText = "保存",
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

    Box {
        YanamixIconButton(
            onClick = { expanded = true },
            contentDescription = "服务器选项菜单",
        ) {
            Icon(
                imageVector = Icons.Filled.MoreVert,
                contentDescription = "服务器选项菜单",
            )
        }
        YanamixDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
        ) {
            YanamixDropdownMenuItem(
                text = "刷新全部服务器",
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
                    ServerDisplayMode.List -> "切换为网格视图"
                    ServerDisplayMode.Grid -> "切换为列表视图"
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

@Composable
private fun ServerCardItem(
    server: ServerProfile,
    displayMode: ServerDisplayMode,
    isActive: Boolean,
    onEdit: () -> Unit,
    onClick: () -> Unit,
    onDeleteRequested: () -> Unit,
    onPickServerIcon: () -> Unit,
    onManageCategories: () -> Unit,
    onEditTags: () -> Unit,
    onRefresh: () -> Unit,
    pinnedToSidebar: Boolean,
    pinUpdateInProgress: Boolean,
    onPinnedToSidebarChanged: (Boolean) -> Unit,
    details: ServerCardDetails,
    usernameVisible: Boolean,
    usernameVisibilityEnabled: Boolean,
    onUsernameVisibleChanged: (Boolean) -> Unit,
    lastPlayedVisible: Boolean,
    lastPlayedVisibilityEnabled: Boolean,
    onLastPlayedVisibleChanged: (Boolean) -> Unit,
    iconPresentation: ServerIconPresentation,
    iconStrings: ServerManagementIconStrings,
    sidebarPinStrings: ServerSidebarPinStrings,
    blocked: Boolean,
    modifier: Modifier = Modifier,
) {
    val iconSource = serverCardIconSource(server)
    val statusStrings = serverCardStatusStrings()
    val cardSizeModifier = if (displayMode == ServerDisplayMode.Grid) {
        // Product requirement: every Grid card has the same fixed height. Text lines below are bounded
        // and ellipsized so long legal names/usernames cannot resize one card and break the grid.
        Modifier.fillMaxWidth().height(ServerGridCardHeight)
    } else {
        // Background icons are 96dp and participate in Box measurement. Keep List cards at the
        // same established height so switching to a 40dp leading icon cannot shrink and clip content.
        Modifier.fillMaxWidth().height(ServerListCardHeight)
    }
    YanamixCard(
        onClick = onClick,
        modifier = modifier,
        contentPadding = if (displayMode == ServerDisplayMode.Grid) {
            PaddingValues(spacingS)
        } else {
            PaddingValues(start = spacingS, top = spacingS, end = spacingS, bottom = 0.dp)
        },
    ) {
        Box(modifier = cardSizeModifier) {
            AnimatedVisibility(
                visible = iconPresentation == ServerIconPresentation.Background && iconSource != null,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier
                    .matchParentSize()
                    .testTag(
                        serverIconPresentationContentTestTag(
                            displayMode = displayMode,
                            iconPresentation = ServerIconPresentation.Background,
                        ),
                    ),
            ) {
                Box(Modifier.fillMaxSize()) {
                    iconSource?.let { icon -> ServerCardBackgroundIcon(icon = icon) }
                }
            }
            if (displayMode == ServerDisplayMode.Grid) {
                Column(
                    modifier = Modifier.fillMaxSize().padding(6.dp),
                ) {
                    Row(verticalAlignment = Alignment.Top) {
                        ServerCardLeadingIconTransition(
                            icon = iconSource,
                            visible = iconPresentation == ServerIconPresentation.Leading,
                            displayMode = displayMode,
                        )
                        ServerCardIdentity(
                            server = server,
                            strings = statusStrings,
                            modifier = Modifier.weight(1f),
                        )
                        ServerCardOptionsButton(
                            onEdit = onEdit,
                            onDeleteRequested = onDeleteRequested,
                            onPickServerIcon = onPickServerIcon,
                            onManageCategories = onManageCategories,
                            onEditTags = onEditTags,
                            onRefresh = onRefresh,
                            isRefreshing = details.isRefreshing,
                            pinnedToSidebar = pinnedToSidebar,
                            pinUpdateInProgress = pinUpdateInProgress,
                            onPinnedToSidebarChanged = onPinnedToSidebarChanged,
                            usernameVisible = usernameVisible,
                            usernameVisibilityEnabled = usernameVisibilityEnabled,
                            onUsernameVisibleChanged = onUsernameVisibleChanged,
                            lastPlayedVisible = lastPlayedVisible,
                            lastPlayedVisibilityEnabled = lastPlayedVisibilityEnabled,
                            onLastPlayedVisibleChanged = onLastPlayedVisibleChanged,
                            sidebarPinStrings = sidebarPinStrings,
                            showUsernameText = statusStrings.showUsername,
                            showLastPlayedText = statusStrings.showLastPlayed,
                            strings = iconStrings,
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    ServerGridCardMetadataRow(
                        server = server,
                        details = details,
                        blocked = blocked,
                        usernameVisible = usernameVisible,
                        lastPlayedVisible = lastPlayedVisible,
                        strings = statusStrings,
                    )
                    Spacer(Modifier.height(6.dp))
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .clipToBounds(),
                    ) {
                        ServerCardTagsPreview(
                            items = serverCardTagItems(server, statusStrings),
                            onOverflowClick = onEditTags,
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(bottom = 6.dp)
                                .clipToBounds(),
                            compactLayout = true,
                            maxLines = Int.MAX_VALUE,
                        )
                    }
                    ServerCollectionCountsRow(details.collectionCounts, statusStrings)
                }
            } else {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 72.dp)
                        .padding(start = 2.dp, top = 2.dp, end = 2.dp, bottom = 0.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ServerCardLeadingIconTransition(
                        icon = iconSource,
                        visible = iconPresentation == ServerIconPresentation.Leading,
                        displayMode = displayMode,
                    )
                    ServerListCardColumns(
                        modifier = Modifier.weight(1f).heightIn(min = 72.dp),
                        information = {
                            Column {
                                ServerCardIdentity(
                                    server = server,
                                    strings = statusStrings,
                                )
                                Spacer(Modifier.height(4.dp))
                                ServerGridCardMetadataRow(
                                    server = server,
                                    details = details,
                                    blocked = blocked,
                                    usernameVisible = usernameVisible,
                                    lastPlayedVisible = lastPlayedVisible,
                                    strings = statusStrings,
                                    modifier = Modifier,
                                )
                            }
                        },
                        counts = {
                            ServerCollectionCountsRow(
                                state = details.collectionCounts,
                                strings = statusStrings,
                                layout = ServerCollectionCountsLayout.EqualColumns,
                            )
                        },
                        tags = {
                            ServerCardTagsPreview(
                                items = serverCardTagItems(server, statusStrings),
                                onOverflowClick = onEditTags,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(vertical = 4.dp)
                                    .clipToBounds(),
                                compactLayout = true,
                                maxLines = Int.MAX_VALUE,
                            )
                        },
                    )
                    ServerCardOptionsButton(
                        onEdit = onEdit,
                        onDeleteRequested = onDeleteRequested,
                        onPickServerIcon = onPickServerIcon,
                        onManageCategories = onManageCategories,
                        onEditTags = onEditTags,
                        onRefresh = onRefresh,
                        isRefreshing = details.isRefreshing,
                        pinnedToSidebar = pinnedToSidebar,
                        pinUpdateInProgress = pinUpdateInProgress,
                        onPinnedToSidebarChanged = onPinnedToSidebarChanged,
                        usernameVisible = usernameVisible,
                        usernameVisibilityEnabled = usernameVisibilityEnabled,
                        onUsernameVisibleChanged = onUsernameVisibleChanged,
                        lastPlayedVisible = lastPlayedVisible,
                        lastPlayedVisibilityEnabled = lastPlayedVisibilityEnabled,
                        onLastPlayedVisibleChanged = onLastPlayedVisibleChanged,
                        sidebarPinStrings = sidebarPinStrings,
                        showUsernameText = statusStrings.showUsername,
                        showLastPlayedText = statusStrings.showLastPlayed,
                        strings = iconStrings,
                    )
                }
            }
        }
    }
}

private enum class ServerListCardSlot {
    Information,
    Counts,
    Tags,
}

@Composable
internal fun ServerListCardColumns(
    information: @Composable () -> Unit,
    counts: @Composable () -> Unit,
    tags: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    SubcomposeLayout(modifier = modifier) { constraints ->
        val informationWidth = serverListInformationColumnWidth(
            containerWidth = constraints.maxWidth,
            preferredWidth = ServerListInformationColumnWidth.roundToPx(),
        )
        val informationConstraints = constraints.copy(
            minWidth = informationWidth,
            maxWidth = informationWidth,
            minHeight = 0,
        )
        val informationPlaceable = subcompose(ServerListCardSlot.Information, information)
            .single()
            .measure(informationConstraints)
        val countsPlaceable = subcompose(ServerListCardSlot.Counts, counts)
            .single()
            .measure(informationConstraints)
        val countsSpacing = 6.dp.roundToPx()
        val layoutHeight = (informationPlaceable.height + countsSpacing + countsPlaceable.height)
            .coerceIn(constraints.minHeight, constraints.maxHeight)
        val columnSpacing = ServerListColumnSpacing.roundToPx()
        val endSpacing = ServerListTagColumnEndSpacing.roundToPx()
        val tagColumnWidth = serverListTagColumnWidth(
            containerWidth = constraints.maxWidth,
            informationWidth = informationWidth,
            columnSpacing = columnSpacing,
            endSpacing = endSpacing,
            preferredWidth = ServerListTagColumnMaxWidth.roundToPx(),
        )
        val tagsPlaceable = subcompose(ServerListCardSlot.Tags, tags)
            .singleOrNull()
            ?.measure(
                constraints.copy(
                    minWidth = tagColumnWidth,
                    maxWidth = tagColumnWidth,
                    minHeight = layoutHeight,
                    maxHeight = layoutHeight,
                ),
            )

        layout(width = constraints.maxWidth, height = layoutHeight) {
            informationPlaceable.placeRelative(x = 0, y = 0)
            countsPlaceable.placeRelative(
                x = 0,
                y = serverListBottomAlignedY(
                    containerHeight = layoutHeight,
                    contentHeight = countsPlaceable.height,
                    visualBottomOffset = ServerListCollectionCountBottomOffset.roundToPx(),
                ),
            )
            tagsPlaceable?.placeRelative(
                x = informationWidth + columnSpacing,
                y = 0,
            )
        }
    }
}

internal fun serverListInformationColumnWidth(
    containerWidth: Int,
    preferredWidth: Int,
): Int = minOf(
    preferredWidth,
    (containerWidth * 0.65f).roundToInt(),
)

internal fun serverListBottomAlignedY(
    containerHeight: Int,
    contentHeight: Int,
    visualBottomOffset: Int = 0,
): Int = containerHeight - contentHeight + visualBottomOffset

internal fun serverListTagColumnWidth(
    containerWidth: Int,
    informationWidth: Int,
    columnSpacing: Int,
    endSpacing: Int,
    preferredWidth: Int,
): Int = minOf(
    preferredWidth,
    (containerWidth - informationWidth - columnSpacing - endSpacing).coerceAtLeast(0),
)

@Composable
private fun ServerCardIdentity(
    server: ServerProfile,
    strings: ServerCardStatusStrings,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier) {
        Text(
            text = server.name,
            style = MaterialTheme.typography.titleMedium,
            // 原为硬写 Bold，收敛到全局卡片主标题字重：本 identity 同时用于列表态与网格态服务器卡，
            // 与下方 bodySmall 低强调副标题拉开层级（见 cardTitleFontWeight）。
            fontWeight = cardTitleFontWeight,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = serverTypeSubtitle(server, strings),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ServerCardMetadataRow(
    server: ServerProfile,
    details: ServerCardDetails,
    blocked: Boolean,
    usernameVisible: Boolean,
    lastPlayedVisible: Boolean,
    strings: ServerCardStatusStrings,
) {
    val username = (details.username as? ServerCardFieldState.Ready)?.value
    val showUsername = server.loggedIn && !blocked && usernameVisible && !username.isNullOrBlank()
    val authLabel = when {
        blocked -> strings.loginExpired
        !server.loggedIn -> strings.signedOut
        else -> null
    }
    val lastPlayed = if (server.loggedIn && lastPlayedVisible) {
        serverCardLastPlayedText(details.lastPlayedDate, Clock.System.now(), strings)
    } else {
        null
    }
    if (authLabel == null && !showUsername && lastPlayed == null) return

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (authLabel != null || showUsername) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier.size(6.dp).background(
                        if (authLabel == null) ColorSuccess else MaterialTheme.colorScheme.error,
                        CircleShape,
                    ),
                )
                Spacer(Modifier.width(3.dp))
                Text(
                    text = authLabel ?: username.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        } else {
            Spacer(Modifier.weight(1f))
        }
        lastPlayed?.let {
            Text(
                text = it,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
    }
}

internal data class ServerGridCardMetadataPresentation(
    val showSessionDot: Boolean,
    val text: String,
    val sessionBlocked: Boolean = false,
)

internal fun serverGridCardMetadataPresentation(
    server: ServerProfile,
    details: ServerCardDetails,
    usernameVisible: Boolean,
    lastPlayedVisible: Boolean,
    now: Instant,
    strings: ServerCardStatusStrings,
    blocked: Boolean = false,
): ServerGridCardMetadataPresentation? {
    val username = (details.username as? ServerCardFieldState.Ready)?.value
        ?.takeIf { server.loggedIn && !blocked && usernameVisible && it.isNotBlank() }
    val authLabel = when {
        blocked -> strings.loginExpired
        !server.loggedIn -> strings.signedOut
        else -> null
    }
    val lastPlayed = if (server.loggedIn && lastPlayedVisible) {
        serverCardLastPlayedText(details.lastPlayedDate, now, strings)
    } else {
        null
    }
    val text = listOfNotNull(authLabel ?: username, lastPlayed).joinToString(" | ")
    return text.takeIf { it.isNotEmpty() }?.let {
        ServerGridCardMetadataPresentation(
            showSessionDot = authLabel != null || username != null,
            sessionBlocked = authLabel != null,
            text = it,
        )
    }
}

@Composable
private fun ServerGridCardMetadataRow(
    server: ServerProfile,
    details: ServerCardDetails,
    blocked: Boolean,
    usernameVisible: Boolean,
    lastPlayedVisible: Boolean,
    strings: ServerCardStatusStrings,
    modifier: Modifier = Modifier.fillMaxWidth(),
) {
    val presentation = serverGridCardMetadataPresentation(
        server = server,
        details = details,
        usernameVisible = usernameVisible,
        lastPlayedVisible = lastPlayedVisible,
        now = Clock.System.now(),
        strings = strings,
        blocked = blocked,
    ) ?: return

    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (presentation.showSessionDot) {
            Box(
                Modifier.size(6.dp).background(
                    if (presentation.sessionBlocked) MaterialTheme.colorScheme.error else ColorSuccess,
                    CircleShape,
                ),
            )
            Spacer(Modifier.width(3.dp))
        }
        Text(
            text = presentation.text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

internal fun serverCardLastPlayedText(
    state: ServerCardFieldState<Instant?>,
    now: Instant,
    strings: ServerCardStatusStrings,
): String? {
    val lastPlayedDate = (state as? ServerCardFieldState.Ready)?.value ?: return null
    // “距离上次观看”在语义上不能为负；服务端/客户端时钟偏差导致未来时间时只归零展示，原始 Instant 不变。
    val days = (now - lastPlayedDate).inWholeDays.coerceAtLeast(0)
    return strings.lastPlayedDays(days)
}

internal fun serverCardMovieCountText(state: ServerCardFieldState<ServerCardCollectionCounts>): String =
    (state as? ServerCardFieldState.Ready)?.value?.movieCount?.toString() ?: "—"

internal fun serverCardSeriesCountText(state: ServerCardFieldState<ServerCardCollectionCounts>): String =
    (state as? ServerCardFieldState.Ready)?.value?.seriesCount?.toString() ?: "—"

@Composable
internal fun ServerCollectionCountsRow(
    state: ServerCardFieldState<ServerCardCollectionCounts>,
    strings: ServerCardStatusStrings,
    layout: ServerCollectionCountsLayout = ServerCollectionCountsLayout.SpaceBetween,
) {
    val movieCount = serverCardMovieCountText(state)
    val seriesCount = serverCardSeriesCountText(state)
    val equalColumns = layout == ServerCollectionCountsLayout.EqualColumns
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (equalColumns) {
            Arrangement.Start
        } else {
            Arrangement.SpaceBetween
        },
    ) {
        Row(
            modifier = if (equalColumns) Modifier.width(ServerListCollectionCountColumnWidth) else Modifier,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Filled.Movie,
                contentDescription = strings.movies,
                modifier = Modifier.size(16.dp),
            )
            Spacer(Modifier.width(3.dp))
            Text(movieCount, style = MaterialTheme.typography.labelMedium)
        }
        Row(
            modifier = Modifier,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Filled.Tv,
                contentDescription = strings.series,
                modifier = Modifier.size(16.dp),
            )
            Spacer(Modifier.width(3.dp))
            Text(seriesCount, style = MaterialTheme.typography.labelMedium)
        }
    }
}

internal enum class ServerCollectionCountsLayout {
    SpaceBetween,
    EqualColumns,
}

internal data class ServerCardStatusStrings(
    val aggregation: String,
    val pinned: String,
    val showUsername: String,
    val showLastPlayed: String,
    val signedOut: String = "Signed out",
    val loginExpired: String = "Login expired",
    val lastPlayedDays: (Long) -> String,
    val movies: String,
    val series: String,
    val type: (ServerType) -> String,
    val alternateLines: (Int) -> String,
)

internal fun serverCardStatusStrings(): ServerCardStatusStrings =
    when (AppLanguageSettings.lockedDisplayLanguage) {
        AppDisplayLanguage.SimplifiedChinese -> ServerCardStatusStrings(
            aggregation = "聚合",
            pinned = "钉住",
            showUsername = "显示用户名",
            showLastPlayed = "显示上次观看时间",
            signedOut = "未登录",
            loginExpired = "登录失效",
            lastPlayedDays = { days -> "${days}天前" },
            movies = "电影数量",
            series = "剧集数量",
            type = { type ->
                when (type) {
                    ServerType.Emby -> "Emby"
                    ServerType.Jellyfin -> "Jellyfin"
                    ServerType.WebDav -> "WebDAV"
                    ServerType.Local -> "本地媒体"
                    ServerType.Unknown -> "未知"
                }
            },
            alternateLines = { "另有 ${it} 条备选线路" },
        )
        else -> ServerCardStatusStrings(
            aggregation = "Aggregate",
            pinned = "Pinned",
            showUsername = "Show username",
            showLastPlayed = "Show last watched",
            signedOut = "Signed out",
            loginExpired = "Login expired",
            lastPlayedDays = { days -> "${days}d ago" },
            movies = "Movie count",
            series = "Series count",
            type = { type ->
                when (type) {
                    ServerType.Emby -> "Emby"
                    ServerType.Jellyfin -> "Jellyfin"
                    ServerType.WebDav -> "WebDAV"
                    ServerType.Local -> "Local media"
                    ServerType.Unknown -> "Unknown"
                }
            },
            alternateLines = { "$it alternate ${if (it == 1) "line" else "lines"}" },
        )
    }

internal fun serverCardLabels(
    server: ServerProfile,
    strings: ServerCardStatusStrings,
): List<String> = buildList {
    if (server.participatesInAggregation) add(strings.aggregation)
    if (server.pinnedToSidebar) add(strings.pinned)
    if (server.alternateLines.isNotEmpty()) add(strings.alternateLines(server.alternateLines.size))
}

internal fun serverCardSummary(
    server: ServerProfile,
    strings: ServerCardStatusStrings,
): String = serverCardLabels(server, strings).joinToString(" · ")

internal sealed interface TagSubmission {
    data object Empty : TagSubmission
    data class Duplicate(val index: Int) : TagSubmission
    data class Added(val tags: List<String>) : TagSubmission
}

internal fun resolveTagSubmission(draft: String, existingTags: List<String>): TagSubmission {
    val normalized = draft.trim()
    if (normalized.isEmpty()) return TagSubmission.Empty
    val duplicateIndex = existingTags.indexOf(normalized)
    return if (duplicateIndex >= 0) {
        TagSubmission.Duplicate(duplicateIndex)
    } else {
        TagSubmission.Added(existingTags + normalized)
    }
}

internal sealed interface ServerTagEditorFlowItem {
    data class System(val label: String) : ServerTagEditorFlowItem
    data class User(val label: String) : ServerTagEditorFlowItem
    data object Input : ServerTagEditorFlowItem
}

internal fun serverTagEditorFlowItems(
    systemTags: List<String>,
    userTags: List<String>,
): List<ServerTagEditorFlowItem> = buildList {
    systemTags.forEach { label -> add(ServerTagEditorFlowItem.System(label)) }
    userTags.forEach { label -> add(ServerTagEditorFlowItem.User(label)) }
    add(ServerTagEditorFlowItem.Input)
}

internal fun remainingTagCount(totalItemCount: Int, shownItemCount: Int): Int =
    (totalItemCount - shownItemCount).coerceAtLeast(0)

internal fun moveTag(tags: List<String>, fromIndex: Int, toIndex: Int): List<String> =
    tags.toMutableList().apply { add(toIndex, removeAt(fromIndex)) }

internal sealed interface ServerCardTagItem {
    val label: String

    data class User(override val label: String) : ServerCardTagItem
    data class System(override val label: String) : ServerCardTagItem
}

internal fun serverCardTagItems(
    server: ServerProfile,
    strings: ServerCardStatusStrings,
): List<ServerCardTagItem> = buildList {
    serverCardLabels(server, strings).forEach { label -> add(ServerCardTagItem.System(label)) }
    server.customTags.forEach { tag -> add(ServerCardTagItem.User(tag)) }
}

internal fun tagReorderTargetIndex(
    tags: List<String>,
    itemBounds: Map<String, Rect>,
    dragCenter: Offset,
): Int? = tags.mapIndexedNotNull { index, tag ->
    val center = itemBounds[tag]?.center ?: return@mapIndexedNotNull null
    val dx = center.x - dragCenter.x
    val dy = center.y - dragCenter.y
    index to (dx * dx + dy * dy)
}.minByOrNull { it.second }?.first

internal fun moveTagToFrozenSlot(
    tags: List<String>,
    draggedTag: String,
    slotBounds: List<Rect>,
    dragCenter: Offset,
): List<String> {
    val fromIndex = tags.indexOf(draggedTag)
    val toIndex = slotBounds.mapIndexed { index, bounds ->
        val dx = bounds.center.x - dragCenter.x
        val dy = bounds.center.y - dragCenter.y
        index to (dx * dx + dy * dy)
    }.minByOrNull { it.second }?.first
    return if (fromIndex >= 0 && toIndex != null && toIndex in tags.indices && fromIndex != toIndex) {
        moveTag(tags, fromIndex, toIndex)
    } else {
        tags
    }
}

internal fun serverTypeSubtitle(
    server: ServerProfile,
    strings: ServerCardStatusStrings,
): String {
    val type = strings.type(server.type)
    val version = server.serverVersion?.trim()?.takeIf { it.isNotEmpty() }
    return if (version != null && (server.type == ServerType.Emby || server.type == ServerType.Jellyfin)) {
        "$type · $version"
    } else {
        type
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ServerCardTagsPreview(
    items: List<ServerCardTagItem>,
    onOverflowClick: () -> Unit,
    modifier: Modifier = Modifier,
    compactLayout: Boolean = false,
    maxLines: Int = 2,
) {
    if (items.isEmpty()) return
    val snapshot = items.toList()
    // Contextual Flow 会独立重组子项；以列表内容为 key 重建布局，确保 itemCount 与 index lookup 来自同一快照。
    key(snapshot) {
        ContextualFlowRow(
            modifier = modifier,
            itemCount = snapshot.size,
            maxLines = maxLines,
            overflow = ContextualFlowRowOverflow.expandIndicator {
                val remaining = remainingTagCount(totalItemCount, shownItemCount)
                ServerUserTagChip(
                    label = "+$remaining",
                    onClick = onOverflowClick,
                    compactLayout = compactLayout,
                )
            },
            horizontalArrangement = Arrangement.spacedBy(3.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
            itemVerticalAlignment = if (compactLayout) Alignment.CenterVertically else Alignment.Top,
        ) { index ->
            when (val item = snapshot[index]) {
                is ServerCardTagItem.User -> ServerUserTagChip(
                    label = item.label,
                    compactLayout = compactLayout,
                )
                is ServerCardTagItem.System -> ServerStatusChip(
                    label = item.label,
                    prominent = compactLayout,
                )
            }
        }
    }
}

@Composable
private fun ServerUserTagChip(
    label: String,
    onClick: (() -> Unit)? = null,
    borderColor: Color = MaterialTheme.colorScheme.outlineVariant,
    compactLayout: Boolean = false,
) {
    val shape = RoundedCornerShape(999.dp)
    if (compactLayout && onClick == null) {
        // Grid 普通标签不可交互，不应走 clickable Surface 而被 Material 最小触控尺寸撑高。
        Surface(
            color = Color.Transparent,
            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            border = BorderStroke(1.dp, borderColor),
            shape = shape,
        ) {
            ServerUserTagChipText(label)
        }
    } else if (compactLayout) {
        // Grid 固定 160dp，+N 必须与其他胶囊同高；完整 48dp 级编辑入口仍由卡片选项菜单提供。
        CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp) {
            Surface(
                onClick = requireNotNull(onClick),
                color = Color.Transparent,
                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                border = BorderStroke(1.dp, borderColor),
                shape = shape,
            ) {
                ServerUserTagChipText(label)
            }
        }
    } else {
        Surface(
            onClick = onClick ?: {},
            enabled = onClick != null,
            color = Color.Transparent,
            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            border = BorderStroke(1.dp, borderColor),
            shape = shape,
        ) {
            ServerUserTagChipText(label)
        }
    }
}

@Composable
private fun ServerUserTagChipText(label: String) {
    Text(
        text = label,
        style = MaterialTheme.typography.labelSmall,
        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
    )
}

@Composable
private fun ServerStatusChip(
    label: String,
    prominent: Boolean = false,
    editorLayout: Boolean = false,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = CircleShape,
        color = if (prominent) {
            MaterialTheme.colorScheme.secondaryContainer
        } else {
            MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.82f)
        },
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        border = BorderStroke(
            width = 1.dp,
            color = if (prominent) {
                MaterialTheme.colorScheme.secondary.copy(alpha = 0.78f)
            } else {
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.72f)
            },
        ),
    ) {
        Text(
            text = label,
            style = if (editorLayout) {
                MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold)
            } else if (prominent) {
                MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold)
            } else {
                MaterialTheme.typography.labelSmall
            },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(
                horizontal = if (editorLayout) TagEditorHorizontalPadding else 8.dp,
                vertical = if (editorLayout) TagEditorVerticalPadding else 3.dp,
            ),
        )
    }
}

@Composable
private fun ServerCardLeadingIconTransition(
    icon: ServerCardIconSource?,
    visible: Boolean,
    displayMode: ServerDisplayMode,
) {
    AnimatedVisibility(
        visible = visible && icon != null,
        enter = fadeIn() + expandHorizontally(expandFrom = Alignment.Start),
        exit = fadeOut() + shrinkHorizontally(shrinkTowards = Alignment.Start),
        modifier = Modifier.testTag(
            serverIconPresentationContentTestTag(
                displayMode = displayMode,
                iconPresentation = ServerIconPresentation.Leading,
            ),
        ),
    ) {
        icon?.let {
            Row {
                ServerCardLeadingIcon(icon = it)
                Spacer(modifier = Modifier.width(4.dp))
            }
        }
    }
}

@Composable
private fun ServerCardLeadingIcon(icon: ServerCardIconSource) {
    // Integral sizing avoids an extra raster resample when switching from background to leading mode.
    ServerLogo(icon = icon, modifier = Modifier.size(40.dp))
}

@Composable
private fun BoxScope.ServerCardBackgroundIcon(icon: ServerCardIconSource) {
    val modifier = Modifier
        .align(Alignment.BottomEnd)
        .offset(x = 18.dp, y = 18.dp)
        .size(96.dp)
        .graphicsLayer(alpha = 0.20f)
        .drawWithContent {
            drawContent()
            drawRect(
                color = Color.White.copy(alpha = 0.28f),
                blendMode = BlendMode.SrcAtop,
            )
        }
    when (icon) {
        is ServerCardIconSource.Custom -> AsyncMediaImage(
            url = icon.icon.localFilePath.toLocalImageModel(),
            contentDescription = icon.icon.iconName,
            contentScale = ContentScale.Crop,
            modifier = modifier,
            // 背景与前导模式共享同一本地 Logo；始终原图解码，避免较小调用点的缓存位图被放大。
            fullSize = true,
            publicContentKey = icon.icon.localFilePath,
            // 与 ServerLogo 同一稳定类型：本地图标文件名是内容哈希，否则一批图标会裂成一图一棵日志树。
            logKind = ImageLogScope.KindServerIcon,
        )
        is ServerCardIconSource.Default -> ServerDefaultIcon(
            kind = icon.kind,
            modifier = modifier,
            showContainer = false,
        )
    }
}

@Composable
private fun ServerCardOptionsButton(
    onEdit: () -> Unit,
    onDeleteRequested: () -> Unit,
    onPickServerIcon: () -> Unit,
    onManageCategories: () -> Unit,
    onEditTags: () -> Unit,
    onRefresh: () -> Unit,
    isRefreshing: Boolean,
    pinnedToSidebar: Boolean,
    pinUpdateInProgress: Boolean,
    onPinnedToSidebarChanged: (Boolean) -> Unit,
    usernameVisible: Boolean,
    usernameVisibilityEnabled: Boolean,
    onUsernameVisibleChanged: (Boolean) -> Unit,
    lastPlayedVisible: Boolean,
    lastPlayedVisibilityEnabled: Boolean,
    onLastPlayedVisibleChanged: (Boolean) -> Unit,
    sidebarPinStrings: ServerSidebarPinStrings,
    showUsernameText: String,
    showLastPlayedText: String,
    strings: ServerManagementIconStrings,
) {
    var expanded by remember { mutableStateOf(false) }

    Box {
        YanamixIconButton(
            onClick = { expanded = true },
            contentDescription = "服务器选项",
            modifier = Modifier.size(36.dp),
        ) {
            Icon(
                imageVector = Icons.Filled.MoreVert,
                contentDescription = "服务器选项",
                modifier = Modifier.size(18.dp),
            )
        }
        YanamixDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
        ) {
            YanamixDropdownMenuItem(
                text = "刷新",
                onClick = {
                    expanded = false
                    onRefresh()
                },
                enabled = !isRefreshing,
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Filled.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                    )
                },
            )
            YanamixDropdownMenuItem(
                text = strings.customIcon,
                onClick = {
                    expanded = false
                    onPickServerIcon()
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Filled.Image,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                    )
                },
            )
            YanamixDropdownMenuItem(
                text = strings.editTags,
                onClick = {
                    expanded = false
                    onEditTags()
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Filled.Label,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                    )
                },
            )
            YanamixDropdownMenuItem(
                text = strings.manageLibraries,
                onClick = {
                    expanded = false
                    onManageCategories()
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Filled.VideoLibrary,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                    )
                },
            )
            YanamixDropdownMenuItem(
                text = sidebarPinStrings.pinToSidebar,
                onClick = {
                    onPinnedToSidebarChanged(!pinnedToSidebar)
                },
                enabled = !pinUpdateInProgress,
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Filled.PushPin,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                    )
                },
                trailingContent = {
                    Checkbox(
                        checked = pinnedToSidebar,
                        onCheckedChange = null,
                        enabled = !pinUpdateInProgress,
                        modifier = Modifier.scale(0.85f),
                    )
                },
            )
            YanamixDropdownMenuItem(
                text = showUsernameText,
                onClick = {
                    onUsernameVisibleChanged(!usernameVisible)
                },
                enabled = usernameVisibilityEnabled,
                leadingIcon = {
                    Icon(
                        imageVector = if (usernameVisible) Icons.Filled.Visibility else Icons.Filled.VisibilityOff,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                    )
                },
                trailingContent = {
                    Checkbox(
                        checked = usernameVisible,
                        onCheckedChange = null,
                        enabled = usernameVisibilityEnabled,
                        modifier = Modifier.scale(0.85f),
                    )
                },
            )
            YanamixDropdownMenuItem(
                text = showLastPlayedText,
                onClick = {
                    onLastPlayedVisibleChanged(!lastPlayedVisible)
                },
                enabled = lastPlayedVisibilityEnabled,
                leadingIcon = {
                    Icon(
                        imageVector = if (lastPlayedVisible) Icons.Filled.Visibility else Icons.Filled.VisibilityOff,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                    )
                },
                trailingContent = {
                    Checkbox(
                        checked = lastPlayedVisible,
                        onCheckedChange = null,
                        enabled = lastPlayedVisibilityEnabled,
                        modifier = Modifier.scale(0.85f),
                    )
                },
            )
            YanamixDropdownMenuItem(
                text = "编辑",
                onClick = {
                    expanded = false
                    onEdit()
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Filled.Edit,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                    )
                },
            )
            YanamixDropdownMenuItem(
                text = "删除",
                onClick = {
                    expanded = false
                    onDeleteRequested()
                },
                textColor = MaterialTheme.colorScheme.error,
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Filled.Delete,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                        tint = MaterialTheme.colorScheme.error,
                    )
                },
            )
        }
    }
}

private data class ServerTagEditorStrings(
    val title: (String) -> String,
    val inputPlaceholder: String,
    val close: String,
    val removeTag: (String) -> String,
)

internal const val ServerTagEditorDialogTestTag = "server-tag-editor-dialog"

private fun serverTagEditorStrings(): ServerTagEditorStrings =
    when (AppLanguageSettings.lockedDisplayLanguage) {
        AppDisplayLanguage.SimplifiedChinese -> ServerTagEditorStrings(
            title = { "编辑标签 · $it" },
            inputPlaceholder = "新标签",
            close = "关闭",
            removeTag = { "删除标签 $it" },
        )
        else -> ServerTagEditorStrings(
            title = { "Edit tags · $it" },
            inputPlaceholder = "New tag",
            close = "Close",
            removeTag = { "Remove tag $it" },
        )
    }

@Composable
internal fun ServerTagEditorPanel(
    editor: ServerTagEditorUiState,
    systemTags: List<String>,
    onTagsChanged: (List<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    val strings = serverTagEditorStrings()
    var draft by remember(editor.serverId) { mutableStateOf("") }
    var duplicateIndex by remember(editor.serverId) { mutableStateOf<Int?>(null) }
    var duplicatePulseGeneration by remember(editor.serverId) { mutableStateOf(0) }
    var submittedDraft by remember(editor.serverId) { mutableStateOf<String?>(null) }
    val duplicatePulse = remember(editor.serverId) { Animatable(0f) }
    val focusRequester = remember(editor.serverId) { FocusRequester() }
    val inputTextStyle = MaterialTheme.typography.labelMedium
    val inputTextMeasurer = rememberTextMeasurer()
    val inputTextWidth = with(LocalDensity.current) {
        inputTextMeasurer.measure(
            text = draft.ifEmpty { strings.inputPlaceholder },
            style = inputTextStyle,
        ).size.width.toDp()
    }

    LaunchedEffect(editor.serverId) { focusRequester.requestFocus() }
    LaunchedEffect(duplicatePulseGeneration) {
        if (duplicatePulseGeneration > 0) {
            duplicatePulse.snapTo(1f)
            duplicatePulse.animateTo(
                targetValue = 0f,
                animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy),
            )
        }
    }

    LaunchedEffect(editor.saving, editor.message) {
        if (!editor.saving) {
            submittedDraft?.let { submittedTag ->
                if (editor.message != null) {
                    val failedDraft = submittedTag
                    if (draft.isEmpty()) draft = failedDraft
                }
                focusRequester.requestFocus()
            }
            submittedDraft = null
        }
    }

    fun submitDraft() {
        if (editor.saving) return
        when (val submission = resolveTagSubmission(draft, editor.tags)) {
            TagSubmission.Empty -> Unit
            is TagSubmission.Duplicate -> {
                duplicateIndex = submission.index
                duplicatePulseGeneration += 1
            }
            is TagSubmission.Added -> {
                submittedDraft = submission.tags.last()
                draft = ""
                duplicateIndex = null
                onTagsChanged(submission.tags)
                focusRequester.requestFocus()
            }
        }
    }

    YanamixDialog(
        title = strings.title(editor.serverName),
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag(ServerTagEditorDialogTestTag),
        confirmButton = {
            YanamixDialogActions(
                primaryText = strings.close,
                onPrimaryClick = onDismiss,
            )
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(spacingS),
        ) {
            editor.message?.let { message ->
                Text(message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            ReorderableTagFlowRow(
                modifier = Modifier.fillMaxWidth(),
                systemTags = systemTags,
                tags = editor.tags,
                enabled = !editor.saving,
                input = { modifier ->
                    Surface(
                        modifier = modifier.width(inputTextWidth + TagEditorHorizontalPadding * 2),
                        color = Color.Transparent,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        shape = RoundedCornerShape(999.dp),
                    ) {
                        BasicTextField(
                            value = draft,
                            onValueChange = { draft = it },
                            enabled = !editor.saving,
                            singleLine = true,
                            textStyle = inputTextStyle.copy(
                                color = MaterialTheme.colorScheme.onSurface,
                            ),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = { submitDraft() }),
                            decorationBox = { inner ->
                                Box(
                                    modifier = Modifier.padding(
                                        horizontal = TagEditorHorizontalPadding,
                                        vertical = TagEditorVerticalPadding,
                                    ),
                                ) {
                                    if (draft.isEmpty()) {
                                        Text(
                                            strings.inputPlaceholder,
                                            style = inputTextStyle,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    inner()
                                }
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .focusRequester(focusRequester),
                        )
                    }
                },
                duplicateIndex = duplicateIndex,
                duplicatePulse = duplicatePulse.value,
                removeContentDescription = strings.removeTag,
                onRemove = { index -> onTagsChanged(editor.tags.filterIndexed { itemIndex, _ -> itemIndex != index }) },
                onReorder = onTagsChanged,
            )
        }
    }
}

@Composable
private fun ServerTagEditorUserChip(
    tag: String,
    pulse: Float,
    enabled: Boolean,
    removeContentDescription: String,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = Color.Transparent,
        border = BorderStroke(
            width = (1f + pulse * 2f).dp,
            color = if (pulse > 0f) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.outlineVariant,
        ),
        shape = RoundedCornerShape(999.dp),
        modifier = modifier,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = tag,
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier
                    .weight(1f, fill = false)
                    .padding(
                        start = TagEditorHorizontalPadding,
                        top = TagEditorVerticalPadding,
                        bottom = TagEditorVerticalPadding,
                    ),
            )
            CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp) {
                YanamixIconButton(
                    onClick = onRemove,
                    enabled = enabled,
                    contentDescription = removeContentDescription,
                    modifier = Modifier.size(TagEditorRemoveButtonSize),
                ) {
                    Icon(
                        Icons.Filled.Close,
                        contentDescription = null,
                        modifier = Modifier.size(TagEditorRemoveIconSize),
                    )
                }
            }
        }
    }
}

@Composable
private fun ReorderableTagFlowRow(
    modifier: Modifier = Modifier,
    systemTags: List<String>,
    tags: List<String>,
    enabled: Boolean,
    input: @Composable (Modifier) -> Unit,
    duplicateIndex: Int?,
    duplicatePulse: Float,
    removeContentDescription: (String) -> String,
    onRemove: (Int) -> Unit,
    onReorder: (List<String>) -> Unit,
) {
    var working by remember { mutableStateOf<List<String>>(emptyList()) }
    val bounds = remember { mutableStateMapOf<String, Rect>() }
    var draggingTag by remember { mutableStateOf<String?>(null) }
    var dragVisualCenter by remember { mutableStateOf<Offset?>(null) }
    var dragGestureActive by remember { mutableStateOf(false) }
    var releaseTargetCenter by remember { mutableStateOf<Offset?>(null) }
    var pendingReorder by remember { mutableStateOf<List<String>?>(null) }
    var draggedItemSize by remember { mutableStateOf(IntSize.Zero) }
    val latestWorking by rememberUpdatedState(working)
    val latestOnReorder by rememberUpdatedState(onReorder)
    val draggingScale by animateFloatAsState(
        targetValue = if (dragGestureActive) TagEditorDraggingScale else 1f,
        animationSpec = ServerCardDraggingScaleAnimation,
        label = "server-tag-dragging-scale",
    )

    LaunchedEffect(tags) {
        if (draggingTag == null && working != tags) {
            working = tags.toList()
        }
    }

    val density = LocalDensity.current
    val draggedWidth = with(density) { draggedItemSize.width.toDp() }
    val draggedHeight = with(density) { draggedItemSize.height.toDp() }

    Box(
        modifier = modifier.pointerInput(enabled) {
            if (!enabled) return@pointerInput
            var activeTag: String? = null
            var activeStartOrder: List<String>? = null
            var activeSlotBounds: List<Rect>? = null
            detectDragGesturesAfterLongPress(
                onDragStart = { startPosition ->
                    val tag = latestWorking.firstOrNull { candidate ->
                        bounds[candidate]?.contains(startPosition) == true
                    }
                    val tagBounds = tag?.let(bounds::get)
                    if (tag != null && tagBounds != null) {
                        val slotBounds = latestWorking.mapNotNull(bounds::get)
                        if (slotBounds.size == latestWorking.size) {
                            activeTag = tag
                            activeStartOrder = latestWorking
                            activeSlotBounds = slotBounds
                            draggingTag = tag
                            dragGestureActive = true
                            releaseTargetCenter = null
                            pendingReorder = null
                            dragVisualCenter = tagBounds.center
                            draggedItemSize = IntSize(
                                tagBounds.width.roundToInt(),
                                tagBounds.height.roundToInt(),
                            )
                        }
                    }
                },
                onDrag = { change, dragAmount ->
                    val tag = activeTag
                    if (tag != null) {
                        change.consume()
                        val center = (dragVisualCenter ?: bounds[tag]?.center ?: Offset.Zero) + dragAmount
                        dragVisualCenter = center
                        val current = latestWorking
                        activeSlotBounds?.let { slots ->
                            working = moveTagToFrozenSlot(current, tag, slots, center)
                        }
                    }
                },
                onDragCancel = {
                    activeStartOrder?.let { working = it }
                    activeTag = null
                    activeStartOrder = null
                    activeSlotBounds = null
                    draggingTag = null
                    dragGestureActive = false
                    releaseTargetCenter = null
                    pendingReorder = null
                    dragVisualCenter = null
                    draggedItemSize = IntSize.Zero
                },
                onDragEnd = {
                    val original = activeStartOrder
                    val reordered = latestWorking
                    val tag = activeTag
                    val targetIndex = tag?.let(reordered::indexOf) ?: -1
                    val slots = activeSlotBounds
                    val targetCenter = if (slots != null && targetIndex in slots.indices) {
                        slots[targetIndex].center
                    } else {
                        null
                    }
                    activeTag = null
                    activeStartOrder = null
                    activeSlotBounds = null
                    dragGestureActive = false
                    releaseTargetCenter = targetCenter
                    pendingReorder = reordered.takeIf { original != null && original != reordered }
                },
            )
        },
    ) {
        val flowItems = serverTagEditorFlowItems(systemTags, working)
        val placementStates = remember { mutableMapOf<String, TagEditorPlacementState>() }
        Layout(
            modifier = Modifier.fillMaxSize(),
            content = {
            flowItems.forEachIndexed { itemIndex, item ->
                val itemKey = tagEditorFlowItemKey(itemIndex, item)
                val placementState = placementStates.getOrPut(itemKey) { TagEditorPlacementState() }
                TagEditorPlacementEffect(placementState)
                when (item) {
                    is ServerTagEditorFlowItem.System -> key("system:$itemIndex:${item.label}") {
                        ServerStatusChip(
                            label = item.label,
                            prominent = true,
                            editorLayout = true,
                        )
                    }
                    is ServerTagEditorFlowItem.User -> key("user:${item.label}") {
                        val tag = item.label
                        val index = working.indexOf(tag)
                        val isDragging = draggingTag == tag
                        val pulse = if (duplicateIndex == index) duplicatePulse else 0f
                        if (isDragging) {
                            Spacer(Modifier.size(draggedWidth, draggedHeight))
                        } else {
                            ServerTagEditorUserChip(
                                tag = tag,
                                pulse = pulse,
                                enabled = enabled,
                                removeContentDescription = removeContentDescription(tag),
                                onRemove = { onRemove(index) },
                            )
                        }
                    }
                    ServerTagEditorFlowItem.Input -> key("tag-input") {
                        input(Modifier)
                    }
                }
            }
            },
        ) { measurables, constraints ->
            val placeables = measurables.map { measurable -> measurable.measure(constraints.copy(minWidth = 0, minHeight = 0)) }
            val spacingPx = TagEditorItemSpacing.roundToPx()
            val targets = ArrayList<IntOffset>(placeables.size)
            var x = 0
            var y = 0
            var rowHeight = 0
            placeables.forEach { placeable ->
                if (x > 0 && x + placeable.width > constraints.maxWidth) {
                    x = 0
                    y += rowHeight + spacingPx
                    rowHeight = 0
                }
                targets += IntOffset(x, y)
                x += placeable.width + spacingPx
                rowHeight = maxOf(rowHeight, placeable.height)
            }

            val contentHeight = y + rowHeight
            val layoutHeight = if (constraints.hasBoundedHeight) {
                constraints.maxHeight
            } else {
                contentHeight.coerceIn(constraints.minHeight, constraints.maxHeight)
            }
            layout(constraints.maxWidth, layoutHeight) {
                placeables.forEachIndexed { index, placeable ->
                    val item = flowItems[index]
                    val itemKey = tagEditorFlowItemKey(index, item)
                    val state = placementStates.getValue(itemKey)
                    val target = targets[index]
                    state.updateTarget(target)
                    if (item is ServerTagEditorFlowItem.User) {
                        bounds[item.label] = Rect(
                            left = target.x.toFloat(),
                            top = target.y.toFloat(),
                            right = (target.x + placeable.width).toFloat(),
                            bottom = (target.y + placeable.height).toFloat(),
                        )
                    }
                    val visual = state.visualPosition(target)
                    placeable.placeWithLayer(visual.x, visual.y)
                }
            }
        }

        val rawCenter = dragVisualCenter
        val tag = draggingTag
        val animatedCenter by animateOffsetAsState(
            targetValue = if (dragGestureActive) {
                rawCenter ?: Offset.Zero
            } else {
                releaseTargetCenter ?: rawCenter ?: Offset.Zero
            },
            animationSpec = if (dragGestureActive) snap() else ServerCardDraggingReturnAnimation,
            finishedListener = {
                if (!dragGestureActive && releaseTargetCenter != null) {
                    pendingReorder?.let(latestOnReorder)
                    pendingReorder = null
                    releaseTargetCenter = null
                    draggingTag = null
                    dragVisualCenter = null
                    draggedItemSize = IntSize.Zero
                }
            },
            label = "server-tag-drag-release-center",
        )
        if (tag != null && rawCenter != null && draggedItemSize != IntSize.Zero) {
            ServerTagEditorUserChip(
                tag = tag,
                pulse = 0f,
                enabled = false,
                removeContentDescription = removeContentDescription(tag),
                onRemove = {},
                modifier = Modifier
                    .offset {
                        IntOffset(
                            (animatedCenter.x - draggedItemSize.width / 2f).roundToInt(),
                            (animatedCenter.y - draggedItemSize.height / 2f).roundToInt(),
                        )
                    }
                    .zIndex(10f)
                    .graphicsLayer {
                        scaleX = draggingScale
                        scaleY = draggingScale
                    },
            )
        }
    }
}

private class TagEditorPlacementState {
    val animatedPosition = Animatable(IntOffset.Zero, IntOffset.VectorConverter)
    var targetPosition by mutableStateOf(IntOffset.Zero)
    var initialized by mutableStateOf(false)
    var animationInitialized = false

    fun updateTarget(target: IntOffset) {
        if (!initialized) {
            initialized = true
            targetPosition = target
        } else if (targetPosition != target) {
            targetPosition = target
        }
    }

    fun visualPosition(target: IntOffset): IntOffset =
        if (animationInitialized) animatedPosition.value else target
}

@Composable
private fun TagEditorPlacementEffect(state: TagEditorPlacementState) {
    val target = state.targetPosition
    val initialized = state.initialized
    LaunchedEffect(initialized, target) {
        if (!initialized) return@LaunchedEffect
        if (!state.animationInitialized) {
            state.animatedPosition.snapTo(target)
            state.animationInitialized = true
        } else {
            state.animatedPosition.animateTo(
                targetValue = target,
                animationSpec = tween(TagEditorPlacementAnimationDurationMillis),
            )
        }
    }
}

private fun tagEditorFlowItemKey(index: Int, item: ServerTagEditorFlowItem): String = when (item) {
    is ServerTagEditorFlowItem.System -> "system:$index:${item.label}"
    is ServerTagEditorFlowItem.User -> "user:${item.label}"
    ServerTagEditorFlowItem.Input -> "tag-input"
}

/**
 * 服务器管理页「媒体库管理」弹窗（ADR-0034）：使用应用标准居中对话框列出该服务器全部媒体库分类，
 * 复选框控制显隐、长按拖动 / 上下移动按钮调整顺序。分类拉取三态（加载/错误/就绪）由子状态 [manager] 表达；
 * 拉取失败（如未登录、网络异常）直接展示真实错误，不伪造成功。
 *
 * 标准对话框没有底部 sheet 的下拉关闭手势，不会与列表内的长按拖拽排序争抢手势；拖拽与
 * 自动滚动继续由 [LibraryCategoryManager] 自身处理。
 */
@Composable
private fun ServerCategoryManagerSheet(
    manager: ServerCategoryManagerUiState,
    onVisibleChange: (LibraryId, Boolean) -> Unit,
    onReorder: (List<LibraryId>) -> Unit,
    onDismiss: () -> Unit,
) {
    val strings = serverCategoryManagerStrings()
    YanamixDialog(
        title = strings.title,
        onDismissRequest = onDismiss,
        confirmButton = {
            YanamixDialogActions(
                primaryText = strings.close,
                onPrimaryClick = onDismiss,
            )
        },
    ) {
        when (val phase = manager.phase) {
            is ServerCategoryManagerPhase.Loading -> Text(
                text = strings.loading,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = spacingM),
            )
            is ServerCategoryManagerPhase.Error -> Text(
                text = phase.message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(vertical = spacingM),
            )
            is ServerCategoryManagerPhase.Ready -> {
                if (phase.categories.isEmpty()) {
                    Text(
                        text = strings.empty,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = spacingM),
                    )
                } else {
                    LibraryCategoryManager(
                        items = phase.categories.map {
                            LibraryCategoryManagerItem(library = it.library, visible = it.visible)
                        },
                        onVisibilityChanged = onVisibleChange,
                        onOrderChanged = onReorder,
                        modifier = Modifier.fillMaxWidth(),
                        contentPadding = PaddingValues(
                            top = spacingS,
                            bottom = spacingS,
                        ),
                    )
                }
            }
        }
    }
}

private data class ServerCategoryManagerStrings(
    val title: String,
    val loading: String,
    val empty: String,
    val close: String,
)

private fun serverCategoryManagerStrings(): ServerCategoryManagerStrings =
    when (AppLanguageSettings.lockedDisplayLanguage) {
        AppDisplayLanguage.SimplifiedChinese -> ServerCategoryManagerStrings(
            title = "媒体库管理",
            loading = "正在加载分类…",
            empty = "暂无可管理的分类",
            close = "关闭",
        )
        else -> ServerCategoryManagerStrings(
            title = "Manage libraries",
            loading = "Loading categories…",
            empty = "No categories to manage",
            close = "Close",
        )
    }

/**
 * 「聚合服务器管理」弹窗（ADR-0042）：列出全部已登录服务器，每行一个开关，控制该服务器是否参与
 * 聚合模式（搜索 / 收藏 / 聚合历史 / 详情判同）。开关状态绑定 [ServerProfile.participatesInAggregation]，
 * 切换即时通过 [onParticipatesChange] 回调持久化（乐观更新 + 失败回滚由状态层承担）。
 *
 * 与「媒体库管理」弹窗一致，使用 [YanamixDialog] 与底部 [YanamixDialogActions]；服务器行复用
 * [YanamixSwitchRow] 并显式使用对话框容器色，避免浅色纯白块或深色纯黑块。
 */
@Composable
internal fun AggregationServerManagerSheet(
    servers: List<ServerProfile>,
    onParticipatesChange: (ServerId, Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val strings = aggregationServerManagerStrings()
    YanamixDialog(
        title = strings.title,
        onDismissRequest = onDismiss,
        confirmButton = {
            YanamixDialogActions(
                primaryText = strings.close,
                onPrimaryClick = onDismiss,
            )
        },
    ) {
        if (servers.isEmpty()) {
            Text(
                text = strings.empty,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = spacingM),
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxWidth(),
            ) {
                items(servers, key = { it.id.value }) { server ->
                    YanamixSwitchRow(
                        title = server.name.ifBlank { server.baseUrl },
                        checked = server.participatesInAggregation,
                        onCheckedChange = { checked -> onParticipatesChange(server.id, checked) },
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        contentPadding = PaddingValues(horizontal = spacingL),
                    )
                }
            }
        }
    }
}

private data class AggregationServerManagerStrings(
    val title: String,
    val empty: String,
    val close: String,
)

private fun aggregationServerManagerStrings(): AggregationServerManagerStrings =
    when (AppLanguageSettings.lockedDisplayLanguage) {
        AppDisplayLanguage.SimplifiedChinese -> AggregationServerManagerStrings(
            title = "聚合服务器管理",
            empty = "暂无可管理的服务器",
            close = "关闭",
        )
        else -> AggregationServerManagerStrings(
            title = "Aggregation servers",
            empty = "No servers to manage",
            close = "Close",
        )
    }

private fun List<ServerProfile>.moved(fromIndex: Int, toIndex: Int): List<ServerProfile> =
    toMutableList().apply {
        val item = removeAt(fromIndex)
        add(toIndex, item)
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

internal fun serverIconPresentationContentTestTag(
    displayMode: ServerDisplayMode,
    iconPresentation: ServerIconPresentation,
): String = "server-icon-presentation-${displayMode.name}-${iconPresentation.name}"

private fun serverManagementIconStrings(): ServerManagementIconStrings =
    when (AppLanguageSettings.lockedDisplayLanguage) {
        AppDisplayLanguage.SimplifiedChinese -> ServerManagementIconStrings(
            iconManagement = "图标管理",
            customIcon = "自定义图标",
            editTags = "编辑标签",
            switchToLeadingIconPresentation = "切换为左侧图标",
            switchToBackgroundIconPresentation = "切换为背景图标",
            manageLibraries = "媒体库管理",
            aggregationManagement = "聚合服务器管理",
        )
        else -> ServerManagementIconStrings(
            iconManagement = "Icon management",
            customIcon = "Custom icon",
            editTags = "Edit tags",
            switchToLeadingIconPresentation = "Switch to leading icon",
            switchToBackgroundIconPresentation = "Switch to background icon",
            manageLibraries = "Manage libraries",
            aggregationManagement = "Aggregation servers",
        )
    }

private data class ServerManagementIconStrings(
    val iconManagement: String,
    val customIcon: String,
    val editTags: String,
    val switchToLeadingIconPresentation: String,
    val switchToBackgroundIconPresentation: String,
    val manageLibraries: String,
    val aggregationManagement: String,
)

private data class ServerSidebarPinStrings(
    val pinToSidebar: String,
)

private fun serverSidebarPinStrings(): ServerSidebarPinStrings =
    when (AppLanguageSettings.lockedDisplayLanguage) {
        AppDisplayLanguage.SimplifiedChinese -> ServerSidebarPinStrings(pinToSidebar = "钉在侧边栏")
        else -> ServerSidebarPinStrings(pinToSidebar = "Pin to sidebar")
    }

@Composable
fun ServerLoginDialog(
    title: String,
    initialServerUrl: String,
    initialServerName: String,
    initialAlternateLines: List<ServerConnectionLine> = emptyList(),
    operation: ServerManagementOperation,
    message: ServerManagementDialogMessage?,
    confirmText: String,
    onDismiss: () -> Unit,
    onDialogMessageCleared: () -> Unit,
    onTestConnection: (String) -> Unit,
    onLogin: (String, String, List<ServerConnectionLine>, String, String) -> Unit,
) {
    val initialEndpoint = remember(initialServerUrl) {
        ServerEndpointDraft.fromUrl(initialServerUrl)
    }
    var serverName by remember(initialServerName) { mutableStateOf(initialServerName) }
    var serverAddress by remember(initialEndpoint.address) { mutableStateOf(initialEndpoint.address) }
    var serverPort by remember(initialEndpoint.address, initialEndpoint.port) {
        mutableStateOf(initialEndpoint.port.ifBlank { defaultPortForAddress(initialEndpoint.address).orEmpty() })
    }
    var serverPath by remember(initialEndpoint.path) { mutableStateOf(initialEndpoint.path) }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var serverAddressTouched by remember { mutableStateOf(false) }
    var serverPortTouched by remember { mutableStateOf(false) }
    var usernameTouched by remember { mutableStateOf(false) }
    var passwordTouched by remember { mutableStateOf(false) }
    var submitAttempted by remember { mutableStateOf(false) }
    val initialAlternateLineDrafts = remember(initialAlternateLines) {
        initialAlternateLines.mapIndexed { index, line ->
            ServerEndpointDraft.fromConnectionLine(index, line)
        }
    }
    var nextAlternateLineId by remember(initialAlternateLineDrafts) { mutableStateOf(initialAlternateLineDrafts.size) }
    val alternateLines = remember(initialAlternateLineDrafts) {
        mutableStateListOf<ServerEndpointDraft>().apply {
            addAll(initialAlternateLineDrafts)
        }
    }
    val busy = operation != ServerManagementOperation.Idle
    val primaryServerUrl = buildServerUrl(
        address = serverAddress,
        port = serverPort,
        path = serverPath,
    )
    val hasMissingRequiredFields =
        serverAddress.isBlank() ||
            serverPort.isBlank() ||
            username.isBlank() ||
            password.isBlank() ||
            alternateLines.any { it.hasMissingRequiredFields() }

    YanamixDialog(
        title = title,
        onDismissRequest = onDismiss,
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                YanamixTextButton(
                    text = "添加备选线路",
                    onClick = {
                        alternateLines += ServerEndpointDraft(id = nextAlternateLineId)
                        nextAlternateLineId += 1
                    },
                    enabled = !busy,
                )
                YanamixTextButton(
                    text = "取消",
                    onClick = onDismiss,
                    enabled = !busy,
                )
            }
        },
        confirmButton = {
            YanamixButton(
                text = confirmText,
                onClick = {
                    submitAttempted = true
                    if (hasMissingRequiredFields) {
                        onDialogMessageCleared()
                        return@YanamixButton
                    }
                    onLogin(
                        serverName,
                        primaryServerUrl,
                        alternateLines.map { line ->
                            ServerConnectionLine(
                                name = line.name,
                                baseUrl = buildServerUrl(
                                    address = line.address,
                                    port = line.port,
                                    path = line.path,
                                ),
                            )
                        },
                        username,
                        password,
                    )
                },
                enabled = !busy,
            )
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val statusMessage = when {
                operation == ServerManagementOperation.TestingConnection -> "正在测试连接…"
                operation == ServerManagementOperation.LoggingIn -> "正在登录…"
                message != null -> message.text
                else -> null
            }
            statusMessage?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.labelMedium,
                    color = when {
                        operation == ServerManagementOperation.LoggingIn ||
                            operation == ServerManagementOperation.TestingConnection -> MaterialTheme.colorScheme.onSurfaceVariant
                        message?.type == ServerManagementDialogMessageType.Success -> ColorSuccess
                        else -> MaterialTheme.colorScheme.error
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            ServerEndpointFields(
                nameLabel = "服务器名称",
                name = serverName,
                onNameChange = { serverName = it },
                namePlaceholder = "选填，自动获取",
                address = serverAddress,
                onAddressChange = { value ->
                    serverAddress = value
                    serverPort = defaultPortForAddressChange(serverPort, value)
                },
                addressTouched = serverAddressTouched,
                onAddressBlur = { serverAddressTouched = true },
                port = serverPort,
                onPortChange = { serverPort = it },
                portTouched = serverPortTouched,
                onPortBlur = { serverPortTouched = true },
                path = serverPath,
                onPathChange = { serverPath = it },
                submitAttempted = submitAttempted,
                showTestButton = true,
                testButtonEnabled = !busy &&
                    serverAddress.isNotBlank() &&
                    serverPort.isNotBlank(),
                onTestConnection = {
                    onDialogMessageCleared()
                    onTestConnection(primaryServerUrl)
                },
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                RequiredServerTextField(
                    value = username,
                    onValueChange = { username = it },
                    label = "用户名",
                    touched = usernameTouched,
                    onBlur = { usernameTouched = true },
                    submitAttempted = submitAttempted,
                    modifier = Modifier.weight(1f),
                )
                RequiredServerTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = "密码",
                    touched = passwordTouched,
                    onBlur = { passwordTouched = true },
                    submitAttempted = submitAttempted,
                    modifier = Modifier.weight(1f),
                    visualTransformation = PasswordVisualTransformation(),
                )
            }

            alternateLines.forEachIndexed { index, line ->
                key(line.id) {
                    AlternateLineDivider(
                        onDelete = { alternateLines.removeAt(index) },
                    )
                    val alternateUrl = buildServerUrl(
                        address = line.address,
                        port = line.port,
                        path = line.path,
                    )
                    ServerEndpointFields(
                        nameLabel = "线路名称",
                        name = line.name,
                        onNameChange = { value ->
                            alternateLines[index] = alternateLines[index].copy(name = value)
                        },
                        nameRequired = true,
                        nameTouched = line.nameTouched,
                        onNameBlur = {
                            alternateLines[index] = alternateLines[index].copy(nameTouched = true)
                        },
                        address = line.address,
                        onAddressChange = { value ->
                            alternateLines[index] = alternateLines[index].copy(
                                address = value,
                                port = defaultPortForAddressChange(line.port, value),
                            )
                        },
                        addressTouched = line.addressTouched,
                        onAddressBlur = {
                            alternateLines[index] = alternateLines[index].copy(addressTouched = true)
                        },
                        port = line.port,
                        onPortChange = { value ->
                            alternateLines[index] = alternateLines[index].copy(port = value)
                        },
                        portTouched = line.portTouched,
                        onPortBlur = {
                            alternateLines[index] = alternateLines[index].copy(portTouched = true)
                        },
                        path = line.path,
                        onPathChange = { value ->
                            alternateLines[index] = alternateLines[index].copy(path = value)
                        },
                        submitAttempted = submitAttempted,
                        showTestButton = true,
                        testButtonEnabled = !busy &&
                            line.address.isNotBlank() &&
                            line.port.isNotBlank(),
                        onTestConnection = {
                            onDialogMessageCleared()
                            onTestConnection(alternateUrl)
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun ServerEndpointFields(
    nameLabel: String,
    name: String,
    onNameChange: (String) -> Unit,
    address: String,
    onAddressChange: (String) -> Unit,
    addressTouched: Boolean,
    onAddressBlur: () -> Unit,
    port: String,
    onPortChange: (String) -> Unit,
    portTouched: Boolean,
    onPortBlur: () -> Unit,
    path: String,
    onPathChange: (String) -> Unit,
    submitAttempted: Boolean,
    modifier: Modifier = Modifier,
    namePlaceholder: String? = null,
    nameRequired: Boolean = false,
    nameTouched: Boolean = false,
    onNameBlur: () -> Unit = {},
    showTestButton: Boolean = false,
    testButtonEnabled: Boolean = false,
    onTestConnection: () -> Unit = {},
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (nameRequired) {
            RequiredServerTextField(
                value = name,
                onValueChange = onNameChange,
                label = nameLabel,
                touched = nameTouched,
                onBlur = onNameBlur,
                submitAttempted = submitAttempted,
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            YanamixTextField(
                value = name,
                onValueChange = onNameChange,
                label = nameLabel,
                placeholder = namePlaceholder,
                modifier = Modifier.fillMaxWidth().lockGrownHeight(),
            )
        }
        val defaultPort = defaultPortForAddress(address)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            RequiredServerTextField(
                value = address,
                onValueChange = onAddressChange,
                label = "服务器地址",
                touched = addressTouched,
                onBlur = onAddressBlur,
                submitAttempted = submitAttempted,
                // 默认端口提示复用地址框恒定保留的 supporting text 槽位（见 RequiredServerTextField 注释），
                // 因此识别到 http / https 时提示只是在既有间隙里出现 / 消失，不会新增一行把弹窗撑高。
                supportingHint = defaultPort?.let { "默认 $it，可覆盖" },
                modifier = Modifier.weight(1f),
            )
            RequiredServerTextField(
                value = port,
                onValueChange = onPortChange,
                label = "端口",
                touched = portTouched,
                onBlur = onPortBlur,
                placeholder = defaultPort,
                submitAttempted = submitAttempted,
                modifier = Modifier.width(104.dp),
            )
        }
        YanamixTextField(
            value = path,
            onValueChange = onPathChange,
            label = "路径",
            placeholder = "选填，无则留空",
            modifier = Modifier.fillMaxWidth().lockGrownHeight(),
        )
        if (showTestButton) {
            YanamixButton(
                text = "测试连通性",
                onClick = onTestConnection,
                enabled = testButtonEnabled,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun RequiredServerTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    touched: Boolean,
    onBlur: () -> Unit,
    submitAttempted: Boolean,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    supportingHint: String? = null,
    visualTransformation: VisualTransformation = VisualTransformation.None,
) {
    var hasFocused by remember { mutableStateOf(false) }
    val showError = value.isBlank() && (touched || submitAttempted)

    YanamixTextField(
        value = value,
        onValueChange = onValueChange,
        label = label,
        modifier = modifier
            .onFocusChanged { focusState ->
                if (hasFocused && !focusState.isFocused) {
                    onBlur()
                }
                if (focusState.isFocused) {
                    hasFocused = true
                }
            }
            .lockGrownHeight(),
        placeholder = placeholder,
        // 必填错误文本出现 / 消失会改变 OutlinedTextField 高度，导致聚焦切换时弹窗抖动、报错时弹窗被撑高。
        // 这里无论是否报错都恒定保留一行 supporting text 高度（报错显示“必填”，其次显示调用方传入的
        // supportingHint，两者都没有时用占位空行顶住），使弹窗高度不随报错切换、失焦或提示出现 / 消失变化；
        // 尺寸变化只来自显式增删备选线路。
        supportingText = when {
            showError -> "必填"
            !supportingHint.isNullOrBlank() -> supportingHint
            else -> " "
        },
        isError = showError,
        visualTransformation = visualTransformation,
    )
}

// 锁定输入框高度只增不减。根因：OutlinedTextField 在“空输入框聚焦 / 失焦时标签的上浮 / 下沉动画”
// 期间，以及必填提示文本出现 / 消失时，测量高度会有细微变化；在弹窗里两个输入框切换聚焦时，这会让
// 聚焦框以下的元素在标签动画时长内出现一次高度方向的微小弹跳（用户反馈的现象）。
// 这里记录字段出现过的最大高度，并用 heightIn(min) 把高度钉在该最大值上：字段只会增大、不会在聚焦 /
// 失焦 / 报错切换时回缩，因此动画期间布局不再变化。字体放大等导致内容更高的合法情况仍可继续增大、
// 不会裁剪内容。仅用于添加 / 编辑服务器弹窗内的输入框，不改变其它页面的默认行为。
@Composable
private fun Modifier.lockGrownHeight(): Modifier {
    var maxHeightPx by remember { mutableStateOf(0) }
    val density = LocalDensity.current
    return this
        .onSizeChanged { size ->
            if (size.height > maxHeightPx) {
                maxHeightPx = size.height
            }
        }
        .then(
            if (maxHeightPx > 0) {
                Modifier.heightIn(min = with(density) { maxHeightPx.toDp() })
            } else {
                Modifier
            },
        )
}

@Composable
private fun AlternateLineDivider(
    onDelete: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        HorizontalDivider(modifier = Modifier.weight(1f))
        YanamixTextButton(
            text = "删除备选线路",
            onClick = onDelete,
        )
    }
}

private data class ServerEndpointDraft(
    val id: Int,
    val name: String = "",
    val address: String = "",
    val port: String = "",
    val path: String = "",
    val nameTouched: Boolean = false,
    val addressTouched: Boolean = false,
    val portTouched: Boolean = false,
) {
    fun hasMissingRequiredFields(): Boolean =
        name.isBlank() || address.isBlank() || port.isBlank()

    companion object {
        fun fromUrl(url: String): ServerEndpointDraft {
            val trimmed = url.trim()
            if (trimmed.isBlank()) {
                return ServerEndpointDraft(id = 0)
            }
            val baseAndPath = splitBaseAndPath(trimmed)
            val portSeparator = findPortSeparator(baseAndPath.base)
            return if (portSeparator >= 0) {
                val address = baseAndPath.base.take(portSeparator)
                val port = baseAndPath.base.drop(portSeparator + 1)
                ServerEndpointDraft(
                    id = 0,
                    address = address,
                    port = port,
                    path = baseAndPath.path,
                )
            } else {
                val defaultPort = defaultPortForAddress(baseAndPath.base).orEmpty()
                ServerEndpointDraft(
                    id = 0,
                    address = baseAndPath.base,
                    port = defaultPort,
                    path = baseAndPath.path,
                )
            }
        }

        fun fromConnectionLine(id: Int, line: ServerConnectionLine): ServerEndpointDraft =
            fromUrl(line.baseUrl).copy(id = id, name = line.name)
    }
}

private data class BaseAndPath(
    val base: String,
    val path: String,
)

// 按地址里的协议给出默认端口。地址是逐字符输入的，所以除了写完的 "https://host" 之外，
// 还要认「正在敲的 scheme 中间态」：从 "http" 敲到 "http://" 的每一步（"http:"、"http:/"…）
// 都应稳定给出同一个默认端口，否则提示与端口会在中间态闪一下再回来。
// 只从第 4 个字符（凑齐 "http"）起才判定，避免刚敲下 "h" 就把 "home.lan" 这类主机名误判成协议。
internal fun defaultPortForAddress(address: String): String? {
    val normalized = address.trim().lowercase()
    return when {
        normalized.startsWith("https://") -> "443"
        normalized.startsWith("http://") -> "80"
        // "http" / "http:" / "http:/" 归 80；"https" / "https:" / "https:/" 归 443。
        // http 分支在前，保证只敲到 "http" 时与改动前一致给 80；继续敲出 "s" 会自动切到 443。
        normalized.isSchemePrefixOf("http://") -> "80"
        normalized.isSchemePrefixOf("https://") -> "443"
        else -> null
    }
}

private fun String.isSchemePrefixOf(scheme: String): Boolean =
    length >= "http".length && scheme.startsWith(this)

internal fun defaultPortForAddressChange(
    currentPort: String,
    address: String,
): String {
    val defaultPort = defaultPortForAddress(address)
    return if (defaultPort != null && (currentPort.isBlank() || currentPort == "80" || currentPort == "443")) {
        defaultPort
    } else {
        currentPort
    }
}

private fun buildServerUrl(
    address: String,
    port: String,
    path: String,
): String {
    val trimmedAddress = address.trim().trimEnd('/')
    if (trimmedAddress.isBlank()) {
        return ""
    }
    val baseAndPath = splitBaseAndPath(trimmedAddress)
    val baseWithPort = applyPort(baseAndPath.base, port.trim())
    val explicitPath = path.trim().trim('/')
    val embeddedPath = baseAndPath.path.trim().trim('/')
    val resolvedPath = explicitPath.ifBlank { embeddedPath }
    return if (resolvedPath.isBlank()) {
        baseWithPort
    } else {
        "$baseWithPort/$resolvedPath"
    }
}

private fun splitBaseAndPath(url: String): BaseAndPath {
    val schemeEnd = url.indexOf("://")
    val pathSearchStart = if (schemeEnd >= 0) schemeEnd + 3 else 0
    val pathStart = url.indexOf('/', startIndex = pathSearchStart)
    return if (pathStart >= 0) {
        BaseAndPath(
            base = url.take(pathStart),
            path = url.drop(pathStart + 1),
        )
    } else {
        BaseAndPath(base = url, path = "")
    }
}

private fun applyPort(base: String, port: String): String {
    if (port.isBlank()) {
        return base
    }
    val portSeparator = findPortSeparator(base)
    return if (portSeparator >= 0) {
        "${base.take(portSeparator)}:$port"
    } else {
        "$base:$port"
    }
}

private fun findPortSeparator(base: String): Int {
    val schemeEnd = base.indexOf("://")
    val authorityStart = if (schemeEnd >= 0) schemeEnd + 3 else 0
    if (authorityStart >= base.length) {
        return -1
    }
    if (base[authorityStart] == '[') {
        val bracketEnd = base.indexOf(']', startIndex = authorityStart)
        val separator = bracketEnd + 1
        return if (bracketEnd >= 0 && separator < base.length && base[separator] == ':') {
            separator
        } else {
            -1
        }
    }
    val firstColon = base.indexOf(':', startIndex = authorityStart)
    val lastColon = base.lastIndexOf(':')
    return if (firstColon >= 0 && firstColon == lastColon) firstColon else -1
}
