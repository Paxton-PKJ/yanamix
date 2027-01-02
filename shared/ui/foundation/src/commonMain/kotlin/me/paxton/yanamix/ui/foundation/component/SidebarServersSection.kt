package me.paxton.yanamix.ui.foundation.component

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import me.paxton.yanamix.ui.foundation.accessibility.StatusLiveRegionRole
import me.paxton.yanamix.ui.foundation.accessibility.statusLiveRegion
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.ui.foundation.theme.spacingS
import sh.calvin.reorderable.DragGestureDetector
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.appStringResource

/**
 * 侧边栏显式钉选服务器区：列表成员与顺序由调用方控制，拖拽只在本地即时换位，结束时提交一次。
 * 长按未移动也会收到 onDragStopped，从而进入排序态；叉是服务器主 Surface 的兄弟节点，不属于拖拽区域。
 * 手势取消时先调用 [onDragCancelled]（调用方据此恢复拖拽起点顺序），库随后同步调用 onDragStopped，
 * 届时顺序未变，不会提交（reorderable 在结束与取消时都调用 onDragStopped，见 ReorderableDraft）。
 */
@Composable
internal fun SidebarServersSection(
    servers: List<YanamixNavigationServerItem>,
    loading: Boolean,
    error: String?,
    expanded: Boolean,
    sorting: Boolean,
    itemHeight: Dp,
    labelAlpha: Float,
    currentWidth: Dp,
    contentOverlap: Dp,
    onRetry: () -> Unit,
    onServerSelected: (String) -> Unit,
    onServerRemoved: (String) -> Unit,
    onServerMoved: (Int, Int) -> Unit,
    onServerMoveCommitted: () -> Unit,
    onDragStarted: () -> Unit,
    onDragCancelled: () -> Unit,
    onDragStopped: () -> Unit,
) {
    val workObserver = LocalNavigationWorkObserver.current.takeIf { servers.isNotEmpty() }
    // Unlike the commit range, this covers only synchronous calls in this invocation.
    // Lazy item subcomposition runs during measure and is observed separately below.
    val sectionStart = workObserver?.nowNanos()
    if (workObserver != null) ObserveNavigationComposition(workObserver, NavigationWorkStage.Sidebar)
    val strings = sidebarServerStrings()
    val haptic = LocalHapticFeedback.current
    val listStateStart = workObserver?.nowNanos()
    val lazyListState = rememberLazyListState()
    val reorderableState = rememberReorderableLazyListState(lazyListState) { from, to ->
        onServerMoved(from.index, to.index)
    }
    val latestOnDragCancelled by rememberUpdatedState(onDragCancelled)
    val dragGestureDetector = remember {
        cancelAwareDragGestureDetector(DragGestureDetector.LongPress) { onCancel ->
            latestOnDragCancelled()
            onCancel()
        }
    }
    if (listStateStart != null) workObserver.span(NavigationWorkStage.SidebarListState, "setup", listStateStart, workObserver.nowNanos())
    val sortingRotation = if (sorting) {
        val transition = rememberInfiniteTransition(label = "sidebar-server-sorting-jitter")
        transition.animateFloat(
            initialValue = -1.5f,
            targetValue = 1.5f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 180),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "sidebar-server-sorting-rotation",
        ).value
    } else {
        0f
    }

    Column(modifier = Modifier.fillMaxSize().observeNavigationWork(workObserver, NavigationWorkStage.Sidebar)) {
        if (error != null) {
            SidebarServersError(
                message = error,
                expanded = expanded,
                retryLabel = strings.retry,
                onRetry = onRetry,
            )
        }
        if (loading && servers.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .statusLiveRegion(StatusLiveRegionRole.Progress),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator(modifier = Modifier.size(24.dp))
            }
        } else {
            AnimatedVisibility(
                visible = servers.isNotEmpty(),
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            ) {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    state = lazyListState,
                ) {
                    itemsIndexed(servers, key = { _, server -> server.id }) { index, server ->
                        val reorderItemStart = workObserver?.nowNanos()
                        ReorderableItem(reorderableState, key = server.id) { isDragging ->
                            val actionsStart = workObserver?.nowNanos()
                            val accessibilityActions = buildList {
                                if (index > 0) {
                                    add(
                                        CustomAccessibilityAction(strings.moveUp) {
                                            onServerMoved(index, index - 1)
                                            onServerMoveCommitted()
                                            true
                                        },
                                    )
                                }
                                if (index < servers.lastIndex) {
                                    add(
                                        CustomAccessibilityAction(strings.moveDown) {
                                            onServerMoved(index, index + 1)
                                            onServerMoveCommitted()
                                            true
                                        },
                                    )
                                }
                                add(
                                    CustomAccessibilityAction(strings.removeFromSidebar) {
                                        onServerRemoved(server.id)
                                        true
                                    },
                                )
                            }
                            if (actionsStart != null) workObserver.span(NavigationWorkStage.SidebarActions, "build", actionsStart, workObserver.nowNanos())
                            val contentStart = workObserver?.nowNanos()
                            SideNavigationServerItem(
                                server = server,
                                expanded = expanded,
                                sorting = sorting,
                                sortingRotation = sortingRotation,
                                isDragging = isDragging,
                                itemHeight = itemHeight,
                                labelAlpha = labelAlpha,
                                currentWidth = currentWidth,
                                contentOverlap = contentOverlap,
                                strings = strings,
                                onClick = { onServerSelected(server.id) },
                                onRemove = { onServerRemoved(server.id) },
                                // 与 longPressDraggableHandle 手势等价（库内即 draggableHandle + LongPress 检测器），
                                // 换用可传检测器的重载以区分取消。
                                dragModifier = Modifier.draggableHandle(
                                    onDragStarted = {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        onDragStarted()
                                    },
                                    onDragStopped = onDragStopped,
                                    dragGestureDetector = dragGestureDetector,
                                ),
                                accessibilityActions = accessibilityActions,
                            )
                            if (contentStart != null) workObserver.span(NavigationWorkStage.SidebarServerContent, "compose-call", contentStart, workObserver.nowNanos())
                        }
                        if (reorderItemStart != null) workObserver.span(NavigationWorkStage.SidebarReorderItem, "compose-call", reorderItemStart, workObserver.nowNanos())
                    }
                }
            }
        }
    }
    if (sectionStart != null) workObserver.span(NavigationWorkStage.Sidebar, "compose-call", sectionStart, workObserver.nowNanos())
}

@Composable
private fun SidebarServersError(
    message: String,
    expanded: Boolean,
    retryLabel: String,
    onRetry: () -> Unit,
) {
    val snackbarManager = LocalAppSnackbarManager.current
    LaunchedEffect(snackbarManager, message) {
        snackbarManager?.show(
            AppSnackbarMessage(
                text = message,
                severity = AppSnackbarSeverity.Error,
                actionLabel = retryLabel,
                dedupeKey = "sidebar-servers-error",
                onAction = onRetry,
            ),
        )
    }

    if (expanded) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = spacingM, vertical = spacingS),
            contentAlignment = Alignment.CenterStart,
        ) {
            TextButton(onClick = onRetry) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(spacingS),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Refresh,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                    )
                    Text(text = retryLabel)
                }
            }
        }
    } else {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .statusLiveRegion(StatusLiveRegionRole.Status),
            contentAlignment = Alignment.Center,
        ) {
            YanamixIconButton(
                onClick = onRetry,
                contentDescription = "$retryLabel: $message",
            ) {
                Icon(
                    imageVector = Icons.Filled.Refresh,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@Composable
private fun SideNavigationServerItem(
    server: YanamixNavigationServerItem,
    expanded: Boolean,
    sorting: Boolean,
    sortingRotation: Float,
    isDragging: Boolean,
    itemHeight: Dp,
    labelAlpha: Float,
    currentWidth: Dp,
    contentOverlap: Dp,
    strings: SidebarServerStrings,
    onClick: () -> Unit,
    onRemove: () -> Unit,
    dragModifier: Modifier,
    accessibilityActions: List<CustomAccessibilityAction>,
) {
    val scale by animateFloatAsState(
        targetValue = if (isDragging) 1.03f else 1f,
        label = "sidebar-server-drag-scale",
    )
    val rotation = if (sorting && !isDragging) sortingRotation else 0f
    val statusDescription = if (server.loggedIn) server.name else "${server.name}, ${strings.loggedOut}"
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                rotationZ = rotation
            }
            .zIndex(if (isDragging) 1f else 0f),
    ) {
        SideNavigationActionSurface(
            selected = server.selected,
            enabled = true,
            contentDescription = statusDescription,
            onClick = onClick,
            currentWidth = currentWidth,
            itemHeight = itemHeight,
            labelAlpha = labelAlpha,
            contentOverlap = contentOverlap,
            endContentWidth = if (sorting && expanded) 48.dp else 0.dp,
            modifier = dragModifier.semantics {
                customActions = accessibilityActions
            },
            label = {
                Column {
                    NavigationSingleLineText(text = server.name)
                    if (!server.loggedIn) {
                        NavigationSingleLineText(
                            text = strings.loggedOut,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            },
            icon = {
                Box(modifier = Modifier.size(SideNavigationIconBoxSize)) {
                    val iconSource = server.icon
                    if (iconSource != null) {
                        ServerLogo(
                            icon = iconSource,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Filled.Dns,
                            contentDescription = null,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                    if (!server.loggedIn && !expanded) {
                        Surface(
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .size(10.dp),
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.errorContainer,
                            contentColor = MaterialTheme.colorScheme.onErrorContainer,
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Lock,
                                contentDescription = null,
                                modifier = Modifier.padding(1.dp),
                            )
                        }
                    }
                }
            },
        )
        if (sorting) {
            YanamixIconButton(
                onClick = onRemove,
                contentDescription = "${strings.removeFromSidebar}: ${server.name}",
                modifier = Modifier
                    .align(if (expanded) Alignment.CenterEnd else Alignment.TopEnd)
                    .padding(end = spacingS + contentOverlap)
                    .size(if (expanded) 40.dp else 32.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

private data class SidebarServerStrings(
    val loggedOut: String,
    val retry: String,
    val moveUp: String,
    val moveDown: String,
    val removeFromSidebar: String,
)

@Composable
private fun sidebarServerStrings(): SidebarServerStrings = SidebarServerStrings(
    loggedOut = appStringResource(AppStrings.common_signed_out),
    retry = appStringResource(AppStrings.common_retry),
    moveUp = appStringResource(AppStrings.common_move_up),
    moveDown = appStringResource(AppStrings.common_move_down),
    removeFromSidebar = appStringResource(AppStrings.sidebar_remove_from_sidebar),
)
