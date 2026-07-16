package me.paxton.yanamix.feature.settings

import me.paxton.yanamix.domain.settings.CrossServerRecommendationPreferences

data class AggregationSettingsUiState(
    val aggregationEnabled: Boolean,
    val preferences: CrossServerRecommendationPreferences,
    val writeError: String? = null,
) {
    val automaticRecommendationControlEnabled: Boolean get() = aggregationEnabled
    val strategyControlsEnabled: Boolean
        get() = aggregationEnabled && preferences.automaticServerRecommendationEnabled
}
