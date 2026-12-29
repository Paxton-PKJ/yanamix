package me.paxton.yanamix.appshell

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import me.paxton.yanamix.appshell.navigation.AppNavigationState
import me.paxton.yanamix.appshell.navigation.LocalAppNavigationEntry
import me.paxton.yanamix.appshell.route.AppRoute
import me.paxton.yanamix.data.settings.SettingsRepository
import me.paxton.yanamix.feature.settings.SettingsRoute
import me.paxton.yanamix.feature.settings.SettingsStateHolder
import me.paxton.yanamix.feature.settings.SettingsWriteErrors
import me.paxton.yanamix.feature.settings.AboutInfo
import me.paxton.yanamix.feature.settings.AboutRoute
import me.paxton.yanamix.feature.settings.OpenSourceLicensesRoute
import me.paxton.yanamix.feature.settings.AggregationSettingsRoute
import me.paxton.yanamix.feature.settings.AggregationSettingsStateHolder
import me.paxton.yanamix.feature.settings.MediaLibrarySettingsRoute
import me.paxton.yanamix.feature.settings.MediaLibrarySettingsStateHolder
import me.paxton.yanamix.feature.settings.appearance.AppearanceRoute
import me.paxton.yanamix.feature.settings.appearance.AppearanceStateHolder
import me.paxton.yanamix.ui.adaptive.UiFormFactor
import me.paxton.yanamix.ui.foundation.component.YanamixNavigationLayout
import me.paxton.yanamix.ui.foundation.component.PageBackAction
import androidx.compose.runtime.MutableState

@Composable
internal fun SettingsEntryContent(
    logViewerDetachedState: MutableState<Boolean>,
    logViewerFocusRequestState: MutableState<Int>,
    nav: AppNavigationState,
    padding: PaddingValues,
    settingsHolder: SettingsStateHolder,
    uiFormFactor: UiFormFactor,
) {
    var logViewerDetached by logViewerDetachedState
    var logViewerFocusRequest by logViewerFocusRequestState
    Box(Modifier.fillMaxSize().padding(padding)) {
        SettingsRoute(
            holder = settingsHolder,
            onNavigateToAppearance = { nav.navigateTo(AppRoute.AppearanceSettings) },
            onNavigateToDiagnostics = { nav.navigateTo(AppRoute.Diagnostics) },
            onNavigateToInteraction = { nav.navigateTo(AppRoute.PlayerInteractionSettings) },
            onNavigateToDanmaku = { nav.navigateTo(AppRoute.DanmakuSettings) },
            onNavigateToAggregation = { nav.navigateTo(AppRoute.AggregationSettings) },
            onNavigateToMediaLibrary = { nav.navigateTo(AppRoute.MediaLibrarySettings) },
            // 播放器子页当前仅桌面提供：页内两个分组（播放后端、播放缓存）
            // 都只对桌面的 MediaMP 后端有意义，Android/TV 上会是一个空页。
            // 待 MediaMP 全平台 mpv 内核接入后改为双端提供。
            onNavigateToPlayerBackend = { nav.navigateTo(AppRoute.PlayerBackendSettings) }
                .takeIf { uiFormFactor == UiFormFactor.Desktop },
            onNavigateToAbout = { nav.navigateTo(AppRoute.About) },
            // 日志已弹出为独立窗口时不再开页面，改为把那个窗口提到前台（ADR-0049）。
            // 用户「没有把日志窗口收回」时的期望是回到它，而不是在主窗口再开一个副本。
            onNavigateToLogViewer = {
                if (logViewerDetached) {
                    logViewerFocusRequest += 1
                } else {
                    nav.navigateTo(AppRoute.LogViewer)
                }
            },
        )
    }
}

@Composable
internal fun AppearanceSettingsEntryContent(
    frostedPreviewActiveState: MutableState<Boolean>,
    frostedPreviewExitSignalState: MutableState<Int>,
    nav: AppNavigationState,
    padding: PaddingValues,
    strings: AppShellStrings,
    settingsRepository: SettingsRepository,
    navigationLayout: YanamixNavigationLayout,
    windowContentTopPadding: Dp,
    settingsWriteErrors: SettingsWriteErrors,
    systemBackHandler: @Composable (enabled: Boolean, onBack: () -> Unit) -> Unit,
    syncSheetOpen: Boolean,
    systemAccentArgb: Long?,
) {
    var frostedPreviewActive by frostedPreviewActiveState
    var frostedPreviewExitSignal by frostedPreviewExitSignalState
    val holder = nav.entryHolder(LocalAppNavigationEntry.current) { scope ->
        AppearanceStateHolder(settingsRepository, scope, settingsWriteErrors)
    }
    // 预览态（拖动毛玻璃滑块）时连同顶栏（返回 + 标题）一起淡出，只留被拖拽的拖拽条，
    // 露出整窗真实毛玻璃预览；退出预览缓动复原。与 AppearanceScreen 正文淡出同拍（220ms）。
    val appearanceChromeAlpha by animateFloatAsState(
        targetValue = if (frostedPreviewActive) 0f else 1f,
        animationSpec = tween(durationMillis = 220),
        label = "appearanceChromeAlpha",
    )
    // 预览态时系统返回（Android 返回手势 / 遥控返回）优先退出预览，而非退出页面。
    // 位置固定注册；enabled 仅预览态为 true，非预览态交回默认返回处理。
    // `!syncSheetOpen`：sheet 盖在本页之上时，一次返回应先关 sheet（顶层槽位），
    // 而不是退出预览——深层槽位注册更晚，LIFO 下会压过顶层，故显式让位（同 `!sidebarSorting`）。
    systemBackHandler(frostedPreviewActive && !syncSheetOpen) { frostedPreviewExitSignal += 1 }
    PageBackAction(
        backLabel = AppRoute.AppearanceSettings.backLabel(strings) ?: strings.back,
        // 预览态点返回箭头先退出预览，否则正常导航返回。满足「可通过返回按钮退出预览」。
        onBack = { if (frostedPreviewActive) frostedPreviewExitSignal += 1 else nav.goBack() },
        layout = navigationLayout,
        contentPadding = padding,
        contentTopInset = windowContentTopPadding,
        title = subPageTitleAppearance(),
        chromeAlpha = appearanceChromeAlpha,
    ) { backAwarePadding ->
        Box(Modifier.fillMaxSize().padding(backAwarePadding)) {
            AppearanceRoute(
                holder = holder,
                systemAccentAvailable = systemAccentArgb != null,
                onFrostedPreviewActiveChange = { active -> frostedPreviewActive = active },
                exitPreviewSignal = frostedPreviewExitSignal,
            )
        }
    }
}

@Composable
internal fun AggregationSettingsEntryContent(
    nav: AppNavigationState,
    padding: PaddingValues,
    strings: AppShellStrings,
    settingsRepository: SettingsRepository,
    navigationLayout: YanamixNavigationLayout,
    windowContentTopPadding: Dp,
) {
    val holder = nav.entryHolder(LocalAppNavigationEntry.current) { scope ->
        AggregationSettingsStateHolder(settingsRepository, scope)
    }
    PageBackAction(
        backLabel = AppRoute.AggregationSettings.backLabel(strings) ?: strings.back,
        onBack = { nav.goBack() },
        layout = navigationLayout,
        contentPadding = padding,
        contentTopInset = windowContentTopPadding,
        title = subPageTitleAggregation(),
    ) { backAwarePadding ->
        Box(Modifier.fillMaxSize().padding(backAwarePadding)) {
            AggregationSettingsRoute(holder)
        }
    }
}

@Composable
internal fun MediaLibrarySettingsEntryContent(
    nav: AppNavigationState,
    padding: PaddingValues,
    strings: AppShellStrings,
    settingsRepository: SettingsRepository,
    navigationLayout: YanamixNavigationLayout,
    windowContentTopPadding: Dp,
) {
    val holder = nav.entryHolder(LocalAppNavigationEntry.current) { scope ->
        MediaLibrarySettingsStateHolder(settingsRepository, scope)
    }
    PageBackAction(
        backLabel = AppRoute.MediaLibrarySettings.backLabel(strings) ?: strings.back,
        onBack = { nav.goBack() },
        layout = navigationLayout,
        contentPadding = padding,
        contentTopInset = windowContentTopPadding,
        title = subPageTitleMediaLibrary(),
    ) { backAwarePadding ->
        Box(Modifier.fillMaxSize().padding(backAwarePadding)) {
            MediaLibrarySettingsRoute(holder)
        }
    }
}

@Composable
internal fun AboutEntryContent(
    nav: AppNavigationState,
    padding: PaddingValues,
    strings: AppShellStrings,
    navigationLayout: YanamixNavigationLayout,
    windowContentTopPadding: Dp,
    platformDiagnosticsConfig: PlatformDiagnosticsConfig,
    dataDiagnosticsConfig: DataDiagnosticsConfig,
) {
    PageBackAction(
        backLabel = AppRoute.About.backLabel(strings) ?: strings.back,
        onBack = { nav.goBack() },
        layout = navigationLayout,
        contentPadding = padding,
        contentTopInset = windowContentTopPadding,
        title = subPageTitleAbout(),
    ) { backAwarePadding ->
        Box(Modifier.fillMaxSize().padding(backAwarePadding)) {
            AboutRoute(
                info = AboutInfo(
                    appVersion = YanamixAppVersion,
                    platformType = platformDiagnosticsConfig.platformType,
                    playerBackend = dataDiagnosticsConfig.playerBackend,
                    mediaDataSource = dataDiagnosticsConfig.mediaDataSource,
                ),
                onNavigateToLicenses = { nav.navigateTo(AppRoute.OpenSourceLicenses) },
            )
        }
    }
}

@Composable
internal fun OpenSourceLicensesEntryContent(
    nav: AppNavigationState,
    padding: PaddingValues,
    strings: AppShellStrings,
    navigationLayout: YanamixNavigationLayout,
    windowContentTopPadding: Dp,
) {
    PageBackAction(
        backLabel = AppRoute.OpenSourceLicenses.backLabel(strings) ?: strings.back,
        onBack = { nav.goBack() },
        layout = navigationLayout,
        contentPadding = padding,
        contentTopInset = windowContentTopPadding,
        title = subPageTitleOpenSourceLicenses(),
    ) { backAwarePadding ->
        Box(Modifier.fillMaxSize().padding(backAwarePadding)) {
            OpenSourceLicensesRoute()
        }
    }
}
