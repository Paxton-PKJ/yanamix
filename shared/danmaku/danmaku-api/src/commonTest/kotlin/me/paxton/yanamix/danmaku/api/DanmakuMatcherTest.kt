package me.paxton.yanamix.danmaku.api

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class DanmakuMatcherTest {

    @Test
    fun exactTitleMatch_returns1() {
        val similarity = DanmakuMatcher.titleSimilarity("進撃の巨人", "進撃の巨人")
        assertEquals(1.0, similarity)
    }

    @Test
    fun caseInsensitiveMatch_returns1() {
        val similarity = DanmakuMatcher.titleSimilarity("Attack on Titan", "attack on titan")
        assertEquals(1.0, similarity)
    }

    @Test
    fun similarTitle_returnsHighScore() {
        val similarity = DanmakuMatcher.titleSimilarity("進撃の巨人", "進撃の巨人 Season 2")
        assertTrue(similarity > 0.3, "Expected >0.3, got $similarity")
    }

    @Test
    fun completelyDifferent_returnsLowScore() {
        val similarity = DanmakuMatcher.titleSimilarity("進撃の巨人", "ワンピース")
        assertTrue(similarity < 0.5)
    }

    @Test
    fun blankInput_returns0() {
        assertEquals(0.0, DanmakuMatcher.titleSimilarity("", "test"))
        assertEquals(0.0, DanmakuMatcher.titleSimilarity("test", ""))
        assertEquals(0.0, DanmakuMatcher.titleSimilarity("", ""))
    }

    @Test
    fun levenshteinDistance_basic() {
        assertEquals(0, DanmakuMatcher.levenshteinDistance("abc", "abc"))
        assertEquals(1, DanmakuMatcher.levenshteinDistance("abc", "ab"))
        assertEquals(3, DanmakuMatcher.levenshteinDistance("abc", "def"))
        assertEquals(1, DanmakuMatcher.levenshteinDistance("kitten", "sitten"))
    }

    @Test
    fun levenshteinDistance_emptyStrings() {
        assertEquals(0, DanmakuMatcher.levenshteinDistance("", ""))
        assertEquals(3, DanmakuMatcher.levenshteinDistance("", "abc"))
        assertEquals(3, DanmakuMatcher.levenshteinDistance("abc", ""))
    }

    @Test
    fun scoreWithEpisode_allFactors() {
        val query = DanmakuSearchQuery(
            title = "進撃の巨人",
            episode = 5,
            duration = 24.minutes,
        )
        val score = DanmakuMatcher.scoreWithEpisode(
            query = query,
            candidateTitle = "進撃の巨人",
            candidateEpisode = 5,
            candidateDuration = 24.minutes,
        )
        assertEquals(1.0, score)
    }

    @Test
    fun scoreWithEpisode_episodeMismatch() {
        val query = DanmakuSearchQuery(
            title = "進撃の巨人",
            episode = 5,
            duration = 24.minutes,
        )
        val score = DanmakuMatcher.scoreWithEpisode(
            query = query,
            candidateTitle = "進撃の巨人",
            candidateEpisode = 3,
            candidateDuration = 24.minutes,
        )
        // title=0.5*1.0=0.5, episode=0, duration=0.2*1.0=0.2 => 0.7
        assertEquals(0.7, score)
    }

    @Test
    fun scoreWithEpisode_durationFarOff() {
        val query = DanmakuSearchQuery(
            title = "進撃の巨人",
            episode = 5,
            duration = 24.minutes,
        )
        val score = DanmakuMatcher.scoreWithEpisode(
            query = query,
            candidateTitle = "進撃の巨人",
            candidateEpisode = 5,
            candidateDuration = 24.minutes + 600.seconds,
        )
        // title=0.5, episode=0.3, duration=0.2*(1-600/300)=0.0 => 0.8
        assertEquals(0.8, score)
    }

    @Test
    fun score_usesOnlyTitleSimilarity() {
        val query = DanmakuSearchQuery(title = "Test Title")
        val match = DanmakuMatch(episodeId = "ep-1", title = "Test Title", score = 0.0, providerId = "test")
        val result = DanmakuMatcher.score(query, match)
        assertEquals(1.0, result)
    }
}
