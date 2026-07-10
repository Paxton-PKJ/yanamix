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
import me.paxton.yanamix.data.settings.SettingsRepository
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.platform.api.storage.SettingsStore

class SettingsStateHolder(
    private val settingsStore: SettingsStore,
    private val settingsRepository: SettingsRepository,
    private val cacheCleaner: CacheCleaner?,
    private val scope: CoroutineScope,
) {
    private val _state = MutableStateFlow<SettingsUiState>(
        SettingsUiState.Content(
            themeMode = settingsRepository.themeMode.value,
            selectedPalette = settingsRepository.selectedPalette.value,
            amoledBlack = settingsRepository.amoledBlack.value,
            dynamicColorEnabled = settingsRepository.dynamicColorEnabled.value,
            libraryDynamicThemeEnabled = settingsRepository.libraryDynamicThemeEnabled.value,
            detailDynamicThemeEnabled = settingsRepository.detailDynamicThemeEnabled.value,
            diagnosticsAvailable = true,
            aggregationEnabled = settingsRepository.aggregationEnabled.value,
            appDisplayLanguage = AppLanguageSettings.lockedDisplayLanguage,
            preferredAudioLanguage = null,
            preferredSubtitleLanguage = null,
        )
    )
    val state: StateFlow<SettingsUiState> = _state.asStateFlow()

    init {
        scope.launch {
            val cacheSize = withContext(Dispatchers.IO) {
                cacheCleaner?.totalSizeBytes() ?: 0L
            }
            val current = _state.value as? SettingsUiState.Content ?: return@launch
            _state.value = current.copy(
                preferredAudioLanguage = settingsStore.readString(PlaybackLanguageSettings.preferredAudioLanguageKey),
                preferredSubtitleLanguage = settingsStore.readString(PlaybackLanguageSettings.preferredSubtitleLanguageKey),
                cacheSizeBytes = cacheSize,
            )
        }
        // 外观入口副标题跟随 SettingsRepository 主题模式 / 色源（调色板）/ AMOLED / 场景动态主题变化实时更新。
        scope.launch {
            settingsRepository.themeMode.collect { mode ->
                val current = _state.value as? SettingsUiState.Content ?: return@collect
                _state.value = current.copy(themeMode = mode)
            }
        }
        scope.launch {
            settingsRepository.selectedPalette.collect { palette ->
                val current = _state.value as? SettingsUiState.Content ?: return@collect
                _state.value = current.copy(selectedPalette = palette)
            }
        }
        scope.launch {
            settingsRepository.amoledBlack.collect { amoled ->
                val current = _state.value as? SettingsUiState.Content ?: return@collect
                _state.value = current.copy(amoledBlack = amoled)
            }
        }
        // 外观入口副标题色源片段随系统强调色开关（dynamicColorEnabled）切换为「系统强调色」/ 调色板名。
        scope.launch {
            settingsRepository.dynamicColorEnabled.collect { enabled ->
                val current = _state.value as? SettingsUiState.Content ?: return@collect
                _state.value = current.copy(dynamicColorEnabled = enabled)
            }
        }
        scope.launch {
            settingsRepository.libraryDynamicThemeEnabled.collect { enabled ->
                val current = _state.value as? SettingsUiState.Content ?: return@collect
                _state.value = current.copy(libraryDynamicThemeEnabled = enabled)
            }
        }
        scope.launch {
            settingsRepository.detailDynamicThemeEnabled.collect { enabled ->
                val current = _state.value as? SettingsUiState.Content ?: return@collect
                _state.value = current.copy(detailDynamicThemeEnabled = enabled)
            }
        }
        // 聚合模式总开关（ADR-0042）：随 SettingsRepository 变化实时反映到设置页开关。
        scope.launch {
            settingsRepository.aggregationEnabled.collect { enabled ->
                val current = _state.value as? SettingsUiState.Content ?: return@collect
                _state.value = current.copy(aggregationEnabled = enabled)
            }
        }
    }

    /** 切换聚合模式总开关（ADR-0042）。先乐观更新再持久化，与其它偏好写入同构。 */
    fun setAggregationEnabled(enabled: Boolean) {
        val current = _state.value as? SettingsUiState.Content ?: return
        _state.value = current.copy(aggregationEnabled = enabled)
        scope.launch { settingsRepository.setAggregationEnabled(enabled) }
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
