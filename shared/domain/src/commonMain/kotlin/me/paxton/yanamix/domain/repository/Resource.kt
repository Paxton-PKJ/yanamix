package me.paxton.yanamix.domain.repository

import kotlin.time.Instant
import me.paxton.yanamix.domain.error.DomainError

/** A locally readable payload together with its revalidation state. */
data class Resource<out T>(
    /** Current local value. null means no local value; it is distinct from an empty collection. */
    val value: T?,
    /** Direct source of [value]. A missing value always has [Origin.None]. */
    val origin: Origin,
    /** Last successful server load time. null means the payload has never loaded successfully. */
    val lastLoadedAt: Instant?,
    /** Whether the data layer is revalidating with the server; this is not a user refresh gesture. */
    val isRevalidating: Boolean,
    /** Most recent server load failure. A retained [value] and a failure may coexist. */
    val lastFailure: DomainError?,
) {
    init {
        require((value == null) == (origin == Origin.None)) {
            "Resource origin must be None exactly when the local value is absent."
        }
        // ADR-0066 §1 requires every empty resource to be either loading or explainable as a failure.
        require(value != null || lastLoadedAt != null || isRevalidating || lastFailure != null) {
            "Resource without a value, successful load, revalidation, or failure is invalid."
        }
    }

    enum class Origin {
        None,
        Cache,
        Server,
    }
}
