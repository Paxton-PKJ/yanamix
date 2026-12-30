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
    /**
     * Fallback classification for persisted non-blank `last_error_kind` values that do not match
     * one of the 12 known wire names (for example legacy or future schema values).
     */
    Unknown("Unknown"),
    ;

    companion object {
        val knownWireNames: Set<String> = entries
            .filter { it != Unknown }
            .mapTo(linkedSetOf()) { it.wireName }

        fun fromWireName(value: String?): SyncErrorKind? {
            val normalized = value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return entries.firstOrNull { it != Unknown && it.wireName == normalized } ?: Unknown
        }
    }
}
