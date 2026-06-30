package me.paxton.yanamix.feature.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import me.paxton.yanamix.data.cache.CacheCleaner
import me.paxton.yanamix.data.danmaku.DanmakuSettingsRepository
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore

@Composable
fun SettingsRoute(
    settingsStore: SettingsStore,
    cacheCleaner: CacheCleaner?,
    danmakuSettingsRepository: DanmakuSettingsRepository,
    tokenStore: TokenStore,
    onNavigateToDiagnostics: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val holder = remember(settingsStore, cacheCleaner, danmakuSettingsRepository, tokenStore) {
        SettingsStateHolder(
            settingsStore = settingsStore,
            cacheCleaner = cacheCleaner,
            danmakuSettingsRepository = danmakuSettingsRepository,
            tokenStore = tokenStore,
            scope = scope,
        )
    }
    val state by holder.state.collectAsState()

    SettingsScreen(
        state = state,
        onToggleTheme = { holder.toggleTheme() },
        onPreferredAudioLanguageSelected = holder::selectPreferredAudioLanguage,
        onPreferredSubtitleLanguageSelected = holder::selectPreferredSubtitleLanguage,
        onNavigateToDiagnostics = onNavigateToDiagnostics,
        onClearCache = holder::clearCache,
        onToggleDanmakuSource = holder::toggleDanmakuSource,
        onDeleteDanmakuSource = holder::deleteDanmakuSource,
        onAddDanmakuSource = holder::addDanmakuSource,
        onAddBlocklistEntry = holder::addBlocklistEntry,
        onRemoveBlocklistEntry = holder::removeBlocklistEntry,
        onToggleBlocklistEntry = holder::toggleBlocklistEntry,
    )
}
