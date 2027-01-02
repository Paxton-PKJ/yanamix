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
    // 桌面 MediaMP 配置入口。null=当前端不消费这些配置，主页整行隐藏。
    onNavigateToPlayerSettings: (() -> Unit)? = null,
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
        onNavigateToPlayerSettings = onNavigateToPlayerSettings,
        onNavigateToAbout = onNavigateToAbout,
        onNavigateToLogViewer = onNavigateToLogViewer,
        onClearCache = holder::clearCache,
        onRetryMeasureCache = holder::retryMeasureCache,
        onDismissCacheMeasureError = holder::dismissCacheMeasureError,
        onDismissCacheClearError = holder::dismissCacheClearError,
    )
}
