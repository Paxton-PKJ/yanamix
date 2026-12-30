package me.paxton.yanamix.feature.settings

import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppDisplayLanguageSelection
import me.paxton.yanamix.domain.settings.CrossServerRecommendationPreferences
import me.paxton.yanamix.domain.settings.ThemeMode
import me.paxton.yanamix.domain.settings.ThemePalette
import me.paxton.yanamix.data.cache.CacheSizeMeasurement

sealed interface SettingsUiState {
    data class Content(
        val themeMode: ThemeMode,
        val selectedPalette: ThemePalette,
        val amoledBlack: Boolean,
        val dynamicColorEnabled: Boolean,
        val libraryDynamicThemeEnabled: Boolean,
        val detailDynamicThemeEnabled: Boolean,
        val frostedPageBackgroundEnabled: Boolean = true,
        val diagnosticsAvailable: Boolean,
        // 聚合模式总开关（ADR-0042）：app 级布尔，OFF 时四个聚合界面一律不启用。
        val aggregationEnabled: Boolean,
        val crossServerRecommendationPreferences: CrossServerRecommendationPreferences,
        val appDisplayLanguage: AppDisplayLanguage,
        val appDisplayLanguageSelection: AppDisplayLanguageSelection =
            AppDisplayLanguageSelection.Explicit(appDisplayLanguage),
        val preferredAudioLanguage: String?,
        val preferredSubtitleLanguage: String?,
        val cacheSize: CacheSizeMeasurement = CacheSizeMeasurement.Empty,
        val isClearingCache: Boolean = false,
        val cacheClearError: String? = null,
    ) : SettingsUiState
}
