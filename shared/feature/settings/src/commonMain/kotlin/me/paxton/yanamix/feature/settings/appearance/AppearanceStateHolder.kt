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
    val dynamicColorEnabled: Boolean,
    val libraryDynamicThemeEnabled: Boolean,
    val detailDynamicThemeEnabled: Boolean,
)

// 外观设置状态：直接订阅 SettingsRepository 的响应式流，写入走 repository setter（先持久化再更新 flow）。
// P-T1/P-T4 落地主题模式与 AMOLED；P-T2 追加预设调色板色源（selectedPalette）；
// P-T3 追加系统强调色开关（dynamicColorEnabled，与 selectedPalette 双字段互斥，见 ADR-0031 §2.6）；
// P-T6/P-T8 追加场景动态主题两路独立并列开关（libraryDynamicThemeEnabled / detailDynamicThemeEnabled）。
// systemAccentAvailable 不在此 state：它来自平台 SystemAppearanceProvider，feature/settings 不依赖平台层
// （ADR-0031 §1），故由 AppearanceRoute 从 app-shell 接收后作 UI 参数直传 AppearanceScreen。
class AppearanceStateHolder(
    private val repository: SettingsRepository,
    private val scope: CoroutineScope,
) {
    // 6 路异构流合并：超过 combine 的 5 参数重载，用嵌套 combine（3 流 + 3 流，各走类型明确的 3 参数重载，
    // 中间用 Triple 承载）避开 vararg 重载 reified T 推断为交集类型 ThemeMode & ThemePalette & Boolean 的
    // reification 问题；无静默兜底，每路值原样透传。
    val state: StateFlow<AppearanceUiState> =
        combine(
            combine(repository.themeMode, repository.selectedPalette, repository.amoledBlack) { mode, palette, amoled ->
                Triple(mode, palette, amoled)
            },
            combine(
                repository.dynamicColorEnabled,
                repository.libraryDynamicThemeEnabled,
                repository.detailDynamicThemeEnabled,
            ) { dynamic, libraryDynamic, detailDynamic ->
                Triple(dynamic, libraryDynamic, detailDynamic)
            },
        ) { (mode, palette, amoled), (dynamic, libraryDynamic, detailDynamic) ->
            AppearanceUiState(
                themeMode = mode,
                selectedPalette = palette,
                amoledBlack = amoled,
                dynamicColorEnabled = dynamic,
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
                dynamicColorEnabled = repository.dynamicColorEnabled.value,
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

    // 系统强调色开关（ADR-0031 §2.6）：开启后 globalSeed 用系统强调色作种子（app-shell 侧已按
    // dynamicColorEnabled && systemAccentArgb != null 选种子），调色板选择保留为不可用时的回退值
    // （selectPalette 互斥 setter 会同时关本开关，故这里只写本字段不改 selectedPalette）。
    fun setDynamicColorEnabled(enabled: Boolean) {
        scope.launch { repository.setDynamicColorEnabled(enabled) }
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
