package me.paxton.yanamix.feature.settings.appearance

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import me.paxton.yanamix.data.settings.SettingsRepository
import me.paxton.yanamix.domain.settings.ThemeMode
import me.paxton.yanamix.domain.settings.ThemePalette

data class AppearanceUiState(
    val themeMode: ThemeMode,
    val selectedPalette: ThemePalette,
    val amoledBlack: Boolean,
    val libraryDynamicThemeEnabled: Boolean,
    val detailDynamicThemeEnabled: Boolean,
)

// 外观设置状态：直接订阅 SettingsRepository 的响应式流，写入走 repository setter（先持久化再更新 flow）。
// P-T1/P-T4 落地主题模式与 AMOLED；P-T2 追加预设调色板色源（selectedPalette）；
// P-T6/P-T8 追加场景动态主题两路独立并列开关（libraryDynamicThemeEnabled / detailDynamicThemeEnabled）。
// 系统强调色开关待 P-T3 补齐后在此扩展。
class AppearanceStateHolder(
    private val repository: SettingsRepository,
    private val scope: CoroutineScope,
) {
    val state: StateFlow<AppearanceUiState> =
        combine(
            repository.themeMode,
            repository.selectedPalette,
            repository.amoledBlack,
            repository.libraryDynamicThemeEnabled,
            repository.detailDynamicThemeEnabled,
        ) { mode, palette, amoled, libraryDynamic, detailDynamic ->
            AppearanceUiState(
                themeMode = mode,
                selectedPalette = palette,
                amoledBlack = amoled,
                libraryDynamicThemeEnabled = libraryDynamic,
                detailDynamicThemeEnabled = detailDynamic,
            )
        }.stateIn(
            scope = scope,
            started = SharingStarted.Eagerly,
            initialValue = AppearanceUiState(
                themeMode = repository.themeMode.value,
                selectedPalette = repository.selectedPalette.value,
                amoledBlack = repository.amoledBlack.value,
                libraryDynamicThemeEnabled = repository.libraryDynamicThemeEnabled.value,
                detailDynamicThemeEnabled = repository.detailDynamicThemeEnabled.value,
            ),
        )

    fun selectThemeMode(mode: ThemeMode) {
        scope.launch { repository.setThemeMode(mode) }
    }

    // 选择预设调色板：走 repository.selectPalette，其内部按 ADR-0031 §2.6 互斥语义
    // 同时关闭系统强调色开关（dynamicColorEnabled=false）——一次点击表达完整意图。
    fun selectPalette(palette: ThemePalette) {
        scope.launch { repository.selectPalette(palette) }
    }

    fun setAmoledBlack(enabled: Boolean) {
        scope.launch { repository.setAmoledBlack(enabled) }
    }

    // 场景动态主题两路开关独立并列（ADR-0031 §4）：媒体库 / 详情页各管自己子树种子色，
    // 互不影响、与 Level 2 色源独立并存，无互斥语义，故各自单独 setter。
    fun setLibraryDynamicThemeEnabled(enabled: Boolean) {
        scope.launch { repository.setLibraryDynamicThemeEnabled(enabled) }
    }

    fun setDetailDynamicThemeEnabled(enabled: Boolean) {
        scope.launch { repository.setDetailDynamicThemeEnabled(enabled) }
    }
}
