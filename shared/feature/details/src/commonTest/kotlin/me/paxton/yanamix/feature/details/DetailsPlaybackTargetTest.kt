package me.paxton.yanamix.feature.details

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.media.EpisodeSummary
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.playback.PlaybackPosition
import me.paxton.yanamix.domain.playback.WatchStatus
import me.paxton.yanamix.domain.playback.WatchedState
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.ui.strings.resolve

class DetailsPlaybackTargetTest {
    private val serverId = ServerId("server-1")

    @Test
    fun moviePlaybackButtonShowsPlayWhenUnwatched() = runTest {
        val detail = detail(type = MediaType.Movie, mediaId = "movie-1")

        val button = detail.playbackButtonState(MediaRef(serverId, MediaId("movie-1")))
        assertEquals("播放", button.text.resolve(AppDisplayLanguage.SimplifiedChinese))
        assertEquals(true, button.enabled)
        assertNull(button.progressFraction)
    }

    @Test
    fun moviePlaybackButtonShowsContinueWithProgressWhenInProgress() = runTest {
        val detail = detail(
            type = MediaType.Movie,
            mediaId = "movie-1",
            watchedState = watched(WatchStatus.InProgress, position = 30.minutes, duration = 120.minutes),
        )

        val button = detail.playbackButtonState(MediaRef(serverId, MediaId("movie-1")))
        assertEquals("继续", button.text.resolve(AppDisplayLanguage.SimplifiedChinese))
        assertEquals(0.25f, button.progressFraction)
    }

    @Test
    fun seriesPlaybackButtonShowsSeasonEpisodeOfTarget() = runTest {
        val detail = detail(
            type = MediaType.Series,
            mediaId = "series-1",
            episodes = listOf(
                episode("e1", season = 1, number = 1),
                episode("e2", season = 1, number = 2),
            ),
        )

        val button = detail.playbackButtonState(MediaRef(serverId, MediaId("e1")))
        assertEquals("播放 季1 - 集1", button.text.resolve(AppDisplayLanguage.SimplifiedChinese))
    }

    @Test
    fun seriesPlaybackButtonShowsContinueWhenTargetInProgress() = runTest {
        val target = episode(
            "e2",
            season = 1,
            number = 2,
            watchedState = watched(WatchStatus.InProgress, position = 10.minutes, duration = 40.minutes),
        )
        val detail = detail(
            type = MediaType.Series,
            mediaId = "series-1",
            episodes = listOf(episode("e1", season = 1, number = 1), target),
        )

        val button = detail.playbackButtonState(MediaRef(serverId, MediaId("e2")))
        assertEquals("继续 季1 - 集2", button.text.resolve(AppDisplayLanguage.SimplifiedChinese))
        assertEquals(0.25f, button.progressFraction)
    }

    @Test
    fun seriesWithoutTargetIsDisabled() = runTest {
        val detail = detail(type = MediaType.Series, mediaId = "series-1")

        val button = detail.playbackButtonState(targetRef = null)
        assertEquals("暂无可播放剧集", button.text.resolve(AppDisplayLanguage.SimplifiedChinese))
        assertEquals(false, button.enabled)
    }

    @Test
    fun episodesForSeasonFiltersAndSortsByEpisodeNumber() {
        val detail = detail(
            type = MediaType.Series,
            mediaId = "series-1",
            episodes = listOf(
                episode("e2", season = 1, number = 2),
                episode("e1", season = 1, number = 1),
                episode("s2e1", season = 2, number = 1),
            ),
        )

        val season1 = detail.episodesForSeason(1)
        assertEquals(listOf("e1", "e2"), season1.map { it.id.value })
    }

    @Test
    fun resumeTargetPicksMostRecentUnfinishedEpisode() {
        val episodes = listOf(
            episode("e1", season = 1, number = 1, watchedState = watched(WatchStatus.Watched, lastPlayed = Instant.parse("2026-01-01T00:00:00Z"))),
            episode("e2", season = 1, number = 2, watchedState = watched(WatchStatus.InProgress, position = 5.minutes, duration = 40.minutes, lastPlayed = Instant.parse("2026-02-01T00:00:00Z"))),
            episode("e3", season = 1, number = 3, watchedState = watched(WatchStatus.InProgress, position = 1.minutes, duration = 40.minutes, lastPlayed = Instant.parse("2026-01-15T00:00:00Z"))),
        )

        assertEquals("e2", episodes.resumeTargetEpisode()?.id?.value)
    }

    @Test
    fun resumeTargetFallsBackToFirstEpisodeWhenNoHistory() {
        val episodes = listOf(
            episode("e2", season = 1, number = 2),
            episode("e1", season = 1, number = 1),
        )

        assertEquals("e1", episodes.resumeTargetEpisode()?.id?.value)
    }

    @Test
    fun overviewForSeasonPrefersSeasonOverviewThenSeriesOverview() {
        val detail = MediaDetail(
            ref = MediaRef(serverId, MediaId("series-1")),
            title = "Series",
            type = MediaType.Series,
            overview = "series overview",
            seasons = listOf(
                me.paxton.yanamix.domain.media.SeasonSummary(MediaId("s1"), "Season 1", seasonNumber = 1, overview = "season 1 overview"),
                me.paxton.yanamix.domain.media.SeasonSummary(MediaId("s2"), "Season 2", seasonNumber = 2),
            ),
        )

        assertEquals("season 1 overview", detail.overviewForSeason(1))
        assertEquals("series overview", detail.overviewForSeason(2))
    }

    private fun detail(
        type: MediaType,
        mediaId: String,
        episodes: List<EpisodeSummary> = emptyList(),
        watchedState: WatchedState? = null,
    ): MediaDetail = MediaDetail(
        ref = MediaRef(serverId, MediaId(mediaId)),
        title = "Title",
        type = type,
        episodes = episodes,
        watchedState = watchedState,
    )

    private fun episode(
        id: String,
        season: Int? = null,
        number: Int? = null,
        watchedState: WatchedState? = null,
    ): EpisodeSummary = EpisodeSummary(
        id = MediaId(id),
        title = "Episode $id",
        seasonNumber = season,
        episodeNumber = number,
        watchedState = watchedState,
    )

    private fun watched(
        status: WatchStatus,
        position: kotlin.time.Duration? = null,
        duration: kotlin.time.Duration? = null,
        lastPlayed: Instant? = null,
    ): WatchedState = WatchedState(
        serverId = serverId,
        userId = UserId("user-1"),
        mediaId = MediaId("any"),
        status = status,
        position = position?.let { PlaybackPosition(it, duration) },
        lastPlayedDate = lastPlayed,
    )
}
