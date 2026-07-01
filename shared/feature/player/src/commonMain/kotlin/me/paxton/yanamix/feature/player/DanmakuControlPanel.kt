package me.paxton.yanamix.feature.player

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import me.paxton.yanamix.danmaku.api.DanmakuConfig
import me.paxton.yanamix.ui.foundation.component.YanamixButton
import me.paxton.yanamix.ui.foundation.component.YanamixListItem
import me.paxton.yanamix.ui.foundation.component.YanamixSwitchRow
import me.paxton.yanamix.ui.foundation.component.YanamixTextField
import me.paxton.yanamix.ui.foundation.i18n.localizedAppText

/**
 * 播放器内弹幕控制面板（遵 ADR-0022：非侧边栏，作为 overlay 内面板）。
 *
 * 承载全部高频渲染参数即时调节 + 当前命中信息显示 + 重新匹配 + 手动选集（按钮弹窗）。
 * 弹幕源的增删/启停已移到设置页（D5），本面板不再做源管理。
 * 面板只持有纯 UI 状态与回调，配置即时下发 [me.paxton.yanamix.danmaku.ui.DanmakuHostState]
 * 并由调用方持久化到 `DanmakuSettingsRepository`。
 */
@Composable
internal fun DanmakuControlPanel(
    state: DanmakuPanelState,
    onConfigChange: (DanmakuConfig) -> Unit,
    onRematch: () -> Unit,
    onManualSearch: (String) -> Unit,
    onManualSelect: (ManualSelectItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    var showManualDialog by remember { mutableStateOf(false) }

    // 不在此处加 verticalScroll：本面板渲染在 PlayerOverlayDropdownMenu 的 Popup 内，该 Popup 的
    // Column 已带 verticalScroll。双层 verticalScroll 嵌套会让内层在无限高度约束下测量而崩溃。
    // 宽度用 widthIn 而非 fillMaxWidth，避免与 Popup 的 IntrinsicSize.Max 宽度交互坍缩。
    Column(
        modifier = modifier
            .widthIn(min = 280.dp, max = 360.dp)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // 当前命中：弹幕源 + animeTitle（item 1）
        CurrentMatchRow(
            sourceName = state.currentSourceName,
            animeTitle = state.currentAnimeTitle,
        )

        HorizontalDivider()

        // 弹幕总开关
        YanamixSwitchRow(
            title = localizedAppText(simplifiedChinese = "弹幕", english = "Danmaku"),
            summary = localizedAppText(
                simplifiedChinese = if (state.config.enabled) "已开启" else "已关闭",
                english = if (state.config.enabled) "On" else "Off",
            ),
            checked = state.config.enabled,
            onCheckedChange = { onConfigChange(state.config.copy(enabled = it)) },
        )

        HorizontalDivider()

        // 透明度
        SliderRow(
            label = localizedAppText(simplifiedChinese = "透明度", english = "Opacity"),
            value = state.config.opacity,
            valueRange = 0.1f..1.0f,
            onValueChange = { onConfigChange(state.config.copy(opacity = it)) },
        )

        // 字号
        SliderRow(
            label = localizedAppText(simplifiedChinese = "字号", english = "Font scale"),
            value = state.config.fontScale,
            valueRange = 0.5f..2.0f,
            onValueChange = { onConfigChange(state.config.copy(fontScale = it)) },
        )

        // 速度
        SliderRow(
            label = localizedAppText(simplifiedChinese = "速度", english = "Speed"),
            value = state.config.speed,
            valueRange = 0.5f..2.0f,
            onValueChange = { onConfigChange(state.config.copy(speed = it)) },
        )

        // 显示区域占比
        SliderRow(
            label = localizedAppText(simplifiedChinese = "显示区域占比", english = "Display area"),
            value = state.config.displayAreaRatio,
            valueRange = 0.05f..1.0f,
            onValueChange = { onConfigChange(state.config.copy(displayAreaRatio = it)) },
        )

        // 描边粗细（item 9）
        SliderRow(
            label = localizedAppText(simplifiedChinese = "描边粗细", english = "Stroke width"),
            value = state.config.strokeWidth,
            valueRange = 0f..6f,
            onValueChange = { onConfigChange(state.config.copy(strokeWidth = it)) },
        )

        HorizontalDivider()

        // 类型开关
        YanamixSwitchRow(
            title = localizedAppText(simplifiedChinese = "滚动弹幕", english = "Rolling"),
            checked = state.config.allowRolling,
            onCheckedChange = { onConfigChange(state.config.copy(allowRolling = it)) },
        )
        YanamixSwitchRow(
            title = localizedAppText(simplifiedChinese = "顶部弹幕", english = "Top"),
            checked = state.config.allowTop,
            onCheckedChange = { onConfigChange(state.config.copy(allowTop = it)) },
        )
        YanamixSwitchRow(
            title = localizedAppText(simplifiedChinese = "底部弹幕", english = "Bottom"),
            checked = state.config.allowBottom,
            onCheckedChange = { onConfigChange(state.config.copy(allowBottom = it)) },
        )
        YanamixSwitchRow(
            title = localizedAppText(simplifiedChinese = "彩色弹幕", english = "Colored"),
            checked = state.config.enableColor,
            onCheckedChange = { onConfigChange(state.config.copy(enableColor = it)) },
        )
        YanamixSwitchRow(
            title = localizedAppText(simplifiedChinese = "繁体转简体", english = "Traditional → Simplified"),
            checked = state.config.convertToSimplified,
            onCheckedChange = { onConfigChange(state.config.copy(convertToSimplified = it)) },
        )

        HorizontalDivider()

        // 时间轴偏移（秒）：滑块粗调 + 按钮微调（item 3）
        OffsetRow(
            offsetMs = state.config.globalOffsetMs,
            onOffsetChange = { onConfigChange(state.config.copy(globalOffsetMs = it)) },
        )

        HorizontalDivider()

        // 重新匹配
        YanamixButton(
            text = localizedAppText(simplifiedChinese = "重新匹配", english = "Re-match"),
            onClick = onRematch,
            modifier = Modifier.fillMaxWidth(),
        )

        // 手动选集：按钮触发弹窗（item 4）
        YanamixButton(
            text = localizedAppText(simplifiedChinese = "手动选择弹幕", english = "Pick danmaku manually"),
            onClick = { showManualDialog = true },
            modifier = Modifier.fillMaxWidth(),
        )
    }

    if (showManualDialog) {
        ManualSelectionDialog(
            state = state,
            onManualSearch = onManualSearch,
            onManualSelect = onManualSelect,
            onDismiss = { showManualDialog = false },
        )
    }
}

@Composable
private fun CurrentMatchRow(sourceName: String?, animeTitle: String?) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = localizedAppText(simplifiedChinese = "当前弹幕", english = "Current danmaku"),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        val text = if (sourceName != null) {
            buildString {
                append(sourceName)
                if (!animeTitle.isNullOrBlank()) {
                    append(" · ")
                    append(animeTitle)
                }
            }
        } else {
            localizedAppText(simplifiedChinese = "未匹配", english = "Not matched")
        }
        Text(text = text, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun SliderRow(
    label: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(text = label, style = MaterialTheme.typography.bodyMedium)
        Slider(
            value = value,
            onValueChange = onValueChange,
            valueRange = valueRange,
        )
    }
}

@Composable
private fun OffsetRow(
    offsetMs: Long,
    onOffsetChange: (Long) -> Unit,
) {
    val offsetSeconds = offsetMs / 1000.0
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = localizedAppText(
                simplifiedChinese = "时间轴偏移: ${"%.1f".format(offsetSeconds)}s",
                english = "Offset: ${"%.1f".format(offsetSeconds)}s",
            ),
            style = MaterialTheme.typography.bodyMedium,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            YanamixButton(
                text = "-0.5s",
                onClick = { onOffsetChange((offsetMs - OFFSET_STEP_MS).coerceAtLeast(OFFSET_MIN_MS)) },
            )
            Slider(
                value = offsetMs.toFloat(),
                onValueChange = { onOffsetChange(it.toLong()) },
                valueRange = OFFSET_MIN_MS.toFloat()..OFFSET_MAX_MS.toFloat(),
                modifier = Modifier.weight(1f),
            )
            YanamixButton(
                text = "+0.5s",
                onClick = { onOffsetChange((offsetMs + OFFSET_STEP_MS).coerceAtMost(OFFSET_MAX_MS)) },
            )
        }
    }
}

@Composable
private fun ManualSelectionDialog(
    state: DanmakuPanelState,
    onManualSearch: (String) -> Unit,
    onManualSelect: (ManualSelectItem) -> Unit,
    onDismiss: () -> Unit,
) {
    // 用 Popup（focusable）实现 overlay 内模态弹窗，不用平台 Dialog：桌面端 overlay 是独立透明 HWND，
    // 平台 Dialog 会另开窗口逃逸 overlay airspace；Popup 留在 overlay 窗口内（与现有菜单一致）。
    Popup(
        onDismissRequest = onDismiss,
        properties = PopupProperties(focusable = true),
    ) {
        Surface(
            modifier = Modifier
                .widthIn(min = 320.dp, max = 480.dp)
                .padding(24.dp),
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp,
            shadowElevation = 8.dp,
        ) {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = localizedAppText(simplifiedChinese = "手动选择弹幕", english = "Pick danmaku manually"),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    YanamixButton(
                        text = localizedAppText(simplifiedChinese = "关闭", english = "Close"),
                        onClick = onDismiss,
                    )
                }
                ManualSelectionSection(
                    state = state,
                    onManualSearch = onManualSearch,
                    onManualSelect = onManualSelect,
                )
            }
        }
    }
}

@Composable
private fun ManualSelectionSection(
    state: DanmakuPanelState,
    onManualSearch: (String) -> Unit,
    onManualSelect: (ManualSelectItem) -> Unit,
) {
    var searchInput by remember { mutableStateOf(state.manualSearchQuery) }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        YanamixTextField(
            value = searchInput,
            onValueChange = { searchInput = it },
            label = localizedAppText(simplifiedChinese = "搜索番名", english = "Search anime"),
            modifier = Modifier.weight(1f),
        )
        YanamixButton(
            text = localizedAppText(simplifiedChinese = "搜索", english = "Search"),
            onClick = { onManualSearch(searchInput.trim()) },
            enabled = searchInput.isNotBlank() && !state.manualSearchLoading,
            loading = state.manualSearchLoading,
        )
    }

    if (state.manualSearchLoading) {
        CircularProgressIndicator(
            modifier = Modifier.padding(8.dp),
            strokeWidth = 2.dp,
        )
    }

    // 按源分 Tab 展示搜索结果（ADR-0032）。每个 DanmakuSourceSearchResult 一个 Tab。
    val results = state.manualSearchResults
    if (results.isNotEmpty()) {
        var selectedTab by remember(results) { mutableStateOf(0) }
        val tabCount = results.size
        val safeIndex = selectedTab.coerceIn(0, tabCount - 1)
        TabRow(selectedTabIndex = safeIndex) {
            results.forEachIndexed { index, sourceResult ->
                Tab(
                    selected = safeIndex == index,
                    onClick = { selectedTab = index },
                    text = { Text(sourceResult.sourceName, maxLines = 1) },
                )
            }
        }
        val active = results[safeIndex]
        Column(modifier = Modifier.fillMaxWidth()) {
            val activeError = active.error
            if (activeError != null) {
                Text(
                    text = activeError,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(8.dp),
                )
            } else if (active.matches.isEmpty()) {
                Text(
                    text = localizedAppText(simplifiedChinese = "无结果", english = "No results"),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(8.dp),
                )
            } else {
                active.matches.forEach { match ->
                    YanamixListItem(
                        title = match.title,
                        subtitle = localizedAppText(
                            simplifiedChinese = "匹配度: ${"%.0f".format(match.score * 100)}%",
                            english = "Score: ${"%.0f".format(match.score * 100)}%",
                        ),
                        onClick = {
                            if (!state.manualFetchLoading) {
                                onManualSelect(
                                    ManualSelectItem(
                                        providerId = match.providerId,
                                        episodeId = match.episodeId,
                                        title = match.title,
                                    )
                                )
                            }
                        },
                        trailingContent = {
                            if (state.manualFetchLoading) {
                                CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.padding(4.dp))
                            }
                        },
                    )
                }
            }
        }
    }

    state.manualFetchError?.let { error ->
        Text(
            text = error,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )
    }
}

private const val OFFSET_STEP_MS = 500L
private const val OFFSET_MIN_MS = -10_000L
private const val OFFSET_MAX_MS = 10_000L
