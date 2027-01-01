package me.paxton.yanamix.ui.foundation.component

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import sh.calvin.reorderable.DragGestureDetector

/**
 * 列表拖拽排序的本地草稿：拖拽中只改本地顺序，**正常结束且顺序变化**才提交一次，**取消**恢复为来源顺序。
 *
 * 为什么需要它：reorderable 3.1.0 的 `onDragStopped` 是无参回调，库在手势正常结束与取消时都会调用它
 * （`DragGestureDetector.detect` 的 onDragEnd / onDragCancel 两条路径最终都走 `state.onDragStop()` →
 * `onDragStopped()`）。调用点若在 `onDragStopped` 里无条件提交，取消也会被写进存储。本草稿用
 * [wrapDetector] 包住传给库的手势检测器，在库的取消回调**之前**记下「这次是取消」，库随后同步调用
 * `onDragStopped` 时据此分支。
 *
 * 组件卸载时库经 DisposableEffect 调用 `onDragStopped`，不经过取消回调，按正常结束处理——与侧边栏
 * 「形态变化先提交本地最终顺序」的既有约定一致。
 *
 * @param orderKey 判断「顺序是否变化」用的身份，只比较顺序，不因同一条目的其它字段刷新而误判。
 */
class ReorderableDraft<T> internal constructor(
    initial: List<T>,
    private val orderKey: (T) -> Any?,
) {
    /** 当前展示顺序。拖拽中是本地草稿，其余时间跟随来源。 */
    var items: List<T> by mutableStateOf(initial)

    private var latestSource: List<T> = initial
    private var dragStart: List<T>? by mutableStateOf(null)
    private var cancelling = false

    val isDragging: Boolean get() = dragStart != null

    /** 来源更新。拖拽中只记录不覆盖，避免持久化回流打断进行中的拖拽。 */
    fun sync(source: List<T>) {
        latestSource = source
        if (!isDragging) items = source
    }

    fun move(fromIndex: Int, toIndex: Int) {
        items = items.moved(fromIndex, toIndex)
    }

    /**
     * 按步长 [delta] 移动 [fromIndex] 处的条目并立即提交新顺序（供菜单与无障碍自定义动作使用）。
     *
     * 正在拖拽、步长为 0 或起止索引越界时不做改动也不回调 [onCommit]，返回 `false`。
     */
    fun moveStep(
        fromIndex: Int,
        delta: Int,
        onCommit: (List<T>) -> Unit,
    ): Boolean {
        if (isDragging || delta == 0 || fromIndex !in items.indices) return false
        val toIndex = fromIndex + delta
        if (toIndex !in items.indices) return false
        move(fromIndex, toIndex)
        onCommit(items)
        return true
    }

    fun onDragStarted() {
        dragStart = items
    }

    /**
     * 拖拽结束（供 `onDragStopped` 调用）。正常结束且顺序变化时以最终顺序调用 [onCommit]；
     * 取消或顺序未变时恢复为最新来源顺序，不提交。
     */
    fun onDragStopped(onCommit: (List<T>) -> Unit) {
        val start = dragStart ?: return
        dragStart = null
        val committed = !cancelling && items.map(orderKey) != start.map(orderKey)
        if (committed) {
            onCommit(items)
        } else {
            items = latestSource
        }
    }

    /**
     * 包住传给库的手势检测器：取消时先置标记再交给库，库在取消回调内同步触发 `onDragStopped`，
     * 届时 [onDragStopped] 读到的就是「取消」。
     */
    fun wrapDetector(base: DragGestureDetector): DragGestureDetector =
        cancelAwareDragGestureDetector(base) { onCancel ->
            cancelling = true
            try {
                onCancel()
            } finally {
                cancelling = false
            }
        }
}

/**
 * 记住一份拖拽草稿，并在 [source] 或 [syncKeys] 变化时同步来源。
 *
 * [syncKeys] 用于来源列表未变、但仍需重新对齐的情形（如写入失败后回到已持久化的顺序）。
 */
@Composable
fun <T> rememberReorderableDraft(
    source: List<T>,
    vararg syncKeys: Any?,
    orderKey: (T) -> Any? = { it },
): ReorderableDraft<T> {
    val latestOrderKey by rememberUpdatedState(orderKey)
    val draft = remember { ReorderableDraft(source) { latestOrderKey(it) } }
    LaunchedEffect(source, *syncKeys) { draft.sync(source) }
    return draft
}

/**
 * 包装 [base]，把它的取消回调交给 [interceptCancel]。[interceptCancel] 必须调用传入的原回调，
 * 否则库的拖拽态不会结束。供不经 [ReorderableDraft] 的调用点（侧边栏）区分取消。
 */
fun cancelAwareDragGestureDetector(
    base: DragGestureDetector,
    interceptCancel: (onCancel: () -> Unit) -> Unit,
): DragGestureDetector = object : DragGestureDetector {
    override suspend fun PointerInputScope.detect(
        onDragStart: (Offset) -> Unit,
        onDragEnd: () -> Unit,
        onDragCancel: () -> Unit,
        onDrag: (PointerInputChange, Offset) -> Unit,
    ) {
        val pointerScope = this
        with(base) {
            pointerScope.detect(
                onDragStart = onDragStart,
                onDragEnd = onDragEnd,
                onDragCancel = { interceptCancel(onDragCancel) },
                onDrag = onDrag,
            )
        }
    }
}

/** 把 [fromIndex] 处的元素移到 [toIndex]，其余元素保持相对顺序。 */
fun <T> List<T>.moved(fromIndex: Int, toIndex: Int): List<T> =
    toMutableList().apply {
        val item = removeAt(fromIndex)
        add(toIndex, item)
    }
