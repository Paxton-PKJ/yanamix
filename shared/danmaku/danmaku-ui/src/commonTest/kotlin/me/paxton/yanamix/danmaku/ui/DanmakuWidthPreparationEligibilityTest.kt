package me.paxton.yanamix.danmaku.ui

import androidx.compose.ui.unit.LayoutDirection
import me.paxton.yanamix.danmaku.api.Danmaku
import me.paxton.yanamix.danmaku.api.DanmakuLocation
import kotlin.test.Test
import kotlin.test.assertEquals

class DanmakuWidthPreparationEligibilityTest {
    private fun data() = listOf(
        Danmaku("first", "eligibility", 1_000L, 0xFFFFFF, "first", DanmakuLocation.TOP),
        Danmaku("future", "eligibility", 100_000L, 0xFFFFFF, "future", DanmakuLocation.TOP),
    )
    private class Preparer : DanmakuInitialWidthPreparer {
        override val initialWidthPreparationEnabled = true
        override val continuousWidthPreparationEnabled = true
        val texts = ArrayList<String>()
        override fun prepareInitialWidth(input: DanmakuInitialWidthInput, isCurrent: () -> Boolean,
            onFinished: () -> Unit, publish: (Float) -> Unit) {
            texts.add(input.text)
            try { if (isCurrent()) publish(120f) } finally { onFinished() }
        }
    }
    private fun draw(attempt: InitialWidthPreparationAttempt, state: DanmakuHostState, owner: Any, worker: Preparer) =
        attempt.prepare(state, owner, worker, false, 1f, 1f, LayoutDirection.Ltr)

    @Test
    fun noticeExpiryRestoresPreparationBeforeTheUnchangedFutureCursorIsDue() {
        val owner = Any()
        val state = DanmakuHostState(DanmakuMotionMode.BOTH).apply {
            setWidthMeasurer(owner) { 120f }
            setHostSize(1920f, 1080f, 1f)
            repopulate(data(), 0L, enterFromRightEdge = true)
            showNotice("notice")
            setPaused(false)
            tick(0L)
        }
        val worker = Preparer()
        val attempt = InitialWidthPreparationAttempt()
        for (step in 0..200) {
            state.tick(step * 100_000_000L)
            draw(attempt, state, owner, worker)
        }
        assertEquals(listOf("future"), worker.texts, "After the notice leaves, the same future cursor must become eligible")
    }

    @Test
    fun pendingBackfillReleaseRestoresPreparationWithoutMovingTheFutureCursor() {
        val owner = Any()
        val state = DanmakuHostState(DanmakuMotionMode.BOTH).apply {
            setWidthMeasurer(owner) { 120f }
            repopulate(data(), 0L, enterFromRightEdge = true)
            seek(0L)
            setHostSize(1920f, 1080f, 1f)
            setPaused(false)
        }
        val worker = Preparer()
        val attempt = InitialWidthPreparationAttempt()
        draw(attempt, state, owner, worker)
        assertEquals(emptyList(), worker.texts)
        state.tick(0L)
        draw(attempt, state, owner, worker)
        assertEquals(listOf("first"), worker.texts)
    }

    @Test
    fun blockedFutureTailIsNotRescannedWheneverOneBlockedEntryBecomesDue() {
        var baselineChecks = 0
        var candidateChecks = 0
        val owner = Any()
        fun state(predicate: (Danmaku) -> Boolean) = DanmakuHostState(DanmakuMotionMode.BOTH).apply {
            setWidthMeasurer(owner) { 120f }
            setHostSize(1920f, 1080f, 1f)
            repopulate((1..20).map { Danmaku("$it", "blocked", it * 1_000L, 0xFFFFFF, "$it", DanmakuLocation.TOP) },
                0L, enterFromRightEdge = true)
            setBlockPredicate(predicate)
            setPaused(false)
            tick(0L)
        }
        val baseline = state { baselineChecks++; true }
        val candidate = state { candidateChecks++; true }
        val attempt = InitialWidthPreparationAttempt()
        val worker = Preparer()
        for (step in 0..210) {
            baseline.tick(step * 100_000_000L)
            candidate.tick(step * 100_000_000L)
            draw(attempt, candidate, owner, worker)
        }
        assertEquals(20, baselineChecks)
        assertEquals(baselineChecks * 2, candidateChecks, "At most one preparation eligibility check plus the original emission check per entry")
        assertEquals(emptyList(), worker.texts)
    }
}
