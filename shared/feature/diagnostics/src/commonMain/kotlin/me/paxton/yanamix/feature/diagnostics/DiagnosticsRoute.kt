package me.paxton.yanamix.feature.diagnostics

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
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
import me.paxton.yanamix.ui.adaptive.InputProfile
import me.paxton.yanamix.ui.adaptive.LayoutProfile
import me.paxton.yanamix.ui.adaptive.WindowSizeClass

data class PlatformDiagnosticsUiState(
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
    platformDiagnostics: PlatformDiagnosticsUiState = FakePlatformDiagnosticsUiState,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
    ) {
        Text(
            text = "诊断信息",
            style = MaterialTheme.typography.headlineMedium,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
        )

        Section("自适应布局") {
            InfoRow("窗口尺寸", windowSizeClass.name)
            InfoRow("布局策略", layoutProfile.name)
            InfoRow("输入模式", inputProfile.name)
        }

        Section("数据来源") {
            InfoRow("服务器数据", "内存假数据 (FakeServerRepository)")
            InfoRow("媒体数据", "内存假数据 (FakeMediaRepository)")
            InfoRow("播放历史", "内存假数据 (FakePlaybackHistoryRepository)")
            InfoRow("播放器", "FakeMediaPlayer (video-player-backend-fake)")
            InfoRow("平台能力", platformDiagnostics.platformType)
        }

        Section("平台能力") {
            InfoRow("TokenStore", platformDiagnostics.tokenStoreType)
            InfoRow("SettingsStore", platformDiagnostics.settingsStoreType)
            InfoRow("SecureStorage", platformDiagnostics.secureStorageType)
            InfoRow("NetworkMonitor", platformDiagnostics.networkMonitorType)
            InfoRow("网络状态", platformDiagnostics.networkState)
            InfoRow("AppFileSystem", platformDiagnostics.fileSystemType)
        }

        Section("文件目录") {
            InfoRow("Cache", platformDiagnostics.cacheDirectory)
            InfoRow("Settings", platformDiagnostics.settingsDirectory)
            InfoRow("Downloads", platformDiagnostics.downloadsDirectory)
        }

        Section("阶段说明") {
            Text(
                text = "当前为阶段 3（平台能力实现）。" +
                    "所有数据均为内存假数据，未连接真实 Emby/Jellyfin 服务器，" +
                    "未接入 MediaMP 真实播放器后端；平台能力由 app 入口注入。",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }

        Spacer(Modifier.height(24.dp))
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
