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
import me.paxton.yanamix.ui.foundation.i18n.appStringResource
import me.paxton.yanamix.ui.foundation.i18n.resolveAppString
import me.paxton.yanamix.ui.foundation.resources.Res
import me.paxton.yanamix.ui.foundation.resources.diagnostics_adaptive_layout_size
import me.paxton.yanamix.ui.foundation.resources.diagnostics_fake_data_and_player_stage
import me.paxton.yanamix.ui.foundation.resources.diagnostics_input_mode
import me.paxton.yanamix.ui.foundation.resources.diagnostics_layout_profile
import me.paxton.yanamix.ui.foundation.resources.diagnostics_media_data
import me.paxton.yanamix.ui.foundation.resources.diagnostics_navigation_orientation
import me.paxton.yanamix.ui.foundation.resources.diagnostics_network_state
import me.paxton.yanamix.ui.foundation.resources.diagnostics_platform_capabilities
import me.paxton.yanamix.ui.foundation.resources.diagnostics_platform_fake
import me.paxton.yanamix.ui.foundation.resources.diagnostics_playback_history
import me.paxton.yanamix.ui.foundation.resources.diagnostics_player
import me.paxton.yanamix.ui.foundation.resources.diagnostics_section_adaptive_layout
import me.paxton.yanamix.ui.foundation.resources.diagnostics_section_data_sources
import me.paxton.yanamix.ui.foundation.resources.diagnostics_section_directories
import me.paxton.yanamix.ui.foundation.resources.diagnostics_section_stage
import me.paxton.yanamix.ui.foundation.resources.diagnostics_server_data
import me.paxton.yanamix.ui.foundation.resources.diagnostics_tv_mode
import me.paxton.yanamix.ui.foundation.resources.diagnostics_ui_form_factor
import me.paxton.yanamix.ui.foundation.resources.diagnostics_window_size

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

val FakePlatformDiagnosticsUiState: PlatformDiagnosticsUiState
    get() = PlatformDiagnosticsUiState(
        serverDataSource = "FakeServerRepository",
        mediaDataSource = "FakeMediaRepository",
        playbackHistorySource = "FakePlaybackHistoryRepository",
        playerBackend = "FakeMediaPlayer (video-player-backend-fake)",
        stageDescription = resolveAppString(Res.string.diagnostics_fake_data_and_player_stage),
        platformType = resolveAppString(Res.string.diagnostics_platform_fake),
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

        Section(appStringResource(Res.string.diagnostics_section_adaptive_layout)) {
            InfoRow(appStringResource(Res.string.diagnostics_window_size), windowSizeClass.name)
            InfoRow(appStringResource(Res.string.diagnostics_layout_profile), layoutProfile.name)
            InfoRow(appStringResource(Res.string.diagnostics_input_mode), inputProfile.name)
            InfoRow(appStringResource(Res.string.diagnostics_adaptive_layout_size), adaptiveLayoutSize.name)
            InfoRow(appStringResource(Res.string.diagnostics_ui_form_factor), uiFormFactor.name)
            InfoRow(appStringResource(Res.string.diagnostics_tv_mode), isTv.toString())
            InfoRow(appStringResource(Res.string.diagnostics_navigation_orientation), orientationUi.name)
        }

        Section(appStringResource(Res.string.diagnostics_section_data_sources)) {
            InfoRow(appStringResource(Res.string.diagnostics_server_data), platformDiagnostics.serverDataSource)
            InfoRow(appStringResource(Res.string.diagnostics_media_data), platformDiagnostics.mediaDataSource)
            InfoRow(appStringResource(Res.string.diagnostics_playback_history), platformDiagnostics.playbackHistorySource)
            InfoRow(appStringResource(Res.string.diagnostics_player), platformDiagnostics.playerBackend)
            InfoRow(appStringResource(Res.string.diagnostics_platform_capabilities), platformDiagnostics.platformType)
        }

        Section(appStringResource(Res.string.diagnostics_platform_capabilities)) {
            InfoRow("TokenStore", platformDiagnostics.tokenStoreType)
            InfoRow("SettingsStore", platformDiagnostics.settingsStoreType)
            InfoRow("SecureStorage", platformDiagnostics.secureStorageType)
            InfoRow("NetworkMonitor", platformDiagnostics.networkMonitorType)
            InfoRow(appStringResource(Res.string.diagnostics_network_state), platformDiagnostics.networkState)
            InfoRow("AppFileSystem", platformDiagnostics.fileSystemType)
        }

        Section(appStringResource(Res.string.diagnostics_section_directories)) {
            InfoRow("Cache", platformDiagnostics.cacheDirectory)
            InfoRow("Settings", platformDiagnostics.settingsDirectory)
            InfoRow("Downloads", platformDiagnostics.downloadsDirectory)
        }

        Section(appStringResource(Res.string.diagnostics_section_stage)) {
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
