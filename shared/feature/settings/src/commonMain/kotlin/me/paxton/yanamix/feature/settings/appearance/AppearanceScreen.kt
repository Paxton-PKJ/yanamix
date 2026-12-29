package me.paxton.yanamix.feature.settings.appearance

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import me.paxton.yanamix.domain.settings.ThemeMode
import me.paxton.yanamix.domain.settings.ThemePalette
import me.paxton.yanamix.data.settings.SettingsRepository.Companion.FrostedBackdropBlurMax
import me.paxton.yanamix.data.settings.SettingsRepository.Companion.FrostedBackdropBlurMin
import me.paxton.yanamix.data.settings.SettingsRepository.Companion.FrostedScrimAlphaMax
import me.paxton.yanamix.data.settings.SettingsRepository.Companion.FrostedScrimAlphaMin
import me.paxton.yanamix.feature.settings.SettingsSectionHeader
import me.paxton.yanamix.ui.adaptive.formContentWidth
import me.paxton.yanamix.ui.foundation.component.SettingsGroup
import me.paxton.yanamix.ui.foundation.component.SettingsScrollShadowPadding
import me.paxton.yanamix.ui.foundation.component.YanamixSliderRow
import me.paxton.yanamix.ui.foundation.component.YanamixSwitchRow
import me.paxton.yanamix.ui.foundation.theme.ThemeMode as FoundationThemeMode
import kotlin.math.roundToInt
import me.paxton.yanamix.ui.foundation.theme.resolveColorScheme
import me.paxton.yanamix.ui.foundation.theme.seedColor
import me.paxton.yanamix.ui.foundation.theme.spacingL
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.ui.foundation.theme.spacingXS

// 正在拖拽的毛玻璃滑块类别（用于预览态只显示被拖拽的那一条）。
private enum class FrostedSliderKind { Blur, ContentScrim, SidebarScrim }

@Composable
fun AppearanceScreen(
    state: AppearanceUiState,
    strings: AppearanceStrings,
    systemAccentAvailable: Boolean,
    onThemeModeSelected: (ThemeMode) -> Unit,
    onPaletteSelected: (ThemePalette) -> Unit,
    onDynamicColorChanged: (Boolean) -> Unit,
    onAmoledChanged: (Boolean) -> Unit,
    onLibraryDynamicChanged: (Boolean) -> Unit,
    onDetailDynamicChanged: (Boolean) -> Unit,
    onFrostedPageBackgroundChanged: (Boolean) -> Unit,
    // 毛玻璃三项滑块的拖动 / 输入回调：只用于预览，不要求持久化（每帧都会回调）。
    onFrostedContentScrimChanged: (Float) -> Unit,
    onFrostedSidebarScrimChanged: (Float) -> Unit,
    onFrostedBlurChanged: (Float) -> Unit,
    /**
     * 毛玻璃交互结束（松手、输入框失焦、退出预览或离开页面）：调用方此时持久化预览过的值，每次交互只写一次。
     * 对应 YanamixSliderRow KDoc「onValueChangeFinished 时持久化，避免拖动过程高频写盘」。
     */
    onFrostedInteractionFinished: () -> Unit = {},
    /**
     * 预览态回调：拖动毛玻璃滑块时置 true。app-shell 据此把「最近一张毛玻璃背景图」喂给真正的导航壳背景层，
     * 让整窗（含侧边栏）呈现与详情页完全一致的毛玻璃预览；松手置 false 复原。见 [AppearanceRoute]。
     */
    onFrostedPreviewActiveChange: (Boolean) -> Unit = {},
    /**
     * 退出预览信号：app-shell 在预览态收到返回 / Esc 时递增此计数，本页据此退出预览（清拖动 + 清焦点 + 失焦）。
     * 用计数器而非布尔，避免同值不触发；与 [onFrostedPreviewActiveChange] 配合，返回 / Esc 在预览态优先退预览
     * 而非导航离开。
     */
    exitPreviewSignal: Int = 0,
) {
    // 「正在交互的毛玻璃滑块」类别：拖动或其数值框获得焦点时置为对应类别，非空即预览态。
    // 拖动态与焦点态分开记录：拖动结束（松手）不立即退出预览——若此后数值框仍有焦点则保持预览，
    // 直到焦点也移出。这样满足「输入焦点未移出时始终位于预览态」。
    var draggingSlider by remember { mutableStateOf<FrostedSliderKind?>(null) }
    var focusedSlider by remember { mutableStateOf<FrostedSliderKind?>(null) }
    // 当前生效的交互项：优先拖动项，其次聚焦项。决定预览态与「仅显示哪一条滑块」。
    val activeSlider = draggingSlider ?: focusedSlider
    val previewing = activeSlider != null
    // 预览态上报 app-shell（驱动真实导航壳背景层）。仅在 previewing 跨越边界时触发。
    LaunchedEffect(previewing) { onFrostedPreviewActiveChange(previewing) }
    // 预览态结束即一次交互结束：松手、输入框失焦、返回 / Esc 退出预览都经过这里，统一在此持久化。
    // 页面在交互中途离开（未经过 previewing=false）时由 onDispose 兜住，不丢最后的值。
    val latestInteractionFinished by rememberUpdatedState(onFrostedInteractionFinished)
    var wasPreviewing by remember { mutableStateOf(false) }
    LaunchedEffect(previewing) {
        if (wasPreviewing && !previewing) latestInteractionFinished()
        wasPreviewing = previewing
    }
    DisposableEffect(Unit) { onDispose { latestInteractionFinished() } }

    // 退出预览：清拖动 + 清焦点（并让数值框失焦）。供返回 / Esc / 点击空白区调用。
    val focusManager = LocalFocusManager.current
    fun exitPreview() {
        draggingSlider = null
        focusedSlider = null
        focusManager.clearFocus()
    }
    // app-shell 返回 / Esc 触发的退出信号：初值跳过（仅在计数变化时退出）。
    LaunchedEffect(exitPreviewSignal) {
        if (exitPreviewSignal > 0) exitPreview()
    }

    // 预览态：设置正文（标题栏之外的一切）淡出到 0，只留当前交互的滑块拖拽条 + 数值框可见，露出下方整窗毛玻璃预览。
    // 用 alpha 过渡而非增删节点：保持组合树结构稳定，进行中的拖拽手势不因结构变化而中断。淡入淡出各 220ms。
    val contentAlpha by animateFloatAsState(
        targetValue = if (previewing) 0f else 1f,
        animationSpec = tween(durationMillis = 220),
        label = "appearanceContentAlpha",
    )

    // 预览态下仅当前交互项可见（其余滑块随正文一起淡出）。用缓动 alpha 而非瞬切：进入 / 退出预览时非交互
    // 滑块与正文同拍（220ms）淡入淡出，不硬切。滑块节点位置在两态间保持稳定，手势不中断。
    val blurRowAlpha by animateFloatAsState(
        targetValue = if (!previewing || activeSlider == FrostedSliderKind.Blur) 1f else 0f,
        animationSpec = tween(durationMillis = 220),
        label = "blurRowAlpha",
    )
    val contentScrimRowAlpha by animateFloatAsState(
        targetValue = if (!previewing || activeSlider == FrostedSliderKind.ContentScrim) 1f else 0f,
        animationSpec = tween(durationMillis = 220),
        label = "contentScrimRowAlpha",
    )
    val sidebarScrimRowAlpha by animateFloatAsState(
        targetValue = if (!previewing || activeSlider == FrostedSliderKind.SidebarScrim) 1f else 0f,
        animationSpec = tween(durationMillis = 220),
        label = "sidebarScrimRowAlpha",
    )
    // 毛玻璃滑块分组容器：预览态下整段正文淡出后，容器自身底色与投影也一并淡出至 0，
    // 仅留当前交互滑块的拖拽条 + 标题 + 数值百分比可见（非交互滑块由 rowAlphaFor 单独淡出）。
    // 与正文同拍 220ms 过渡，结构稳定不中断进行中的拖拽手势。
    val sliderContainerAlpha by animateFloatAsState(
        targetValue = if (previewing) 0f else 1f,
        animationSpec = tween(durationMillis = 220),
        label = "sliderContainerAlpha",
    )
    fun rowAlphaFor(kind: FrostedSliderKind): Float = when (kind) {
        FrostedSliderKind.Blur -> blurRowAlpha
        FrostedSliderKind.ContentScrim -> contentScrimRowAlpha
        FrostedSliderKind.SidebarScrim -> sidebarScrimRowAlpha
    }

    // 预览态点击空白区退出（需求：可通过点击任意区域退出）。用 pointerInput 在**父层**做「未被子控件消费的 tap」
    // 检测（与侧边栏排序退出同范式）：预览态下点击任意非交互区域（含滚动列表空白、正文淡出区）都触发退出；
    // 点在当前交互滑块 / 数值框上时事件被子控件消费、不触发退出。放在最外层保证覆盖整页空白，而非仅底层被遮挡处。
    val exitOnUnconsumedTap = if (previewing) {
        Modifier.pointerInput(previewing) {
            detectTapGestures { exitPreview() }
        }
    } else {
        Modifier
    }
    // 宽窗下限宽居中：超宽时设置行不再左右拉满；窄于 FormContentMaxWidth 时仍全宽。见 FormContentWidth。
    Box(
        modifier = Modifier
            .fillMaxSize()
            // Esc 退出预览（需求：可通过 esc 退出）：数值框获得焦点时本 Box 为其祖先，Esc 按下先经此预览拦截；
            // 纯拖动（无焦点）场景由点击空白 / 返回按钮覆盖。仅预览态拦截，非预览态放行。
            .onPreviewKeyEvent { event ->
                if (previewing && event.type == KeyEventType.KeyDown && event.key == Key.Escape) {
                    exitPreview()
                    true
                } else {
                    false
                }
            }
            .then(exitOnUnconsumedTap),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier = Modifier
                .formContentWidth()
                .verticalScroll(rememberScrollState())
                // 底部预留 softShadow 外溢空间，避免末尾卡片阴影被 verticalScroll 裁切（见 SettingsScrollShadowPadding）。
                .padding(bottom = SettingsScrollShadowPadding),
        ) {
            // 页面标题已上移至 PageBackAction 顶栏与返回同行。
            // 预览态：整段正文（含所有非拖拽项）淡出，露出下方由 app-shell 铺满整窗的真实毛玻璃预览。
            Column(modifier = Modifier.fillMaxWidth().graphicsLayer { alpha = contentAlpha }) {
                SettingsSectionHeader(title = strings.themeModeSection)
                ThemeModePicker(
                    selected = state.themeMode,
                    seedColor = state.selectedPalette.seedColor,
                    label = strings::modeLabel,
                    onSelected = onThemeModeSelected,
                    modifier = Modifier.padding(horizontal = spacingM, vertical = spacingS),
                )

                // 主题色 = Level 2 色源。ADR-0031 §2.6 双字段互斥：系统强调色与调色板二选一。
                // 系统强调色开启后调色板保留当前回退选择，但整体禁用，不制造「开着仍可选色板」的歧义。
                SettingsSectionHeader(title = strings.colorSourceSection)
                SettingsGroup {
                    entry { pad ->
                        YanamixSwitchRow(
                            title = strings.systemAccentTitle,
                            summary = strings.systemAccentSummary,
                            checked = state.dynamicColorEnabled,
                            onCheckedChange = onDynamicColorChanged,
                            enabled = systemAccentAvailable,
                            containerColor = Color.Transparent,
                            contentPadding = pad,
                        )
                    }
                    // 调色板网格：原生内容模式，自管布局，与开关在同一容器内形成「二选一色源」分组。
                    Column(modifier = Modifier.padding(start = spacingM, end = spacingM, top = spacingM, bottom = spacingL)) {
                        Text(
                            text = strings.paletteSectionLabel,
                            style = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier.padding(bottom = spacingS),
                        )
                        PaletteGrid(
                            selected = state.selectedPalette,
                            label = strings::paletteLabel,
                            onSelected = onPaletteSelected,
                            enabled = !state.dynamicColorEnabled,
                        )
                    }
                }

                SettingsSectionHeader(title = strings.darkModeSection)
                SettingsGroup {
                    entry { pad ->
                        YanamixSwitchRow(
                            title = strings.amoledTitle,
                            summary = strings.amoledSummary,
                            checked = state.amoledBlack,
                            onCheckedChange = onAmoledChanged,
                            containerColor = Color.Transparent,
                            contentPadding = pad,
                        )
                    }
                }

                SettingsSectionHeader(title = strings.dynamicThemeSection)
                SettingsGroup {
                    entry { pad ->
                        YanamixSwitchRow(
                            title = strings.libraryDynamicTitle,
                            summary = strings.libraryDynamicSummary,
                            checked = state.libraryDynamicThemeEnabled,
                            onCheckedChange = onLibraryDynamicChanged,
                            containerColor = Color.Transparent,
                            contentPadding = pad,
                        )
                    }
                    entry { pad ->
                        YanamixSwitchRow(
                            title = strings.detailDynamicTitle,
                            summary = strings.detailDynamicSummary,
                            checked = state.detailDynamicThemeEnabled,
                            onCheckedChange = onDetailDynamicChanged,
                            containerColor = Color.Transparent,
                            contentPadding = pad,
                        )
                    }
                }

                // 媒体库 / 详情整页底：毛玻璃（封面模糊）与纯色 background 二选一。
                SettingsSectionHeader(title = strings.pageBackgroundSection)
            }

            // 毛玻璃页面背景开关 + 三个滑块归入同一分组容器（圆角 + 淡投影，与页面背景分层）。
            // 滑块行自带 surface 被 containerColor=Transparent 抹平，由外层容器统一提供底色。
            // 预览态下容器底色与投影随 sliderContainerAlpha 淡出至 0、行间分隔线同步淡出，
            // 仅留当前交互滑块（chromeless）+ 标题 + 数值百分比可见，露出下方整窗真实毛玻璃预览。
            // 结构稳定，进行中的拖拽手势不中断。开关行随正文一起通过 contentAlpha 淡出。
            SettingsGroup(
                color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = sliderContainerAlpha),
                shadowIntensity = sliderContainerAlpha,
            ) {
                entry { pad ->
                    YanamixSwitchRow(
                        title = strings.frostedPageBackgroundTitle,
                        summary = strings.frostedPageBackgroundSummary,
                        checked = state.frostedPageBackgroundEnabled,
                        onCheckedChange = onFrostedPageBackgroundChanged,
                        containerColor = Color.Transparent,
                        contentPadding = pad,
                        modifier = Modifier.alpha(contentAlpha),
                    )
                }
                entry { pad ->
                    YanamixSliderRow(
                        title = strings.frostedBlurTitle,
                        summary = strings.frostedBlurSummary,
                        value = state.frostedBackdropBlurDp,
                        onValueChange = { draggingSlider = FrostedSliderKind.Blur; onFrostedBlurChanged(it) },
                        onValueChangeFinished = { draggingSlider = null },
                        valueRange = FrostedBackdropBlurMin..FrostedBackdropBlurMax,
                        displayValue = { rangeValueToPercent(it, FrostedBackdropBlurMin, FrostedBackdropBlurMax) },
                        displayToValue = { percentToRangeValue(it, FrostedBackdropBlurMin, FrostedBackdropBlurMax) },
                        displaySuffix = "%",
                        halvePropagationRate = true,
                        onDragStateChange = { if (it) draggingSlider = FrostedSliderKind.Blur },
                        onEditFocusChange = { focusedSlider = if (it) FrostedSliderKind.Blur else null },
                        enabled = state.frostedPageBackgroundEnabled,
                        chromeless = previewing && activeSlider == FrostedSliderKind.Blur,
                        containerColor = Color.Transparent,
                        contentPadding = pad,
                        modifier = Modifier.alpha(rowAlphaFor(FrostedSliderKind.Blur)),
                    )
                }
                entry { pad ->
                    YanamixSliderRow(
                        title = strings.frostedContentScrimTitle,
                        summary = strings.frostedContentScrimSummary,
                        value = state.frostedContentScrimAlpha,
                        onValueChange = { draggingSlider = FrostedSliderKind.ContentScrim; onFrostedContentScrimChanged(it) },
                        onValueChangeFinished = { draggingSlider = null },
                        valueRange = FrostedScrimAlphaMin..FrostedScrimAlphaMax,
                        displayValue = { scrimAlphaToPercent(it) },
                        displayToValue = { percentToScrimAlpha(it) },
                        displaySuffix = "%",
                        halvePropagationRate = true,
                        onDragStateChange = { if (it) draggingSlider = FrostedSliderKind.ContentScrim },
                        onEditFocusChange = { focusedSlider = if (it) FrostedSliderKind.ContentScrim else null },
                        enabled = state.frostedPageBackgroundEnabled,
                        chromeless = previewing && activeSlider == FrostedSliderKind.ContentScrim,
                        containerColor = Color.Transparent,
                        contentPadding = pad,
                        modifier = Modifier.alpha(rowAlphaFor(FrostedSliderKind.ContentScrim)),
                    )
                }
                entry { pad ->
                    YanamixSliderRow(
                        title = strings.frostedSidebarScrimTitle,
                        summary = strings.frostedSidebarScrimSummary,
                        value = state.frostedSidebarScrimAlpha,
                        onValueChange = { draggingSlider = FrostedSliderKind.SidebarScrim; onFrostedSidebarScrimChanged(it) },
                        onValueChangeFinished = { draggingSlider = null },
                        valueRange = FrostedScrimAlphaMin..FrostedScrimAlphaMax,
                        displayValue = { scrimAlphaToPercent(it) },
                        displayToValue = { percentToScrimAlpha(it) },
                        displaySuffix = "%",
                        halvePropagationRate = true,
                        onDragStateChange = { if (it) draggingSlider = FrostedSliderKind.SidebarScrim },
                        onEditFocusChange = { focusedSlider = if (it) FrostedSliderKind.SidebarScrim else null },
                        enabled = state.frostedPageBackgroundEnabled,
                        chromeless = previewing && activeSlider == FrostedSliderKind.SidebarScrim,
                        containerColor = Color.Transparent,
                        contentPadding = pad,
                        modifier = Modifier.alpha(rowAlphaFor(FrostedSliderKind.SidebarScrim)),
                    )
                }
            }
        }
    }
}

@Composable
private fun ThemeModePicker(
    selected: ThemeMode,
    seedColor: Color,
    label: (ThemeMode) -> String,
    onSelected: (ThemeMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    val lightScheme = remember(seedColor) {
        resolveColorScheme(FoundationThemeMode.Light, systemInDark = false, seed = seedColor, amoled = false)
    }
    val darkScheme = remember(seedColor) {
        resolveColorScheme(FoundationThemeMode.Dark, systemInDark = true, seed = seedColor, amoled = false)
    }

    Box(
        modifier = modifier.fillMaxWidth(),
        contentAlignment = Alignment.TopCenter,
    ) {
        Row(
            modifier = Modifier.widthIn(max = 620.dp).fillMaxWidth().selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(spacingS),
            verticalAlignment = Alignment.Top,
        ) {
            ThemeMode.entries.forEach { mode ->
                ThemeModePreviewCard(
                    mode = mode,
                    label = label(mode),
                    selected = mode == selected,
                    lightScheme = lightScheme,
                    darkScheme = darkScheme,
                    onClick = { onSelected(mode) },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun ThemeModePreviewCard(
    mode: ThemeMode,
    label: String,
    selected: Boolean,
    lightScheme: ColorScheme,
    darkScheme: ColorScheme,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .clip(MaterialTheme.shapes.extraLarge)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .semantics { contentDescription = label },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(spacingXS),
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth().aspectRatio(0.86f),
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surfaceContainer,
            border = BorderStroke(
                width = if (selected) 3.dp else 1.dp,
                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
            ),
        ) {
            when (mode) {
                ThemeMode.Light -> ThemePreviewPane(lightScheme)
                ThemeMode.Dark -> ThemePreviewPane(darkScheme)
                ThemeMode.Auto -> Row(Modifier.fillMaxSize()) {
                    Box(modifier = Modifier.weight(1f).fillMaxSize()) { ThemePreviewPane(lightScheme) }
                    Box(modifier = Modifier.weight(1f).fillMaxSize()) { ThemePreviewPane(darkScheme) }
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            RadioButton(selected = selected, onClick = null)
            Text(text = label, style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
private fun ThemePreviewPane(scheme: ColorScheme) {
    // 预览直接使用真实主题解析出的 ColorScheme 语义色，使预览尽量贴近应用实际渲染效果。
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(scheme.surface)
            .padding(spacingS),
        verticalArrangement = Arrangement.spacedBy(spacingXS),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(22.dp)
                .clip(MaterialTheme.shapes.small)
                .background(scheme.primaryContainer)
                .padding(spacingXS),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(spacingXS),
        ) {
            Box(Modifier.size(10.dp).clip(CircleShape).background(scheme.primary))
            Box(Modifier.weight(1f).height(5.dp).clip(CircleShape).background(scheme.onPrimaryContainer.copy(alpha = 0.5f)))
        }
        Box(Modifier.fillMaxWidth(0.78f).height(7.dp).clip(CircleShape).background(scheme.secondaryContainer))
        Box(Modifier.fillMaxWidth(0.58f).height(7.dp).clip(CircleShape).background(scheme.tertiaryContainer))
        Box(Modifier.fillMaxWidth().weight(1f))
        Row(horizontalArrangement = Arrangement.spacedBy(spacingXS), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(14.dp).clip(CircleShape).background(scheme.primary))
            Box(Modifier.weight(1f).height(14.dp).clip(CircleShape).background(scheme.primaryContainer))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PaletteGrid(
    selected: ThemePalette,
    label: (ThemePalette) -> String,
    onSelected: (ThemePalette) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Box(
        modifier = modifier.fillMaxWidth(),
        contentAlignment = Alignment.TopCenter,
    ) {
        FlowRow(
            modifier = Modifier.widthIn(max = 620.dp).fillMaxWidth().selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(spacingS),
            verticalArrangement = Arrangement.spacedBy(spacingS),
        ) {
            ThemePalette.entries.forEach { palette ->
                PaletteSwatch(
                    seedColor = palette.seedColor,
                    label = label(palette),
                    selected = palette == selected,
                    enabled = enabled,
                    onClick = { onSelected(palette) },
                )
            }
        }
    }
}

@Composable
private fun PaletteSwatch(
    seedColor: Color,
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    enabled: Boolean = true,
) {
    val swatchColors = remember(seedColor) {
        listOf(
            lerp(seedColor, Color.White, 0.42f),
            lerp(seedColor, Color.White, 0.12f),
            lerp(seedColor, Color.Black, 0.12f),
            lerp(seedColor, Color.Black, 0.34f),
        )
    }
    Box(
        modifier = Modifier
            .size(76.dp)
            .alpha(if (enabled) 1f else 0.38f)
            .clip(MaterialTheme.shapes.large)
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .semantics { contentDescription = label }
            .border(
                width = if (selected) 2.dp else 1.dp,
                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                shape = MaterialTheme.shapes.large,
            )
            .padding(5.dp)
            .clip(MaterialTheme.shapes.medium),
        contentAlignment = Alignment.Center,
    ) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.weight(1f)) {
                Box(Modifier.weight(1f).fillMaxSize().background(swatchColors[0]))
                Box(Modifier.weight(1f).fillMaxSize().background(swatchColors[1]))
            }
            Row(Modifier.weight(1f)) {
                Box(Modifier.weight(1f).fillMaxSize().background(swatchColors[2]))
                Box(Modifier.weight(1f).fillMaxSize().background(swatchColors[3]))
            }
        }
        if (selected) {
            Surface(
                modifier = Modifier.size(28.dp),
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                shadowElevation = 2.dp,
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(imageVector = Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                }
            }
        }
    }
}
