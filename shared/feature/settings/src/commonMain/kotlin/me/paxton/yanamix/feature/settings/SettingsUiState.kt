package me.paxton.yanamix.feature.settings

sealed interface SettingsUiState {
    data class Content(
        val isDarkTheme: Boolean,
        val diagnosticsAvailable: Boolean,
        val preferredAudioLanguage: String?,
        val preferredSubtitleLanguage: String?,
    ) : SettingsUiState
}
