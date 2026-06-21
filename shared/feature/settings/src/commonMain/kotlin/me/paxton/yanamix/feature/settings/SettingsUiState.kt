package me.paxton.yanamix.feature.settings

import me.paxton.yanamix.domain.settings.AppDisplayLanguage

sealed interface SettingsUiState {
    data class Content(
        val isDarkTheme: Boolean,
        val diagnosticsAvailable: Boolean,
        val appDisplayLanguage: AppDisplayLanguage,
        val preferredAudioLanguage: String?,
        val preferredSubtitleLanguage: String?,
        val cacheSizeBytes: Long = 0L,
        val isClearingCache: Boolean = false,
    ) : SettingsUiState
}
