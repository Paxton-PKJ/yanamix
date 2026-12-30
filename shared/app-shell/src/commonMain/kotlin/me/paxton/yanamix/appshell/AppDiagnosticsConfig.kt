package me.paxton.yanamix.appshell

import me.paxton.yanamix.ui.foundation.i18n.resolveAppString
import me.paxton.yanamix.ui.foundation.resources.Res
import me.paxton.yanamix.ui.foundation.resources.diagnostics_emby_stage_combined
import me.paxton.yanamix.ui.foundation.resources.diagnostics_fake_data_stage_combined
import me.paxton.yanamix.ui.foundation.resources.diagnostics_fake_player_stage
import me.paxton.yanamix.ui.foundation.resources.diagnostics_mediamp_android_stage
import me.paxton.yanamix.ui.foundation.resources.diagnostics_mediamp_desktop_stage
import me.paxton.yanamix.ui.foundation.resources.diagnostics_platform_android
import me.paxton.yanamix.ui.foundation.resources.diagnostics_platform_android_tv
import me.paxton.yanamix.ui.foundation.resources.diagnostics_platform_desktop
import me.paxton.yanamix.ui.foundation.resources.diagnostics_platform_fake

data class PlayerBackendDiagnosticsConfig(
    val playerBackend: String,
    val stageDescription: String,
) {
    companion object {
        fun fake(): PlayerBackendDiagnosticsConfig = PlayerBackendDiagnosticsConfig(
            playerBackend = "FakeMediaPlayer (video-player-backend-fake)",
            stageDescription = resolveAppString(Res.string.diagnostics_fake_player_stage),
        )

        fun mediamp(): PlayerBackendDiagnosticsConfig = PlayerBackendDiagnosticsConfig(
            playerBackend = "MediampMediaPlayer (video-player-backend-mediamp)",
            stageDescription = resolveAppString(Res.string.diagnostics_mediamp_desktop_stage),
        )

        fun mediampAndroid(): PlayerBackendDiagnosticsConfig = PlayerBackendDiagnosticsConfig(
            playerBackend = "AndroidMediampMediaPlayer (MediaMP ExoPlayer)",
            stageDescription = resolveAppString(Res.string.diagnostics_mediamp_android_stage),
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
            stageDescription = resolveAppString(
                Res.string.diagnostics_fake_data_stage_combined,
                playerBackendDiagnosticsConfig.stageDescription,
            ),
        )

        fun emby(
            playerBackendDiagnosticsConfig: PlayerBackendDiagnosticsConfig = PlayerBackendDiagnosticsConfig.fake(),
        ): DataDiagnosticsConfig = DataDiagnosticsConfig(
            serverDataSource = "RealServerRepository + Emby datasource",
            mediaDataSource = "RealMediaRepository + Emby datasource",
            playbackHistorySource = "FakePlaybackHistoryRepository",
            playerBackend = playerBackendDiagnosticsConfig.playerBackend,
            stageDescription = resolveAppString(
                Res.string.diagnostics_emby_stage_combined,
                playerBackendDiagnosticsConfig.stageDescription,
            ),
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
            platformType = resolveAppString(Res.string.diagnostics_platform_fake),
            tokenStoreType = "FakeTokenStore",
            settingsStoreType = "FakeSettingsStore",
            secureStorageType = "FakeSecureStorage",
            networkMonitorType = "FakeNetworkMonitor",
            fileSystemType = "FakeAppFileSystem",
        )

        fun android(
            platformType: String = resolveAppString(Res.string.diagnostics_platform_android),
        ): PlatformDiagnosticsConfig = PlatformDiagnosticsConfig(
            platformType = platformType,
            tokenStoreType = "AndroidTokenStore",
            settingsStoreType = "AndroidSettingsStore",
            secureStorageType = "AndroidSecureStorage",
            networkMonitorType = "AndroidNetworkMonitor",
            fileSystemType = "AndroidAppFileSystem",
        )

        fun androidTv(): PlatformDiagnosticsConfig = android(
            platformType = resolveAppString(Res.string.diagnostics_platform_android_tv),
        )

        fun desktop(): PlatformDiagnosticsConfig = PlatformDiagnosticsConfig(
            platformType = resolveAppString(Res.string.diagnostics_platform_desktop),
            tokenStoreType = "DesktopTokenStore",
            settingsStoreType = "DesktopSettingsStore",
            secureStorageType = "DesktopSecureStorage",
            networkMonitorType = "DesktopNetworkMonitor",
            fileSystemType = "DesktopAppFileSystem",
        )
    }
}
