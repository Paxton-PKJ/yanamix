package me.paxton.yanamix.data.media

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import java.lang.reflect.Proxy
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import me.paxton.yanamix.data.cache.CacheScope
import me.paxton.yanamix.data.cache.ItemCacheSource
import me.paxton.yanamix.data.cache.SqlCacheLifecycle
import me.paxton.yanamix.data.cache.YanamixCache
import me.paxton.yanamix.data.cache.cachedMediaJson
import me.paxton.yanamix.data.cache.createDesktopCacheDriver
import me.paxton.yanamix.data.cache.toPayload
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.media.EpisodeSummary
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaImage
import me.paxton.yanamix.domain.media.MediaImageKind
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.SeasonSummary
import me.paxton.yanamix.platform.api.logging.AppLogger

/**
 * Repeatable desktop benchmark for `MediaCacheWrites.writeCachedItems` transaction latency,
 * `CacheCommitTiming` phases (`BodyRows`, `GcScopeTotal`, `Total`), and SQL statement counts.
 *
 * Uses `createDesktopCacheDriver` (real file/WAL) and a `MeasuringDriver` wrapper. Timing values
 * are printed as diagnostic observations rather than flaky wall-clock assertions.
 */
class MediaCacheWriteCostBenchmarkTest {

    @Test
    fun benchmarkBrowseWithCachedSeriesDetailsAndWatchHistoryRetirement() {
        val caseA = runCaseA()
        val caseB = runCaseB()

        println(caseA.format("CASE_A_BROWSE_50_SERIES_5000_REFS"))
        println(caseB.format("CASE_B_WATCH_HISTORY_1000_50PCT_OVERLAP"))

        assertEquals(5_000L, caseA.detailProtectedSize)
        assertTrue(caseA.medianSqlStatements > 0)
        assertTrue(caseB.medianSqlStatements > 0)
    }

    @Test
    fun benchmarkMatureLibraryGatedWritesAndCandidateVsFullScopeGc() {
        val unchangedRefresh = runMatureUnchangedRefresh()
        val additiveSingle = runMatureAdditiveSingleItemWrite()
        val smallRetireCandidate = runMatureSmallRetirementGc(useCandidateGc = true)
        val smallRetireFullScope = runMatureSmallRetirementGc(useCandidateGc = false)

        println(unchangedRefresh.format("MATURE_UNCHANGED_SHELF_REFRESH_200_ITEMS_5000_REFS"))
        println(additiveSingle.format("MATURE_ADDITIVE_SINGLE_ITEM_5000_REFS"))
        println(smallRetireCandidate.format("MATURE_SMALL_RETIRE_5_OF_2000_CANDIDATE_GC"))
        println(smallRetireFullScope.format("MATURE_SMALL_RETIRE_5_OF_2000_FULL_SCOPE_GC"))

        assertEquals(0L, unchangedRefresh.medianGcScopeTotalNs, "Unchanged refresh must skip scope GC")
        assertEquals(-1L, unchangedRefresh.detailProtectedSize, "Unchanged refresh must not load detail-protected IDs")
        assertEquals(0L, additiveSingle.medianGcScopeTotalNs, "Additive single-item write must skip scope GC")
        assertEquals(-1L, additiveSingle.detailProtectedSize, "Additive single-item write must not load detail-protected IDs")
        assertTrue(smallRetireCandidate.medianSqlStatements > 0)
        assertTrue(smallRetireFullScope.medianSqlStatements > 0)
    }

    private fun runMatureUnchangedRefresh(): BenchmarkSummary {
        val directory = Files.createTempDirectory("bench-mature-unchanged-")
        var driver: SqlDriver? = null
        try {
            driver = createDesktopCacheDriver(directory.toString(), silentLogger())
            val measured = MeasuringDriver(driver)
            val cache = YanamixCache(measured)
            val writes = newWrites(cache, measured)
            seedMatureLibrary(cache, writes, extraShelfItems = 1_800)

            val browseKey = "browse:v8:${SCOPE.serverId.value}:${SCOPE.userId.value}:lib-1"
            val items = (0 until 200).map { syntheticItem("shelf-fixed-$it", MediaType.Movie) }
            // Initial population.
            writes.writeCachedItems(SCOPE, browseKey, items, ItemCacheSource.Browse, 5_000L, replaceSnapshot = true)

            val samples = mutableListOf<Sample>()
            var detailProtectedSize = -1L
            for (run in 0..5) {
                measured.reset()
                val timing = CacheCommitTiming.begin(
                    nanoTime = ::currentMonotonicNanos,
                    path = CommitWritePath.Items,
                    kindName = "browse",
                    intentName = "benchmark-mature-unchanged",
                )
                writes.writeCachedItems(SCOPE, browseKey, items, ItemCacheSource.Browse, 10_000L + run, replaceSnapshot = true, timing = timing)
                val snapshot = timing.snapshot(CommitAttemptOutcome.Completed, null)
                assertFalse(snapshot.measurementInvalid, "Timing measurement invalid: ${snapshot.invalidReason}")
                detailProtectedSize = snapshot.sizes["cache.timing.detail_protected_media_ids_size"] ?: -1L
                if (run > 0) {
                    samples += Sample(
                        bodyRowsNs = snapshot.phaseValues[CommitTimingPhase.BodyRows] ?: 0L,
                        gcScopeTotalNs = snapshot.phaseValues[CommitTimingPhase.GcScopeTotal] ?: 0L,
                        totalTxNs = snapshot.phaseValues[CommitTimingPhase.Total] ?: 0L,
                        sqlStatements = measured.totalStatements(),
                    )
                }
            }
            return BenchmarkSummary.from(samples, detailProtectedSize)
        } finally {
            driver?.close()
            Files.walk(directory).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach(Files::delete) }
        }
    }

    private fun runMatureAdditiveSingleItemWrite(): BenchmarkSummary {
        val directory = Files.createTempDirectory("bench-mature-additive-")
        var driver: SqlDriver? = null
        try {
            driver = createDesktopCacheDriver(directory.toString(), silentLogger())
            val measured = MeasuringDriver(driver)
            val cache = YanamixCache(measured)
            val writes = newWrites(cache, measured)
            seedMatureLibrary(cache, writes, extraShelfItems = 2_000)

            val samples = mutableListOf<Sample>()
            var detailProtectedSize = -1L
            for (run in 0..5) {
                measured.reset()
                val timing = CacheCommitTiming.begin(
                    nanoTime = ::currentMonotonicNanos,
                    path = CommitWritePath.Items,
                    kindName = "detail_episode",
                    intentName = "benchmark-mature-additive",
                )
                writes.writeCachedItems(
                    scope = SCOPE,
                    cacheKey = "detail-episodes:${SCOPE.serverId.value}:${SCOPE.userId.value}:series-0",
                    items = listOf(syntheticItem("series-0-ep-$run", MediaType.Episode)),
                    source = ItemCacheSource.Browse,
                    responseReceivedAtEpochMs = 10_000L + run,
                    replaceSnapshot = false,
                    retireAbsentContributions = false,
                    timing = timing,
                )
                val snapshot = timing.snapshot(CommitAttemptOutcome.Completed, null)
                assertFalse(snapshot.measurementInvalid, "Timing measurement invalid: ${snapshot.invalidReason}")
                detailProtectedSize = snapshot.sizes["cache.timing.detail_protected_media_ids_size"] ?: -1L
                if (run > 0) {
                    samples += Sample(
                        bodyRowsNs = snapshot.phaseValues[CommitTimingPhase.BodyRows] ?: 0L,
                        gcScopeTotalNs = snapshot.phaseValues[CommitTimingPhase.GcScopeTotal] ?: 0L,
                        totalTxNs = snapshot.phaseValues[CommitTimingPhase.Total] ?: 0L,
                        sqlStatements = measured.totalStatements(),
                    )
                }
            }
            return BenchmarkSummary.from(samples, detailProtectedSize)
        } finally {
            driver?.close()
            Files.walk(directory).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach(Files::delete) }
        }
    }

    private fun runMatureSmallRetirementGc(useCandidateGc: Boolean): BenchmarkSummary {
        val directory = Files.createTempDirectory("bench-mature-retire-")
        var driver: SqlDriver? = null
        try {
            driver = createDesktopCacheDriver(directory.toString(), silentLogger())
            val measured = MeasuringDriver(driver)
            val cache = YanamixCache(measured)
            val writes = newWrites(cache, measured)
            val gc = SharedScopeMediaGc(measured)
            seedMatureLibrary(cache, writes, extraShelfItems = 2_000)

            val samples = mutableListOf<Sample>()
            for (run in 0..5) {
                val retiredIds = (0 until 5).map { "small-retire-$run-$it" }
                val retiredItems = retiredIds.map { syntheticItem(it, MediaType.Movie) }
                // Seed 5 unreferenced items (without query result root) so GC deletes them cleanly.
                writes.writeCachedItems(
                    scope = SCOPE,
                    cacheKey = "ephemeral-retire-$run",
                    items = retiredItems,
                    source = ItemCacheSource.Browse,
                    responseReceivedAtEpochMs = 9_000L + run,
                    replaceSnapshot = false,
                    retireAbsentContributions = false,
                    runScopeGc = false,
                )
                measured.reset()
                val timing = CacheCommitTiming.begin(
                    nanoTime = ::currentMonotonicNanos,
                    path = CommitWritePath.Items,
                    kindName = "gc_compare",
                    intentName = if (useCandidateGc) "candidate-gc" else "full-scope-gc",
                )
                val startNs = currentMonotonicNanos()
                cache.transaction {
                    timing.measure(CommitTimingPhase.GcScopeTotal) {
                        if (useCandidateGc) {
                            gc.deleteUnreferencedMediaRowsForCandidates(SCOPE, retiredIds, timing = timing)
                        } else {
                            gc.deleteUnreferencedMediaRows(SCOPE, timing = timing)
                        }
                    }
                }
                val elapsedNs = currentMonotonicNanos() - startNs
                val snapshot = timing.snapshot(CommitAttemptOutcome.Completed, null)
                if (run > 0) {
                    samples += Sample(
                        bodyRowsNs = 0L,
                        gcScopeTotalNs = snapshot.phaseValues[CommitTimingPhase.GcScopeTotal] ?: elapsedNs,
                        totalTxNs = elapsedNs,
                        sqlStatements = measured.totalStatements(),
                    )
                }
            }
            return BenchmarkSummary.from(samples, detailProtectedSize = 5_000L)
        } finally {
            driver?.close()
            Files.walk(directory).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach(Files::delete) }
        }
    }

    private fun seedMatureLibrary(cache: YanamixCache, writes: MediaCacheWrites, extraShelfItems: Int) {
        cache.transaction {
            for (seriesIndex in 0 until 50) {
                val detail = syntheticSeriesDetail(seriesIndex, episodeCount = 98)
                val payload = cachedMediaJson.encodeToString(detail.toPayload())
                writes.writeCachedDetailRows(
                    scope = SCOPE,
                    ref = detail.ref,
                    detail = detail,
                    payload = payload,
                    responseReceivedAtEpochMs = 1_000L + seriesIndex,
                )
            }
        }
        val extraItems = (0 until extraShelfItems).map { syntheticItem("mature-item-$it", MediaType.Movie) }
        writes.writeCachedItems(
            scope = SCOPE,
            cacheKey = "browse:v8:${SCOPE.serverId.value}:${SCOPE.userId.value}:mature-lib",
            items = extraItems,
            source = ItemCacheSource.Browse,
            responseReceivedAtEpochMs = 2_000L,
            replaceSnapshot = true,
        )
    }

    private fun runCaseA(): BenchmarkSummary {
        val directory = Files.createTempDirectory("bench-case-a-")
        var driver: SqlDriver? = null
        try {
            driver = createDesktopCacheDriver(directory.toString(), silentLogger())
            val measured = MeasuringDriver(driver)
            val cache = YanamixCache(measured)
            val writes = newWrites(cache, measured)

            // Seed 50 cached series details: each series has 1 self + 1 season + 98 episodes = 100 protected IDs (5,000 total).
            cache.transaction {
                for (seriesIndex in 0 until 50) {
                    val detail = syntheticSeriesDetail(seriesIndex, episodeCount = 98)
                    val payload = cachedMediaJson.encodeToString(detail.toPayload())
                    writes.writeCachedDetailRows(
                        scope = SCOPE,
                        ref = detail.ref,
                        detail = detail,
                        payload = payload,
                        responseReceivedAtEpochMs = 1_000L + seriesIndex,
                    )
                }
            }

            val browseKey = "browse:v8:${SCOPE.serverId.value}:${SCOPE.userId.value}:lib-1"
            val samples = mutableListOf<Sample>()
            var detailProtectedSize = -1L

            // 1 warmup + 5 measured runs
            for (run in 0..5) {
                val items = (0 until 200).map { index ->
                    syntheticItem("browse-${run % 2}-$index", MediaType.Movie)
                }
                measured.reset()
                val timing = CacheCommitTiming.begin(
                    nanoTime = ::currentMonotonicNanos,
                    path = CommitWritePath.Items,
                    kindName = "browse",
                    intentName = "benchmark-case-a",
                )
                writes.writeCachedItems(
                    scope = SCOPE,
                    cacheKey = browseKey,
                    items = items,
                    source = ItemCacheSource.Browse,
                    responseReceivedAtEpochMs = 10_000L + run,
                    replaceSnapshot = true,
                    timing = timing,
                )
                val snapshot = timing.snapshot(CommitAttemptOutcome.Completed, null)
                assertFalse(snapshot.measurementInvalid, "Timing measurement invalid: ${snapshot.invalidReason}")
                detailProtectedSize = snapshot.sizes["cache.timing.detail_protected_media_ids_size"] ?: -1L
                if (run > 0) {
                    samples += Sample(
                        bodyRowsNs = snapshot.phaseValues[CommitTimingPhase.BodyRows] ?: 0L,
                        gcScopeTotalNs = snapshot.phaseValues[CommitTimingPhase.GcScopeTotal] ?: 0L,
                        totalTxNs = snapshot.phaseValues[CommitTimingPhase.Total] ?: 0L,
                        sqlStatements = measured.totalStatements(),
                    )
                }
            }
            return BenchmarkSummary.from(samples, detailProtectedSize)
        } finally {
            driver?.close()
            Files.walk(directory).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach(Files::delete) }
        }
    }

    private fun runCaseB(): BenchmarkSummary {
        val directory = Files.createTempDirectory("bench-case-b-")
        var driver: SqlDriver? = null
        try {
            driver = createDesktopCacheDriver(directory.toString(), silentLogger())
            val measured = MeasuringDriver(driver)
            val cache = YanamixCache(measured)
            val writes = newWrites(cache, measured)
            val watchHistoryKey = "watch-history:v8:${SCOPE.serverId.value}:${SCOPE.userId.value}"

            val shared = (0 until 500).map { syntheticItem("wh-shared-$it", MediaType.Episode) }
            val batchA = shared + (0 until 500).map { syntheticItem("wh-a-$it", MediaType.Episode) }
            val batchB = shared + (0 until 500).map { syntheticItem("wh-b-$it", MediaType.Episode) }

            // Seed initial 1,000 WatchHistory IDs.
            writes.writeCachedItems(
                scope = SCOPE,
                cacheKey = watchHistoryKey,
                items = batchA,
                source = ItemCacheSource.WatchHistory,
                responseReceivedAtEpochMs = 1_000L,
                replaceSnapshot = true,
            )

            val samples = mutableListOf<Sample>()
            // 1 warmup + 5 measured runs alternating 1,000 IDs with 50% overlap.
            for (run in 0..5) {
                val incoming = if (run % 2 == 0) batchB else batchA
                measured.reset()
                val timing = CacheCommitTiming.begin(
                    nanoTime = ::currentMonotonicNanos,
                    path = CommitWritePath.Items,
                    kindName = "watch_history",
                    intentName = "benchmark-case-b",
                )
                writes.writeCachedItems(
                    scope = SCOPE,
                    cacheKey = watchHistoryKey,
                    items = incoming,
                    source = ItemCacheSource.WatchHistory,
                    responseReceivedAtEpochMs = 10_000L + run,
                    replaceSnapshot = true,
                    timing = timing,
                )
                val snapshot = timing.snapshot(CommitAttemptOutcome.Completed, null)
                assertFalse(snapshot.measurementInvalid, "Timing measurement invalid: ${snapshot.invalidReason}")
                if (run > 0) {
                    samples += Sample(
                        bodyRowsNs = snapshot.phaseValues[CommitTimingPhase.BodyRows] ?: 0L,
                        gcScopeTotalNs = snapshot.phaseValues[CommitTimingPhase.GcScopeTotal] ?: 0L,
                        totalTxNs = snapshot.phaseValues[CommitTimingPhase.Total] ?: 0L,
                        sqlStatements = measured.totalStatements(),
                    )
                }
            }
            return BenchmarkSummary.from(samples, detailProtectedSize = 0L)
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

    private fun syntheticSeriesDetail(seriesIndex: Int, episodeCount: Int): MediaDetail {
        val seriesId = MediaId("series-$seriesIndex")
        val seasonId = MediaId("series-$seriesIndex-season-1")
        val episodes = (0 until episodeCount).map { ep ->
            EpisodeSummary(
                id = MediaId("series-$seriesIndex-ep-$ep"),
                title = "Episode $ep of Series $seriesIndex",
                seasonNumber = 1,
                episodeNumber = ep + 1,
                runtime = 42.minutes,
                overview = "Synthetic episode overview for series $seriesIndex episode $ep",
                images = listOf(MediaImage("https://example.test/s$seriesIndex/e$ep.jpg", kind = MediaImageKind.Primary)),
            )
        }
        return MediaDetail(
            ref = MediaRef(SCOPE.serverId, seriesId),
            title = "Synthetic Series $seriesIndex",
            type = MediaType.Series,
            libraryId = LIBRARY_ID,
            overview = "Synthetic overview for series $seriesIndex",
            seasons = listOf(
                SeasonSummary(
                    id = seasonId,
                    title = "Season 1",
                    seasonNumber = 1,
                    episodeCount = episodeCount,
                ),
            ),
            episodes = episodes,
        )
    }

    private fun syntheticItem(id: String, type: MediaType): MediaItem = MediaItem(
        ref = MediaRef(SCOPE.serverId, MediaId(id)),
        title = "Item $id",
        type = type,
        libraryId = LIBRARY_ID,
        images = listOf(MediaImage("https://example.test/$id.jpg", kind = MediaImageKind.Primary)),
        isFavorite = false,
    )

    private fun silentLogger(): AppLogger =
        Proxy.newProxyInstance(AppLogger::class.java.classLoader, arrayOf(AppLogger::class.java)) { _, _, _ -> null } as AppLogger

    private data class Sample(
        val bodyRowsNs: Long,
        val gcScopeTotalNs: Long,
        val totalTxNs: Long,
        val sqlStatements: Int,
    )

    private data class BenchmarkSummary(
        val medianBodyRowsNs: Long,
        val medianGcScopeTotalNs: Long,
        val medianTotalTxNs: Long,
        val medianSqlStatements: Int,
        val detailProtectedSize: Long,
    ) {
        fun format(label: String): String =
            "MEDIA_CACHE_WRITE_BENCH label=$label " +
                "median_body_rows_ms=%.3f ".format(medianBodyRowsNs / 1_000_000.0) +
                "median_gc_scope_total_ms=%.3f ".format(medianGcScopeTotalNs / 1_000_000.0) +
                "median_total_tx_ms=%.3f ".format(medianTotalTxNs / 1_000_000.0) +
                "median_sql_statements=$medianSqlStatements " +
                "detail_protected_ids=$detailProtectedSize"

        companion object {
            fun from(samples: List<Sample>, detailProtectedSize: Long): BenchmarkSummary {
                fun medianLong(values: List<Long>): Long = values.sorted()[values.size / 2]
                fun medianInt(values: List<Int>): Int = values.sorted()[values.size / 2]
                return BenchmarkSummary(
                    medianBodyRowsNs = medianLong(samples.map { it.bodyRowsNs }),
                    medianGcScopeTotalNs = medianLong(samples.map { it.gcScopeTotalNs }),
                    medianTotalTxNs = medianLong(samples.map { it.totalTxNs }),
                    medianSqlStatements = medianInt(samples.map { it.sqlStatements }),
                    detailProtectedSize = detailProtectedSize,
                )
            }
        }
    }

    private class MeasuringDriver(private val delegate: SqlDriver) : SqlDriver by delegate {
        private val executes = AtomicInteger(0)
        private val queries = AtomicInteger(0)

        fun reset() {
            executes.set(0)
            queries.set(0)
        }

        fun totalStatements(): Int = executes.get() + queries.get()

        override fun execute(
            identifier: Int?,
            sql: String,
            parameters: Int,
            binders: (SqlPreparedStatement.() -> Unit)?,
        ): QueryResult<Long> {
            executes.incrementAndGet()
            return delegate.execute(identifier, sql, parameters, binders)
        }

        override fun <R> executeQuery(
            identifier: Int?,
            sql: String,
            mapper: (SqlCursor) -> QueryResult<R>,
            parameters: Int,
            binders: (SqlPreparedStatement.() -> Unit)?,
        ): QueryResult<R> {
            queries.incrementAndGet()
            return delegate.executeQuery(identifier, sql, mapper, parameters, binders)
        }
    }

    private companion object {
        val SCOPE = CacheScope(ServerId("bench-server"), UserId("bench-user"))
        val LIBRARY_ID = LibraryId("bench-lib")
    }
}
