package me.paxton.yanamix.feature.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue

@Composable
fun SettingsRoute(
    holder: SettingsStateHolder,
    onNavigateToAppearance: () -> Unit,
    onNavigateToDiagnostics: () -> Unit,
    onNavigateToInteraction: () -> Unit,
    onNavigateToDanmaku: () -> Unit,
    onNavigateToAggregation: () -> Unit,
    onNavigateToAbout: () -> Unit,
) {
    val state by holder.state.collectAsState()

    SettingsScreen(
        state = state,
        onNavigateToAppearance = onNavigateToAppearance,
        onPreferredAudioLanguageSelected = holder::selectPreferredAudioLanguage,
        onPreferredSubtitleLanguageSelected = holder::selectPreferredSubtitleLanguage,
        onNavigateToDiagnostics = onNavigateToDiagnostics,
        onNavigateToInteraction = onNavigateToInteraction,
        onNavigateToDanmaku = onNavigateToDanmaku,
        onNavigateToAggregation = onNavigateToAggregation,
        onNavigateToAbout = onNavigateToAbout,
        onClearCache = holder::clearCache,
    )
}
