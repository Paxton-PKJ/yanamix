package me.paxton.yanamix.feature.details

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.MediaImage
import me.paxton.yanamix.domain.media.MediaImageKind
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.playback.PlaybackPosition
import me.paxton.yanamix.domain.playback.WatchStatus
import me.paxton.yanamix.domain.playback.WatchedState
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.ui.strings.resolve

/**
 * 摘要投影（ADR-0053）：钉住「首屏能画什么」与「不许猜什么」两件事。
 * 投影是纯函数，故这里不需要协程/holder。
 */
class DetailsSummaryProjectionTest {
    private val serverId = ServerId("server-1")
    private val movieRef = MediaRef(serverId, MediaId("movie-1"))

    @Test
    fun projectionCarriesEverySummaryFieldTheHeroRenders() {
        val images = listOf(
            MediaImage("https://example.test/p?MaxWidth=140", "https://example.test/p", MediaImageKind.Primary),
            MediaImage("https://example.test/b?MaxWidth=280", "https://example.test/b", MediaImageKind.Backdrop),
            MediaImage("https://example.test/l", "https://example.test/l", MediaImageKind.Logo),
        )
        val item = MediaItem(
            ref = movieRef,
            title = "Movie",
            type = MediaType.Movie,
            libraryId = me.paxton.yanamix.domain.id.LibraryId("library-1"),
            overview = "Overview",
            runtime = 118.minutes,
            productionYear = 1999,
            productionEndYear = 2001,
            contentRating = "PG-13",
            communityRating = 8.4,
            genres = listOf("Drama", "Sci-Fi"),
            images = images,
            isFavorite = true,
            watchedState = WatchedState(
                serverId = serverId,
                userId = me.paxton.yanamix.domain.id.UserId("user-1"),
                mediaId = movieRef.mediaId,
                status = WatchStatus.InProgress,
                position = PlaybackPosition(position = 30.minutes, duration = 60.minutes),
            ),
        )

        val detail = item.toSummaryDetail()

        assertEquals(movieRef, detail.ref)
        assertEquals("Movie", detail.title)
        assertEquals(MediaType.Movie, detail.type)
        assertEquals(me.paxton.yanamix.domain.id.LibraryId("library-1"), detail.libraryId)
        assertEquals("Overview", detail.overview)
        assertEquals(118.minutes, detail.runtime)
        assertEquals(1999, detail.productionYear)
        assertEquals(2001, detail.productionEndYear)
        assertEquals("PG-13", detail.contentRating)
        assertEquals(8.4, detail.communityRating)
        assertEquals(listOf("Drama", "Sci-Fi"), detail.genres)
        assertEquals(true, detail.isFavorite)
        assertEquals(WatchStatus.InProgress, detail.watchedState?.status)
        // hero 与整窗毛玻璃都取 fullSizeUrl：必须原样带过来，否则服务器详情到达时会二次换图 + 重跑 blur。
        assertEquals(images, detail.images)
    }

    @Test
    fun projectionLeavesDetailOnlyFieldsEmptyAndInventsNothing() {
        val detail = MediaItem(ref = movieRef, title = "Movie", type = MediaType.Movie).toSummaryDetail()

        assertTrue(detail.seasons.isEmpty())
        assertTrue(detail.episodes.isEmpty())
        assertTrue(detail.credits.isEmpty())
        assertTrue(detail.chapters.isEmpty())
        assertTrue(detail.externalIds.isEmpty())
        assertTrue(detail.externalLinks.isEmpty())
        assertNull(detail.dateCreated)
    }

    @Test
    fun episodeSummaryCarriesItsSeriesIdFromSeriesRef() {
        val episodeRef = MediaRef(serverId, MediaId("episode-1"))
        val item = MediaItem(
            ref = episodeRef,
            title = "Episode",
            type = MediaType.Episode,
            seriesRef = MediaRef(serverId, MediaId("series-1")),
        )

        assertEquals(MediaId("series-1"), item.toSummaryDetail().seriesId)
    }

    @Test
    fun seriesSummaryPlaybackButtonIsResolvingRatherThanClaimingNoEpisodes() = runTest {
        val summary = MediaItem(
            ref = MediaRef(serverId, MediaId("series-1")),
            title = "Series",
            type = MediaType.Series,
        ).toSummaryDetail()

        val button = summary.summaryPlaybackButtonState()

        assertEquals(true, button.resolving)
        assertEquals(false, button.enabled)
        // 对照：同一份摘要走既有的 playbackButtonState(null) 会说「暂无可播放剧集」——
        // 那是本投影必须避开的假话，也是本测试存在的全部理由。
        assertEquals("暂无可播放剧集", summary.playbackButtonState(null).text.resolve(AppDisplayLanguage.SimplifiedChinese))
    }

    @Test
    fun movieSummaryPlaybackButtonUsesTheCachedWatchedStateForRealLabelAndProgress() = runTest {
        val summary = MediaItem(
            ref = movieRef,
            title = "Movie",
            type = MediaType.Movie,
            watchedState = WatchedState(
                serverId = serverId,
                userId = me.paxton.yanamix.domain.id.UserId("user-1"),
                mediaId = movieRef.mediaId,
                status = WatchStatus.InProgress,
                position = PlaybackPosition(position = 15.minutes, duration = 60.minutes),
            ),
        ).toSummaryDetail()

        val button = summary.summaryPlaybackButtonState()

        assertEquals(false, button.resolving)
        assertEquals(true, button.enabled)
        assertEquals("继续", button.text.resolve(AppDisplayLanguage.SimplifiedChinese))
        assertEquals(0.25f, button.progressFraction)
    }
}
