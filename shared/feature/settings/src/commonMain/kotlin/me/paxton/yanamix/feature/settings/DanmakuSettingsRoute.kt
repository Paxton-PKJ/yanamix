package me.paxton.yanamix.feature.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue

@Composable
fun DanmakuSettingsRoute(
    holder: DanmakuSettingsStateHolder,
) {
    val state by holder.state.collectAsState()
    DanmakuSettingsScreen(
        state = state,
        onToggleSource = holder::toggleSource,
        onDeleteSource = holder::deleteSource,
        onAddSource = holder::addSource,
        onAddBlocklistEntry = holder::addBlocklistEntry,
        onRemoveBlocklistEntry = holder::removeBlocklistEntry,
        onToggleBlocklistEntry = holder::toggleBlocklistEntry,
        onImportFont = holder::importFont,
        onDeleteFont = holder::deleteFont,
        onSelectFont = holder::selectFont,
        onToggleBold = holder::toggleBold,
        onDismissFontError = holder::clearFontError,
    )
}
