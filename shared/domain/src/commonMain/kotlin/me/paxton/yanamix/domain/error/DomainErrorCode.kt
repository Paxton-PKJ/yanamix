package me.paxton.yanamix.domain.error

enum class ServerStorageRollbackTarget {
    Token,
    ServerRecord,
    SidebarPin,
    ActiveServer,
    PendingCleanupMarker,
}

data class ServerStorageRollbackFailure(
    val target: ServerStorageRollbackTarget,
    val errorType: String? = null,
)

/**
 * Machine-readable error codes attached to [DomainError] so the UI layer can present localized
 * messages without parsing or matching data-layer prose.
 */
sealed interface DomainErrorCode {
    // Server storage & session lifecycle
    data class ServerLogoutLocalClearFailed(
        val primaryErrorType: String? = null,
        val rollbackFailures: List<ServerStorageRollbackFailure> = emptyList(),
    ) : DomainErrorCode

    data class ServerDeleteLocalFailed(
        val primaryErrorType: String? = null,
        val rollbackFailures: List<ServerStorageRollbackFailure> = emptyList(),
    ) : DomainErrorCode

    data object ServerStorageFailure : DomainErrorCode

    // Icon pack repository
    data object IconPackBlankSourceUrl : DomainErrorCode

    data object IconPackInvalidSourceUrl : DomainErrorCode

    data class IconPackNotFound(
        val packId: String,
    ) : DomainErrorCode

    data class IconPackIconNotFound(
        val packId: String,
        val iconFingerprint: String? = null,
    ) : DomainErrorCode

    data class IconPackOccupiedByServers(
        val serverCount: Int,
    ) : DomainErrorCode

    data object IconPackJsonParseFailed : DomainErrorCode

    data object IconPackBlankName : DomainErrorCode

    data object IconPackBlankIconName : DomainErrorCode

    data class IconPackMissingIconUrl(
        val iconName: String,
    ) : DomainErrorCode

    data class IconPackInvalidIconUrl(
        val iconName: String? = null,
    ) : DomainErrorCode

    data class IconPackPayloadTooLarge(
        val maxBytes: Long,
    ) : DomainErrorCode

    data class IconPackRequestFailed(
        val httpStatusCode: Int? = null,
    ) : DomainErrorCode

    data class IconPackIconDownloadFailed(
        val httpStatusCode: Int? = null,
    ) : DomainErrorCode

    data object IconPackLocalStorageFailed : DomainErrorCode

    data object IconPackChangedDuringCaching : DomainErrorCode

    data object IconPackChangedDuringUpdate : DomainErrorCode

    // Media cache membership synchronization
    data object MembershipNonMediaItem : DomainErrorCode

    data object MembershipForeignMediaRef : DomainErrorCode

    data object MembershipIncompleteDetails : DomainErrorCode

    data object MembershipMissingSeriesContext : DomainErrorCode

    data object MembershipMissingHttpDate : DomainErrorCode

    data object MembershipIncompletePage : DomainErrorCode

    // Danmaku resolution & manual fetch
    data object DanmakuNoEnabledSources : DomainErrorCode

    data object DanmakuAllSourcesSearchFailed : DomainErrorCode

    data class DanmakuProviderNotFound(
        val providerId: String,
    ) : DomainErrorCode

    data object DanmakuMissingProviderAddress : DomainErrorCode

    data object DanmakuInvalidEpisodeId : DomainErrorCode

    data class DanmakuProviderHttpFailure(
        val statusCode: Int? = null,
    ) : DomainErrorCode

    data object DanmakuProviderBusinessFailure : DomainErrorCode

    data object DanmakuProviderRequestFailure : DomainErrorCode

    data object DanmakuBindingSaveFailed : DomainErrorCode

    // Sync queue storage & recovery
    data object SyncQueueReadFailed : DomainErrorCode

    data object SyncQueueActionFailed : DomainErrorCode
}
