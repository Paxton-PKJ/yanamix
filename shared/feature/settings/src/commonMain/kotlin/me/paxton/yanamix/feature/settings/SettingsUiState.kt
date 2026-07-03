package me.paxton.yanamix.feature.settings

import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.ThemeMode
import me.paxton.yanamix.domain.settings.ThemePalette

sealed interface SettingsUiState {
    data class Content(
        val themeMode: ThemeMode,
        val selectedPalette: ThemePalette,
        val amoledBlack: Boolean,
        val dynamicColorEnabled: Boolean,
        val libraryDynamicThemeEnabled: Boolean,
        val detailDynamicThemeEnabled: Boolean,
        val diagnosticsAvailable: Boolean,
        val appDisplayLanguage: AppDisplayLanguage,
        val preferredAudioLanguage: String?,
        val preferredSubtitleLanguage: String?,
        val cacheSizeBytes: Long = 0L,
        val isClearingCache: Boolean = false,
    ) : SettingsUiState
}
