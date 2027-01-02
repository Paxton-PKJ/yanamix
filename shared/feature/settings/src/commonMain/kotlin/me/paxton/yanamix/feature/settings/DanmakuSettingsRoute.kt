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
        onToggleEnabled = holder::toggleEnabled,
        onToggleSource = holder::toggleSource,
        onDeleteSource = holder::deleteSource,
        onAddSource = holder::addSource,
        onAddBlocklistEntry = holder::addBlocklistEntry,
        onRemoveBlocklistEntry = holder::removeBlocklistEntry,
        onToggleBlocklistEntry = holder::toggleBlocklistEntry,
        onImportFont = holder::importFont,
        onFontPickResult = holder::handleFontPickResult,
        onDeleteFont = holder::deleteFont,
        onSelectFont = holder::selectFont,
        onDismissFontError = holder::clearFontError,
        onDismissLoadError = holder::clearLoadError,
        onReload = holder::reload,
    )
}
