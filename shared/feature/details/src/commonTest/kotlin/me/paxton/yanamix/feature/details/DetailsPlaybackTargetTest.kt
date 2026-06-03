package me.paxton.yanamix.feature.details

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.EpisodeSummary
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaType

class DetailsPlaybackTargetTest {
    private val serverId = ServerId("server-1")

    @Test
    fun movieUsesItsOwnMediaRef() {
        val detail = detail(type = MediaType.Movie, mediaId = "movie-1")

        assertEquals(MediaRef(serverId, MediaId("movie-1")), detail.primaryPlaybackRef())
        assertEquals("播放", detail.primaryPlaybackButtonText())
    }

    @Test
    fun episodeUsesItsOwnMediaRef() {
        val detail = detail(type = MediaType.Episode, mediaId = "episode-1")

        assertEquals(MediaRef(serverId, MediaId("episode-1")), detail.primaryPlaybackRef())
        assertEquals("播放", detail.primaryPlaybackButtonText())
    }

    @Test
    fun seriesUsesFirstEpisodeMediaRefInsteadOfSeriesRef() {
        val detail = detail(
            type = MediaType.Series,
            mediaId = "series-1",
            episodes = listOf(
                EpisodeSummary(MediaId("episode-1"), title = "Episode 1"),
                EpisodeSummary(MediaId("episode-2"), title = "Episode 2"),
            ),
        )

        assertEquals(MediaRef(serverId, MediaId("episode-1")), detail.primaryPlaybackRef())
        assertEquals("播放第 1 集", detail.primaryPlaybackButtonText())
    }

    @Test
    fun seriesWithoutEpisodesHasNoPlaybackTarget() {
        val detail = detail(type = MediaType.Series, mediaId = "series-1")

        assertNull(detail.primaryPlaybackRef())
        assertEquals("暂无可播放剧集", detail.primaryPlaybackButtonText())
    }

    @Test
    fun collectionFolderAndUnknownAreNotPrimaryPlayableTargets() {
        listOf(MediaType.Collection, MediaType.Folder, MediaType.Unknown, MediaType.Season).forEach { type ->
            val detail = detail(type = type, mediaId = "container-1")

            assertNull(detail.primaryPlaybackRef())
            assertEquals("暂不可播放", detail.primaryPlaybackButtonText())
        }
    }

    private fun detail(
        type: MediaType,
        mediaId: String,
        episodes: List<EpisodeSummary> = emptyList(),
    ): MediaDetail = MediaDetail(
        ref = MediaRef(serverId, MediaId(mediaId)),
        title = "Title",
        type = type,
        episodes = episodes,
    )
}