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
    onNavigateToMediaLibrary: () -> Unit,
    // 播放器子页入口（桌面播放后端选择）。null=当前端不提供，主页整行隐藏。
    onNavigateToPlayerBackend: (() -> Unit)? = null,
    onNavigateToAbout: () -> Unit,
    onNavigateToLogViewer: () -> Unit,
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
        onNavigateToMediaLibrary = onNavigateToMediaLibrary,
        onNavigateToPlayerBackend = onNavigateToPlayerBackend,
        onNavigateToAbout = onNavigateToAbout,
        onNavigateToLogViewer = onNavigateToLogViewer,
        onClearCache = holder::clearCache,
    )
}
