package me.paxton.yanamix.appshell

import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.resolveAppString

data class PlayerBackendDiagnosticsConfig(
    val playerBackend: String,
    val stageDescription: String,
) {
    companion object {
        fun fake(): PlayerBackendDiagnosticsConfig = PlayerBackendDiagnosticsConfig(
            playerBackend = "FakeMediaPlayer (video-player-backend-fake)",
            stageDescription = resolveAppString(
                AppLanguageSettings.lockedDisplayLanguage,
                AppStrings.diagnostics_fake_player_stage_description,
            ),
        )

        fun mediamp(): PlayerBackendDiagnosticsConfig = PlayerBackendDiagnosticsConfig(
            playerBackend = "MediampMediaPlayer (video-player-backend-mediamp)",
            stageDescription = "Windows desktop uses the MediaMP mpv Render API backend, rendering video inside the main window's Compose canvas.",
        )

        fun mediampAndroid(): PlayerBackendDiagnosticsConfig = PlayerBackendDiagnosticsConfig(
            playerBackend = "AndroidMediampMediaPlayer (MediaMP ExoPlayer)",
            stageDescription = "Android mobile and TV use the MediaMP ExoPlayer backend and its video surface.",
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
                AppLanguageSettings.lockedDisplayLanguage,
                AppStrings.diagnostics_fake_data_stage_combined,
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
                AppLanguageSettings.lockedDisplayLanguage,
                AppStrings.diagnostics_emby_stage_combined,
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
            platformType = resolveAppString(
                AppLanguageSettings.lockedDisplayLanguage,
                AppStrings.diagnostics_platform_fake,
            ),
            tokenStoreType = "FakeTokenStore",
            settingsStoreType = "FakeSettingsStore",
            secureStorageType = "FakeSecureStorage",
            networkMonitorType = "FakeNetworkMonitor",
            fileSystemType = "FakeAppFileSystem",
        )

        fun android(
            platformType: String = resolveAppString(
                AppLanguageSettings.lockedDisplayLanguage,
                AppStrings.diagnostics_platform_android,
            ),
        ): PlatformDiagnosticsConfig =
            PlatformDiagnosticsConfig(
                platformType = platformType,
                tokenStoreType = "AndroidTokenStore",
                settingsStoreType = "AndroidSettingsStore",
                secureStorageType = "AndroidSecureStorage",
                networkMonitorType = "AndroidNetworkMonitor",
                fileSystemType = "AndroidAppFileSystem",
            )

        fun androidTv(): PlatformDiagnosticsConfig = android(
            platformType = resolveAppString(
                AppLanguageSettings.lockedDisplayLanguage,
                AppStrings.diagnostics_platform_android_tv,
            ),
        )

        fun desktop(): PlatformDiagnosticsConfig = PlatformDiagnosticsConfig(
            platformType = resolveAppString(
                AppLanguageSettings.lockedDisplayLanguage,
                AppStrings.diagnostics_platform_desktop,
            ),
            tokenStoreType = "DesktopTokenStore",
            settingsStoreType = "DesktopSettingsStore",
            secureStorageType = "DesktopSecureStorage",
            networkMonitorType = "DesktopNetworkMonitor",
            fileSystemType = "DesktopAppFileSystem",
        )
    }
}
