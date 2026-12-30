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
            forEachCodePoint(text) { cp -> w += if (cp > 127) 24f else 12f }
            w
        }

        // Exact unpruned reference (codePointAdvanceMeasurer = null)
        var unprunedMeasures = 0
        val unprunedState = DanmakuHostState(DanmakuMotionMode.BOTH).apply {
            setWidthMeasurer(codePointAdvanceMeasurer = null) { text -> unprunedMeasures++; measurerImpl(text) }
            setHostSize(1920f, 1080f, 1f)
            repopulate(dataset, 0L, enterFromRightEdge = true)
            setPaused(false)
            seek(seekPosMs)
            at(seekPosMs)
        }

        // Content-calibrated pruned state (derives exact max code-point advance = 24f from dataset)
        val measuredTexts = mutableListOf<String>()
        val prunedState = DanmakuHostState(DanmakuMotionMode.BOTH).apply {
            setWidthMeasurer(codePointAdvanceMeasurer = measurerImpl) { text ->
                measuredTexts.add(text)
                measurerImpl(text)
            }
            setHostSize(1920f, 1080f, 1f)
            repopulate(dataset, 0L, enterFromRightEdge = true)
            setPaused(false)
            seek(seekPosMs)
            at(seekPosMs)
        }

        // Exact visibility parity (IDs, tracks, entryTimes)
        assertEquals(unprunedState.snapshot(), prunedState.snapshot())
        assertEquals(24f, prunedState.currentMaxCodePointAdvancePx)

        // Zero measurements for expired comments outside the upper-bound window.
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
        // Code point 'a' has single-codepoint advance 36f, but full string has negative kerning -> 6f per char.
        // For a 40-char comment:
        // - Code-point upper bound = 40 * 36 = 1440px -> upper-bound lifetime = (1920 + 1440) / 240 = 14s
        // - Actual width = 40 * 6 = 240px -> actual lifetime = (1920 + 240) / 240 = 9s
        // At seekPos = 11_000ms, entry at ~0ms survives the upper bound (14s > 11s) so it IS measured,
        // but actual width shows it is already expired (9s < 11s) -> MUST NOT be inserted into baseWidthCache!
        val expiredCandidateText = "a".repeat(40)
        val inFlightText = "in-flight-comment"
        val dataset = listOf(
            rolling("expired-candidate", 0L, expiredCandidateText),
            rolling("in-flight", 8_000L, inFlightText),
        )

        val measured = mutableListOf<String>()
        val state = DanmakuHostState(DanmakuMotionMode.BOTH).apply {
            setWidthMeasurer(
                codePointAdvanceMeasurer = { 36f },
                measurer = { text -> measured.add(text); text.length * 6f },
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
        val measurerImpl: (String) -> Float = { countCodePoints(it) * 24f }
        val seekPosMs = 35_000L

        val config = DanmakuHostState(DanmakuMotionMode.BOTH).config.copy(
            convertToSimplified = true,
            globalOffsetMs = 1_000L,
        )

        val unpruned = DanmakuHostState(DanmakuMotionMode.BOTH).apply {
            updateConfig(config)
            setWidthMeasurer(codePointAdvanceMeasurer = null, measurer = measurerImpl)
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
                codePointAdvanceMeasurer = measurerImpl,
                measurer = { text -> measuredByPruned.add(text); measurerImpl(text) },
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
        val measurerImpl: (String) -> Float = { countCodePoints(it) * 24f }
        val measured = mutableSetOf<String>()
        val state = DanmakuHostState(DanmakuMotionMode.BOTH).apply {
            setWidthMeasurer(
                codePointAdvanceMeasurer = measurerImpl,
                measurer = { text -> measured.add(text); measurerImpl(text) },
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
    fun customWideGlyphsExceedingReferenceMultiplier_areNeverDroppedOnSeekBackfill_whileExpiredCommentsStayPruned() {
        // Simulates a custom display font where standard reference glyphs ("W", "M", "国", "齉", "＠", "—")
        // are all <= 24px (so a 6-glyph x 1.5 heuristic would estimate 36px/char), while:
        // - Arabic ligature '﷽' (U+FDFD) is 240px wide (10x wider than '国')
        // - Rare CJK Ext B '𰻞' (U+30EDE, surrogate pair) is 180px wide
        // - Custom display symbol '★' is 200px wide
        // - Emoji '😀' (U+1F600, surrogate pair) is 160px wide
        val wideCjk = "\uD883\uDEDE" // 𰻞 (U+30EDE)
        val emoji = "\uD83D\uDE00" // 😀 (U+1F600)
        val customFontMeasurer: (String) -> Float = { text ->
            var w = 0f
            forEachCodePoint(text) { cp ->
                w += when (cp) {
                    0xFDFD -> 240f // ﷽
                    0x30EDE -> 180f // 𰻞
                    '★'.code -> 200f
                    0x1F600 -> 160f // 😀
                    else -> if (cp > 127) 24f else 12f
                }
            }
            w
        }

        // 2,000 expired normal comments across 0..500s + wide-glyph comments that are STILL ON SCREEN at seekPos = 520_000ms.
        // At 1920px / 240px/s, baseTraverse = 8,000ms.
        // - 20x '﷽' = 4,800px -> extra 20,000ms -> total lifetime 28,000ms -> at t=496_000ms, still on screen at 520_000ms!
        //   (A 36px/char heuristic would estimate 20*36 = 720px -> 3,000ms extra -> total 11,000ms -> FALSELY DROPPED!)
        // - 20x '𰻞' = 3,600px -> extra 15,000ms -> total lifetime 23,000ms -> at t=501_000ms, still on screen at 520_000ms!
        // - 20x '★' = 4,000px -> extra 16,667ms -> total lifetime 24,667ms -> at t=499_000ms, still on screen at 520_000ms!
        // - 20x '😀' = 3,200px -> extra 13,333ms -> total lifetime 21,333ms -> at t=502_000ms, still on screen at 520_000ms!
        val seekPosMs = 520_000L
        val dataset = buildList {
            for (i in 0 until 2_000) {
                add(rolling("expired-$i", i * 250L, "普通弹幕$i"))
            }
            add(rolling("wide-arabic", 496_000L, "\uFDFD".repeat(20)))
            add(rolling("wide-custom-star", 499_000L, "★".repeat(20)))
            add(rolling("wide-cjk-extb", 501_000L, wideCjk.repeat(20)))
            add(rolling("wide-emoji", 502_000L, emoji.repeat(20)))
        }

        var unprunedMeasures = 0
        val unpruned = DanmakuHostState(DanmakuMotionMode.BOTH).apply {
            setWidthMeasurer(codePointAdvanceMeasurer = null) { text -> unprunedMeasures++; customFontMeasurer(text) }
            setHostSize(1920f, 1080f, 1f)
            repopulate(dataset, 0L, enterFromRightEdge = true)
            setPaused(false)
            seek(seekPosMs)
            at(seekPosMs)
        }

        val prunedMeasured = mutableListOf<String>()
        val pruned = DanmakuHostState(DanmakuMotionMode.BOTH).apply {
            setWidthMeasurer(codePointAdvanceMeasurer = customFontMeasurer) { text ->
                prunedMeasured.add(text)
                customFontMeasurer(text)
            }
            setHostSize(1920f, 1080f, 1f)
            repopulate(dataset, 0L, enterFromRightEdge = true)
            setPaused(false)
            seek(seekPosMs)
            at(seekPosMs)
        }

        // Exact visibility parity — NONE of the 4 wide-glyph comments may be dropped!
        assertEquals(unpruned.snapshot(), pruned.snapshot())
        val visibleIds = pruned.visibleDanmaku.map { it.danmaku.id }.toSet()
        assertTrue("wide-arabic" in visibleIds, "Wide Arabic glyph comment must not be dropped")
        assertTrue("wide-custom-star" in visibleIds, "Custom wide display glyph comment must not be dropped")
        assertTrue("wide-cjk-extb" in visibleIds, "Wide CJK Ext B surrogate-pair comment must not be dropped")
        assertTrue("wide-emoji" in visibleIds, "Wide emoji surrogate-pair comment must not be dropped")
        assertEquals(240f, pruned.currentMaxCodePointAdvancePx)

        // Two-level tightening: even though maxCodePointAdvancePx = 240f, expired narrow comments
        // inside the lookback window are pruned by their exact per-entry code-point width sum without
        // invoking widthMeasurer!
        assertTrue(
            prunedMeasured.size < unprunedMeasures / 20,
            "Expected >95% pruning speedup even with 240px custom glyphs, got ${prunedMeasured.size} vs $unprunedMeasures",
        )
    }

    @Test
    fun convertToSimplified_calibratesUsingSimplifiedCodePoints_andNeverDropsWiderSimplifiedGlyph() {
        // Traditional '國' -> Simplified '国'. Suppose in a custom font '國' is 20px while '国' is 160px.
        // When convertToSimplified = true, calibration MUST measure '国' (160px), not '國' (20px)!
        val fontMeasurer: (String) -> Float = { text ->
            var w = 0f
            forEachCodePoint(text) { cp ->
                w += when (cp) {
                    '国'.code -> 160f
                    '國'.code -> 20f
                    else -> 12f
                }
            }
            w
        }
        // 20x '國' -> 20x '国' = 3,200px -> lifetime = (1920 + 3200) / 240 = 21.33s -> still on screen at 18s!
        val dataset = listOf(
            rolling("early-expired", 0L, "abc"),
            rolling("trad-to-wide-simp", 1_000L, "國".repeat(20)),
        )
        val state = DanmakuHostState(DanmakuMotionMode.BOTH).apply {
            updateConfig(config.copy(convertToSimplified = true))
            setWidthMeasurer(codePointAdvanceMeasurer = fontMeasurer, measurer = fontMeasurer)
            setHostSize(1920f, 1080f, 1f)
            repopulate(dataset, 0L, enterFromRightEdge = true)
            setPaused(false)
            seek(18_000L)
            at(18_000L)
        }

        assertEquals(160f, state.currentMaxCodePointAdvancePx)
        assertEquals(listOf("trad-to-wide-simp"), state.visibleDanmaku.map { it.danmaku.id })
    }

    @Test
    fun selfCalibration_raisesBoundImmediatelyWhenRealMeasurementExceedsCodePointBound() {
        // Expanding ligature simulation: single code points are 10px, but full string "WIDE" is 200px (50px/cp).
        val state = DanmakuHostState(DanmakuMotionMode.BOTH).apply {
            setWidthMeasurer(
                codePointAdvanceMeasurer = { 10f },
                measurer = { text -> if (text == "WIDE") 200f else text.length * 10f },
            )
            setHostSize(1920f, 1080f, 1f)
        }
        assertNull(state.currentMaxCodePointAdvancePx, "Calibration is lazy until backfill runs")

        state.repopulate(listOf(rolling("w", 0L, "WIDE")), 0L)
        state.seek(500L) // Triggers lazy calibration (10f)
        state.setPaused(false)
        state.at(1_000L) // Emitting "WIDE" measures 200f / 4 = 50f > 10f -> raises bound immediately
        assertEquals(50f, state.currentMaxCodePointAdvancePx, "Bound should self-calibrate up to observed per-code-point width")

        // Installing a new measurer without a codePointAdvanceMeasurer resets bound to null (exact mode).
        state.setWidthMeasurer { it.length * 10f }
        assertNull(state.currentMaxCodePointAdvancePx)
    }
}
