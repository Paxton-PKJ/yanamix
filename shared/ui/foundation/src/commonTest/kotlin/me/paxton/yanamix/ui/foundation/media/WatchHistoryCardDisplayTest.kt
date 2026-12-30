package me.paxton.yanamix.ui.foundation.media

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaImage
import me.paxton.yanamix.domain.media.MediaImageKind
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.playback.PlaybackPosition
import me.paxton.yanamix.domain.playback.WatchStatus
import me.paxton.yanamix.domain.playback.WatchedState
import me.paxton.yanamix.domain.settings.AppDisplayLanguage

class WatchHistoryCardDisplayTest {
    private val serverId = ServerId("server-1")
    private val userId = UserId("user-1")

    @Test
    fun episodeUsesSeriesTitleAndEpisodeSubtitle() {
        val item = MediaItem(
            ref = MediaRef(serverId, MediaId("episode-1")),
            title = "Pilot",
            type = MediaType.Episode,
            runtime = 45.minutes,
            watchedState = watchedState("episode-1", 10.minutes, 45.minutes),
            seriesTitle = "Example Series",
            seriesRef = MediaRef(serverId, MediaId("series-1")),
            seasonNumber = 1,
            episodeNumber = 2,
        )

        val display = item.toWatchHistoryCardDisplay(AppDisplayLanguage.SimplifiedChinese)

        assertEquals("Example Series", display.title)
        assertEquals("S01 · E02 Pilot", display.subtitle)
        assertEquals(10f / 45f, display.progressFraction)
        assertEquals("10:00 / 45:00", display.progressTimeLabel)
        assertEquals("35:00", display.remainingLabel)
    }

    @Test
    fun episodeNavigationOpensSeriesDetailsWithEpisodePlaybackTarget() {
        val episodeRef = MediaRef(serverId, MediaId("episode-1"))
        val seriesRef = MediaRef(serverId, MediaId("series-1"))
        val item = MediaItem(
            ref = episodeRef,
            title = "Pilot",
            type = MediaType.Episode,
            seriesRef = seriesRef,
        )

        val navigation = item.toWatchHistoryNavigation()

        assertEquals(seriesRef, navigation.detailsRef)
        assertEquals(episodeRef, navigation.playbackTargetRef)
    }

    @Test
    fun movieUsesMovieTitleWithoutSubtitle() {
        val item = MediaItem(
            ref = MediaRef(serverId, MediaId("movie-1")),
            title = "Example Movie",
            type = MediaType.Movie,
            runtime = 100.minutes,
            watchedState = watchedState("movie-1", 75.minutes, 100.minutes),
        )

        val display = item.toWatchHistoryCardDisplay(AppDisplayLanguage.SimplifiedChinese)

        assertEquals("Example Movie", display.title)
        assertEquals(null, display.subtitle)
        assertEquals(0.75f, display.progressFraction)
        assertEquals("75:00 / 100:00", display.progressTimeLabel)
        assertEquals("25:00", display.remainingLabel)
    }

    @Test
    fun cumulativeMinuteSecondFormatCoversBoundaryMinutesAndRemainingTime() {
        val fiftyNineMin = MediaItem(
            ref = MediaRef(serverId, MediaId("movie-59")),
            title = "59m Boundary",
            type = MediaType.Movie,
            runtime = 100.minutes,
            watchedState = watchedState("movie-59", 59.minutes, 100.minutes),
        ).toWatchHistoryCardDisplay(AppDisplayLanguage.SimplifiedChinese)
        assertEquals("59:00 / 100:00", fiftyNineMin.progressTimeLabel)
        assertEquals("41:00", fiftyNineMin.remainingLabel)

        val sixtyMin = MediaItem(
            ref = MediaRef(serverId, MediaId("movie-60")),
            title = "60m Boundary",
            type = MediaType.Movie,
            runtime = 100.minutes,
            watchedState = watchedState("movie-60", 60.minutes, 100.minutes),
        ).toWatchHistoryCardDisplay(AppDisplayLanguage.SimplifiedChinese)
        assertEquals("60:00 / 100:00", sixtyMin.progressTimeLabel)
        assertEquals("40:00", sixtyMin.remainingLabel)

        val overHourRemaining = MediaItem(
            ref = MediaRef(serverId, MediaId("movie-long")),
            title = "Long Movie",
            type = MediaType.Movie,
            runtime = 148.minutes,
            watchedState = watchedState("movie-long", 45.minutes, 148.minutes),
        ).toWatchHistoryCardDisplay(AppDisplayLanguage.SimplifiedChinese)
        assertEquals("45:00 / 148:00", overHourRemaining.progressTimeLabel)
        assertEquals("103:00", overHourRemaining.remainingLabel)
    }

    @Test
    fun minuteSecondLabelsPadBothMinutesAndSeconds() {
        val item = MediaItem(
            ref = MediaRef(serverId, MediaId("movie-2")),
            title = "Short Clip",
            type = MediaType.Movie,
            runtime = 5.minutes,
            watchedState = watchedState("movie-2", 65.seconds, 5.minutes),
        )

        val display = item.toWatchHistoryCardDisplay(AppDisplayLanguage.SimplifiedChinese)

        // 位置 65s = 01:05，总时长 5min = 05:00，剩余 235s = 03:55；分、秒均补两位。
        assertEquals("01:05 / 05:00", display.progressTimeLabel)
        assertEquals("03:55", display.remainingLabel)
    }

    @Test
    fun movieLandscapeCardPrefersBackdropOverPortraitPrimary() {
        val item = MediaItem(
            ref = MediaRef(serverId, MediaId("movie-images")),
            title = "Image Variants",
            type = MediaType.Movie,
            images = listOf(
                MediaImage("portrait", kind = MediaImageKind.Primary),
                MediaImage("landscape", kind = MediaImageKind.Backdrop),
                MediaImage("thumbnail", kind = MediaImageKind.Thumbnail),
            ),
        )

        assertEquals("landscape", item.watchHistoryImageUrl())
    }

    @Test
    fun episodeLandscapeCardKeepsItsOwnPrimaryAheadOfSeriesBackdrop() {
        val item = MediaItem(
            ref = MediaRef(serverId, MediaId("episode-images")),
            title = "Episode Image Variants",
            type = MediaType.Episode,
            images = listOf(
                MediaImage("episode-primary", kind = MediaImageKind.Primary),
                MediaImage("series-backdrop", kind = MediaImageKind.Backdrop),
                MediaImage("thumbnail", kind = MediaImageKind.Thumbnail),
            ),
        )

        assertEquals("episode-primary", item.watchHistoryImageUrl())
    }

    private fun watchedState(
        mediaId: String,
        position: kotlin.time.Duration,
        duration: kotlin.time.Duration,
    ): WatchedState = WatchedState(
        serverId = serverId,
        userId = userId,
        mediaId = MediaId(mediaId),
        status = WatchStatus.InProgress,
        position = PlaybackPosition(position, duration),
    )
}
