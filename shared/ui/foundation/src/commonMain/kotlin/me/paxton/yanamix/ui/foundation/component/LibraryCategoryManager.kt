package me.paxton.yanamix.ui.foundation.component

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.ui.foundation.i18n.LocalAppDisplayLanguage
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.ui.foundation.theme.spacingXS
import kotlinx.coroutines.launch
import sh.calvin.reorderable.DragGestureDetector
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

/**
 * 分类管理列表中的一行数据：一个媒体库分类 + 当前勾选状态。
 *
 * @property library 分类（Emby 媒体库视图）。
 * @property visible 是否勾选（可见）。
 */
data class LibraryCategoryManagerItem(
    val library: LibrarySummary,
    val visible: Boolean,
)

/**
 * 可复用的「媒体库分类显隐 + 排序」管理列表（ADR-0034）。
 *
 * - 每行一个复选框控制该分类是否在媒体库页 / 搜索页展示。
 * - 通过右侧拖拽手柄拖动调整顺序（基于 sh.calvin.reorderable，内建自动滚动）。
 * - 上下移动按钮供 TV / 无障碍等无法拖拽的场景使用。
 *
 * 排序调序基于 [sh.calvin.reorderable] 库而非手写拖拽手势：手写 `detectDragGesturesAfterLongPress`
 * 在 Compose Multiplatform 上与父层手势冲突，导致拖拽首项抖动 / 自动脱离拖拽态，改用库后根治该问题。
 *
 * 组件自身只持有拖拽过程中的临时顺序；勾选与最终顺序均通过回调上报，由调用方负责持久化。
 *
 * @param items 有序的分类列表（顺序即展示顺序）。
 * @param onVisibilityChanged 某分类勾选状态变化。
 * @param onOrderChanged 顺序发生变化时上报的新顺序（按 [LibraryId]）。
 */
@Composable
fun LibraryCategoryManager(
    items: List<LibraryCategoryManagerItem>,
    onVisibilityChanged: (LibraryId, Boolean) -> Unit,
    onOrderChanged: (List<LibraryId>) -> Unit,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(0.dp),
) {
    val strings = libraryCategoryManagerStrings()
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    // 拖拽草稿：拖拽中只改本地顺序；正常结束且顺序变化才上报一次，取消恢复（见 ReorderableDraft）。
    // 非拖拽时外部数据（新增/剔除分类、勾选变化）为准，拖拽中不覆盖，避免持久化回流打断拖拽。
    val draft = rememberReorderableDraft(items, orderKey = { it.library.id })
    val orderedItems = draft.items
    val lazyListState = rememberLazyListState()
    val reorderableState = rememberReorderableLazyListState(lazyListState) { from, to ->
        draft.move(from.index, to.index)
    }
    val dragGestureDetector = remember(draft) { draft.wrapDetector(DragGestureDetector.Press) }

    /**
     * 通过按钮把某个分类上移 / 下移一位（TV 与无障碍场景无法拖拽时的替代排序手段）。
     *
     * 复用与拖拽一致的 [onOrderChanged] 上报通道：组件内部即时调整 [orderedItems] 并立即上报，
     * 调用方持久化路径与拖拽完全一致。
     */
    fun moveCategory(libraryId: LibraryId, direction: Int) {
        val fromIndex = orderedItems.indexOfFirst { it.library.id == libraryId }
        if (fromIndex < 0) return
        val toIndex = fromIndex + direction
        if (toIndex < 0 || toIndex > orderedItems.lastIndex) return
        draft.move(fromIndex, toIndex)
        onOrderChanged(draft.items.map { it.library.id })
        // LazyList 按「视口顶部项的 key」锚定滚动位置：当本次换位触及 index 0 时，
        // 原首项的 key 移到 index 1，LazyList 为保持该 key 留在原位会把首个可见项索引改为 1，
        // 导致新首项被挤出视口上边缘。此处在触及首项时显式把视口归位到 index 0 抵消该 remap。
        if (fromIndex == 0 || toIndex == 0) {
            scope.launch { lazyListState.scrollToItem(0) }
        }
    }

    LazyColumn(
        modifier = modifier,
        state = lazyListState,
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(spacingS),
    ) {
        itemsIndexed(orderedItems, key = { _, item -> item.library.id.value }) { index, item ->
            val libraryId = item.library.id
            val isFirst = index == 0
            val isLast = index == orderedItems.lastIndex
            ReorderableItem(reorderableState, key = libraryId.value) { isDragging ->
                LibraryCategoryManagerRow(
                    item = item,
                    isFirst = isFirst,
                    isLast = isLast,
                    isDragging = isDragging,
                    dragHandleDescription = strings.dragHandle,
                    moveUpDescription = strings.moveUp,
                    moveDownDescription = strings.moveDown,
                    onCheckedChange = { checked -> onVisibilityChanged(libraryId, checked) },
                    onMoveUp = { moveCategory(libraryId, -1) },
                    onMoveDown = { moveCategory(libraryId, +1) },
                    // draggableHandle 是 ReorderableItem 内容作用域的成员扩展，只能在此处构造。
                    dragHandleModifier = Modifier.draggableHandle(
                        onDragStarted = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            draft.onDragStarted()
                        },
                        onDragStopped = {
                            draft.onDragStopped { committed -> onOrderChanged(committed.map { it.library.id }) }
                        },
                        dragGestureDetector = dragGestureDetector,
                    ),
                )
            }
        }
    }
}

@Composable
private fun LibraryCategoryManagerRow(
    item: LibraryCategoryManagerItem,
    isFirst: Boolean,
    isLast: Boolean,
    isDragging: Boolean,
    dragHandleDescription: String,
    moveUpDescription: String,
    moveDownDescription: String,
    onCheckedChange: (Boolean) -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    dragHandleModifier: Modifier,
    modifier: Modifier = Modifier,
) {
    // 拖拽时行底色略微加深并抬升阴影，给出「被拾起」的视觉反馈；纯呈现参数、非功能限制。
    val containerColor by animateColorAsState(
        targetValue = if (isDragging) {
            MaterialTheme.colorScheme.surfaceContainerHighest
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh
        },
        label = "library-category-row-color",
    )
    val shadowElevation by animateDpAsState(
        targetValue = if (isDragging) 8.dp else 0.dp,
        label = "library-category-row-elevation",
    )
    YanamixActionSurface(
        onClick = { onCheckedChange(!item.visible) },
        modifier = modifier.fillMaxWidth(),
        role = androidx.compose.ui.semantics.Role.Checkbox,
        contentDescription = item.library.name,
        shape = MaterialTheme.shapes.large,
        color = containerColor,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shadowElevation = shadowElevation,
        contentPadding = PaddingValues(horizontal = spacingM, vertical = spacingS),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = item.visible, onCheckedChange = null)
            Spacer(modifier = Modifier.width(spacingM))
            Text(
                text = item.library.name,
                style = MaterialTheme.typography.bodyLarge,
                color = if (item.visible) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            // 右侧排序控件组：上下移动按钮（TV / 无障碍替代手段）+ 拖拽手柄。
            Row(verticalAlignment = Alignment.CenterVertically) {
                // 上移按钮：首行禁用。
                YanamixIconButton(
                    onClick = onMoveUp,
                    contentDescription = moveUpDescription,
                    enabled = !isFirst,
                ) {
                    Icon(imageVector = Icons.Filled.KeyboardArrowUp, contentDescription = null)
                }
                // 下移按钮：末行禁用。
                YanamixIconButton(
                    onClick = onMoveDown,
                    contentDescription = moveDownDescription,
                    enabled = !isLast,
                ) {
                    Icon(imageVector = Icons.Filled.KeyboardArrowDown, contentDescription = null)
                }
                Spacer(modifier = Modifier.width(spacingXS))
                // 拖拽手柄：draggableHandle 使该图标成为拖拽触发点，避免整行手势与父层冲突。
                Icon(
                    imageVector = Icons.Filled.DragHandle,
                    contentDescription = dragHandleDescription,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = dragHandleModifier
                        .size(24.dp)
                        .semantics { contentDescription = dragHandleDescription },
                )
            }
        }
    }
}

private data class LibraryCategoryManagerStrings(
    val dragHandle: String,
    val moveUp: String,
    val moveDown: String,
)

@Composable
private fun libraryCategoryManagerStrings(): LibraryCategoryManagerStrings =
    when (LocalAppDisplayLanguage.current) {
        AppDisplayLanguage.SimplifiedChinese -> LibraryCategoryManagerStrings(
            dragHandle = "拖动手柄调整顺序",
            moveUp = "上移",
            moveDown = "下移",
        )
        else -> LibraryCategoryManagerStrings(
            dragHandle = "Drag the handle to reorder",
            moveUp = "Move up",
            moveDown = "Move down",
        )
    }
