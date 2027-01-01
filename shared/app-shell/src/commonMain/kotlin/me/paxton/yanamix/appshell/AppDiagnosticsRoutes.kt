package me.paxton.yanamix.appshell

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import me.paxton.yanamix.appshell.navigation.AppNavigationState
import me.paxton.yanamix.appshell.route.AppRoute
import me.paxton.yanamix.feature.diagnostics.DiagnosticsRoute
import me.paxton.yanamix.platform.api.PlatformServices
import me.paxton.yanamix.platform.api.diagnostics.DiagnosticBundleBuilder
import me.paxton.yanamix.platform.api.diagnostics.LogsDirectoryStats
import me.paxton.yanamix.platform.api.logging.LogStorage
import me.paxton.yanamix.platform.api.network.NetworkState
import me.paxton.yanamix.ui.adaptive.AdaptiveLayoutSize
import me.paxton.yanamix.ui.adaptive.OrientationUi
import me.paxton.yanamix.ui.adaptive.UiFormFactor
import me.paxton.yanamix.ui.foundation.component.AppSnackbarManager
import me.paxton.yanamix.ui.foundation.component.YanamixNavigationLayout
import me.paxton.yanamix.ui.foundation.component.PageBackAction
import me.paxton.yanamix.ui.adaptive.WindowSizeClass
import me.paxton.yanamix.ui.adaptive.LayoutProfile
import me.paxton.yanamix.ui.adaptive.InputProfile
import me.paxton.yanamix.videoplayer.api.diagnostics.MpvLogStore

@Composable
internal fun DiagnosticsEntryContent(
    nav: AppNavigationState,
    padding: PaddingValues,
    strings: AppShellStrings,
    navigationLayout: YanamixNavigationLayout,
    windowContentTopPadding: Dp,
    orientationUi: OrientationUi,
    uiFormFactor: UiFormFactor,
    windowSizeClass: WindowSizeClass,
    layoutProfile: LayoutProfile,
    inputProfile: InputProfile,
    adaptiveLayoutSize: AdaptiveLayoutSize,
    isTv: Boolean,
    platformServices: PlatformServices,
    platformDiagnosticsConfig: PlatformDiagnosticsConfig,
    dataDiagnosticsConfig: DataDiagnosticsConfig,
    networkState: NetworkState,
    logStorage: LogStorage?,
    mpvLogStore: MpvLogStore?,
    snackbarManager: AppSnackbarManager,
) {
    var logsStatsRefreshKey by remember { mutableIntStateOf(0) }
    var logsDirectoryStats by remember { mutableStateOf(LogsDirectoryStats()) }
    LaunchedEffect(platformServices.fileSystem.directories.logs, logsStatsRefreshKey) {
        logsDirectoryStats = DiagnosticBundleBuilder.inspectLogsDirectory(
            platformServices.fileSystem.directories.logs,
        )
    }

    val exportController = rememberDiagnosticBundleExportController(
        platformServices = platformServices,
        platformDiagnosticsConfig = platformDiagnosticsConfig,
        dataDiagnosticsConfig = dataDiagnosticsConfig,
        networkState = networkState,
        logStorage = logStorage,
        mpvLogStore = mpvLogStore,
        snackbarManager = snackbarManager,
        onExportCompleted = { logsStatsRefreshKey += 1 },
    )

    PageBackAction(
        backLabel = AppRoute.Diagnostics.backLabel(strings) ?: strings.back,
        onBack = { nav.goBack() },
        layout = navigationLayout,
        contentPadding = padding,
        contentTopInset = windowContentTopPadding,
        title = subPageTitleDiagnostics(),
    ) { backAwarePadding ->
        Box(Modifier.fillMaxSize().padding(backAwarePadding)) {
            DiagnosticsRoute(
                windowSizeClass = windowSizeClass,
                layoutProfile = layoutProfile,
                inputProfile = inputProfile,
                adaptiveLayoutSize = adaptiveLayoutSize,
                uiFormFactor = uiFormFactor,
                isTv = isTv,
                orientationUi = orientationUi,
                platformDiagnostics = platformServices.toDiagnosticsUiState(
                    platformDiagnosticsConfig = platformDiagnosticsConfig,
                    dataDiagnosticsConfig = dataDiagnosticsConfig,
                    networkState = networkState,
                    logsDirectoryStats = logsDirectoryStats,
                ),
                onExportDiagnosticBundle = if (exportController.canExport) {
                    exportController.export
                } else {
                    null
                },
                exportInProgress = exportController.exportInProgress,
            )
            DiagnosticExportSavedDialogHost(exportController)
        }
    }
}
