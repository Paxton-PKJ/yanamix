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
import me.paxton.yanamix.ui.foundation.component.moved
import me.paxton.yanamix.ui.foundation.i18n.OperationalErrorCode
import me.paxton.yanamix.ui.foundation.i18n.presentOperationalError

class AggregationSettingsStateHolder(
    private val repository: SettingsRepository,
    private val scope: CoroutineScope,
    private val writeErrors: SettingsWriteErrors = SettingsWriteErrors(),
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
            persist("setAggregationEnabled") { repository.setAggregationEnabled(enabled) }
        }
    }

    fun setAutomaticRecommendationEnabled(enabled: Boolean) {
        updatePreferences { copy(automaticServerRecommendationEnabled = enabled) }
    }

    fun setMode(mode: CrossServerRecommendationMode) {
        updatePreferences {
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
        updatePreferences { copy(basicPreset = preset) }
    }

    fun setDetailedOrder(order: List<CrossServerComparisonCriterion>) {
        updatePreferences { copy(detailedOrder = order) }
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
        updatePreferences { copy(hdrOrder = order) }
    }

    fun setAudioCodecOrder(order: List<CrossServerAudioCodec>?) {
        updatePreferences { copy(audioCodecOrder = order) }
    }

    fun clearWriteError() {
        _state.value = _state.value.copy(writeError = null)
    }

    private fun updatePreferences(
        transform: CrossServerRecommendationPreferences.() -> CrossServerRecommendationPreferences,
    ) {
        scope.launch {
            preferenceWriteMutex.withLock {
                val updated = repository.crossServerRecommendationPreferences.value.transform()
                persist("setCrossServerRecommendationPreferences") {
                    repository.setCrossServerRecommendationPreferences(updated)
                }
            }
        }
    }

    private suspend fun persist(operation: String, write: suspend () -> Unit) {
        try {
            write()
            _state.value = _state.value.copy(writeError = null)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Throwable) {
            writeErrors.logSanitizedWrite(LogTag, operation, error)
            _state.value = _state.value.copy(
                writeError = presentOperationalError(OperationalErrorCode.SettingsSaveFailed),
            )
        }
    }

    private companion object {
        const val LogTag = "AggregationSettingsStateHolder"
    }
}
