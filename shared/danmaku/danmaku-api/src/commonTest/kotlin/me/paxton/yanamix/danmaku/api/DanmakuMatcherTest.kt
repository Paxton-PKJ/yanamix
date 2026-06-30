package me.paxton.yanamix.danmaku.api

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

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
    fun normalizationStripsYearTypeAndSource() {
        // "剑来 第二季(2025)【动漫】from tencent" 归一后应与 "剑来" 高度相似（修饰被剥离，季号单列）。
        val similarity = DanmakuMatcher.titleSimilarity("剑来", "剑来 第二季(2025)【动漫】from tencent")
        assertTrue(similarity > 0.9, "Expected >0.9 after normalization, got $similarity")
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
    fun parseSeason_chineseNumerals() {
        assertEquals(2, DanmakuMatcher.parseSeasonFromTitle("剑来 第二季(2025)"))
        assertEquals(1, DanmakuMatcher.parseSeasonFromTitle("剑来 第一季(2024)"))
        assertEquals(12, DanmakuMatcher.parseSeasonFromTitle("某番 第十二季"))
        assertEquals(null, DanmakuMatcher.parseSeasonFromTitle("剑来(2026)【电视剧】"))
    }

    @Test
    fun parseSeason_seasonWord() {
        assertEquals(2, DanmakuMatcher.parseSeasonFromTitle("Attack on Titan Season 2"))
    }

    @Test
    fun scoreMatch_prefersCorrectSeason() {
        // 剑来 第二季 第一集：第二季候选应胜过第一季候选。
        val query = DanmakuSearchQuery(title = "剑来 第二季", season = 2, episode = 1)
        val s2 = DanmakuMatcher.scoreMatch(
            query,
            DanmakuMatch(
                episodeId = "s2e1", title = "剑来 第二季 - 01", score = 0.0, providerId = "p",
                animeTitle = "剑来 第二季(2025)【动漫】from tencent", episodeNumber = 1,
            ),
        )
        val s1 = DanmakuMatcher.scoreMatch(
            query,
            DanmakuMatch(
                episodeId = "s1e1", title = "剑来 第一季 - 01", score = 0.0, providerId = "p",
                animeTitle = "剑来 第一季(2024)【动漫】from tencent", episodeNumber = 1,
            ),
        )
        assertTrue(s2 > s1, "S2 candidate ($s2) should outscore S1 ($s1)")
        assertTrue(s2 >= 0.5, "Correct-season match should clear accept threshold, got $s2")
    }

    @Test
    fun scoreMatch_prefersCorrectEpisode() {
        val query = DanmakuSearchQuery(title = "剑来 第二季", season = 2, episode = 5)
        val ep5 = DanmakuMatcher.scoreMatch(
            query,
            DanmakuMatch(
                episodeId = "e5", title = "剑来 第二季 - 05", score = 0.0, providerId = "p",
                animeTitle = "剑来 第二季(2025)", episodeNumber = 5,
            ),
        )
        val ep1 = DanmakuMatcher.scoreMatch(
            query,
            DanmakuMatch(
                episodeId = "e1", title = "剑来 第二季 - 01", score = 0.0, providerId = "p",
                animeTitle = "剑来 第二季(2025)", episodeNumber = 1,
            ),
        )
        assertTrue(ep5 > ep1, "Correct-episode candidate ($ep5) should outscore wrong episode ($ep1)")
    }

    @Test
    fun scoreMatch_rejectsUnrelatedAnime() {
        val query = DanmakuSearchQuery(title = "剑来 第二季", season = 2, episode = 1)
        val score = DanmakuMatcher.scoreMatch(
            query,
            DanmakuMatch(
                episodeId = "x", title = "一声剑来 - 01", score = 0.0, providerId = "p",
                animeTitle = "一声剑来，徒孙把我脑补成绝世高手 动态漫画(2025)", episodeNumber = 1,
            ),
        )
        // 番名差异大 → 标题相似度低 → 综合分应低（不会误判命中）。
        assertTrue(score < 0.75, "Unrelated anime should score low, got $score")
    }

    @Test
    fun levenshteinDistance_basic() {
        assertEquals(0, DanmakuMatcher.levenshteinDistance("abc", "abc"))
        assertEquals(1, DanmakuMatcher.levenshteinDistance("abc", "ab"))
        assertEquals(3, DanmakuMatcher.levenshteinDistance("abc", "def"))
        assertEquals(1, DanmakuMatcher.levenshteinDistance("kitten", "sitten"))
    }

    @Test
    fun score_usesOnlyTitleSimilarity() {
        val query = DanmakuSearchQuery(title = "Test Title")
        val match = DanmakuMatch(episodeId = "ep-1", title = "Test Title", score = 0.0, providerId = "test", animeTitle = "Test Title")
        val result = DanmakuMatcher.score(query, match)
        assertEquals(1.0, result)
    }
}
