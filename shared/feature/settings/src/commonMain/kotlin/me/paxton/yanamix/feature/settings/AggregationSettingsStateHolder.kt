package me.paxton.yanamix.feature.settings

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import me.paxton.yanamix.data.settings.SettingsRepository
import me.paxton.yanamix.domain.settings.CrossServerComparisonCriterion
import me.paxton.yanamix.domain.settings.CrossServerAudioCodec
import me.paxton.yanamix.domain.settings.CrossServerHdrType
import me.paxton.yanamix.domain.settings.CrossServerRecommendationMode
import me.paxton.yanamix.domain.settings.CrossServerRecommendationPreferences
import me.paxton.yanamix.domain.settings.CrossServerRecommendationPreset
import me.paxton.yanamix.domain.settings.comparisonOrder
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogDomain
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.ui.foundation.component.moved

class AggregationSettingsStateHolder(
    private val repository: SettingsRepository,
    private val scope: CoroutineScope,
    private val logger: AppLogger? = null,
) {
    private val _state = MutableStateFlow(
        AggregationSettingsUiState(
            aggregationEnabled = repository.aggregationEnabled.value,
            preferences = repository.crossServerRecommendationPreferences.value,
        ),
    )
    val state: StateFlow<AggregationSettingsUiState> = _state.asStateFlow()
    private val preferenceWriteMutex = Mutex()

    init {
        scope.launch {
            repository.aggregationEnabled.collect { enabled ->
                _state.value = _state.value.copy(aggregationEnabled = enabled)
            }
        }
        scope.launch {
            repository.crossServerRecommendationPreferences.collect { preferences ->
                _state.value = _state.value.copy(preferences = preferences)
            }
        }
    }

    fun setAggregationEnabled(enabled: Boolean) {
        scope.launch {
            persist(
                settingKey = "aggregation_enabled",
                settingValue = enabled.toString(),
            ) { repository.setAggregationEnabled(enabled) }
        }
    }

    fun setAutomaticRecommendationEnabled(enabled: Boolean) {
        updatePreferences(
            settingKey = "cross_server_auto_recommendation_enabled",
            settingValue = enabled.toString(),
        ) { copy(automaticServerRecommendationEnabled = enabled) }
    }

    fun setMode(mode: CrossServerRecommendationMode) {
        updatePreferences(
            settingKey = "cross_server_recommendation_mode",
            settingValue = mode.name,
        ) {
            copy(
                mode = mode,
                detailedOrder = if (mode == CrossServerRecommendationMode.Detailed && detailedOrder == null) {
                    basicPreset.comparisonOrder()
                } else {
                    detailedOrder
                },
            )
        }
    }

    fun setBasicPreset(preset: CrossServerRecommendationPreset) {
        updatePreferences(
            settingKey = "cross_server_recommendation_preset",
            settingValue = preset.name,
        ) { copy(basicPreset = preset) }
    }

    fun setDetailedOrder(order: List<CrossServerComparisonCriterion>) {
        updatePreferences(
            settingKey = "cross_server_detailed_order",
            settingValue = order.joinToString(",") { it.name },
        ) { copy(detailedOrder = order) }
    }

    fun moveDetailedCriterion(criterion: CrossServerComparisonCriterion, direction: Int) {
        val order = _state.value.preferences.detailedOrder ?: return
        val fromIndex = order.indexOf(criterion)
        val toIndex = fromIndex + direction
        if (fromIndex < 0 || toIndex !in order.indices) return
        setDetailedOrder(order.moved(fromIndex, toIndex))
    }

    fun resetDetailedOrder() {
        setDetailedOrder(CrossServerRecommendationPreset.VideoQuality.comparisonOrder())
    }

    fun setHdrOrder(order: List<CrossServerHdrType>?) {
        updatePreferences(
            settingKey = "cross_server_hdr_order",
            settingValue = order?.joinToString(",") { it.name } ?: "default",
        ) { copy(hdrOrder = order) }
    }

    fun setAudioCodecOrder(order: List<CrossServerAudioCodec>?) {
        updatePreferences(
            settingKey = "cross_server_audio_codec_order",
            settingValue = order?.joinToString(",") { it.name } ?: "default",
        ) { copy(audioCodecOrder = order) }
    }

    fun clearWriteError() {
        _state.value = _state.value.copy(writeError = null)
    }

    private fun updatePreferences(
        settingKey: String,
        settingValue: String,
        transform: CrossServerRecommendationPreferences.() -> CrossServerRecommendationPreferences,
    ) {
        scope.launch {
            preferenceWriteMutex.withLock {
                val updated = repository.crossServerRecommendationPreferences.value.transform()
                persist(settingKey = settingKey, settingValue = settingValue) {
                    repository.setCrossServerRecommendationPreferences(updated)
                }
            }
        }
    }

    private suspend fun persist(
        settingKey: String,
        settingValue: String,
        write: suspend () -> Unit,
    ) {
        try {
            write()
            _state.value = _state.value.copy(writeError = null)
            logger?.log(
                level = LogLevel.Info,
                tag = LogTag,
                message = "Updated setting $settingKey=$settingValue",
                cause = null,
                context = LogContext(
                    domain = LogDomain.Library,
                    operation = "settings_updated",
                    extras = mapOf(
                        LogContext.EXTRA_SETTING_KEY to settingKey,
                        LogContext.EXTRA_SETTING_VALUE to settingValue,
                    ),
                ),
            )
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Throwable) {
            _state.value = _state.value.copy(writeError = error.message ?: error.toString())
        }
    }

    private companion object {
        const val LogTag = "AggregationSettingsStateHolder"
    }
}
