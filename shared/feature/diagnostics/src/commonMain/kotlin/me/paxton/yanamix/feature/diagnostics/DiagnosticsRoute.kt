package me.paxton.yanamix.feature.diagnostics

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import me.paxton.yanamix.ui.adaptive.AdaptiveLayoutSize
import me.paxton.yanamix.ui.adaptive.FormContentHost
import me.paxton.yanamix.ui.adaptive.formContentWidth
import me.paxton.yanamix.ui.adaptive.InputProfile
import me.paxton.yanamix.ui.adaptive.LayoutProfile
import me.paxton.yanamix.ui.adaptive.OrientationUi
import me.paxton.yanamix.ui.adaptive.UiFormFactor
import me.paxton.yanamix.ui.adaptive.WindowSizeClass
import me.paxton.yanamix.ui.strings.Res
import me.paxton.yanamix.ui.strings.diagnostics_label_adaptive_tier
import me.paxton.yanamix.ui.strings.diagnostics_label_form_factor
import me.paxton.yanamix.ui.strings.diagnostics_label_input_mode
import me.paxton.yanamix.ui.strings.diagnostics_label_layout_profile
import me.paxton.yanamix.ui.strings.diagnostics_label_media_data
import me.paxton.yanamix.ui.strings.diagnostics_label_network_state
import me.paxton.yanamix.ui.strings.diagnostics_label_orientation
import me.paxton.yanamix.ui.strings.diagnostics_label_platform_capabilities
import me.paxton.yanamix.ui.strings.diagnostics_label_playback_history
import me.paxton.yanamix.ui.strings.diagnostics_label_player
import me.paxton.yanamix.ui.strings.diagnostics_label_server_data
import me.paxton.yanamix.ui.strings.diagnostics_label_tv_mode
import me.paxton.yanamix.ui.strings.diagnostics_label_window_size
import me.paxton.yanamix.ui.strings.diagnostics_section_adaptive_layout
import me.paxton.yanamix.ui.strings.diagnostics_section_data_sources
import me.paxton.yanamix.ui.strings.diagnostics_section_directories
import me.paxton.yanamix.ui.strings.diagnostics_section_platform_capabilities
import me.paxton.yanamix.ui.strings.diagnostics_section_stage_notes
import org.jetbrains.compose.resources.stringResource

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
)

val FakePlatformDiagnosticsUiState = PlatformDiagnosticsUiState(
    serverDataSource = "FakeServerRepository",
    mediaDataSource = "FakeMediaRepository",
    playbackHistorySource = "FakePlaybackHistoryRepository",
    playerBackend = "FakeMediaPlayer (video-player-backend-fake)",
    stageDescription = "预览/测试装配使用假数据与假播放器。",
    platformType = "内存假实现 (PlatformFakes)",
    tokenStoreType = "FakeTokenStore",
    settingsStoreType = "FakeSettingsStore",
    secureStorageType = "FakeSecureStorage",
    networkMonitorType = "FakeNetworkMonitor",
    networkState = "Online / Unknown",
    fileSystemType = "FakeAppFileSystem",
    cacheDirectory = "cache",
    settingsDirectory = "settings",
    downloadsDirectory = "downloads",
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
) {
    // 宽窗下限宽居中：超宽时设置行不再左右拉满；窄于 FormContentMaxWidth 时仍全宽。见 FormContentWidth。
    FormContentHost {
    Column(
        modifier = Modifier
            .formContentWidth()
            .verticalScroll(rememberScrollState()),
    ) {
        // 页面标题已上移至 PageBackAction 顶栏与返回同行。

        Section(stringResource(Res.string.diagnostics_section_adaptive_layout)) {
            InfoRow(stringResource(Res.string.diagnostics_label_window_size), windowSizeClass.name)
            InfoRow(stringResource(Res.string.diagnostics_label_layout_profile), layoutProfile.name)
            InfoRow(stringResource(Res.string.diagnostics_label_input_mode), inputProfile.name)
            InfoRow(stringResource(Res.string.diagnostics_label_adaptive_tier), adaptiveLayoutSize.name)
            InfoRow(stringResource(Res.string.diagnostics_label_form_factor), uiFormFactor.name)
            InfoRow(stringResource(Res.string.diagnostics_label_tv_mode), isTv.toString())
            InfoRow(stringResource(Res.string.diagnostics_label_orientation), orientationUi.name)
        }

        Section(stringResource(Res.string.diagnostics_section_data_sources)) {
            InfoRow(stringResource(Res.string.diagnostics_label_server_data), platformDiagnostics.serverDataSource)
            InfoRow(stringResource(Res.string.diagnostics_label_media_data), platformDiagnostics.mediaDataSource)
            InfoRow(stringResource(Res.string.diagnostics_label_playback_history), platformDiagnostics.playbackHistorySource)
            InfoRow(stringResource(Res.string.diagnostics_label_player), platformDiagnostics.playerBackend)
            InfoRow(stringResource(Res.string.diagnostics_label_platform_capabilities), platformDiagnostics.platformType)
        }

        Section(stringResource(Res.string.diagnostics_section_platform_capabilities)) {
            InfoRow("TokenStore", platformDiagnostics.tokenStoreType)
            InfoRow("SettingsStore", platformDiagnostics.settingsStoreType)
            InfoRow("SecureStorage", platformDiagnostics.secureStorageType)
            InfoRow("NetworkMonitor", platformDiagnostics.networkMonitorType)
            InfoRow(stringResource(Res.string.diagnostics_label_network_state), platformDiagnostics.networkState)
            InfoRow("AppFileSystem", platformDiagnostics.fileSystemType)
        }

        Section(stringResource(Res.string.diagnostics_section_directories)) {
            InfoRow("Cache", platformDiagnostics.cacheDirectory)
            InfoRow("Settings", platformDiagnostics.settingsDirectory)
            InfoRow("Downloads", platformDiagnostics.downloadsDirectory)
        }

        Section(stringResource(Res.string.diagnostics_section_stage_notes)) {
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
