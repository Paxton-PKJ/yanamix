package me.paxton.yanamix.danmaku.ui

import me.paxton.yanamix.danmaku.api.Danmaku
import me.paxton.yanamix.danmaku.api.DanmakuLocation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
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

    /**
     * Independent exact full-measurement oracle for rolling/fixed visibility at [seekPosMs]:
     * computes `x + measurer(displayText) * fontScale >= 0f` for every historical rolling entry
     * without any prefix pruning or caching, and returns the set of in-flight entry IDs.
     */
    private fun exactInFlightIds(
        state: DanmakuHostState,
        dataset: List<Danmaku>,
        seekPosMs: Long,
        measurer: (String) -> Float,
    ): Set<String> {
        val fresh = DanmakuHostState(DanmakuMotionMode.BOTH).apply {
            updateConfig(state.config)
            setWidthMeasurer(measurer)
            setHostSize(1920f, 1080f, 1f)
            repopulate(dataset, seekPosMs, enterFromRightEdge = false)
            setPaused(false)
            at(seekPosMs)
        }
        return fresh.visibleDanmaku.map { it.danmaku.id }.toSet()
    }

    private fun codePointCount(text: String): Int {
        var count = 0
        var i = 0
        while (i < text.length) {
            if (text[i].isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate()) {
                i += 2
            } else {
                i += 1
            }
            count++
        }
        return count
    }

    @Test
    fun firstSeek_expandingShapedString_notDroppedByPrefixEarlyBreak() {
        // Every single code point measures 10f, but the full shaped string "WIDE" (4 code points,
        // isolated sum = 40f, max * count = 40f) measures 3000f.
        // At seekPos = 25_000ms (hostWidth = 1920, pxPerSec = 240, baseTraverse = 8000ms):
        // "WIDE" at playTimeMs = 10_000ms has entryTime in [9_000, 11_000), elapsed in (14_000, 16_000]ms,
        // x in [-1920, -1440) -> x + 40 < 0 (estimated expired) while x + 3000 >= 0 (still on screen!).
        // Expired short comments at 15_000..19_000ms would trigger an unprovable prefix early break before "WIDE".
        val expandingMeasurer: (String) -> Float = { text ->
            if (text == "WIDE") 3000f else codePointCount(text) * 10f
        }
        val dataset = listOf(
            rolling("wide-shaped", 10_000L, "WIDE"),
            rolling("exp-1", 15_000L, "abcd"),
            rolling("exp-2", 17_000L, "efgh"),
            rolling("exp-3", 19_000L, "ijkl"),
        )
        val seekPosMs = 25_000L

        val state = DanmakuHostState(DanmakuMotionMode.BOTH).apply {
            setWidthMeasurer(expandingMeasurer)
            setHostSize(1920f, 1080f, 1f)
            repopulate(dataset, 0L, enterFromRightEdge = true)
            setPaused(false)
            seek(seekPosMs)
            at(seekPosMs)
        }

        val expectedIds = exactInFlightIds(state, dataset, seekPosMs, expandingMeasurer)
        assertEquals(expectedIds, state.visibleDanmaku.map { it.danmaku.id }.toSet())
        assertTrue("wide-shaped" in state.visibleDanmaku.map { it.danmaku.id })
    }

    @Test
    fun firstSeek_expandingShapedString_notDroppedByPerEntrySkip() {
        // Case A (global bound skip): a 500-cp comment at t=0 prevents prefix early break,
        // so firstBackfillIndex & emitNewDanmaku visit "WIDE" (4 cp * 10f = 40f, actual 3000f).
        // Case B (per-entry code-point sum skip): an extra wide glyph '★' (600f) raises any global bound to 600f
        // while the per-entry sum of "WIDE" is still 40f (x + 40 < 0, x + 3000 >= 0).
        val expandingMeasurerA: (String) -> Float = { text ->
            if (text == "WIDE") 3000f else codePointCount(text) * 10f
        }
        val datasetA = listOf(
            rolling("long-prefix", 0L, "a".repeat(500)),
            rolling("wide-shaped", 10_000L, "WIDE"),
        )
        val expandingMeasurerB: (String) -> Float = { text ->
            if (text == "WIDE") {
                3000f
            } else {
                text.sumOf { if (it == '★') 600 else 10 }.toFloat()
            }
        }
        val datasetB = listOf(
            rolling("long-prefix", 0L, "a".repeat(500)),
            rolling("wide-shaped", 10_000L, "WIDE"),
            rolling("star-glyph", 24_000L, "★"),
        )
        val seekPosMs = 25_000L

        for ((label, dataset, measurer) in listOf(
            Triple("global-bound-skip", datasetA, expandingMeasurerA),
            Triple("per-entry-sum-skip", datasetB, expandingMeasurerB),
        )) {
            val state = DanmakuHostState(DanmakuMotionMode.BOTH).apply {
                setWidthMeasurer(measurer)
                setHostSize(1920f, 1080f, 1f)
                repopulate(dataset, 0L, enterFromRightEdge = true)
                setPaused(false)
                seek(seekPosMs)
                at(seekPosMs)
            }
            val expectedIds = exactInFlightIds(state, dataset, seekPosMs, measurer)
            assertEquals(expectedIds, state.visibleDanmaku.map { it.danmaku.id }.toSet(), "First seek mismatch ($label)")
            assertTrue(state.visibleDanmaku.any { it.danmaku.id == "wide-shaped" }, "wide-shaped dropped ($label)")
        }
    }

    @Test
    fun firstBackfillAfterFontSwitch_expandingShapedString_notDroppedByPrefixBreakOrPerEntrySkip() {
        val fontAMeasurer: (String) -> Float = { text -> codePointCount(text) * 12f }
        val fontBMeasurerPrefix: (String) -> Float = { text ->
            if (text == "WIDE") 3000f else codePointCount(text) * 10f
        }
        val fontBMeasurerSum: (String) -> Float = { text ->
            if (text == "WIDE") {
                3000f
            } else {
                text.sumOf { if (it == '★') 600 else 10 }.toFloat()
            }
        }
        val cases = listOf(
            Triple(
                "prefix-early-break",
                listOf(
                    rolling("wide-shaped", 10_000L, "WIDE"),
                    rolling("exp-1", 15_000L, "abcd"),
                    rolling("exp-2", 17_000L, "efgh"),
                ),
                fontBMeasurerPrefix,
            ),
            Triple(
                "per-entry-global-skip",
                listOf(
                    rolling("long-prefix", 0L, "a".repeat(500)),
                    rolling("wide-shaped", 10_000L, "WIDE"),
                ),
                fontBMeasurerPrefix,
            ),
            Triple(
                "per-entry-sum-skip",
                listOf(
                    rolling("long-prefix", 0L, "a".repeat(500)),
                    rolling("wide-shaped", 10_000L, "WIDE"),
                    rolling("star-glyph", 24_000L, "★"),
                ),
                fontBMeasurerSum,
            ),
        )
        val seekPosMs = 25_000L

        for ((label, dataset, fontBMeasurer) in cases) {
            val state = DanmakuHostState(DanmakuMotionMode.BOTH).apply {
                setWidthMeasurer(fontAMeasurer)
                setHostSize(1920f, 1080f, 1f)
                repopulate(dataset, 0L, enterFromRightEdge = true)
                setPaused(false)
                // Warm under Font A first (populates proven prefix for Font A)
                seek(20_000L)
                at(20_000L)
                assertTrue(provenRollingPrefixLength > 0, "Setup check: Font A seek should populate proven prefix ($label)")
                // Switch to Font B -> must invalidate proven prefix so first backfill is 100% exact
                updateConfig(config.copy(fontId = "font-b"))
                assertEquals(0, provenRollingPrefixLength, "Font change must invalidate proven prefix ($label)")
                setWidthMeasurer(fontBMeasurer)
                // First backfill after font switch
                seek(seekPosMs)
                at(seekPosMs)
            }
            val expectedIds = exactInFlightIds(state, dataset, seekPosMs, fontBMeasurer)
            assertEquals(expectedIds, state.visibleDanmaku.map { it.danmaku.id }.toSet(), "Post-font-switch mismatch ($label)")
            assertTrue(state.visibleDanmaku.any { it.danmaku.id == "wide-shaped" }, "wide-shaped dropped after font switch ($label)")
        }
    }

    @Test
    fun subsequentSeekPast10000HistoricalComments_prunesViaProvenPrefixBound_andMatchesExactScan() {
        val total = 10_000
        val timelineMs = 24L * 60L * 1000L
        val firstSeekPosMs = (timelineMs * 80L) / 100L // 1,152,000 ms
        val secondSeekPosMs = firstSeekPosMs - 60_000L // 1,092,000 ms (within proven prefix)
        val dataset = List(total) { i ->
            val playTime = (i.toLong() * timelineMs) / total
            when {
                i % 10 == 0 -> fixed("f-$i", playTime, DanmakuLocation.TOP)
                i % 10 == 5 -> fixed("b-$i", playTime, DanmakuLocation.BOTTOM)
                else -> rolling("r-$i", playTime, "id${i}_" + "弹".repeat(6 + (i % 12)))
            }
        }
        val measurerImpl: (String) -> Float = { text ->
            text.sumOf { if (it.code > 127) 24 else 12 }.toFloat()
        }

        // Exact cold reference at secondSeekPosMs
        var coldMeasures = 0
        val referenceState = DanmakuHostState(DanmakuMotionMode.BOTH).apply {
            setWidthMeasurer { text -> coldMeasures++; measurerImpl(text) }
            setHostSize(1920f, 1080f, 1f)
            repopulate(dataset, 0L, enterFromRightEdge = true)
            setPaused(false)
            seek(secondSeekPosMs)
            at(secondSeekPosMs)
        }

        // State that has already completed a first seek at 80% (proving exact widths for 0..cursor),
        // then performs a second seek within the proven prefix.
        val secondSeekMeasured = mutableListOf<String>()
        var recordMeasures = false
        val state = DanmakuHostState(DanmakuMotionMode.BOTH).apply {
            setWidthMeasurer { text ->
                if (recordMeasures) secondSeekMeasured.add(text)
                measurerImpl(text)
            }
            setHostSize(1920f, 1080f, 1f)
            repopulate(dataset, 0L, enterFromRightEdge = true)
            setPaused(false)
            seek(firstSeekPosMs)
            at(firstSeekPosMs)
        }
        assertTrue(state.provenRollingPrefixLength > 6_000, "First seek should prove exact widths for scanned prefix")

        recordMeasures = true
        state.seek(secondSeekPosMs)
        state.at(secondSeekPosMs)

        // Exact visibility parity (IDs, tracks, entryTimes)
        assertEquals(referenceState.snapshot(), state.snapshot())
        assertTrue(
            secondSeekMeasured.size < coldMeasures / 20,
            "Proven-prefix second seek measures (${secondSeekMeasured.size}) should be <5% of cold scan ($coldMeasures)",
        )
    }

    @Test
    fun expiredCandidatesMeasuredDuringBackfill_doNotGrowBaseWidthCache() {
        val expiredCandidateText = "a".repeat(40)
        val inFlightText = "in-flight-comment"
        val dataset = listOf(
            rolling("expired-candidate", 0L, expiredCandidateText),
            rolling("in-flight", 8_000L, inFlightText),
        )

        val measured = mutableListOf<String>()
        val state = DanmakuHostState(DanmakuMotionMode.BOTH).apply {
            setWidthMeasurer { text -> measured.add(text); text.length * 6f }
            setHostSize(1920f, 1080f, 1f)
            repopulate(dataset, 0L, enterFromRightEdge = true)
            setPaused(false)
        }

        assertEquals(0, state.baseWidthCacheSize)

        state.seek(11_000L)
        assertTrue(
            expiredCandidateText in measured,
            "Setup check: expired candidate must be measured on first seek",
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

        // Seeking again within the same data generation reuses both the cached in-flight width
        // and the proven exact width of the expired candidate without calling widthMeasurer again.
        val measuresBeforeSecondSeek = measured.size
        state.seek(11_500L)
        state.at(11_500L)
        assertEquals(
            measuresBeforeSecondSeek,
            measured.size,
            "Second seek in same generation should reuse exact widths without re-measuring expired or in-flight comments",
        )
        assertEquals(1, state.baseWidthCacheSize)
    }

    @Test
    fun longRollingCommentEarlyInTimeline_isStillBackfilled_whenPrecededAndFollowedByExpiredNarrowComments() {
        // 300-char rolling comment at t=10_000ms, width = 300 * 24 = 7200px -> lifetime = (1920+7200)/240 = 38s (in-flight at 35s!)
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
        val measurerImpl: (String) -> Float = { codePointCount(it) * 24f }
        val seekPosMs = 35_000L

        val config = DanmakuHostState(DanmakuMotionMode.BOTH).config.copy(
            convertToSimplified = true,
            globalOffsetMs = 1_000L,
        )

        val state = DanmakuHostState(DanmakuMotionMode.BOTH).apply {
            updateConfig(config)
            setWidthMeasurer(measurerImpl)
            setHostSize(1920f, 1080f, 1f)
            repopulate(entries, 0L, enterFromRightEdge = true)
            setPaused(false)
            seek(seekPosMs)
            at(seekPosMs)
        }

        val expectedIds = exactInFlightIds(state, entries, seekPosMs, measurerImpl)
        assertEquals(expectedIds, state.visibleDanmaku.map { it.danmaku.id }.toSet())
        assertTrue(
            state.visibleDanmaku.any { it.danmaku.id == "long-early" },
            "Long rolling comment early in the timeline must still be backfilled",
        )
        // Expired narrow comments should not pollute baseWidthCache
        assertEquals(1, state.baseWidthCacheSize)
    }

    @Test
    fun deferredBackfillBeforeFirstLayout_preservesLongRollingCommentAndDoesNotPolluteCache() {
        val longText = "宽".repeat(300)
        val entries = listOf(
            rolling("early-expired", 0L, "短"),
            rolling("long-early", 10_000L, longText),
            rolling("mid-expired", 20_000L, "窄"),
        )
        val measurerImpl: (String) -> Float = { codePointCount(it) * 24f }
        val measured = mutableSetOf<String>()
        val state = DanmakuHostState(DanmakuMotionMode.BOTH).apply {
            setWidthMeasurer { text -> measured.add(text); measurerImpl(text) }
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
        assertEquals(1, state.baseWidthCacheSize, "Only in-flight long comment should be cached")
    }

    @Test
    fun customWideGlyphsAndConvertToSimplified_areNeverDroppedOnFirstSeekOrAfterToggle() {
        val wideCjk = "\uD883\uDEDE" // 𰻞 (U+30EDE)
        val emoji = "\uD83D\uDE00" // 😀 (U+1F600)
        val customFontMeasurer: (String) -> Float = { text ->
            var w = 0f
            var i = 0
            while (i < text.length) {
                val ch = text[i]
                val cp = if (ch.isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate()) {
                    val high = ch.code
                    val low = text[i + 1].code
                    i += 2
                    0x10000 + ((high - 0xD800) shl 10) + (low - 0xDC00)
                } else {
                    i += 1
                    ch.code
                }
                w += when (cp) {
                    0xFDFD -> 240f // ﷽
                    0x30EDE -> 180f // 𰻞
                    '★'.code -> 200f
                    0x1F600 -> 160f // 😀
                    '国'.code -> 160f
                    '國'.code -> 20f
                    else -> if (cp > 127) 24f else 12f
                }
            }
            w
        }

        val seekPosMs = 520_000L
        val dataset = listOf(
            rolling("expired", 0L, "普通弹幕"),
            rolling("wide-arabic", 496_000L, "\uFDFD".repeat(20)),
            rolling("wide-custom-star", 499_000L, "★".repeat(20)),
            rolling("wide-cjk-extb", 501_000L, wideCjk.repeat(20)),
            rolling("wide-emoji", 502_000L, emoji.repeat(20)),
            rolling("trad-to-wide-simp", 503_000L, "國".repeat(20)),
        )

        val state = DanmakuHostState(DanmakuMotionMode.BOTH).apply {
            setWidthMeasurer(customFontMeasurer)
            setHostSize(1920f, 1080f, 1f)
            repopulate(dataset, 0L, enterFromRightEdge = true)
            setPaused(false)
            // First seek with convertToSimplified = false ('國' is narrow -> expired at 520s)
            seek(seekPosMs)
            at(seekPosMs)
        }
        val visibleBeforeToggle = state.visibleDanmaku.map { it.danmaku.id }.toSet()
        assertTrue("wide-arabic" in visibleBeforeToggle)
        assertTrue("wide-custom-star" in visibleBeforeToggle)
        assertTrue("wide-cjk-extb" in visibleBeforeToggle)
        assertTrue("wide-emoji" in visibleBeforeToggle)
        assertFalse("trad-to-wide-simp" in visibleBeforeToggle)

        // Toggle convertToSimplified = true ('國' -> '国' is 160px -> now in-flight at 520s!)
        state.updateConfig(state.config.copy(convertToSimplified = true))
        assertEquals(0, state.provenRollingPrefixLength, "convertToSimplified toggle must invalidate proven prefix")
        state.seek(seekPosMs)
        state.at(seekPosMs)
        val visibleAfterToggle = state.visibleDanmaku.map { it.danmaku.id }.toSet()
        assertEquals(exactInFlightIds(state, dataset, seekPosMs, customFontMeasurer), visibleAfterToggle)
        assertTrue("trad-to-wide-simp" in visibleAfterToggle, "Wider simplified glyph must not be dropped after toggle")
    }

    @Test
    fun coldSeek_highRepetitionAlternatingExpiredRolling_reusesDisplayTextWithinPassWithoutPollutingBaseWidthCache() {
        // 16 alternating expired display texts (> Compose TextMeasurer's default 8-entry cache),
        // including traditional/simplified pairs that collapse to the same displayText when convertToSimplified = true.
        val expiredPool = List(16) { idx ->
            if (idx % 2 == 0) "彈幕熱梗${idx / 2}" else "弹幕热梗${idx / 2}"
        }
        val entries = buildList {
            for (i in 0 until 400) {
                add(rolling("exp-$i", i * 100L, expiredPool[i % expiredPool.size]))
            }
            // Recent in-flight comments use completely disjoint texts from expiredPool.
            add(rolling("in-flight-1", 57_000L, "近期在途甲"))
            add(rolling("in-flight-2", 58_500L, "近期在途乙"))
        }
        val seekPosMs = 60_000L
        val measurerImpl: (String) -> Float = { codePointCount(it) * 24f }

        val measuredCalls = mutableListOf<String>()
        val state = DanmakuHostState(DanmakuMotionMode.BOTH).apply {
            updateConfig(config.copy(convertToSimplified = true))
            setWidthMeasurer { text -> measuredCalls.add(text); measurerImpl(text) }
            setHostSize(1920f, 1080f, 1f)
            repopulate(entries, 0L, enterFromRightEdge = true)
            setPaused(false)
            seek(seekPosMs)
            at(seekPosMs)
        }

        // Exact visibility parity
        assertEquals(exactInFlightIds(state, entries, seekPosMs, measurerImpl), state.visibleDanmaku.map { it.danmaku.id }.toSet())
        assertEquals(setOf("in-flight-1", "in-flight-2"), state.visibleDanmaku.map { it.danmaku.id }.toSet())

        // 16 raw expired entries collapse to 8 distinct simplified displayTexts + 2 in-flight displayTexts = 10 total calls
        // (instead of 400 + 2 = 402 calls without pass-scoped displayText reuse).
        assertEquals(
            measuredCalls.toSet().size,
            measuredCalls.size,
            "Each distinct displayText should be measured at most once during cold seek: $measuredCalls",
        )
        assertEquals(10, measuredCalls.size)

        // Persistent baseWidthCache must retain ONLY the 2 in-flight comments (zero expired history).
        assertEquals(2, state.baseWidthCacheSize)

        // Same-generation repeated seek within the proven prefix makes zero widthMeasurer calls.
        measuredCalls.clear()
        state.seek(59_000L)
        state.at(59_000L)
        assertEquals(0, measuredCalls.size, "Repeated seek within proven prefix should reuse proven widths")
        assertEquals(exactInFlightIds(state, entries, 59_000L, measurerImpl), state.visibleDanmaku.map { it.danmaku.id }.toSet())
        assertEquals(2, state.baseWidthCacheSize)
    }
}
