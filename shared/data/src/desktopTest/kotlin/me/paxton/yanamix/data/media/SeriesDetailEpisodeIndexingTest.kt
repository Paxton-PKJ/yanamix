package me.paxton.yanamix.data.media

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import me.paxton.yanamix.data.cache.CacheScope
import me.paxton.yanamix.data.cache.CachedMediaDetailPayload
import me.paxton.yanamix.data.cache.CachedMediaUserState
import me.paxton.yanamix.data.cache.EpisodePayload
import me.paxton.yanamix.data.cache.SeasonPayload
import me.paxton.yanamix.data.cache.SqlCacheLifecycle
import me.paxton.yanamix.data.cache.YanamixCache
import me.paxton.yanamix.data.cache.toDomain
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.media.EpisodeSummary
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.SeasonSummary
import me.paxton.yanamix.domain.playback.PlaybackPosition
import me.paxton.yanamix.domain.playback.WatchStatus
import me.paxton.yanamix.domain.playback.WatchedState

class SeriesDetailEpisodeIndexingTest {
    private val scope = CacheScope(ServerId("server-1"), UserId("user-1"))

    @Test
    fun cachedMediaDetailPayloadToDomainPreservesAdr0069UnplayedCountEdgeCases() {
        val payload = CachedMediaDetailPayload(
            title = "Edge Case Series",
            type = MediaType.Series.name,
            seasons = listOf(
                // S1: complete (3 episodes: 1 Watched, 1 InProgress, 1 Unwatched) -> computed unplayed = 2
                SeasonPayload(id = "s-1", title = "Season 1", seasonNumber = 1, episodeCount = 3),
                // S2: incomplete (episodeCount = 3, only 2 episodes present) -> fallback server unplayed = 7
                SeasonPayload(id = "s-2", title = "Season 2", seasonNumber = 2, episodeCount = 3),
                // S3: zero-episode season (episodeCount = 0, 0 episodes) -> computed unplayed = 0
                SeasonPayload(id = "s-3", title = "Season 3", seasonNumber = 3, episodeCount = 0),
                // S4: null episodeCount -> fallback server unplayed = 9
                SeasonPayload(id = "s-4", title = "Season 4", seasonNumber = 4, episodeCount = null),
                // S5: null seasonNumber -> fallback server unplayed = 11
                SeasonPayload(id = "s-5", title = "Specials", seasonNumber = null, episodeCount = 1),
                // S6: duplicate episode IDs (size == 2 == episodeCount, distinct == 1) -> fallback server unplayed = 13
                SeasonPayload(id = "s-6", title = "Season 6", seasonNumber = 6, episodeCount = 2),
                // S7: episode with null watchedState -> fallback server unplayed = 15
                SeasonPayload(id = "s-7", title = "Season 7", seasonNumber = 7, episodeCount = 2),
                // S8: complete all-watched -> computed unplayed = 0
                SeasonPayload(id = "s-8", title = "Season 8", seasonNumber = 8, episodeCount = 1),
                // S9: extra episode (size 2 > episodeCount 1) -> fallback server unplayed = null
                SeasonPayload(id = "s-9", title = "Season 9", seasonNumber = 9, episodeCount = 1),
            ),
            episodes = listOf(
                EpisodePayload(id = "ep-1-1", title = "S1E1", seasonNumber = 1, episodeNumber = 1),
                EpisodePayload(id = "ep-1-2", title = "S1E2", seasonNumber = 1, episodeNumber = 2),
                EpisodePayload(id = "ep-1-3", title = "S1E3", seasonNumber = 1, episodeNumber = 3),
                EpisodePayload(id = "ep-2-1", title = "S2E1", seasonNumber = 2, episodeNumber = 1),
                EpisodePayload(id = "ep-2-2", title = "S2E2", seasonNumber = 2, episodeNumber = 2),
                EpisodePayload(id = "ep-null-sn", title = "Orphan", seasonNumber = null, episodeNumber = 1),
                EpisodePayload(id = "ep-6-dup", title = "S6E1", seasonNumber = 6, episodeNumber = 1),
                EpisodePayload(id = "ep-6-dup", title = "S6E1 Dup", seasonNumber = 6, episodeNumber = 2),
                EpisodePayload(id = "ep-7-1", title = "S7E1", seasonNumber = 7, episodeNumber = 1),
                EpisodePayload(id = "ep-7-2", title = "S7E2", seasonNumber = 7, episodeNumber = 2),
                EpisodePayload(id = "ep-8-1", title = "S8E1", seasonNumber = 8, episodeNumber = 1),
                EpisodePayload(id = "ep-9-1", title = "S9E1", seasonNumber = 9, episodeNumber = 1),
                EpisodePayload(id = "ep-9-2", title = "S9E2", seasonNumber = 9, episodeNumber = 2),
            ),
        )

        val userStates = mapOf(
            "series-1" to userState("series-1", WatchStatus.Unwatched.name),
            "s-1" to userState("s-1", WatchStatus.Unwatched.name, unplayedItemCount = 99L),
            "s-2" to userState("s-2", WatchStatus.Unwatched.name, unplayedItemCount = 7L),
            "s-3" to userState("s-3", WatchStatus.Unwatched.name, unplayedItemCount = 5L),
            "s-4" to userState("s-4", WatchStatus.Unwatched.name, unplayedItemCount = 9L),
            "s-5" to userState("s-5", WatchStatus.Unwatched.name, unplayedItemCount = 11L),
            "s-6" to userState("s-6", WatchStatus.Unwatched.name, unplayedItemCount = 13L),
            "s-7" to userState("s-7", WatchStatus.Unwatched.name, unplayedItemCount = 15L),
            "s-8" to userState("s-8", WatchStatus.Watched.name, unplayedItemCount = 4L),
            "s-9" to userState("s-9", WatchStatus.Unwatched.name, unplayedItemCount = null),
            "ep-1-1" to userState("ep-1-1", WatchStatus.Watched.name),
            "ep-1-2" to userState("ep-1-2", WatchStatus.InProgress.name, playbackPositionMs = 60_000L),
            "ep-1-3" to userState("ep-1-3", WatchStatus.Unwatched.name),
            "ep-2-1" to userState("ep-2-1", WatchStatus.Watched.name),
            "ep-2-2" to userState("ep-2-2", WatchStatus.Unwatched.name),
            "ep-null-sn" to userState("ep-null-sn", WatchStatus.Unwatched.name),
            "ep-6-dup" to userState("ep-6-dup", WatchStatus.Unwatched.name),
            "ep-7-1" to userState("ep-7-1", WatchStatus.Watched.name),
            "ep-7-2" to userState("ep-7-2", null), // null watchedState
            "ep-8-1" to userState("ep-8-1", WatchStatus.Watched.name),
            "ep-9-1" to userState("ep-9-1", WatchStatus.Watched.name),
            "ep-9-2" to userState("ep-9-2", WatchStatus.Unwatched.name),
        )

        val detail = assertNotNull(payload.toDomain(scope, MediaId("series-1"), userStates))
        val byId = detail.seasons.associateBy { it.id.value }

        assertEquals(2, byId.getValue("s-1").unplayedItemCount)
        assertEquals(7, byId.getValue("s-2").unplayedItemCount)
        assertEquals(0, byId.getValue("s-3").unplayedItemCount)
        assertEquals(9, byId.getValue("s-4").unplayedItemCount)
        assertEquals(11, byId.getValue("s-5").unplayedItemCount)
        assertEquals(13, byId.getValue("s-6").unplayedItemCount)
        assertEquals(15, byId.getValue("s-7").unplayedItemCount)
        assertEquals(0, byId.getValue("s-8").unplayedItemCount)
        assertNull(byId.getValue("s-9").unplayedItemCount)
    }

    @Test
    fun applyEffectiveUserStatesPreservesAdr0069UnplayedCountEdgeCases() {
        val snapshots = newSnapshots()
        val baseDetail = MediaDetail(
            ref = MediaRef(scope.serverId, MediaId("series-1")),
            title = "Overlay Series",
            type = MediaType.Series,
            seasons = listOf(
                seasonSummary("s-1", 1, episodeCount = 2, unplayedItemCount = 2),
                seasonSummary("s-2", 2, episodeCount = 2, unplayedItemCount = 2),
                seasonSummary("s-3", 3, episodeCount = 0, unplayedItemCount = 5),
                seasonSummary("s-4", 4, episodeCount = null, unplayedItemCount = 6),
                seasonSummary("s-5", null, episodeCount = 1, unplayedItemCount = 8),
                seasonSummary("s-6", 6, episodeCount = 2, unplayedItemCount = 10),
                seasonSummary("s-7", 7, episodeCount = 2, unplayedItemCount = 12),
            ),
            episodes = listOf(
                episodeSummary("ep-1-1", 1, 1, WatchedState(scope.serverId, scope.userId, MediaId("ep-1-1"), WatchStatus.Unwatched)),
                episodeSummary("ep-1-2", 1, 2, WatchedState(scope.serverId, scope.userId, MediaId("ep-1-2"), WatchStatus.Unwatched)),
                episodeSummary("ep-2-1", 2, 1, WatchedState(scope.serverId, scope.userId, MediaId("ep-2-1"), WatchStatus.Watched)),
                episodeSummary("ep-null", null, 1, WatchedState(scope.serverId, scope.userId, MediaId("ep-null"), WatchStatus.Watched)),
                episodeSummary("ep-6-dup", 6, 1, WatchedState(scope.serverId, scope.userId, MediaId("ep-6-dup"), WatchStatus.Watched)),
                episodeSummary("ep-6-dup", 6, 2, WatchedState(scope.serverId, scope.userId, MediaId("ep-6-dup"), WatchStatus.Watched)),
                episodeSummary("ep-7-1", 7, 1, WatchedState(scope.serverId, scope.userId, MediaId("ep-7-1"), WatchStatus.Watched)),
                episodeSummary("ep-7-2", 7, 2, null),
            ),
        )

        val userStates = mapOf(
            "ep-1-1" to userState("ep-1-1", WatchStatus.Watched.name),
            "ep-1-2" to userState("ep-1-2", WatchStatus.InProgress.name, playbackPositionMs = 30_000L),
            "s-2" to userState("s-2", WatchStatus.Unwatched.name, unplayedItemCount = 4L),
            "s-4" to userState("s-4", WatchStatus.Unwatched.name, unplayedItemCount = null),
            "s-6" to userState("s-6", WatchStatus.Unwatched.name, unplayedItemCount = 14L),
        )

        val overlaid = snapshots.applyEffectiveUserStates(scope, baseDetail, userStates)
        val byId = overlaid.seasons.associateBy { it.id.value }

        // S1: complete after overlay (1 Watched, 1 InProgress) -> 1
        assertEquals(1, byId.getValue("s-1").unplayedItemCount)
        // S2: incomplete -> row.unplayed_item_count (4)
        assertEquals(4, byId.getValue("s-2").unplayedItemCount)
        // S3: zero-episode season -> 0
        assertEquals(0, byId.getValue("s-3").unplayedItemCount)
        // S4: null episodeCount, row.unplayed_item_count is null -> falls back to season.unplayedItemCount (6)
        assertEquals(6, byId.getValue("s-4").unplayedItemCount)
        // S5: null seasonNumber, no row -> falls back to season.unplayedItemCount (8)
        assertEquals(8, byId.getValue("s-5").unplayedItemCount)
        // S6: duplicate episode IDs -> row.unplayed_item_count (14)
        assertEquals(14, byId.getValue("s-6").unplayedItemCount)
        // S7: null watchedState -> no row, falls back to season.unplayedItemCount (12)
        assertEquals(12, byId.getValue("s-7").unplayedItemCount)
    }

    @Test
    fun coversMembershipEpisodesPreservesAllEdgeCases() {
        val complete = syntheticSeriesDetail(seasonsCount = 3, episodesPerSeason = 4)
        assertTrue(complete.coversMembershipEpisodes(setOf(MediaId("ep-1-1"), MediaId("ep-3-4"))))
        assertTrue(complete.coversMembershipEpisodes(emptySet()))

        // Non-series
        assertFalse(complete.copy(type = MediaType.Movie).coversMembershipEpisodes(setOf(MediaId("ep-1-1"))))

        // Missing required ID
        assertFalse(complete.coversMembershipEpisodes(setOf(MediaId("ep-1-1"), MediaId("ep-missing"))))

        // Duplicate episode ID
        val withDuplicate = complete.copy(
            episodes = complete.episodes + complete.episodes.first(),
        )
        assertFalse(withDuplicate.coversMembershipEpisodes(setOf(MediaId("ep-1-1"))))

        // Duplicate episode ID that happens to preserve season count
        val dupMatchingCount = complete.copy(
            seasons = listOf(seasonSummary("s-1", 1, episodeCount = 2)),
            episodes = listOf(
                episodeSummary("ep-dup", 1, 1, null),
                episodeSummary("ep-dup", 1, 2, null),
            ),
        )
        assertFalse(dupMatchingCount.coversMembershipEpisodes(setOf(MediaId("ep-dup"))))

        // Incomplete season count
        val incompleteSeason = complete.copy(
            episodes = complete.episodes.dropLast(1),
        )
        assertFalse(incompleteSeason.coversMembershipEpisodes(setOf(MediaId("ep-1-1"))))

        // Null episodeCount, null seasonNumber, and episodeCount == 0
        val nullableAndZero = MediaDetail(
            ref = MediaRef(scope.serverId, MediaId("series-edge")),
            title = "Edge",
            type = MediaType.Series,
            seasons = listOf(
                seasonSummary("s-null-ec", 1, episodeCount = null),
                seasonSummary("s-null-sn", null, episodeCount = 5),
                seasonSummary("s-zero", 2, episodeCount = 0),
                seasonSummary("s-normal", 3, episodeCount = 1),
            ),
            episodes = listOf(
                episodeSummary("ep-orphan", null, 1, null),
                episodeSummary("ep-3-1", 3, 1, null),
            ),
        )
        assertTrue(nullableAndZero.coversMembershipEpisodes(setOf(MediaId("ep-orphan"), MediaId("ep-3-1"))))

        // Zero-episode season that unexpectedly has an episode fails
        val nonEmptyZeroSeason = nullableAndZero.copy(
            episodes = nullableAndZero.episodes + episodeSummary("ep-2-1", 2, 1, null),
        )
        assertFalse(nonEmptyZeroSeason.coversMembershipEpisodes(setOf(MediaId("ep-3-1"))))
    }

    @Test
    fun benchmarkSeriesDetailEpisodeIndexing50Seasons1000Episodes() {
        val snapshots = newSnapshots()
        // Warm up JIT thoroughly before measuring so all sizes reflect steady-state performance.
        val warmupDetail = syntheticSeriesDetail(50, 20)
        val warmupPayload = syntheticSeriesPayload(50, 20)
        val warmupStates = syntheticUserStates(50, 20)
        val warmupRequired = setOf(MediaId("ep-1-1"), MediaId("ep-25-10"), MediaId("ep-50-20"))
        repeat(500) {
            assertNotNull(warmupPayload.toDomain(scope, MediaId("series-bench"), warmupStates))
            snapshots.applyEffectiveUserStates(scope, warmupDetail, warmupStates)
            assertTrue(warmupDetail.coversMembershipEpisodes(warmupRequired))
        }

        val sizes = listOf(10 to 20, 50 to 20, 100 to 20)
        for ((seasonsCount, episodesPerSeason) in sizes) {
            val totalEpisodes = seasonsCount * episodesPerSeason
            val detail = syntheticSeriesDetail(seasonsCount, episodesPerSeason)
            val payload = syntheticSeriesPayload(seasonsCount, episodesPerSeason)
            val userStates = syntheticUserStates(seasonsCount, episodesPerSeason)
            val requiredIds = setOf(
                MediaId("ep-1-1"),
                MediaId("ep-${seasonsCount / 2}-${episodesPerSeason / 2}"),
                MediaId("ep-$seasonsCount-$episodesPerSeason"),
            )

            val iterations = 50
            val toDomainNs = measureMedianNs(iterations) {
                val decoded = assertNotNull(payload.toDomain(scope, MediaId("series-bench"), userStates))
                assertEquals(seasonsCount, decoded.seasons.size)
            }
            val overlayNs = measureMedianNs(iterations) {
                val overlaid = snapshots.applyEffectiveUserStates(scope, detail, userStates)
                assertEquals(seasonsCount, overlaid.seasons.size)
            }
            val membershipNs = measureMedianNs(iterations) {
                assertTrue(detail.coversMembershipEpisodes(requiredIds))
            }

            println(
                "BENCH_SHARED_DATA seasons=$seasonsCount episodes=$totalEpisodes " +
                    "toDomain_us=${toDomainNs / 1_000} " +
                    "applyEffectiveUserStates_us=${overlayNs / 1_000} " +
                    "coversMembershipEpisodes_us=${membershipNs / 1_000}",
            )
        }
    }

    private fun measureMedianNs(iterations: Int, block: () -> Unit): Long {
        val samples = LongArray(iterations)
        for (i in 0 until iterations) {
            val start = System.nanoTime()
            block()
            samples[i] = System.nanoTime() - start
        }
        samples.sort()
        return samples[iterations / 2]
    }

    private fun newSnapshots(): MediaCacheSnapshots {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(driver)
        val cache = YanamixCache(driver)
        val lifecycle = SqlCacheLifecycle(cache, EmptyCoroutineContext)
        return MediaCacheSnapshots(lifecycle, EmptyCoroutineContext)
    }

    private fun syntheticSeriesDetail(seasonsCount: Int, episodesPerSeason: Int): MediaDetail {
        val seasons = (1..seasonsCount).map { s ->
            seasonSummary("s-$s", s, episodeCount = episodesPerSeason, unplayedItemCount = episodesPerSeason)
        }
        val episodes = buildList(seasonsCount * episodesPerSeason) {
            for (s in 1..seasonsCount) {
                for (e in 1..episodesPerSeason) {
                    val id = "ep-$s-$e"
                    val status = when {
                        e % 3 == 0 -> WatchStatus.Watched
                        e % 3 == 1 -> WatchStatus.InProgress
                        else -> WatchStatus.Unwatched
                    }
                    add(
                        episodeSummary(
                            id = id,
                            seasonNumber = s,
                            episodeNumber = e,
                            watchedState = WatchedState(
                                serverId = scope.serverId,
                                userId = scope.userId,
                                mediaId = MediaId(id),
                                status = status,
                                position = if (status == WatchStatus.InProgress) {
                                    PlaybackPosition(10.minutes, 45.minutes)
                                } else {
                                    null
                                },
                                lastPlayedDate = Instant.fromEpochMilliseconds(1_700_000_000_000L),
                            ),
                        ),
                    )
                }
            }
        }
        return MediaDetail(
            ref = MediaRef(scope.serverId, MediaId("series-bench")),
            title = "Long Running Series",
            type = MediaType.Series,
            seasons = seasons,
            episodes = episodes,
        )
    }

    private fun syntheticSeriesPayload(seasonsCount: Int, episodesPerSeason: Int): CachedMediaDetailPayload =
        CachedMediaDetailPayload(
            title = "Long Running Series",
            type = MediaType.Series.name,
            seasons = (1..seasonsCount).map { s ->
                SeasonPayload(id = "s-$s", title = "Season $s", seasonNumber = s, episodeCount = episodesPerSeason)
            },
            episodes = buildList(seasonsCount * episodesPerSeason) {
                for (s in 1..seasonsCount) {
                    for (e in 1..episodesPerSeason) {
                        add(
                            EpisodePayload(
                                id = "ep-$s-$e",
                                title = "S${s}E$e",
                                seasonNumber = s,
                                episodeNumber = e,
                            ),
                        )
                    }
                }
            },
        )

    private fun syntheticUserStates(seasonsCount: Int, episodesPerSeason: Int): Map<String, CachedMediaUserState> =
        buildMap(1 + seasonsCount + seasonsCount * episodesPerSeason) {
            put("series-bench", userState("series-bench", WatchStatus.Unwatched.name))
            for (s in 1..seasonsCount) {
                put("s-$s", userState("s-$s", WatchStatus.Unwatched.name, unplayedItemCount = episodesPerSeason.toLong()))
                for (e in 1..episodesPerSeason) {
                    val id = "ep-$s-$e"
                    val status = when {
                        e % 3 == 0 -> WatchStatus.Watched.name
                        e % 3 == 1 -> WatchStatus.InProgress.name
                        else -> WatchStatus.Unwatched.name
                    }
                    put(id, userState(id, status, playbackPositionMs = if (e % 3 == 1) 600_000L else null))
                }
            }
        }

    private fun seasonSummary(
        id: String,
        seasonNumber: Int?,
        episodeCount: Int?,
        unplayedItemCount: Int? = null,
    ) = SeasonSummary(
        id = MediaId(id),
        title = "Season ${seasonNumber ?: "Special"}",
        seasonNumber = seasonNumber,
        episodeCount = episodeCount,
        unplayedItemCount = unplayedItemCount,
    )

    private fun episodeSummary(
        id: String,
        seasonNumber: Int?,
        episodeNumber: Int?,
        watchedState: WatchedState?,
    ) = EpisodeSummary(
        id = MediaId(id),
        title = "Episode $id",
        seasonNumber = seasonNumber,
        episodeNumber = episodeNumber,
        watchedState = watchedState,
    )

    private fun userState(
        mediaId: String,
        watchedStatus: String?,
        playbackPositionMs: Long? = null,
        isFavorite: Long? = 0L,
        unplayedItemCount: Long? = null,
    ) = CachedMediaUserState(
        server_id = scope.serverId.value,
        user_id = scope.userId.value,
        media_id = mediaId,
        watched_status = watchedStatus,
        playback_position_ms = playbackPositionMs,
        playback_duration_ms = if (playbackPositionMs != null) 2_700_000L else null,
        last_played_epoch_ms = null,
        is_favorite = isFavorite,
        unplayed_item_count = unplayedItemCount,
        cached_at_epoch_ms = 100L,
    )
}
