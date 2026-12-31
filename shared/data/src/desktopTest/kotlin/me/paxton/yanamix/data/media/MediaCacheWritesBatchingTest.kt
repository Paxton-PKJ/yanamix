package me.paxton.yanamix.data.media

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import java.lang.reflect.Proxy
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import me.paxton.yanamix.data.cache.CacheScope
import me.paxton.yanamix.data.cache.CachedImageOwnerKind
import me.paxton.yanamix.data.cache.ItemCacheSource
import me.paxton.yanamix.data.cache.MediaSummaryBatchSize
import me.paxton.yanamix.data.cache.SqlCacheLifecycle
import me.paxton.yanamix.data.cache.YanamixCache
import me.paxton.yanamix.data.cache.createDesktopCacheDriver
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.media.MediaImage
import me.paxton.yanamix.domain.media.MediaImageKind
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.playback.PlaybackPosition
import me.paxton.yanamix.domain.playback.WatchStatus
import me.paxton.yanamix.domain.playback.WatchedState
import me.paxton.yanamix.platform.api.logging.AppLogger

class MediaCacheWritesBatchingTest {

    @Test
    fun writeCachedItemsBrowseBatchesUserStateSelectsAboveBatchSize() = withDesktopCache("writes-batch-browse-") { cache, writes, recorder ->
        val count = MediaSummaryBatchSize * 2 + 1
        val items = (0 until count).map { index ->
            mediaItem("browse-$index", images = listOf(MediaImage("https://example.test/browse-$index.jpg", kind = MediaImageKind.Primary)))
        }
        val cacheKey = "browse:v9:${SCOPE.serverId.value}:${SCOPE.userId.value}:lib-1"

        recorder.reset()
        writes.writeCachedItems(
            scope = SCOPE,
            cacheKey = cacheKey,
            items = items,
            source = ItemCacheSource.Browse,
            responseReceivedAtEpochMs = 1_000L,
            replaceSnapshot = true,
        )

        recorder.assertWithinLegacyLimit("browse batch > 900")
        val expectedBatches = ceilDiv(count, MediaSummaryBatchSize)
        val userStateSelects = recorder.queriesMatching(USER_STATE_SELECT_SQL)
        assertEquals(
            expectedBatches,
            userStateSelects.size,
            "Expected $expectedBatches batched user-state prefetch queries, got ${userStateSelects.size}",
        )
        assertEquals(
            batchSizes(count).sorted(),
            userStateSelects.map { it.parameters - 2 }.sorted(),
        )
        assertEquals(
            count.toLong(),
            cache.cachedMediaUserStateQueries.countAll().executeAsOne(),
        )
    }

    @Test
    fun writeCachedItemsWatchHistoryBatchesUserStateSelectsAndImageDeletesAboveBatchSize() =
        withDesktopCache("writes-batch-wh-") { cache, writes, recorder ->
            val watchHistoryKey = "watch-history:v8:${SCOPE.serverId.value}:${SCOPE.userId.value}"
            val sharedCount = 1_200
            val retiredCount = 300
            val initialItems = (0 until sharedCount).map { i ->
                mediaItem(
                    id = "wh-shared-$i",
                    type = MediaType.Episode,
                    images = listOf(MediaImage("https://example.test/old-shared-$i.jpg", kind = MediaImageKind.Primary)),
                )
            } + (0 until retiredCount).map { i ->
                mediaItem(
                    id = "wh-retired-$i",
                    type = MediaType.Episode,
                    images = listOf(MediaImage("https://example.test/old-retired-$i.jpg", kind = MediaImageKind.Primary)),
                )
            }
            writes.writeCachedItems(
                scope = SCOPE,
                cacheKey = watchHistoryKey,
                items = initialItems,
                source = ItemCacheSource.WatchHistory,
                responseReceivedAtEpochMs = 1_000L,
                replaceSnapshot = true,
            )

            // 600 shared with new images + 600 new with images = 1,200 incoming with images;
            // 600 shared with empty images + 1 new with empty images = 601 incoming without images;
            // 300 retired -> M = 1,200 + 300 = 1,500 image delete targets across 1,801 incoming items.
            val incomingWithImages = (0 until 600).map { i ->
                mediaItem(
                    id = "wh-shared-$i",
                    type = MediaType.Episode,
                    images = listOf(MediaImage("https://example.test/new-shared-$i.jpg", kind = MediaImageKind.Primary)),
                )
            } + (0 until 600).map { i ->
                mediaItem(
                    id = "wh-new-$i",
                    type = MediaType.Episode,
                    images = listOf(MediaImage("https://example.test/new-$i.jpg", kind = MediaImageKind.Primary)),
                )
            }
            val incomingWithoutImages = (600 until sharedCount).map { i ->
                mediaItem(id = "wh-shared-$i", type = MediaType.Episode, images = emptyList())
            } + listOf(mediaItem(id = "wh-empty-new-0", type = MediaType.Episode, images = emptyList()))
            val incoming = incomingWithImages + incomingWithoutImages

            recorder.reset()
            writes.writeCachedItems(
                scope = SCOPE,
                cacheKey = watchHistoryKey,
                items = incoming,
                source = ItemCacheSource.WatchHistory,
                responseReceivedAtEpochMs = 2_000L,
                replaceSnapshot = true,
            )

            recorder.assertWithinLegacyLimit("watch history batch > 900")
            val expectedPrefetchBatches = ceilDiv(incoming.size, MediaSummaryBatchSize)
            val userStateSelects = recorder.queriesMatching(USER_STATE_SELECT_SQL)
            assertEquals(
                expectedPrefetchBatches,
                userStateSelects.size,
                "Expected $expectedPrefetchBatches batched user-state prefetch queries, got ${userStateSelects.size}",
            )
            assertEquals(
                batchSizes(incoming.size).sorted(),
                userStateSelects.map { it.parameters - 2 }.sorted(),
            )

            val expectedImageDeleteTargets = incomingWithImages.size + retiredCount
            val expectedImageDeleteBatches = ceilDiv(expectedImageDeleteTargets, MediaSummaryBatchSize)
            val imageDeletes = recorder.executesMatching(IMAGE_DELETE_BY_SOURCE_OWNERS_SQL)
            assertEquals(
                expectedImageDeleteBatches,
                imageDeletes.size,
                "Expected $expectedImageDeleteBatches batched WatchHistory image deletes, got ${imageDeletes.size}",
            )
            assertEquals(
                batchSizes(expectedImageDeleteTargets).sorted(),
                imageDeletes.map { it.parameters - 4 }.sorted(),
            )

            // Verify image replacement vs preservation vs retirement semantics.
            val replacedImages = cache.cachedMediaImageQueries.selectBySourceOwnerIds(
                SCOPE.serverId.value,
                SCOPE.userId.value,
                CachedImageOwnerKind.Media.name,
                watchHistoryKey,
                listOf("wh-shared-0"),
            ).executeAsList()
            assertEquals(listOf("https://example.test/new-shared-0.jpg"), replacedImages.map { it.url })

            val preservedImages = cache.cachedMediaImageQueries.selectBySourceOwnerIds(
                SCOPE.serverId.value,
                SCOPE.userId.value,
                CachedImageOwnerKind.Media.name,
                watchHistoryKey,
                listOf("wh-shared-600"),
            ).executeAsList()
            assertEquals(listOf("https://example.test/old-shared-600.jpg"), preservedImages.map { it.url })

            val retiredImages = cache.cachedMediaImageQueries.selectBySourceOwnerIds(
                SCOPE.serverId.value,
                SCOPE.userId.value,
                CachedImageOwnerKind.Media.name,
                watchHistoryKey,
                listOf("wh-retired-0"),
            ).executeAsList()
            assertTrue(retiredImages.isEmpty())
        }

    @Test
    fun writeCachedItemsMergesDuplicateMediaIdUserStateSequentially() =
        withDesktopCache("writes-dup-user-state-") { cache, writes, _ ->
            // Pre-seed one existing row with unplayed_item_count to ensure it survives duplicate merges.
            cache.cachedMediaUserStateQueries.insertOrReplace(
                server_id = SCOPE.serverId.value,
                user_id = SCOPE.userId.value,
                media_id = "dup-existing",
                watched_status = WatchStatus.Unwatched.name,
                playback_position_ms = null,
                playback_duration_ms = null,
                last_played_epoch_ms = null,
                is_favorite = 0L,
                unplayed_item_count = 7L,
                cached_at_epoch_ms = 1_000L,
            )

            val batch = listOf(
                mediaItem(
                    id = "dup-new",
                    isFavorite = true,
                    watchedState = WatchedState(
                        serverId = SCOPE.serverId,
                        userId = SCOPE.userId,
                        mediaId = MediaId("dup-new"),
                        status = WatchStatus.InProgress,
                        position = PlaybackPosition(position = 30.seconds, duration = 120.seconds),
                        lastPlayedDate = Instant.fromEpochMilliseconds(1_500L),
                    ),
                ),
                mediaItem(
                    id = "dup-new",
                    isFavorite = false,
                    watchedState = null,
                ),
                mediaItem(
                    id = "dup-existing",
                    isFavorite = true,
                    watchedState = WatchedState(
                        serverId = SCOPE.serverId,
                        userId = SCOPE.userId,
                        mediaId = MediaId("dup-existing"),
                        status = WatchStatus.Watched,
                        position = null,
                        lastPlayedDate = Instant.fromEpochMilliseconds(1_800L),
                    ),
                ),
                mediaItem(
                    id = "dup-existing",
                    isFavorite = false,
                    watchedState = null,
                ),
            )

            writes.writeCachedItems(
                scope = SCOPE,
                cacheKey = "browse:v9:${SCOPE.serverId.value}:${SCOPE.userId.value}:dup",
                items = batch,
                source = ItemCacheSource.Browse,
                responseReceivedAtEpochMs = 2_000L,
                replaceSnapshot = true,
            )

            val dupNew = cache.cachedMediaUserStateQueries
                .selectByMediaIds(SCOPE.serverId.value, SCOPE.userId.value, listOf("dup-new"))
                .executeAsOneOrNull()
            assertNotNull(dupNew)
            assertEquals(WatchStatus.InProgress.name, dupNew.watched_status)
            assertEquals(30_000L, dupNew.playback_position_ms)
            assertEquals(120_000L, dupNew.playback_duration_ms)
            assertEquals(1_500L, dupNew.last_played_epoch_ms)
            assertEquals(0L, dupNew.is_favorite)
            assertEquals(null, dupNew.unplayed_item_count)
            assertEquals(2_000L, dupNew.cached_at_epoch_ms)

            val dupExisting = cache.cachedMediaUserStateQueries
                .selectByMediaIds(SCOPE.serverId.value, SCOPE.userId.value, listOf("dup-existing"))
                .executeAsOneOrNull()
            assertNotNull(dupExisting)
            assertEquals(WatchStatus.Watched.name, dupExisting.watched_status)
            assertEquals(null, dupExisting.playback_position_ms)
            assertEquals(null, dupExisting.playback_duration_ms)
            assertEquals(1_800L, dupExisting.last_played_epoch_ms)
            assertEquals(0L, dupExisting.is_favorite)
            assertEquals(7L, dupExisting.unplayed_item_count)
            assertEquals(2_000L, dupExisting.cached_at_epoch_ms)
        }

    @Test
    fun writeCachedItemsWatchHistoryReplacesImagesUsingLastNonEmptyOccurrenceForDuplicateIds() =
        withDesktopCache("writes-dup-wh-images-") { cache, writes, recorder ->
            val watchHistoryKey = "watch-history:v8:${SCOPE.serverId.value}:${SCOPE.userId.value}"
            writes.writeCachedItems(
                scope = SCOPE,
                cacheKey = watchHistoryKey,
                items = listOf(
                    mediaItem(
                        id = "wh-dup",
                        type = MediaType.Episode,
                        images = listOf(MediaImage("https://example.test/old-banner.jpg", kind = MediaImageKind.Banner)),
                    ),
                    mediaItem(
                        id = "wh-keep",
                        type = MediaType.Episode,
                        images = listOf(MediaImage("https://example.test/keep-primary.jpg", kind = MediaImageKind.Primary)),
                    ),
                ),
                source = ItemCacheSource.WatchHistory,
                responseReceivedAtEpochMs = 1_000L,
                replaceSnapshot = true,
            )

            recorder.reset()
            writes.writeCachedItems(
                scope = SCOPE,
                cacheKey = watchHistoryKey,
                items = listOf(
                    mediaItem(
                        id = "wh-dup",
                        type = MediaType.Episode,
                        images = listOf(
                            MediaImage("https://example.test/p1.jpg", kind = MediaImageKind.Primary),
                            MediaImage("https://example.test/b1.jpg", kind = MediaImageKind.Backdrop),
                        ),
                    ),
                    mediaItem(
                        id = "wh-dup",
                        type = MediaType.Episode,
                        images = listOf(
                            MediaImage("https://example.test/p2.jpg", kind = MediaImageKind.Primary),
                            MediaImage("https://example.test/t2.jpg", kind = MediaImageKind.Thumbnail),
                        ),
                    ),
                    mediaItem(
                        id = "wh-dup",
                        type = MediaType.Episode,
                        images = emptyList(),
                    ),
                    mediaItem(
                        id = "wh-keep",
                        type = MediaType.Episode,
                        images = emptyList(),
                    ),
                ),
                source = ItemCacheSource.WatchHistory,
                responseReceivedAtEpochMs = 2_000L,
                replaceSnapshot = true,
            )

            val imageDeletes = recorder.executesMatching(IMAGE_DELETE_BY_SOURCE_OWNERS_SQL)
            assertEquals(1, imageDeletes.size)
            assertEquals(1, imageDeletes.single().parameters - 4)

            val dupImages = cache.cachedMediaImageQueries.selectBySourceOwnerIds(
                SCOPE.serverId.value,
                SCOPE.userId.value,
                CachedImageOwnerKind.Media.name,
                watchHistoryKey,
                listOf("wh-dup"),
            ).executeAsList().associate { it.kind to it.url }
            assertEquals(
                mapOf(
                    MediaImageKind.Primary.name to "https://example.test/p2.jpg",
                    MediaImageKind.Thumbnail.name to "https://example.test/t2.jpg",
                ),
                dupImages,
            )

            val keepImages = cache.cachedMediaImageQueries.selectBySourceOwnerIds(
                SCOPE.serverId.value,
                SCOPE.userId.value,
                CachedImageOwnerKind.Media.name,
                watchHistoryKey,
                listOf("wh-keep"),
            ).executeAsList().associate { it.kind to it.url }
            assertEquals(
                mapOf(MediaImageKind.Primary.name to "https://example.test/keep-primary.jpg"),
                keepImages,
            )
        }

    @Test
    fun writeCachedItemsProtectsNewerUserStateFromStaleResponseIncludingDuplicates() =
        withDesktopCache("writes-stale-") { cache, writes, _ ->
            cache.cachedMediaUserStateQueries.insertOrReplace(
                server_id = SCOPE.serverId.value,
                user_id = SCOPE.userId.value,
                media_id = "stale-confirmed",
                watched_status = WatchStatus.Watched.name,
                playback_position_ms = 42_000L,
                playback_duration_ms = 90_000L,
                last_played_epoch_ms = 4_900L,
                is_favorite = 1L,
                unplayed_item_count = 4L,
                cached_at_epoch_ms = 5_000L,
            )
            cache.cachedMediaUserStateQueries.insertOrReplace(
                server_id = SCOPE.serverId.value,
                user_id = SCOPE.userId.value,
                media_id = "stale-unknown-fav",
                watched_status = WatchStatus.InProgress.name,
                playback_position_ms = 15_000L,
                playback_duration_ms = 60_000L,
                last_played_epoch_ms = 4_500L,
                is_favorite = null,
                unplayed_item_count = 2L,
                cached_at_epoch_ms = 5_000L,
            )

            writes.writeCachedItems(
                scope = SCOPE,
                cacheKey = "browse:v9:${SCOPE.serverId.value}:${SCOPE.userId.value}:stale",
                items = listOf(
                    mediaItem(
                        id = "stale-confirmed",
                        isFavorite = false,
                        watchedState = WatchedState(
                            serverId = SCOPE.serverId,
                            userId = SCOPE.userId,
                            mediaId = MediaId("stale-confirmed"),
                            status = WatchStatus.Unwatched,
                        ),
                    ),
                    mediaItem(
                        id = "stale-confirmed",
                        isFavorite = false,
                        watchedState = WatchedState(
                            serverId = SCOPE.serverId,
                            userId = SCOPE.userId,
                            mediaId = MediaId("stale-confirmed"),
                            status = WatchStatus.InProgress,
                            position = PlaybackPosition(position = 10.seconds, duration = 60.seconds),
                        ),
                    ),
                    mediaItem(
                        id = "stale-unknown-fav",
                        isFavorite = true,
                        watchedState = WatchedState(
                            serverId = SCOPE.serverId,
                            userId = SCOPE.userId,
                            mediaId = MediaId("stale-unknown-fav"),
                            status = WatchStatus.Unwatched,
                        ),
                    ),
                    mediaItem(
                        id = "stale-unknown-fav",
                        isFavorite = false,
                        watchedState = WatchedState(
                            serverId = SCOPE.serverId,
                            userId = SCOPE.userId,
                            mediaId = MediaId("stale-unknown-fav"),
                            status = WatchStatus.Watched,
                        ),
                    ),
                ),
                source = ItemCacheSource.Browse,
                responseReceivedAtEpochMs = 2_000L,
                replaceSnapshot = true,
            )

            val confirmed = cache.cachedMediaUserStateQueries
                .selectByMediaIds(SCOPE.serverId.value, SCOPE.userId.value, listOf("stale-confirmed"))
                .executeAsOneOrNull()
            assertNotNull(confirmed)
            assertEquals(WatchStatus.Watched.name, confirmed.watched_status)
            assertEquals(42_000L, confirmed.playback_position_ms)
            assertEquals(90_000L, confirmed.playback_duration_ms)
            assertEquals(4_900L, confirmed.last_played_epoch_ms)
            assertEquals(1L, confirmed.is_favorite)
            assertEquals(4L, confirmed.unplayed_item_count)
            assertEquals(5_000L, confirmed.cached_at_epoch_ms)

            val unknownFav = cache.cachedMediaUserStateQueries
                .selectByMediaIds(SCOPE.serverId.value, SCOPE.userId.value, listOf("stale-unknown-fav"))
                .executeAsOneOrNull()
            assertNotNull(unknownFav)
            assertEquals(WatchStatus.InProgress.name, unknownFav.watched_status)
            assertEquals(15_000L, unknownFav.playback_position_ms)
            assertEquals(60_000L, unknownFav.playback_duration_ms)
            assertEquals(4_500L, unknownFav.last_played_epoch_ms)
            assertEquals(1L, unknownFav.is_favorite)
            assertEquals(2L, unknownFav.unplayed_item_count)
            assertEquals(5_000L, unknownFav.cached_at_epoch_ms)
        }

    @Test
    fun writeCachedItemsSkipsUserStatePrefetchAndImageDeletesForEmptyBatch() =
        withDesktopCache("writes-empty-") { _, writes, recorder ->
            recorder.reset()
            writes.writeCachedItems(
                scope = SCOPE,
                cacheKey = "browse:v9:${SCOPE.serverId.value}:${SCOPE.userId.value}:empty",
                items = emptyList(),
                source = ItemCacheSource.Browse,
                responseReceivedAtEpochMs = 1_000L,
                replaceSnapshot = true,
            )
            assertEquals(0, recorder.queriesMatching(USER_STATE_SELECT_SQL).size)
            assertEquals(0, recorder.executesMatching(IMAGE_DELETE_BY_SOURCE_OWNERS_SQL).size)

            recorder.reset()
            writes.writeCachedItems(
                scope = SCOPE,
                cacheKey = "watch-history:v8:${SCOPE.serverId.value}:${SCOPE.userId.value}:empty",
                items = emptyList(),
                source = ItemCacheSource.WatchHistory,
                responseReceivedAtEpochMs = 2_000L,
                replaceSnapshot = true,
            )
            assertEquals(0, recorder.queriesMatching(USER_STATE_SELECT_SQL).size)
            assertEquals(0, recorder.executesMatching(IMAGE_DELETE_BY_SOURCE_OWNERS_SQL).size)
        }

    private fun withDesktopCache(
        prefix: String,
        block: (YanamixCache, MediaCacheWrites, StatementRecorder) -> Unit,
    ) {
        val directory = Files.createTempDirectory(prefix)
        var driver: SqlDriver? = null
        try {
            driver = createDesktopCacheDriver(directory.toString(), silentLogger())
            val recorder = StatementRecorder()
            val wrapped = recorder.wrap(driver)
            val cache = YanamixCache(wrapped)
            val writes = newWrites(cache, wrapped)
            block(cache, writes, recorder)
        } finally {
            driver?.close()
            Files.walk(directory).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach(Files::delete) }
        }
    }

    private fun newWrites(cache: YanamixCache, driver: SqlDriver): MediaCacheWrites {
        val sqlCacheLifecycle = SqlCacheLifecycle(cache)
        val commits = MediaCacheCommitPipeline(
            sqlCacheLifecycle = sqlCacheLifecycle,
            inFlightCoordinator = CacheInFlightCoordinator(),
            monotonicClock = ::currentMonotonicNanos,
            logger = null,
            readSession = { null },
        )
        return MediaCacheWrites(
            sqlCacheLifecycle = sqlCacheLifecycle,
            sharedScopeMediaGc = SharedScopeMediaGc(driver),
            clock = { 10_000L },
            logger = null,
            commits = commits,
            readSession = { null },
        )
    }

    private fun mediaItem(
        id: String,
        type: MediaType = MediaType.Movie,
        images: List<MediaImage> = emptyList(),
        isFavorite: Boolean = false,
        watchedState: WatchedState? = null,
    ): MediaItem = MediaItem(
        ref = MediaRef(SCOPE.serverId, MediaId(id)),
        title = "Item $id",
        type = type,
        libraryId = LIBRARY_ID,
        images = images,
        isFavorite = isFavorite,
        watchedState = watchedState,
    )

    private fun silentLogger(): AppLogger =
        Proxy.newProxyInstance(AppLogger::class.java.classLoader, arrayOf(AppLogger::class.java)) { _, _, _ -> null } as AppLogger

    private fun ceilDiv(a: Int, b: Int): Int = (a + b - 1) / b

    private fun batchSizes(count: Int): List<Int> = (0 until count).chunked(MediaSummaryBatchSize).map { it.size }

    private data class RecordedStatement(val sql: String, val parameters: Int, val isQuery: Boolean)

    private class StatementRecorder {
        val statements = CopyOnWriteArrayList<RecordedStatement>()

        fun reset() = statements.clear()

        fun queriesMatching(marker: String): List<RecordedStatement> =
            statements.filter { it.isQuery && marker in it.sql.normalized() }

        fun executesMatching(marker: String): List<RecordedStatement> =
            statements.filter { !it.isQuery && marker in it.sql.normalized() }

        fun assertWithinLegacyLimit(stage: String) {
            val oversized = statements.filter { it.parameters > LEGACY_ANDROID_VARIABLE_LIMIT }
            assertTrue(
                oversized.isEmpty(),
                "$stage: ${oversized.size} statements bind more than $LEGACY_ANDROID_VARIABLE_LIMIT parameters, e.g. " +
                    oversized.take(3).joinToString { "${it.parameters} -> ${it.sql.normalized().take(120)}" },
            )
        }

        fun wrap(delegate: SqlDriver): SqlDriver = object : SqlDriver by delegate {
            override fun execute(
                identifier: Int?,
                sql: String,
                parameters: Int,
                binders: (SqlPreparedStatement.() -> Unit)?,
            ): QueryResult<Long> {
                statements += RecordedStatement(sql, parameters, isQuery = false)
                return delegate.execute(identifier, sql, parameters, binders)
            }

            override fun <R> executeQuery(
                identifier: Int?,
                sql: String,
                mapper: (SqlCursor) -> QueryResult<R>,
                parameters: Int,
                binders: (SqlPreparedStatement.() -> Unit)?,
            ): QueryResult<R> {
                statements += RecordedStatement(sql, parameters, isQuery = true)
                return delegate.executeQuery(identifier, sql, mapper, parameters, binders)
            }
        }
    }

    private companion object {
        const val LEGACY_ANDROID_VARIABLE_LIMIT = 999
        const val USER_STATE_SELECT_SQL = "FROM CachedMediaUserState WHERE server_id = ? AND user_id = ? AND media_id IN"
        const val IMAGE_DELETE_BY_SOURCE_OWNERS_SQL =
            "DELETE FROM CachedMediaImage WHERE server_id = ? AND user_id = ? AND owner_kind = ? AND source_key = ? AND owner_id IN"
        val SCOPE = CacheScope(ServerId("batch-server"), UserId("batch-user"))
        val LIBRARY_ID = LibraryId("batch-lib")
    }
}

private fun String.normalized(): String = trim().replace(Regex("\\s+"), " ")
