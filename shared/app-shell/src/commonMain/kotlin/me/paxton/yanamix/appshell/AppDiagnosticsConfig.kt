package me.paxton.yanamix.appshell

import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.ui.strings.AppStringKey
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.resolveAppString

data class PlayerBackendDiagnosticsConfig(
    val playerBackend: String,
    val stageDescription: String,
    private val stageKey: AppStringKey? = null,
) {
    fun resolveStageDescription(language: AppDisplayLanguage = AppLanguageSettings.lockedDisplayLanguage): String {
        val key = stageKey ?: return stageDescription
        // copy(stageDescription = ...) 指定的描述优先于出厂文案。
        if (stageDescription != resolveAppString(AppLanguageSettings.lockedDisplayLanguage, key)) return stageDescription
        return resolveAppString(language, key)
    }

    companion object {
        private fun localized(backend: String, key: AppStringKey) = PlayerBackendDiagnosticsConfig(
            playerBackend = backend,
            stageDescription = resolveAppString(AppLanguageSettings.lockedDisplayLanguage, key),
            stageKey = key,
        )

        fun fake() = localized("FakeMediaPlayer (video-player-backend-fake)", AppStrings.diagnostics_fake_player_stage_description)

        fun mediamp() = localized("MediampMediaPlayer (video-player-backend-mediamp)", AppStrings.diagnostics_mediamp_desktop)

        fun mediampAndroid() = localized("AndroidMediampMediaPlayer (MediaMP ExoPlayer)", AppStrings.diagnostics_mediamp_android)
    }
}

data class DataDiagnosticsConfig(
    val serverDataSource: String,
    val mediaDataSource: String,
    val playbackHistorySource: String,
    val playerBackend: String,
    val stageDescription: String,
    private val stageKey: AppStringKey? = null,
    private val stagePlayer: PlayerBackendDiagnosticsConfig? = null,
) {
    fun resolveStageDescription(language: AppDisplayLanguage = AppLanguageSettings.lockedDisplayLanguage): String {
        val key = stageKey ?: return stageDescription
        val player = stagePlayer ?: return stageDescription
        val original = resolveAppString(AppLanguageSettings.lockedDisplayLanguage, key, player.stageDescription)
        if (stageDescription != original) return stageDescription
        return resolveAppString(language, key, player.resolveStageDescription(language))
    }

    companion object {
        private fun localized(
            server: String,
            media: String,
            key: AppStringKey,
            player: PlayerBackendDiagnosticsConfig,
        ) = DataDiagnosticsConfig(
            serverDataSource = server,
            mediaDataSource = media,
            playbackHistorySource = "FakePlaybackHistoryRepository",
            playerBackend = player.playerBackend,
            stageDescription = resolveAppString(AppLanguageSettings.lockedDisplayLanguage, key, player.stageDescription),
            stageKey = key,
            stagePlayer = player,
        )

        fun fake(
            playerBackendDiagnosticsConfig: PlayerBackendDiagnosticsConfig = PlayerBackendDiagnosticsConfig.fake(),
        ) = localized(
            "FakeServerRepository", "FakeMediaRepository",
            AppStrings.diagnostics_fake_data_stage_combined, playerBackendDiagnosticsConfig,
        )

        fun emby(
            playerBackendDiagnosticsConfig: PlayerBackendDiagnosticsConfig = PlayerBackendDiagnosticsConfig.fake(),
        ) = localized(
            "RealServerRepository + Emby datasource", "RealMediaRepository + Emby datasource",
            AppStrings.diagnostics_emby_stage_combined, playerBackendDiagnosticsConfig,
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
            platformType = resolveAppString(AppLanguageSettings.lockedDisplayLanguage, AppStrings.diagnostics_platform_fake),
            tokenStoreType = "FakeTokenStore",
            settingsStoreType = "FakeSettingsStore",
            secureStorageType = "FakeSecureStorage",
            networkMonitorType = "FakeNetworkMonitor",
            fileSystemType = "FakeAppFileSystem",
        )

        fun android(
            platformType: String = resolveAppString(AppLanguageSettings.lockedDisplayLanguage, AppStrings.diagnostics_platform_android),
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
            platformType = resolveAppString(AppLanguageSettings.lockedDisplayLanguage, AppStrings.diagnostics_platform_desktop),
            tokenStoreType = "DesktopTokenStore",
            settingsStoreType = "DesktopSettingsStore",
            secureStorageType = "DesktopSecureStorage",
            networkMonitorType = "DesktopNetworkMonitor",
            fileSystemType = "DesktopAppFileSystem",
        )
    }
}
