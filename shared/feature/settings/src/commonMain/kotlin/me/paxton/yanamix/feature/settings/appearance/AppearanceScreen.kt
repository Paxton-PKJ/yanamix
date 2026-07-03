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

@Composable
fun AppearanceScreen(
    state: AppearanceUiState,
    strings: AppearanceStrings,
    onThemeModeSelected: (ThemeMode) -> Unit,
    onPaletteSelected: (ThemePalette) -> Unit,
    onAmoledChanged: (Boolean) -> Unit,
    onLibraryDynamicChanged: (Boolean) -> Unit,
    onDetailDynamicChanged: (Boolean) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
    ) {
        Text(
            text = strings.screenTitle,
            style = MaterialTheme.typography.headlineMedium,
            modifier = Modifier.padding(horizontal = spacingM, vertical = spacingS),
        )

        SectionHeader(title = strings.themeModeSection)
        YanamixSegmentedControl(
            options = ThemeMode.entries,
            selected = state.themeMode,
            label = { strings.modeLabel(it) },
            onSelected = onThemeModeSelected,
            modifier = Modifier.padding(horizontal = spacingM, vertical = spacingS),
        )

        // 主题色 = Level 2 色源。P-T2 只落地预设调色板；系统强调色开关待 P-T3（动态色彩）补齐后
        // 加在「调色板」上方，届时按 ADR-0031 §2.6 互斥语义把网格置灰。见 ADR-0031 §2.5 / §3.4。
        SectionHeader(title = strings.colorSourceSection)
        Text(
            text = strings.paletteSectionLabel,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.padding(horizontal = spacingM, vertical = spacingS),
        )
        PaletteGrid(
            selected = state.selectedPalette,
            label = { strings.paletteLabel(it) },
            onSelected = onPaletteSelected,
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
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PaletteGrid(
    selected: ThemePalette,
    label: (ThemePalette) -> String,
    onSelected: (ThemePalette) -> Unit,
    modifier: Modifier = Modifier,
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
                onClick = { onSelected(palette) },
            )
        }
    }
}

// 单个色块：外圈恒定 56dp 预留选中环空间（选中/未选中尺寸一致，翻选不抖动）。
// 选中环用 onSurface（中性高对比，不受任一种子色色相干扰）；未选中环为透明占位。
// selectable + Role.RadioButton 让读屏正确播报「已选中」，contentDescription 提供调色板名。
@Composable
private fun PaletteSwatch(
    seedColor: Color,
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(56.dp)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .semantics { contentDescription = label }
            .border(
                width = 2.dp,
                color = if (selected) MaterialTheme.colorScheme.onSurface else Color.Transparent,
                shape = CircleShape,
            )
            .padding(6.dp)
            .clip(CircleShape)
            .background(seedColor),
    )
}
