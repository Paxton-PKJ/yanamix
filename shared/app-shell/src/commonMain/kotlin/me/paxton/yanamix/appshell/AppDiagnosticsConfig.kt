package me.paxton.yanamix.appshell

import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings

data class PlayerBackendDiagnosticsConfig(
    val playerBackend: String,
    val stageDescription: String,
    private val stageDescriptionResolver: ((AppDisplayLanguage) -> String)? = null,
) {
    fun resolveStageDescription(
        language: AppDisplayLanguage = AppLanguageSettings.lockedDisplayLanguage,
    ): String {
        val resolver = stageDescriptionResolver ?: return stageDescription
        if (stageDescription != resolver(AppLanguageSettings.lockedDisplayLanguage)) {
            return stageDescription
        }
        return resolver(language)
    }

    companion object {
        fun fake(): PlayerBackendDiagnosticsConfig = PlayerBackendDiagnosticsConfig(
            playerBackend = "FakeMediaPlayer (video-player-backend-fake)",
            stageDescription = "预览/测试装配使用假播放器。",
        )

        fun mediamp(): PlayerBackendDiagnosticsConfig {
            val resolver: (AppDisplayLanguage) -> String = { language ->
                when (language) {
                    AppDisplayLanguage.SimplifiedChinese -> "Windows 桌面使用 MediaMP mpv Render API 后端，视频渲染于主窗口 Compose 画布内。"
                    AppDisplayLanguage.TraditionalChinese -> "Windows 桌面使用 MediaMP mpv Render API 後端，影片繪製於主視窗 Compose 畫布內。"
                    else -> "Windows desktop uses the MediaMP mpv Render API backend, rendering video inside the main window's Compose canvas."
                }
            }
            return PlayerBackendDiagnosticsConfig(
                playerBackend = "MediampMediaPlayer (video-player-backend-mediamp)",
                stageDescription = resolver(AppLanguageSettings.lockedDisplayLanguage),
                stageDescriptionResolver = resolver,
            )
        }

        fun mediampAndroid(): PlayerBackendDiagnosticsConfig {
            val resolver: (AppDisplayLanguage) -> String = { language ->
                when (language) {
                    AppDisplayLanguage.SimplifiedChinese -> "Android 手机与 TV 使用 MediaMP ExoPlayer 后端及其视频组件。"
                    AppDisplayLanguage.TraditionalChinese -> "Android 手機與 TV 使用 MediaMP ExoPlayer 後端及其影片元件。"
                    else -> "Android mobile and TV use the MediaMP ExoPlayer backend and its video surface."
                }
            }
            return PlayerBackendDiagnosticsConfig(
                playerBackend = "AndroidMediampMediaPlayer (MediaMP ExoPlayer)",
                stageDescription = resolver(AppLanguageSettings.lockedDisplayLanguage),
                stageDescriptionResolver = resolver,
            )
        }
    }
}

data class DataDiagnosticsConfig(
    val serverDataSource: String,
    val mediaDataSource: String,
    val playbackHistorySource: String,
    val playerBackend: String,
    val stageDescription: String,
    private val stageDescriptionResolver: ((AppDisplayLanguage) -> String)? = null,
) {
    fun resolveStageDescription(
        language: AppDisplayLanguage = AppLanguageSettings.lockedDisplayLanguage,
    ): String {
        val resolver = stageDescriptionResolver ?: return stageDescription
        if (stageDescription != resolver(AppLanguageSettings.lockedDisplayLanguage)) {
            return stageDescription
        }
        return resolver(language)
    }

    companion object {
        fun fake(
            playerBackendDiagnosticsConfig: PlayerBackendDiagnosticsConfig = PlayerBackendDiagnosticsConfig.fake(),
        ): DataDiagnosticsConfig {
            val resolver: (AppDisplayLanguage) -> String = { language ->
                "预览/测试装配使用假数据。${playerBackendDiagnosticsConfig.resolveStageDescription(language)}"
            }
            return DataDiagnosticsConfig(
                serverDataSource = "FakeServerRepository",
                mediaDataSource = "FakeMediaRepository",
                playbackHistorySource = "FakePlaybackHistoryRepository",
                playerBackend = playerBackendDiagnosticsConfig.playerBackend,
                stageDescription = resolver(AppLanguageSettings.lockedDisplayLanguage),
                stageDescriptionResolver = resolver,
            )
        }

        fun emby(
            playerBackendDiagnosticsConfig: PlayerBackendDiagnosticsConfig = PlayerBackendDiagnosticsConfig.fake(),
        ): DataDiagnosticsConfig {
            val resolver: (AppDisplayLanguage) -> String = { language ->
                val prefix = when (language) {
                    AppDisplayLanguage.SimplifiedChinese -> "正式入口接入真实 Emby 数据源、播放业务 facade 与当前播放器后端。"
                    AppDisplayLanguage.TraditionalChinese -> "正式入口接入真實 Emby 資料來源、播放業務 facade 與目前播放器後端。"
                    else -> "The app uses the real Emby datasource, playback facade, and current player backend."
                }
                prefix + playerBackendDiagnosticsConfig.resolveStageDescription(language)
            }
            return DataDiagnosticsConfig(
                serverDataSource = "RealServerRepository + Emby datasource",
                mediaDataSource = "RealMediaRepository + Emby datasource",
                playbackHistorySource = "FakePlaybackHistoryRepository",
                playerBackend = playerBackendDiagnosticsConfig.playerBackend,
                stageDescription = resolver(AppLanguageSettings.lockedDisplayLanguage),
                stageDescriptionResolver = resolver,
            )
        }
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
