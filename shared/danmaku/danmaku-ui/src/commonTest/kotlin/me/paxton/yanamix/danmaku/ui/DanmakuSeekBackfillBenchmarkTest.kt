package me.paxton.yanamix.danmaku.ui

import me.paxton.yanamix.danmaku.api.Danmaku
import me.paxton.yanamix.danmaku.api.DanmakuLocation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.TimeSource

/**
 * Deterministic seek backfill benchmark on a 10,000-comment, 24-minute timeline seeking to 80%.
 * Verifies:
 * 1. Cold first seek uses exact full-string measurement while keeping `baseWidthCache` bounded to
 *    in-flight/emitted comments (zero expired-comment cache pollution).
 * 2. Subsequent seeks within the same `(dataGeneration, font, convertToSimplified)` generation use
 *    mathematically proven prefix-max bounds to reduce `widthMeasurer` calls by >95% with exact
 *    visibility parity.
 */
class DanmakuSeekBackfillBenchmarkTest {

    private fun buildDataset(): List<Danmaku> {
        val totalComments = 10_000
        val timelineDurationMs = 24L * 60L * 1000L // 24 minutes = 1,440,000 ms
        return List(totalComments) { i ->
            val playTimeMs = (i.toLong() * timelineDurationMs) / totalComments
            val location = when {
                i % 10 == 0 -> DanmakuLocation.TOP
                i % 10 == 5 -> DanmakuLocation.BOTTOM
                else -> DanmakuLocation.ROLLING
            }
            val length = 6 + (i % 18)
            val text = "d${i}_" + "文".repeat(length)
            Danmaku(
                id = "bm-$i",
                providerId = "bench",
                playTimeMs = playTimeMs,
                color = 0xFFFFFF,
                text = text,
                location = location,
            )
        }
    }

    private fun syntheticMeasure(text: String): Float =
        text.sumOf { if (it.code > 127) 24 else 12 }.toFloat()

    private data class SeekMetrics(
        val elapsedUs: Long,
        val measureCalls: Int,
        val cacheSize: Int,
        val provenPrefix: Int,
        val visibleSnapshot: List<Triple<String, Int, Long>>,
    )

    private fun measureSeek(
        state: DanmakuHostState,
        seekPosMs: Long,
        counter: () -> Int,
        resetCounter: () -> Unit,
    ): SeekMetrics {
        resetCounter()
        val mark = TimeSource.Monotonic.markNow()
        state.seek(seekPosMs)
        state.tick(1_000_000_000L + seekPosMs * 1_000_000L)
        val elapsed = mark.elapsedNow()
        return SeekMetrics(
            elapsedUs = elapsed.inWholeMicroseconds,
            measureCalls = counter(),
            cacheSize = state.baseWidthCacheSize,
            provenPrefix = state.provenRollingPrefixLength,
            visibleSnapshot = state.visibleDanmaku.map { Triple(it.danmaku.id, it.track, it.entryTimeMs) },
        )
    }

    @Test
    fun benchmarkSeekAt80PercentOf10000Comments_boundsCacheOnFirstSeekAndPrunesSubsequentSeeksOver95Percent() {
        val dataset = buildDataset()
        val firstSeekPosMs = (24L * 60L * 1000L * 80L) / 100L // 1,152,000 ms
        val secondSeekPosMs = firstSeekPosMs - 60_000L // 1,092,000 ms

        var refMeasures = 0
        val refState = DanmakuHostState(DanmakuMotionMode.BOTH).apply {
            setWidthMeasurer { text -> refMeasures++; syntheticMeasure(text) }
            setHostSize(1920f, 1080f, 1f)
            repopulate(dataset, 0L, enterFromRightEdge = true)
            setPaused(false)
        }
        val coldSecondRef = measureSeek(refState, secondSeekPosMs, { refMeasures }, { refMeasures = 0 })

        var measures = 0
        val state = DanmakuHostState(DanmakuMotionMode.BOTH).apply {
            setWidthMeasurer { text -> measures++; syntheticMeasure(text) }
            setHostSize(1920f, 1080f, 1f)
            repopulate(dataset, 0L, enterFromRightEdge = true)
            setPaused(false)
        }
        val firstSeek = measureSeek(state, firstSeekPosMs, { measures }, { measures = 0 })
        val secondSeek = measureSeek(state, secondSeekPosMs, { measures }, { measures = 0 })

        val reductionPct = if (coldSecondRef.measureCalls > 0) {
            (1.0 - secondSeek.measureCalls.toDouble() / coldSecondRef.measureCalls.toDouble()) * 100.0
        } else {
            0.0
        }

        println(
            "BENCHMARK_PROVEN_BOUND: " +
                "firstSeek(elapsedUs=${firstSeek.elapsedUs}, measureCalls=${firstSeek.measureCalls}, cacheSize=${firstSeek.cacheSize}, provenPrefix=${firstSeek.provenPrefix}, visible=${firstSeek.visibleSnapshot.size}) " +
                "secondSeekColdRef(elapsedUs=${coldSecondRef.elapsedUs}, measureCalls=${coldSecondRef.measureCalls}, cacheSize=${coldSecondRef.cacheSize}, visible=${coldSecondRef.visibleSnapshot.size}) " +
                "secondSeekProven(elapsedUs=${secondSeek.elapsedUs}, measureCalls=${secondSeek.measureCalls}, cacheSize=${secondSeek.cacheSize}, visible=${secondSeek.visibleSnapshot.size}) " +
                "secondSeekCallReductionPct=$reductionPct",
        )

        assertTrue(firstSeek.visibleSnapshot.isNotEmpty())
        assertTrue(
            firstSeek.cacheSize <= firstSeek.visibleSnapshot.size,
            "First seek baseWidthCache (${firstSeek.cacheSize}) must stay bounded to in-flight comments (${firstSeek.visibleSnapshot.size})",
        )
        assertEquals(
            coldSecondRef.visibleSnapshot,
            secondSeek.visibleSnapshot,
            "Subsequent seek must match cold exact scan",
        )
        assertTrue(
            reductionPct > 95.0,
            "Expected >95% reduction in measurement calls on subsequent seek, got $reductionPct% (${secondSeek.measureCalls} vs ${coldSecondRef.measureCalls})",
        )
    }

    private fun buildHighRepetitionExpiredDataset(
        firstSeekPosMs: Long,
        expiredDistinctCount: Int = 16,
    ): List<Danmaku> {
        val totalComments = 10_000
        val timelineDurationMs = 24L * 60L * 1000L // 24 minutes = 1,440,000 ms
        val expiredPool = List(expiredDistinctCount) { idx ->
            "热梗${idx}_" + "哈".repeat(4 + idx)
        }
        // Keep recent/in-flight window completely disjoint from the alternating expired text pool.
        val recentCutoffMs = firstSeekPosMs - 15_000L
        return List(totalComments) { i ->
            val playTimeMs = (i.toLong() * timelineDurationMs) / totalComments
            val location = when {
                i % 10 == 0 -> DanmakuLocation.TOP
                i % 10 == 5 -> DanmakuLocation.BOTTOM
                else -> DanmakuLocation.ROLLING
            }
            val text = if (playTimeMs < recentCutoffMs) {
                expiredPool[i % expiredPool.size]
            } else {
                "在途${i}_" + "新".repeat(6 + (i % 10))
            }
            Danmaku(
                id = "rep-$i",
                providerId = "bench",
                playTimeMs = playTimeMs,
                color = 0xFFFFFF,
                text = text,
                location = location,
            )
        }
    }

    @Test
    fun benchmarkHighRepetitionAlternatingExpiredRolling_reusesDisplayTextWithoutPollutingCache() {
        val firstSeekPosMs = (24L * 60L * 1000L * 80L) / 100L // 1,152,000 ms
        val secondSeekPosMs = firstSeekPosMs - 60_000L // 1,092,000 ms
        val dataset = buildHighRepetitionExpiredDataset(firstSeekPosMs, expiredDistinctCount = 16)

        val coldSecondTexts = mutableListOf<String>()
        val refState = DanmakuHostState(DanmakuMotionMode.BOTH).apply {
            setWidthMeasurer { text -> coldSecondTexts.add(text); syntheticMeasure(text) }
            setHostSize(1920f, 1080f, 1f)
            repopulate(dataset, 0L, enterFromRightEdge = true)
            setPaused(false)
        }
        val coldSecondRef = measureSeek(refState, secondSeekPosMs, { coldSecondTexts.size }, { coldSecondTexts.clear() })

        val measuredTexts = mutableListOf<String>()
        val state = DanmakuHostState(DanmakuMotionMode.BOTH).apply {
            setWidthMeasurer { text -> measuredTexts.add(text); syntheticMeasure(text) }
            setHostSize(1920f, 1080f, 1f)
            repopulate(dataset, 0L, enterFromRightEdge = true)
            setPaused(false)
        }
        val firstSeek = measureSeek(state, firstSeekPosMs, { measuredTexts.size }, { measuredTexts.clear() })
        val firstSeekDistinctTexts = measuredTexts.toSet().size

        val secondSeek = measureSeek(state, secondSeekPosMs, { measuredTexts.size }, { measuredTexts.clear() })
        val secondSeekDistinctTexts = measuredTexts.toSet().size

        println(
            "BENCHMARK_HIGH_REP_EXPIRED: " +
                "firstSeek(elapsedUs=${firstSeek.elapsedUs}, measureCalls=${firstSeek.measureCalls}, distinctTexts=$firstSeekDistinctTexts, cacheSize=${firstSeek.cacheSize}, provenPrefix=${firstSeek.provenPrefix}, visible=${firstSeek.visibleSnapshot.size}) " +
                "secondSeekColdRef(elapsedUs=${coldSecondRef.elapsedUs}, measureCalls=${coldSecondRef.measureCalls}, cacheSize=${coldSecondRef.cacheSize}, visible=${coldSecondRef.visibleSnapshot.size}) " +
                "secondSeekProven(elapsedUs=${secondSeek.elapsedUs}, measureCalls=${secondSeek.measureCalls}, distinctTexts=$secondSeekDistinctTexts, cacheSize=${secondSeek.cacheSize}, visible=${secondSeek.visibleSnapshot.size})",
        )

        assertTrue(firstSeek.visibleSnapshot.isNotEmpty())
        assertEquals(
            firstSeekDistinctTexts,
            firstSeek.measureCalls,
            "Cold seek should measure each distinct display text at most once (got ${firstSeek.measureCalls} calls for $firstSeekDistinctTexts distinct texts)",
        )
        assertTrue(
            firstSeek.cacheSize <= firstSeek.visibleSnapshot.size,
            "First seek baseWidthCache (${firstSeek.cacheSize}) must stay bounded to in-flight comments (${firstSeek.visibleSnapshot.size})",
        )
        assertEquals(
            coldSecondRef.visibleSnapshot,
            secondSeek.visibleSnapshot,
            "Subsequent seek must match cold exact scan",
        )
        assertTrue(
            secondSeek.measureCalls <= secondSeek.visibleSnapshot.size,
            "Subsequent seek within proven prefix should not re-measure expired history (${secondSeek.measureCalls} calls)",
        )
    }
}
