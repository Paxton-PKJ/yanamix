package me.paxton.yanamix.danmaku.api

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.time.Duration

object DanmakuMatcher {

    fun score(query: DanmakuSearchQuery, candidate: DanmakuMatch): Double {
        return titleSimilarity(query.title, candidate.title)
    }

    fun scoreWithEpisode(
        query: DanmakuSearchQuery,
        candidateTitle: String,
        candidateEpisode: Int?,
        candidateDuration: Duration?,
    ): Double {
        var total = titleSimilarity(query.title, candidateTitle) * 0.5

        if (query.episode != null && candidateEpisode != null) {
            total += if (query.episode == candidateEpisode) 0.3 else 0.0
        }

        if (query.duration != null && candidateDuration != null) {
            val diffSeconds = abs(
                query.duration.inWholeSeconds - candidateDuration.inWholeSeconds
            )
            val durationScore = max(0.0, 1.0 - diffSeconds / 300.0) * 0.2
            total += durationScore
        }

        return total
    }

    fun titleSimilarity(a: String, b: String): Double {
        if (a.isBlank() || b.isBlank()) return 0.0
        if (a == b) return 1.0

        val normA = normalize(a)
        val normB = normalize(b)

        if (normA == normB) return 1.0

        val distance = levenshteinDistance(normA, normB)
        val maxLen = max(normA.length, normB.length)
        return max(0.0, 1.0 - distance.toDouble() / maxLen)
    }

    private fun normalize(s: String): String {
        return s.lowercase().trim()
    }

    internal fun levenshteinDistance(a: String, b: String): Int {
        val m = a.length
        val n = b.length

        if (m == 0) return n
        if (n == 0) return m

        val prev = IntArray(n + 1) { it }
        val curr = IntArray(n + 1)

        for (i in 1..m) {
            curr[0] = i
            for (j in 1..n) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                curr[j] = min(
                    min(curr[j - 1] + 1, prev[j] + 1),
                    prev[j - 1] + cost
                )
            }
            prev.indices.forEach { prev[it] = curr[it] }
        }

        return curr[n]
    }
}
