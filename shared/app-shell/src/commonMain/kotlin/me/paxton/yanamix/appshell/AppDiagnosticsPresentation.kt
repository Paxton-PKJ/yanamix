package me.paxton.yanamix.appshell

import me.paxton.yanamix.feature.diagnostics.PlatformDiagnosticsUiState
import me.paxton.yanamix.platform.api.PlatformServices
import me.paxton.yanamix.platform.api.diagnostics.LogsDirectoryStats
import me.paxton.yanamix.platform.api.network.NetworkState

internal fun PlatformServices.toDiagnosticsUiState(
    platformDiagnosticsConfig: PlatformDiagnosticsConfig,
    dataDiagnosticsConfig: DataDiagnosticsConfig,
    networkState: NetworkState,
    logsDirectoryStats: LogsDirectoryStats = LogsDirectoryStats(),
    activeLogLevel: String = "",
): PlatformDiagnosticsUiState {
    val directories = fileSystem.directories
    return PlatformDiagnosticsUiState(
        serverDataSource = dataDiagnosticsConfig.serverDataSource,
        mediaDataSource = dataDiagnosticsConfig.mediaDataSource,
        playbackHistorySource = dataDiagnosticsConfig.playbackHistorySource,
        playerBackend = dataDiagnosticsConfig.playerBackend,
        stageDescription = dataDiagnosticsConfig.stageDescription,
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
        logsDirectory = directories.logs.value,
        logFileCount = logsDirectoryStats.fileCount,
        logDiskFootprintBytes = logsDirectoryStats.totalBytes,
        activeLogLevel = activeLogLevel,
        crashReportCount = logsDirectoryStats.crashReportCount,
        crashReportDiskFootprintBytes = logsDirectoryStats.crashReportBytes,
    )
}

private fun NetworkState.toDiagnosticsText(): String {
    val status = if (isOnline) "Online" else "Offline"
    return "$status / ${type.name}"
}
