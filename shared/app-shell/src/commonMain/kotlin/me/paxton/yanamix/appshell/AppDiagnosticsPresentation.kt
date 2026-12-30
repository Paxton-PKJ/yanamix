package me.paxton.yanamix.appshell

import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.feature.diagnostics.PlatformDiagnosticsUiState
import me.paxton.yanamix.platform.api.PlatformServices
import me.paxton.yanamix.platform.api.network.NetworkState

internal fun PlatformServices.toDiagnosticsUiState(
    platformDiagnosticsConfig: PlatformDiagnosticsConfig,
    dataDiagnosticsConfig: DataDiagnosticsConfig,
    networkState: NetworkState,
    displayLanguage: AppDisplayLanguage = AppLanguageSettings.currentDisplayLanguage,
): PlatformDiagnosticsUiState {
    val directories = fileSystem.directories
    return PlatformDiagnosticsUiState(
        serverDataSource = dataDiagnosticsConfig.serverDataSource,
        mediaDataSource = dataDiagnosticsConfig.mediaDataSource,
        playbackHistorySource = dataDiagnosticsConfig.playbackHistorySource,
        playerBackend = dataDiagnosticsConfig.playerBackend,
        stageDescription = dataDiagnosticsConfig.resolveStageDescription(displayLanguage),
        platformType = platformDiagnosticsConfig.platformType,
        tokenStoreType = platformDiagnosticsConfig.tokenStoreType,
        settingsStoreType = platformDiagnosticsConfig.settingsStoreType,
        secureStorageType = platformDiagnosticsConfig.secureStorageType,
        networkMonitorType = platformDiagnosticsConfig.networkMonitorType,
        networkState = networkState.toDiagnosticsText(),
        fileSystemType = platformDiagnosticsConfig.fileSystemType,
        cacheDirectory = directories.cache.value,
        settingsDirectory = directories.settings.value,
        downloadsDirectory = directories.downloads.value,
    )
}

private fun NetworkState.toDiagnosticsText(): String {
    val status = if (isOnline) "Online" else "Offline"
    return "$status / ${type.name}"
}
