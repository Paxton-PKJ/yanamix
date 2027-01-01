package me.paxton.yanamix.data.cache

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Instant
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.playback.WatchStatus

class MediaMembershipStoreTest {
    private fun createCache(): Pair<JdbcSqliteDriver, YanamixCache> {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also(YanamixCache.Schema::create)
        return driver to YanamixCache(driver)
    }

    private fun seedMedia(
        cache: YanamixCache,
        scope: CacheScope,
        mediaId: String,
        type: MediaType,
        isFavorite: Long,
        playbackPositionMs: Long? = null,
        watchedStatus: String? = null,
        cachedAtEpochMs: Long = 100L,
        localIntent: Boolean = false,
    ) {
        cache.cachedMediaItemQueries.insertOrReplaceProjected(
            server_id = scope.serverId.value,
            user_id = scope.userId.value,
            media_id = mediaId,
            title = mediaId,
            type = type.name,
            library_id = null,
            overview = null,
            runtime_ms = null,
            production_year = null,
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
            aggregate_version = 1L,
            projected_commit_id = 1L,
            cached_at_epoch_ms = cachedAtEpochMs,
        )
        cache.cachedMediaUserStateQueries.insertOrReplace(
            server_id = scope.serverId.value,
            user_id = scope.userId.value,
            media_id = mediaId,
            watched_status = watchedStatus,
            playback_position_ms = playbackPositionMs,
            playback_duration_ms = playbackPositionMs?.let { it + 60_000L },
            last_played_epoch_ms = null,
            is_favorite = isFavorite,
            unplayed_item_count = null,
            cached_at_epoch_ms = cachedAtEpochMs,
        )
        if (localIntent) {
            cache.cachedMediaLibraryMembershipQueries.insertOrReplaceLocal(
                scope.serverId.value,
                scope.userId.value,
                mediaId,
            )
        } else {
            cache.cachedMediaLibraryMembershipQueries.insertOrIgnore(
                scope.serverId.value,
                scope.userId.value,
                mediaId,
            )
        }
    }

    @Test
    fun upsertsMembersAndRoundTripsSyncWatermark() {
        val (driver, cache) = createCache()
        val store = MediaMembershipStore(cache)
        val serverId = ServerId("server-1")
        val userId = UserId("user-1")

        // P5p.2（ADR-0069 §4.10）：同步拉完整清单，成员替换语义；重复 id 去重。
        store.replaceMembersAndWatermark(
            serverId,
            userId,
            listOf(MediaId("m-1"), MediaId("m-1"), MediaId("m-2")),
            MediaSyncWatermark(null),
            lastRefreshEpochMs = 1L,
        )
        assertEquals(
            listOf(MediaId("m-1"), MediaId("m-2")),
            store.allMediaIds(serverId, userId),
        )

        // P7.5：水位双列合并为单值（ADR-0069 §4.10 v1.37）。
        val watermark = MediaSyncWatermark(MembershipSyncWatermark(Instant.parse("2026-08-30T07:30:50Z")))
        store.writeWatermark(serverId, userId, watermark)
        assertEquals(watermark, store.watermark(serverId, userId))
        driver.close()
    }

    @Test
    fun reconcileSingleListRefreshAdmitsReturnedReleasesLocalIntentAndScopesAbsentClearingByType() {
        val (driver, cache) = createCache()
        try {
            val store = MediaMembershipStore(cache)
            val scope = CacheScope(ServerId("server-1"), UserId("user-1"))
            val watermark = MediaSyncWatermark(MembershipSyncWatermark(Instant.parse("2026-08-30T07:30:50Z")))
            store.replaceMembersAndWatermark(scope.serverId, scope.userId, emptyList(), watermark, lastRefreshEpochMs = 100L)

            seedMedia(cache, scope, "movie-kept-local", MediaType.Movie, isFavorite = 1L, cachedAtEpochMs = 100L, localIntent = true)
            seedMedia(cache, scope, "movie-removed-only-fav", MediaType.Movie, isFavorite = 1L, cachedAtEpochMs = 100L)
            seedMedia(
                cache,
                scope,
                "movie-removed-still-resumable",
                MediaType.Movie,
                isFavorite = 1L,
                playbackPositionMs = 30_000L,
                watchedStatus = WatchStatus.InProgress.name,
                cachedAtEpochMs = 100L,
            )
            seedMedia(cache, scope, "movie-newer-confirm", MediaType.Movie, isFavorite = 1L, cachedAtEpochMs = 500L)
            seedMedia(cache, scope, "movie-local-unobserved", MediaType.Movie, isFavorite = 1L, cachedAtEpochMs = 100L, localIntent = true)
            seedMedia(cache, scope, "series-other-tab", MediaType.Series, isFavorite = 1L, cachedAtEpochMs = 100L)

            cache.transaction {
                store.reconcileSingleListRefresh(
                    scope = scope,
                    kind = MembershipListKind.Favorites,
                    returnedMediaIds = listOf(MediaId("movie-kept-local"), MediaId("movie-added-remote")),
                    reconcileAbsent = true,
                    mediaTypes = setOf(MediaType.Movie),
                    responseReceivedAtEpochMs = 300L,
                )
            }

            // Returned items admitted; observed local_intent released; unobserved local_intent kept.
            assertEquals(
                setOf(
                    MediaId("movie-added-remote"),
                    MediaId("movie-kept-local"),
                    MediaId("movie-local-unobserved"),
                    MediaId("movie-newer-confirm"),
                    MediaId("movie-removed-still-resumable"),
                    MediaId("series-other-tab"),
                ),
                store.allMediaIds(scope.serverId, scope.userId).toSet(),
            )
            assertEquals(
                listOf("movie-local-unobserved"),
                cache.cachedMediaLibraryMembershipQueries.selectLocallyOwnedMediaIds(
                    scope.serverId.value,
                    scope.userId.value,
                ).executeAsList(),
            )

            // Absent remote-only movie cleared and retired; resumable movie cleared from favorites only;
            // newer confirmation and other media type untouched.
            val states = cache.cachedMediaUserStateQueries.selectByMediaIds(
                scope.serverId.value,
                scope.userId.value,
                listOf(
                    "movie-removed-only-fav",
                    "movie-removed-still-resumable",
                    "movie-newer-confirm",
                    "series-other-tab",
                ),
            ).executeAsList().associateBy { it.media_id }
            assertEquals(0L, states.getValue("movie-removed-only-fav").is_favorite)
            assertEquals(0L, states.getValue("movie-removed-still-resumable").is_favorite)
            assertEquals(30_000L, states.getValue("movie-removed-still-resumable").playback_position_ms)
            assertEquals(1L, states.getValue("movie-newer-confirm").is_favorite)
            assertEquals(1L, states.getValue("series-other-tab").is_favorite)

            // Initialized watermark advances lastRefreshEpochMs without losing watermark.
            val updatedState = store.state(scope.serverId, scope.userId)
            assertEquals(watermark, updatedState.watermark)
            assertEquals(300L, updatedState.lastRefreshEpochMs)
        } finally {
            driver.close()
        }
    }

    @Test
    fun reconcileSingleListRefreshSkipsAbsentClearingWhenIncompleteAndNeverInitializesScope() {
        val (driver, cache) = createCache()
        try {
            val store = MediaMembershipStore(cache)
            val scope = CacheScope(ServerId("server-1"), UserId("user-1"))
            seedMedia(
                cache,
                scope,
                "movie-resumable",
                MediaType.Movie,
                isFavorite = 0L,
                playbackPositionMs = 45_000L,
                watchedStatus = WatchStatus.InProgress.name,
                cachedAtEpochMs = 100L,
            )

            cache.transaction {
                store.reconcileSingleListRefresh(
                    scope = scope,
                    kind = MembershipListKind.WatchHistory,
                    returnedMediaIds = listOf(MediaId("movie-new-resume")),
                    reconcileAbsent = false,
                    mediaTypes = setOf(MediaType.Movie),
                    responseReceivedAtEpochMs = 400L,
                )
            }

            // Returned item admitted, absent resumable untouched, scope remains uninitialized.
            assertEquals(
                setOf(MediaId("movie-resumable"), MediaId("movie-new-resume")),
                store.allMediaIds(scope.serverId, scope.userId).toSet(),
            )
            val state = cache.cachedMediaUserStateQueries.selectByMediaIds(
                scope.serverId.value,
                scope.userId.value,
                listOf("movie-resumable"),
            ).executeAsOne()
            assertEquals(45_000L, state.playback_position_ms)
            assertEquals(WatchStatus.InProgress.name, state.watched_status)
            assertNull(store.watermark(scope.serverId, scope.userId).watermark)
            assertNull(store.state(scope.serverId, scope.userId).lastRefreshEpochMs)

            // Even a complete single-list refresh must not initialize an uninitialized scope.
            cache.transaction {
                store.reconcileSingleListRefresh(
                    scope = scope,
                    kind = MembershipListKind.WatchHistory,
                    returnedMediaIds = emptyList(),
                    reconcileAbsent = true,
                    mediaTypes = setOf(MediaType.Movie),
                    responseReceivedAtEpochMs = 500L,
                )
            }
            assertNull(store.watermark(scope.serverId, scope.userId).watermark)
            assertNull(store.state(scope.serverId, scope.userId).lastRefreshEpochMs)
        } finally {
            driver.close()
        }
    }

    @Test
    fun reconcileSingleListRefreshPreservesRemoteMemberWithActivePendingOperation() {
        val (driver, cache) = createCache()
        try {
            val store = MediaMembershipStore(cache)
            val scope = CacheScope(ServerId("server-1"), UserId("user-1"))
            val watermark = MediaSyncWatermark(MembershipSyncWatermark(Instant.parse("2026-08-30T07:30:50Z")))
            store.replaceMembersAndWatermark(scope.serverId, scope.userId, emptyList(), watermark, lastRefreshEpochMs = 100L)
            seedMedia(cache, scope, "movie-pending", MediaType.Movie, isFavorite = 1L, cachedAtEpochMs = 100L, localIntent = false)
            cache.pendingOperationQueries.insert(
                server_id = scope.serverId.value,
                user_id = scope.userId.value,
                entity_id = "movie-pending",
                op_kind = "SetFavorite",
                payload = "true",
                coalesce_key = "SetFavorite:movie-pending",
                created_at_epoch_ms = 200L,
                updated_at_epoch_ms = 200L,
            )

            cache.transaction {
                store.reconcileSingleListRefresh(
                    scope = scope,
                    kind = MembershipListKind.Favorites,
                    returnedMediaIds = emptyList(),
                    reconcileAbsent = true,
                    mediaTypes = emptySet(),
                    responseReceivedAtEpochMs = 300L,
                )
            }

            assertEquals(listOf(MediaId("movie-pending")), store.allMediaIds(scope.serverId, scope.userId))
        } finally {
            driver.close()
        }
    }
}
