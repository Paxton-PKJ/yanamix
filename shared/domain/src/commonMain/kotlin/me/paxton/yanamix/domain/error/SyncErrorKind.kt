package me.paxton.yanamix.domain.error

/**
 * Typed failure classification for pending sync operations persisted in `last_error_kind`.
 */
enum class SyncErrorKind(val wireName: String) {
    Offline("Offline"),
    Blocked("Blocked"),
    Validation("Validation"),
    Unsupported("Unsupported"),
    StorageFailure("StorageFailure"),
    NetworkFailure("NetworkFailure"),
    ResponseFailure("ResponseFailure"),
    Unauthorized("Unauthorized"),
    PermissionDenied("PermissionDenied"),
    NotFound("NotFound"),
    ExternalFailure("ExternalFailure"),
    SupersededAuthenticationFailure("SupersededAuthenticationFailure"),
    ;

    companion object {
        fun fromWireName(value: String?): SyncErrorKind? =
            entries.firstOrNull { it.wireName == value }
    }
}
