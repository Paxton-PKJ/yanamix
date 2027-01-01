package me.paxton.yanamix.feature.library

/** One image request that the current Library UI can actually render. */
internal data class LibraryWarmRequest(
    val key: String,
    val url: String,
    val fullSize: Boolean,
    val widthPx: Int? = null,
    val heightPx: Int? = null,
)

/** A progression unit. Requests in one unit are handed to Coil together. */
internal data class LibraryWarmUnit(
    val key: String,
    val requests: List<LibraryWarmRequest>,
)

internal data class LibraryWarmLedger(
    val successfulRequestKeys: Set<String> = emptySet(),
    val failedRequestKeys: Set<String> = emptySet(),
) {
    val completedRequestKeys: Set<String>
        get() = successfulRequestKeys + failedRequestKeys

    fun markSuccess(requestKey: String): LibraryWarmLedger = copy(
        successfulRequestKeys = successfulRequestKeys + requestKey,
        failedRequestKeys = failedRequestKeys - requestKey,
    )

    fun markFailure(requestKey: String): LibraryWarmLedger = if (requestKey in successfulRequestKeys) {
        this
    } else {
        copy(failedRequestKeys = failedRequestKeys + requestKey)
    }

    fun markBatch(
        succeededRequestKeys: Set<String> = emptySet(),
        failedRequestKeys: Set<String> = emptySet(),
    ): LibraryWarmLedger {
        if (succeededRequestKeys.isEmpty() && failedRequestKeys.isEmpty()) return this
        val nextSucceeded = this.successfulRequestKeys + succeededRequestKeys
        val nextFailed = (this.failedRequestKeys - succeededRequestKeys) + (failedRequestKeys - nextSucceeded)
        if (nextSucceeded == this.successfulRequestKeys && nextFailed == this.failedRequestKeys) return this
        return copy(
            successfulRequestKeys = nextSucceeded,
            failedRequestKeys = nextFailed,
        )
    }

    fun reconcile(
        currentRequestKeys: Set<String>,
        reopenFailures: Boolean,
    ): LibraryWarmLedger = LibraryWarmLedger(
        successfulRequestKeys = successfulRequestKeys.intersect(currentRequestKeys),
        failedRequestKeys = if (reopenFailures) {
            emptySet()
        } else {
            failedRequestKeys.intersect(currentRequestKeys)
        },
    )
}

internal data class LibraryWholePageWarmPlan(
    val visibleRequests: List<LibraryWarmRequest>,
    val backgroundUnits: List<LibraryWarmUnit>,
) {
    val remainingRequestKeys: Set<String>
        get() = buildSet {
            visibleRequests.forEach { add(it.key) }
            backgroundUnits.forEach { unit -> unit.requests.forEach { add(it.key) } }
        }

    val isTerminal: Boolean
        get() = visibleRequests.isEmpty() && backgroundUnits.isEmpty()
}

/**
 * Produces one complete page-generation plan without performing I/O.
 *
 * Unresolved visible requests form an exclusive foreground lane. Once that lane is empty, background units
 * start at [anchorUnitKey], continue to the page end, then wrap exactly once to the page start. Duplicate image
 * identities are owned by their first unit only, so the same scoped request is never scheduled twice by a plan.
 */
internal fun libraryWholePageWarmPlan(
    units: List<LibraryWarmUnit>,
    anchorUnitKey: String?,
    visibleRequestKeys: Set<String>,
    ledger: LibraryWarmLedger,
): LibraryWholePageWarmPlan {
    val uniqueRequestsByKey = linkedMapOf<String, LibraryWarmRequest>()
    units.forEach { unit ->
        unit.requests.forEach { request -> uniqueRequestsByKey.putIfAbsent(request.key, request) }
    }
    val completed = ledger.completedRequestKeys
    val unresolvedVisible = visibleRequestKeys.mapNotNull { key ->
        uniqueRequestsByKey[key]?.takeIf { key !in completed }
    }
    if (unresolvedVisible.isNotEmpty()) {
        return LibraryWholePageWarmPlan(
            visibleRequests = unresolvedVisible,
            backgroundUnits = emptyList(),
        )
    }

    if (units.isEmpty()) return LibraryWholePageWarmPlan(emptyList(), emptyList())
    val anchorIndex = units.indexOfFirst { it.key == anchorUnitKey }.takeIf { it >= 0 } ?: 0
    val orderedUnits = units.drop(anchorIndex) + units.take(anchorIndex)
    val claimed = mutableSetOf<String>()
    val remainingUnits = orderedUnits.mapNotNull { unit ->
        val requests = unit.requests.filter { request ->
            request.key !in completed && claimed.add(request.key)
        }
        unit.takeIf { requests.isNotEmpty() }?.copy(requests = requests)
    }
    return LibraryWholePageWarmPlan(
        visibleRequests = emptyList(),
        backgroundUnits = remainingUnits,
    )
}
