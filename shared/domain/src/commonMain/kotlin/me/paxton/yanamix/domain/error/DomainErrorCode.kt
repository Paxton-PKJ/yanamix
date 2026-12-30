package me.paxton.yanamix.domain.error

/**
 * Structured, UI-resolvable error codes produced by data/domain layers so pure KMP modules
 * never branch on UI display language or embed Compose dependencies.
 */
sealed interface DomainErrorCode {
    data object IconPackBlankSourceUrl : DomainErrorCode
    data class IconPackNotFound(val packId: String) : DomainErrorCode
    data class IconPackOccupiedByServers(val serverCount: Int) : DomainErrorCode
    data object IconPackJsonParseFailed : DomainErrorCode
    data object IconPackBlankPackName : DomainErrorCode
    data object IconPackBlankIconName : DomainErrorCode
    data class IconPackMissingIconUrl(val iconName: String) : DomainErrorCode
    data object IconPackRequestFailed : DomainErrorCode
    data object IconPackDownloadFailed : DomainErrorCode
    data object IconPackLocalStorageFailed : DomainErrorCode
    data object IconPackChangedDuringCaching : DomainErrorCode
    data object IconPackChangedDuringUpdate : DomainErrorCode
    data object MembershipNonMediaItem : DomainErrorCode
    data object MembershipForeignRef : DomainErrorCode
    data object MembershipIncompleteEpisodeDetails : DomainErrorCode
    data object MembershipMissingSeriesContext : DomainErrorCode
}
