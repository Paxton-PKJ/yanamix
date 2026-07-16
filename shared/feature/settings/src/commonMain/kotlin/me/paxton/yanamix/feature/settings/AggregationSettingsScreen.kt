package me.paxton.yanamix.feature.settings

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateOffsetAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.clickable
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlin.math.roundToInt
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.domain.settings.CrossServerAudioCodec
import me.paxton.yanamix.domain.settings.CrossServerComparisonCriterion
import me.paxton.yanamix.domain.settings.CrossServerHdrType
import me.paxton.yanamix.domain.settings.CrossServerRecommendationMode
import me.paxton.yanamix.domain.settings.CrossServerRecommendationPreset
import me.paxton.yanamix.ui.foundation.component.YanamixIconButton
import me.paxton.yanamix.ui.foundation.component.YanamixDialog
import me.paxton.yanamix.ui.foundation.component.YanamixDialogActions
import me.paxton.yanamix.ui.foundation.component.YanamixSegmentedControl
import me.paxton.yanamix.ui.foundation.theme.spacingL
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.ui.foundation.theme.spacingXS
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

private val TypeOrderDragReturnAnimation = spring<Offset>(
    dampingRatio = Spring.DampingRatioNoBouncy,
    stiffness = Spring.StiffnessMediumLow,
)

private val TypeOrderDragScaleAnimation = spring<Float>(
    dampingRatio = Spring.DampingRatioNoBouncy,
    stiffness = Spring.StiffnessMediumLow,
)
private val TypeOrderDisplacementAnimation = spring<Float>(
    dampingRatio = Spring.DampingRatioNoBouncy,
    stiffness = Spring.StiffnessMediumLow,
)
private const val TypeOrderDraggedScale = 1.03f

@Composable
fun AggregationSettingsScreen(
    state: AggregationSettingsUiState,
    onAggregationEnabledChange: (Boolean) -> Unit,
    onAutomaticRecommendationEnabledChange: (Boolean) -> Unit,
    onModeSelected: (CrossServerRecommendationMode) -> Unit,
    onPresetSelected: (CrossServerRecommendationPreset) -> Unit,
    onDetailedOrderChanged: (List<CrossServerComparisonCriterion>) -> Unit,
    onMoveCriterion: (CrossServerComparisonCriterion, Int) -> Unit,
    onResetDetailedOrder: () -> Unit,
    onHdrOrderChanged: (List<CrossServerHdrType>?) -> Unit,
    onAudioCodecOrderChanged: (List<CrossServerAudioCodec>?) -> Unit,
    onDismissError: () -> Unit,
) {
    val strings = remember { aggregationSettingsStrings() }
    val listState = rememberLazyListState()
    val haptic = LocalHapticFeedback.current
    var orderedCriteria by remember { mutableStateOf(state.preferences.detailedOrder.orEmpty()) }
    var editingCriterion by remember { mutableStateOf<CrossServerComparisonCriterion?>(null) }
    val reorderableState = rememberReorderableLazyListState(listState) { from, to ->
        val fromCriterion = orderedCriteria.firstOrNull { criterionKey(it) == from.key } ?: return@rememberReorderableLazyListState
        val toCriterion = orderedCriteria.firstOrNull { criterionKey(it) == to.key } ?: return@rememberReorderableLazyListState
        val fromIndex = orderedCriteria.indexOf(fromCriterion)
        val toIndex = orderedCriteria.indexOf(toCriterion)
        orderedCriteria = orderedCriteria.moved(fromIndex, toIndex)
    }

    LaunchedEffect(state.preferences.detailedOrder, state.writeError) {
        if (!reorderableState.isAnyItemDragging) {
            orderedCriteria = state.preferences.detailedOrder.orEmpty()
        }
    }

    fun moveCriterionWithViewportAnchor(criterion: CrossServerComparisonCriterion, direction: Int) {
        if (!state.strategyControlsEnabled) return
        val fromIndex = orderedCriteria.indexOf(criterion)
        val toIndex = fromIndex + direction
        if (fromIndex < 0 || toIndex !in orderedCriteria.indices) return

        val firstVisibleIndex = listState.firstVisibleItemIndex
        val firstVisibleOffset = listState.firstVisibleItemScrollOffset
        val nextOrder = orderedCriteria.moved(fromIndex, toIndex)
        val viewportAnchor = calculateDetailedCriteriaAnchorRequest(
            previousOrder = orderedCriteria,
            nextOrder = nextOrder,
            firstVisibleItemIndex = firstVisibleIndex,
            firstVisibleItemScrollOffset = firstVisibleOffset,
        )

        viewportAnchor?.let { anchor ->
            // Request the old absolute slot before the order mutation so the next
            // LazyColumn measure does not follow the moved stable key.
            listState.requestScrollToItem(anchor.index, anchor.scrollOffset)
        }

        // Update the local list immediately so the button path follows the same visual
        // state transition as drag sorting. The state-holder callback persists the same
        // order; LaunchedEffect above will reconcile it after the write completes.
        orderedCriteria = nextOrder
        onMoveCriterion(criterion, direction)

    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        state = listState,
        contentPadding = PaddingValues(bottom = spacingL),
    ) {
        item("title") {
            Text(
                text = strings.title,
                style = MaterialTheme.typography.headlineMedium,
                modifier = Modifier.padding(horizontal = spacingM, vertical = spacingL),
            )
        }

        item("aggregation-toggle") {
            AggregationSwitchRow(
                title = strings.aggregationMode,
                summary = strings.aggregationSummary,
                checked = state.aggregationEnabled,
                enabled = true,
                onCheckedChange = onAggregationEnabledChange,
            )
            HorizontalDivider(Modifier.padding(horizontal = spacingM))
        }

        item("automatic-toggle") {
            AggregationSwitchRow(
                title = strings.automaticRecommendation,
                summary = strings.automaticRecommendationSummary,
                checked = state.preferences.automaticServerRecommendationEnabled,
                enabled = state.automaticRecommendationControlEnabled,
                onCheckedChange = onAutomaticRecommendationEnabledChange,
            )
        }

        state.writeError?.let { error ->
            item("write-error") {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = spacingM, vertical = spacingS),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "${strings.saveFailed}: $error",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onDismissError) { Text(strings.dismiss) }
                }
            }
        }

        item("strategy-header") {
            Text(
                text = strings.strategy,
                style = MaterialTheme.typography.titleMedium,
                color = if (state.strategyControlsEnabled) MaterialTheme.colorScheme.onSurface
                else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = spacingM, end = spacingM, top = spacingL, bottom = spacingS),
            )
            YanamixSegmentedControl(
                options = CrossServerRecommendationMode.entries,
                selected = state.preferences.mode,
                label = strings::mode,
                onSelected = onModeSelected,
                enabled = state.strategyControlsEnabled,
                modifier = Modifier.padding(horizontal = spacingM),
            )
        }

        if (state.preferences.mode == CrossServerRecommendationMode.Basic) {
            item("preset-header") {
                Text(
                    text = strings.basicPreset,
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(horizontal = spacingM, vertical = spacingS),
                )
                YanamixSegmentedControl(
                    options = CrossServerRecommendationPreset.entries,
                    selected = state.preferences.basicPreset,
                    label = strings::preset,
                    onSelected = onPresetSelected,
                    enabled = state.strategyControlsEnabled,
                    modifier = Modifier.padding(horizontal = spacingM),
                )
                Text(
                    text = strings.presetSummary(state.preferences.basicPreset),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = spacingM, vertical = spacingS),
                )
            }
        } else {
            item("detailed-header") {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(start = spacingM, end = spacingS, top = spacingS),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(text = strings.detailedOrder, style = MaterialTheme.typography.titleSmall)
                        Text(
                            text = strings.detailedOrderSummary,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    TextButton(
                        onClick = onResetDetailedOrder,
                        enabled = state.strategyControlsEnabled,
                    ) {
                        Icon(Icons.Filled.Restore, contentDescription = null)
                        Spacer(Modifier.width(spacingXS))
                        Text(strings.reset)
                    }
                }
            }

            itemsIndexed(orderedCriteria, key = { _, criterion -> criterionKey(criterion) }) { index, criterion ->
                ReorderableItem(reorderableState, key = criterionKey(criterion)) { isDragging ->
                    val dragModifier = if (state.strategyControlsEnabled) {
                        Modifier.draggableHandle(
                            onDragStarted = { haptic.performHapticFeedback(HapticFeedbackType.LongPress) },
                            onDragStopped = { onDetailedOrderChanged(orderedCriteria) },
                        )
                    } else {
                        Modifier
                    }
                    DetailedCriterionRow(
                        index = index,
                        criterion = criterion,
                        isFirst = index == 0,
                        isLast = index == orderedCriteria.lastIndex,
                        enabled = state.strategyControlsEnabled,
                        isDragging = isDragging,
                        strings = strings,
                        customOrderLabels = when (criterion) {
                            CrossServerComparisonCriterion.Hdr -> state.preferences.hdrOrder?.map(strings::hdrType)
                            CrossServerComparisonCriterion.AudioCodec ->
                                state.preferences.audioCodecOrder?.map(strings::audioCodec)
                            else -> null
                        }.orEmpty(),
                        dragModifier = dragModifier,
                        onEdit = if (
                            criterion == CrossServerComparisonCriterion.Hdr ||
                            criterion == CrossServerComparisonCriterion.AudioCodec
                        ) {
                            { editingCriterion = criterion }
                        } else {
                            null
                        },
                        onMoveUp = { moveCriterionWithViewportAnchor(criterion, -1) },
                        onMoveDown = { moveCriterionWithViewportAnchor(criterion, 1) },
                    )
                }
            }
        }
    }

    when (editingCriterion) {
        CrossServerComparisonCriterion.Hdr -> TypeOrderEditorDialog(
            title = strings.editHdrOrder,
            items = CrossServerHdrType.entries,
            initialOrder = state.preferences.hdrOrder,
            itemLabel = strings::hdrType,
            itemKey = CrossServerHdrType::name,
            strings = strings,
            onDismiss = { editingCriterion = null },
            onSave = { order ->
                onHdrOrderChanged(order)
                editingCriterion = null
            },
        )
        CrossServerComparisonCriterion.AudioCodec -> TypeOrderEditorDialog(
            title = strings.editAudioCodecOrder,
            items = CrossServerAudioCodec.entries,
            initialOrder = state.preferences.audioCodecOrder,
            itemLabel = strings::audioCodec,
            itemKey = CrossServerAudioCodec::name,
            strings = strings,
            onDismiss = { editingCriterion = null },
            onSave = { order ->
                onAudioCodecOrderChanged(order)
                editingCriterion = null
            },
        )
        else -> Unit
    }
}

@Composable
private fun AggregationSwitchRow(
    title: String,
    summary: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled) { onCheckedChange(!checked) }
            .padding(horizontal = spacingM, vertical = spacingS),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = summary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.width(spacingS))
        Switch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled)
    }
}

@Composable
private fun DetailedCriterionRow(
    index: Int,
    criterion: CrossServerComparisonCriterion,
    isFirst: Boolean,
    isLast: Boolean,
    enabled: Boolean,
    isDragging: Boolean,
    strings: AggregationSettingsStrings,
    customOrderLabels: List<String>,
    dragModifier: Modifier,
    onEdit: (() -> Unit)?,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
) {
    val contentColor = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = spacingM, vertical = spacingXS),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(spacingS),
    ) {
        Text(
            text = (index + 1).toString(),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.width(24.dp),
        )
        FlowRow(
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(spacingXS),
            verticalArrangement = Arrangement.spacedBy(spacingXS),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = strings.criterion(criterion),
                style = if (isDragging) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyLarge,
                color = contentColor,
            )
            customOrderLabels.forEach { label -> OrderSummaryTag(label = label, enabled = enabled) }
        }
        if (onEdit != null) {
            YanamixIconButton(
                onClick = onEdit,
                contentDescription = strings.editOrder,
                enabled = enabled,
            ) { Icon(Icons.Filled.Edit, contentDescription = null) }
        }
        YanamixIconButton(
            onClick = onMoveUp,
            contentDescription = strings.moveUp,
            enabled = enabled && !isFirst,
        ) { Icon(Icons.Filled.KeyboardArrowUp, contentDescription = null) }
        YanamixIconButton(
            onClick = onMoveDown,
            contentDescription = strings.moveDown,
            enabled = enabled && !isLast,
        ) { Icon(Icons.Filled.KeyboardArrowDown, contentDescription = null) }
        Icon(
            imageVector = Icons.Filled.DragHandle,
            contentDescription = null,
            tint = contentColor,
            modifier = dragModifier
                .size(24.dp)
                .semantics { contentDescription = strings.dragHandle },
        )
    }
}

@Composable
private fun OrderSummaryTag(
    label: String,
    enabled: Boolean,
) {
    Surface(
        shape = MaterialTheme.shapes.extraSmall,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = if (enabled) MaterialTheme.colorScheme.onSurfaceVariant
        else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = spacingXS, vertical = 2.dp),
        )
    }
}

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
    var draft by remember(title, initialOrder) { mutableStateOf(initialOrder.orEmpty()) }
    var orderedAreaBounds by remember { mutableStateOf<Rect?>(null) }
    var dividerBounds by remember { mutableStateOf<Rect?>(null) }
    var dragHostBounds by remember { mutableStateOf<Rect?>(null) }
    var dragSession by remember { mutableStateOf<TypeOrderDragSession<T>?>(null) }
    var releaseAnimation by remember { mutableStateOf<TypeOrderReleaseAnimation<T>?>(null) }
    var buttonAnimation by remember { mutableStateOf<TypeOrderButtonAnimation<T>?>(null) }
    var completedButtonAnimationItems by remember { mutableStateOf<Set<T>>(emptySet()) }
    var nextButtonAnimationId by remember { mutableStateOf(0L) }
    val orderedListState = rememberLazyListState()
    var pendingLeadingAnchorRequest by remember { mutableStateOf<TypeOrderLeadingAnchorRequest?>(null) }
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val autoScrollEdgePx = with(density) { 48.dp.toPx() }
    // Keep edge scrolling slow enough to place an item precisely: this is a per-frame
    // delta, so a larger value compounds rapidly while the pointer remains at an edge.
    val autoScrollMaxDeltaPx = with(density) { 4.dp.toPx() }
    val activeDrag = dragSession
    val previewDraft = activeDrag?.previewDraft() ?: draft
    val visibleDraft = activeDrag?.displayDraft() ?: draft
    var draggableBounds by remember {
        mutableStateOf<Map<TypeOrderDragSourceKey, TypeOrderDragSourceBounds>>(emptyMap())
    }
    val latestDraggableBounds by rememberUpdatedState(draggableBounds)
    val latestDragHostBounds by rememberUpdatedState(dragHostBounds)
    val latestDraft by rememberUpdatedState(draft)
    val remaining = items.filterNot(previewDraft::contains)
    val complete = previewDraft.isEmpty() || previewDraft.size == items.size

    fun applyDragState(
        nextDraft: List<T> = draft,
        nextSession: TypeOrderDragSession<T>? = dragSession,
    ) {
        val previousOrder = dragSession?.previewDraft() ?: draft
        val nextOrder = nextSession?.previewDraft() ?: nextDraft
        val leadingAnchorRequest = calculateTypeOrderLeadingAnchorRequest(
            previousFirstKey = previousOrder.firstOrNull()?.let(itemKey),
            nextFirstKey = nextOrder.firstOrNull()?.let(itemKey),
            firstVisibleItemIndex = orderedListState.firstVisibleItemIndex,
            firstVisibleItemScrollOffset = orderedListState.firstVisibleItemScrollOffset,
        )
        leadingAnchorRequest?.let { request ->
            // LazyColumn otherwise keeps the old first key at its pixel position when the
            // preview moves that key away from index 0. Request the same leading offset in
            // the next remeasure so the pointer-to-row coordinate system remains stable.
            orderedListState.requestScrollToItem(request.index, request.scrollOffset)
        }
        draft = nextDraft
        dragSession = nextSession
        // A fast pointer stream can deliver several updates before the post-commit effect
        // runs. A later update with no leading-key change must not erase the anchor created by
        // the first reorder; otherwise LazyColumn falls back to following the old stable key.
        leadingAnchorRequest?.let { request ->
            pendingLeadingAnchorRequest = request
        }
    }

    LaunchedEffect(pendingLeadingAnchorRequest) {
        val request = pendingLeadingAnchorRequest ?: return@LaunchedEffect
        // This effect runs after draft/dragSession has been committed and the LazyColumn has
        // received the new keyed content. Calling scrollToItem from the click callback races
        // that remeasure and is overwritten by key-based first-item maintenance.
        orderedListState.scrollToItem(request.index, request.scrollOffset)
        pendingLeadingAnchorRequest = null
    }

    fun calculateCurrentDisplacedItemGeometry(
        excludedItems: Set<T>,
        preferredReferenceItem: T? = null,
        preferredReferenceBounds: Rect? = null,
    ): Pair<Map<T, TypeOrderDisplacedItemGeometry>, Float?> {
        val committedVisibleSlots = orderedListState.layoutInfo.visibleItemsInfo
        val referenceSlot = preferredReferenceItem?.let { preferred ->
            committedVisibleSlots.firstOrNull { visibleItem -> visibleItem.key == itemKey(preferred) }
        } ?: committedVisibleSlots.firstOrNull { visibleItem ->
            draft.firstOrNull { candidate -> itemKey(candidate) == visibleItem.key }?.let { candidate ->
                latestDraggableBounds[
                    TypeOrderDragSourceKey(itemKey(candidate), fromList = true)
                ]?.contentBounds
            } != null
        }
        val referenceBounds = preferredReferenceBounds?.takeIf {
            referenceSlot?.key == preferredReferenceItem?.let(itemKey)
        } ?: referenceSlot?.let { visibleItem ->
            draft.firstOrNull { candidate -> itemKey(candidate) == visibleItem.key }
                ?.let { referenceItem ->
                    latestDraggableBounds[
                        TypeOrderDragSourceKey(itemKey(referenceItem), fromList = true)
                    ]?.contentBounds
                }
        }
        val slotExtentPx = referenceSlot?.takeIf { it.size > 0 }?.size?.toFloat()
        val geometry = if (referenceSlot != null && referenceBounds != null && slotExtentPx != null) {
            calculateTypeOrderDisplacedItemGeometry(
                draft = draft,
                excludedItems = excludedItems,
                referenceSlotIndex = referenceSlot.index,
                referenceBounds = referenceBounds,
                slotExtentPx = slotExtentPx,
            )
        } else {
            emptyMap()
        }
        return geometry to slotExtentPx
    }

    fun startDrag(item: T, fromList: Boolean, pointer: Offset, sourceBounds: Rect) {
        if (dragSession != null || releaseAnimation != null || buttonAnimation != null) return
        // Freeze the committed slot coordinate system before applyDragState publishes a
        // preview. Preview remeasurements are an output of the reorder and must never feed
        // back into the target calculation for the same pointer snapshot.
        val committedVisibleSlots = orderedListState.layoutInfo.visibleItemsInfo
        val referenceSlot = if (fromList) {
            committedVisibleSlots.firstOrNull { visibleItem -> visibleItem.key == itemKey(item) }
        } else {
            committedVisibleSlots.firstOrNull()
        }
        val slotGeometry = referenceSlot?.takeIf { it.size > 0 }?.let { visibleItem ->
            TypeOrderSlotGeometry(
                referenceSlotIndex = visibleItem.index,
                referenceCenterY = visibleItem.offset + visibleItem.size / 2f,
                slotExtentPx = visibleItem.size.toFloat(),
            )
        }
        val displacedItemGeometry = calculateCurrentDisplacedItemGeometry(
            excludedItems = setOf(item),
            preferredReferenceItem = item.takeIf { fromList },
            preferredReferenceBounds = sourceBounds.takeIf { fromList },
        ).first
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        applyDragState(
            nextSession = startTypeOrderDragSession(
                item = item,
                draft = draft,
                fromList = fromList,
                pointer = pointer,
                sourceBounds = sourceBounds,
                slotGeometry = slotGeometry,
                displacedItemGeometry = displacedItemGeometry,
            ),
        )
    }

    fun startButtonMove(fromIndex: Int, toIndex: Int) {
        if (dragSession != null || releaseAnimation != null || buttonAnimation != null) return
        val finalDraft = draft.moved(fromIndex, toIndex)
        val (geometry, slotExtentPx) = calculateCurrentDisplacedItemGeometry(excludedItems = emptySet())
        if (geometry.isEmpty() || slotExtentPx == null) {
            applyDragState(nextDraft = finalDraft)
            return
        }
        val animation = TypeOrderButtonAnimation(
            id = nextButtonAnimationId++,
            displacedItemGeometry = geometry,
            slotExtentPx = slotExtentPx,
        )
        completedButtonAnimationItems = emptySet()
        buttonAnimation = animation
        applyDragState(nextDraft = finalDraft)
    }

    fun updateDragPointer(pointer: Offset) {
        val current = dragSession ?: return
        val inside = isTypeOrderDragInUpperRegion(
            pointerY = pointer.y,
            dividerTop = dividerBounds?.top,
        )
        applyDragState(
            nextSession = current.copy(
                pointerInRoot = pointer,
                insideList = inside,
                autoScrollDelta = calculateTypeOrderAutoScrollDelta(
                    pointerY = pointer.y,
                    bounds = orderedAreaBounds,
                    edgePx = autoScrollEdgePx,
                    maxDeltaPx = autoScrollMaxDeltaPx,
                    enabled = inside,
                ),
                reorderPending = true,
            ),
        )
    }

    fun resolveDragPlacement(
        session: TypeOrderDragSession<T>,
    ): TypeOrderDragSession<T> {
        val pointer = session.pointerInRoot
        if (!session.insideList) {
            return session.copy(
                reorderPending = false,
            )
        }
        val orderedBounds = orderedAreaBounds
        val listTop = orderedBounds?.top ?: 0f
        val draggedCenterY = calculateTypeOrderDraggedCenterY(
            pointerY = pointer.y,
            anchorFractionY = session.anchorFraction.y,
            itemHeight = session.listItemHeightPx,
        )
        return resolveTypeOrderDragPlacement(
            session = session,
            draggedCenterY = draggedCenterY - listTop,
        )
    }

    LaunchedEffect(activeDrag?.item) {
        if (activeDrag == null) return@LaunchedEffect
        while (isActive) {
            withFrameNanos { }
            val current = dragSession ?: break
            if (current.reorderPending) {
                applyDragState(nextSession = resolveDragPlacement(current))
                continue
            }
            if (current.autoScrollDelta != 0f) {
                val consumedScroll = orderedListState.scrollBy(current.autoScrollDelta)
                val afterScroll = dragSession ?: break
                if (!afterScroll.reorderPending) {
                    applyDragState(
                        nextSession = resolveDragPlacement(
                            afterScroll.copy(
                                scrollDisplacementPx = afterScroll.scrollDisplacementPx + consumedScroll,
                            ),
                        ),
                    )
                }
            }
        }
    }

    fun finishDrag() {
        val current = dragSession ?: return
        // A short gesture can release before the next animation frame. Consume its latest
        // pointer snapshot synchronously so release speed cannot drop the final placement.
        val resolved = if (current.reorderPending) resolveDragPlacement(current) else current
        val release = createTypeOrderReleaseAnimation(resolved, commit = true)
        releaseAnimation = release
        applyDragState(nextDraft = release.finalDraft, nextSession = null)
    }

    fun cancelDrag() {
        val current = dragSession ?: return
        val release = createTypeOrderReleaseAnimation(current, commit = false)
        releaseAnimation = release
        applyDragState(nextDraft = release.finalDraft, nextSession = null)
    }

    fun completeReleaseAnimation() {
        releaseAnimation = null
    }
    val latestStartDrag by rememberUpdatedState<(T, Boolean, Offset, Rect) -> Unit> { item, fromList, pointer, bounds ->
        startDrag(item, fromList, pointer, bounds)
    }
    val latestUpdateDragPointer by rememberUpdatedState<(Offset) -> Unit>(::updateDragPointer)
    val latestFinishDrag by rememberUpdatedState<() -> Unit>(::finishDrag)
    val latestCancelDrag by rememberUpdatedState<() -> Unit>(::cancelDrag)

    YanamixDialog(
        title = title,
        onDismissRequest = onDismiss,
        confirmButton = {
            YanamixDialogActions(
                primaryText = strings.save,
                onPrimaryClick = { onSave(draft.takeIf { it.isNotEmpty() }) },
                dismissText = strings.cancel,
                onDismissClick = onDismiss,
                enabled = complete,
            )
        },
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .onGloballyPositioned { dragHostBounds = it.boundsInRoot() }
                // A single stable detector owns the whole drag lifecycle. Rows and tags only
                // publish their current root bounds; they never install competing detectors.
                // This keeps the gesture alive while a source changes between card/tag form or
                // a LazyColumn row is moved/recycled.
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(
                            requireUnconsumed = false,
                            pass = PointerEventPass.Initial,
                        )
                        val hostBounds = latestDragHostBounds ?: return@awaitEachGesture
                        val downInRoot = hostBounds.topLeft + down.position
                        val draftAtDown = latestDraft
                        val sourceKey = resolveTypeOrderDragSource(
                            pointer = downInRoot,
                            draftKeys = draftAtDown.mapTo(mutableSetOf(), itemKey),
                            sourceBounds = latestDraggableBounds,
                        )
                            ?: return@awaitEachGesture
                        val sourceBounds = latestDraggableBounds[sourceKey]
                            ?: return@awaitEachGesture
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
                                        sourceBounds.contentBounds,
                                    )
                                }
                                change.consume()
                                latestUpdateDragPointer(pointerInRoot)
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
                        TextButton(onClick = { applyDragState(nextDraft = emptyList()) }) { Text(strings.useDefault) }
                    }
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 260.dp)
                        .onGloballyPositioned { orderedAreaBounds = it.boundsInRoot() },
                ) {
                    if (visibleDraft.isEmpty()) {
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
                            itemsIndexed(visibleDraft, key = { _, item -> itemKey(item) }) { index, item ->
                                val isDraggedPlaceholder = activeDrag?.item == item
                                val isSettlingPlaceholder = releaseAnimation?.item == item
                                val hasDisplacementOverlay = activeDrag?.displacedItemGeometry?.containsKey(item) == true ||
                                    releaseAnimation?.displacedItemGeometry?.containsKey(item) == true ||
                                    buttonAnimation?.displacedItemGeometry?.containsKey(item) == true
                                TypeOrderListRow(
                                    modifier = Modifier,
                                    index = index,
                                    label = itemLabel(item),
                                    isFirst = index == 0,
                                    isLast = index == visibleDraft.lastIndex,
                                    isDragging = isDraggedPlaceholder,
                                    strings = strings,
                                    hidden = isDraggedPlaceholder || isSettlingPlaceholder || hasDisplacementOverlay,
                                    settling = isSettlingPlaceholder,
                                    onMoveUp = {
                                        if (draft.contains(item)) {
                                            startButtonMove(index, index - 1)
                                        }
                                    },
                                    onMoveDown = {
                                        if (draft.contains(item)) {
                                            startButtonMove(index, index + 1)
                                        }
                                    },
                                    onRemove = {
                                        if (activeDrag == null && draft.contains(item)) {
                                            applyDragState(nextDraft = draft - item)
                                        }
                                    },
                                    onDragSourceBoundsChanged = { bounds ->
                                        draggableBounds = draggableBounds + (
                                        TypeOrderDragSourceKey(itemKey(item), fromList = true) to bounds
                                        )
                                    },
                                )
                            }
                        }
                    }
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = spacingXS, bottom = spacingS),
                ) {
                    HorizontalDivider(
                        Modifier.onGloballyPositioned { dividerBounds = it.boundsInRoot() },
                    )
                }
                Text(
                    strings.availableTypes,
                    style = MaterialTheme.typography.titleSmall,
                )
                FlowRow(
                    modifier = Modifier.fillMaxWidth().padding(top = spacingXS),
                    horizontalArrangement = Arrangement.spacedBy(spacingXS),
                    verticalArrangement = Arrangement.spacedBy(spacingXS),
                ) {
                    remaining.forEach { item ->
                        DraggableTypeTag(
                            label = itemLabel(item),
                            hidden = activeDrag?.item == item || releaseAnimation?.item == item,
                            settling = releaseAnimation?.item == item,
                            onAdd = {
                                if (!draft.contains(item)) {
                                    applyDragState(nextDraft = draft + item)
                                }
                            },
                            onBoundsChanged = { bounds ->
                                draggableBounds = draggableBounds + (
                                    TypeOrderDragSourceKey(itemKey(item), fromList = false) to
                                        TypeOrderDragSourceBounds(
                                            hitBounds = bounds,
                                            contentBounds = bounds,
                                        )
                                )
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
                if (!complete) {
                    Text(
                        text = strings.incompleteOrder,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(top = spacingS),
                    )
                }
            }

            val displacementGeometry = activeDrag?.displacedItemGeometry
                ?: releaseAnimation?.displacedItemGeometry
                ?: buttonAnimation?.displacedItemGeometry
                ?: emptyMap()
            val displacementSlotExtentPx = activeDrag?.slotGeometry?.slotExtentPx
                ?: releaseAnimation?.slotExtentPx
                ?: buttonAnimation?.slotExtentPx
            val displacementScrollPx = activeDrag?.scrollDisplacementPx
                ?: releaseAnimation?.scrollDisplacementPx
                ?: 0f
            val displacementViewportBounds = orderedAreaBounds
            if (displacementSlotExtentPx != null && displacementViewportBounds != null) {
                val hostTopLeft = dragHostBounds?.topLeft ?: Offset.Zero
                Box(
                    modifier = Modifier
                        .offset {
                            IntOffset(
                                x = (displacementViewportBounds.left - hostTopLeft.x).roundToInt(),
                                y = (displacementViewportBounds.top - hostTopLeft.y).roundToInt(),
                            )
                        }
                        .size(
                            width = with(density) { displacementViewportBounds.width.toDp() },
                            height = with(density) { displacementViewportBounds.height.toDp() },
                        )
                        .clipToBounds()
                        .zIndex(10f),
                ) {
                    visibleDraft.forEachIndexed { index, item ->
                        val geometry = displacementGeometry[item] ?: return@forEachIndexed
                        key(itemKey(item)) {
                            TypeOrderDisplacementOverlay(
                                modifier = Modifier.matchParentSize(),
                                hostTopLeft = displacementViewportBounds.topLeft,
                                geometry = geometry,
                                slotExtentPx = displacementSlotExtentPx,
                                scrollDisplacementPx = displacementScrollPx,
                                targetIndex = index,
                                label = itemLabel(item),
                                isFirst = index == 0,
                                isLast = index == visibleDraft.lastIndex,
                                strings = strings,
                                onSettled = buttonAnimation?.let { animation ->
                                    {
                                        if (buttonAnimation?.id == animation.id) {
                                            val completed = completedButtonAnimationItems + item
                                            completedButtonAnimationItems = completed
                                            if (completed.containsAll(animation.displacedItemGeometry.keys)) {
                                                buttonAnimation = null
                                                completedButtonAnimationItems = emptySet()
                                            }
                                        }
                                    }
                                },
                            )
                        }
                    }
                }
            }

            val drag = activeDrag
            val release = releaseAnimation
            if (drag != null || release != null) {
                val hostTopLeft = dragHostBounds?.topLeft ?: Offset.Zero
                val overlayItem = drag?.item ?: release!!.item
                val insideList = drag?.insideList ?: release!!.insideList
                val insertionIndex = drag?.insertionIndex ?: release!!.insertionIndex
                val anchorFraction = drag?.anchorFraction ?: release!!.anchorFraction
                val targetPointerRoot = release?.let { settling ->
                    resolveTypeOrderReleaseTargetBounds(
                        itemKey = itemKey(settling.item),
                        insideList = settling.insideList,
                        insertionIndex = settling.insertionIndex,
                        sourceBounds = draggableBounds,
                    )?.let { targetBounds ->
                        calculateTypeOrderReleaseTargetPointer(targetBounds, settling.anchorFraction)
                    }
                }
                val rawPointerRoot = drag?.pointerInRoot ?: release!!.pointerInRoot
                val overlayScale by animateFloatAsState(
                    targetValue = if (drag != null) TypeOrderDraggedScale else 1f,
                    animationSpec = TypeOrderDragScaleAnimation,
                    label = "type-order-drag-scale",
                )
                val animatedPointerRoot by animateOffsetAsState(
                    targetValue = targetPointerRoot ?: rawPointerRoot,
                    animationSpec = when {
                        drag != null -> snap()
                        targetPointerRoot != null -> TypeOrderDragReturnAnimation
                        else -> snap()
                    },
                    finishedListener = {
                        if (releaseAnimation != null && targetPointerRoot != null) {
                            completeReleaseAnimation()
                        }
                    },
                    label = "type-order-drag-pointer",
                )
                val overlayWidth = orderedAreaBounds?.width?.let {
                    with(density) { it.toDp() - spacingS * 2 }
                }
                TypeOrderDragOverlayHost(
                    modifier = Modifier.matchParentSize().zIndex(20f),
                    pointer = animatedPointerRoot - hostTopLeft,
                    anchorFraction = anchorFraction,
                ) {
                    TypeOrderDragOverlay(
                        modifier = if (insideList && overlayWidth != null) {
                            Modifier.width(overlayWidth)
                        } else {
                            Modifier
                        },
                        label = itemLabel(overlayItem),
                        index = (insertionIndex + 1).coerceAtLeast(1),
                        insideList = insideList,
                        anchorFraction = anchorFraction,
                        scale = overlayScale,
                        strings = strings,
                    )
                }
            }
        }
    }
}

@Composable
private fun TypeOrderDragOverlayHost(
    modifier: Modifier,
    pointer: Offset,
    anchorFraction: Offset,
    content: @Composable () -> Unit,
) {
    Layout(
        modifier = modifier,
        content = content,
    ) { measurables, constraints ->
        val placeable = measurables.single().measure(
            constraints.copy(minWidth = 0, minHeight = 0),
        )
        layout(constraints.maxWidth, constraints.maxHeight) {
            placeable.placeRelative(
                x = (pointer.x - anchorFraction.x * placeable.width).roundToInt(),
                y = (pointer.y - anchorFraction.y * placeable.height).roundToInt(),
            )
        }
    }
}

@Composable
private fun TypeOrderDisplacementOverlay(
    modifier: Modifier,
    hostTopLeft: Offset,
    geometry: TypeOrderDisplacedItemGeometry,
    slotExtentPx: Float,
    scrollDisplacementPx: Float,
    targetIndex: Int,
    label: String,
    isFirst: Boolean,
    isLast: Boolean,
    strings: AggregationSettingsStrings,
    onSettled: (() -> Unit)? = null,
) {
    val targetTop = geometry.startBounds.top +
        (targetIndex - geometry.startIndex) * slotExtentPx
    val animatedTop = remember(geometry, slotExtentPx) { Animatable(geometry.startBounds.top) }
    LaunchedEffect(targetTop) {
        animatedTop.animateTo(targetTop, TypeOrderDisplacementAnimation)
        onSettled?.invoke()
    }
    val density = LocalDensity.current
    Layout(
        modifier = modifier,
        content = {
            TypeOrderDisplacedRowOverlay(
                modifier = Modifier.width(with(density) { geometry.startBounds.width.toDp() }),
                index = targetIndex,
                label = label,
                isFirst = isFirst,
                isLast = isLast,
                strings = strings,
            )
        },
    ) { measurables, constraints ->
        val placeable = measurables.single().measure(
            constraints.copy(minWidth = 0, minHeight = 0),
        )
        layout(constraints.maxWidth, constraints.maxHeight) {
            placeable.placeRelative(
                x = (geometry.startBounds.left - hostTopLeft.x).roundToInt(),
                y = (animatedTop.value - scrollDisplacementPx - hostTopLeft.y).roundToInt(),
            )
        }
    }
}

@Composable
private fun TypeOrderDisplacedRowOverlay(
    modifier: Modifier,
    index: Int,
    label: String,
    isFirst: Boolean,
    isLast: Boolean,
    strings: AggregationSettingsStrings,
) {
    Surface(
        modifier = modifier,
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
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            TypeOrderDragOverlayIconSlot(modifier = Modifier.size(48.dp).alpha(if (isFirst) 0.38f else 1f)) {
                Icon(Icons.Filled.KeyboardArrowUp, contentDescription = null)
            }
            TypeOrderDragOverlayIconSlot(modifier = Modifier.size(48.dp).alpha(if (isLast) 0.38f else 1f)) {
                Icon(Icons.Filled.KeyboardArrowDown, contentDescription = null)
            }
            TypeOrderDragOverlayIconSlot {
                Icon(Icons.Filled.Close, contentDescription = null)
            }
            TypeOrderDragOverlayIconSlot(modifier = Modifier.size(24.dp)) {
                Icon(
                    Icons.Filled.DragHandle,
                    contentDescription = strings.dragHandle,
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

@Composable
private fun TypeOrderDragOverlay(
    modifier: Modifier,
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
            modifier = scaledModifier,
            // Keep the lifted card's outer geometry identical to TypeOrderListRow. The
            // scale/color changes communicate drag state; the shape and row height must not.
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
                    modifier = Modifier.width(24.dp),
                )
                Text(
                    text = label,
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
                TypeOrderDragOverlayIconSlot {
                    Icon(Icons.Filled.KeyboardArrowUp, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                TypeOrderDragOverlayIconSlot {
                    Icon(Icons.Filled.KeyboardArrowDown, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                TypeOrderDragOverlayIconSlot {
                    Icon(Icons.Filled.Close, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                TypeOrderDragOverlayIconSlot(modifier = Modifier.size(24.dp)) {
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
            modifier = scaledModifier,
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
private fun TypeOrderDragOverlayIconSlot(
    modifier: Modifier = Modifier.size(48.dp),
    content: @Composable () -> Unit,
) {
    // Material3 IconButton uses a 48.dp layout slot. The overlay is visual-only, so use a
    // non-interactive slot with the same measurement instead of placing a clickable button.
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        content()
    }
}

@Composable
private fun TypeOrderListRow(
    modifier: Modifier,
    index: Int,
    label: String,
    isFirst: Boolean,
    isLast: Boolean,
    isDragging: Boolean,
    strings: AggregationSettingsStrings,
    hidden: Boolean,
    settling: Boolean,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onRemove: () -> Unit,
    onDragSourceBoundsChanged: (TypeOrderDragSourceBounds) -> Unit,
) {
    var rowBounds by remember { mutableStateOf<Rect?>(null) }
    var dragHandleBounds by remember { mutableStateOf<Rect?>(null) }
    var publishedBounds by remember { mutableStateOf<TypeOrderDragSourceBounds?>(null) }

    fun publishDragSourceBounds() {
        val row = rowBounds ?: return
        val handle = dragHandleBounds ?: return
        val next = TypeOrderDragSourceBounds(
            hitBounds = handle,
            contentBounds = row,
            slotIndex = index,
        )
        if (publishedBounds != next) {
            publishedBounds = next
            onDragSourceBoundsChanged(next)
        }
    }

    LaunchedEffect(index, settling, rowBounds, dragHandleBounds) {
        publishDragSourceBounds()
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = spacingS, vertical = spacingXS)
            .alpha(if (hidden) 0f else 1f)
            .then(if (hidden) Modifier.clearAndSetSemantics { } else Modifier)
            .onGloballyPositioned {
                rowBounds = it.boundsInRoot()
                publishDragSourceBounds()
            },
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shadowElevation = if (isDragging) 5.dp else 1.dp,
        border = BorderStroke(
            width = 1.dp,
            color = if (isDragging) {
                MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)
            } else {
                MaterialTheme.colorScheme.outlineVariant
            },
        ),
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
            Text(
                text = label,
                style = if (isDragging) MaterialTheme.typography.titleSmall else MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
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
                    .onGloballyPositioned { coordinates ->
                        dragHandleBounds = coordinates.boundsInRoot()
                        publishDragSourceBounds()
                    }
                    .semantics { contentDescription = strings.dragHandle },
                tint = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

@Composable
private fun DraggableTypeTag(
    label: String,
    hidden: Boolean,
    settling: Boolean,
    onAdd: () -> Unit,
    onBoundsChanged: (Rect) -> Unit,
    dragContentDescription: String,
) {
    var tagBounds by remember { mutableStateOf<Rect?>(null) }

    LaunchedEffect(settling, tagBounds) {
        tagBounds?.let(onBoundsChanged)
    }

    Surface(
        modifier = Modifier
            .alpha(if (hidden) 0f else 1f)
            .onGloballyPositioned {
                tagBounds = it.boundsInRoot()
                tagBounds?.let(onBoundsChanged)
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

private fun criterionKey(criterion: CrossServerComparisonCriterion): String = "criterion-${criterion.name}"

private fun <T> List<T>.moved(fromIndex: Int, toIndex: Int): List<T> = toMutableList().apply {
    add(toIndex, removeAt(fromIndex))
}

internal data class TypeOrderDragSourceKey(
    val itemKey: String,
    val fromList: Boolean,
)

internal data class TypeOrderDragSourceBounds(
    val hitBounds: Rect,
    val contentBounds: Rect,
    val slotIndex: Int? = null,
)

internal data class TypeOrderDisplacedItemGeometry(
    val startIndex: Int,
    val startBounds: Rect,
)

internal fun <T> calculateTypeOrderDisplacedItemGeometry(
    draft: List<T>,
    excludedItems: Set<T>,
    referenceSlotIndex: Int,
    referenceBounds: Rect,
    slotExtentPx: Float,
): Map<T, TypeOrderDisplacedItemGeometry> = draft.mapIndexedNotNull { index, item ->
    if (item in excludedItems) return@mapIndexedNotNull null
    val top = referenceBounds.top + (index - referenceSlotIndex) * slotExtentPx
    item to TypeOrderDisplacedItemGeometry(
        startIndex = index,
        startBounds = Rect(
            left = referenceBounds.left,
            top = top,
            right = referenceBounds.right,
            bottom = top + referenceBounds.height,
        ),
    )
}.toMap()

internal data class TypeOrderButtonAnimation<T>(
    val id: Long,
    val displacedItemGeometry: Map<T, TypeOrderDisplacedItemGeometry>,
    val slotExtentPx: Float,
)

internal data class TypeOrderReleaseAnimation<T>(
    val item: T,
    val finalDraft: List<T>,
    val insideList: Boolean,
    val insertionIndex: Int,
    val pointerInRoot: Offset,
    val anchorFraction: Offset,
    val displacedItemGeometry: Map<T, TypeOrderDisplacedItemGeometry>,
    val slotExtentPx: Float?,
    val scrollDisplacementPx: Float,
)

internal fun <T> createTypeOrderReleaseAnimation(
    session: TypeOrderDragSession<T>,
    commit: Boolean,
): TypeOrderReleaseAnimation<T> {
    val finalDraft = if (commit) session.previewDraft() else session.startDraft
    val insideList = if (commit) session.insideList else finalDraft.contains(session.item)
    val insertionIndex = if (insideList) {
        finalDraft.indexOf(session.item).coerceAtLeast(0)
    } else {
        session.insertionIndex.coerceIn(0, finalDraft.size)
    }
    return TypeOrderReleaseAnimation(
        item = session.item,
        finalDraft = finalDraft,
        insideList = insideList,
        insertionIndex = insertionIndex,
        pointerInRoot = session.pointerInRoot,
        anchorFraction = session.anchorFraction,
        displacedItemGeometry = session.displacedItemGeometry,
        slotExtentPx = session.slotGeometry?.slotExtentPx,
        scrollDisplacementPx = session.scrollDisplacementPx,
    )
}

internal fun resolveTypeOrderReleaseTargetBounds(
    itemKey: String,
    insideList: Boolean,
    insertionIndex: Int,
    sourceBounds: Map<TypeOrderDragSourceKey, TypeOrderDragSourceBounds>,
): Rect? = sourceBounds.entries.firstOrNull { (source, bounds) ->
    source.itemKey == itemKey && if (insideList) {
        source.fromList && bounds.slotIndex == insertionIndex
    } else {
        !source.fromList
    }
}?.value?.contentBounds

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

internal data class TypeOrderDragSession<T>(
    val item: T,
    val startDraft: List<T>,
    val baseDraft: List<T>,
    val baseSlotIndices: List<Int>,
    val slotGeometry: TypeOrderSlotGeometry?,
    val insideList: Boolean,
    val insertionIndex: Int,
    val pointerInRoot: Offset,
    val anchorFraction: Offset,
    val listItemHeightPx: Float,
    val scrollDisplacementPx: Float,
    val autoScrollDelta: Float,
    val reorderPending: Boolean,
    val displacedItemGeometry: Map<T, TypeOrderDisplacedItemGeometry>,
)

internal fun <T> startTypeOrderDragSession(
    item: T,
    draft: List<T>,
    fromList: Boolean,
    pointer: Offset,
    sourceBounds: Rect,
    slotGeometry: TypeOrderSlotGeometry? = null,
    displacedItemGeometry: Map<T, TypeOrderDisplacedItemGeometry> = emptyMap(),
): TypeOrderDragSession<T> {
    val originalIndex = draft.indexOf(item)
    val baseDraft = if (originalIndex >= 0) {
        draft.toMutableList().apply { removeAt(originalIndex) }
    } else {
        draft
    }
    val baseSlotIndices = draft.indices.filter { index -> index != originalIndex }
    val insertionIndex = if (fromList && originalIndex >= 0) {
        originalIndex
    } else {
        baseDraft.size
    }
    return TypeOrderDragSession(
        item = item,
        startDraft = draft,
        baseDraft = baseDraft,
        baseSlotIndices = baseSlotIndices,
        slotGeometry = slotGeometry,
        insideList = fromList,
        insertionIndex = insertionIndex.coerceIn(0, baseDraft.size),
        pointerInRoot = pointer,
        anchorFraction = Offset(
            x = ((pointer.x - sourceBounds.left) / sourceBounds.width).coerceIn(0f, 1f),
            y = ((pointer.y - sourceBounds.top) / sourceBounds.height).coerceIn(0f, 1f),
        ),
        listItemHeightPx = sourceBounds.height,
        scrollDisplacementPx = 0f,
        autoScrollDelta = 0f,
        reorderPending = false,
        displacedItemGeometry = displacedItemGeometry,
    )
}

internal fun <T> TypeOrderDragSession<T>.previewDraft(): List<T> =
    if (insideList) baseDraft.insertAt(insertionIndex, item) else baseDraft

internal fun <T> TypeOrderDragSession<T>.displayDraft(): List<T> =
    previewDraft()

private fun <T> List<T>.insertAt(index: Int, item: T): List<T> = toMutableList().apply {
    add(index.coerceIn(0, size), item)
}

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

internal data class TypeOrderSlotGeometry(
    val referenceSlotIndex: Int,
    val referenceCenterY: Float,
    val slotExtentPx: Float,
)

internal data class TypeOrderLeadingAnchorRequest(
    val index: Int,
    val scrollOffset: Int,
)

internal fun calculateDetailedCriteriaAnchorRequest(
    previousOrder: List<CrossServerComparisonCriterion>,
    nextOrder: List<CrossServerComparisonCriterion>,
    firstVisibleItemIndex: Int,
    firstVisibleItemScrollOffset: Int,
): TypeOrderLeadingAnchorRequest? = if (previousOrder != nextOrder) {
    TypeOrderLeadingAnchorRequest(
        index = firstVisibleItemIndex,
        scrollOffset = firstVisibleItemScrollOffset,
    )
} else null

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

internal fun calculateTypeOrderInsertionIndex(
    draggedCenterY: Float,
    baseSlotIndices: List<Int>,
    slotGeometry: TypeOrderSlotGeometry?,
    scrollDisplacementPx: Float,
    fallbackIndex: Int,
): Int {
    if (baseSlotIndices.isEmpty()) return 0
    val geometry = slotGeometry ?: return fallbackIndex.coerceIn(0, baseSlotIndices.size)
    return baseSlotIndices.count { stableSlotIndex ->
        val slotCenterY = geometry.referenceCenterY +
            (stableSlotIndex - geometry.referenceSlotIndex) * geometry.slotExtentPx -
            scrollDisplacementPx
        draggedCenterY > slotCenterY
    }.coerceIn(0, baseSlotIndices.size)
}

internal fun <T> resolveTypeOrderDragPlacement(
    session: TypeOrderDragSession<T>,
    draggedCenterY: Float,
): TypeOrderDragSession<T> = if (!session.insideList) {
    session.copy(reorderPending = false)
} else {
    session.copy(
        insertionIndex = calculateTypeOrderInsertionIndex(
            draggedCenterY = draggedCenterY,
            baseSlotIndices = session.baseSlotIndices,
            slotGeometry = session.slotGeometry,
            scrollDisplacementPx = session.scrollDisplacementPx,
            fallbackIndex = session.insertionIndex,
        ),
        reorderPending = false,
    )
}

internal fun calculateTypeOrderDraggedCenterY(
    pointerY: Float,
    anchorFractionY: Float,
    itemHeight: Float,
): Float = pointerY + (0.5f - anchorFractionY) * itemHeight

internal data class AggregationSettingsStrings(
    val title: String,
    val aggregationMode: String,
    val aggregationSummary: String,
    val automaticRecommendation: String,
    val automaticRecommendationSummary: String,
    val strategy: String,
    val basic: String,
    val detailed: String,
    val basicPreset: String,
    val videoQuality: String,
    val directPlayback: String,
    val audioQuality: String,
    val videoQualitySummary: String,
    val directPlaybackSummary: String,
    val audioQualitySummary: String,
    val detailedOrder: String,
    val detailedOrderSummary: String,
    val reset: String,
    val moveUp: String,
    val moveDown: String,
    val dragHandle: String,
    val editOrder: String,
    val editHdrOrder: String,
    val editAudioCodecOrder: String,
    val save: String,
    val cancel: String,
    val typeOrderDescription: String,
    val orderedTypes: String,
    val useDefault: String,
    val dropHint: String,
    val availableTypes: String,
    val allTypesOrdered: String,
    val incompleteOrder: String,
    val removeType: String,
    val dragType: String,
    val saveFailed: String,
    val dismiss: String,
    val criteria: Map<CrossServerComparisonCriterion, String>,
    val hdrTypes: Map<CrossServerHdrType, String>,
    val audioCodecs: Map<CrossServerAudioCodec, String>,
) {
    fun mode(mode: CrossServerRecommendationMode): String = if (mode == CrossServerRecommendationMode.Basic) basic else detailed
    fun preset(preset: CrossServerRecommendationPreset): String = when (preset) {
        CrossServerRecommendationPreset.VideoQuality -> videoQuality
        CrossServerRecommendationPreset.DirectPlayback -> directPlayback
        CrossServerRecommendationPreset.AudioQuality -> audioQuality
    }
    fun presetSummary(preset: CrossServerRecommendationPreset): String = when (preset) {
        CrossServerRecommendationPreset.VideoQuality -> videoQualitySummary
        CrossServerRecommendationPreset.DirectPlayback -> directPlaybackSummary
        CrossServerRecommendationPreset.AudioQuality -> audioQualitySummary
    }
    fun criterion(criterion: CrossServerComparisonCriterion): String = criteria.getValue(criterion)
    fun hdrType(type: CrossServerHdrType): String = hdrTypes.getValue(type)
    fun audioCodec(codec: CrossServerAudioCodec): String = audioCodecs.getValue(codec)
}

internal fun aggregationSettingsStrings(): AggregationSettingsStrings =
    when (AppLanguageSettings.lockedDisplayLanguage) {
        AppDisplayLanguage.SimplifiedChinese -> AggregationSettingsStrings(
            title = "聚合与优选",
            aggregationMode = "聚合模式",
            aggregationSummary = "跨已标记服务器聚合搜索、收藏、继续观看与详情来源",
            automaticRecommendation = "自动优选服务器",
            automaticRecommendationSummary = "在每台服务器内部选出最佳版本后，推荐综合质量最优的服务器",
            strategy = "服务器间优选策略",
            basic = "基础模式",
            detailed = "详细模式",
            basicPreset = "基础预设",
            videoQuality = "画质优先",
            directPlayback = "直放优先",
            audioQuality = "音频优先",
            videoQualitySummary = "分辨率、HDR、帧率与视频码率优先",
            directPlaybackSummary = "优先无需转码，再比较画面与音频质量",
            audioQualitySummary = "音频编码、声道与码率优先",
            detailedOrder = "详细比较顺序",
            detailedOrderSummary = "拖动或使用上下按钮调整服务器间比较优先级",
            reset = "恢复默认",
            moveUp = "上移",
            moveDown = "下移",
            dragHandle = "拖动手柄调整顺序",
            editOrder = "编辑类型顺序",
            editHdrOrder = "编辑 HDR 类型顺序",
            editAudioCodecOrder = "编辑音频编码顺序",
            save = "保存",
            cancel = "取消",
            typeOrderDescription = "空列表使用默认等级；开始自定义后，必须将下方全部标签加入并排列完成。",
            orderedTypes = "自定义顺序",
            useDefault = "使用默认",
            dropHint = "将下方标签拖到此处，或点击标签加入",
            availableTypes = "待排列标签",
            allTypesOrdered = "全部类型已加入列表",
            incompleteOrder = "必须排列全部类型后才能保存",
            removeType = "移回待排列标签",
            dragType = "拖动标签到自定义顺序列表",
            saveFailed = "设置保存失败",
            dismiss = "关闭",
            criteria = mapOf(
                CrossServerComparisonCriterion.Delivery to "播放方式",
                CrossServerComparisonCriterion.Resolution to "分辨率",
                CrossServerComparisonCriterion.Hdr to "HDR",
                CrossServerComparisonCriterion.FrameRate to "帧率",
                CrossServerComparisonCriterion.VideoBitrate to "视频码率",
                CrossServerComparisonCriterion.AudioCodec to "音频编码",
                CrossServerComparisonCriterion.AudioChannels to "音频声道",
                CrossServerComparisonCriterion.AudioBitrate to "音频码率",
            ),
            hdrTypes = mapOf(
                CrossServerHdrType.DolbyVision to "Dolby Vision",
                CrossServerHdrType.Hdr10Plus to "HDR10+",
                CrossServerHdrType.Hdr10 to "HDR10",
                CrossServerHdrType.Hlg to "HLG",
                CrossServerHdrType.Hdr to "HDR",
                CrossServerHdrType.Sdr to "SDR",
            ),
            audioCodecs = mapOf(
                CrossServerAudioCodec.TrueHd to "TrueHD",
                CrossServerAudioCodec.Flac to "FLAC",
                CrossServerAudioCodec.Alac to "ALAC",
                CrossServerAudioCodec.Pcm to "PCM",
                CrossServerAudioCodec.Mlp to "MLP",
                CrossServerAudioCodec.DtsHdMaster to "DTS-HD MA",
                CrossServerAudioCodec.EAc3 to "E-AC-3",
                CrossServerAudioCodec.Aac to "AAC",
                CrossServerAudioCodec.Opus to "Opus",
                CrossServerAudioCodec.DtsHdHra to "DTS-HD HRA",
                CrossServerAudioCodec.DtsCore to "DTS Core",
                CrossServerAudioCodec.Vorbis to "Vorbis",
                CrossServerAudioCodec.Ac3 to "AC-3",
                CrossServerAudioCodec.Mp3 to "MP3",
                CrossServerAudioCodec.MpegAudio to "MPEG Audio",
            ),
        )
        else -> AggregationSettingsStrings(
            title = "Aggregation & recommendation",
            aggregationMode = "Aggregation mode",
            aggregationSummary = "Aggregate search, favorites, continue watching, and detail sources across marked servers",
            automaticRecommendation = "Automatic server recommendation",
            automaticRecommendationSummary = "Recommend the strongest server after selecting each server's best version",
            strategy = "Server comparison strategy",
            basic = "Basic",
            detailed = "Detailed",
            basicPreset = "Basic preset",
            videoQuality = "Video quality",
            directPlayback = "Direct playback",
            audioQuality = "Audio quality",
            videoQualitySummary = "Prioritize resolution, HDR, frame rate, and video bitrate",
            directPlaybackSummary = "Prioritize direct playback, then video and audio quality",
            audioQualitySummary = "Prioritize audio codec, channels, and bitrate",
            detailedOrder = "Detailed comparison order",
            detailedOrderSummary = "Drag or use the arrow buttons to reorder server comparison priorities",
            reset = "Reset",
            moveUp = "Move up",
            moveDown = "Move down",
            dragHandle = "Drag the handle to reorder",
            editOrder = "Edit type order",
            editHdrOrder = "Edit HDR type order",
            editAudioCodecOrder = "Edit audio codec order",
            save = "Save",
            cancel = "Cancel",
            typeOrderDescription = "An empty list uses the default tiers. Once customized, every tag below must be added and ordered.",
            orderedTypes = "Custom order",
            useDefault = "Use default",
            dropHint = "Drag tags here, or click a tag to add it",
            availableTypes = "Tags to order",
            allTypesOrdered = "All types are in the list",
            incompleteOrder = "Order every type before saving",
            removeType = "Return to unordered tags",
            dragType = "Drag the tag into the custom order list",
            saveFailed = "Failed to save settings",
            dismiss = "Dismiss",
            criteria = mapOf(
                CrossServerComparisonCriterion.Delivery to "Delivery",
                CrossServerComparisonCriterion.Resolution to "Resolution",
                CrossServerComparisonCriterion.Hdr to "HDR",
                CrossServerComparisonCriterion.FrameRate to "Frame rate",
                CrossServerComparisonCriterion.VideoBitrate to "Video bitrate",
                CrossServerComparisonCriterion.AudioCodec to "Audio codec",
                CrossServerComparisonCriterion.AudioChannels to "Audio channels",
                CrossServerComparisonCriterion.AudioBitrate to "Audio bitrate",
            ),
            hdrTypes = mapOf(
                CrossServerHdrType.DolbyVision to "Dolby Vision",
                CrossServerHdrType.Hdr10Plus to "HDR10+",
                CrossServerHdrType.Hdr10 to "HDR10",
                CrossServerHdrType.Hlg to "HLG",
                CrossServerHdrType.Hdr to "HDR",
                CrossServerHdrType.Sdr to "SDR",
            ),
            audioCodecs = mapOf(
                CrossServerAudioCodec.TrueHd to "TrueHD",
                CrossServerAudioCodec.Flac to "FLAC",
                CrossServerAudioCodec.Alac to "ALAC",
                CrossServerAudioCodec.Pcm to "PCM",
                CrossServerAudioCodec.Mlp to "MLP",
                CrossServerAudioCodec.DtsHdMaster to "DTS-HD MA",
                CrossServerAudioCodec.EAc3 to "E-AC-3",
                CrossServerAudioCodec.Aac to "AAC",
                CrossServerAudioCodec.Opus to "Opus",
                CrossServerAudioCodec.DtsHdHra to "DTS-HD HRA",
                CrossServerAudioCodec.DtsCore to "DTS Core",
                CrossServerAudioCodec.Vorbis to "Vorbis",
                CrossServerAudioCodec.Ac3 to "AC-3",
                CrossServerAudioCodec.Mp3 to "MP3",
                CrossServerAudioCodec.MpegAudio to "MPEG Audio",
            ),
        )
    }
