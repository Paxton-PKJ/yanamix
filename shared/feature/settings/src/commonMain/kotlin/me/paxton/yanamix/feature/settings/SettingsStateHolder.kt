package me.paxton.yanamix.feature.settings

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.paxton.yanamix.data.cache.CacheMaintenance
import me.paxton.yanamix.data.cache.CacheSizeMeasurement
import me.paxton.yanamix.data.playback.PlaybackLanguageSettings
import me.paxton.yanamix.data.settings.SettingsRepository
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogDomain
import me.paxton.yanamix.platform.api.storage.SettingsStore

class SettingsStateHolder(
    private val settingsStore: SettingsStore,
    private val settingsRepository: SettingsRepository,
    private val cacheMaintenance: CacheMaintenance,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val writeErrors: SettingsWriteErrors = SettingsWriteErrors(),
) {
    private val _state = MutableStateFlow<SettingsUiState>(
        SettingsUiState.Content(
            themeMode = settingsRepository.themeMode.value,
            selectedPalette = settingsRepository.selectedPalette.value,
            amoledBlack = settingsRepository.amoledBlack.value,
            dynamicColorEnabled = settingsRepository.dynamicColorEnabled.value,
            libraryDynamicThemeEnabled = settingsRepository.libraryDynamicThemeEnabled.value,
            detailDynamicThemeEnabled = settingsRepository.detailDynamicThemeEnabled.value,
            frostedPageBackgroundEnabled = settingsRepository.frostedPageBackgroundEnabled.value,
            diagnosticsAvailable = true,
            aggregationEnabled = settingsRepository.aggregationEnabled.value,
            crossServerRecommendationPreferences = settingsRepository.crossServerRecommendationPreferences.value,
            appDisplayLanguage = AppLanguageSettings.lockedDisplayLanguage,
            preferredAudioLanguage = null,
            preferredSubtitleLanguage = null,
        )
    )
    val state: StateFlow<SettingsUiState> = _state.asStateFlow()
    private var measurementGeneration: Long = 0L
    private var audioLanguageEdited: Boolean = false
    private var subtitleLanguageEdited: Boolean = false

    init {
        measureCache()
        scope.launch {
            try {
                val preferredAudioLanguage = settingsStore.readString(PlaybackLanguageSettings.preferredAudioLanguageKey)
                val preferredSubtitleLanguage = settingsStore.readString(PlaybackLanguageSettings.preferredSubtitleLanguageKey)
                val current = _state.value as? SettingsUiState.Content ?: return@launch
                _state.value = current.copy(
                    preferredAudioLanguage = if (audioLanguageEdited) current.preferredAudioLanguage else preferredAudioLanguage,
                    preferredSubtitleLanguage = if (subtitleLanguageEdited) current.preferredSubtitleLanguage else preferredSubtitleLanguage,
                )
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Throwable) {
                writeErrors.reportRead(LogTag, "读取播放语言设置", error)
            }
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
        scope.launch {
            settingsRepository.frostedPageBackgroundEnabled.collect { enabled ->
                val current = _state.value as? SettingsUiState.Content ?: return@collect
                _state.value = current.copy(frostedPageBackgroundEnabled = enabled)
            }
        }
        // 聚合模式总开关（ADR-0042）：随 SettingsRepository 变化实时反映到设置页开关。
        scope.launch {
            settingsRepository.aggregationEnabled.collect { enabled ->
                val current = _state.value as? SettingsUiState.Content ?: return@collect
                _state.value = current.copy(aggregationEnabled = enabled)
            }
        }
        scope.launch {
            settingsRepository.crossServerRecommendationPreferences.collect { preferences ->
                val current = _state.value as? SettingsUiState.Content ?: return@collect
                _state.value = current.copy(crossServerRecommendationPreferences = preferences)
            }
        }
    }

    /** 切换聚合模式总开关（ADR-0042）。先乐观更新再持久化，与其它偏好写入同构。 */
    fun setAggregationEnabled(enabled: Boolean) {
        val current = _state.value as? SettingsUiState.Content ?: return
        _state.value = current.copy(aggregationEnabled = enabled)
        scope.launchSettingsWrite(writeErrors, LogTag, "setAggregationEnabled") {
            settingsRepository.setAggregationEnabled(enabled)
            writeErrors.reportInfo(
                tag = LogTag,
                operation = "settings_updated",
                message = "Updated setting aggregation_enabled=$enabled",
                domain = LogDomain.Library,
                extras = mapOf(
                    LogContext.EXTRA_SETTING_KEY to "aggregation_enabled",
                    LogContext.EXTRA_SETTING_VALUE to enabled.toString(),
                ),
            )
        }
    }

    fun selectPreferredAudioLanguage(languageCode: String?) {
        val current = _state.value as? SettingsUiState.Content ?: return
        audioLanguageEdited = true
        _state.value = current.copy(preferredAudioLanguage = languageCode)
        scope.launchSettingsWrite(writeErrors, LogTag, "selectPreferredAudioLanguage") {
            settingsStore.writeString(PlaybackLanguageSettings.preferredAudioLanguageKey, languageCode)
            val summary = languageCode ?: "default"
            writeErrors.reportInfo(
                tag = LogTag,
                operation = "settings_updated",
                message = "Updated setting preferred_audio_language=$summary",
                domain = LogDomain.Playback,
                extras = mapOf(
                    LogContext.EXTRA_SETTING_KEY to "preferred_audio_language",
                    LogContext.EXTRA_SETTING_VALUE to summary,
                ),
            )
        }
    }

    fun selectPreferredSubtitleLanguage(languageCode: String?) {
        val current = _state.value as? SettingsUiState.Content ?: return
        subtitleLanguageEdited = true
        _state.value = current.copy(preferredSubtitleLanguage = languageCode)
        scope.launchSettingsWrite(writeErrors, LogTag, "selectPreferredSubtitleLanguage") {
            settingsStore.writeString(PlaybackLanguageSettings.preferredSubtitleLanguageKey, languageCode)
            val summary = languageCode ?: "default"
            writeErrors.reportInfo(
                tag = LogTag,
                operation = "settings_updated",
                message = "Updated setting preferred_subtitle_language=$summary",
                domain = LogDomain.Playback,
                extras = mapOf(
                    LogContext.EXTRA_SETTING_KEY to "preferred_subtitle_language",
                    LogContext.EXTRA_SETTING_VALUE to summary,
                ),
            )
        }
    }

    fun retryMeasureCache() {
        val current = _state.value as? SettingsUiState.Content ?: return
        if (current.isClearingCache) return
        measureCache()
    }

    fun dismissCacheMeasureError() {
        val current = _state.value as? SettingsUiState.Content ?: return
        if (current.cacheMeasureError != null) {
            _state.value = current.copy(cacheMeasureError = null)
        }
    }

    fun dismissCacheClearError() {
        val current = _state.value as? SettingsUiState.Content ?: return
        if (current.cacheClearError != null) {
            _state.value = current.copy(cacheClearError = null)
        }
    }

    private fun measureCache() {
        val current = _state.value as? SettingsUiState.Content ?: return
        val generation = ++measurementGeneration
        if (current.cacheMeasureError != null) {
            _state.value = current.copy(cacheMeasureError = null)
        }
        scope.launch {
            var cacheSize: CacheSizeMeasurement? = null
            var cacheMeasurementError: String? = null
            try {
                cacheSize = withContext(ioDispatcher) { cacheMaintenance.measure() }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                cacheMeasurementError = error.message ?: error.toString()
            }
            if (generation != measurementGeneration) return@launch
            val latest = _state.value as? SettingsUiState.Content ?: return@launch
            _state.value = latest.copy(
                cacheSize = cacheSize ?: latest.cacheSize,
                cacheMeasureError = cacheMeasurementError,
            )
        }
    }

    fun clearCache() {
        val current = _state.value as? SettingsUiState.Content ?: return
        val generation = ++measurementGeneration
        _state.value = current.copy(isClearingCache = true, cacheClearError = null)
        scope.launch {
            var newSize: CacheSizeMeasurement? = null
            var clearError: String? = null
            try {
                newSize = withContext(ioDispatcher) {
                    cacheMaintenance.clearAll()
                    cacheMaintenance.measure()
                }
                writeErrors.reportInfo(
                    tag = LogTag,
                    operation = "cache_cleared",
                    message = "Cache clear completed (remainingClearableBytes=${newSize.clearable.totalBytes}, remainingTotalBytes=${newSize.totalBytes})",
                    extras = mapOf(
                        LogContext.EXTRA_SETTING_KEY to "cache_clear",
                        LogContext.EXTRA_SETTING_VALUE to "remaining_bytes=${newSize.totalBytes}",
                    ),
                )
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                clearError = error.message ?: error.toString()
            } finally {
                val latest = _state.value as? SettingsUiState.Content
                if (latest != null && generation == measurementGeneration) {
                    _state.value = latest.copy(
                        cacheSize = newSize ?: latest.cacheSize,
                        isClearingCache = false,
                        cacheMeasureError = if (newSize != null) null else latest.cacheMeasureError,
                        cacheClearError = clearError,
                    )
                }
            }
        }
    }

    private companion object {
        const val LogTag = "SettingsStateHolder"
    }
}
