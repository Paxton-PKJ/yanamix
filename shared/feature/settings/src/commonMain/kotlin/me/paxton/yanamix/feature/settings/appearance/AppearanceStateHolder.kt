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
)

// 外观设置状态：直接订阅 SettingsRepository 的响应式流，写入走 repository setter（先持久化再更新 flow）。
// P-T1/P-T4 落地主题模式与 AMOLED；P-T2 追加预设调色板色源（selectedPalette）。
// 系统强调色开关与场景动态主题待其依赖阶段（P-T3/T6/T8）补齐后在此扩展。
class AppearanceStateHolder(
    private val repository: SettingsRepository,
    private val scope: CoroutineScope,
) {
    val state: StateFlow<AppearanceUiState> =
        combine(
            repository.themeMode,
            repository.selectedPalette,
            repository.amoledBlack,
        ) { mode, palette, amoled ->
            AppearanceUiState(themeMode = mode, selectedPalette = palette, amoledBlack = amoled)
        }.stateIn(
            scope = scope,
            started = SharingStarted.Eagerly,
            initialValue = AppearanceUiState(
                themeMode = repository.themeMode.value,
                selectedPalette = repository.selectedPalette.value,
                amoledBlack = repository.amoledBlack.value,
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
}
