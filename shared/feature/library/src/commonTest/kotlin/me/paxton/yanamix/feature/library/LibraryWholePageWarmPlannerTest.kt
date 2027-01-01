package me.paxton.yanamix.feature.library

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

class LibraryWholePageWarmPlannerTest {
    private val units = listOf(
        unit("recommendation:0", "r0-primary", "r0-logo"),
        unit("recommendation:1", "r1-primary", "r1-logo"),
        unit("categories", "c0", "c1"),
        unit("watch-history", "h0", "h1"),
        unit("media:movies", "m0", "m1", "m2"),
        unit("media:shows", "s0", "s1"),
    )

    @Test
    fun middleAnchorTraversesDownThenWrapsToPageStart() {
        val plan = libraryWholePageWarmPlan(
            units = units,
            anchorUnitKey = "watch-history",
            visibleRequestKeys = emptySet(),
            ledger = LibraryWarmLedger(),
        )

        assertEquals(
            listOf(
                "watch-history",
                "media:movies",
                "media:shows",
                "recommendation:0",
                "recommendation:1",
                "categories",
            ),
            plan.backgroundUnits.map { it.key },
        )
    }

    @Test
    fun endAnchorWrapsAndCoversEveryUnitExactlyOnce() {
        val plan = libraryWholePageWarmPlan(
            units = units,
            anchorUnitKey = "media:shows",
            visibleRequestKeys = emptySet(),
            ledger = LibraryWarmLedger(),
        )

        assertEquals(
            listOf(
                "media:shows",
                "recommendation:0",
                "recommendation:1",
                "categories",
                "watch-history",
                "media:movies",
            ),
            plan.backgroundUnits.map { it.key },
        )
        assertEquals(units.flatMap { it.requests }.map { it.key }.toSet(), plan.remainingRequestKeys)
    }

    @Test
    fun unresolvedVisibleRequestsYieldAllBackgroundWork() {
        val plan = libraryWholePageWarmPlan(
            units = units,
            anchorUnitKey = "media:movies",
            visibleRequestKeys = setOf("m0", "m1"),
            ledger = LibraryWarmLedger(successfulRequestKeys = setOf("m0")),
        )

        assertEquals(listOf("m1"), plan.visibleRequests.map { it.key })
        assertTrue(plan.backgroundUnits.isEmpty())
    }

    @Test
    fun completedAndFailedRequestsAreExcludedWithoutFailureBecomingSuccess() {
        val ledger = LibraryWarmLedger(
            successfulRequestKeys = setOf("m0"),
            failedRequestKeys = setOf("m1"),
        )
        val plan = libraryWholePageWarmPlan(
            units = units,
            anchorUnitKey = "media:movies",
            visibleRequestKeys = emptySet(),
            ledger = ledger,
        )

        assertEquals(listOf("m2"), plan.backgroundUnits.first().requests.map { it.key })
        assertEquals(setOf("m0"), ledger.successfulRequestKeys)
        assertEquals(setOf("m1"), ledger.failedRequestKeys)
    }

    @Test
    fun duplicateRenderedIdentityIsScheduledOnlyOnce() {
        val duplicate = listOf(
            unit("categories", "shared"),
            unit("media:movies", "shared", "unique"),
        )
        val plan = libraryWholePageWarmPlan(
            units = duplicate,
            anchorUnitKey = "categories",
            visibleRequestKeys = emptySet(),
            ledger = LibraryWarmLedger(),
        )

        assertEquals(listOf("shared"), plan.backgroundUnits[0].requests.map { it.key })
        assertEquals(listOf("unique"), plan.backgroundUnits[1].requests.map { it.key })
    }

    @Test
    fun terminalPlanHasNoRemainingWork() {
        val allKeys = units.flatMap { it.requests }.map { it.key }.toSet()
        val plan = libraryWholePageWarmPlan(
            units = units,
            anchorUnitKey = "categories",
            visibleRequestKeys = emptySet(),
            ledger = LibraryWarmLedger(successfulRequestKeys = allKeys),
        )

        assertTrue(plan.isTerminal)
        assertTrue(plan.backgroundUnits.isEmpty())
        assertTrue(plan.visibleRequests.isEmpty())
    }

    @Test
    fun manualRefreshPreservesSuccessAndReopensFailures() {
        val currentKeys = setOf("kept-success", "kept-failure", "new")
        val refreshed = LibraryWarmLedger(
            successfulRequestKeys = setOf("kept-success", "removed-success"),
            failedRequestKeys = setOf("kept-failure", "removed-failure"),
        ).reconcile(currentRequestKeys = currentKeys, reopenFailures = true)

        assertEquals(setOf("kept-success"), refreshed.successfulRequestKeys)
        assertTrue(refreshed.failedRequestKeys.isEmpty())
    }

    @Test
    fun reorderReconciliationPreservesCurrentFailureWhenNotManualRefresh() {
        val reconciled = LibraryWarmLedger(
            successfulRequestKeys = setOf("success"),
            failedRequestKeys = setOf("failure"),
        ).reconcile(
            currentRequestKeys = setOf("failure", "success", "new"),
            reopenFailures = false,
        )

        assertEquals(setOf("success"), reconciled.successfulRequestKeys)
        assertEquals(setOf("failure"), reconciled.failedRequestKeys)
    }

    @Test
    fun markBatchAppliesSucceededAndFailedKeysInOneUpdate() {
        val updated = LibraryWarmLedger(
            successfulRequestKeys = setOf("existing-ok"),
            failedRequestKeys = setOf("existing-fail"),
        ).markBatch(
            succeededRequestKeys = setOf("ok-1", "ok-2"),
            failedRequestKeys = setOf("fail-1", "fail-2"),
        )

        assertEquals(setOf("existing-ok", "ok-1", "ok-2"), updated.successfulRequestKeys)
        assertEquals(setOf("existing-fail", "fail-1", "fail-2"), updated.failedRequestKeys)
    }

    @Test
    fun markBatchPreservesSuccessOverFailureAndPromotesRecoveredFailures() {
        val updated = LibraryWarmLedger(
            successfulRequestKeys = setOf("already-ok"),
            failedRequestKeys = setOf("recovered", "stays-failed"),
        ).markBatch(
            succeededRequestKeys = setOf("recovered", "both"),
            failedRequestKeys = setOf("already-ok", "both", "new-fail"),
        )

        assertEquals(setOf("already-ok", "recovered", "both"), updated.successfulRequestKeys)
        assertEquals(setOf("stays-failed", "new-fail"), updated.failedRequestKeys)
    }

    @Test
    fun markBatchReturnsSameInstanceForEmptyOrNoOpUpdates() {
        val initial = LibraryWarmLedger(
            successfulRequestKeys = setOf("ok"),
            failedRequestKeys = setOf("fail"),
        )

        assertSame(initial, initial.markBatch())
        assertSame(initial, initial.markBatch(succeededRequestKeys = setOf("ok"), failedRequestKeys = setOf("ok", "fail")))
    }

    private fun unit(key: String, vararg requestKeys: String): LibraryWarmUnit = LibraryWarmUnit(
        key = key,
        requests = requestKeys.map { requestKey ->
            LibraryWarmRequest(
                key = requestKey,
                url = "https://example.invalid/$requestKey",
                fullSize = key.startsWith("recommendation:"),
            )
        },
    )
}
