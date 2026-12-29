package me.paxton.yanamix.danmaku.ui

import me.paxton.yanamix.danmaku.api.Danmaku
import me.paxton.yanamix.danmaku.api.DanmakuLocation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DanmakuInitialWidthCacheTest {
    private fun entry(id: String = "first", time: Long = 1_000L, text: String = "实际首条") = Danmaku(
        id = id, providerId = "initial-width", playTimeMs = time, text = text,
        color = 0xFFFFFF, location = DanmakuLocation.TOP,
    )

    private class Harness(data: List<Danmaku>) {
        val owner = Any()
        var measurements = 0
        val state = DanmakuHostState(DanmakuMotionMode.BOTH).apply {
            setWidthMeasurer(owner) { measurements++; 120f }
            setHostSize(1920f, 1080f, 1f)
            repopulate(data, 0L, enterFromRightEdge = true)
            setPaused(false)
            tick(0L)
        }
        fun emit() { state.tick(2_000_000_000L) }
    }

    @Test
    fun timelyActualWidthIsConsumedWithoutASynchronousCacheMiss() {
        val harness = Harness(listOf(entry()))
        val ticket = assertNotNull(harness.state.initialWidthPreparation(harness.owner))
        assertEquals("实际首条", ticket.text)
        harness.state.acceptPreparedWidth(ticket, 120f)
        harness.emit()
        assertEquals(0, harness.measurements, "The actual emitted text must consume its prepared width")
        assertEquals(listOf("first"), harness.state.visibleDanmaku.map { it.danmaku.id })
        assertEquals(120f, harness.state.measuredWidth(harness.state.visibleDanmaku.single()))
    }

    @Test
    fun missingOrLatePreparationKeepsTheOriginalMeasurementAndCannotOverwriteIt() {
        val harness = Harness(listOf(entry()))
        val ticket = assertNotNull(harness.state.initialWidthPreparation(harness.owner))
        harness.emit()
        assertEquals(1, harness.measurements)
        assertFalse(harness.state.stillNeedsPreparedWidth(ticket))
        assertFalse(harness.state.acceptPreparedWidth(ticket, 999f))
        assertEquals(120f, harness.state.measuredWidth(harness.state.visibleDanmaku.single()))
        assertEquals(1, harness.measurements)
    }

    @Test
    fun staleRequestsCannotPopulateAChangedMeasurementOrTimeline() {
        val changes: List<(Harness) -> Unit> = listOf(
            { it.state.seek(500L) },
            { it.state.repopulate(listOf(entry(text = "新数据")), 0L, enterFromRightEdge = true) },
            { it.state.setWidthMeasurer(it.owner) { 240f } },
            { it.state.setWidthMeasurer(Any()) { 240f } },
            { it.state.updateConfig(it.state.config.copy(bold = true)) },
            { it.state.updateConfig(it.state.config.copy(convertToSimplified = true)) },
            { it.state.updateConfig(it.state.config.copy(fontScale = 1.25f)) },
            { it.state.setBlockPredicate { false } },
            { it.state.setHostSize(1920f, 1080f, 2f) },
            { it.state.showNotice("实际通知") },
        )
        for ((index, change) in changes.withIndex()) {
            val harness = Harness(listOf(entry()))
            val ticket = assertNotNull(harness.state.initialWidthPreparation(harness.owner))
            change(harness)
            assertFalse(harness.state.stillNeedsPreparedWidth(ticket), "stale request $index")
            assertFalse(harness.state.acceptPreparedWidth(ticket, 120f), "stale admission $index")
        }
    }

    @Test
    fun candidatesRespectFiltersAndNeverSkipADueLegitimateMiss() {
        val harness = Harness(listOf(entry("blocked", 1_000L, "屏蔽项"), entry("allowed", 2_000L, "实际候选")))
        harness.state.setBlockPredicate { it.id == "blocked" }
        assertEquals("实际候选", assertNotNull(harness.state.initialWidthPreparation(harness.owner)).text)
        assertNull(harness.state.initialWidthPreparation(Any()), "Another Host does not own the installed measurer")
        harness.state.seek(2_000L)
        assertNull(harness.state.initialWidthPreparation(harness.owner), "A due miss cannot be skipped for prefetch")
        assertEquals(0, harness.measurements)
        harness.state.showNotice("实际通知")
        assertNull(harness.state.initialWidthPreparation(harness.owner))
    }

    @Test
    fun preparingAWidthDoesNotReserveTracksOrChangeEntriesAndFollowingEmissions() {
        val data = listOf(entry(), entry("second", 1_100L, "后续条目"))
        val baseline = Harness(data)
        val prepared = Harness(data)
        val ticket = assertNotNull(prepared.state.initialWidthPreparation(prepared.owner))
        prepared.state.acceptPreparedWidth(ticket, 120f)
        assertTrue(prepared.state.visibleDanmaku.isEmpty())
        baseline.emit(); prepared.emit()
        fun geometry(h: Harness) = h.state.visibleDanmaku.map { Triple(it.danmaku.id, it.entryTimeMs, it.track) }
        assertEquals(geometry(baseline), geometry(prepared))
        assertEquals(listOf("first", "second"), prepared.state.visibleDanmaku.map { it.danmaku.id })
    }
}
