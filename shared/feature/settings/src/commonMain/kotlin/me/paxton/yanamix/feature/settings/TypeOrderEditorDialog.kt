package me.paxton.yanamix.feature.settings

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateOffsetAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import me.paxton.yanamix.ui.foundation.component.AppSnackbarMessage
import me.paxton.yanamix.ui.foundation.component.AppSnackbarSeverity
import me.paxton.yanamix.ui.foundation.component.LocalAppSnackbarManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlin.math.roundToInt
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import me.paxton.yanamix.ui.foundation.component.YanamixDialog
import me.paxton.yanamix.ui.foundation.component.YanamixDialogActions
import me.paxton.yanamix.ui.foundation.component.YanamixIconButton
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.ui.foundation.theme.spacingXS

internal const val TypeOrderOrderedViewportTestTag = "type-order-ordered-viewport"
internal const val TypeOrderListOverlayTestTag = "type-order-overlay-list"
internal const val TypeOrderTagOverlayTestTag = "type-order-overlay-tag"
internal const val TypeOrderListOverlayIndexTestTag = "type-order-overlay-list-index"
internal fun typeOrderListRowTestTag(itemKey: String): String = "type-order-row:$itemKey"
internal fun typeOrderDragHandleTestTag(itemKey: String): String = "type-order-drag-handle:$itemKey"
internal fun typeOrderTagTestTag(itemKey: String): String = "type-order-tag:$itemKey"

internal data class TypeOrderDragSourceKey(
    val itemKey: String,
    val fromList: Boolean,
)

internal data class TypeOrderDragSourceBounds(
    val hitBounds: Rect,
    val contentBounds: Rect,
)

internal data class TypeOrderLeadingAnchorRequest(
    val index: Int,
    val scrollOffset: Int,
)

internal data class TypeOrderVisibleSlot(
    val baseIndex: Int,
    val centerY: Float,
)

internal fun calculateTypeOrderReleaseTargetPointer(
    targetBounds: Rect,
    anchorFraction: Offset,
): Offset = Offset(
    x = targetBounds.left + targetBounds.width * anchorFraction.x,
    y = targetBounds.top + targetBounds.height * anchorFraction.y,
)

internal fun resolveTypeOrderDragSource(
    pointer: Offset,
    draftKeys: Set<String>,
    sourceBounds: Map<TypeOrderDragSourceKey, TypeOrderDragSourceBounds>,
): TypeOrderDragSourceKey? = sourceBounds.entries
    .firstOrNull { (source, bounds) ->
        bounds.hitBounds.contains(pointer) && if (source.fromList) {
            source.itemKey in draftKeys
        } else {
            source.itemKey !in draftKeys
        }
    }
    ?.key

internal fun calculateTypeOrderAutoScrollDelta(
    pointerY: Float,
    bounds: Rect?,
    edgePx: Float,
    maxDeltaPx: Float,
    enabled: Boolean,
): Float {
    if (!enabled || bounds == null) return 0f
    return when {
        pointerY < bounds.top + edgePx -> {
            val progress = ((bounds.top + edgePx - pointerY) / edgePx).coerceIn(0f, 1f)
            -maxDeltaPx * progress
        }
        pointerY >= bounds.bottom - edgePx -> {
            val progress = ((pointerY - (bounds.bottom - edgePx)) / edgePx).coerceIn(0f, 1f)
            maxDeltaPx * progress
        }
        else -> 0f
    }
}

internal fun calculateTypeOrderInsertionFromVisibleSlots(
    draggedCenterY: Float,
    visibleSlots: List<TypeOrderVisibleSlot>,
    baseSize: Int,
    fallbackIndex: Int,
): Int {
    if (visibleSlots.isEmpty()) return fallbackIndex.coerceIn(0, baseSize)
    val orderedSlots = visibleSlots.sortedBy(TypeOrderVisibleSlot::baseIndex)
    val first = orderedSlots.first()
    if (draggedCenterY <= first.centerY) return first.baseIndex.coerceIn(0, baseSize)
    val crossedSlot = orderedSlots.lastOrNull { draggedCenterY > it.centerY }
        ?: return first.baseIndex.coerceIn(0, baseSize)
    return (crossedSlot.baseIndex + 1).coerceIn(0, baseSize)
}

internal fun calculateTypeOrderReleaseCenterY(
    insertionIndex: Int,
    originIndex: Int,
    sourceOccupiesLayoutSlot: Boolean,
    activeLayoutCenterY: Float?,
    visibleSlots: List<TypeOrderVisibleSlot>,
    slotExtent: Float?,
    fallbackCenterY: Float?,
): Float? {
    if (slotExtent != null && slotExtent > 0f) {
        if (activeLayoutCenterY != null && originIndex >= 0) {
            return activeLayoutCenterY + (insertionIndex - originIndex) * slotExtent
        }
        if (visibleSlots.isNotEmpty()) {
            fun TypeOrderVisibleSlot.physicalSlotIndex(): Int = baseIndex + if (
                sourceOccupiesLayoutSlot && originIndex >= 0 && baseIndex >= originIndex
            ) {
                1
            } else {
                0
            }

            val reference = visibleSlots.minBy { slot ->
                kotlin.math.abs(slot.physicalSlotIndex() - insertionIndex)
            }
            return reference.centerY +
                (insertionIndex - reference.physicalSlotIndex()) * slotExtent
        }
    }
    return fallbackCenterY
}

internal fun isTypeOrderDragInUpperRegion(
    pointerY: Float,
    dividerTop: Float?,
): Boolean = dividerTop != null && pointerY < dividerTop

internal fun calculateTypeOrderLeadingAnchorRequest(
    previousFirstKey: String?,
    nextFirstKey: String?,
    firstVisibleItemIndex: Int,
    firstVisibleItemScrollOffset: Int,
): TypeOrderLeadingAnchorRequest? = if (
    previousFirstKey != null &&
    nextFirstKey != null &&
    previousFirstKey != nextFirstKey &&
    firstVisibleItemIndex == 0
) {
    TypeOrderLeadingAnchorRequest(
        index = 0,
        scrollOffset = firstVisibleItemScrollOffset,
    )
} else {
    null
}

internal fun calculateTypeOrderDraggedCenterY(
    pointerY: Float,
    anchorFractionY: Float,
    itemHeight: Float,
): Float = pointerY + (0.5f - anchorFractionY) * itemHeight

private const val TypeOrderLazyRowKeyPrefix = "type-order-lazy-row:"
private const val TypeOrderMeasurementPlaceholderKey = "type-order-measurement-placeholder"
private const val StableTypeOrderDraggedScale = 1.03f

private val StableTypeOrderReturnAnimation = spring<Offset>(
    dampingRatio = Spring.DampingRatioNoBouncy,
    stiffness = Spring.StiffnessMediumLow,
)
private val StableTypeOrderScaleAnimation = spring<Float>(
    dampingRatio = Spring.DampingRatioNoBouncy,
    stiffness = Spring.StiffnessMediumLow,
)
private val StableTypeOrderRowAnimation = spring<Float>(
    dampingRatio = Spring.DampingRatioNoBouncy,
    stiffness = Spring.StiffnessMediumLow,
)

private typealias TypeOrderOffsetAnimation = Animatable<Float, AnimationVector1D>

private enum class StableTypeOrderOrigin {
    List,
    Tag,
}

private enum class StableTypeOrderZone {
    List,
    Tags,
}

private data class StableTypeOrderDragSession<T>(
    val id: Long,
    val item: T,
    val startOrder: List<T>,
    val baseOrder: List<T>,
    val origin: StableTypeOrderOrigin,
    val zone: StableTypeOrderZone,
    val insertionIndex: Int,
    val pointerInRoot: Offset,
    val anchorFraction: Offset,
    val originBounds: Rect,
)

private data class StableTypeOrderSettling<T>(
    val id: Long,
    val finalSession: StableTypeOrderDragSession<T>,
    val finalOrder: List<T>,
    val commit: Boolean,
    val pendingRows: Set<T>,
    val overlaySettled: Boolean = false,
)

private data class StableTypeOrderButtonMove<T>(
    val id: Long,
    val startOrder: List<T>,
    val targetOrder: List<T>,
    val pendingRows: Set<T>,
)

internal fun <T> calculateTypeOrderPreviewOrder(
    startOrder: List<T>,
    item: T,
    insideList: Boolean,
    insertionIndex: Int,
): List<T> {
    val baseOrder = startOrder.filterNot { it == item }
    if (!insideList) return baseOrder
    return baseOrder.toMutableList().apply {
        add(insertionIndex.coerceIn(0, size), item)
    }
}

internal fun <T> calculateTypeOrderSettledOrder(
    startOrder: List<T>,
    item: T,
    insideList: Boolean,
    insertionIndex: Int,
    commit: Boolean,
): List<T> = if (commit) {
    calculateTypeOrderPreviewOrder(
        startOrder = startOrder,
        item = item,
        insideList = insideList,
        insertionIndex = insertionIndex,
    )
} else {
    startOrder
}

internal fun updateTypeOrderDragSourceBounds(
    sourceBounds: Map<TypeOrderDragSourceKey, TypeOrderDragSourceBounds>,
    sourceKey: TypeOrderDragSourceKey,
    bounds: TypeOrderDragSourceBounds?,
): Map<TypeOrderDragSourceKey, TypeOrderDragSourceBounds> = if (bounds == null) {
    sourceBounds - sourceKey
} else {
    sourceBounds + (sourceKey to bounds)
}

internal fun <T> calculateTypeOrderRowOffsetSlots(
    startOrder: List<T>,
    previewOrder: List<T>,
    item: T,
    activeItem: T?,
    sourceCollapsed: Boolean,
): Int {
    val targetIndex = previewOrder.indexOf(item)
    if (targetIndex < 0 || item == activeItem) return 0
    val layoutOrder = if (sourceCollapsed && activeItem != null) {
        startOrder.filterNot { it == activeItem }
    } else {
        startOrder
    }
    val layoutIndex = layoutOrder.indexOf(item)
    return if (layoutIndex >= 0) targetIndex - layoutIndex else 0
}

private fun <T> StableTypeOrderDragSession<T>.previewOrder(): List<T> =
    calculateTypeOrderPreviewOrder(
        startOrder = startOrder,
        item = item,
        insideList = zone == StableTypeOrderZone.List,
        insertionIndex = insertionIndex,
    )

@Composable
internal fun <T> TypeOrderEditorDialog(
    title: String,
    items: List<T>,
    initialOrder: List<T>?,
    itemLabel: (T) -> String,
    itemKey: (T) -> String,
    strings: AggregationSettingsStrings,
    onDismiss: () -> Unit,
    onSave: (List<T>?) -> Unit,
) {
    var draft by remember(title) { mutableStateOf(initialOrder.orEmpty()) }
    var orderedAreaBounds by remember { mutableStateOf<Rect?>(null) }
    var dividerBounds by remember { mutableStateOf<Rect?>(null) }
    var dragHostBounds by remember { mutableStateOf<Rect?>(null) }
    var sourceBounds by remember {
        mutableStateOf<Map<TypeOrderDragSourceKey, TypeOrderDragSourceBounds>>(emptyMap())
    }
    var measuredSlotExtentPx by remember { mutableStateOf(0f) }
    var measuredCardHeightPx by remember { mutableStateOf(0f) }
    var measurementPlaceholderBounds by remember { mutableStateOf<Rect?>(null) }
    var dragSession by remember { mutableStateOf<StableTypeOrderDragSession<T>?>(null) }
    var settling by remember { mutableStateOf<StableTypeOrderSettling<T>?>(null) }
    var buttonMove by remember { mutableStateOf<StableTypeOrderButtonMove<T>?>(null) }
    var pendingLeadingAnchorRequest by remember { mutableStateOf<TypeOrderLeadingAnchorRequest?>(null) }
    var nextInteractionId by remember { mutableStateOf(1L) }
    var finalizingInteractionId by remember { mutableStateOf<Long?>(null) }
    var lastSyncedInitialOrder by remember(title) { mutableStateOf(initialOrder.orEmpty()) }
    val rowMotions = remember { mutableMapOf<T, TypeOrderOffsetAnimation>() }
    val orderedListState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val edgePx = with(density) { 48.dp.toPx() }
    val maxScrollDeltaPx = with(density) { 4.dp.toPx() }
    val horizontalCardPaddingPx = with(density) { spacingS.toPx() }
    val interactionActive = dragSession != null || settling != null || buttonMove != null

    val activeDragForLayout = dragSession ?: settling?.finalSession
    val layoutOrder = when {
        activeDragForLayout != null -> activeDragForLayout.startOrder
        buttonMove != null -> buttonMove!!.startOrder
        else -> draft
    }
    val previewOrder = when {
        activeDragForLayout != null -> activeDragForLayout.previewOrder()
        buttonMove != null -> buttonMove!!.targetOrder
        else -> draft
    }
    val sourceCollapsed = activeDragForLayout?.let { session ->
        session.origin == StableTypeOrderOrigin.List && session.zone == StableTypeOrderZone.Tags
    } == true
    val needsMeasurementPlaceholder = activeDragForLayout?.let { session ->
        session.origin == StableTypeOrderOrigin.Tag && session.zone == StableTypeOrderZone.List
    } == true
    val remaining = items.filterNot(previewOrder::contains)
    val complete = previewOrder.isEmpty() || previewOrder.size == items.size

    val latestSourceBounds by rememberUpdatedState(sourceBounds)
    val latestDragHostBounds by rememberUpdatedState(dragHostBounds)
    val latestDraft by rememberUpdatedState(draft)
    val latestDragSession by rememberUpdatedState(dragSession)
    val latestOrderedAreaBounds by rememberUpdatedState(orderedAreaBounds)

    fun commitDraft(nextDraft: List<T>) {
        if (draft == nextDraft) return
        val anchorRequest = calculateTypeOrderLeadingAnchorRequest(
            previousFirstKey = draft.firstOrNull()?.let(itemKey),
            nextFirstKey = nextDraft.firstOrNull()?.let(itemKey),
            firstVisibleItemIndex = orderedListState.firstVisibleItemIndex,
            firstVisibleItemScrollOffset = orderedListState.firstVisibleItemScrollOffset,
        )
        anchorRequest?.let { request ->
            orderedListState.requestScrollToItem(request.index, request.scrollOffset)
        }
        draft = nextDraft
        anchorRequest?.let { pendingLeadingAnchorRequest = it }
    }

    fun applyDraft(nextDraft: List<T>) {
        if (interactionActive) return
        commitDraft(nextDraft)
    }

    LaunchedEffect(initialOrder, interactionActive) {
        val incoming = initialOrder.orEmpty()
        if (interactionActive || incoming == lastSyncedInitialOrder) return@LaunchedEffect
        lastSyncedInitialOrder = incoming
        if (draft != incoming) draft = incoming
    }

    LaunchedEffect(pendingLeadingAnchorRequest) {
        val request = pendingLeadingAnchorRequest ?: return@LaunchedEffect
        orderedListState.scrollToItem(request.index, request.scrollOffset)
        pendingLeadingAnchorRequest = null
    }

    fun rawItemKey(lazyKey: Any?): String? = (lazyKey as? String)
        ?.takeIf { it.startsWith(TypeOrderLazyRowKeyPrefix) }
        ?.removePrefix(TypeOrderLazyRowKeyPrefix)

    fun currentVisibleItems(order: List<T>): Set<T> {
        val itemsByKey = order.associateBy(itemKey)
        return orderedListState.layoutInfo.visibleItemsInfo.mapNotNullTo(mutableSetOf()) { info ->
            rawItemKey(info.key)?.let(itemsByKey::get)
        }
    }

    fun visibleSlots(session: StableTypeOrderDragSession<T>): List<TypeOrderVisibleSlot> {
        val area = orderedAreaBounds ?: return emptyList()
        val baseIndexByKey = session.baseOrder.mapIndexed { index, item -> itemKey(item) to index }.toMap()
        return orderedListState.layoutInfo.visibleItemsInfo.mapNotNull { info ->
            if (info.size <= 0) return@mapNotNull null
            val key = rawItemKey(info.key) ?: return@mapNotNull null
            val baseIndex = baseIndexByKey[key] ?: return@mapNotNull null
            TypeOrderVisibleSlot(
                baseIndex = baseIndex,
                centerY = area.top + info.offset + info.size / 2f,
            )
        }
    }

    fun resolveInsertion(session: StableTypeOrderDragSession<T>): StableTypeOrderDragSession<T> {
        if (session.zone != StableTypeOrderZone.List) return session
        val cardHeight = when {
            measuredCardHeightPx > 0f -> measuredCardHeightPx
            session.origin == StableTypeOrderOrigin.List -> session.originBounds.height
            else -> 0f
        }
        if (cardHeight <= 0f) return session
        val draggedCenter = calculateTypeOrderDraggedCenterY(
            pointerY = session.pointerInRoot.y,
            anchorFractionY = session.anchorFraction.y,
            itemHeight = cardHeight,
        )
        val nextIndex = calculateTypeOrderInsertionFromVisibleSlots(
            draggedCenterY = draggedCenter,
            visibleSlots = visibleSlots(session),
            baseSize = session.baseOrder.size,
            fallbackIndex = session.insertionIndex,
        )
        return if (nextIndex == session.insertionIndex) session else session.copy(insertionIndex = nextIndex)
    }

    fun targetListBounds(session: StableTypeOrderDragSession<T>): Rect? {
        val area = orderedAreaBounds ?: return null
        val layoutInfo = orderedListState.layoutInfo
        val cardHeight = measuredCardHeightPx.takeIf { it > 0f }
            ?: session.originBounds.height.takeIf { session.origin == StableTypeOrderOrigin.List }
            ?: measurementPlaceholderBounds?.height
            ?: return null
        val viewportStartCorrection = -layoutInfo.viewportStartOffset.toFloat()
        val slots = visibleSlots(session).map { slot ->
            slot.copy(centerY = slot.centerY + viewportStartCorrection)
        }
        val slotExtent = measuredSlotExtentPx.takeIf { it > 0f }
            ?: layoutInfo.visibleItemsInfo.firstOrNull { it.size > 0 }?.size?.toFloat()
        val activeLayoutCenter = layoutInfo.visibleItemsInfo
            .firstOrNull { info ->
                info.size > 0 && rawItemKey(info.key) == itemKey(session.item)
            }
            ?.let { info -> area.top + info.offset + info.size / 2f + viewportStartCorrection }
        val originIndex = session.startOrder.indexOf(session.item)
        val centerY = calculateTypeOrderReleaseCenterY(
            insertionIndex = session.insertionIndex,
            originIndex = originIndex,
            sourceOccupiesLayoutSlot = session.origin == StableTypeOrderOrigin.List &&
                session.zone == StableTypeOrderZone.List,
            activeLayoutCenterY = activeLayoutCenter,
            visibleSlots = slots,
            slotExtent = slotExtent,
            fallbackCenterY = measurementPlaceholderBounds?.center?.y,
        ) ?: return null
        return Rect(
            left = area.left + horizontalCardPaddingPx,
            top = centerY - cardHeight / 2f,
            right = area.right - horizontalCardPaddingPx,
            bottom = centerY + cardHeight / 2f,
        )
    }

    fun targetTagBounds(session: StableTypeOrderDragSession<T>): Rect? {
        val currentTag = sourceBounds[
            TypeOrderDragSourceKey(itemKey(session.item), fromList = false)
        ]?.contentBounds
        return currentTag ?: session.originBounds.takeIf { session.origin == StableTypeOrderOrigin.Tag }
    }

    fun pendingRowsFor(
        session: StableTypeOrderDragSession<T>,
        finalOrder: List<T>,
    ): Set<T> = currentVisibleItems(session.startOrder).filterTo(mutableSetOf()) { item ->
        item != session.item && calculateTypeOrderRowOffsetSlots(
            startOrder = session.startOrder,
            previewOrder = finalOrder,
            item = item,
            activeItem = session.item,
            sourceCollapsed = session.origin == StableTypeOrderOrigin.List &&
                session.zone == StableTypeOrderZone.Tags,
        ) != 0
    }

    fun tryFinalizeSettling() {
        val current = settling ?: return
        if (!current.overlaySettled || current.pendingRows.isNotEmpty()) return
        if (finalizingInteractionId == current.id) return
        finalizingInteractionId = current.id
        scope.launch {
            rowMotions.values.toList().forEach { motion -> motion.snapTo(0f) }
            if (settling?.id != current.id) return@launch
            if (current.commit) commitDraft(current.finalOrder)
            settling = null
            finalizingInteractionId = null
        }
    }

    fun tryFinalizeButtonMove() {
        val current = buttonMove ?: return
        if (current.pendingRows.isNotEmpty()) return
        if (finalizingInteractionId == current.id) return
        finalizingInteractionId = current.id
        scope.launch {
            rowMotions.values.toList().forEach { motion -> motion.snapTo(0f) }
            if (buttonMove?.id != current.id) return@launch
            commitDraft(current.targetOrder)
            buttonMove = null
            finalizingInteractionId = null
        }
    }

    fun startDrag(
        item: T,
        fromList: Boolean,
        pointer: Offset,
        bounds: Rect,
    ) {
        if (interactionActive) return
        val origin = if (fromList) StableTypeOrderOrigin.List else StableTypeOrderOrigin.Tag
        val originIndex = draft.indexOf(item)
        val baseOrder = draft.filterNot { it == item }
        dragSession = StableTypeOrderDragSession(
            id = nextInteractionId++,
            item = item,
            startOrder = draft,
            baseOrder = baseOrder,
            origin = origin,
            zone = if (fromList) StableTypeOrderZone.List else StableTypeOrderZone.Tags,
            insertionIndex = if (fromList && originIndex >= 0) originIndex else baseOrder.size,
            pointerInRoot = pointer,
            anchorFraction = Offset(
                x = ((pointer.x - bounds.left) / bounds.width).coerceIn(0f, 1f),
                y = ((pointer.y - bounds.top) / bounds.height).coerceIn(0f, 1f),
            ),
            originBounds = bounds,
        )
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
    }

    fun updateDragPointer(pointer: Offset) {
        val current = dragSession ?: return
        val zone = if (isTypeOrderDragInUpperRegion(pointer.y, dividerBounds?.top)) {
            StableTypeOrderZone.List
        } else {
            StableTypeOrderZone.Tags
        }
        dragSession = current.copy(pointerInRoot = pointer, zone = zone)
    }

    fun settleDrag(commit: Boolean) {
        val current = dragSession ?: return
        val resolved = resolveInsertion(current)
        val finalSession = if (commit) {
            resolved
        } else {
            resolved.copy(
                zone = if (resolved.origin == StableTypeOrderOrigin.List) {
                    StableTypeOrderZone.List
                } else {
                    StableTypeOrderZone.Tags
                },
                insertionIndex = if (resolved.origin == StableTypeOrderOrigin.List) {
                    resolved.startOrder.indexOf(resolved.item).coerceAtLeast(0)
                } else {
                    resolved.baseOrder.size
                },
            )
        }
        val finalOrder = calculateTypeOrderSettledOrder(
            startOrder = finalSession.startOrder,
            item = finalSession.item,
            insideList = finalSession.zone == StableTypeOrderZone.List,
            insertionIndex = finalSession.insertionIndex,
            commit = commit,
        )
        settling = StableTypeOrderSettling(
            id = nextInteractionId++,
            finalSession = finalSession,
            finalOrder = finalOrder,
            commit = commit,
            pendingRows = pendingRowsFor(finalSession, finalOrder),
        )
        dragSession = null
    }

    fun startButtonMove(fromIndex: Int, toIndex: Int) {
        if (interactionActive) return
        val targetOrder = draft.toMutableList().apply { add(toIndex, removeAt(fromIndex)) }
        if (measuredSlotExtentPx <= 0f) {
            commitDraft(targetOrder)
            return
        }
        val pending = currentVisibleItems(draft).filterTo(mutableSetOf()) { item ->
            calculateTypeOrderRowOffsetSlots(
                startOrder = draft,
                previewOrder = targetOrder,
                item = item,
                activeItem = null,
                sourceCollapsed = false,
            ) != 0
        }
        buttonMove = StableTypeOrderButtonMove(
            id = nextInteractionId++,
            startOrder = draft,
            targetOrder = targetOrder,
            pendingRows = pending,
        )
        tryFinalizeButtonMove()
    }

    LaunchedEffect(dragSession?.id, dragSession?.pointerInRoot, dragSession?.zone, measuredCardHeightPx) {
        if (dragSession == null) return@LaunchedEffect
        withFrameNanos { }
        val current = dragSession ?: return@LaunchedEffect
        val resolved = resolveInsertion(current)
        if (resolved != current) dragSession = resolved
    }

    val autoScrollDelta = dragSession?.let { session ->
        calculateTypeOrderAutoScrollDelta(
            pointerY = session.pointerInRoot.y,
            bounds = orderedAreaBounds,
            edgePx = edgePx,
            maxDeltaPx = maxScrollDeltaPx,
            enabled = session.zone == StableTypeOrderZone.List,
        )
    } ?: 0f
    val latestAutoScrollDelta by rememberUpdatedState(autoScrollDelta)

    LaunchedEffect(dragSession?.id, autoScrollDelta) {
        if (dragSession == null || autoScrollDelta == 0f) return@LaunchedEffect
        while (isActive) {
            withFrameNanos { }
            val current = latestDragSession ?: break
            val currentBounds = latestOrderedAreaBounds
            val delta = calculateTypeOrderAutoScrollDelta(
                pointerY = current.pointerInRoot.y,
                bounds = currentBounds,
                edgePx = edgePx,
                maxDeltaPx = maxScrollDeltaPx,
                enabled = current.zone == StableTypeOrderZone.List,
            )
            if (delta == 0f || latestAutoScrollDelta == 0f) break
            val consumed = orderedListState.scrollBy(delta)
            val afterScroll = dragSession ?: break
            val resolved = resolveInsertion(afterScroll)
            if (resolved != afterScroll) dragSession = resolved
            if (consumed == 0f) break
        }
    }

    val latestStartDrag by rememberUpdatedState<(T, Boolean, Offset, Rect) -> Unit> { item, fromList, pointer, bounds ->
        startDrag(item, fromList, pointer, bounds)
    }
    val latestUpdatePointer by rememberUpdatedState<(Offset) -> Unit>(::updateDragPointer)
    val latestFinishDrag by rememberUpdatedState<() -> Unit>({ settleDrag(commit = true) })
    val latestCancelDrag by rememberUpdatedState<() -> Unit>({ settleDrag(commit = false) })

    YanamixDialog(
        title = title,
        onDismissRequest = onDismiss,
        confirmButton = {
            YanamixDialogActions(
                primaryText = strings.save,
                onPrimaryClick = { onSave(draft.takeIf { it.isNotEmpty() }) },
                dismissText = strings.cancel,
                onDismissClick = onDismiss,
                enabled = complete && !interactionActive,
            )
        },
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .onGloballyPositioned { dragHostBounds = it.boundsInRoot() }
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(
                            requireUnconsumed = false,
                            pass = PointerEventPass.Initial,
                        )
                        val hostBounds = latestDragHostBounds ?: return@awaitEachGesture
                        val downInRoot = hostBounds.topLeft + down.position
                        val sourceKey = resolveTypeOrderDragSource(
                            pointer = downInRoot,
                            draftKeys = latestDraft.mapTo(mutableSetOf(), itemKey),
                            sourceBounds = latestSourceBounds,
                        ) ?: return@awaitEachGesture
                        val bounds = latestSourceBounds[sourceKey] ?: return@awaitEachGesture
                        val item = items.firstOrNull { itemKey(it) == sourceKey.itemKey }
                            ?: return@awaitEachGesture
                        var dragging = false
                        try {
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                val change = event.changes.firstOrNull { it.id == down.id }
                                if (change == null) {
                                    if (dragging) {
                                        latestCancelDrag()
                                        dragging = false
                                    }
                                    break
                                }
                                if (change.changedToUpIgnoreConsumed()) {
                                    if (dragging) {
                                        latestFinishDrag()
                                        dragging = false
                                    }
                                    break
                                }
                                val pointerInRoot =
                                    (latestDragHostBounds?.topLeft ?: hostBounds.topLeft) + change.position
                                if (!dragging) {
                                    if ((pointerInRoot - downInRoot).getDistance() < viewConfiguration.touchSlop) continue
                                    dragging = true
                                    latestStartDrag(
                                        item,
                                        sourceKey.fromList,
                                        downInRoot,
                                        bounds.contentBounds,
                                    )
                                }
                                change.consume()
                                latestUpdatePointer(pointerInRoot)
                            }
                        } finally {
                            if (dragging) latestCancelDrag()
                        }
                    }
                },
        ) {
            Column(Modifier.fillMaxWidth()) {
                Text(
                    text = strings.typeOrderDescription,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = spacingS),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(strings.orderedTypes, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                    if (draft.isNotEmpty()) {
                        TextButton(
                            onClick = { applyDraft(emptyList()) },
                            enabled = !interactionActive,
                        ) { Text(strings.useDefault) }
                    }
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 260.dp)
                        .testTag(TypeOrderOrderedViewportTestTag)
                        .onGloballyPositioned { orderedAreaBounds = it.boundsInRoot() },
                ) {
                    val showLazyList = previewOrder.isNotEmpty() || needsMeasurementPlaceholder
                    if (!showLazyList) {
                        Surface(
                            modifier = Modifier.fillMaxWidth().padding(top = spacingXS),
                            shape = MaterialTheme.shapes.medium,
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        ) {
                            Box(Modifier.fillMaxWidth().padding(spacingM), contentAlignment = Alignment.Center) {
                                Text(
                                    text = strings.dropHint,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    } else {
                        LazyColumn(
                            state = orderedListState,
                            contentPadding = PaddingValues(vertical = spacingXS),
                        ) {
                            itemsIndexed(
                                items = layoutOrder,
                                key = { _, item -> TypeOrderLazyRowKeyPrefix + itemKey(item) },
                            ) { index, item ->
                                val dragLayout = activeDragForLayout
                                val activeItem = dragLayout?.item
                                val collapsed = sourceCollapsed && item == activeItem
                                if (collapsed) {
                                    Spacer(Modifier.fillMaxWidth().height(0.dp))
                                } else {
                                    val offsetSlots = calculateTypeOrderRowOffsetSlots(
                                        startOrder = layoutOrder,
                                        previewOrder = previewOrder,
                                        item = item,
                                        activeItem = activeItem,
                                        sourceCollapsed = sourceCollapsed,
                                    )
                                    val motionId = dragSession?.id ?: settling?.id ?: buttonMove?.id
                                    StableTypeOrderAnimatedRow(
                                        item = item,
                                        motionId = motionId,
                                        targetTranslationPx = offsetSlots * measuredSlotExtentPx,
                                        onSlotExtentMeasured = { measuredSlotExtentPx = it },
                                        onMotionAvailable = { motion -> rowMotions[item] = motion },
                                        onMotionDisposed = { motion ->
                                            if (rowMotions[item] === motion) rowMotions.remove(item)
                                        },
                                        onSettled = { settledId ->
                                            val currentSettling = settling
                                            if (currentSettling?.id == settledId && item in currentSettling.pendingRows) {
                                                settling = currentSettling.copy(
                                                    pendingRows = currentSettling.pendingRows - item,
                                                )
                                                tryFinalizeSettling()
                                            }
                                            val currentButton = buttonMove
                                            if (currentButton?.id == settledId && item in currentButton.pendingRows) {
                                                buttonMove = currentButton.copy(
                                                    pendingRows = currentButton.pendingRows - item,
                                                )
                                                tryFinalizeButtonMove()
                                            }
                                        },
                                    ) {
                                        val visualIndex = previewOrder.indexOf(item).takeIf { it >= 0 } ?: index
                                        StableTypeOrderListRow(
                                            itemKey = itemKey(item),
                                            index = visualIndex,
                                            label = itemLabel(item),
                                            isFirst = visualIndex == 0,
                                            isLast = visualIndex == previewOrder.lastIndex,
                                            strings = strings,
                                            hidden = item == activeItem,
                                            onMoveUp = {
                                                val draftIndex = draft.indexOf(item)
                                                if (draftIndex > 0) startButtonMove(draftIndex, draftIndex - 1)
                                            },
                                            onMoveDown = {
                                                val draftIndex = draft.indexOf(item)
                                                if (draftIndex in 0 until draft.lastIndex) {
                                                    startButtonMove(draftIndex, draftIndex + 1)
                                                }
                                            },
                                            onRemove = {
                                                if (!interactionActive && item in draft) applyDraft(draft - item)
                                            },
                                            onCardBoundsChanged = { bounds ->
                                                measuredCardHeightPx = bounds.height
                                            },
                                            onSourceBoundsChanged = { bounds ->
                                                val key = TypeOrderDragSourceKey(itemKey(item), fromList = true)
                                                sourceBounds = updateTypeOrderDragSourceBounds(sourceBounds, key, bounds)
                                            },
                                        )
                                    }
                                }
                            }
                            if (needsMeasurementPlaceholder) {
                                item(key = TypeOrderMeasurementPlaceholderKey) {
                                    Box(
                                        Modifier.onGloballyPositioned { coordinates ->
                                            measuredSlotExtentPx = coordinates.size.height.toFloat()
                                        },
                                    ) {
                                        StableTypeOrderListRow(
                                            itemKey = null,
                                            index = activeDragForLayout.insertionIndex,
                                            label = itemLabel(activeDragForLayout.item),
                                            isFirst = previewOrder.size == 1,
                                            isLast = true,
                                            strings = strings,
                                            hidden = true,
                                            onMoveUp = {},
                                            onMoveDown = {},
                                            onRemove = {},
                                            onCardBoundsChanged = { bounds ->
                                                measurementPlaceholderBounds = bounds
                                                measuredCardHeightPx = bounds.height
                                            },
                                            onSourceBoundsChanged = {},
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                Box(
                    modifier = Modifier.fillMaxWidth().padding(top = spacingXS, bottom = spacingS),
                ) {
                    HorizontalDivider(
                        Modifier.onGloballyPositioned { dividerBounds = it.boundsInRoot() },
                    )
                }
                Text(strings.availableTypes, style = MaterialTheme.typography.titleSmall)
                FlowRow(
                    modifier = Modifier.fillMaxWidth().padding(top = spacingXS),
                    horizontalArrangement = Arrangement.spacedBy(spacingXS),
                    verticalArrangement = Arrangement.spacedBy(spacingXS),
                ) {
                    remaining.forEach { item ->
                        val active = activeDragForLayout?.item == item
                        StableDraggableTypeTag(
                            itemKey = itemKey(item),
                            label = itemLabel(item),
                            hidden = active,
                            onAdd = {
                                if (!interactionActive && item !in draft) applyDraft(draft + item)
                            },
                            onSourceBoundsChanged = { bounds ->
                                val key = TypeOrderDragSourceKey(itemKey(item), fromList = false)
                                sourceBounds = updateTypeOrderDragSourceBounds(sourceBounds, key, bounds)
                            },
                            dragContentDescription = strings.dragType,
                        )
                    }
                    if (remaining.isEmpty()) {
                        Text(
                            text = strings.allTypesOrdered,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                val snackbarManager = LocalAppSnackbarManager.current
                LaunchedEffect(snackbarManager, complete) {
                    if (snackbarManager == null) return@LaunchedEffect
                    if (!complete) {
                        snackbarManager.show(
                            AppSnackbarMessage(
                                text = strings.incompleteOrder,
                                severity = AppSnackbarSeverity.Warning,
                                dedupeKey = "type-order-incomplete",
                            ),
                        )
                    } else {
                        snackbarManager.dismissCurrent()
                    }
                }
            }

            val activeOverlay = dragSession ?: settling?.finalSession
            if (activeOverlay != null) {
                val targetBounds = settling?.let { current ->
                    if (current.finalSession.zone == StableTypeOrderZone.List) {
                        targetListBounds(current.finalSession)
                    } else {
                        targetTagBounds(current.finalSession)
                    }
                }
                val targetPointer = targetBounds?.let { bounds ->
                    calculateTypeOrderReleaseTargetPointer(bounds, activeOverlay.anchorFraction)
                }
                val rawPointer = activeOverlay.pointerInRoot
                val animatedPointer by animateOffsetAsState(
                    targetValue = if (dragSession != null) rawPointer else targetPointer ?: rawPointer,
                    animationSpec = when {
                        dragSession != null -> snap()
                        targetPointer != null -> StableTypeOrderReturnAnimation
                        else -> snap()
                    },
                    finishedListener = {
                        val current = settling
                        if (current != null && targetPointer != null && !current.overlaySettled) {
                            settling = current.copy(overlaySettled = true)
                            tryFinalizeSettling()
                        }
                    },
                    label = "stable-type-order-pointer",
                )
                val overlayScale by animateFloatAsState(
                    targetValue = if (dragSession != null) StableTypeOrderDraggedScale else 1f,
                    animationSpec = StableTypeOrderScaleAnimation,
                    label = "stable-type-order-scale",
                )
                val hostTopLeft = dragHostBounds?.topLeft ?: Offset.Zero
                val insideList = activeOverlay.zone == StableTypeOrderZone.List
                val overlayWidth = orderedAreaBounds?.width?.let { width ->
                    with(density) { width.toDp() - spacingS * 2 }
                }
                StableTypeOrderDragOverlayHost(
                    modifier = Modifier.matchParentSize().zIndex(20f),
                    pointer = animatedPointer - hostTopLeft,
                    anchorFraction = activeOverlay.anchorFraction,
                ) {
                    StableTypeOrderDragOverlay(
                        modifier = if (insideList && overlayWidth != null) Modifier.width(overlayWidth) else Modifier,
                        itemKey = itemKey(activeOverlay.item),
                        label = itemLabel(activeOverlay.item),
                        index = activeOverlay.insertionIndex + 1,
                        insideList = insideList,
                        anchorFraction = activeOverlay.anchorFraction,
                        scale = overlayScale,
                        strings = strings,
                    )
                }
            }
        }
    }
}

@Composable
private fun <T> StableTypeOrderAnimatedRow(
    item: T,
    motionId: Long?,
    targetTranslationPx: Float,
    onSlotExtentMeasured: (Float) -> Unit,
    onMotionAvailable: (TypeOrderOffsetAnimation) -> Unit,
    onMotionDisposed: (TypeOrderOffsetAnimation) -> Unit,
    onSettled: (Long) -> Unit,
    content: @Composable () -> Unit,
) {
    val motion = remember(item) { Animatable(0f) }
    DisposableEffect(item, motion) {
        onMotionAvailable(motion)
        onDispose { onMotionDisposed(motion) }
    }
    LaunchedEffect(motionId, targetTranslationPx) {
        if (motionId == null) {
            motion.snapTo(0f)
        } else {
            motion.animateTo(targetTranslationPx, StableTypeOrderRowAnimation)
            onSettled(motionId)
        }
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .onGloballyPositioned { onSlotExtentMeasured(it.size.height.toFloat()) }
            .graphicsLayer { translationY = motion.value },
    ) {
        content()
    }
}

@Composable
private fun StableTypeOrderListRow(
    itemKey: String?,
    index: Int,
    label: String,
    isFirst: Boolean,
    isLast: Boolean,
    strings: AggregationSettingsStrings,
    hidden: Boolean,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onRemove: () -> Unit,
    onCardBoundsChanged: (Rect) -> Unit,
    onSourceBoundsChanged: (TypeOrderDragSourceBounds?) -> Unit,
) {
    var rowBounds by remember { mutableStateOf<Rect?>(null) }
    var dragHandleBounds by remember { mutableStateOf<Rect?>(null) }

    fun publishBounds() {
        val row = rowBounds ?: return
        onCardBoundsChanged(row)
        if (itemKey == null) return
        val handle = dragHandleBounds ?: return
        onSourceBoundsChanged(
            TypeOrderDragSourceBounds(
                hitBounds = handle,
                contentBounds = row,
            ),
        )
    }

    DisposableEffect(itemKey) {
        onDispose { if (itemKey != null) onSourceBoundsChanged(null) }
    }
    LaunchedEffect(index, rowBounds, dragHandleBounds) { publishBounds() }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = spacingS, vertical = spacingXS)
            .then(if (itemKey != null) Modifier.testTag(typeOrderListRowTestTag(itemKey)) else Modifier)
            .alpha(if (hidden) 0f else 1f)
            .then(if (hidden) Modifier.clearAndSetSemantics { } else Modifier)
            .onGloballyPositioned {
                rowBounds = it.boundsInRoot()
                publishBounds()
            },
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shadowElevation = 1.dp,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = spacingS, vertical = spacingXS),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(spacingXS),
        ) {
            Text(
                text = (index + 1).toString(),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.width(24.dp),
            )
            Text(text = label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            YanamixIconButton(onClick = onMoveUp, contentDescription = strings.moveUp, enabled = !isFirst) {
                Icon(Icons.Filled.KeyboardArrowUp, contentDescription = null)
            }
            YanamixIconButton(onClick = onMoveDown, contentDescription = strings.moveDown, enabled = !isLast) {
                Icon(Icons.Filled.KeyboardArrowDown, contentDescription = null)
            }
            YanamixIconButton(onClick = onRemove, contentDescription = strings.removeType) {
                Icon(Icons.Filled.Close, contentDescription = null)
            }
            Icon(
                imageVector = Icons.Filled.DragHandle,
                contentDescription = null,
                modifier = Modifier
                    .size(24.dp)
                    .then(if (itemKey != null) Modifier.testTag(typeOrderDragHandleTestTag(itemKey)) else Modifier)
                    .onGloballyPositioned {
                        dragHandleBounds = it.boundsInRoot()
                        publishBounds()
                    }
                    .semantics { contentDescription = strings.dragHandle },
                tint = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

@Composable
private fun StableDraggableTypeTag(
    itemKey: String,
    label: String,
    hidden: Boolean,
    onAdd: () -> Unit,
    onSourceBoundsChanged: (TypeOrderDragSourceBounds?) -> Unit,
    dragContentDescription: String,
) {
    var tagBounds by remember { mutableStateOf<Rect?>(null) }

    fun publishBounds() {
        val bounds = tagBounds ?: return
        onSourceBoundsChanged(TypeOrderDragSourceBounds(bounds, bounds))
    }

    DisposableEffect(itemKey) {
        onDispose { onSourceBoundsChanged(null) }
    }
    LaunchedEffect(tagBounds) { publishBounds() }

    Surface(
        modifier = Modifier
            .testTag(typeOrderTagTestTag(itemKey))
            .alpha(if (hidden) 0f else 1f)
            .then(if (hidden) Modifier.clearAndSetSemantics { } else Modifier)
            .onGloballyPositioned {
                tagBounds = it.boundsInRoot()
                publishBounds()
            }
            .clickable(onClick = onAdd)
            .semantics { contentDescription = "$dragContentDescription: $label" },
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.padding(horizontal = spacingS, vertical = spacingXS),
        )
    }
}

@Composable
private fun StableTypeOrderDragOverlayHost(
    modifier: Modifier,
    pointer: Offset,
    anchorFraction: Offset,
    content: @Composable () -> Unit,
) {
    Layout(modifier = modifier, content = content) { measurables, constraints ->
        val placeable = measurables.single().measure(constraints.copy(minWidth = 0, minHeight = 0))
        layout(constraints.maxWidth, constraints.maxHeight) {
            placeable.placeRelative(
                x = (pointer.x - anchorFraction.x * placeable.width).roundToInt(),
                y = (pointer.y - anchorFraction.y * placeable.height).roundToInt(),
            )
        }
    }
}

@Composable
private fun StableTypeOrderDragOverlay(
    modifier: Modifier,
    itemKey: String,
    label: String,
    index: Int,
    insideList: Boolean,
    anchorFraction: Offset,
    scale: Float,
    strings: AggregationSettingsStrings,
) {
    val scaledModifier = modifier.graphicsLayer {
        scaleX = scale
        scaleY = scale
        transformOrigin = TransformOrigin(anchorFraction.x, anchorFraction.y)
    }
    if (insideList) {
        Surface(
            modifier = scaledModifier.testTag(TypeOrderListOverlayTestTag),
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.surfaceContainerHighest,
            contentColor = MaterialTheme.colorScheme.onSurface,
            shadowElevation = 1.dp,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = spacingS, vertical = spacingXS),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(spacingXS),
            ) {
                Text(
                    text = index.toString(),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.width(24.dp).testTag(TypeOrderListOverlayIndexTestTag),
                )
                Text(text = label, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                StableTypeOrderOverlayIconSlot {
                    Icon(Icons.Filled.KeyboardArrowUp, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                StableTypeOrderOverlayIconSlot {
                    Icon(Icons.Filled.KeyboardArrowDown, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                StableTypeOrderOverlayIconSlot {
                    Icon(Icons.Filled.Close, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                StableTypeOrderOverlayIconSlot(Modifier.size(24.dp)) {
                    Icon(
                        Icons.Filled.DragHandle,
                        contentDescription = strings.dragHandle,
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
    } else {
        Surface(
            modifier = scaledModifier.testTag(TypeOrderTagOverlayTestTag),
            shape = MaterialTheme.shapes.small,
            color = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.padding(horizontal = spacingS, vertical = spacingXS),
            )
        }
    }
}

@Composable
private fun StableTypeOrderOverlayIconSlot(
    modifier: Modifier = Modifier.size(48.dp),
    content: @Composable () -> Unit,
) {
    Box(modifier = modifier, contentAlignment = Alignment.Center) { content() }
}
