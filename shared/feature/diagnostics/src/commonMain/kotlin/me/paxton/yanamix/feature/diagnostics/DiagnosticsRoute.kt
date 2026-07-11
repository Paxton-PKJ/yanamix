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
import me.paxton.yanamix.ui.adaptive.AdaptiveLayoutSize
import me.paxton.yanamix.ui.adaptive.InputProfile
import me.paxton.yanamix.ui.adaptive.LayoutProfile
import me.paxton.yanamix.ui.adaptive.OrientationUi
import me.paxton.yanamix.ui.adaptive.UiFormFactor
import me.paxton.yanamix.ui.adaptive.WindowSizeClass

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
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
    ) {
        // 标题与返回按钮之间的间隙缩小一半（本次需求④）：标题竖直内边距 12.dp 减半为 6.dp。
        // 仅改子页自身标题内边距，不动共享的 pageBackAvoidanceTop（其影响所有 PageBackAction 页面）。
        Text(
            text = "诊断信息",
            style = MaterialTheme.typography.headlineMedium,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
        )

        Section("自适应布局") {
            InfoRow("窗口尺寸", windowSizeClass.name)
            InfoRow("布局策略", layoutProfile.name)
            InfoRow("输入模式", inputProfile.name)
            InfoRow("布局档位", adaptiveLayoutSize.name)
            InfoRow("运行形态", uiFormFactor.name)
            InfoRow("TV 形态", isTv.toString())
            InfoRow("导航形态", orientationUi.name)
        }

        Section("数据来源") {
            InfoRow("服务器数据", platformDiagnostics.serverDataSource)
            InfoRow("媒体数据", platformDiagnostics.mediaDataSource)
            InfoRow("播放历史", platformDiagnostics.playbackHistorySource)
            InfoRow("播放器", platformDiagnostics.playerBackend)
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
                text = platformDiagnostics.stageDescription,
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
