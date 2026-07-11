package me.paxton.yanamix.feature.settings.appearance

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import me.paxton.yanamix.domain.settings.ThemeMode
import me.paxton.yanamix.domain.settings.ThemePalette
import me.paxton.yanamix.ui.foundation.component.SectionHeader
import me.paxton.yanamix.ui.foundation.component.YanamixSegmentedControl
import me.paxton.yanamix.ui.foundation.component.YanamixSwitchRow
import me.paxton.yanamix.ui.foundation.theme.seedColor
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.ui.foundation.theme.spacingXS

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
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
    ) {
        // 标题与返回按钮之间的间隙缩小一半（本次需求④）：标题竖直内边距由 spacingS(8) 减半为 spacingXS(4)。
        // 仅改子页自身标题内边距，不动共享的 pageBackAvoidanceTop（其影响所有 PageBackAction 页面）。
        Text(
            text = strings.screenTitle,
            style = MaterialTheme.typography.headlineMedium,
            modifier = Modifier.padding(horizontal = spacingM, vertical = spacingXS),
        )

        SectionHeader(title = strings.themeModeSection)
        YanamixSegmentedControl(
            options = ThemeMode.entries,
            selected = state.themeMode,
            label = { strings.modeLabel(it) },
            onSelected = onThemeModeSelected,
            modifier = Modifier.padding(horizontal = spacingM, vertical = spacingS),
        )

        // 主题色 = Level 2 色源。ADR-0031 §2.6 双字段互斥：系统强调色与调色板二选一。
        // P-T3：系统强调色开关在「调色板」上方，systemAccentAvailable==false（系统不支持 / 读不到）时置灰不可点；
        // 开启系统强调色后调色板网格置灰不可点（仍显示选中项作回退指示），selectPalette 互斥 setter 会同时关系统强调色。
        // 系统不支持强调色时开关置灰，语义上不存在「开着但实际用调色板」的隐藏兜底。见 ADR-0031 §2.5 / §2.6。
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
            label = { strings.paletteLabel(it) },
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

        // 场景动态主题（ADR-0031 §4）：两路独立并列开关，各管对应子树种子色，与 Level 2 色源独立并存、互不影响。
        // 开关默认关（opt-in）；开启后由 LibraryRoute/DetailsRoute 按封面/推荐图取色派生子树 ColorScheme。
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
    }
}

// 12 组预设调色板色块网格。父级为 verticalScroll，故用 FlowRow 自然换行而非 LazyVerticalGrid（嵌套滚动冲突）。
// enabled=false（系统强调色开启，互斥置灰）时整网格不可选，色块降透明度作禁用视觉，仍显示选中项作回退指示。
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PaletteGrid(
    selected: ThemePalette,
    label: (ThemePalette) -> String,
    onSelected: (ThemePalette) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    FlowRow(
        modifier = modifier,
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

// 单个色块：外圈恒定 56dp 预留选中环空间（选中/未选中尺寸一致，翻选不抖动）。
// 选中环用 onSurface（中性高对比，不受任一种子色色相干扰）；未选中环为透明占位。
// selectable + Role.RadioButton 让读屏正确播报「已选中」，contentDescription 提供调色板名。
// 禁用时色块 alpha 0.38（Material 禁用惯例），selectable enabled=false 阻断点击与读屏交互。
@Composable
private fun PaletteSwatch(
    seedColor: Color,
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    enabled: Boolean = true,
) {
    Box(
        modifier = Modifier
            .size(56.dp)
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .semantics { contentDescription = label }
            .border(
                width = 2.dp,
                color = if (selected) MaterialTheme.colorScheme.onSurface else Color.Transparent,
                shape = CircleShape,
            )
            .padding(6.dp)
            .clip(CircleShape)
            .background(seedColor.copy(alpha = if (enabled) 1f else 0.38f)),
    )
}
