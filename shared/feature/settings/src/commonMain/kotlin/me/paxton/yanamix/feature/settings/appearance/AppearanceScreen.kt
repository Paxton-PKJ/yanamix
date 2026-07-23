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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import me.paxton.yanamix.ui.foundation.component.SectionHeader
import me.paxton.yanamix.ui.foundation.component.YanamixSliderRow
import me.paxton.yanamix.ui.foundation.component.YanamixSwitchRow
import me.paxton.yanamix.ui.foundation.image.AsyncMediaImage
import me.paxton.yanamix.ui.foundation.image.ImageTransitionPolicy
import me.paxton.yanamix.ui.foundation.theme.ThemeMode as FoundationThemeMode
import me.paxton.yanamix.ui.foundation.theme.resolveColorScheme
import me.paxton.yanamix.ui.foundation.theme.seedColor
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
    onFrostedContentScrimChanged: (Float) -> Unit,
    onFrostedSidebarScrimChanged: (Float) -> Unit,
    onFrostedBlurChanged: (Float) -> Unit,
    /**
     * 预览态回调：拖动毛玻璃滑块时置 true。app-shell 据此把「最近一张毛玻璃背景图」喂给真正的导航壳背景层，
     * 让整窗（含侧边栏）呈现与详情页完全一致的毛玻璃预览；松手置 false 复原。见 [AppearanceRoute]。
     */
    onFrostedPreviewActiveChange: (Boolean) -> Unit = {},
) {
    // 当前正在拖拽的毛玻璃滑块类别；非空即预览态（真正的导航壳背景由 app-shell 铺满整窗，本页内容淡出）。
    var draggingSlider by remember { mutableStateOf<FrostedSliderKind?>(null) }
    val previewing = draggingSlider != null
    // 预览态上报 app-shell（驱动真实导航壳背景层）。仅在 draggingSlider 跨越 null 边界时触发。
    LaunchedEffect(previewing) { onFrostedPreviewActiveChange(previewing) }

    // 预览态：设置正文（标题栏之外的一切）淡出到 0，只留被拖拽的滑块拖拽条可见，露出下方整窗毛玻璃预览。
    // 用 alpha 过渡而非增删节点：保持组合树结构稳定，进行中的拖拽手势不因结构变化而中断。淡入淡出各 220ms。
    val contentAlpha by animateFloatAsState(
        targetValue = if (previewing) 0f else 1f,
        animationSpec = tween(durationMillis = 220),
        label = "appearanceContentAlpha",
    )

    // 每个滑块的 onValueChange 记录自身为拖拽项、onValueChangeFinished 清除。预览态下仅被拖拽项 chromeless
    // 显示拖拽条（其余滑块随正文一起淡出）。滑块节点位置在两态间保持稳定，拖拽手势不中断。
    fun sliderRowModifier(kind: FrostedSliderKind): Modifier =
        if (previewing && draggingSlider != kind) Modifier.alpha(0f) else Modifier

    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
        ) {
            // 页面标题已上移至 PageBackAction 顶栏与返回同行。
            // 预览态：整段正文（含所有非拖拽项）淡出，露出下方由 app-shell 铺满整窗的真实毛玻璃预览。
            Column(modifier = Modifier.fillMaxWidth().graphicsLayer { alpha = contentAlpha }) {
                SectionHeader(title = strings.themeModeSection)
                ThemeModePicker(
                    selected = state.themeMode,
                    seedColor = state.selectedPalette.seedColor,
                    label = strings::modeLabel,
                    onSelected = onThemeModeSelected,
                    modifier = Modifier.padding(horizontal = spacingM, vertical = spacingS),
                )

                // 主题色 = Level 2 色源。ADR-0031 §2.6 双字段互斥：系统强调色与调色板二选一。
                // 系统强调色开启后调色板保留当前回退选择，但整体禁用，不制造「开着仍可选色板」的歧义。
                SectionHeader(title = strings.colorSourceSection)
                YanamixSwitchRow(
                    title = strings.systemAccentTitle,
                    summary = strings.systemAccentSummary,
                    checked = state.dynamicColorEnabled,
                    onCheckedChange = onDynamicColorChanged,
                    enabled = systemAccentAvailable,
                )
                Text(
                    text = strings.paletteSectionLabel,
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.padding(horizontal = spacingM, vertical = spacingS),
                )
                PaletteGrid(
                    selected = state.selectedPalette,
                    label = strings::paletteLabel,
                    onSelected = onPaletteSelected,
                    enabled = !state.dynamicColorEnabled,
                    modifier = Modifier.padding(horizontal = spacingM),
                )

                SectionHeader(title = strings.darkModeSection)
                YanamixSwitchRow(
                    title = strings.amoledTitle,
                    summary = strings.amoledSummary,
                    checked = state.amoledBlack,
                    onCheckedChange = onAmoledChanged,
                )

                SectionHeader(title = strings.dynamicThemeSection)
                YanamixSwitchRow(
                    title = strings.libraryDynamicTitle,
                    summary = strings.libraryDynamicSummary,
                    checked = state.libraryDynamicThemeEnabled,
                    onCheckedChange = onLibraryDynamicChanged,
                )
                YanamixSwitchRow(
                    title = strings.detailDynamicTitle,
                    summary = strings.detailDynamicSummary,
                    checked = state.detailDynamicThemeEnabled,
                    onCheckedChange = onDetailDynamicChanged,
                )

                // 媒体库 / 详情整页底：毛玻璃（封面模糊）与纯色 background 二选一。
                SectionHeader(title = strings.pageBackgroundSection)
                YanamixSwitchRow(
                    title = strings.frostedPageBackgroundTitle,
                    summary = strings.frostedPageBackgroundSummary,
                    checked = state.frostedPageBackgroundEnabled,
                    onCheckedChange = onFrostedPageBackgroundChanged,
                )
            }

            // 三个毛玻璃滑块放在淡出正文之外：预览态下正文淡出、被拖拽的滑块仍 chromeless 可见。
            // 仅毛玻璃背景开启时可调（关闭时不参与呈现）。拖动任一滑块 → app-shell 铺满整窗真实预览。
            YanamixSliderRow(
                title = strings.frostedBlurTitle,
                summary = strings.frostedBlurSummary,
                value = state.frostedBackdropBlurDp,
                onValueChange = { draggingSlider = FrostedSliderKind.Blur; onFrostedBlurChanged(it) },
                onValueChangeFinished = { draggingSlider = null },
                valueRange = FrostedBackdropBlurMin..FrostedBackdropBlurMax,
                valueLabel = strings.dpLabel(state.frostedBackdropBlurDp),
                enabled = state.frostedPageBackgroundEnabled,
                chromeless = previewing && draggingSlider == FrostedSliderKind.Blur,
                modifier = sliderRowModifier(FrostedSliderKind.Blur),
            )
            YanamixSliderRow(
                title = strings.frostedContentScrimTitle,
                summary = strings.frostedContentScrimSummary,
                value = state.frostedContentScrimAlpha,
                onValueChange = { draggingSlider = FrostedSliderKind.ContentScrim; onFrostedContentScrimChanged(it) },
                onValueChangeFinished = { draggingSlider = null },
                valueRange = FrostedScrimAlphaMin..FrostedScrimAlphaMax,
                valueLabel = strings.percentLabel(state.frostedContentScrimAlpha),
                enabled = state.frostedPageBackgroundEnabled,
                chromeless = previewing && draggingSlider == FrostedSliderKind.ContentScrim,
                modifier = sliderRowModifier(FrostedSliderKind.ContentScrim),
            )
            YanamixSliderRow(
                title = strings.frostedSidebarScrimTitle,
                summary = strings.frostedSidebarScrimSummary,
                value = state.frostedSidebarScrimAlpha,
                onValueChange = { draggingSlider = FrostedSliderKind.SidebarScrim; onFrostedSidebarScrimChanged(it) },
                onValueChangeFinished = { draggingSlider = null },
                valueRange = FrostedScrimAlphaMin..FrostedScrimAlphaMax,
                valueLabel = strings.percentLabel(state.frostedSidebarScrimAlpha),
                enabled = state.frostedPageBackgroundEnabled,
                chromeless = previewing && draggingSlider == FrostedSliderKind.SidebarScrim,
                modifier = sliderRowModifier(FrostedSliderKind.SidebarScrim),
            )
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
