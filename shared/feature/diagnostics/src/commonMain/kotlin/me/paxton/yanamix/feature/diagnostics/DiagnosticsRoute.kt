package me.paxton.yanamix.feature.diagnostics

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.unit.dp
import me.paxton.yanamix.ui.adaptive.AdaptiveLayoutSize
import me.paxton.yanamix.ui.adaptive.FormContentHost
import me.paxton.yanamix.ui.adaptive.formContentWidth
import me.paxton.yanamix.ui.adaptive.InputProfile
import me.paxton.yanamix.ui.adaptive.LayoutProfile
import me.paxton.yanamix.ui.adaptive.OrientationUi
import me.paxton.yanamix.ui.adaptive.UiFormFactor
import me.paxton.yanamix.ui.adaptive.WindowSizeClass
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.ui.foundation.component.YanamixButton
import me.paxton.yanamix.ui.foundation.component.YanamixSwitchRow
import me.paxton.yanamix.ui.foundation.component.YanamixTonalButton
import me.paxton.yanamix.ui.foundation.component.yanamixFocusRing
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.appStringResource
import me.paxton.yanamix.ui.strings.resolveAppString
import java.util.Locale

data class PlatformDiagnosticsUiState(
    val serverDataSource: String,
    val mediaDataSource: String,
    val playbackHistorySource: String,
    val playerBackend: String,
    val stageDescription: String,
    val platformType: String,
    val tokenStoreType: String,
    val settingsStoreType: String,
    val secureStorageType: String,
    val networkMonitorType: String,
    val networkState: String,
    val fileSystemType: String,
    val cacheDirectory: String,
    val settingsDirectory: String,
    val downloadsDirectory: String,
    val logsDirectory: String = "",
    val logFileCount: Int = 0,
    val logDiskFootprintBytes: Long = 0L,
    val activeLogLevel: String = "",
    val crashReportCount: Int = 0,
    val crashReportDiskFootprintBytes: Long = 0L,
)

val FakePlatformDiagnosticsUiState = PlatformDiagnosticsUiState(
    serverDataSource = "FakeServerRepository",
    mediaDataSource = "FakeMediaRepository",
    playbackHistorySource = "FakePlaybackHistoryRepository",
    playerBackend = "FakeMediaPlayer (video-player-backend-fake)",
    stageDescription = resolveAppString(
        AppLanguageSettings.lockedDisplayLanguage,
        AppStrings.diagnostics_fake_stage_description,
    ),
    platformType = resolveAppString(
        AppLanguageSettings.lockedDisplayLanguage,
        AppStrings.diagnostics_platform_fake,
    ),
    tokenStoreType = "FakeTokenStore",
    settingsStoreType = "FakeSettingsStore",
    secureStorageType = "FakeSecureStorage",
    networkMonitorType = "FakeNetworkMonitor",
    networkState = "Online / Unknown",
    fileSystemType = "FakeAppFileSystem",
    cacheDirectory = "cache",
    settingsDirectory = "settings",
    downloadsDirectory = "downloads",
    logsDirectory = "logs",
    logFileCount = 0,
    logDiskFootprintBytes = 0L,
    crashReportCount = 0,
    crashReportDiskFootprintBytes = 0L,
)

@Composable
fun DiagnosticsRoute(
    windowSizeClass: WindowSizeClass,
    layoutProfile: LayoutProfile,
    inputProfile: InputProfile,
    adaptiveLayoutSize: AdaptiveLayoutSize = AdaptiveLayoutSize.from(
        inputMode = inputProfile,
        uiFormFactor = UiFormFactor.Handheld,
    ),
    uiFormFactor: UiFormFactor = UiFormFactor.Handheld,
    isTv: Boolean = uiFormFactor == UiFormFactor.Tv,
    orientationUi: OrientationUi = OrientationUi.fromWindowSizeClass(windowSizeClass),
    platformDiagnostics: PlatformDiagnosticsUiState = FakePlatformDiagnosticsUiState,
    onExportDiagnosticBundle: (() -> Unit)? = null,
    exportInProgress: Boolean = false,
    diagnosticVerboseEnabled: Boolean = false,
    onDiagnosticVerboseEnabledChange: ((Boolean) -> Unit)? = null,
    diagnosticVerboseUpdating: Boolean = false,
    onClearCrashReports: (() -> Unit)? = null,
    clearCrashReportsInProgress: Boolean = false,
) {
    // 宽窗下限宽居中：超宽时设置行不再左右拉满；窄于 FormContentMaxWidth 时仍全宽。见 FormContentWidth。
    FormContentHost {
    Column(
        modifier = Modifier
            .formContentWidth()
            .verticalScroll(rememberScrollState()),
    ) {
        // 页面标题已上移至 PageBackAction 顶栏与返回同行。

        Section(appStringResource(AppStrings.diagnostics_section_adaptive_layout)) {
            InfoRow(appStringResource(AppStrings.diagnostics_label_window_size), windowSizeClass.name)
            InfoRow(appStringResource(AppStrings.diagnostics_label_layout_profile), layoutProfile.name)
            InfoRow(appStringResource(AppStrings.diagnostics_label_input_mode), inputProfile.name)
            InfoRow(appStringResource(AppStrings.diagnostics_label_adaptive_tier), adaptiveLayoutSize.name)
            InfoRow(appStringResource(AppStrings.diagnostics_label_form_factor), uiFormFactor.name)
            InfoRow(appStringResource(AppStrings.diagnostics_label_tv_mode), isTv.toString())
            InfoRow(appStringResource(AppStrings.diagnostics_label_orientation), orientationUi.name)
        }

        Section(appStringResource(AppStrings.diagnostics_section_data_sources)) {
            InfoRow(appStringResource(AppStrings.diagnostics_label_server_data), platformDiagnostics.serverDataSource)
            InfoRow(appStringResource(AppStrings.diagnostics_label_media_data), platformDiagnostics.mediaDataSource)
            InfoRow(appStringResource(AppStrings.diagnostics_label_playback_history), platformDiagnostics.playbackHistorySource)
            InfoRow(appStringResource(AppStrings.diagnostics_label_player), platformDiagnostics.playerBackend)
            InfoRow(appStringResource(AppStrings.diagnostics_label_platform_capabilities), platformDiagnostics.platformType)
        }

        Section(appStringResource(AppStrings.diagnostics_section_platform_capabilities)) {
            InfoRow("TokenStore", platformDiagnostics.tokenStoreType)
            InfoRow("SettingsStore", platformDiagnostics.settingsStoreType)
            InfoRow("SecureStorage", platformDiagnostics.secureStorageType)
            InfoRow("NetworkMonitor", platformDiagnostics.networkMonitorType)
            InfoRow(appStringResource(AppStrings.diagnostics_label_network_state), platformDiagnostics.networkState)
            InfoRow("AppFileSystem", platformDiagnostics.fileSystemType)
        }

        Section(appStringResource(AppStrings.diagnostics_section_directories)) {
            InfoRow("Cache", platformDiagnostics.cacheDirectory)
            InfoRow("Settings", platformDiagnostics.settingsDirectory)
            InfoRow("Downloads", platformDiagnostics.downloadsDirectory)
            if (platformDiagnostics.logsDirectory.isNotBlank()) {
                InfoRow(
                    appStringResource(AppStrings.diagnostics_label_logs_directory),
                    platformDiagnostics.logsDirectory,
                )
            }
            InfoRow(
                appStringResource(AppStrings.diagnostics_label_log_file_count),
                platformDiagnostics.logFileCount.toString(),
            )
            InfoRow(
                appStringResource(AppStrings.diagnostics_label_log_disk_footprint),
                formatDiagnosticBytes(platformDiagnostics.logDiskFootprintBytes),
            )
            InfoRow(
                appStringResource(AppStrings.diagnostics_label_crash_report_count),
                platformDiagnostics.crashReportCount.toString(),
            )
            InfoRow(
                appStringResource(AppStrings.diagnostics_label_crash_report_disk_footprint),
                formatDiagnosticBytes(platformDiagnostics.crashReportDiskFootprintBytes),
            )
            if (platformDiagnostics.activeLogLevel.isNotBlank()) {
                InfoRow(
                    appStringResource(AppStrings.diagnostics_label_log_capture_level),
                    platformDiagnostics.activeLogLevel,
                )
            }
            if (onDiagnosticVerboseEnabledChange != null) {
                YanamixSwitchRow(
                    title = appStringResource(AppStrings.diagnostics_verbose_logging_title),
                    summary = appStringResource(AppStrings.diagnostics_verbose_logging_summary),
                    checked = diagnosticVerboseEnabled,
                    onCheckedChange = onDiagnosticVerboseEnabledChange,
                    enabled = !diagnosticVerboseUpdating,
                )
            }
            if (onExportDiagnosticBundle != null) {
                var isExportFocused by remember { mutableStateOf(false) }
                YanamixButton(
                    text = if (exportInProgress) {
                        appStringResource(AppStrings.diagnostics_exporting_bundle)
                    } else {
                        appStringResource(AppStrings.diagnostics_export_bundle_action)
                    },
                    onClick = onExportDiagnosticBundle,
                    enabled = !exportInProgress && !clearCrashReportsInProgress,
                    loading = exportInProgress,
                    modifier = Modifier
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                        .onFocusChanged { isExportFocused = it.isFocused }
                        .yanamixFocusRing(
                            focused = isExportFocused,
                            shape = ButtonDefaults.shape,
                        ),
                )
            }
            if (onClearCrashReports != null) {
                var isClearFocused by remember { mutableStateOf(false) }
                YanamixTonalButton(
                    text = if (clearCrashReportsInProgress) {
                        appStringResource(AppStrings.diagnostics_clearing_crash_reports)
                    } else {
                        appStringResource(AppStrings.diagnostics_clear_crash_reports_action)
                    },
                    onClick = onClearCrashReports,
                    enabled = !clearCrashReportsInProgress && !exportInProgress && platformDiagnostics.crashReportCount > 0,
                    loading = clearCrashReportsInProgress,
                    modifier = Modifier
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                        .onFocusChanged { isClearFocused = it.isFocused }
                        .yanamixFocusRing(
                            focused = isClearFocused,
                            shape = ButtonDefaults.filledTonalShape,
                        ),
                )
            }
        }

        Section(appStringResource(AppStrings.diagnostics_section_stage_notes)) {
            Text(
                text = platformDiagnostics.stageDescription,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }

        Spacer(Modifier.height(24.dp))
    }
    }
}

internal fun formatDiagnosticBytes(bytes: Long): String {
    val safeBytes = bytes.coerceAtLeast(0L)
    if (safeBytes < 1024L) return "$safeBytes B"
    val kib = safeBytes / 1024.0
    if (kib < 1024.0) return String.format(Locale.US, "%.1f KB", kib)
    val mib = kib / 1024.0
    return String.format(Locale.US, "%.2f MB", mib)
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
    )
    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
    content()
}

@Composable
private fun InfoRow(label: String, value: String) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}
