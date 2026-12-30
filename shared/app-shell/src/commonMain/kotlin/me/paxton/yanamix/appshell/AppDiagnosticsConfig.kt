package me.paxton.yanamix.appshell

import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings

data class PlayerBackendDiagnosticsConfig(
    val playerBackend: String,
    val stageDescription: String,
) {
    companion object {
        fun fake(): PlayerBackendDiagnosticsConfig = PlayerBackendDiagnosticsConfig(
            playerBackend = "FakeMediaPlayer (video-player-backend-fake)",
            stageDescription = "预览/测试装配使用假播放器。",
        )

        fun mpv(): PlayerBackendDiagnosticsConfig = PlayerBackendDiagnosticsConfig(
            playerBackend = "MpvMediaPlayer (video-player-backend-mpv)",
            stageDescription = "正式入口默认使用 mpv 后端；native runtime 与真实播放验证继续按 Stage 6 门禁推进。",
        )

        fun mediamp(): PlayerBackendDiagnosticsConfig = PlayerBackendDiagnosticsConfig(
            playerBackend = "MediampMediaPlayer (video-player-backend-mediamp)",
            stageDescription = "Windows 桌面使用 MediaMP mpv Render API 后端（视频渲染于主窗口 Compose 画布内）；" +
                "旧 mpv --wid 后端保留，可经 -Dyanamix.player.backend=mpv 切回。",
        )

        fun mediampAndroid(): PlayerBackendDiagnosticsConfig = PlayerBackendDiagnosticsConfig(
            playerBackend = "AndroidMediampMediaPlayer (MediaMP ExoPlayer)",
            stageDescription = when (AppLanguageSettings.lockedDisplayLanguage) {
                AppDisplayLanguage.SimplifiedChinese -> "Android 手机与 TV 使用 MediaMP ExoPlayer 后端及其视频组件。"
                AppDisplayLanguage.TraditionalChinese -> "Android 手機與 TV 使用 MediaMP ExoPlayer 後端及其影片元件。"
                else -> "Android mobile and TV use the MediaMP ExoPlayer backend and its video surface."
            },
        )
    }
}

data class DataDiagnosticsConfig(
    val serverDataSource: String,
    val mediaDataSource: String,
    val playbackHistorySource: String,
    val playerBackend: String,
    val stageDescription: String,
) {
    companion object {
        fun fake(
            playerBackendDiagnosticsConfig: PlayerBackendDiagnosticsConfig = PlayerBackendDiagnosticsConfig.fake(),
        ): DataDiagnosticsConfig = DataDiagnosticsConfig(
            serverDataSource = "FakeServerRepository",
            mediaDataSource = "FakeMediaRepository",
            playbackHistorySource = "FakePlaybackHistoryRepository",
            playerBackend = playerBackendDiagnosticsConfig.playerBackend,
            stageDescription = "预览/测试装配使用假数据。${playerBackendDiagnosticsConfig.stageDescription}",
        )

        fun emby(
            playerBackendDiagnosticsConfig: PlayerBackendDiagnosticsConfig = PlayerBackendDiagnosticsConfig.fake(),
        ): DataDiagnosticsConfig = DataDiagnosticsConfig(
            serverDataSource = "RealServerRepository + Emby datasource",
            mediaDataSource = "RealMediaRepository + Emby datasource",
            playbackHistorySource = "FakePlaybackHistoryRepository",
            playerBackend = playerBackendDiagnosticsConfig.playerBackend,
            stageDescription = "当前为阶段 6（mpv 真实播放器后端）。正式入口接入真实 Emby 数据源、播放业务 facade 与当前播放器后端。${playerBackendDiagnosticsConfig.stageDescription}",
        )
    }
}

data class PlatformDiagnosticsConfig(
    val platformType: String,
    val tokenStoreType: String,
    val settingsStoreType: String,
    val secureStorageType: String,
    val networkMonitorType: String,
    val fileSystemType: String,
) {
    companion object {
        fun fake(): PlatformDiagnosticsConfig = PlatformDiagnosticsConfig(
            platformType = "内存假实现 (PlatformFakes)",
            tokenStoreType = "FakeTokenStore",
            settingsStoreType = "FakeSettingsStore",
            secureStorageType = "FakeSecureStorage",
            networkMonitorType = "FakeNetworkMonitor",
            fileSystemType = "FakeAppFileSystem",
        )

        fun android(platformType: String = "Android 实现 (shared/platform/android)"): PlatformDiagnosticsConfig =
            PlatformDiagnosticsConfig(
                platformType = platformType,
                tokenStoreType = "AndroidTokenStore",
                settingsStoreType = "AndroidSettingsStore",
                secureStorageType = "AndroidSecureStorage",
                networkMonitorType = "AndroidNetworkMonitor",
                fileSystemType = "AndroidAppFileSystem",
            )

        fun desktop(): PlatformDiagnosticsConfig = PlatformDiagnosticsConfig(
            platformType = "Desktop 实现 (shared/platform/desktop)",
            tokenStoreType = "DesktopTokenStore",
            settingsStoreType = "DesktopSettingsStore",
            secureStorageType = "DesktopSecureStorage",
            networkMonitorType = "DesktopNetworkMonitor",
            fileSystemType = "DesktopAppFileSystem",
        )
    }
}
