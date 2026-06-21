package me.paxton.yanamix.feature.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import me.paxton.yanamix.data.cache.CacheCleaner
import me.paxton.yanamix.platform.api.storage.SettingsStore

@Composable
fun SettingsRoute(
    settingsStore: SettingsStore,
    cacheCleaner: CacheCleaner?,
    onNavigateToDiagnostics: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val holder = remember(settingsStore, cacheCleaner) {
        SettingsStateHolder(settingsStore, cacheCleaner, scope)
    }
    val state by holder.state.collectAsState()

    SettingsScreen(
        state = state,
        onToggleTheme = { holder.toggleTheme() },
        onPreferredAudioLanguageSelected = holder::selectPreferredAudioLanguage,
        onPreferredSubtitleLanguageSelected = holder::selectPreferredSubtitleLanguage,
        onNavigateToDiagnostics = onNavigateToDiagnostics,
        onClearCache = holder::clearCache,
    )
}
