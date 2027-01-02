package me.paxton.yanamix.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.domain.settings.CrossServerAudioCodec
import me.paxton.yanamix.domain.settings.CrossServerComparisonCriterion
import me.paxton.yanamix.domain.settings.CrossServerHdrType
import me.paxton.yanamix.domain.settings.CrossServerRecommendationMode
import me.paxton.yanamix.domain.settings.CrossServerRecommendationPreset
import me.paxton.yanamix.ui.adaptive.FormContentHost
import me.paxton.yanamix.ui.adaptive.formContentWidth
import me.paxton.yanamix.ui.foundation.component.AppSnackbarMessage
import me.paxton.yanamix.ui.foundation.component.AppSnackbarSeverity
import me.paxton.yanamix.ui.foundation.component.LocalAppSnackbarManager
import me.paxton.yanamix.ui.foundation.component.YanamixIconButton
import me.paxton.yanamix.ui.foundation.component.YanamixSegmentedControl
import me.paxton.yanamix.ui.foundation.component.SettingsGroup
import me.paxton.yanamix.ui.foundation.component.moved
import me.paxton.yanamix.ui.foundation.component.rememberReorderableDraft
import me.paxton.yanamix.ui.foundation.theme.spacingL
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.ui.foundation.theme.spacingXS
import sh.calvin.reorderable.DragGestureDetector
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.appStringResource
import me.paxton.yanamix.ui.strings.resolveAppString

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
    val strings = aggregationSettingsStrings()
    val listState = rememberLazyListState()
    val haptic = LocalHapticFeedback.current
    // 拖拽草稿：正常结束且顺序变化才提交，取消恢复（见 ReorderableDraft）。writeError 变化也重新对齐，
    // 使写入失败后回到已持久化的顺序。
    val draft = rememberReorderableDraft(state.preferences.detailedOrder.orEmpty(), state.writeError)
    val orderedCriteria = draft.items
    var editingCriterion by remember { mutableStateOf<CrossServerComparisonCriterion?>(null) }
    val reorderableState = rememberReorderableLazyListState(listState) { from, to ->
        val current = draft.items
        val fromIndex = current.indexOfFirst { criterionKey(it) == from.key }
        val toIndex = current.indexOfFirst { criterionKey(it) == to.key }
        if (fromIndex < 0 || toIndex < 0) return@rememberReorderableLazyListState
        draft.move(fromIndex, toIndex)
    }
    val dragGestureDetector = remember(draft) { draft.wrapDetector(DragGestureDetector.Press) }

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
        // order; the draft's source sync above will reconcile it after the write completes.
        draft.items = nextOrder
        onMoveCriterion(criterion, direction)

    }

    val snackbarManager = LocalAppSnackbarManager.current
    val writeErrorText = state.writeError?.let { error -> "${strings.saveFailed}: $error" }
    LaunchedEffect(snackbarManager, writeErrorText) {
        if (writeErrorText != null && snackbarManager != null) {
            snackbarManager.show(
                AppSnackbarMessage(
                    text = writeErrorText,
                    severity = AppSnackbarSeverity.Error,
                    dedupeKey = "aggregation-settings-write-error",
                ),
            )
            onDismissError()
        }
    }

    // 宽窗下限宽居中：超宽时设置行不再左右拉满；窄于 FormContentMaxWidth 时仍全宽。见 FormContentWidth。
    FormContentHost {
    LazyColumn(
        modifier = Modifier
            .formContentWidth(),
        state = listState,
        contentPadding = PaddingValues(bottom = spacingL),
    ) {
        // 页面标题已上移至 PageBackAction 顶栏与返回同行。

        // 两个静态开关行归入同一分组容器（圆角 + 淡投影，使其与页面背景分层）。
        // AggregationSwitchRow 本身无自带 surface，置于容器内不会产生双层 surface。
        item("toggles-group") {
            SettingsGroup {
                entry { pad ->
                    AggregationSwitchRow(
                        title = strings.aggregationMode,
                        summary = strings.aggregationSummary,
                        checked = state.aggregationEnabled,
                        enabled = true,
                        onCheckedChange = onAggregationEnabledChange,
                        contentPadding = pad,
                    )
                }
                entry { pad ->
                    AggregationSwitchRow(
                        title = strings.automaticRecommendation,
                        summary = strings.automaticRecommendationSummary,
                        checked = state.preferences.automaticServerRecommendationEnabled,
                        enabled = state.automaticRecommendationControlEnabled,
                        onCheckedChange = onAutomaticRecommendationEnabledChange,
                        contentPadding = pad,
                    )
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
                            onDragStarted = {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                draft.onDragStarted()
                            },
                            onDragStopped = { draft.onDragStopped(onDetailedOrderChanged) },
                            dragGestureDetector = dragGestureDetector,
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
    contentPadding: PaddingValues = PaddingValues(horizontal = spacingL, vertical = spacingM),
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
            .padding(contentPadding),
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
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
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

private fun criterionKey(criterion: CrossServerComparisonCriterion): String = "criterion-${criterion.name}"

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

@Composable
internal fun aggregationSettingsStrings(): AggregationSettingsStrings =
    AggregationSettingsStrings(
        title = appStringResource(AppStrings.settings_aggregation_title),
        aggregationMode = appStringResource(AppStrings.aggregation_mode),
        aggregationSummary = appStringResource(AppStrings.aggregation_summary),
        automaticRecommendation = appStringResource(AppStrings.aggregation_auto_recommendation),
        automaticRecommendationSummary = appStringResource(AppStrings.aggregation_auto_recommendation_summary),
        strategy = appStringResource(AppStrings.aggregation_strategy),
        basic = appStringResource(AppStrings.aggregation_mode_basic),
        detailed = appStringResource(AppStrings.aggregation_mode_detailed),
        basicPreset = appStringResource(AppStrings.aggregation_basic_preset),
        videoQuality = appStringResource(AppStrings.aggregation_preset_video_quality),
        directPlayback = appStringResource(AppStrings.aggregation_preset_direct_playback),
        audioQuality = appStringResource(AppStrings.aggregation_preset_audio_quality),
        videoQualitySummary = appStringResource(AppStrings.aggregation_preset_video_quality_summary),
        directPlaybackSummary = appStringResource(AppStrings.aggregation_preset_direct_playback_summary),
        audioQualitySummary = appStringResource(AppStrings.aggregation_preset_audio_quality_summary),
        detailedOrder = appStringResource(AppStrings.aggregation_detailed_order),
        detailedOrderSummary = appStringResource(AppStrings.aggregation_detailed_order_summary),
        reset = appStringResource(AppStrings.aggregation_reset),
        moveUp = appStringResource(AppStrings.aggregation_move_up),
        moveDown = appStringResource(AppStrings.aggregation_move_down),
        dragHandle = appStringResource(AppStrings.aggregation_drag_handle),
        editOrder = appStringResource(AppStrings.aggregation_edit_order),
        editHdrOrder = appStringResource(AppStrings.aggregation_edit_hdr_order),
        editAudioCodecOrder = appStringResource(AppStrings.aggregation_edit_audio_codec_order),
        save = appStringResource(AppStrings.common_save),
        cancel = appStringResource(AppStrings.common_cancel),
        typeOrderDescription = appStringResource(AppStrings.aggregation_type_order_description),
        orderedTypes = appStringResource(AppStrings.aggregation_ordered_types),
        useDefault = appStringResource(AppStrings.aggregation_use_default),
        dropHint = appStringResource(AppStrings.aggregation_drop_hint),
        availableTypes = appStringResource(AppStrings.aggregation_available_types),
        allTypesOrdered = appStringResource(AppStrings.aggregation_all_types_ordered),
        incompleteOrder = appStringResource(AppStrings.aggregation_incomplete_order),
        removeType = appStringResource(AppStrings.aggregation_remove_type),
        dragType = appStringResource(AppStrings.aggregation_drag_type),
        saveFailed = appStringResource(AppStrings.settings_save_failed),
        dismiss = appStringResource(AppStrings.common_dismiss),
        criteria = mapOf(
            CrossServerComparisonCriterion.Delivery to appStringResource(AppStrings.aggregation_criterion_delivery),
            CrossServerComparisonCriterion.Resolution to appStringResource(AppStrings.aggregation_criterion_resolution),
            CrossServerComparisonCriterion.Hdr to appStringResource(AppStrings.aggregation_criterion_hdr),
            CrossServerComparisonCriterion.FrameRate to appStringResource(AppStrings.aggregation_criterion_frame_rate),
            CrossServerComparisonCriterion.VideoBitrate to appStringResource(AppStrings.aggregation_criterion_video_bitrate),
            CrossServerComparisonCriterion.AudioCodec to appStringResource(AppStrings.aggregation_criterion_audio_codec),
            CrossServerComparisonCriterion.AudioChannels to appStringResource(AppStrings.aggregation_criterion_audio_channels),
            CrossServerComparisonCriterion.AudioBitrate to appStringResource(AppStrings.aggregation_criterion_audio_bitrate),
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

internal fun resolveAggregationSettingsStrings(
    language: AppDisplayLanguage = AppLanguageSettings.lockedDisplayLanguage,
): AggregationSettingsStrings = AggregationSettingsStrings(
    title = resolveAppString(language, AppStrings.settings_aggregation_title),
    aggregationMode = resolveAppString(language, AppStrings.aggregation_mode),
    aggregationSummary = resolveAppString(language, AppStrings.aggregation_summary),
    automaticRecommendation = resolveAppString(language, AppStrings.aggregation_auto_recommendation),
    automaticRecommendationSummary = resolveAppString(language, AppStrings.aggregation_auto_recommendation_summary),
    strategy = resolveAppString(language, AppStrings.aggregation_strategy),
    basic = resolveAppString(language, AppStrings.aggregation_mode_basic),
    detailed = resolveAppString(language, AppStrings.aggregation_mode_detailed),
    basicPreset = resolveAppString(language, AppStrings.aggregation_basic_preset),
    videoQuality = resolveAppString(language, AppStrings.aggregation_preset_video_quality),
    directPlayback = resolveAppString(language, AppStrings.aggregation_preset_direct_playback),
    audioQuality = resolveAppString(language, AppStrings.aggregation_preset_audio_quality),
    videoQualitySummary = resolveAppString(language, AppStrings.aggregation_preset_video_quality_summary),
    directPlaybackSummary = resolveAppString(language, AppStrings.aggregation_preset_direct_playback_summary),
    audioQualitySummary = resolveAppString(language, AppStrings.aggregation_preset_audio_quality_summary),
    detailedOrder = resolveAppString(language, AppStrings.aggregation_detailed_order),
    detailedOrderSummary = resolveAppString(language, AppStrings.aggregation_detailed_order_summary),
    reset = resolveAppString(language, AppStrings.aggregation_reset),
    moveUp = resolveAppString(language, AppStrings.aggregation_move_up),
    moveDown = resolveAppString(language, AppStrings.aggregation_move_down),
    dragHandle = resolveAppString(language, AppStrings.aggregation_drag_handle),
    editOrder = resolveAppString(language, AppStrings.aggregation_edit_order),
    editHdrOrder = resolveAppString(language, AppStrings.aggregation_edit_hdr_order),
    editAudioCodecOrder = resolveAppString(language, AppStrings.aggregation_edit_audio_codec_order),
    save = resolveAppString(language, AppStrings.common_save),
    cancel = resolveAppString(language, AppStrings.common_cancel),
    typeOrderDescription = resolveAppString(language, AppStrings.aggregation_type_order_description),
    orderedTypes = resolveAppString(language, AppStrings.aggregation_ordered_types),
    useDefault = resolveAppString(language, AppStrings.aggregation_use_default),
    dropHint = resolveAppString(language, AppStrings.aggregation_drop_hint),
    availableTypes = resolveAppString(language, AppStrings.aggregation_available_types),
    allTypesOrdered = resolveAppString(language, AppStrings.aggregation_all_types_ordered),
    incompleteOrder = resolveAppString(language, AppStrings.aggregation_incomplete_order),
    removeType = resolveAppString(language, AppStrings.aggregation_remove_type),
    dragType = resolveAppString(language, AppStrings.aggregation_drag_type),
    saveFailed = resolveAppString(language, AppStrings.settings_save_failed),
    dismiss = resolveAppString(language, AppStrings.common_dismiss),
    criteria = mapOf(
        CrossServerComparisonCriterion.Delivery to resolveAppString(language, AppStrings.aggregation_criterion_delivery),
        CrossServerComparisonCriterion.Resolution to resolveAppString(language, AppStrings.aggregation_criterion_resolution),
        CrossServerComparisonCriterion.Hdr to resolveAppString(language, AppStrings.aggregation_criterion_hdr),
        CrossServerComparisonCriterion.FrameRate to resolveAppString(language, AppStrings.aggregation_criterion_frame_rate),
        CrossServerComparisonCriterion.VideoBitrate to resolveAppString(language, AppStrings.aggregation_criterion_video_bitrate),
        CrossServerComparisonCriterion.AudioCodec to resolveAppString(language, AppStrings.aggregation_criterion_audio_codec),
        CrossServerComparisonCriterion.AudioChannels to resolveAppString(language, AppStrings.aggregation_criterion_audio_channels),
        CrossServerComparisonCriterion.AudioBitrate to resolveAppString(language, AppStrings.aggregation_criterion_audio_bitrate),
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
