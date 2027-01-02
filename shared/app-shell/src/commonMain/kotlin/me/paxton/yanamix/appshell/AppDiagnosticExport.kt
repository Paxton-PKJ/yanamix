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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.platform.api.PlatformServices
import me.paxton.yanamix.platform.api.diagnostics.DiagnosticBundleExporter
import me.paxton.yanamix.platform.api.diagnostics.DiagnosticBundleRequest
import me.paxton.yanamix.platform.api.diagnostics.DiagnosticExportErrorCode
import me.paxton.yanamix.platform.api.diagnostics.DiagnosticExportResult
import me.paxton.yanamix.platform.api.diagnostics.DiagnosticManifestInfo
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.logging.LogStorage
import me.paxton.yanamix.platform.api.logging.PersistentLogStorage
import me.paxton.yanamix.platform.api.network.NetworkState
import me.paxton.yanamix.ui.foundation.component.AppSnackbarManager
import me.paxton.yanamix.ui.foundation.component.AppSnackbarMessage
import me.paxton.yanamix.ui.foundation.component.AppSnackbarSeverity
import me.paxton.yanamix.ui.foundation.component.YanamixDialog
import me.paxton.yanamix.ui.foundation.component.YanamixDialogActions
import me.paxton.yanamix.ui.foundation.i18n.presentDiagnosticExportError
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.appStringResource
import me.paxton.yanamix.videoplayer.api.diagnostics.MpvLogStore
import org.koin.compose.getKoin

private const val DiagnosticExportLogTag = "AppDiagnosticExport"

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
    val appLogger = remember(koin) { koin.getOrNull<AppLogger>() }
    val scope = rememberCoroutineScope()
    @Suppress("DEPRECATION")
    val clipboardManager = LocalClipboardManager.current

    var exportInProgress by remember { mutableStateOf(false) }
    var savedDialogResult by remember { mutableStateOf<DiagnosticExportResult.Saved?>(null) }
    val savedDialogSnackbarManager = remember { AppSnackbarManager() }

    val savedToastTemplate = appStringResource(AppStrings.diagnostics_export_saved_toast)
    val summaryCopiedToast = appStringResource(AppStrings.diagnostics_export_summary_copied)

    val triggerExport: () -> Unit = {
        if (!exportInProgress && exporter != null) {
            appLogger?.log(
                level = LogLevel.Info,
                tag = DiagnosticExportLogTag,
                message = "Diagnostic bundle export started",
                context = LogContext(
                    operation = "diagnostic_export_start",
                    extras = mapOf("platform" to platformDiagnosticsConfig.platformType),
                ),
            )
            scope.launch {
                executeDiagnosticBundleExport(
                    platformServices = platformServices,
                    platformDiagnosticsConfig = platformDiagnosticsConfig,
                    dataDiagnosticsConfig = dataDiagnosticsConfig,
                    networkState = networkState,
                    logStorage = logStorage,
                    mpvLogStore = mpvLogStore,
                    exporter = exporter,
                    logger = appLogger,
                    snackbarManager = snackbarManager,
                    savedToastTemplate = savedToastTemplate,
                    onSavedDialog = { savedDialogResult = it },
                    onExportCompleted = onExportCompleted,
                    onInProgressChanged = { exportInProgress = it },
                )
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

internal suspend fun executeDiagnosticBundleExport(
    platformServices: PlatformServices,
    platformDiagnosticsConfig: PlatformDiagnosticsConfig,
    dataDiagnosticsConfig: DataDiagnosticsConfig,
    networkState: NetworkState,
    logStorage: LogStorage?,
    mpvLogStore: MpvLogStore?,
    exporter: DiagnosticBundleExporter,
    logger: AppLogger?,
    snackbarManager: AppSnackbarManager?,
    savedToastTemplate: String,
    language: AppDisplayLanguage = AppLanguageSettings.lockedDisplayLanguage,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    onSavedDialog: (DiagnosticExportResult.Saved) -> Unit = {},
    onExportCompleted: (() -> Unit)? = null,
    onInProgressChanged: (Boolean) -> Unit = {},
    onShowSnackbar: suspend (AppSnackbarMessage) -> Unit = { snackbarManager?.show(it) },
    flushAppLogs: suspend () -> Unit = { (logStorage as? PersistentLogStorage)?.flushToDisk() },
): DiagnosticExportResult {
    onInProgressChanged(true)
    try {
        val logsDir = platformServices.fileSystem.directories.logs
        val result: DiagnosticExportResult = withContext(ioDispatcher) {
            try {
                flushAppLogs()
                mpvLogStore?.flushSnapshotToDisk(File(logsDir.value))
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Throwable) {
                return@withContext DiagnosticExportResult.Failed(
                    code = DiagnosticExportErrorCode.LogFlushFailed,
                    cause = error,
                )
            }
            val status = if (networkState.isOnline) "Online" else "Offline"
            val request = DiagnosticBundleRequest(
                logsDirectory = logsDir,
                manifestInfo = DiagnosticManifestInfo(
                    platformType = platformDiagnosticsConfig.platformType,
                    appVersion = YanamixAppVersion,
                    networkState = "$status / ${networkState.type.name}",
                    playerBackend = dataDiagnosticsConfig.playerBackend,
                ),
            )
            try {
                exporter.export(request)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Throwable) {
                DiagnosticExportResult.Failed(
                    code = DiagnosticExportErrorCode.ExportFailed,
                    cause = error,
                )
            }
        }
        when (result) {
            is DiagnosticExportResult.Shared -> {
                logger?.log(
                    level = LogLevel.Info,
                    tag = DiagnosticExportLogTag,
                    message = "Diagnostic bundle export completed (shared)",
                    context = LogContext(
                        operation = "diagnostic_export_success",
                        extras = mapOf(LogContext.EXTRA_DIAGNOSTIC_OUTCOME to "shared"),
                    ),
                )
            }
            is DiagnosticExportResult.Saved -> {
                logger?.log(
                    level = LogLevel.Info,
                    tag = DiagnosticExportLogTag,
                    message = "Diagnostic bundle export completed (saved)",
                    context = LogContext(
                        operation = "diagnostic_export_success",
                        extras = mapOf(LogContext.EXTRA_DIAGNOSTIC_OUTCOME to "saved"),
                    ),
                )
                if (result.showLocationDialog) {
                    onSavedDialog(result)
                } else {
                    onShowSnackbar(
                        AppSnackbarMessage(
                            text = savedToastTemplate.replace("%1\$s", result.bundlePath.value),
                            severity = AppSnackbarSeverity.Success,
                        ),
                    )
                }
            }
            is DiagnosticExportResult.Failed -> {
                logger?.log(
                    level = LogLevel.Error,
                    tag = DiagnosticExportLogTag,
                    message = "Diagnostic bundle export failed: ${result.code}",
                    cause = result.cause,
                    context = LogContext(
                        operation = "diagnostic_export_failed",
                        extras = mapOf(LogContext.EXTRA_DIAGNOSTIC_OUTCOME to "failed"),
                    ),
                )
                onShowSnackbar(
                    AppSnackbarMessage(
                        text = presentDiagnosticExportError(result.code, language),
                        severity = AppSnackbarSeverity.Error,
                    ),
                )
            }
        }
        onExportCompleted?.invoke()
        return result
    } finally {
        onInProgressChanged(false)
    }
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
