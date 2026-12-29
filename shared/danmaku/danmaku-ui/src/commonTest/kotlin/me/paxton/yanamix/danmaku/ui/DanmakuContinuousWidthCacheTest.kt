package me.paxton.yanamix.danmaku.ui

import me.paxton.yanamix.danmaku.api.Danmaku
import me.paxton.yanamix.danmaku.api.DanmakuLocation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class DanmakuContinuousWidthCacheTest {
    private class Harness {
        val owner = Any()
        var measurements = 0
        val state = DanmakuHostState(DanmakuMotionMode.BOTH).apply {
            setWidthMeasurer(owner) { measurements++; 120f }
            setHostSize(1920f, 1080f, 1f)
            repopulate((1..3).map { index ->
                Danmaku(id = "$index", providerId = "continuous-width", playTimeMs = index * 1_000L,
                    text = "真实后续文本$index", color = 0xFFFFFF, location = DanmakuLocation.TOP)
            }, 0L, enterFromRightEdge = true)
            setPaused(false)
            tick(0L)
        }
        fun prepare() = state.nextWidthPreparation(owner)?.also { state.acceptPreparedWidth(it, 120f) }
        fun geometry() = state.visibleDanmaku.map { Triple(it.danmaku.id, it.entryTimeMs, it.track) }
    }

    @Test
    fun laterNearestCandidateCanPrepareWhileEarlierTextIsVisible() {
        val h = Harness()
        assertNotNull(h.prepare())
        h.state.tick(1_000_000_000L)
        assertEquals(listOf("1"), h.state.visibleDanmaku.map { it.danmaku.id })
        assertEquals("真实后续文本2", assertNotNull(h.prepare(), "A populated cache and existing visible text must not prevent the next real miss").text)
        h.state.tick(2_000_000_000L)
        assertEquals(0, h.measurements, "The second actual emission must consume the prepared width")
    }

    @Test
    fun repeatedPreparationKeepsEveryEmissionAndTrackWhileRemovingLaterSynchronousMisses() {
        val baseline = Harness()
        val candidate = Harness()
        for (step in 0..40) {
            candidate.prepare()
            baseline.state.tick(step * 100_000_000L)
            candidate.state.tick(step * 100_000_000L)
            assertEquals(baseline.geometry(), candidate.geometry(), "emission at step $step")
        }
        assertEquals(3, baseline.measurements)
        assertEquals(0, candidate.measurements, "All three successive real candidates must consume actual prepared widths")
    }

    @Test
    fun cachedNearestCandidateDoesNotWarmTheRestOfTheTimeline() {
        val h = Harness()
        assertEquals("真实后续文本1", assertNotNull(h.prepare()).text)
        repeat(5) { assertNull(h.state.nextWidthPreparation(h.owner)) }
        assertEquals(0, h.measurements)
        assertEquals(emptyList(), h.geometry())
    }
}
