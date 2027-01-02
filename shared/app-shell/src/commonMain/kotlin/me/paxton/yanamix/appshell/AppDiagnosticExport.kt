package me.paxton.yanamix.appshell

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.paxton.yanamix.platform.api.PlatformServices
import me.paxton.yanamix.platform.api.diagnostics.DiagnosticBundleExporter
import me.paxton.yanamix.platform.api.diagnostics.DiagnosticBundleRequest
import me.paxton.yanamix.platform.api.diagnostics.DiagnosticExportResult
import me.paxton.yanamix.platform.api.diagnostics.DiagnosticManifestInfo
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.logging.LogLevelController
import me.paxton.yanamix.platform.api.logging.LogStorage
import me.paxton.yanamix.platform.api.logging.PersistentLogStorage
import me.paxton.yanamix.platform.api.network.NetworkState
import me.paxton.yanamix.ui.foundation.component.AppSnackbarManager
import me.paxton.yanamix.ui.foundation.component.AppSnackbarMessage
import me.paxton.yanamix.ui.foundation.component.AppSnackbarSeverity
import me.paxton.yanamix.ui.foundation.component.YanamixDialog
import me.paxton.yanamix.ui.foundation.component.YanamixDialogActions
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.appStringResource
import me.paxton.yanamix.videoplayer.api.diagnostics.MpvLogStore
import org.koin.compose.getKoin

internal class DiagnosticExportController(
    val canExport: Boolean,
    val exportInProgress: Boolean,
    val export: () -> Unit,
    val savedDialogResult: DiagnosticExportResult.Saved?,
    val dismissSavedDialog: () -> Unit,
    val copySavedSummary: () -> Unit,
    val savedDialogSnackbarManager: AppSnackbarManager = AppSnackbarManager(),
)

@Composable
internal fun rememberDiagnosticBundleExportController(
    platformServices: PlatformServices,
    platformDiagnosticsConfig: PlatformDiagnosticsConfig,
    dataDiagnosticsConfig: DataDiagnosticsConfig,
    networkState: NetworkState,
    logStorage: LogStorage?,
    mpvLogStore: MpvLogStore?,
    snackbarManager: AppSnackbarManager?,
    onExportCompleted: (() -> Unit)? = null,
): DiagnosticExportController {
    val koin = getKoin()
    val exporter = remember(koin) { koin.getOrNull<DiagnosticBundleExporter>() }
    val logLevelController = remember(koin) { koin.getOrNull<LogLevelController>() }
    val appLogger = remember(koin) { koin.getOrNull<AppLogger>() }
    val scope = rememberCoroutineScope()
    @Suppress("DEPRECATION")
    val clipboardManager = LocalClipboardManager.current

    var exportInProgress by remember { mutableStateOf(false) }
    var savedDialogResult by remember { mutableStateOf<DiagnosticExportResult.Saved?>(null) }
    val savedDialogSnackbarManager = remember { AppSnackbarManager() }

    val savedToastTemplate = appStringResource(AppStrings.diagnostics_export_saved_toast)
    val failedToastTemplate = appStringResource(AppStrings.diagnostics_export_failed)
    val summaryCopiedToast = appStringResource(AppStrings.diagnostics_export_summary_copied)

    val triggerExport: () -> Unit = {
        if (!exportInProgress && exporter != null) {
            exportInProgress = true
            appLogger?.log(
                level = LogLevel.Info,
                tag = "AppDiagnosticExport",
                message = "Diagnostic bundle export started",
                context = LogContext(
                    operation = "diagnostic_export_start",
                    extras = mapOf("platform" to platformDiagnosticsConfig.platformType),
                ),
            )
            scope.launch {
                try {
                    val logsDir = platformServices.fileSystem.directories.logs
                    val result = withContext(Dispatchers.IO) {
                        (logStorage as? PersistentLogStorage)?.flushToDisk()
                        mpvLogStore?.flushSnapshotToDisk(File(logsDir.value))
                        val status = if (networkState.isOnline) "Online" else "Offline"
                        val request = DiagnosticBundleRequest(
                            logsDirectory = logsDir,
                            manifestInfo = DiagnosticManifestInfo(
                                platformType = platformDiagnosticsConfig.platformType,
                                appVersion = YanamixAppVersion,
                                networkState = "$status / ${networkState.type.name}",
                                playerBackend = dataDiagnosticsConfig.playerBackend,
                                activeLogLevel = logLevelController?.currentLevel?.name.orEmpty(),
                                diagnosticVerboseOverride = logLevelController?.diagnosticVerboseEnabled?.value,
                            ),
                        )
                        exporter.export(request)
                    }
                    when (result) {
                        is DiagnosticExportResult.Shared -> {
                            appLogger?.log(
                                level = LogLevel.Info,
                                tag = "AppDiagnosticExport",
                                message = "Diagnostic bundle export completed (shared)",
                                context = LogContext(
                                    operation = "diagnostic_export_success",
                                    extras = mapOf(LogContext.EXTRA_DIAGNOSTIC_OUTCOME to "shared"),
                                ),
                            )
                        }
                        is DiagnosticExportResult.Saved -> {
                            appLogger?.log(
                                level = LogLevel.Info,
                                tag = "AppDiagnosticExport",
                                message = "Diagnostic bundle export completed (saved)",
                                context = LogContext(
                                    operation = "diagnostic_export_success",
                                    extras = mapOf(LogContext.EXTRA_DIAGNOSTIC_OUTCOME to "saved"),
                                ),
                            )
                            if (result.showLocationDialog) {
                                savedDialogResult = result
                            } else {
                                snackbarManager?.show(
                                    AppSnackbarMessage(
                                        text = savedToastTemplate.replace("%1\$s", result.bundlePath.value),
                                        severity = AppSnackbarSeverity.Success,
                                    ),
                                )
                            }
                        }
                        is DiagnosticExportResult.Failed -> {
                            appLogger?.log(
                                level = LogLevel.Warning,
                                tag = "AppDiagnosticExport",
                                message = "Diagnostic bundle export failed",
                                context = LogContext(
                                    operation = "diagnostic_export_failed",
                                    extras = mapOf(LogContext.EXTRA_DIAGNOSTIC_OUTCOME to "failed"),
                                ),
                            )
                            snackbarManager?.show(
                                AppSnackbarMessage(
                                    text = failedToastTemplate.replace("%1\$s", result.message),
                                    severity = AppSnackbarSeverity.Error,
                                ),
                            )
                        }
                    }
                    onExportCompleted?.invoke()
                } finally {
                    exportInProgress = false
                }
            }
        }
    }

    return DiagnosticExportController(
        canExport = exporter != null,
        exportInProgress = exportInProgress,
        export = triggerExport,
        savedDialogResult = savedDialogResult,
        dismissSavedDialog = {
            savedDialogResult = null
            scope.launch { savedDialogSnackbarManager.clear() }
        },
        copySavedSummary = {
            val summary = savedDialogResult?.summaryText ?: return@DiagnosticExportController
            clipboardManager.setText(AnnotatedString(summary))
            scope.launch {
                savedDialogSnackbarManager.show(
                    AppSnackbarMessage(
                        text = summaryCopiedToast,
                        severity = AppSnackbarSeverity.Success,
                        dedupeKey = "diagnostic-summary-copied",
                    ),
                )
            }
        },
        savedDialogSnackbarManager = savedDialogSnackbarManager,
    )
}

@Composable
internal fun DiagnosticExportSavedDialogHost(controller: DiagnosticExportController) {
    val saved = controller.savedDialogResult ?: return
    YanamixDialog(
        title = appStringResource(AppStrings.diagnostics_export_saved_title),
        onDismissRequest = controller.dismissSavedDialog,
        snackbarManager = controller.savedDialogSnackbarManager,
        confirmButton = {
            YanamixDialogActions(
                primaryText = appStringResource(AppStrings.log_viewer_close),
                onPrimaryClick = controller.dismissSavedDialog,
                secondaryText = appStringResource(AppStrings.diagnostics_export_copy_summary),
                onSecondaryClick = controller.copySavedSummary,
            )
        },
    ) {
        Text(
            text = appStringResource(AppStrings.diagnostics_export_saved_path_label),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = saved.bundlePath.value,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}
