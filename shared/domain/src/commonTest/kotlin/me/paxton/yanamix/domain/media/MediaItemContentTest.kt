package me.paxton.yanamix.domain.media

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId

class MediaItemContentTest {
    private val item = MediaItem(
        ref = MediaRef(ServerId("episode-server"), MediaId("episode")),
        title = "Pilot",
        type = MediaType.Episode,
    )

    @Test
    fun episodeTargetPreservesSeriesAndPlaybackServerIdentities() {
        val seriesRef = MediaRef(ServerId("series-server"), MediaId("series"))
        for (type in MediaType.entries) {
            val media = item.copy(type = type, seriesRef = seriesRef)
            val expected = if (type == MediaType.Episode) {
                WatchHistoryTarget(detailsRef = seriesRef, playbackTargetRef = item.ref)
            } else {
                WatchHistoryTarget(detailsRef = item.ref, playbackTargetRef = null)
            }
            assertEquals(expected, media.watchHistoryTarget(), type.name)
        }
        assertEquals(WatchHistoryTarget(item.ref, null), item.watchHistoryTarget())
    }

    @Test
    fun onlyEpisodeProjectsSeriesTitleAndEpisodeMetadata() {
        for (type in MediaType.entries) {
            val media = item.copy(type = type, seriesTitle = "Series", seasonNumber = 1, episodeNumber = 2)
            if (type == MediaType.Episode) {
                assertEquals("Series", media.watchHistoryTitle())
                assertEquals(WatchHistoryEpisode("Pilot", 1, 2), media.watchHistoryEpisode())
            } else {
                assertEquals("Pilot", media.watchHistoryTitle(), type.name)
                assertNull(media.watchHistoryEpisode(), type.name)
            }
        }
    }

    @Test
    fun episodeKeepsItsIdentityWithBlankOrMissingMetadata() {
        val episode = item.copy(title = " ", seriesTitle = "\t", seasonNumber = 0, episodeNumber = -1)
        assertEquals(" ", episode.watchHistoryTitle())
        assertEquals(WatchHistoryEpisode(null, 0, -1), episode.watchHistoryEpisode())
        assertEquals(WatchHistoryEpisode("Pilot", null, null), item.watchHistoryEpisode())
        assertEquals("Pilot", item.watchHistoryTitle())
    }

    @Test
    fun seriesCountDoesNotLeakToOtherMediaTypes() {
        for (type in MediaType.entries) {
            val media = item.copy(type = type, episodeCount = 12)
            assertEquals(if (type == MediaType.Series) 12 else null, media.seriesEpisodeCount(), type.name)
        }
        assertNull(item.copy(type = MediaType.Series).seriesEpisodeCount())
        assertEquals(0, item.copy(type = MediaType.Series, episodeCount = 0).seriesEpisodeCount())
    }

    @Test
    fun productionYearsKeepMissingEqualAndReversedBounds() {
        val series = item.copy(type = MediaType.Series)
        assertNull(series.productionYears())
        assertEquals(MediaProductionYears.Single(2024), series.copy(productionEndYear = 2024).productionYears())
        assertEquals(
            MediaProductionYears.Single(2024),
            series.copy(productionYear = 2024, productionEndYear = 2024).productionYears(),
        )
        assertEquals(
            MediaProductionYears.Range(2024, 2020),
            series.copy(productionYear = 2024, productionEndYear = 2020).productionYears(),
        )
        assertEquals(
            MediaProductionYears.Range(2020, 2024),
            series.copy(productionYear = 2020, productionEndYear = 2024).productionYears(),
        )
    }

    @Test
    fun onlySeriesWithStartAndNoEndIsOngoing() {
        for (type in MediaType.entries) {
            val media = item.copy(type = type, productionYear = 2020)
            val expected = if (type == MediaType.Series) {
                MediaProductionYears.Ongoing(2020)
            } else {
                MediaProductionYears.Single(2020)
            }
            assertEquals(expected, media.productionYears(), type.name)
        }
    }
}
