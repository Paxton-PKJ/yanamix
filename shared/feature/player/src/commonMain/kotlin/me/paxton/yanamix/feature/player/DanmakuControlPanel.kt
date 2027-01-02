package me.paxton.yanamix.feature.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import me.paxton.yanamix.ui.foundation.i18n.LocaleFormatters
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import me.paxton.yanamix.danmaku.api.DanmakuConfig
import me.paxton.yanamix.danmaku.api.DanmakuMatch
import me.paxton.yanamix.data.danmaku.BlocklistEntry
import me.paxton.yanamix.data.danmaku.DanmakuFontEntry
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.ui.foundation.accessibility.StatusLiveRegionRole
import me.paxton.yanamix.ui.foundation.accessibility.statusLiveRegion
import me.paxton.yanamix.ui.foundation.component.AppSnackbarHost
import me.paxton.yanamix.ui.foundation.component.AppSnackbarManager
import me.paxton.yanamix.ui.foundation.component.AppSnackbarMessage
import me.paxton.yanamix.ui.foundation.component.AppSnackbarSeverity
import me.paxton.yanamix.ui.foundation.component.LocalAppSnackbarManager
import me.paxton.yanamix.ui.foundation.component.YanamixButton
import me.paxton.yanamix.ui.foundation.component.YanamixIconButton
import me.paxton.yanamix.ui.foundation.component.YanamixListItem
import me.paxton.yanamix.ui.foundation.component.YanamixSwitchRow
import me.paxton.yanamix.ui.foundation.component.YanamixTextButton
import me.paxton.yanamix.ui.foundation.component.YanamixTextField
import me.paxton.yanamix.ui.foundation.component.YanamixTonalButton
import me.paxton.yanamix.ui.foundation.component.YanamixToggleTag
import me.paxton.yanamix.ui.foundation.i18n.presentDomainError
import me.paxton.yanamix.ui.foundation.i18n.presentDomainErrorCode
import me.paxton.yanamix.ui.strings.LocalAppDisplayLanguage
import me.paxton.yanamix.videoplayer.ui.LocalOverlayViewportSize
import me.paxton.yanamix.videoplayer.ui.LocalPanelExpandTarget
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import me.paxton.yanamix.ui.foundation.theme.semanticColors
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.appStringResource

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
    fonts: List<DanmakuFontEntry>,
    blocklist: List<BlocklistEntry>,
    onConfigChange: ((DanmakuConfig) -> DanmakuConfig) -> Unit,
    onRematch: () -> Unit,
    onManualSearch: (String) -> Unit,
    onManualSelect: (ManualSelectItem) -> Unit,
    onLoadCounts: (ManualCountLoadRequest) -> Unit,
    onAddBlocklistEntry: (String, Boolean) -> Unit,
    onRemoveBlocklistEntry: (BlocklistEntry) -> Unit,
    onToggleBlocklistEntry: (BlocklistEntry, Boolean) -> Unit,
    modifier: Modifier = Modifier,
    onActiveManualTabChanged: (String?) -> Unit = {},
) {
    var showManualDialog by remember { mutableStateOf(false) }
    var showFilterAddDialog by remember { mutableStateOf(false) }

    val snackbarManager = LocalAppSnackbarManager.current
    val reloadLabel = appStringResource(AppStrings.danmaku_reload)
    LaunchedEffect(snackbarManager, state.settingsLoadError, reloadLabel) {
        val errorMessage = state.settingsLoadError ?: return@LaunchedEffect
        snackbarManager?.show(
            AppSnackbarMessage(
                text = errorMessage,
                severity = AppSnackbarSeverity.Error,
                actionLabel = reloadLabel,
                onAction = state::requestSettingsReload,
                dedupeKey = "danmaku-settings-load-error",
            ),
        )
    }

    val retryLabel = appStringResource(AppStrings.common_retry)
    val loadFailureMessage = state.loadFailure?.let { failureError ->
        presentDomainError(failureError, LocalAppDisplayLanguage.current)
    }
    LaunchedEffect(snackbarManager, loadFailureMessage, retryLabel) {
        val failureMessage = loadFailureMessage ?: return@LaunchedEffect
        snackbarManager?.show(
            AppSnackbarMessage(
                text = failureMessage,
                severity = AppSnackbarSeverity.Error,
                actionLabel = retryLabel,
                onAction = onRematch,
                dedupeKey = "danmaku-load-failure",
            ),
        )
    }

    val isLowReadability = state.config.isLowReadability()
    val lowReadabilityWarning = appStringResource(AppStrings.player_danmaku_low_readability_warning)
    LaunchedEffect(snackbarManager, isLowReadability, lowReadabilityWarning) {
        if (isLowReadability) {
            snackbarManager?.show(
                AppSnackbarMessage(
                    text = lowReadabilityWarning,
                    severity = AppSnackbarSeverity.Warning,
                    dedupeKey = "danmaku-low-readability",
                ),
            )
        }
    }

    // 打开中央弹窗（手动选集 / 添加过滤器）时收起弹幕设置面板：把面板展开目标强制翻转为 false，
    // 让各分组卡片播放「向右滑出」的收起动画（复用 StaggeredPanelItem 的错峰弹性）。弹窗关闭后恢复
    // 真实展开目标，卡片再滑回来。注意：宿主 Popup 仍保持挂载（弹幕菜单按钮仍是展开态），故弹窗作为
    // 兄弟节点不被卸载。两弹窗互斥（任一打开即收起卡片 → 另一入口随卡片滑出不可见，不会并发）。
    val panelExpandTarget = LocalPanelExpandTarget.current
    val cardsExpandTarget = panelExpandTarget && !showManualDialog && !showFilterAddDialog

    // 不在此处加 verticalScroll：本面板渲染在 PlayerOverlayDropdownMenu 的 Popup 内，该 Popup 的
    // Column 已带 verticalScroll。双层 verticalScroll 嵌套会让内层在无限高度约束下测量而崩溃。
    // 宽度用 widthIn 而非 fillMaxWidth，避免与 Popup 的 IntrinsicSize.Max 宽度交互坍缩。
    // 卡片之间用 spacedBy 留出间隙，透出下方视频，形成"悬浮分组"观感。
    CompositionLocalProvider(LocalPanelExpandTarget provides cardsExpandTarget) {
        Column(
            modifier = modifier
                .widthIn(min = 280.dp, max = 360.dp)
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
        // 面板标题：作为独立的动画面板项（index 0），与分组卡片共用同一套横向弹性错峰动画，
        // 但不套卡片/背景——纯文本浮在分组卡片上方（overlay 视频之上）。白色保证视频背景上可读。
        // 字号用 headlineLarge（24sp），明显大于分组卡片标题与内部正文，作为面板总标题。
        // fillMaxWidth 关键：StaggeredPanelItem 的横向位移量 = 被动画元素自身宽度，卡片是满宽所以
        // 滑入行程长（有弹出感）；标题若只按文本窄宽度滑入，行程极短会退化成"闪现/淡入"。
        // 让标题占满面板宽度，滑入行程与卡片一致，才有相同的横向弹出感。
        StaggeredPanelItem(index = 0) {
            Text(
                text = appStringResource(AppStrings.player_danmaku_settings_title),
                style = MaterialTheme.typography.headlineLarge,
                color = Color.White,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 4.dp, bottom = 2.dp)
                    .semantics { heading() },
            )
        }

        // 弹幕总开关（第一张卡）
        GroupCard(index = 1) {
            YanamixSwitchRow(
                title = appStringResource(AppStrings.player_danmaku_toggle_title),
                summary = appStringResource(
                    if (state.config.enabled) AppStrings.player_danmaku_state_on else AppStrings.player_danmaku_state_off,
                ),
                checked = state.config.enabled,
                onCheckedChange = { onConfigChange { config -> config.copy(enabled = it) } },
            )
        }

        // 匹配：当前弹幕命中状态条 + 装载失败横幅 + 重新匹配/手动选集（紧随开关下方，item 2 手动选集触发弹窗）
        GroupCard(index = 2, title = appStringResource(AppStrings.player_danmaku_group_match)) {
            CurrentMatchStatus(
                sourceName = state.currentSourceName,
                animeTitle = state.currentAnimeTitle,
                danmakuCount = state.currentDanmakuCount,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // 主操作用实心主色（重新匹配），次操作用淡色调（手动选择），拉开视觉层级，不再两个同色按钮平铺。
                YanamixButton(
                    text = appStringResource(AppStrings.player_danmaku_rematch),
                    onClick = onRematch,
                    modifier = Modifier.weight(1f),
                )
                YanamixTonalButton(
                    text = appStringResource(AppStrings.player_danmaku_pick_manually),
                    onClick = { showManualDialog = true },
                    modifier = Modifier.weight(1f),
                )
            }
        }

        // 显示（渲染参数条形设置）
        GroupCard(index = 3, title = appStringResource(AppStrings.player_danmaku_group_display)) {
            SliderRow(
                label = appStringResource(AppStrings.player_danmaku_opacity),
                value = state.config.opacity,
                valueRange = 0.1f..1.0f,
                defaultValue = DEFAULT_CONFIG.opacity,
                valueFormat = { LocaleFormatters.formatPercent(it.toDouble()) },
                onValueChange = { onConfigChange { config -> config.copy(opacity = it) } },
            )
            SliderRow(
                label = appStringResource(AppStrings.player_danmaku_font_scale),
                value = state.config.fontScale,
                valueRange = 0.5f..2.0f,
                defaultValue = DEFAULT_CONFIG.fontScale,
                valueFormat = {
                    LocaleFormatters.formatMultiplier(
                        value = it.toDouble(),
                        minFractionDigits = 2,
                        maxFractionDigits = 2,
                    )
                },
                onValueChange = { onConfigChange { config -> config.copy(fontScale = it) } },
                commitOnRelease = true,
            )
            SliderRow(
                label = appStringResource(AppStrings.player_danmaku_speed),
                value = state.config.speed,
                valueRange = 0.5f..2.0f,
                defaultValue = DEFAULT_CONFIG.speed,
                valueFormat = {
                    LocaleFormatters.formatMultiplier(
                        value = it.toDouble(),
                        minFractionDigits = 2,
                        maxFractionDigits = 2,
                    )
                },
                onValueChange = { onConfigChange { config -> config.copy(speed = it) } },
            )
            SliderRow(
                label = appStringResource(AppStrings.player_danmaku_display_area),
                value = state.config.displayAreaRatio,
                valueRange = 0.05f..1.0f,
                defaultValue = DEFAULT_CONFIG.displayAreaRatio,
                valueFormat = { LocaleFormatters.formatPercent(it.toDouble()) },
                onValueChange = { onConfigChange { config -> config.copy(displayAreaRatio = it) } },
            )
            SliderRow(
                label = appStringResource(AppStrings.player_danmaku_stroke_width),
                value = state.config.strokeWidth,
                valueRange = 0f..6f,
                defaultValue = DEFAULT_CONFIG.strokeWidth,
                valueFormat = { LocaleFormatters.formatDecimal(it.toDouble(), fractionDigits = 1) },
                onValueChange = { onConfigChange { config -> config.copy(strokeWidth = it) } },
                commitOnRelease = true,
            )
            YanamixSwitchRow(
                title = appStringResource(AppStrings.player_danmaku_high_contrast_title),
                summary = appStringResource(AppStrings.player_danmaku_high_contrast_summary),
                checked = state.config.highContrastBackdrop,
                onCheckedChange = { onConfigChange { config -> config.copy(highContrastBackdrop = it) } },
            )
        }

        // 字体（导入字体在设置页 D5；面板内仅切换已导入字体与粗体，即时作用于渲染）
        GroupCard(index = 4, title = appStringResource(AppStrings.player_danmaku_group_font)) {
            FontSelectorRow(
                fonts = fonts,
                selectedFontId = state.config.fontId,
                onSelect = { id -> onConfigChange { config -> config.copy(fontId = id) } },
            )
            YanamixSwitchRow(
                title = appStringResource(AppStrings.player_danmaku_bold),
                checked = state.config.bold,
                onCheckedChange = { onConfigChange { config -> config.copy(bold = it) } },
            )
        }

        // 类型开关
        GroupCard(index = 5, title = appStringResource(AppStrings.player_danmaku_group_types)) {
            YanamixSwitchRow(
                title = appStringResource(AppStrings.player_danmaku_type_rolling),
                checked = state.config.allowRolling,
                onCheckedChange = { onConfigChange { config -> config.copy(allowRolling = it) } },
            )
            YanamixSwitchRow(
                title = appStringResource(AppStrings.player_danmaku_type_top),
                checked = state.config.allowTop,
                onCheckedChange = { onConfigChange { config -> config.copy(allowTop = it) } },
            )
            YanamixSwitchRow(
                title = appStringResource(AppStrings.player_danmaku_type_bottom),
                checked = state.config.allowBottom,
                onCheckedChange = { onConfigChange { config -> config.copy(allowBottom = it) } },
            )
            YanamixSwitchRow(
                title = appStringResource(AppStrings.player_danmaku_type_colored),
                checked = state.config.enableColor,
                onCheckedChange = { onConfigChange { config -> config.copy(enableColor = it) } },
            )
            YanamixSwitchRow(
                title = appStringResource(AppStrings.player_danmaku_type_t2s),
                checked = state.config.convertToSimplified,
                onCheckedChange = { onConfigChange { config -> config.copy(convertToSimplified = it) } },
            )
        }

        // 弹幕过滤（item 6）：卡片内直接展示可换行标签；标题行加号只打开轻量添加弹窗。
        // 与设置页 D5 共享持久化源，标签启停/删除后命中弹幕在渲染层即时过滤。
        GroupCard(
            index = 6,
            title = appStringResource(AppStrings.player_danmaku_group_filtering),
            titleActionContentDescription = appStringResource(AppStrings.player_danmaku_add_filter),
            onTitleAction = { showFilterAddDialog = true },
        ) {
            FilterTagFlow(
                blocklist = blocklist,
                onToggle = onToggleBlocklistEntry,
                onDelete = onRemoveBlocklistEntry,
            )
        }

        // 时间轴偏移（秒）：滑块粗调 + 按钮微调（item 7，末位卡）
        GroupCard(index = 7, title = appStringResource(AppStrings.player_danmaku_group_timing)) {
            OffsetRow(
                offsetMs = state.config.globalOffsetMs,
                onOffsetChange = { onConfigChange { config -> config.copy(globalOffsetMs = it) } },
            )
        }
        }
    }

    // 手动选集弹窗：作为面板兄弟节点（不在收起动画的 Column 内），从播放器中央弹出、半透明、带进出动画。
    // 传 visible 而非用 if 包裹，让弹窗内部用 MutableTransitionState 保活到退场动画结束再卸载。
    ManualSelectionDialog(
        visible = showManualDialog,
        state = state,
        onManualSearch = onManualSearch,
        onManualSelect = onManualSelect,
        onLoadCounts = onLoadCounts,
        onActiveTabChanged = onActiveManualTabChanged,
        onDismiss = { showManualDialog = false },
    )

    // 添加过滤器弹窗：保留 overlay Popup 形态，避免平台 Dialog 逃逸独立 overlay HWND。
    AddFilterDialog(
        visible = showFilterAddDialog,
        blocklist = blocklist,
        onAddBlocklistEntry = onAddBlocklistEntry,
        onDismiss = { showFilterAddDialog = false },
    )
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
    titleActionContentDescription: String? = null,
    onTitleAction: (() -> Unit)? = null,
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
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // 分组卡片标题：比卡内正文稍大，不与面板总标题抢层级。
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f).semantics { heading() },
                        )
                        if (titleActionContentDescription != null && onTitleAction != null) {
                            YanamixIconButton(
                                onClick = onTitleAction,
                                contentDescription = titleActionContentDescription,
                                icon = { Icon(imageVector = Icons.Filled.Add, contentDescription = null) },
                            )
                        }
                    }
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
 * 目标状态实现（非 spec delay），弹性由 spring 提供。
 *
 * 关键：动画只作用于 **绘制层**（graphicsLayer 的 translationX + alpha），不改变布局尺寸。
 * 各项从第一帧起就占据完整布局高度，故整块面板高度自打开就是最终高度、不逐项增高。
 * 这样承载面板的底部锚定 Popup 不会因为面板"逐条长高"而不断上移，消除了标题先在中间闪现、
 * 再被后续卡片顶上去的抖动。（旧实现用 AnimatedVisibility 会让未入场项占 0 高度，导致面板增高、
 * Popup 重定位。）
 */
@Composable
private fun StaggeredPanelItem(
    index: Int,
    content: @Composable () -> Unit,
) {
    val expandTarget = LocalPanelExpandTarget.current
    var itemTarget by remember { mutableStateOf(false) }

    // 面板目标变化时，按方向相反的错峰延迟后翻转本项目标状态：
    // 展开 → 延迟 index × step（自上而下）；收起 → 延迟 (末位 - index) × step（自下而上）。
    LaunchedEffect(expandTarget) {
        val staggerDelay = if (expandTarget) {
            index.toLong() * GROUP_ANIM_STAGGER_MS
        } else {
            (GROUP_CARD_COUNT - 1 - index).toLong() * GROUP_ANIM_STAGGER_MS
        }
        delay(staggerDelay)
        itemTarget = expandTarget
    }

    val transition = updateTransition(itemTarget, label = "staggerItem")
    // 横向位移比例：0=归位，1=完全偏移到右侧外。入场用 spring 弹性回弹，出场用较快的 tween。
    val offsetFraction by transition.animateFloat(
        label = "offsetFraction",
        transitionSpec = {
            if (targetState) {
                spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessLow)
            } else {
                tween(GROUP_ANIM_MS)
            }
        },
    ) { visible -> if (visible) 0f else 1f }
    val itemAlpha by transition.animateFloat(
        label = "itemAlpha",
        transitionSpec = { tween(GROUP_ANIM_MS) },
    ) { visible -> if (visible) 1f else 0f }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer {
                // translationX 用自身宽度换算：offsetFraction=1 时整体移出到右侧一个身位，与旧的
                // slideInHorizontally{ fullWidth } 观感一致，但不参与布局测量（仅绘制平移）。
                translationX = size.width * offsetFraction
                alpha = itemAlpha
            },
    ) {
        content()
    }
}

/**
 * 当前弹幕命中状态条：一枚淡色调圆角小面板，左侧状态图标 + 右侧命中信息。
 * 已匹配 → 主色勾选图标 + 「源 · 番名」两行（源为强调色标签，番名为正文）；
 * 未匹配 → 中性搜索图标 + 单行「未匹配」提示。相比原来的裸标题+纯文本，加了容器与状态色，
 * 让命中信息在匹配卡内自成一块、层级清晰。
 */
@Composable
private fun CurrentMatchStatus(sourceName: String?, animeTitle: String?, danmakuCount: Int?) {
    val matched = sourceName != null
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = MATCH_STATUS_ALPHA),
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = if (matched) Icons.Filled.CheckCircle else Icons.Filled.SearchOff,
                contentDescription = null,
                tint = if (matched) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                modifier = Modifier.size(20.dp),
            )
            if (matched) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = sourceName!!,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    if (!animeTitle.isNullOrBlank()) {
                        Text(text = animeTitle, style = MaterialTheme.typography.bodyMedium)
                    }
                    // 当前已注入渲染层的弹幕条数，让用户确认「这一集加载了多少弹幕」。
                    if (danmakuCount != null) {
                        val formattedCount = LocaleFormatters.formatInteger(danmakuCount)
                        Text(
                            text = appStringResource(AppStrings.player_danmaku_count_status, formattedCount),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            } else {
                Text(
                    text = appStringResource(AppStrings.player_danmaku_unmatched),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

/**
 * [commitOnRelease]：拖动期间只更新本行滑块与数值，松手（含点按、键盘调整结束）才回调一次。
 * 用于每个新值都会让全部可见弹幕重建文字布局与图集的项（描边粗细、字号）；复位仍立即回调。
 */
@Composable
internal fun SliderRow(
    label: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    defaultValue: Float,
    valueFormat: (Float) -> String,
    onValueChange: (Float) -> Unit,
    commitOnRelease: Boolean = false,
) {
    if (commitOnRelease) {
        // 进行中的值只属于本次手势；外部配置变化（如复位或另一入口写入）时放弃未提交的值。
        var pending by remember(value) { mutableStateOf<Float?>(null) }
        SliderRowContent(
            label = label,
            value = pending ?: value,
            valueRange = valueRange,
            resetEnabled = (pending ?: value) != defaultValue,
            valueFormat = valueFormat,
            onReset = { pending = null; onValueChange(defaultValue) },
            onValueChange = { pending = it },
            onValueChangeFinished = {
                val committed = pending
                pending = null
                if (committed != null && committed != value) onValueChange(committed)
            },
        )
    } else {
        SliderRowContent(
            label = label,
            value = value,
            valueRange = valueRange,
            resetEnabled = value != defaultValue,
            valueFormat = valueFormat,
            onReset = { onValueChange(defaultValue) },
            onValueChange = onValueChange,
            onValueChangeFinished = null,
        )
    }
}

@Composable
private fun SliderRowContent(
    label: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    resetEnabled: Boolean,
    valueFormat: (Float) -> String,
    onReset: () -> Unit,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: (() -> Unit)?,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        val formattedValue = valueFormat(value)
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
                text = formattedValue,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            ResetIconButton(
                enabled = resetEnabled,
                onClick = onReset,
            )
        }
        Slider(
            value = value,
            onValueChange = onValueChange,
            valueRange = valueRange,
            onValueChangeFinished = onValueChangeFinished,
            modifier = Modifier.semantics {
                contentDescription = label
                stateDescription = formattedValue
            },
        )
    }
}

@Composable
private fun ResetIconButton(
    enabled: Boolean,
    onClick: () -> Unit,
) {
    YanamixTextButton(
        text = appStringResource(AppStrings.player_danmaku_reset),
        onClick = onClick,
        enabled = enabled,
    )
}

@Composable
private fun FontSelectorRow(
    fonts: List<DanmakuFontEntry>,
    selectedFontId: String?,
    onSelect: (String?) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    // 选中项显示名：命中已导入字体取其 family 名，否则（null 或已被删除）显示「默认」。
    val selectedName = fonts.find { it.id == selectedFontId }?.displayName
        ?: appStringResource(AppStrings.player_danmaku_font_default)
    val dropdownState = appStringResource(
        if (expanded) AppStrings.a11y_state_value_expanded else AppStrings.a11y_state_value_collapsed,
        selectedName,
    )
    Box {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(role = Role.DropdownList) { expanded = true }
                .semantics { stateDescription = dropdownState }
                .padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = appStringResource(AppStrings.player_danmaku_group_font),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = selectedName,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Icon(
                imageVector = Icons.Filled.ArrowDropDown,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text(appStringResource(AppStrings.player_danmaku_font_default)) },
                modifier = Modifier.semantics { selected = selectedFontId == null },
                onClick = {
                    onSelect(null)
                    expanded = false
                },
            )
            fonts.forEach { font ->
                DropdownMenuItem(
                    text = { Text(font.displayName) },
                    modifier = Modifier.semantics { selected = selectedFontId == font.id },
                    onClick = {
                        onSelect(font.id)
                        expanded = false
                    },
                )
            }
        }
    }
}

@Composable
private fun OffsetRow(
    offsetMs: Long,
    onOffsetChange: (Long) -> Unit,
) {
    val offsetSeconds = offsetMs / 1000.0
    val offsetLabel = appStringResource(AppStrings.player_danmaku_offset)
    val formattedOffset = "${LocaleFormatters.formatDecimal(offsetSeconds, fractionDigits = 1)}s"
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = offsetLabel,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = formattedOffset,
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
                contentDescription = appStringResource(AppStrings.player_danmaku_offset_minus),
                enabled = offsetMs > OFFSET_MIN_MS,
                icon = {
                    Icon(imageVector = Icons.Filled.Remove, contentDescription = null)
                },
            )
            Slider(
                value = offsetMs.toFloat(),
                onValueChange = { onOffsetChange(it.toLong()) },
                valueRange = OFFSET_MIN_MS.toFloat()..OFFSET_MAX_MS.toFloat(),
                modifier = Modifier
                    .weight(1f)
                    .semantics {
                        contentDescription = offsetLabel
                        stateDescription = formattedOffset
                    },
            )
            YanamixIconButton(
                onClick = { onOffsetChange((offsetMs + OFFSET_STEP_MS).coerceAtMost(OFFSET_MAX_MS)) },
                contentDescription = appStringResource(AppStrings.player_danmaku_offset_plus),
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
    visible: Boolean,
    state: DanmakuPanelState,
    onManualSearch: (String) -> Unit,
    onManualSelect: (ManualSelectItem) -> Unit,
    onLoadCounts: (ManualCountLoadRequest) -> Unit,
    onActiveTabChanged: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    // 保活：visible 变 false 后先播退场动画再卸载 Popup（targetState 与 currentState 都为 false 才返回）。
    val transitionState = remember { MutableTransitionState(false) }
    transitionState.targetState = visible
    if (!transitionState.targetState && !transitionState.currentState) return

    // 居中定位：优先按 overlay 实测视口居中（桌面 overlay HWND 可能大于真实视口，直接窗口居中会偏）。
    val viewportSize = LocalOverlayViewportSize.current
    val positionProvider = remember(viewportSize) { CenterInViewportPositionProvider(viewportSize) }

    // 用 Popup（focusable）实现 overlay 内模态弹窗，不用平台 Dialog：桌面端 overlay 是独立透明 HWND，
    // 平台 Dialog 会另开窗口逃逸 overlay airspace；Popup 留在 overlay 窗口内（与现有菜单一致）。
    Popup(
        popupPositionProvider = positionProvider,
        onDismissRequest = onDismiss,
        properties = PopupProperties(focusable = true),
    ) {
        val dialogSnackbarManager = remember { AppSnackbarManager() }
        DisposableEffect(dialogSnackbarManager) {
            onDispose {
                dialogSnackbarManager.tryDismissCurrent()
            }
        }
        CompositionLocalProvider(LocalAppSnackbarManager provides dialogSnackbarManager) {
            // 弹窗从中心缩放 + 淡入弹出，退场反向；spring 轻回弹，与面板卡片弹性观感一致。
            AnimatedVisibility(
                visibleState = transitionState,
                enter = fadeIn(tween(DIALOG_ANIM_MS)) + scaleIn(
                    initialScale = 0.88f,
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioLowBouncy,
                        stiffness = Spring.StiffnessMedium,
                    ),
                ),
                exit = fadeOut(tween(DIALOG_ANIM_MS)) + scaleOut(
                    targetScale = 0.9f,
                    animationSpec = tween(DIALOG_ANIM_MS),
                ),
            ) {
                Surface(
                    modifier = Modifier
                        .widthIn(min = 340.dp, max = 500.dp)
                        .padding(24.dp),
                    shape = MaterialTheme.shapes.extraLarge,
                    // 半透明：让下方视频/播放画面隐约透出，与面板分组卡片的悬浮半透观感统一。
                    color = MaterialTheme.colorScheme.surface.copy(alpha = DIALOG_SURFACE_ALPHA),
                    // 不设 tonalElevation：color 非纯 surface，本 Surface 不会被上色；tonalElevation 只会把绝对海拔
                    // 下发给子级，令用默认 surface 色的子组件被叠成更浅的不透明块。与屏蔽词弹窗同口径，仅留 shadowElevation。
                    shadowElevation = 12.dp,
                ) {
                    Column(
                        modifier = Modifier.padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f, fill = false)
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            // 头部：标题+副标题在左，关闭走轻量图标按钮（不再用实心按钮抢主操作「搜索」的视觉层级）。
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = appStringResource(AppStrings.player_danmaku_manual_title),
                                        style = MaterialTheme.typography.titleLarge,
                                    )
                                    Text(
                                        text = appStringResource(AppStrings.player_danmaku_manual_subtitle),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                YanamixIconButton(
                                    onClick = onDismiss,
                                    contentDescription = appStringResource(AppStrings.common_close),
                                    icon = { Icon(imageVector = Icons.Filled.Close, contentDescription = null) },
                                )
                            }
                            ManualSelectionSection(
                                state = state,
                                onManualSearch = onManualSearch,
                                onManualSelect = onManualSelect,
                                onLoadCounts = onLoadCounts,
                                onActiveTabChanged = onActiveTabChanged,
                            )
                        }
                        AppSnackbarHost(
                            manager = dialogSnackbarManager,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }
    }
}

/**
 * 让弹窗在 overlay 实测视口内居中的定位器。桌面端 overlay HWND 可能大于真实可见视口，
 * 直接用 windowSize 居中会把弹窗推到被裁剪的预分配画布里；故优先用下发的 [viewportSize] 居中，
 * 取不到（Zero）时回退窗口居中。
 */
private class CenterInViewportPositionProvider(
    private val viewportSize: IntSize,
) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val boundsSize = viewportSize.takeIf { it.width > 0 && it.height > 0 } ?: windowSize
        val x = (boundsSize.width - popupContentSize.width) / 2
        val y = (boundsSize.height - popupContentSize.height) / 2
        return IntOffset(x, y)
    }
}

@Composable
internal fun ManualSelectionSection(
    state: DanmakuPanelState,
    onManualSearch: (String) -> Unit,
    onManualSelect: (ManualSelectItem) -> Unit,
    onLoadCounts: (ManualCountLoadRequest) -> Unit,
    onActiveTabChanged: (String?) -> Unit = {},
) {
    val latestOnActiveTabChanged by rememberUpdatedState(onActiveTabChanged)
    DisposableEffect(Unit) {
        onDispose { latestOnActiveTabChanged(null) }
    }
    // 初始填充：用户已提交过检索词则沿用；否则用当前媒体的建议番名（suggestedSearchTitle）预填，
    // 省去手动输入。ManualSelectionSection 仅在弹窗可见时进入组合，故此 remember 每次打开都会重跑。
    var searchInput by remember {
        mutableStateOf(state.manualSearchQuery.ifBlank { state.suggestedSearchTitle })
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        YanamixTextField(
            value = searchInput,
            onValueChange = { searchInput = it },
            label = appStringResource(AppStrings.player_danmaku_search_label),
            modifier = Modifier.weight(1f),
        )
        // 搜索按钮用实心图标按钮（放大镜）：比文字按钮省横向空间，给输入框让宽。加载时按钮内转圈+禁用，
        // 无需在下方再放独立 spinner。
        val searchEnabled = searchInput.isNotBlank() && !state.manualSearchLoading
        FilledIconButton(
            onClick = { onManualSearch(searchInput.trim()) },
            enabled = searchEnabled,
        ) {
            if (state.manualSearchLoading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onPrimary,
                )
            } else {
                Icon(
                    imageVector = Icons.Filled.Search,
                    contentDescription = appStringResource(AppStrings.common_search),
                )
            }
        }
    }

    // 按源分 Tab 展示搜索结果（ADR-0032）。每个 DanmakuSourceSearchResult 一个 Tab。
    val results = state.manualSearchResults
    val searchError = state.manualSearchError
    when {
        // 首次搜索失败（尚无结果且不在加载中）：显式展示失败提示，避免回落到「输入番名开始搜索」空占位。
        results.isEmpty() && !state.manualSearchLoading && searchError != null -> {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 120.dp)
                    .padding(vertical = 16.dp),
                contentAlignment = Alignment.Center,
            ) {
                ManualSelectionHint(text = searchError, isError = true)
            }
        }
        // 空态（含首次搜索加载中）：统一为一个与占位等高的稳定容器。旧条件 `isEmpty && !loading`
        // 在「首次点击搜索、results 仍空但 loading=true」时两分支均不命中 → 占位消失 → 居中弹窗
        // 高度从 120dp 塌到 ~0、等结果来了再撑开，视觉「收缩」。此处始终渲染等高容器，按 loading
        // 切换「引导提示」/「搜索中转圈」，保持高度不塌，消除点击搜索后的面板收缩。
        results.isEmpty() -> {
            ManualSelectionEmptyState(loading = state.manualSearchLoading)
        }
        results.isNotEmpty() -> {
            // 有历史结果时再次搜索失败：在旧结果上方显式提示，避免用户误以为搜索成功或未触发。
            if (searchError != null) {
                ManualSelectionHint(text = searchError, isError = true)
            }
            var selectedTab by remember(results) { mutableStateOf(0) }
            val tabCount = results.size
            val safeIndex = selectedTab.coerceIn(0, tabCount - 1)
            TabRow(selectedTabIndex = safeIndex) {
                results.forEachIndexed { index, sourceResult ->
                    Tab(
                        selected = safeIndex == index,
                        onClick = { selectedTab = index },
                        text = {
                            // Tab 标签带命中条数，先让用户看出哪个源有结果再点进去。
                            val count = sourceResult.matches.size
                            Text(
                                text = if (count > 0) "${sourceResult.sourceName} ($count)" else sourceResult.sourceName,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                    )
                }
            }
            val active = results[safeIndex]
            val latestOnLoadCounts by rememberUpdatedState(onLoadCounts)
            // 结果区限高并独立滚动，避免某个源结果过多把整个弹窗撑得很长。用 LazyColumn 仅组合可见行，
            // 切 Tab 时不再一次性组合全部结果行（消除条目多时的切换卡顿）。
            val activeError = active.errorCode?.let { presentDomainErrorCode(it) } ?: active.error
            LaunchedEffect(active.providerId, state.manualSearchGeneration) {
                latestOnActiveTabChanged(active.providerId)
            }
            when {
                activeError != null -> ManualSelectionHint(text = activeError, isError = true)
                active.matches.isEmpty() -> ManualSelectionHint(
                    text = appStringResource(AppStrings.player_danmaku_no_results),
                    isError = false,
                )
                else -> {
                    // 惰性二次排序（ADR-0033 §13）：候选已按 score 降序到达，再以「弹幕数量」做次级排序——
                    // 同分档内弹幕多的靠前；数量未加载（Loading/Failed/未触达）取最小值，不干扰 score 主序。
                    // 仅以 manualCountsSortVersion 为 key：Loading/Failed 迁移不触发 sortedWith，
                    // 仅当批量回写引入或修改了 Loaded 数值时重排一次。
                    val ranked = remember(active.matches, state.manualCountsSortVersion) {
                        sortManualDanmakuMatches(active.matches, state.manualCounts)
                    }
                    val latestRanked by rememberUpdatedState(ranked)
                    val listState = remember(active.providerId, state.manualSearchGeneration) {
                        LazyListState()
                    }
                    // 仅记录用户主动滚动后的位置；当批量回填 Loaded 触发重排时，避免 LazyColumn 追随
                    // 排名下沉的锚点 key 自动向下滚走（既破坏顶部高弹幕条目可见性，也会级联触发整表预拉）。
                    var userScrollIndex by remember(active.providerId, state.manualSearchGeneration) {
                        mutableStateOf(0)
                    }
                    var userScrollOffset by remember(active.providerId, state.manualSearchGeneration) {
                        mutableStateOf(0)
                    }
                    LaunchedEffect(listState) {
                        snapshotFlow {
                            Triple(
                                listState.isScrollInProgress,
                                listState.firstVisibleItemIndex,
                                listState.firstVisibleItemScrollOffset,
                            )
                        }.collect { (scrolling, index, offset) ->
                            if (scrolling) {
                                userScrollIndex = index
                                userScrollOffset = offset
                            }
                        }
                    }
                    LaunchedEffect(active.providerId, state.manualSearchGeneration, state.manualCountsSortVersion) {
                        if (!listState.isScrollInProgress &&
                            (listState.firstVisibleItemIndex != userScrollIndex ||
                                listState.firstVisibleItemScrollOffset != userScrollOffset)
                        ) {
                            listState.requestScrollToItem(userScrollIndex, userScrollOffset)
                        }
                    }
                    // 由 LazyColumn 可见窗口驱动弹幕数量按需加载：仅请求当前可见行 + 视口派生的少量预取行，
                    // 滚动或重排使新行进入视口时增量补拉（已 Loading/Loaded/Failed 的条目在协调器侧跳过）。
                    LaunchedEffect(active.providerId, state.manualSearchGeneration, listState) {
                        snapshotFlow {
                            state.manualCountsSortVersion to listState.layoutInfo.visibleItemsInfo.map { it.index }
                        }
                            .distinctUntilChanged()
                            .collect { (_, visibleIndices) ->
                                val windowMatches = selectVisibleMatchesWithLookahead(latestRanked, visibleIndices)
                                if (windowMatches.isNotEmpty()) {
                                    latestOnLoadCounts(
                                        ManualCountLoadRequest(
                                            providerId = active.providerId,
                                            matches = windowMatches,
                                        ),
                                    )
                                }
                            }
                    }
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 320.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        items(ranked, key = { it.providerId + "::" + it.episodeId }) { match ->
                            MatchResultRow(
                                title = match.title,
                                score = match.score,
                                countState = state.manualCounts[
                                    DanmakuPanelState.countKey(match.providerId, match.episodeId)
                                ],
                                enabled = !state.manualFetchLoading,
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
                            )
                        }
                    }
                }
            }
        }
    }

    // 选集后拉取弹幕的进行态：state 只有全局 manualFetchLoading（不含具体是哪一条），故用一个
    // 全局加载条统一反馈，而非在每一行都画 spinner（会误导成"每条都在加载"）。拉取中结果行禁用。
    if (state.manualFetchLoading) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
            Text(
                text = appStringResource(AppStrings.player_danmaku_loading),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.statusLiveRegion(StatusLiveRegionRole.Progress),
            )
        }
    }

    val manualFetchErrorText = resolveManualFetchErrorText(state, LocalAppDisplayLanguage.current)
    manualFetchErrorText?.let { error ->
        ManualSelectionHint(text = error, isError = true)
    }
}

internal fun resolveManualFetchErrorText(
    state: DanmakuPanelState,
    language: AppDisplayLanguage = AppLanguageSettings.lockedDisplayLanguage,
): String? = state.manualFetchDomainError?.let { presentDomainError(it, language) } ?: state.manualFetchError

/**
 * 单条搜索结果行：左侧标题 + 弹幕数量小徽标 + 匹配度百分比小徽标，整行可点选。
 * 弹幕数量按 [countState] 显示加载中/数量/失败；匹配度做成圆角小徽标便于扫读。
 */
@Composable
private fun MatchResultRow(
    title: String,
    score: Double,
    countState: DanmakuCountState?,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    YanamixListItem(
        title = title,
        enabled = enabled,
        onClick = onClick,
        trailingContent = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                DanmakuCountBadge(countState)
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                ) {
                    Text(
                        text = LocaleFormatters.formatPercent(score),
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }
        },
    )
}

/** 弹幕数量徽标：加载中转圈、成功显示「N 条」、失败显示「—」。数量为空（未触发加载）时不显示。 */
@Composable
private fun DanmakuCountBadge(countState: DanmakuCountState?) {
    when (countState) {
        null -> {}
        DanmakuCountState.Loading -> CircularProgressIndicator(
            strokeWidth = 2.dp,
            modifier = Modifier.size(14.dp),
        )
        is DanmakuCountState.Loaded -> Surface(
            shape = MaterialTheme.shapes.small,
            color = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        ) {
            val formattedCount = LocaleFormatters.formatInteger(countState.count)
            Text(
                text = appStringResource(AppStrings.player_danmaku_count_badge, formattedCount),
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            )
        }
        DanmakuCountState.Failed -> Text(
            text = "—",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** 结果区提示行（错误/空结果）：错误走底部 AppSnackbar，空态用中性色文本。 */
@Composable
private fun ManualSelectionHint(text: String, isError: Boolean) {
    if (isError) {
        val snackbarManager = LocalAppSnackbarManager.current
        DisposableEffect(snackbarManager, text) {
            onDispose {
                snackbarManager?.tryDismissCurrent()
            }
        }
        LaunchedEffect(snackbarManager, text) {
            snackbarManager?.show(
                AppSnackbarMessage(
                    text = text,
                    severity = AppSnackbarSeverity.Error,
                    dedupeKey = "danmaku-manual-search-error:$text",
                ),
            )
        }
    } else {
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .padding(vertical = 8.dp)
                .statusLiveRegion(StatusLiveRegionRole.Status),
        )
    }
}

/** 空态（未搜索 / 首次搜索加载中）：居中图标或转圈 + 提示。保持与结果区可比的稳定 min 高度，
 *  让弹窗在「空态 → 结果」之间只 grow 不 shrink，避免点击搜索后面板收缩。 */
@Composable
private fun ManualSelectionEmptyState(loading: Boolean) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 120.dp)
            .padding(vertical = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (loading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(32.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = appStringResource(AppStrings.player_danmaku_searching),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.statusLiveRegion(StatusLiveRegionRole.Progress),
                )
            } else {
                Icon(
                    imageVector = Icons.Filled.SearchOff,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(32.dp),
                )
                Text(
                    text = appStringResource(AppStrings.player_danmaku_search_prompt),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FilterTagFlow(
    blocklist: List<BlocklistEntry>,
    onToggle: (BlocklistEntry, Boolean) -> Unit,
    onDelete: (BlocklistEntry) -> Unit,
) {
    Text(
        text = appStringResource(AppStrings.player_danmaku_filter_hint),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (blocklist.isEmpty()) {
        Text(
            text = appStringResource(AppStrings.player_danmaku_filter_empty),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    } else {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            blocklist.forEach { entry ->
                YanamixToggleTag(
                    text = entry.pattern,
                    badge = appStringResource(
                        if (entry.isRegex) {
                            AppStrings.player_danmaku_filter_regex_badge
                        } else {
                            AppStrings.player_danmaku_filter_text_badge
                        },
                    ),
                    checked = entry.enabled,
                    accented = entry.isRegex,
                    onCheckedChange = { onToggle(entry, it) },
                    onDelete = { onDelete(entry) },
                    deleteContentDescription = appStringResource(
                        AppStrings.player_danmaku_filter_delete_cd,
                        entry.pattern,
                    ),
                )
            }
        }
    }
}

/** overlay 内仅负责新增规则的 Popup；规则查看、启停和删除已直接放在过滤卡标签区。 */
@Composable
private fun AddFilterDialog(
    visible: Boolean,
    blocklist: List<BlocklistEntry>,
    onAddBlocklistEntry: (String, Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    // 保活：visible 变 false 后先播退场动画再卸载 Popup。
    val transitionState = remember { MutableTransitionState(false) }
    transitionState.targetState = visible
    if (!transitionState.targetState && !transitionState.currentState) return

    val viewportSize = LocalOverlayViewportSize.current
    val positionProvider = remember(viewportSize) { CenterInViewportPositionProvider(viewportSize) }

    // 添加表单输入态：key on visible——每次打开重置为空，避免上次残留。
    var pattern by remember(visible) { mutableStateOf("") }
    var isRegex by remember(visible) { mutableStateOf(false) }

    val trimmed = pattern.trim()
    // 正则非法：runCatching 捕获编译异常。只在标记为正则且非空时校验，避免关键词模式误报。
    val regexInvalid = isRegex && trimmed.isNotEmpty() && runCatching { Regex(trimmed) }.isFailure
    val duplicate = trimmed.isNotEmpty() && blocklist.any { it.pattern == trimmed }
    val confirmEnabled = trimmed.isNotEmpty() && !regexInvalid && !duplicate

    Popup(
        popupPositionProvider = positionProvider,
        onDismissRequest = onDismiss,
        properties = PopupProperties(focusable = true),
    ) {
        AnimatedVisibility(
            visibleState = transitionState,
            enter = fadeIn(tween(DIALOG_ANIM_MS)) + scaleIn(
                initialScale = 0.88f,
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioLowBouncy,
                    stiffness = Spring.StiffnessMedium,
                ),
            ),
            exit = fadeOut(tween(DIALOG_ANIM_MS)) + scaleOut(
                targetScale = 0.9f,
                animationSpec = tween(DIALOG_ANIM_MS),
            ),
        ) {
            Surface(
                modifier = Modifier
                    .widthIn(min = 320.dp, max = 420.dp)
                    .padding(24.dp),
                shape = MaterialTheme.shapes.extraLarge,
                color = MaterialTheme.colorScheme.surface.copy(alpha = DIALOG_SURFACE_ALPHA),
                // 不设 tonalElevation：color 是 surface.copy(alpha) 而非纯 surface，Material3 不会给本 Surface
                // 上色；tonalElevation 唯一作用是把绝对海拔下发给子组件，令任何用默认 surface 色的子级被叠成
                // 更浅的不透明块（暗色主题下 surfaceColorAtElevation 更亮）——这正是用户报的「中央浅色挖空矩形」。
                // 悬浮观感由 shadowElevation 提供即可。
                shadowElevation = 12.dp,
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = appStringResource(AppStrings.player_danmaku_add_filter),
                            style = MaterialTheme.typography.titleLarge,
                            modifier = Modifier.weight(1f).semantics { heading() },
                        )
                        YanamixIconButton(
                            onClick = onDismiss,
                            contentDescription = appStringResource(AppStrings.common_close),
                            icon = { Icon(imageVector = Icons.Filled.Close, contentDescription = null) },
                        )
                    }

                    val validationError = when {
                        regexInvalid -> appStringResource(AppStrings.player_danmaku_filter_regex_invalid)
                        duplicate -> appStringResource(AppStrings.player_danmaku_filter_duplicate)
                        else -> null
                    }
                    YanamixTextField(
                        value = pattern,
                        onValueChange = { pattern = it },
                        label = appStringResource(AppStrings.player_danmaku_filter_pattern_label),
                        isError = validationError != null,
                        supportingText = validationError,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .toggleable(
                                value = isRegex,
                                role = Role.Switch,
                                onValueChange = { isRegex = it },
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = appStringResource(AppStrings.player_danmaku_filter_as_regex),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        androidx.compose.material3.Switch(
                            checked = isRegex,
                            onCheckedChange = null,
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        YanamixTextButton(
                            text = appStringResource(AppStrings.common_cancel),
                            onClick = onDismiss,
                        )
                        YanamixButton(
                            text = appStringResource(AppStrings.common_add),
                            onClick = {
                                onAddBlocklistEntry(trimmed, isRegex)
                                onDismiss()
                            },
                            enabled = confirmEnabled,
                        )
                    }
                }
            }
        }
    }
}

private const val OFFSET_STEP_MS = 500L
private const val OFFSET_MIN_MS = -10_000L
private const val OFFSET_MAX_MS = 10_000L

// 分组卡片底色透明度。低于全不透明，让下方视频从卡片区域隐约透出，形成悬浮观感；
// 又不过低以保证滑块/文字可读。取 0.72 为可读性与透视感的折中。
private const val GROUP_CARD_ALPHA = 0.72f

// 匹配卡内「当前命中状态条」的淡色调容器透明度。卡片本身已半透，状态条再叠一层淡 secondaryContainer
// 需低透明度以免整体过实；取 0.6 让状态块与卡面有轻微区分又不喧宾夺主。
private const val MATCH_STATUS_ALPHA = 0.6f

// 手动选集弹窗底色透明度：让下方播放画面隐约透出，与面板分组卡片的悬浮半透观感统一。
// 取 0.9 高于分组卡片（弹窗承载搜索/结果列表，需更高可读性），仍略透以保持"浮在视频上"的一致质感。
private const val DIALOG_SURFACE_ALPHA = 0.9f

// 手动选集弹窗进出动画时长（毫秒）：淡入淡出与缩放退场的 tween 时长。缩放弹入由 spring 提供弹性。
private const val DIALOG_ANIM_MS = 180

// 分组卡片进出动画：淡入淡出时长与错峰步进（毫秒）。横向位移由 spring 弹性驱动（无固定时长），
// 淡入淡出用 tween 平滑透明度；错峰步进决定各卡逐个弹入/弹出的间隔。
private const val GROUP_ANIM_MS = 160
private const val GROUP_ANIM_STAGGER_MS = 55L

// 面板动画项总数（当前固定 8 项：标题 / 总开关 / 匹配 / 显示 / 字体 / 类型 / 屏蔽词 / 时间轴）。
// 用于收起时"自下而上"错峰的延迟计算（末位 - index）。新增/删减项时同步调整。
private const val GROUP_CARD_COUNT = 8

// 各条形设置复位的目标基准值，取 DanmakuConfig 的字段默认值，与设置页/持久化默认保持单一来源。
private val DEFAULT_CONFIG = DanmakuConfig()
