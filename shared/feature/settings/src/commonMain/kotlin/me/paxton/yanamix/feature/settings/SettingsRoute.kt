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
) {
    val state by holder.state.collectAsState()

    SettingsScreen(
        state = state,
        onNavigateToAppearance = onNavigateToAppearance,
        onPreferredAudioLanguageSelected = holder::selectPreferredAudioLanguage,
        onPreferredSubtitleLanguageSelected = holder::selectPreferredSubtitleLanguage,
        onNavigateToDiagnostics = onNavigateToDiagnostics,
        onNavigateToInteraction = onNavigateToInteraction,
        onClearCache = holder::clearCache,
        onToggleDanmakuSource = holder::toggleDanmakuSource,
        onDeleteDanmakuSource = holder::deleteDanmakuSource,
        onAddDanmakuSource = holder::addDanmakuSource,
        onAddBlocklistEntry = holder::addBlocklistEntry,
        onRemoveBlocklistEntry = holder::removeBlocklistEntry,
        onToggleBlocklistEntry = holder::toggleBlocklistEntry,
        onImportDanmakuFont = holder::importDanmakuFont,
        onDeleteDanmakuFont = holder::deleteDanmakuFont,
        onSelectDanmakuFont = holder::selectDanmakuFont,
        onToggleDanmakuBold = holder::toggleDanmakuBold,
        onDismissDanmakuFontError = holder::clearDanmakuFontError,
        onToggleAggregationEnabled = holder::setAggregationEnabled,
    )
}
