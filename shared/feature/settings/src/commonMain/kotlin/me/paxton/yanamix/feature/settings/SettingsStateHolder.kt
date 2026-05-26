package me.paxton.yanamix.feature.settings

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import me.paxton.yanamix.platform.api.storage.SettingsStore

class SettingsStateHolder(
    private val settingsStore: SettingsStore,
    scope: CoroutineScope,
) {
    private val _state = MutableStateFlow<SettingsUiState>(
        SettingsUiState.Content(isDarkTheme = true, diagnosticsAvailable = true)
    )
    val state: StateFlow<SettingsUiState> = _state.asStateFlow()

    init {
        scope.launch {
            val dark = settingsStore.readBoolean("dark_theme") ?: true
            _state.value = SettingsUiState.Content(
                isDarkTheme = dark,
                diagnosticsAvailable = true,
            )
        }
    }

    fun toggleTheme() {
        val current = _state.value as? SettingsUiState.Content ?: return
        // Stage 2: theme is always dark, toggle is recorded but doesn't change UI
        _state.value = current.copy(isDarkTheme = !current.isDarkTheme)
    }
}
