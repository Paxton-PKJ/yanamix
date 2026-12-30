package me.paxton.yanamix.danmaku.ui

import me.paxton.yanamix.danmaku.api.Danmaku
import me.paxton.yanamix.danmaku.api.DanmakuLocation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.TimeSource

/**
 * Deterministic seek backfill benchmark on a 10,000-comment, 24-minute timeline seeking to 80%.
 * Compares unpruned (`codePointAdvanceMeasurer = null`) vs content-calibrated pruned runs and
 * verifies visibility parity, >95% reduction in `widthMeasurer` calls, and bounded `baseWidthCache`.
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

    private fun syntheticMeasure(text: String): Float {
        var width = 0f
        forEachCodePoint(text) { cp ->
            width += if (cp > 127) 24f else 12f
        }
        return width
    }

    private data class RunResult(
        val elapsedUs: Long,
        val measureCalls: Int,
        val calibrationCalls: Int,
        val cacheSize: Int,
        val visibleSnapshot: List<Triple<String, Int, Long>>,
    )

    private fun runSeek(dataset: List<Danmaku>, seekPosMs: Long, enablePruning: Boolean): RunResult {
        var measureCalls = 0
        var calibrationCalls = 0
        val cpMeasurer: ((String) -> Float)? = if (enablePruning) {
            { cp ->
                calibrationCalls++
                syntheticMeasure(cp)
            }
        } else {
            null
        }
        val state = DanmakuHostState(DanmakuMotionMode.BOTH).apply {
            setWidthMeasurer(
                codePointAdvanceMeasurer = cpMeasurer,
                measurer = { text ->
                    measureCalls++
                    syntheticMeasure(text)
                },
            )
            setHostSize(1920f, 1080f, 1f)
            repopulate(dataset, 0L, enterFromRightEdge = true)
            setPaused(false)
        }

        val mark = TimeSource.Monotonic.markNow()
        state.seek(seekPosMs)
        state.tick(1_000_000_000L + seekPosMs * 1_000_000L)
        val elapsed = mark.elapsedNow()

        return RunResult(
            elapsedUs = elapsed.inWholeMicroseconds,
            measureCalls = measureCalls,
            calibrationCalls = calibrationCalls,
            cacheSize = state.baseWidthCacheSize,
            visibleSnapshot = state.visibleDanmaku.map { Triple(it.danmaku.id, it.track, it.entryTimeMs) },
        )
    }

    @Test
    fun benchmarkSeekAt80PercentOf10000Comments_reducesMeasuresOver95PercentAndMatchesExactVisibility() {
        val dataset = buildDataset()
        val seekPosMs = (24L * 60L * 1000L * 80L) / 100L // 1,152,000 ms

        // Warm-up to reduce JIT noise in timing output
        runSeek(dataset, seekPosMs, enablePruning = false)
        runSeek(dataset, seekPosMs, enablePruning = true)

        val unpruned = runSeek(dataset, seekPosMs, enablePruning = false)
        val pruned = runSeek(dataset, seekPosMs, enablePruning = true)

        val totalPrunedCalls = pruned.measureCalls + pruned.calibrationCalls
        val reductionPct = if (unpruned.measureCalls > 0) {
            (1.0 - totalPrunedCalls.toDouble() / unpruned.measureCalls.toDouble()) * 100.0
        } else {
            0.0
        }

        println(
            "BENCHMARK_POST_FIX: " +
                "unpruned(elapsedUs=${unpruned.elapsedUs}, measureCalls=${unpruned.measureCalls}, cacheSize=${unpruned.cacheSize}, visible=${unpruned.visibleSnapshot.size}) " +
                "pruned(elapsedUs=${pruned.elapsedUs}, measureCalls=${pruned.measureCalls}, calibrationCalls=${pruned.calibrationCalls}, cacheSize=${pruned.cacheSize}, visible=${pruned.visibleSnapshot.size}) " +
                "totalCallReductionPct=$reductionPct",
        )

        assertTrue(pruned.visibleSnapshot.isNotEmpty())
        assertEquals(unpruned.visibleSnapshot, pruned.visibleSnapshot, "Pruned seek must produce exact same visible danmaku")
        assertTrue(
            reductionPct > 95.0,
            "Expected >95% reduction in total measurement calls, got $reductionPct% ($totalPrunedCalls vs ${unpruned.measureCalls})",
        )
        assertTrue(
            pruned.cacheSize <= pruned.visibleSnapshot.size,
            "baseWidthCache (${pruned.cacheSize}) must not grow with expired historical comments (visible=${pruned.visibleSnapshot.size})",
        )
    }
}
