package me.paxton.yanamix.datasource.emby

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.time.TimeSource
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.media.EpisodeSummary
import me.paxton.yanamix.domain.media.SeasonSummary

class EmbySeasonEpisodeCountsTest {
    @Test
    fun withEpisodeCountsReturnsSameListWhenNoSeasonNeedsFallbackCount() {
        val allPopulated = listOf(
            SeasonSummary(id = MediaId("s-1"), title = "Season 1", seasonNumber = 1, episodeCount = 12),
            SeasonSummary(id = MediaId("s-null"), title = "Specials", seasonNumber = null, episodeCount = null),
        )
        val episodes = listOf(
            EpisodeSummary(id = MediaId("e-1-1"), title = "S1E1", seasonNumber = 1, episodeNumber = 1),
        )

        assertSame(allPopulated, allPopulated.withEpisodeCounts(episodes))
        val empty = emptyList<SeasonSummary>()
        assertSame(empty, empty.withEpisodeCounts(episodes))
    }

    @Test
    fun withEpisodeCountsFillsOnlyNullCountsWithNonNullSeasonNumber() {
        val seasons = listOf(
            SeasonSummary(id = MediaId("s-1"), title = "Season 1", seasonNumber = 1, episodeCount = 99),
            SeasonSummary(id = MediaId("s-2"), title = "Season 2", seasonNumber = 2, episodeCount = null),
            SeasonSummary(id = MediaId("s-3"), title = "Season 3", seasonNumber = 3, episodeCount = null),
            SeasonSummary(id = MediaId("s-null"), title = "Specials", seasonNumber = null, episodeCount = null),
        )
        val episodes = listOf(
            EpisodeSummary(id = MediaId("e-1-1"), title = "S1E1", seasonNumber = 1, episodeNumber = 1),
            EpisodeSummary(id = MediaId("e-2-1"), title = "S2E1", seasonNumber = 2, episodeNumber = 1),
            EpisodeSummary(id = MediaId("e-2-2"), title = "S2E2", seasonNumber = 2, episodeNumber = 2),
            EpisodeSummary(id = MediaId("e-null"), title = "Orphan", seasonNumber = null, episodeNumber = 1),
        )

        val result = seasons.withEpisodeCounts(episodes)

        assertEquals(99, result[0].episodeCount)
        assertEquals(2, result[1].episodeCount)
        assertEquals(0, result[2].episodeCount)
        assertNull(result[3].episodeCount)
    }

    @Test
    fun withEpisodeCountsBenchmark50Seasons1000Episodes() {
        val warmupMissing = (1..50).map { s ->
            SeasonSummary(id = MediaId("s-$s"), title = "Season $s", seasonNumber = s, episodeCount = null)
        }
        val warmupPopulated = (1..50).map { s ->
            SeasonSummary(id = MediaId("s-$s"), title = "Season $s", seasonNumber = s, episodeCount = 20)
        }
        val warmupEpisodes = buildList(1_000) {
            for (s in 1..50) {
                for (e in 1..20) {
                    add(EpisodeSummary(id = MediaId("ep-$s-$e"), title = "S${s}E$e", seasonNumber = s, episodeNumber = e))
                }
            }
        }
        repeat(2_000) {
            assertEquals(20, warmupMissing.withEpisodeCounts(warmupEpisodes).last().episodeCount)
            assertEquals(20, warmupPopulated.withEpisodeCounts(warmupEpisodes).last().episodeCount)
        }

        val sizes = listOf(10 to 20, 50 to 20, 100 to 20)
        for ((seasonsCount, episodesPerSeason) in sizes) {
            val totalEpisodes = seasonsCount * episodesPerSeason
            val missingCountSeasons = (1..seasonsCount).map { s ->
                SeasonSummary(id = MediaId("s-$s"), title = "Season $s", seasonNumber = s, episodeCount = null)
            }
            val populatedSeasons = (1..seasonsCount).map { s ->
                SeasonSummary(id = MediaId("s-$s"), title = "Season $s", seasonNumber = s, episodeCount = episodesPerSeason)
            }
            val episodes = buildList(totalEpisodes) {
                for (s in 1..seasonsCount) {
                    for (e in 1..episodesPerSeason) {
                        add(EpisodeSummary(id = MediaId("ep-$s-$e"), title = "S${s}E$e", seasonNumber = s, episodeNumber = e))
                    }
                }
            }

            val iterations = 100
            val fallbackUs = measureMedianMicros(iterations) {
                val filled = missingCountSeasons.withEpisodeCounts(episodes)
                assertEquals(episodesPerSeason, filled.last().episodeCount)
            }
            val fastPathUs = measureMedianMicros(iterations) {
                val unchanged = populatedSeasons.withEpisodeCounts(episodes)
                assertEquals(episodesPerSeason, unchanged.last().episodeCount)
            }

            println(
                "BENCH_EMBY seasons=$seasonsCount episodes=$totalEpisodes " +
                    "withEpisodeCounts_fallback_us=$fallbackUs " +
                    "withEpisodeCounts_allPresent_us=$fastPathUs",
            )
        }
    }

    private fun measureMedianMicros(iterations: Int, block: () -> Unit): Long {
        val samples = LongArray(iterations)
        val clock = TimeSource.Monotonic
        for (i in 0 until iterations) {
            val mark = clock.markNow()
            block()
            samples[i] = mark.elapsedNow().inWholeMicroseconds
        }
        samples.sort()
        return samples[iterations / 2]
    }
}
