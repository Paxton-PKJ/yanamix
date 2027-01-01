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
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import me.paxton.yanamix.data.cache.CacheScope
import me.paxton.yanamix.data.cache.CachedImageOwnerKind
import me.paxton.yanamix.data.cache.CachedMediaDetailPayload
import me.paxton.yanamix.data.cache.CachedPersonDetailPayload
import me.paxton.yanamix.data.cache.ItemCacheSource
import me.paxton.yanamix.data.cache.SqlCacheLifecycle
import me.paxton.yanamix.data.cache.YanamixCache
import me.paxton.yanamix.data.cache.cachedMediaJson
import me.paxton.yanamix.data.cache.createDesktopCacheDriver
import me.paxton.yanamix.data.cache.toPayload
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PersonId
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.media.EpisodeSummary
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaImage
import me.paxton.yanamix.domain.media.MediaImageKind
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.PersonDetail
import me.paxton.yanamix.domain.media.SeasonSummary
import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.datasource.api.DatasourceAuthState
import me.paxton.yanamix.datasource.api.DatasourceUser
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext

class MediaCacheDetailRefIndexTest {

    @Test
    fun writeCachedItemsWithFiftySeriesDetailsExecutesZeroFullDetailReadsAndConstantGcSql() {
        val gcCountForOneSeries = measureGcStatementCountAndAssertNoFullDetailSelect(seriesCount = 1, episodesPerSeries = 100)
        val gcCountForFiftySeries = measureGcStatementCountAndAssertNoFullDetailSelect(seriesCount = 50, episodesPerSeries = 100)

        assertEquals(
            EXPECTED_CONSTANT_GC_STATEMENTS,
            gcCountForOneSeries,
            "SharedScopeMediaGc must execute a constant number of SQL statements for 1 cached series",
        )
        assertEquals(
            EXPECTED_CONSTANT_GC_STATEMENTS,
            gcCountForFiftySeries,
            "SharedScopeMediaGc must execute the exact same constant number of SQL statements for 50 cached series (5,000+ protected IDs)",
        )
    }

    private fun measureGcStatementCountAndAssertNoFullDetailSelect(seriesCount: Int, episodesPerSeries: Int): Int {
        val directory = Files.createTempDirectory("detail-ref-reg-")
        var driver: SqlDriver? = null
        try {
            driver = createDesktopCacheDriver(directory.toString(), silentLogger())
            val measured = MeasuringDriver(driver)
            val cache = YanamixCache(measured)
            val writes = newWrites(cache, measured)

            cache.transaction {
                for (s in 0 until seriesCount) {
                    val detail = seriesDetail(s, episodesPerSeries)
                    val payload = cachedMediaJson.encodeToString(detail.toPayload())
                    writes.writeCachedDetailRows(SCOPE, detail.ref, detail, payload, 1_000L + s)
                }
            }

            // Seed a protected episode and an unreferenced garbage item to verify GC protection works end-to-end.
            val protectedEpisodeId = "series-0-ep-0"
            val garbageId = "unreferenced-garbage"
            val browseKey = "browse:v8:${SCOPE.serverId.value}:${SCOPE.userId.value}:lib-1"
            writes.writeCachedItems(
                scope = SCOPE,
                cacheKey = browseKey,
                items = listOf(mediaItem(protectedEpisodeId, MediaType.Episode), mediaItem(garbageId, MediaType.Movie)),
                source = ItemCacheSource.Browse,
                responseReceivedAtEpochMs = 2_000L,
                replaceSnapshot = true,
            )

            // Now refresh Browse with a completely different item so both protectedEpisodeId and garbageId leave the snapshot.
            measured.reset()
            val timing = CacheCommitTiming.begin(
                nanoTime = ::currentMonotonicNanos,
                path = CommitWritePath.Items,
                kindName = "browse",
                intentName = "regression",
            )
            writes.writeCachedItems(
                scope = SCOPE,
                cacheKey = browseKey,
                items = listOf(mediaItem("browse-current", MediaType.Movie)),
                source = ItemCacheSource.Browse,
                responseReceivedAtEpochMs = 3_000L,
                replaceSnapshot = true,
                timing = timing,
            )

            val snapshot = timing.snapshot(CommitAttemptOutcome.Completed, null)
            assertFalse(snapshot.measurementInvalid, "Timing invalid: ${snapshot.invalidReason}")
            val expectedProtectedIds = seriesCount.toLong() * (1L + 1L + episodesPerSeries.toLong())
            assertEquals(
                expectedProtectedIds,
                snapshot.sizes[LogContext.CACHE_TIMING_DETAIL_PROTECTED_MEDIA_IDS_SIZE],
                "CacheCommitTiming must record exact detail_protected_media_ids_size",
            )

            val fullDetailSelects = measured.queries.filter { sql ->
                val normalized = sql.normalized()
                CACHED_MEDIA_DETAIL_SELECT_REGEX.containsMatchIn(normalized) &&
                    !normalized.contains("NOT EXISTS")
            }
            assertTrue(
                fullDetailSelects.isEmpty(),
                "writeCachedItems must execute zero full-scope CachedMediaDetail SELECT queries, found: $fullDetailSelects",
            )

            assertTrue(
                measured.executes.none { it.contains("YanamixScopeGcRoots") },
                "writeCachedItems must use candidate-scoped GC without TEMP YanamixScopeGcRoots: ${measured.executes}",
            )
            val candidateGcDeletes = measured.executes.filter { sql ->
                val normalized = sql.normalized()
                normalized.startsWith("DELETE FROM CachedMediaItemContribution WHERE server_id = ? AND user_id = ? AND media_id IN (") ||
                    normalized.startsWith("DELETE FROM CachedMediaUserState WHERE server_id = ? AND user_id = ? AND media_id IN (")
            }
            val candidateRootChecks = measured.queries.filter { sql ->
                val normalized = sql.normalized()
                (normalized.contains("FROM CachedQueryResult WHERE server_id = ? AND user_id = ? AND media_id IN (") ||
                    normalized.contains("FROM CachedMediaLibraryMembership WHERE server_id = ? AND user_id = ? AND media_id IN (") ||
                    normalized.contains("FROM PendingOperation WHERE server_id = ? AND user_id = ? AND state IN ('Pending', 'InFlight') AND entity_id IN (") ||
                    normalized.contains("FROM CachedMediaDetailRef WHERE server_id = ? AND user_id = ? AND payload_version = ? AND ref_media_id IN (") ||
                    normalized.contains("FROM CachedPersonDetailRef WHERE server_id = ? AND user_id = ? AND payload_version = ? AND ref_kind IN ('Movie', 'Series') AND ref_media_id IN ("))
            }
            assertEquals(2, candidateGcDeletes.size, "Expected 2 candidate-scoped contribution/user-state DELETEs: $candidateGcDeletes")
            assertEquals(5, candidateRootChecks.size, "Expected 5 candidate-scoped root checks: $candidateRootChecks")

            // Verify GC protected the episode from the cached series detail and deleted the unreferenced garbage item.
            val remainingIds = cache.cachedMediaItemQueries
                .selectByIds(SCOPE.serverId.value, SCOPE.userId.value, listOf(protectedEpisodeId, garbageId, "browse-current"))
                .executeAsList()
                .map { it.media_id }
                .toSet()
            assertEquals(setOf(protectedEpisodeId, "browse-current"), remainingIds)

            return candidateRootChecks.size + candidateGcDeletes.size
        } finally {
            driver?.close()
            Files.walk(directory).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach(Files::delete) }
        }
    }

    @Test
    fun materializeEpisodeSummaryFromCachedSeriesDecodesOnlyMatchingSeriesViaRefIndex() {
        val directory = Files.createTempDirectory("detail-ref-materialize-")
        var driver: SqlDriver? = null
        try {
            driver = createDesktopCacheDriver(directory.toString(), silentLogger())
            val measured = MeasuringDriver(driver)
            val cache = YanamixCache(measured)
            val writes = newWrites(cache, measured)

            cache.transaction {
                for (s in 0 until 20) {
                    val detail = seriesDetail(s, episodesPerSeries = 10)
                    val payload = cachedMediaJson.encodeToString(detail.toPayload())
                    writes.writeCachedDetailRows(SCOPE, detail.ref, detail, payload, 1_000L + s)
                }
            }

            measured.reset()
            val targetEpisodeId = MediaId("series-13-ep-7")
            val materialized = cache.transactionWithResult {
                writes.materializeEpisodeSummaryFromCachedSeries(SCOPE, targetEpisodeId)
            }
            assertTrue(materialized, "Expected episode summary to materialize from cached series #13")

            val detailSelects = measured.queries.filter { sql ->
                val normalized = sql.normalized()
                CACHED_MEDIA_DETAIL_SELECT_REGEX.containsMatchIn(normalized) &&
                    !normalized.contains("NOT EXISTS")
            }
            assertEquals(
                1,
                detailSelects.size,
                "Expected exactly one point lookup on CachedMediaDetail for the matching series, got: $detailSelects",
            )
            assertTrue(
                detailSelects.single().normalized().contains("media_id = ?"),
                "Lookup must be keyed by media_id, got: ${detailSelects.single()}",
            )

            val row = cache.cachedMediaItemQueries
                .selectByIds(SCOPE.serverId.value, SCOPE.userId.value, listOf(targetEpisodeId.value))
                .executeAsOneOrNull()
            assertEquals("Episode 7 of Series 13", row?.title)
            assertEquals("series-13", row?.series_id)
        } finally {
            driver?.close()
            Files.walk(directory).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach(Files::delete) }
        }
    }

    @Test
    fun materializeSummaryFromCachedDetailMaterializesSelfViaPrimaryKeyLookupAndPreservesUserState() {
        val directory = Files.createTempDirectory("detail-ref-materialize-self-")
        var driver: SqlDriver? = null
        try {
            driver = createDesktopCacheDriver(directory.toString(), silentLogger())
            val measured = MeasuringDriver(driver)
            val cache = YanamixCache(measured)
            val writes = newWrites(cache, measured)

            val movieId = MediaId("movie-self-1")
            val movieDetail = MediaDetail(
                ref = MediaRef(SCOPE.serverId, movieId),
                title = "Detail-Only Movie",
                type = MediaType.Movie,
                libraryId = LIBRARY_ID,
                overview = "Movie overview",
                runtime = 118.minutes,
                productionYear = 2024,
                contentRating = "PG-13",
                communityRating = 8.4,
                genres = listOf("Sci-Fi", "Drama"),
                images = listOf(MediaImage("https://example.test/movie-self-1.jpg", kind = MediaImageKind.Primary)),
                isFavorite = false,
            )
            cache.transaction {
                for (s in 0 until 20) {
                    val detail = seriesDetail(s, episodesPerSeries = 5)
                    writes.writeCachedDetailRows(
                        SCOPE,
                        detail.ref,
                        detail,
                        cachedMediaJson.encodeToString(detail.toPayload()),
                        1_000L + s,
                    )
                }
                writes.writeCachedDetailRows(
                    SCOPE,
                    movieDetail.ref,
                    movieDetail,
                    cachedMediaJson.encodeToString(movieDetail.toPayload()),
                    2_000L,
                )
                cache.cachedMediaUserStateQueries.insertOrReplace(
                    server_id = SCOPE.serverId.value,
                    user_id = SCOPE.userId.value,
                    media_id = movieId.value,
                    watched_status = "InProgress",
                    playback_position_ms = 12_000L,
                    playback_duration_ms = 90_000L,
                    last_played_epoch_ms = 2_500L,
                    is_favorite = 0L,
                    unplayed_item_count = 3L,
                    cached_at_epoch_ms = 2_500L,
                )
            }

            measured.reset()
            val materialized = cache.transactionWithResult {
                writes.materializeSummaryFromCachedDetail(SCOPE, movieId)
            }
            assertTrue(materialized, "Expected Self movie detail to materialize summary")

            val detailSelects = measured.queries.filter { sql ->
                val normalized = sql.normalized()
                CACHED_MEDIA_DETAIL_SELECT_REGEX.containsMatchIn(normalized) &&
                    !normalized.contains("NOT EXISTS")
            }
            assertEquals(1, detailSelects.size, "Expected single PK lookup on CachedMediaDetail, got: $detailSelects")
            assertTrue(detailSelects.single().normalized().contains("media_id = ?"))

            val row = cache.cachedMediaItemQueries
                .selectByIds(SCOPE.serverId.value, SCOPE.userId.value, listOf(movieId.value))
                .executeAsOneOrNull()
            assertEquals("Detail-Only Movie", row?.title)
            assertEquals(MediaType.Movie.name, row?.type)
            assertEquals("Movie overview", row?.overview)
            assertEquals(2024L, row?.production_year)
            assertEquals(8.4, row?.community_rating)
            assertEquals("PG-13", row?.content_rating)

            val userState = cache.cachedMediaUserStateQueries
                .selectByMediaIds(SCOPE.serverId.value, SCOPE.userId.value, listOf(movieId.value))
                .executeAsOneOrNull()
            assertEquals("InProgress", userState?.watched_status)
            assertEquals(12_000L, userState?.playback_position_ms)
            assertEquals(90_000L, userState?.playback_duration_ms)
            assertEquals(3L, userState?.unplayed_item_count)
            assertEquals(0L, userState?.is_favorite)
        } finally {
            driver?.close()
            Files.walk(directory).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach(Files::delete) }
        }
    }

    @Test
    fun materializeSummaryFromCachedDetailMaterializesSeasonViaRefIndexAndPreservesUserState() {
        val directory = Files.createTempDirectory("detail-ref-materialize-season-")
        var driver: SqlDriver? = null
        try {
            driver = createDesktopCacheDriver(directory.toString(), silentLogger())
            val measured = MeasuringDriver(driver)
            val cache = YanamixCache(measured)
            val writes = newWrites(cache, measured)

            cache.transaction {
                for (s in 0 until 20) {
                    val detail = seriesDetail(s, episodesPerSeries = 5)
                    writes.writeCachedDetailRows(
                        SCOPE,
                        detail.ref,
                        detail,
                        cachedMediaJson.encodeToString(detail.toPayload()),
                        1_000L + s,
                    )
                }
            }

            measured.reset()
            val targetSeasonId = MediaId("series-13-season-1")
            val materialized = cache.transactionWithResult {
                writes.materializeSummaryFromCachedDetail(SCOPE, targetSeasonId)
            }
            assertTrue(materialized, "Expected season summary to materialize from cached series #13")

            val detailSelects = measured.queries.filter { sql ->
                val normalized = sql.normalized()
                CACHED_MEDIA_DETAIL_SELECT_REGEX.containsMatchIn(normalized) &&
                    !normalized.contains("NOT EXISTS")
            }
            assertTrue(
                detailSelects.all { it.normalized().contains("media_id = ?") },
                "All CachedMediaDetail lookups must be keyed by media_id, got: $detailSelects",
            )

            val row = cache.cachedMediaItemQueries
                .selectByIds(SCOPE.serverId.value, SCOPE.userId.value, listOf(targetSeasonId.value))
                .executeAsOneOrNull()
            assertEquals("Season 1", row?.title)
            assertEquals(MediaType.Season.name, row?.type)
            assertEquals("series-13", row?.series_id)
            assertEquals("Series 13", row?.series_title)
            assertEquals(1L, row?.season_number)
            assertEquals(5L, row?.episode_count)
            assertEquals(8.2, row?.community_rating)

            val userState = cache.cachedMediaUserStateQueries
                .selectByMediaIds(SCOPE.serverId.value, SCOPE.userId.value, listOf(targetSeasonId.value))
                .executeAsOneOrNull()
            assertEquals(4L, userState?.unplayed_item_count)
            assertEquals(0L, userState?.is_favorite)
        } finally {
            driver?.close()
            Files.walk(directory).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach(Files::delete) }
        }
    }

    @Test
    fun materializeSummaryFromCachedDetailSkipsInvalidVersionCorruptJsonUnknownTypeAndBlankTitle() {
        val directory = Files.createTempDirectory("detail-ref-materialize-edge-")
        var driver: SqlDriver? = null
        try {
            driver = createDesktopCacheDriver(directory.toString(), silentLogger())
            val cache = YanamixCache(driver)
            val writes = newWrites(cache, driver)

            val validMoviePayload = cachedMediaJson.encodeToString(
                MediaDetail(
                    ref = MediaRef(SCOPE.serverId, MediaId("wrong-version")),
                    title = "Old Version Movie",
                    type = MediaType.Movie,
                    libraryId = LIBRARY_ID,
                ).toPayload(),
            )
            val unknownTypePayload = cachedMediaJson.encodeToString(
                CachedMediaDetailPayload(title = "Unknown Type", type = MediaType.Unknown.name),
            )
            val invalidTypePayload = cachedMediaJson.encodeToString(
                CachedMediaDetailPayload(title = "Bogus Type", type = "NotAMediaType"),
            )
            val blankTitlePayload = cachedMediaJson.encodeToString(
                CachedMediaDetailPayload(title = "   ", type = MediaType.Movie.name),
            )

            cache.transaction {
                cache.cachedMediaDetailQueries.insertOrReplace(
                    server_id = SCOPE.serverId.value,
                    user_id = SCOPE.userId.value,
                    media_id = "wrong-version",
                    payload = validMoviePayload,
                    payload_version = CachedMediaDetailPayload.VERSION - 1L,
                    cached_at_epoch_ms = 1_000L,
                )
                cache.cachedMediaDetailQueries.insertOrReplace(
                    server_id = SCOPE.serverId.value,
                    user_id = SCOPE.userId.value,
                    media_id = "corrupt-json",
                    payload = "{not-valid-json",
                    payload_version = CachedMediaDetailPayload.VERSION,
                    cached_at_epoch_ms = 1_000L,
                )
                cache.cachedMediaDetailQueries.insertOrReplace(
                    server_id = SCOPE.serverId.value,
                    user_id = SCOPE.userId.value,
                    media_id = "unknown-type",
                    payload = unknownTypePayload,
                    payload_version = CachedMediaDetailPayload.VERSION,
                    cached_at_epoch_ms = 1_000L,
                )
                cache.cachedMediaDetailQueries.insertOrReplace(
                    server_id = SCOPE.serverId.value,
                    user_id = SCOPE.userId.value,
                    media_id = "invalid-type",
                    payload = invalidTypePayload,
                    payload_version = CachedMediaDetailPayload.VERSION,
                    cached_at_epoch_ms = 1_000L,
                )
                cache.cachedMediaDetailQueries.insertOrReplace(
                    server_id = SCOPE.serverId.value,
                    user_id = SCOPE.userId.value,
                    media_id = "blank-title",
                    payload = blankTitlePayload,
                    payload_version = CachedMediaDetailPayload.VERSION,
                    cached_at_epoch_ms = 1_000L,
                )
            }

            val invalidIds = listOf("wrong-version", "corrupt-json", "unknown-type", "invalid-type", "blank-title")
            invalidIds.forEach { id ->
                val materialized = cache.transactionWithResult {
                    writes.materializeSummaryFromCachedDetail(SCOPE, MediaId(id))
                }
                assertFalse(materialized, "Invalid Self detail '$id' must return false (MissingSummary)")
            }
            assertEquals(
                emptyList(),
                cache.cachedMediaItemQueries.selectByIds(SCOPE.serverId.value, SCOPE.userId.value, invalidIds).executeAsList(),
                "Rejected details must not write any CachedMediaItem rows",
            )
        } finally {
            driver?.close()
            Files.walk(directory).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach(Files::delete) }
        }
    }

    @Test
    fun watchHistorySnapshotRetirementDeletesExactSameContributionsAndImages() {
        val directory = Files.createTempDirectory("detail-ref-watch-history-")
        var driver: SqlDriver? = null
        try {
            driver = createDesktopCacheDriver(directory.toString(), silentLogger())
            val cache = YanamixCache(driver)
            val writes = newWrites(cache, driver)
            val watchHistoryKey = "watch-history:v8:${SCOPE.serverId.value}:${SCOPE.userId.value}"

            // Protect "wh-detail-protected" via a cached series detail and "wh-local-owned" via local membership intent.
            val detail = MediaDetail(
                ref = MediaRef(SCOPE.serverId, MediaId("series-wh")),
                title = "Series WH",
                type = MediaType.Series,
                libraryId = LIBRARY_ID,
                episodes = listOf(EpisodeSummary(id = MediaId("wh-detail-protected"), title = "Protected Ep")),
            )
            cache.transaction {
                writes.writeCachedDetailRows(
                    SCOPE,
                    detail.ref,
                    detail,
                    cachedMediaJson.encodeToString(detail.toPayload()),
                    1_000L,
                )
                cache.cachedMediaLibraryMembershipQueries.insertOrReplaceLocal(
                    server_id = SCOPE.serverId.value,
                    user_id = SCOPE.userId.value,
                    media_id = "wh-local-owned",
                )
            }

            val initial = listOf(
                mediaItem("wh-retained", MediaType.Episode),
                mediaItem("wh-retired-1", MediaType.Episode),
                mediaItem("wh-retired-2", MediaType.Episode),
                mediaItem("wh-local-owned", MediaType.Episode),
                mediaItem("wh-detail-protected", MediaType.Episode),
            )
            writes.writeCachedItems(
                scope = SCOPE,
                cacheKey = watchHistoryKey,
                items = initial,
                source = ItemCacheSource.WatchHistory,
                responseReceivedAtEpochMs = 2_000L,
                replaceSnapshot = true,
            )

            val next = listOf(
                mediaItem("wh-retained", MediaType.Episode),
                mediaItem("wh-new", MediaType.Episode),
            )
            writes.writeCachedItems(
                scope = SCOPE,
                cacheKey = watchHistoryKey,
                items = next,
                source = ItemCacheSource.WatchHistory,
                responseReceivedAtEpochMs = 3_000L,
                replaceSnapshot = true,
            )

            val remainingContributions = cache.cachedMediaItemContributionQueries
                .selectMediaIdsBySource(SCOPE.serverId.value, SCOPE.userId.value, watchHistoryKey)
                .executeAsList()
                .toSet()
            assertEquals(
                setOf("wh-retained", "wh-new", "wh-local-owned", "wh-detail-protected"),
                remainingContributions,
                "WatchHistory retirement must drop only unprotected retired contributions",
            )

            val allCandidateIds = listOf("wh-retained", "wh-new", "wh-retired-1", "wh-retired-2", "wh-local-owned", "wh-detail-protected")
            val remainingImageOwners = cache.cachedMediaImageQueries
                .selectBySourceOwnerIds(
                    SCOPE.serverId.value,
                    SCOPE.userId.value,
                    CachedImageOwnerKind.Media.name,
                    watchHistoryKey,
                    allCandidateIds,
                )
                .executeAsList()
                .map { it.owner_id }
                .toSet()
            assertEquals(
                setOf("wh-retained", "wh-new", "wh-local-owned", "wh-detail-protected"),
                remainingImageOwners,
                "WatchHistory retirement must drop only unprotected retired images",
            )
        } finally {
            driver?.close()
            Files.walk(directory).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach(Files::delete) }
        }
    }

    @Test
    fun updatingCachedDetailAtomicallyReplacesRefIndexRows() {
        val directory = Files.createTempDirectory("detail-ref-replace-")
        var driver: SqlDriver? = null
        try {
            driver = createDesktopCacheDriver(directory.toString(), silentLogger())
            val cache = YanamixCache(driver)
            val writes = newWrites(cache, driver)

            val seriesRef = MediaRef(SCOPE.serverId, MediaId("series-replace"))
            val initialDetail = MediaDetail(
                ref = seriesRef,
                title = "Series Replace",
                type = MediaType.Series,
                libraryId = LIBRARY_ID,
                seasons = listOf(SeasonSummary(id = MediaId("season-old"), title = "Old Season")),
                episodes = listOf(
                    EpisodeSummary(id = MediaId("ep-1"), title = "Ep 1"),
                    EpisodeSummary(id = MediaId("ep-2"), title = "Ep 2"),
                ),
            )
            cache.transaction {
                writes.writeCachedDetailRows(
                    SCOPE,
                    seriesRef,
                    initialDetail,
                    cachedMediaJson.encodeToString(initialDetail.toPayload()),
                    1_000L,
                )
            }
            assertEquals(
                setOf("series-replace", "season-old", "ep-1", "ep-2"),
                cache.cachedMediaDetailRefQueries
                    .selectDistinctRefMediaIdsByScopeAndVersion(
                        SCOPE.serverId.value,
                        SCOPE.userId.value,
                        CachedMediaDetailPayload.VERSION,
                    )
                    .executeAsList()
                    .toSet(),
            )

            val updatedDetail = initialDetail.copy(
                seasons = listOf(SeasonSummary(id = MediaId("season-new"), title = "New Season")),
                episodes = listOf(
                    EpisodeSummary(id = MediaId("ep-2"), title = "Ep 2"),
                    EpisodeSummary(id = MediaId("ep-3"), title = "Ep 3"),
                ),
            )
            cache.transaction {
                writes.writeCachedDetailRows(
                    SCOPE,
                    seriesRef,
                    updatedDetail,
                    cachedMediaJson.encodeToString(updatedDetail.toPayload()),
                    2_000L,
                )
            }
            assertEquals(
                setOf("series-replace", "season-new", "ep-2", "ep-3"),
                cache.cachedMediaDetailRefQueries
                    .selectDistinctRefMediaIdsByScopeAndVersion(
                        SCOPE.serverId.value,
                        SCOPE.userId.value,
                        CachedMediaDetailPayload.VERSION,
                    )
                    .executeAsList()
                    .toSet(),
            )
        } finally {
            driver?.close()
            Files.walk(directory).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach(Files::delete) }
        }
    }

    @Test
    fun cachedMediaDetailRefQueriesUseSecondaryIndexWithoutTableScan() {
        val directory = Files.createTempDirectory("detail-ref-plan-")
        var driver: SqlDriver? = null
        try {
            driver = createDesktopCacheDriver(directory.toString(), silentLogger())
            val distinctPlan = driver.explainQueryPlan(
                "SELECT DISTINCT ref_media_id FROM CachedMediaDetailRef WHERE server_id = ? AND user_id = ? AND payload_version = ?",
                {
                    bindString(0, SCOPE.serverId.value)
                    bindString(1, SCOPE.userId.value)
                    bindLong(2, CachedMediaDetailPayload.VERSION)
                },
                3,
            )
            assertTrue(
                distinctPlan.any { it.contains("CachedMediaDetailRef_scope_version_ref_idx") },
                "selectDistinctRefMediaIdsByScopeAndVersion must use secondary index: $distinctPlan",
            )
            assertFalse(distinctPlan.any { it.contains("SCAN CachedMediaDetailRef") }, "$distinctPlan")

            val reverseEpisodePlan = driver.explainQueryPlan(
                "SELECT DISTINCT detail_media_id FROM CachedMediaDetailRef WHERE server_id = ? AND user_id = ? AND payload_version = ? AND ref_media_id = ? AND ref_kind = ?",
                {
                    bindString(0, SCOPE.serverId.value)
                    bindString(1, SCOPE.userId.value)
                    bindLong(2, CachedMediaDetailPayload.VERSION)
                    bindString(3, "ep-1")
                    bindString(4, "Episode")
                },
                5,
            )
            assertTrue(
                reverseEpisodePlan.any { it.contains("SEARCH CachedMediaDetailRef") },
                "selectDetailMediaIdsByRef must use an index SEARCH on CachedMediaDetailRef: $reverseEpisodePlan",
            )
            assertFalse(reverseEpisodePlan.any { it.contains("SCAN CachedMediaDetailRef") }, "$reverseEpisodePlan")
        } finally {
            driver?.close()
            Files.walk(directory).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach(Files::delete) }
        }
    }

    @Test
    fun writeCachedItemsWithManyPersonDetailsExecutesZeroFullPersonDetailReadsAndConstantGcSql() = runTest {
        val directory = Files.createTempDirectory("person-detail-ref-reg-")
        var driver: SqlDriver? = null
        try {
            driver = createDesktopCacheDriver(directory.toString(), silentLogger())
            val measured = MeasuringDriver(driver)
            val cache = YanamixCache(measured)
            val session = DatasourceAuthSession(
                sessionId = "session-1",
                serverId = SCOPE.serverId,
                serverUrl = "https://example.test",
                user = DatasourceUser(id = SCOPE.userId, displayName = "tester"),
                authState = DatasourceAuthState.Authenticated,
                accessToken = "token",
            )
            val sqlCacheLifecycle = SqlCacheLifecycle(cache)
            val commits = MediaCacheCommitPipeline(
                sqlCacheLifecycle = sqlCacheLifecycle,
                inFlightCoordinator = CacheInFlightCoordinator(),
                monotonicClock = ::currentMonotonicNanos,
                logger = null,
                readSession = { session },
            )
            val writes = MediaCacheWrites(
                sqlCacheLifecycle = sqlCacheLifecycle,
                sharedScopeMediaGc = SharedScopeMediaGc(measured),
                clock = { 10_000L },
                logger = null,
                commits = commits,
                readSession = { session },
            )

            // Seed 20 person details (including empty-filmography people) via writeCachedPersonDetail.
            val writeEpoch = sqlCacheLifecycle.currentWriteEpoch(SCOPE)
            for (p in 0 until 20) {
                val ref = PersonRef(SCOPE.serverId, PersonId("person-$p"), "Person $p")
                val detail = PersonDetail(
                    ref = ref,
                    name = "Person $p",
                    movies = if (p % 4 == 0) emptyList() else listOf(mediaItem("person-$p-movie", MediaType.Movie)),
                    series = if (p % 4 == 0) emptyList() else listOf(mediaItem("person-$p-series", MediaType.Series)),
                )
                writes.writeCachedPersonDetail(SCOPE, session.fingerprint(), writeEpoch, ref, detail, 1_000L + p)
            }

            val browseKey = "browse:v8:${SCOPE.serverId.value}:${SCOPE.userId.value}:lib-1"
            repeat(3) { round ->
                measured.reset()
                writes.writeCachedItems(
                    scope = SCOPE,
                    cacheKey = browseKey,
                    items = listOf(mediaItem("browse-round-$round", MediaType.Movie)),
                    source = ItemCacheSource.Browse,
                    responseReceivedAtEpochMs = 2_000L + round,
                    replaceSnapshot = true,
                )

                val fullPersonDetailSelects = measured.queries.filter { sql ->
                    val normalized = sql.normalized()
                    CACHED_PERSON_DETAIL_SELECT_REGEX.containsMatchIn(normalized) &&
                        !normalized.contains("NOT EXISTS")
                }
                assertTrue(
                    fullPersonDetailSelects.isEmpty(),
                    "Round $round: writeCachedItems must execute zero full-scope CachedPersonDetail SELECTs, found: $fullPersonDetailSelects",
                )

                assertTrue(
                    measured.executes.none { it.contains("YanamixScopeGcRoots") },
                    "Round $round: writeCachedItems must not create TEMP YanamixScopeGcRoots",
                )
                val candidateGcDeletes = measured.executes.filter { sql ->
                    val normalized = sql.normalized()
                    normalized.startsWith("DELETE FROM CachedMediaItemContribution WHERE server_id = ? AND user_id = ? AND media_id IN (") ||
                        normalized.startsWith("DELETE FROM CachedMediaUserState WHERE server_id = ? AND user_id = ? AND media_id IN (")
                }
                if (round == 0) {
                    assertEquals(0, candidateGcDeletes.size, "Round 0 (cold start) must skip scope GC completely")
                } else {
                    assertEquals(2, candidateGcDeletes.size, "Round $round: candidate-scoped GC must execute 2 contribution/user-state DELETEs")
                }
            }

            // Filmography user states survive all 3 unrelated list GC rounds.
            val protectedStates = cache.cachedMediaUserStateQueries
                .selectByMediaIds(SCOPE.serverId.value, SCOPE.userId.value, listOf("person-1-movie", "person-1-series", "browse-round-0"))
                .executeAsList()
                .map { it.media_id }
                .toSet()
            assertEquals(setOf("person-1-movie", "person-1-series"), protectedStates)

            // Verify CachedPersonDetailRef index plan.
            val personDistinctPlan = driver.explainQueryPlan(
                "SELECT DISTINCT ref_media_id FROM CachedPersonDetailRef WHERE server_id = ? AND user_id = ? AND payload_version = ? AND ref_kind IN ('Movie', 'Series')",
                {
                    bindString(0, SCOPE.serverId.value)
                    bindString(1, SCOPE.userId.value)
                    bindLong(2, CachedPersonDetailPayload.VERSION)
                },
                3,
            )
            assertTrue(
                personDistinctPlan.any { it.contains("CachedPersonDetailRef_scope_version_kind_ref_idx") },
                "CachedPersonDetailRef query must use secondary index: $personDistinctPlan",
            )
            assertFalse(personDistinctPlan.any { it.contains("SCAN CachedPersonDetailRef") }, "$personDistinctPlan")
        } finally {
            driver?.close()
            Files.walk(directory).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach(Files::delete) }
        }
    }

    private fun SqlDriver.explainQueryPlan(
        sql: String,
        bind: SqlPreparedStatement.() -> Unit,
        parameters: Int,
    ): List<String> = executeQuery(
        identifier = null,
        sql = "EXPLAIN QUERY PLAN $sql",
        mapper = { cursor ->
            val details = mutableListOf<String>()
            while (cursor.next().value) details += cursor.getString(3).orEmpty()
            QueryResult.Value(details)
        },
        parameters = parameters,
        binders = bind,
    ).value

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

    private fun seriesDetail(seriesIndex: Int, episodesPerSeries: Int): MediaDetail {
        val episodes = (0 until episodesPerSeries).map { ep ->
            EpisodeSummary(
                id = MediaId("series-$seriesIndex-ep-$ep"),
                title = "Episode $ep of Series $seriesIndex",
                seasonNumber = 1,
                episodeNumber = ep + 1,
                runtime = 42.minutes,
                images = listOf(MediaImage("https://example.test/s$seriesIndex/e$ep.jpg", kind = MediaImageKind.Primary)),
            )
        }
        return MediaDetail(
            ref = MediaRef(SCOPE.serverId, MediaId("series-$seriesIndex")),
            title = "Series $seriesIndex",
            type = MediaType.Series,
            libraryId = LIBRARY_ID,
            seasons = listOf(
                SeasonSummary(
                    id = MediaId("series-$seriesIndex-season-1"),
                    title = "Season 1",
                    seasonNumber = 1,
                    episodeCount = episodesPerSeries,
                    communityRating = 8.2,
                    unplayedItemCount = 4,
                ),
            ),
            episodes = episodes,
        )
    }

    private fun mediaItem(id: String, type: MediaType): MediaItem = MediaItem(
        ref = MediaRef(SCOPE.serverId, MediaId(id)),
        title = "Item $id",
        type = type,
        libraryId = LIBRARY_ID,
        images = listOf(MediaImage("https://example.test/$id.jpg", kind = MediaImageKind.Primary)),
        isFavorite = false,
    )

    private fun silentLogger(): AppLogger =
        Proxy.newProxyInstance(AppLogger::class.java.classLoader, arrayOf(AppLogger::class.java)) { _, _, _ -> null } as AppLogger

    private class MeasuringDriver(private val delegate: SqlDriver) : SqlDriver by delegate {
        val executes = CopyOnWriteArrayList<String>()
        val queries = CopyOnWriteArrayList<String>()

        fun reset() {
            executes.clear()
            queries.clear()
        }

        override fun execute(
            identifier: Int?,
            sql: String,
            parameters: Int,
            binders: (SqlPreparedStatement.() -> Unit)?,
        ): QueryResult<Long> {
            executes += sql
            return delegate.execute(identifier, sql, parameters, binders)
        }

        override fun <R> executeQuery(
            identifier: Int?,
            sql: String,
            mapper: (SqlCursor) -> QueryResult<R>,
            parameters: Int,
            binders: (SqlPreparedStatement.() -> Unit)?,
        ): QueryResult<R> {
            queries += sql
            return delegate.executeQuery(identifier, sql, mapper, parameters, binders)
        }
    }

    private companion object {
        // Candidate-scoped GC: 5 indexed root checks + 2 candidate contribution/user-state DELETEs = 7 constant SQL statements.
        const val EXPECTED_CONSTANT_GC_STATEMENTS = 7
        val CACHED_MEDIA_DETAIL_SELECT_REGEX = Regex("""FROM\s+CachedMediaDetail\b""")
        val CACHED_PERSON_DETAIL_SELECT_REGEX = Regex("""FROM\s+CachedPersonDetail\b""")
        val SCOPE = CacheScope(ServerId("reg-server"), UserId("reg-user"))
        val LIBRARY_ID = LibraryId("reg-lib")
    }
}

private fun String.normalized(): String = trim().replace(Regex("\\s+"), " ")
