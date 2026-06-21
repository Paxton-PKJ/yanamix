package me.paxton.yanamix.feature.settings

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.paxton.yanamix.data.cache.CacheCleaner
import me.paxton.yanamix.data.playback.PlaybackLanguageSettings
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.platform.api.storage.SettingsStore

class SettingsStateHolder(
    private val settingsStore: SettingsStore,
    private val cacheCleaner: CacheCleaner?,
    private val scope: CoroutineScope,
) {
    private val _state = MutableStateFlow<SettingsUiState>(
        SettingsUiState.Content(
            isDarkTheme = true,
            diagnosticsAvailable = true,
            appDisplayLanguage = AppLanguageSettings.lockedDisplayLanguage,
            preferredAudioLanguage = null,
            preferredSubtitleLanguage = null,
        )
    )
    val state: StateFlow<SettingsUiState> = _state.asStateFlow()

    init {
        scope.launch {
            val dark = settingsStore.readBoolean("dark_theme") ?: true
            val cacheSize = withContext(Dispatchers.IO) {
                cacheCleaner?.totalSizeBytes() ?: 0L
            }
            _state.value = SettingsUiState.Content(
                isDarkTheme = dark,
                diagnosticsAvailable = true,
                appDisplayLanguage = AppLanguageSettings.lockedDisplayLanguage,
                preferredAudioLanguage = settingsStore.readString(PlaybackLanguageSettings.preferredAudioLanguageKey),
                preferredSubtitleLanguage = settingsStore.readString(PlaybackLanguageSettings.preferredSubtitleLanguageKey),
                cacheSizeBytes = cacheSize,
            )
        }
    }

    fun toggleTheme() {
        val current = _state.value as? SettingsUiState.Content ?: return
        _state.value = current.copy(isDarkTheme = !current.isDarkTheme)
    }

    fun selectPreferredAudioLanguage(languageCode: String?) {
        val current = _state.value as? SettingsUiState.Content ?: return
        _state.value = current.copy(preferredAudioLanguage = languageCode)
        scope.launch {
            settingsStore.writeString(PlaybackLanguageSettings.preferredAudioLanguageKey, languageCode)
        }
    }

    fun selectPreferredSubtitleLanguage(languageCode: String?) {
        val current = _state.value as? SettingsUiState.Content ?: return
        _state.value = current.copy(preferredSubtitleLanguage = languageCode)
        scope.launch {
            settingsStore.writeString(PlaybackLanguageSettings.preferredSubtitleLanguageKey, languageCode)
        }
    }

    fun clearCache() {
        val current = _state.value as? SettingsUiState.Content ?: return
        _state.value = current.copy(isClearingCache = true)
        scope.launch {
            withContext(Dispatchers.IO) {
                cacheCleaner?.clearAll()
            }
            val newSize = withContext(Dispatchers.IO) {
                cacheCleaner?.totalSizeBytes() ?: 0L
            }
            val latest = _state.value as? SettingsUiState.Content ?: return@launch
            _state.value = latest.copy(
                cacheSizeBytes = newSize,
                isClearingCache = false,
            )
        }
    }
}
