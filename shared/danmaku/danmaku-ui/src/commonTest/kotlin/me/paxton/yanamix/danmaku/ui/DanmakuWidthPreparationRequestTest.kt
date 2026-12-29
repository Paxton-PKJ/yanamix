package me.paxton.yanamix.danmaku.ui

import androidx.compose.ui.unit.LayoutDirection
import me.paxton.yanamix.danmaku.api.Danmaku
import me.paxton.yanamix.danmaku.api.DanmakuLocation
import kotlin.test.Test
import kotlin.test.assertEquals

class DanmakuWidthPreparationRequestTest {
    private class Preparer : DanmakuInitialWidthPreparer {
        override val initialWidthPreparationEnabled = true
        override val continuousWidthPreparationEnabled = true
        override var widthPreparationPending = false
        var calls = 0
        var complete: () -> Unit = {}
        override fun prepareInitialWidth(input: DanmakuInitialWidthInput, isCurrent: () -> Boolean,
            onFinished: () -> Unit, publish: (Float) -> Unit) {
            calls++
            widthPreparationPending = true
            complete = { try { if (isCurrent()) publish(120f) } finally { widthPreparationPending = false; onFinished() } }
        }
    }

    private fun state(owner: Any) = DanmakuHostState(DanmakuMotionMode.BOTH).apply {
        setWidthMeasurer(owner) { 120f }
        setHostSize(1920f, 1080f, 1f)
        repopulate((1..3).map { Danmaku("$it", "requests", it * 1_000L, 0xFFFFFF, "真实条目$it", DanmakuLocation.TOP) },
            0L, enterFromRightEdge = true)
        setPaused(false)
        tick(0L)
    }

    @Test
    fun pendingAndCompletedRequestsNeverCreateAQueueOfFutureText() {
        val owner = Any()
        val state = state(owner)
        val attempt = InitialWidthPreparationAttempt()
        val worker = Preparer()
        fun draw() = attempt.prepare(state, owner, worker, false, 1f, 1f, LayoutDirection.Ltr)
        repeat(10) { draw() }
        assertEquals(1, worker.calls, "At most one queued/running request")
        worker.complete()
        repeat(10) { draw() }
        assertEquals(1, worker.calls, "Completion does not warm subsequent timeline entries")
        state.tick(1_000_000_000L)
        draw()
        assertEquals(2, worker.calls)
        state.seek(1_500L)
        repeat(10) { draw() }
        assertEquals(2, worker.calls, "An obsolete request still owns its in-flight slot")
        worker.complete()
        state.tick(1_001_000_000L)
        draw()
        assertEquals(3, worker.calls, "Stale completion must release the slot for the new cursor")
    }

    @Test
    fun blockedTimelineIsNotRescannedAtDisplayFrequency() {
        val owner = Any()
        val state = state(owner)
        var checks = 0
        state.setBlockPredicate { checks++; true }
        val attempt = InitialWidthPreparationAttempt()
        val worker = Preparer()
        repeat(100) { attempt.prepare(state, owner, worker, false, 1f, 1f, LayoutDirection.Ltr) }
        assertEquals(1, checks)
        assertEquals(0, worker.calls)
    }

    @Test
    fun replacingTheUiAttemptCannotQueueBehindAnExistingRendererRequest() {
        val owner = Any()
        val state = state(owner)
        val worker = Preparer()
        InitialWidthPreparationAttempt().prepare(state, owner, worker, false, 1f, 1f, LayoutDirection.Ltr)
        InitialWidthPreparationAttempt().prepare(state, owner, worker, false, 1f, 1f, LayoutDirection.Ltr)
        assertEquals(1, worker.calls)
        worker.complete()
    }
}
