package me.paxton.yanamix.feature.player

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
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
import me.paxton.yanamix.danmaku.api.DanmakuConfig
import me.paxton.yanamix.data.danmaku.DanmakuSourceEntry
import me.paxton.yanamix.ui.foundation.component.YanamixButton
import me.paxton.yanamix.ui.foundation.component.YanamixListItem
import me.paxton.yanamix.ui.foundation.component.YanamixSwitchRow
import me.paxton.yanamix.ui.foundation.component.YanamixTextField
import me.paxton.yanamix.ui.foundation.i18n.localizedAppText

/**
 * 播放器内弹幕控制面板（遵 ADR-0022：非侧边栏，作为 overlay 内面板）。
 *
 * 承载全部高频渲染参数即时调节 + 源启停 + 重新匹配 + 手动选集。
 * 面板只持有纯 UI 状态与回调，配置即时下发 [me.paxton.yanamix.danmaku.ui.DanmakuHostState]
 * 并由调用方持久化到 `DanmakuSettingsRepository`。
 */
@Composable
internal fun DanmakuControlPanel(
    state: DanmakuPanelState,
    onConfigChange: (DanmakuConfig) -> Unit,
    onToggleSource: (String, Boolean) -> Unit,
    onRematch: () -> Unit,
    onManualSearch: (String) -> Unit,
    onManualSelect: (ManualSelectItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    // 不在此处加 verticalScroll：本面板渲染在 PlayerOverlayDropdownMenu 的 Popup 内，该 Popup 的
    // Column 已带 verticalScroll。双层 verticalScroll 嵌套会让内层在无限高度约束下测量而崩溃。
    // 宽度用 widthIn 而非 fillMaxWidth，避免与 Popup 的 IntrinsicSize.Max 宽度交互坍缩。
    Column(
        modifier = modifier
            .widthIn(min = 280.dp, max = 360.dp)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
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
            valueRange = 0.2f..1.0f,
            onValueChange = { onConfigChange(state.config.copy(displayAreaRatio = it)) },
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

        HorizontalDivider()

        // 时间轴偏移（秒）
        val offsetSeconds = state.config.globalOffsetMs / 1000.0
        SliderRow(
            label = localizedAppText(
                simplifiedChinese = "时间轴偏移: ${"%.1f".format(offsetSeconds)}s",
                english = "Offset: ${"%.1f".format(offsetSeconds)}s",
            ),
            value = state.config.globalOffsetMs.toFloat(),
            valueRange = -10_000f..10_000f,
            onValueChange = { onConfigChange(state.config.copy(globalOffsetMs = it.toLong())) },
        )

        HorizontalDivider()

        // 源启停
        Text(
            text = localizedAppText(simplifiedChinese = "弹幕源", english = "Sources"),
            style = MaterialTheme.typography.titleSmall,
        )
        if (state.sources.isEmpty()) {
            Text(
                text = localizedAppText(
                    simplifiedChinese = "暂无弹幕源，请在设置中添加",
                    english = "No sources. Add in settings.",
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        state.sources.forEach { source ->
            SourceToggleRow(source = source, onToggle = { onToggleSource(source.providerId, it) })
        }

        HorizontalDivider()

        // 重新匹配
        YanamixButton(
            text = localizedAppText(simplifiedChinese = "重新匹配", english = "Re-match"),
            onClick = onRematch,
            modifier = Modifier.fillMaxWidth(),
        )

        HorizontalDivider()

        // 手动选集
        Text(
            text = localizedAppText(simplifiedChinese = "手动选集", english = "Manual selection"),
            style = MaterialTheme.typography.titleSmall,
        )
        ManualSelectionSection(
            state = state,
            onManualSearch = onManualSearch,
            onManualSelect = onManualSelect,
        )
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
private fun SourceToggleRow(
    source: DanmakuSourceEntry,
    onToggle: (Boolean) -> Unit,
) {
    YanamixSwitchRow(
        title = source.name,
        summary = source.providerId,
        checked = source.enabled,
        onCheckedChange = onToggle,
    )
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
