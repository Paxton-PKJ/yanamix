package me.paxton.yanamix.danmaku.source.dandanplaycompatible

import me.paxton.yanamix.danmaku.api.Danmaku
import me.paxton.yanamix.danmaku.api.DanmakuLocation
import me.paxton.yanamix.danmaku.api.DanmakuRichText
import me.paxton.yanamix.danmaku.api.DanmakuSpan
import kotlin.math.max
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DandanplayCompatibleMapperBenchmarkTest {

    private val baselineTagRegex = Regex("""\[(\w+)]""")

    private fun baselineParseRichText(raw: String): DanmakuRichText {
        if (raw.isBlank()) return emptyList()
        val spans = mutableListOf<DanmakuSpan>()
        var lastEnd = 0
        for (match in baselineTagRegex.findAll(raw)) {
            if (match.range.first > lastEnd) {
                spans += DanmakuSpan.Text(raw.substring(lastEnd, match.range.first))
            }
            spans += DanmakuSpan.Emoji(match.groupValues[1])
            lastEnd = match.range.last + 1
        }
        if (lastEnd < raw.length) {
            spans += DanmakuSpan.Text(raw.substring(lastEnd))
        }
        return spans
    }

    private fun baselineMapPerComment(
        comments: List<DandanplayCompatibleComment>,
        sourceAddress: String,
    ): List<Danmaku> {
        return comments.mapNotNull { comment ->
            val parts = comment.p.split(",")
            if (parts.size < 3) return@mapNotNull null

            val timeSeconds = parts[0].toDoubleOrNull() ?: return@mapNotNull null
            val mode = parts[1].toIntOrNull() ?: return@mapNotNull null
            val color = parts[2].toIntOrNull() ?: 0xFFFFFF

            val location = when (mode) {
                1 -> DanmakuLocation.ROLLING
                4 -> DanmakuLocation.BOTTOM
                5 -> DanmakuLocation.TOP
                else -> DanmakuLocation.ROLLING
            }

            val playTimeMs = max(0L, (timeSeconds * 1000).toLong())

            Danmaku(
                id = "dandanplay-compatible-${sourceIdentity(sourceAddress)}-${comment.cid}",
                providerId = DandanplayCompatibleProvider.PROVIDER_ID,
                playTimeMs = playTimeMs,
                color = color,
                text = comment.m,
                location = location,
                richContent = baselineParseRichText(comment.m),
            )
        }
    }

    @Test
    fun batchMappingWithPlainTextFastPathOutperformsPerCommentBaseline() {
        val address = "https://user:secret@danmu.benchmark.test/api/v2"
        val comments = List(5_000) { index ->
            val text = when {
                index % 10 == 0 -> "前面[smile]中间[laugh]后面 #$index"
                index % 25 == 1 -> "[]text and [a[b]] #$index"
                else -> "这是一条普通弹幕内容 23333 #$index"
            }
            DandanplayCompatibleComment(
                cid = index.toLong() + 1L,
                p = "${(index % 1440) * 0.5},${if (index % 7 == 0) 5 else 1},16777215",
                m = text,
            )
        }

        val baselineOutput = baselineMapPerComment(comments, address)
        val optimizedOutput = DandanplayCompatibleCommentMapper.toDanmakuList(comments, address)
        assertEquals(baselineOutput, optimizedOutput)

        // Warmup JIT
        repeat(3) {
            baselineMapPerComment(comments, address)
            DandanplayCompatibleCommentMapper.toDanmakuList(comments, address)
        }

        val measuredRounds = 5
        var baselineNanos = 0L
        var optimizedNanos = 0L
        var checksum = 0

        repeat(measuredRounds) {
            val baseStart = System.nanoTime()
            val baseMapped = baselineMapPerComment(comments, address)
            baselineNanos += System.nanoTime() - baseStart
            checksum += baseMapped.size

            val optStart = System.nanoTime()
            val optMapped = DandanplayCompatibleCommentMapper.toDanmakuList(comments, address)
            optimizedNanos += System.nanoTime() - optStart
            checksum += optMapped.size
        }

        val baselineMs = baselineNanos / 1_000_000.0 / measuredRounds
        val optimizedMs = optimizedNanos / 1_000_000.0 / measuredRounds
        val speedup = baselineNanos.toDouble() / optimizedNanos.coerceAtLeast(1L).toDouble()
        println(
            "DandanplayCompatibleMapperBenchmark (5000 comments x $measuredRounds rounds): " +
                "baseline=%.2f ms/batch, optimized=%.2f ms/batch, speedup=%.2fx (checksum=$checksum)"
                    .format(baselineMs, optimizedMs, speedup),
        )

        assertTrue(
            optimizedNanos < baselineNanos,
            "Expected batch mapping + plain-text fast path ($optimizedMs ms) to be faster than baseline ($baselineMs ms)",
        )
    }
}
