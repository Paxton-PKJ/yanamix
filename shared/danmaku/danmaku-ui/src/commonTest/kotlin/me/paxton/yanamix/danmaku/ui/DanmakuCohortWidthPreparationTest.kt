package me.paxton.yanamix.danmaku.ui

import androidx.compose.ui.unit.LayoutDirection
import me.paxton.yanamix.danmaku.api.Danmaku
import me.paxton.yanamix.danmaku.api.DanmakuLocation
import kotlin.test.Test
import kotlin.test.assertEquals

class DanmakuCohortWidthPreparationTest {
    private class Preparer(override val cohortWidthPreparationEnabled: Boolean = true) : DanmakuInitialWidthPreparer {
        override val initialWidthPreparationEnabled = true
        override val continuousWidthPreparationEnabled = true
        override var widthPreparationPending = false
        val texts = mutableListOf<String>()
        var complete: () -> Unit = {}
        override fun prepareInitialWidth(input: DanmakuInitialWidthInput, isCurrent: () -> Boolean,
            onFinished: () -> Unit, publish: (Float) -> Unit) {
            texts += input.text
            widthPreparationPending = true
            complete = {
                try { if (isCurrent()) publish(120f) }
                finally { widthPreparationPending = false; onFinished() }
            }
        }
    }

    private class Harness(times: List<Long> = listOf(1_000L, 1_002L, 1_004L, 2_000L), cohort: Boolean = true) {
        val owner = Any()
        var measurements = 0
        val worker = Preparer(cohort)
        private val attempt = InitialWidthPreparationAttempt()
        val state = DanmakuHostState(DanmakuMotionMode.BOTH).apply {
            setWidthMeasurer(owner) { measurements++; 120f }
            setHostSize(1920f, 1080f, 1f)
            repopulate(times.mapIndexed { index, time ->
                Danmaku("$index", "cohort-width", time, 0xFFFFFF, "同批文本$index", DanmakuLocation.TOP)
            }, 0L, enterFromRightEdge = true)
            setPaused(false)
            tick(0L)
        }
        fun draw() = attempt.prepare(state, owner, worker, false, 1f, 1f, LayoutDirection.Ltr)
        fun geometry() = state.visibleDanmaku.map { Triple(it.danmaku.id, it.entryTimeMs, it.track) }
    }

    @Test
    fun completionOffersOnlyTheNextRealDrawWithinOneUpcomingCohort() {
        val h = Harness()
        h.draw()
        h.draw()
        assertEquals(listOf("同批文本0"), h.worker.texts, "One renderer request remains in flight")
        h.worker.complete()
        assertEquals(1, h.worker.texts.size, "Completion itself must not schedule work")
        h.draw()
        assertEquals(listOf("同批文本0", "同批文本1"), h.worker.texts,
            "The next real draw can prepare the second text that the same tick would emit")
        h.worker.complete()
        h.draw()
        h.worker.complete()
        repeat(4) { h.draw() }
        assertEquals(listOf("同批文本0", "同批文本1", "同批文本2"), h.worker.texts,
            "Completing the cohort must not start warming the later timeline")
    }

    @Test
    fun emittedBurstConsumesPreparedWidthsWithIdenticalEntriesAndTracks() {
        val baseline = Harness()
        val candidate = Harness()
        repeat(3) { candidate.draw(); candidate.worker.complete() }
        baseline.state.tick(1_000_000_000L)
        candidate.state.tick(1_000_000_000L)
        assertEquals(3, baseline.measurements)
        assertEquals(baseline.geometry(), candidate.geometry())
        assertEquals(0, candidate.measurements, "Every real member of this burst must consume its prepared width")
    }

    @Test
    fun cohortDoesNotCrossTheExistingEmissionLookAheadSpan() {
        val h = Harness(listOf(1_000L, 1_051L))
        h.draw()
        h.worker.complete()
        repeat(4) { h.draw() }
        assertEquals(listOf("同批文本0"), h.worker.texts)
    }

    @Test
    fun filteredMemberStopsTheOpportunityBeforeLaterText() {
        val h = Harness()
        h.state.setBlockPredicate { it.id == "1" }
        h.draw()
        h.worker.complete()
        repeat(4) { h.draw() }
        assertEquals(listOf("同批文本0"), h.worker.texts)
    }

    @Test
    fun explicitNearestControlKeepsTheOriginalCachedHeadBoundary() {
        val h = Harness(cohort = false)
        h.draw()
        h.worker.complete()
        repeat(4) { h.draw() }
        assertEquals(listOf("同批文本0"), h.worker.texts)
        h.state.tick(1_000_000_000L)
        assertEquals(2, h.measurements)
    }
}
