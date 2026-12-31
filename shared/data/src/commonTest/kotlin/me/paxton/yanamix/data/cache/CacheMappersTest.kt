package me.paxton.yanamix.data.cache

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.playback.PlaybackPosition
import me.paxton.yanamix.domain.playback.WatchStatus

class CacheMappersTest {
    @Test
    fun unknownSupportedLibraryTypeRejectsTheCachedRow() {
        val row = CachedLibrary(
            cache_key = "libraries:v1",
            server_id = "server-1",
            user_id = "user-1",
            library_id = "library-1",
            name = "Movies",
            supported_types = "Movie,FutureType",
            cached_at_epoch_ms = 1L,
        )

        assertNull(row.toDomain(emptyList()))
    }

    @Test
    fun nullWatchedStatusWithPositivePositionRestoresInProgressForItemAndDetail() {
        val userState = cachedUserState(
            watchedStatus = null,
            playbackPositionMs = 45_000L,
            playbackDurationMs = 120_000L,
            lastPlayedEpochMs = 1_700_000_000_000L,
            isFavorite = 1L,
        )

        val item = assertNotNull(cachedItem().toDomain(emptyList(), userState))
        val watched = assertNotNull(item.watchedState)
        assertEquals(WatchStatus.InProgress, watched.status)
        assertEquals(PlaybackPosition(45_000.milliseconds, 120_000.milliseconds), watched.position)
        assertEquals(Instant.fromEpochMilliseconds(1_700_000_000_000L), watched.lastPlayedDate)

        val detailUserState = assertNotNull(userState.toDetailUserState(scope))
        assertEquals(watched, detailUserState.watchedState)
        assertEquals(true, detailUserState.isFavorite)
    }

    @Test
    fun nullWatchedStatusWithZeroPositionRemainsUnknownForItemAndDetail() {
        val reconciled = cachedUserState(
            watchedStatus = null,
            playbackPositionMs = 0L,
            playbackDurationMs = 90_000L,
            lastPlayedEpochMs = 1L,
            isFavorite = 1L,
        )

        val reconciledItem = assertNotNull(cachedItem().toDomain(emptyList(), reconciled))
        assertNull(reconciledItem.watchedState)
        assertEquals(true, reconciledItem.isFavorite)

        val reconciledDetail = assertNotNull(reconciled.toDetailUserState(scope))
        assertNull(reconciledDetail.watchedState)
        assertEquals(true, reconciledDetail.isFavorite)

        val zeroWithTimestamp = cachedUserState(
            watchedStatus = null,
            playbackPositionMs = 0L,
            playbackDurationMs = 120_000L,
            lastPlayedEpochMs = 1_700_000_000_000L,
            isFavorite = 0L,
        )

        val zeroItem = assertNotNull(cachedItem().toDomain(emptyList(), zeroWithTimestamp))
        assertNull(zeroItem.watchedState)

        val zeroDetail = assertNotNull(zeroWithTimestamp.toDetailUserState(scope))
        assertNull(zeroDetail.watchedState)
        assertEquals(false, zeroDetail.isFavorite)
    }

    @Test
    fun nullWatchedStatusWithOnlyDurationRemainsUnknownForItemAndDetail() {
        val userState = cachedUserState(
            watchedStatus = null,
            playbackPositionMs = null,
            playbackDurationMs = 90_000L,
            lastPlayedEpochMs = null,
            isFavorite = 0L,
        )

        val item = assertNotNull(cachedItem().toDomain(emptyList(), userState))
        assertNull(item.watchedState)

        val detailUserState = assertNotNull(userState.toDetailUserState(scope))
        assertNull(detailUserState.watchedState)
    }

    @Test
    fun nullWatchedStatusWithOnlyLastPlayedTimestampRemainsUnknownForItemAndDetail() {
        val userState = cachedUserState(
            watchedStatus = null,
            playbackPositionMs = null,
            playbackDurationMs = null,
            lastPlayedEpochMs = 1_700_000_000_000L,
            isFavorite = 0L,
        )

        val item = assertNotNull(cachedItem().toDomain(emptyList(), userState))
        assertNull(item.watchedState)

        val detailUserState = assertNotNull(userState.toDetailUserState(scope))
        assertNull(detailUserState.watchedState)
    }

    @Test
    fun explicitWatchedAndUnwatchedStatusesArePreservedForItemAndDetail() {
        val explicitUnwatched = cachedUserState(
            watchedStatus = WatchStatus.Unwatched.name,
            playbackPositionMs = 0L,
            playbackDurationMs = 90_000L,
            lastPlayedEpochMs = 1L,
            isFavorite = 0L,
        )
        val unwatchedItem = assertNotNull(cachedItem().toDomain(emptyList(), explicitUnwatched))
        val unwatchedState = assertNotNull(unwatchedItem.watchedState)
        assertEquals(WatchStatus.Unwatched, unwatchedState.status)
        assertEquals(PlaybackPosition(0.milliseconds, 90_000.milliseconds), unwatchedState.position)
        assertEquals(Instant.fromEpochMilliseconds(1L), unwatchedState.lastPlayedDate)
        assertEquals(unwatchedState, assertNotNull(explicitUnwatched.toDetailUserState(scope)).watchedState)

        val explicitWatched = cachedUserState(
            watchedStatus = WatchStatus.Watched.name,
            playbackPositionMs = null,
            playbackDurationMs = null,
            lastPlayedEpochMs = 1_700_000_000_000L,
            isFavorite = 1L,
        )
        val watchedItem = assertNotNull(cachedItem().toDomain(emptyList(), explicitWatched))
        val watchedState = assertNotNull(watchedItem.watchedState)
        assertEquals(WatchStatus.Watched, watchedState.status)
        assertNull(watchedState.position)
        assertEquals(Instant.fromEpochMilliseconds(1_700_000_000_000L), watchedState.lastPlayedDate)
        assertEquals(watchedState, assertNotNull(explicitWatched.toDetailUserState(scope)).watchedState)
    }

    @Test
    fun nullWatchedStatusWithAllPlaybackColumnsNullMapsToNullWatchedState() {
        val userState = cachedUserState(
            watchedStatus = null,
            playbackPositionMs = null,
            playbackDurationMs = null,
            lastPlayedEpochMs = null,
            isFavorite = 0L,
        )

        val item = assertNotNull(cachedItem().toDomain(emptyList(), userState))
        assertNull(item.watchedState)

        val detailUserState = assertNotNull(userState.toDetailUserState(scope))
        assertNull(detailUserState.watchedState)
    }

    @Test
    fun unparseableWatchedStatusRejectsItemAndDetailUserState() {
        val userState = cachedUserState(
            watchedStatus = "NotAWatchStatus",
            playbackPositionMs = 10_000L,
            playbackDurationMs = 60_000L,
            lastPlayedEpochMs = 1_700_000_000_000L,
            isFavorite = 0L,
        )

        assertNull(cachedItem().toDomain(emptyList(), userState))
        assertNull(userState.toDetailUserState(scope))
    }

    @Test
    fun nullFavoriteRejectsItemAndDetailEvenWhenPlaybackProgressExists() {
        val userState = cachedUserState(
            watchedStatus = null,
            playbackPositionMs = 10_000L,
            playbackDurationMs = 60_000L,
            lastPlayedEpochMs = 1_700_000_000_000L,
            isFavorite = null,
        )

        assertNull(cachedItem().toDomain(emptyList(), userState))
        assertNull(userState.toDetailUserState(scope))
    }

    @Test
    fun cachedMediaDetailPayloadDropsInvalidAndNonHttpExternalLinksOnRead() {
        val rootState = cachedUserState(
            watchedStatus = WatchStatus.Unwatched.name,
            playbackPositionMs = null,
            playbackDurationMs = null,
            lastPlayedEpochMs = null,
            isFavorite = 0L,
        )
        val seasonState = rootState.copy(media_id = "season-1")
        val episodeState = rootState.copy(media_id = "episode-1")
        val mixedLinks = listOf(
            LinkPayload(name = "File", url = "file:///tmp/yanamix-scheme-marker.txt"),
            LinkPayload(name = "Custom", url = "custom-scheme:yanamix-marker"),
            LinkPayload(name = "Js", url = "javascript:alert(1)"),
            LinkPayload(name = "Smb", url = "smb://nas/share/video.mkv"),
            LinkPayload(name = "Malformed", url = "https:///missing-host"),
            LinkPayload(name = "   ", url = "https://www.imdb.com/title/tt1234567/"),
            LinkPayload(name = "IMDb", url = "  HTTPS://www.imdb.com/title/tt1234567/  "),
            LinkPayload(name = "TVDB", url = "http://thetvdb.com/series/777"),
        )
        val payload = CachedMediaDetailPayload(
            title = "Series 1",
            type = MediaType.Series.name,
            externalLinks = mixedLinks,
            seasons = listOf(
                SeasonPayload(
                    id = "season-1",
                    title = "Season 1",
                    seasonNumber = 1,
                    episodeCount = 1,
                    externalLinks = mixedLinks,
                ),
            ),
            episodes = listOf(
                EpisodePayload(
                    id = "episode-1",
                    title = "Episode 1",
                    seasonNumber = 1,
                    episodeNumber = 1,
                    externalLinks = mixedLinks,
                ),
            ),
        )

        val detail = assertNotNull(
            payload.toDomain(
                scope = scope,
                mediaId = MediaId("media-1"),
                userStates = mapOf(
                    "media-1" to rootState,
                    "season-1" to seasonState,
                    "episode-1" to episodeState,
                ),
            ),
        )
        val expected = listOf(
            me.paxton.yanamix.domain.media.ExternalLink("IMDb", "https://www.imdb.com/title/tt1234567/"),
            me.paxton.yanamix.domain.media.ExternalLink("TVDB", "http://thetvdb.com/series/777"),
        )
        assertEquals(expected, detail.externalLinks)
        assertEquals(expected, detail.seasons.single().externalLinks)
        assertEquals(expected, detail.episodes.single().externalLinks)
    }

    private val scope = CacheScope(ServerId("server-1"), UserId("user-1"))

    private fun cachedItem() = CachedMediaItem(
        server_id = scope.serverId.value,
        user_id = scope.userId.value,
        media_id = MediaId("media-1").value,
        title = "Movie 1",
        type = MediaType.Movie.name,
        library_id = "library-1",
        overview = null,
        runtime_ms = 120_000L,
        production_year = 2024L,
        production_end_year = null,
        episode_count = null,
        community_rating = null,
        genres = null,
        content_rating = null,
        tags = null,
        series_id = null,
        series_title = null,
        season_number = null,
        episode_number = null,
        aggregate_version = CachedMediaAggregateVersion,
        projected_commit_id = 1L,
        cached_at_epoch_ms = 100L,
    )

    private fun cachedUserState(
        watchedStatus: String?,
        playbackPositionMs: Long?,
        playbackDurationMs: Long?,
        lastPlayedEpochMs: Long?,
        isFavorite: Long?,
    ) = CachedMediaUserState(
        server_id = scope.serverId.value,
        user_id = scope.userId.value,
        media_id = "media-1",
        watched_status = watchedStatus,
        playback_position_ms = playbackPositionMs,
        playback_duration_ms = playbackDurationMs,
        last_played_epoch_ms = lastPlayedEpochMs,
        is_favorite = isFavorite,
        unplayed_item_count = null,
        cached_at_epoch_ms = 100L,
    )
}
