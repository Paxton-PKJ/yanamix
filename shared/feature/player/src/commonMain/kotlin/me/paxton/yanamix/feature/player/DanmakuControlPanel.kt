package me.paxton.yanamix.feature.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import me.paxton.yanamix.danmaku.api.DanmakuConfig
import me.paxton.yanamix.ui.foundation.component.YanamixButton
import me.paxton.yanamix.ui.foundation.component.YanamixIconButton
import me.paxton.yanamix.ui.foundation.component.YanamixListItem
import me.paxton.yanamix.ui.foundation.component.YanamixSwitchRow
import me.paxton.yanamix.ui.foundation.component.YanamixTextButton
import me.paxton.yanamix.ui.foundation.component.YanamixTextField
import me.paxton.yanamix.ui.foundation.i18n.localizedAppText
import me.paxton.yanamix.videoplayer.ui.LocalPanelExpandTarget
import kotlinx.coroutines.delay

/**
 * 播放器内弹幕控制面板（遵 ADR-0022：非侧边栏，作为 overlay 内面板）。
 *
 * UI 形态：分组悬浮半透面板——不做成一整块不透明容器，而是按「命中 / 显示 / 类型 / 时间轴 / 匹配」
 * 拆成若干独立的半透明圆角卡片，卡片间留间隙让视频从缝隙透出（宿主容器由
 * `PlayerOverlayDropdownMenu(transparentContainer = true)` 置透明）。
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
    // 卡片之间用 spacedBy 留出间隙，透出下方视频，形成"悬浮分组"观感。
    Column(
        modifier = modifier
            .widthIn(min = 280.dp, max = 360.dp)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // 面板标题：作为独立的动画面板项（index 0），与分组卡片共用同一套横向弹性错峰动画，
        // 但不套卡片/背景——纯文本浮在分组卡片上方（overlay 视频之上）。白色保证视频背景上可读。
        // 字号用 headlineLarge（24sp），明显大于分组卡片标题与内部正文，作为面板总标题。
        // fillMaxWidth 关键：slideInHorizontally 的位移量 = 被动画元素自身宽度，卡片是满宽所以
        // 滑入行程长（有弹出感）；标题若只按文本窄宽度滑入，行程极短会退化成"闪现/淡入"。
        // 让标题占满面板宽度，滑入行程与卡片一致，才有相同的横向弹出感。
        StaggeredPanelItem(index = 0) {
            Text(
                text = localizedAppText(simplifiedChinese = "弹幕设置", english = "Danmaku settings"),
                style = MaterialTheme.typography.headlineLarge,
                color = Color.White,
                modifier = Modifier.fillMaxWidth().padding(start = 4.dp, bottom = 2.dp),
            )
        }

        // 命中信息 + 弹幕总开关（第一张卡）
        GroupCard(index = 1) {
            CurrentMatchRow(
                sourceName = state.currentSourceName,
                animeTitle = state.currentAnimeTitle,
            )
            YanamixSwitchRow(
                title = localizedAppText(simplifiedChinese = "弹幕", english = "Danmaku"),
                summary = localizedAppText(
                    simplifiedChinese = if (state.config.enabled) "已开启" else "已关闭",
                    english = if (state.config.enabled) "On" else "Off",
                ),
                checked = state.config.enabled,
                onCheckedChange = { onConfigChange(state.config.copy(enabled = it)) },
            )
        }

        // 显示（渲染参数条形设置）
        GroupCard(index = 2, title = localizedAppText(simplifiedChinese = "显示", english = "Display")) {
            SliderRow(
                label = localizedAppText(simplifiedChinese = "透明度", english = "Opacity"),
                value = state.config.opacity,
                valueRange = 0.1f..1.0f,
                defaultValue = DEFAULT_CONFIG.opacity,
                valueFormat = { "%.0f%%".format(it * 100) },
                onValueChange = { onConfigChange(state.config.copy(opacity = it)) },
            )
            SliderRow(
                label = localizedAppText(simplifiedChinese = "字号", english = "Font scale"),
                value = state.config.fontScale,
                valueRange = 0.5f..2.0f,
                defaultValue = DEFAULT_CONFIG.fontScale,
                valueFormat = { "%.2fx".format(it) },
                onValueChange = { onConfigChange(state.config.copy(fontScale = it)) },
            )
            SliderRow(
                label = localizedAppText(simplifiedChinese = "速度", english = "Speed"),
                value = state.config.speed,
                valueRange = 0.5f..2.0f,
                defaultValue = DEFAULT_CONFIG.speed,
                valueFormat = { "%.2fx".format(it) },
                onValueChange = { onConfigChange(state.config.copy(speed = it)) },
            )
            SliderRow(
                label = localizedAppText(simplifiedChinese = "显示区域占比", english = "Display area"),
                value = state.config.displayAreaRatio,
                valueRange = 0.05f..1.0f,
                defaultValue = DEFAULT_CONFIG.displayAreaRatio,
                valueFormat = { "%.0f%%".format(it * 100) },
                onValueChange = { onConfigChange(state.config.copy(displayAreaRatio = it)) },
            )
            SliderRow(
                label = localizedAppText(simplifiedChinese = "描边粗细", english = "Stroke width"),
                value = state.config.strokeWidth,
                valueRange = 0f..6f,
                defaultValue = DEFAULT_CONFIG.strokeWidth,
                valueFormat = { "%.1f".format(it) },
                onValueChange = { onConfigChange(state.config.copy(strokeWidth = it)) },
            )
        }

        // 类型开关
        GroupCard(index = 3, title = localizedAppText(simplifiedChinese = "类型", english = "Types")) {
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
        }

        // 时间轴偏移（秒）：滑块粗调 + 按钮微调（item 4）
        GroupCard(index = 4, title = localizedAppText(simplifiedChinese = "时间轴", english = "Timing")) {
            OffsetRow(
                offsetMs = state.config.globalOffsetMs,
                onOffsetChange = { onConfigChange(state.config.copy(globalOffsetMs = it)) },
            )
        }

        // 重新匹配 / 手动选集：并排动作按钮（item 5 手动选集触发弹窗）
        GroupCard(index = 5, title = localizedAppText(simplifiedChinese = "匹配", english = "Match")) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                YanamixButton(
                    text = localizedAppText(simplifiedChinese = "重新匹配", english = "Re-match"),
                    onClick = onRematch,
                    modifier = Modifier.weight(1f),
                )
                YanamixButton(
                    text = localizedAppText(simplifiedChinese = "手动选择", english = "Pick manually"),
                    onClick = { showManualDialog = true },
                    modifier = Modifier.weight(1f),
                )
            }
        }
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

/**
 * 分组悬浮半透卡片：一个圆角、半透明底色的容器，承载一组相关设置。
 * 卡片底色带 alpha，让下方视频隐约透出；[title] 非空时在卡片顶部显示分组小标题。
 * 进出动画由 [StaggeredPanelItem] 提供（横向弹性错峰）。
 */
@Composable
private fun GroupCard(
    index: Int,
    title: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    StaggeredPanelItem(index = index) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surface.copy(alpha = GROUP_CARD_ALPHA),
            contentColor = MaterialTheme.colorScheme.onSurface,
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (title != null) {
                    // 分组卡片标题：比卡内正文（bodyMedium 14sp）稍大即可，用 titleMedium（16sp），
                    // 不与面板总标题（headlineLarge 24sp）抢层级。
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                content()
            }
        }
    }
}

/**
 * 面板项的横向弹性错峰进出动画包装：不带任何背景/容器，仅负责动画时序，
 * 供分组卡片 [GroupCard] 与无背景的面板标题共用，保证标题与卡片衔接同一套动画。
 *
 * 进出动画：横向弹性弹入/弹出（从右侧滑入、向右侧滑出，spring 阻尼带一点回弹波浪感）。
 * 面板展开目标经 [LocalPanelExpandTarget] 下发；各项按 [index] 错峰，且**进出顺序相反**——
 * 弹入自上而下（index 小的先出现），弹出自下而上（index 大的先收回）。错峰由延迟翻转项的
 * 可见状态实现（非 spec delay），弹性由 spring 提供。
 */
@Composable
private fun StaggeredPanelItem(
    index: Int,
    content: @Composable () -> Unit,
) {
    val expandTarget = LocalPanelExpandTarget.current
    val itemVisible = remember { MutableTransitionState(false) }

    // 面板目标变化时，按方向相反的错峰延迟后翻转本项可见状态：
    // 展开 → 延迟 index × step（自上而下）；收起 → 延迟 (末位 - index) × step（自下而上）。
    LaunchedEffect(expandTarget) {
        val staggerDelay = if (expandTarget) {
            index.toLong() * GROUP_ANIM_STAGGER_MS
        } else {
            (GROUP_CARD_COUNT - 1 - index).toLong() * GROUP_ANIM_STAGGER_MS
        }
        delay(staggerDelay)
        itemVisible.targetState = expandTarget
    }

    AnimatedVisibility(
        visibleState = itemVisible,
        // 横向：从右侧弹入、向右侧弹出，spring 中低刚度 + 轻回弹阻尼 → 波浪弹性。
        enter = slideInHorizontally(
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioMediumBouncy,
                stiffness = Spring.StiffnessLow,
            ),
        ) { fullWidth -> fullWidth } + fadeIn(tween(GROUP_ANIM_MS)),
        exit = slideOutHorizontally(
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioLowBouncy,
                stiffness = Spring.StiffnessMedium,
            ),
        ) { fullWidth -> fullWidth } + fadeOut(tween(GROUP_ANIM_MS)),
    ) {
        content()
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
    defaultValue: Float,
    valueFormat: (Float) -> String,
    onValueChange: (Float) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = valueFormat(value),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            ResetIconButton(
                enabled = value != defaultValue,
                onClick = { onValueChange(defaultValue) },
            )
        }
        Slider(
            value = value,
            onValueChange = onValueChange,
            valueRange = valueRange,
        )
    }
}

@Composable
private fun ResetIconButton(
    enabled: Boolean,
    onClick: () -> Unit,
) {
    YanamixTextButton(
        text = localizedAppText(simplifiedChinese = "复位", english = "Reset"),
        onClick = onClick,
        enabled = enabled,
    )
}

@Composable
private fun OffsetRow(
    offsetMs: Long,
    onOffsetChange: (Long) -> Unit,
) {
    val offsetSeconds = offsetMs / 1000.0
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = localizedAppText(simplifiedChinese = "时间轴偏移", english = "Offset"),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = "${"%.1f".format(offsetSeconds)}s",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            ResetIconButton(
                enabled = offsetMs != DEFAULT_CONFIG.globalOffsetMs,
                onClick = { onOffsetChange(DEFAULT_CONFIG.globalOffsetMs) },
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            YanamixIconButton(
                onClick = { onOffsetChange((offsetMs - OFFSET_STEP_MS).coerceAtLeast(OFFSET_MIN_MS)) },
                contentDescription = localizedAppText(simplifiedChinese = "偏移减 0.5 秒", english = "Offset -0.5s"),
                enabled = offsetMs > OFFSET_MIN_MS,
                icon = {
                    Icon(imageVector = Icons.Filled.Remove, contentDescription = null)
                },
            )
            Slider(
                value = offsetMs.toFloat(),
                onValueChange = { onOffsetChange(it.toLong()) },
                valueRange = OFFSET_MIN_MS.toFloat()..OFFSET_MAX_MS.toFloat(),
                modifier = Modifier.weight(1f),
            )
            YanamixIconButton(
                onClick = { onOffsetChange((offsetMs + OFFSET_STEP_MS).coerceAtMost(OFFSET_MAX_MS)) },
                contentDescription = localizedAppText(simplifiedChinese = "偏移加 0.5 秒", english = "Offset +0.5s"),
                enabled = offsetMs < OFFSET_MAX_MS,
                icon = {
                    Icon(imageVector = Icons.Filled.Add, contentDescription = null)
                },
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

// 分组卡片底色透明度。低于全不透明，让下方视频从卡片区域隐约透出，形成悬浮观感；
// 又不过低以保证滑块/文字可读。取 0.72 为可读性与透视感的折中。
private const val GROUP_CARD_ALPHA = 0.72f

// 分组卡片进出动画：淡入淡出时长与错峰步进（毫秒）。横向位移由 spring 弹性驱动（无固定时长），
// 淡入淡出用 tween 平滑透明度；错峰步进决定各卡逐个弹入/弹出的间隔。
private const val GROUP_ANIM_MS = 160
private const val GROUP_ANIM_STAGGER_MS = 55L

// 面板动画项总数（当前固定 6 项：标题 / 命中+总开关 / 显示 / 类型 / 时间轴 / 匹配）。
// 用于收起时"自下而上"错峰的延迟计算（末位 - index）。新增/删减项时同步调整。
private const val GROUP_CARD_COUNT = 6

// 各条形设置复位的目标基准值，取 DanmakuConfig 的字段默认值，与设置页/持久化默认保持单一来源。
private val DEFAULT_CONFIG = DanmakuConfig()
