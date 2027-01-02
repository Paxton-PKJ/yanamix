package me.paxton.yanamix.feature.servermanagement

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateOffsetAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ContextualFlowRow
import androidx.compose.foundation.layout.ContextualFlowRowOverflow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import me.paxton.yanamix.ui.foundation.shortcut.desktopTextInputShortcutGuard
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import me.paxton.yanamix.ui.foundation.component.AppSnackbarMessage
import me.paxton.yanamix.ui.foundation.component.AppSnackbarSeverity
import me.paxton.yanamix.ui.foundation.component.LocalAppSnackbarManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlin.math.roundToInt
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.ui.foundation.component.YanamixDialog
import me.paxton.yanamix.ui.foundation.component.YanamixDialogActions
import me.paxton.yanamix.ui.foundation.component.YanamixDropdownMenu
import me.paxton.yanamix.ui.foundation.component.YanamixDropdownMenuItem
import me.paxton.yanamix.ui.foundation.component.YanamixIconButton
import me.paxton.yanamix.ui.foundation.component.moved
import me.paxton.yanamix.ui.foundation.component.reorderableAccessibilityActions
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.appStringResource

private const val TagEditorDraggingScale = 1.06f

private val TagEditorHorizontalPadding = 12.dp
private val TagEditorVerticalPadding = 8.dp
private val TagEditorRemoveButtonSize = 32.dp
private val TagEditorRemoveIconSize = 16.dp
private val TagEditorItemSpacing = 6.dp
private const val TagEditorPlacementAnimationDurationMillis = 180

private val ServerCardDraggingReturnAnimation = spring<Offset>(
    dampingRatio = Spring.DampingRatioNoBouncy,
    stiffness = Spring.StiffnessMediumLow,
)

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

private data class ServerTagEditorStrings(
    val title: (String) -> String,
    val inputPlaceholder: String,
    val duplicateTag: (String) -> String,
    val close: String,
    val removeTag: (String) -> String,
    val moveLeft: String,
    val moveRight: String,
    val remove: String,
)

internal const val ServerTagEditorDialogTestTag = "server-tag-editor-dialog"

@Composable
private fun serverTagEditorStrings(): ServerTagEditorStrings {
    val titleTemplate = appStringResource(AppStrings.server_tag_editor_title, "__NAME__")
    val duplicateTagTemplate = appStringResource(AppStrings.server_tag_editor_duplicate_tag, "__TAG__")
    val removeTagTemplate = appStringResource(AppStrings.server_tag_editor_remove_tag, "__TAG__")
    return ServerTagEditorStrings(
        title = { titleTemplate.replace("__NAME__", it) },
        inputPlaceholder = appStringResource(AppStrings.server_tag_editor_input_placeholder),
        duplicateTag = { duplicateTagTemplate.replace("__TAG__", it) },
        close = appStringResource(AppStrings.common_close),
        removeTag = { removeTagTemplate.replace("__TAG__", it) },
        moveLeft = appStringResource(AppStrings.common_move_left),
        moveRight = appStringResource(AppStrings.common_move_right),
        remove = appStringResource(AppStrings.common_remove),
    )
}

@Composable
internal fun ServerTagEditorPanel(
    editor: ServerTagEditorUiState,
    systemTags: List<String>,
    onTagsChanged: (List<String>) -> Unit,
    onClearMessage: () -> Unit = {},
    onDismiss: () -> Unit,
) {
    val strings = serverTagEditorStrings()
    var draft by remember(editor.serverId) { mutableStateOf("") }
    var duplicateIndex by remember(editor.serverId) { mutableStateOf<Int?>(null) }
    var duplicateTag by remember(editor.serverId) { mutableStateOf<String?>(null) }
    var duplicatePulseGeneration by remember(editor.serverId) { mutableStateOf(0) }
    var submittedDraft by remember(editor.serverId) { mutableStateOf<String?>(null) }
    val duplicateError = duplicateTag?.let(strings.duplicateTag)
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
                duplicateTag = editor.tags.getOrNull(submission.index) ?: draft.trim()
                duplicatePulseGeneration += 1
            }
            is TagSubmission.Added -> {
                submittedDraft = submission.tags.last()
                draft = ""
                duplicateIndex = null
                duplicateTag = null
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
        val snackbarManager = LocalAppSnackbarManager.current
        LaunchedEffect(snackbarManager, editor.serverId, editor.message) {
            val message = editor.message
            if (message != null && snackbarManager != null) {
                snackbarManager.show(
                    AppSnackbarMessage(
                        text = message,
                        severity = AppSnackbarSeverity.Error,
                        dedupeKey = "server-tag-editor-error:${editor.serverId.value}",
                    ),
                )
                onClearMessage()
            }
        }

        LaunchedEffect(snackbarManager, editor.serverId, duplicateError, duplicatePulseGeneration) {
            if (duplicateError != null && snackbarManager != null) {
                snackbarManager.show(
                    AppSnackbarMessage(
                        text = duplicateError,
                        severity = AppSnackbarSeverity.Error,
                        dedupeKey = "server-tag-editor-duplicate:${editor.serverId.value}:$duplicateTag",
                    ),
                )
                duplicateTag = null
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(spacingS),
        ) {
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
                            onValueChange = {
                                draft = it
                                duplicateTag = null
                            },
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
                                .focusRequester(focusRequester)
                                .desktopTextInputShortcutGuard(),
                        )
                    }
                },
                duplicateIndex = duplicateIndex,
                duplicatePulse = duplicatePulse.value,
                removeContentDescription = strings.removeTag,
                moveLeftLabel = strings.moveLeft,
                moveRightLabel = strings.moveRight,
                removeLabel = strings.remove,
                onRemove = { index ->
                    duplicateIndex = null
                    duplicateTag = null
                    onTagsChanged(editor.tags.filterIndexed { itemIndex, _ -> itemIndex != index })
                },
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
    menuExpanded: Boolean,
    onMenuExpandedChange: (Boolean) -> Unit,
    canMoveLeft: Boolean,
    canMoveRight: Boolean,
    moveLeftLabel: String,
    moveRightLabel: String,
    removeLabel: String,
    removeContentDescription: String,
    onMoveLeft: () -> Unit,
    onMoveRight: () -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val border = BorderStroke(
        width = (1f + pulse * 2f).dp,
        color = if (pulse > 0f) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.outlineVariant,
    )
    Box(modifier = modifier) {
        Surface(
            color = Color.Transparent,
            border = border,
            shape = RoundedCornerShape(999.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .clip(RoundedCornerShape(topStart = 999.dp, bottomStart = 999.dp))
                        .clickable(enabled = enabled) { onMenuExpandedChange(true) }
                        .reorderableAccessibilityActions(
                            canMoveBackward = enabled && canMoveLeft,
                            canMoveForward = enabled && canMoveRight,
                            moveBackwardLabel = moveLeftLabel,
                            moveForwardLabel = moveRightLabel,
                            onMoveBackward = onMoveLeft,
                            onMoveForward = onMoveRight,
                        )
                        .padding(
                            start = TagEditorHorizontalPadding,
                            top = TagEditorVerticalPadding,
                            bottom = TagEditorVerticalPadding,
                        ),
                ) {
                    Text(
                        text = tag,
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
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
        YanamixDropdownMenu(
            expanded = menuExpanded && enabled,
            onDismissRequest = { onMenuExpandedChange(false) },
        ) {
            YanamixDropdownMenuItem(
                text = moveLeftLabel,
                onClick = onMoveLeft,
                enabled = enabled && canMoveLeft,
                leadingIcon = {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                    )
                },
            )
            YanamixDropdownMenuItem(
                text = moveRightLabel,
                onClick = onMoveRight,
                enabled = enabled && canMoveRight,
                leadingIcon = {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                    )
                },
            )
            YanamixDropdownMenuItem(
                text = removeLabel,
                onClick = {
                    onMenuExpandedChange(false)
                    onRemove()
                },
                enabled = enabled,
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
    moveLeftLabel: String,
    moveRightLabel: String,
    removeLabel: String,
    onRemove: (Int) -> Unit,
    onReorder: (List<String>) -> Unit,
) {
    var working by remember { mutableStateOf<List<String>>(emptyList()) }
    var expandedMenuTag by remember { mutableStateOf<String?>(null) }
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
        if (expandedMenuTag != null && expandedMenuTag !in tags) {
            expandedMenuTag = null
        }
    }

    LaunchedEffect(enabled, draggingTag) {
        if (!enabled || draggingTag != null) {
            expandedMenuTag = null
        }
    }

    fun moveUserTag(tag: String, delta: Int) {
        if (!enabled || draggingTag != null) return
        val current = working
        val fromIndex = current.indexOf(tag)
        if (fromIndex < 0) return
        val toIndex = fromIndex + delta
        if (toIndex !in current.indices) return
        val reordered = current.moved(fromIndex, toIndex)
        working = reordered
        onReorder(reordered)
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
                                menuExpanded = expandedMenuTag == tag,
                                onMenuExpandedChange = { expanded ->
                                    expandedMenuTag = if (expanded) {
                                        tag
                                    } else if (expandedMenuTag == tag) {
                                        null
                                    } else {
                                        expandedMenuTag
                                    }
                                },
                                canMoveLeft = index > 0,
                                canMoveRight = index in 0 until working.lastIndex,
                                moveLeftLabel = moveLeftLabel,
                                moveRightLabel = moveRightLabel,
                                removeLabel = removeLabel,
                                removeContentDescription = removeContentDescription(tag),
                                onMoveLeft = { moveUserTag(tag, -1) },
                                onMoveRight = { moveUserTag(tag, +1) },
                                onRemove = {
                                    if (expandedMenuTag == tag) expandedMenuTag = null
                                    val currentIndex = working.indexOf(tag)
                                    if (currentIndex >= 0) onRemove(currentIndex)
                                },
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
                menuExpanded = false,
                onMenuExpandedChange = {},
                canMoveLeft = false,
                canMoveRight = false,
                moveLeftLabel = moveLeftLabel,
                moveRightLabel = moveRightLabel,
                removeLabel = removeLabel,
                removeContentDescription = removeContentDescription(tag),
                onMoveLeft = {},
                onMoveRight = {},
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
