package me.paxton.yanamix.feature.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue

@Composable
fun AggregationSettingsRoute(holder: AggregationSettingsStateHolder) {
    val state by holder.state.collectAsState()
    AggregationSettingsScreen(
        state = state,
        onAggregationEnabledChange = holder::setAggregationEnabled,
        onAutomaticRecommendationEnabledChange = holder::setAutomaticRecommendationEnabled,
        onModeSelected = holder::setMode,
        onPresetSelected = holder::setBasicPreset,
        onDetailedOrderChanged = holder::setDetailedOrder,
        onMoveCriterion = holder::moveDetailedCriterion,
        onResetDetailedOrder = holder::resetDetailedOrder,
        onHdrOrderChanged = holder::setHdrOrder,
        onAudioCodecOrderChanged = holder::setAudioCodecOrder,
        onDismissError = holder::clearWriteError,
    )
}
