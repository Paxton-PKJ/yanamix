package me.paxton.yanamix.danmaku.ui

import me.paxton.yanamix.danmaku.api.Danmaku
import me.paxton.yanamix.danmaku.api.DanmakuLocation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DanmakuSeekBackfillPruningTest {

    private fun rolling(id: String, time: Long, text: String = id) = Danmaku(
        id = id,
        providerId = "prune",
        playTimeMs = time,
        color = 0xFFFFFF,
        text = text,
        location = DanmakuLocation.ROLLING,
    )

    private fun fixed(id: String, time: Long, location: DanmakuLocation = DanmakuLocation.TOP) = Danmaku(
        id = id,
        providerId = "prune",
        playTimeMs = time,
        color = 0xFFFFFF,
        text = id,
        location = location,
    )

    private fun DanmakuHostState.at(ms: Long) = tick(1_000_000_000L + ms * 1_000_000L)

    private fun DanmakuHostState.snapshot(): List<Triple<String, Int, Long>> =
        visibleDanmaku.map { Triple(it.danmaku.id, it.track, it.entryTimeMs) }

    @Test
    fun seekPast10000HistoricalComments_prunesExpiredEntriesOutsideUpperBoundWindow_andMatchesExactScan() {
        val total = 10_000
        val timelineMs = 24L * 60L * 1000L
        val seekPosMs = (timelineMs * 80L) / 100L // 1,152,000 ms
        val dataset = List(total) { i ->
            val playTime = (i.toLong() * timelineMs) / total
            when {
                i % 10 == 0 -> fixed("f-$i", playTime, DanmakuLocation.TOP)
                i % 10 == 5 -> fixed("b-$i", playTime, DanmakuLocation.BOTTOM)
                else -> rolling("r-$i", playTime, "id${i}_" + "弹".repeat(6 + (i % 12)))
            }
        }
        val measurerImpl: (String) -> Float = { text ->
            var w = 0f
            for (ch in text) w += if (ch.code > 127) 24f else 12f
            w
        }

        // Exact unpruned reference (maxCharAdvancePx = null)
        var unprunedMeasures = 0
        val unprunedState = DanmakuHostState(DanmakuMotionMode.BOTH).apply {
            setWidthMeasurer(measurer = { text -> unprunedMeasures++; measurerImpl(text) }, maxCharAdvancePx = null)
            setHostSize(1920f, 1080f, 1f)
            repopulate(dataset, 0L, enterFromRightEdge = true)
            setPaused(false)
            seek(seekPosMs)
            at(seekPosMs)
        }

        // Calibrated pruned state (maxCharAdvancePx = 36f = 24f * 1.5f)
        val measuredTexts = mutableListOf<String>()
        val prunedState = DanmakuHostState(DanmakuMotionMode.BOTH).apply {
            setWidthMeasurer(measurer = { text -> measuredTexts.add(text); measurerImpl(text) }, maxCharAdvancePx = 36f)
            setHostSize(1920f, 1080f, 1f)
            repopulate(dataset, 0L, enterFromRightEdge = true)
            setPaused(false)
            seek(seekPosMs)
            at(seekPosMs)
        }

        // Exact visibility parity (IDs, tracks, entryTimes)
        assertEquals(unprunedState.snapshot(), prunedState.snapshot())

        // Zero measurements for expired comments outside the upper-bound window.
        // At 1920px / 240px·s⁻¹, baseTraverse = 8000ms; max text length is ~20 chars -> max extra = 20 * 36 / 240 * 1000 = 3000ms.
        // So no historical comment earlier than seekPosMs - 12_000ms (plus 1s jitter = ~13s) should ever be measured.
        val playTimeByText = dataset.associate { it.text to it.playTimeMs }
        val outsideWindowMeasured = measuredTexts.filter { text ->
            val t = playTimeByText[text] ?: return@filter false
            t < seekPosMs - 15_000L
        }
        assertTrue(
            outsideWindowMeasured.isEmpty(),
            "Expired comments outside the upper-bound window must not be measured, but measured ${outsideWindowMeasured.size}",
        )
        assertTrue(
            measuredTexts.size < unprunedMeasures / 20,
            "Pruned measurements (${measuredTexts.size}) should be <5% of unpruned ($unprunedMeasures)",
        )
    }

    @Test
    fun expiredCandidatesMeasuredDuringBackfill_doNotGrowBaseWidthCache() {
        // Bound is 36px/char, actual width is 6px/char (narrow ASCII).
        // For a 40-char comment:
        // - Upper-bound width = 40 * 36 = 1440px -> upper-bound lifetime = (1920 + 1440) / 240 = 14s
        // - Actual width = 40 * 6 = 240px -> actual lifetime = (1920 + 240) / 240 = 9s
        // At seekPos = 11_000ms, entry at ~0ms survives the upper bound (14s > 11s) so it IS measured,
        // but actual width shows it is already expired (9s < 11s) -> MUST NOT be inserted into baseWidthCache!
        val expiredCandidateText = "i".repeat(40)
        val inFlightText = "in-flight-comment"
        val dataset = listOf(
            rolling("expired-candidate", 0L, expiredCandidateText),
            rolling("in-flight", 8_000L, inFlightText),
        )

        val measured = mutableListOf<String>()
        val state = DanmakuHostState(DanmakuMotionMode.BOTH).apply {
            setWidthMeasurer(
                measurer = { text -> measured.add(text); text.length * 6f },
                maxCharAdvancePx = 36f,
            )
            setHostSize(1920f, 1080f, 1f)
            repopulate(dataset, 0L, enterFromRightEdge = true)
            setPaused(false)
        }

        assertEquals(0, state.baseWidthCacheSize)

        state.seek(11_000L)
        assertTrue(
            expiredCandidateText in measured,
            "Setup check: expired candidate must survive upper bound and be measured",
        )
        assertEquals(
            0,
            state.baseWidthCacheSize,
            "Expired candidate measured during backfill must not be inserted into baseWidthCache",
        )

        // Now tick to emit the in-flight comment: only the in-flight comment enters baseWidthCache.
        state.at(11_000L)
        assertEquals(listOf("in-flight"), state.visibleDanmaku.map { it.danmaku.id })
        assertEquals(1, state.baseWidthCacheSize, "Only in-flight/emitted comments should populate baseWidthCache")

        // Seeking again within the same data generation reuses the cached width of the in-flight comment.
        val measuresBeforeSecondSeek = measured.count { it == inFlightText }
        state.seek(11_500L)
        state.at(11_500L)
        assertEquals(
            measuresBeforeSecondSeek,
            measured.count { it == inFlightText },
            "In-flight comment width should be reused from baseWidthCache across seeks",
        )
        assertEquals(1, state.baseWidthCacheSize)
    }

    @Test
    fun longRollingCommentEarlyInTimeline_isStillBackfilled_whenPrecededAndFollowedByExpiredNarrowComments() {
        // 300-char rolling comment at t=10_000ms, width = 300 * 24 = 7200px -> lifetime = (1920+7200)/240 = 38s (in-flight at 35s!)
        // Preceded by expired narrow comments at t=0..9s and followed by expired narrow comments at t=15..25s.
        val longText = "長".repeat(300)
        val entries = buildList {
            for (i in 0 until 20) {
                add(rolling("before-$i", i * 400L, "短$i"))
            }
            add(rolling("long-early", 10_000L, longText))
            for (i in 0 until 40) {
                add(rolling("after-$i", 15_000L + i * 250L, "窄$i"))
            }
        }
        val measurerImpl: (String) -> Float = { it.length * 24f }
        val seekPosMs = 35_000L

        // Test with convertToSimplified = true, globalOffsetMs = 1_000L, speed = 1.0f, fontScale = 1.0f
        val config = DanmakuHostState(DanmakuMotionMode.BOTH).config.copy(
            convertToSimplified = true,
            globalOffsetMs = 1_000L,
        )

        val unpruned = DanmakuHostState(DanmakuMotionMode.BOTH).apply {
            updateConfig(config)
            setWidthMeasurer(maxCharAdvancePx = null, measurer = measurerImpl)
            setHostSize(1920f, 1080f, 1f)
            repopulate(entries, 0L, enterFromRightEdge = true)
            setPaused(false)
            seek(seekPosMs)
            at(seekPosMs)
        }

        val measuredByPruned = mutableSetOf<String>()
        val pruned = DanmakuHostState(DanmakuMotionMode.BOTH).apply {
            updateConfig(config)
            setWidthMeasurer(
                measurer = { text -> measuredByPruned.add(text); measurerImpl(text) },
                maxCharAdvancePx = 36f,
            )
            setHostSize(1920f, 1080f, 1f)
            repopulate(entries, 0L, enterFromRightEdge = true)
            setPaused(false)
            seek(seekPosMs)
            at(seekPosMs)
        }

        assertEquals(unpruned.snapshot(), pruned.snapshot())
        assertTrue(
            pruned.visibleDanmaku.any { it.danmaku.id == "long-early" },
            "Long rolling comment early in the timeline must still be backfilled",
        )
        // Expired narrow comments before and after must not have been measured.
        assertFalse(measuredByPruned.any { it.startsWith("短") }, "Expired narrow comments before long comment must be pruned")
        assertFalse(measuredByPruned.any { it.startsWith("窄") }, "Expired narrow comments after long comment must be pruned")
    }

    @Test
    fun deferredBackfillBeforeFirstLayout_prunesExpiredAndPreservesLongRollingComment() {
        val longText = "宽".repeat(300)
        val entries = listOf(
            rolling("early-expired", 0L, "短"),
            rolling("long-early", 10_000L, longText),
            rolling("mid-expired", 20_000L, "窄"),
        )
        val measured = mutableSetOf<String>()
        val state = DanmakuHostState(DanmakuMotionMode.BOTH).apply {
            setWidthMeasurer(
                measurer = { text -> measured.add(text); text.length * 24f },
                maxCharAdvancePx = 36f,
            )
            repopulate(entries, 0L, enterFromRightEdge = true)
            seek(35_000L) // before setHostSize -> deferred backfill
            setPaused(false)
            at(35_000L) // hostWidth == 0 -> deferred
        }
        assertTrue(measured.isEmpty())
        assertTrue(state.visibleDanmaku.isEmpty())

        state.setHostSize(1920f, 1080f, 1f)
        state.at(35_000L)

        assertEquals(listOf("long-early"), state.visibleDanmaku.map { it.danmaku.id })
        assertFalse("短" in measured)
        assertFalse("窄" in measured)
    }

    @Test
    fun selfCalibration_raisesBoundImmediatelyWhenRealMeasurementExceedsInitialBound() {
        val state = DanmakuHostState(DanmakuMotionMode.BOTH).apply {
            setWidthMeasurer(
                measurer = { text -> if (text == "WIDE") 200f else text.length * 10f }, // WIDE = 50px/char > 20f
                maxCharAdvancePx = 20f,
            )
            setHostSize(1920f, 1080f, 1f)
        }
        assertEquals(20f, state.currentMaxCharAdvancePx)

        // Emitting "WIDE" triggers a real measurement of 200f / 4 = 50f > 20f -> raises bound immediately.
        state.repopulate(listOf(rolling("w", 0L, "WIDE")), 0L)
        state.setPaused(false)
        state.at(1_000L)
        assertEquals(50f, state.currentMaxCharAdvancePx, "Bound should self-calibrate up to observed per-char width")

        // Installing a new measurer without a bound resets maxCharAdvancePx to null (exact mode).
        state.setWidthMeasurer { it.length * 10f }
        assertNull(state.currentMaxCharAdvancePx)
    }
}
