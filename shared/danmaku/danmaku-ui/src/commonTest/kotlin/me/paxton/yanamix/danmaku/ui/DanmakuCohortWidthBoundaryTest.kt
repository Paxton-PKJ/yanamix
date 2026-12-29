package me.paxton.yanamix.danmaku.ui

import me.paxton.yanamix.danmaku.api.Danmaku
import me.paxton.yanamix.danmaku.api.DanmakuLocation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DanmakuCohortWidthBoundaryTest {
    private fun state(owner: Any) = DanmakuHostState(DanmakuMotionMode.BOTH).apply {
        setWidthMeasurer(owner) { 120f }
        setHostSize(1920f, 1080f, 1f)
        repopulate(listOf(1_000L, 1_050L, 1_051L).mapIndexed { index, time ->
            Danmaku("$index", "cohort-boundary", time, 0xFFFFFF, "边界文本$index", DanmakuLocation.TOP)
        }, 0L, enterFromRightEdge = true)
        setPaused(false)
        tick(0L)
    }

    @Test
    fun includesExactSpanEndWithoutSlidingFromTheLastPreparedMember() {
        val owner = Any()
        val state = state(owner)
        val first = assertNotNull(state.nextWidthPreparation(owner, cohort = true))
        assertEquals("边界文本0", first.text)
        assertTrue(state.acceptPreparedWidth(first, 120f))
        val boundary = assertNotNull(state.nextWidthPreparation(owner, cohort = true))
        assertEquals("边界文本1", boundary.text, "Exactly +50ms belongs to the fixed cohort")
        assertTrue(state.acceptPreparedWidth(boundary, 120f))
        assertNull(state.nextWidthPreparation(owner, cohort = true),
            "The completed +50ms member must not become a new origin that admits +51ms")
    }

    @Test
    fun replacingTheMeasurerRejectsOldCohortResultsAndReopensTheCurrentHead() {
        val owner = Any()
        val state = state(owner)
        val old = assertNotNull(state.nextWidthPreparation(owner, cohort = true))
        val replacement = Any()
        state.setWidthMeasurer(replacement) { 80f }
        assertFalse(state.acceptPreparedWidth(old, 120f))
        assertNull(state.nextWidthPreparation(owner, cohort = true))
        val current = assertNotNull(state.nextWidthPreparation(replacement, cohort = true))
        assertEquals(old.text, current.text)
        assertTrue(state.acceptPreparedWidth(current, 80f))
        assertEquals("边界文本1", assertNotNull(state.nextWidthPreparation(replacement, cohort = true)).text)
    }
}
