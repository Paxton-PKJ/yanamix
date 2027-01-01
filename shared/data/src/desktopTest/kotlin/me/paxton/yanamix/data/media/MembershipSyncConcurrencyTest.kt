package me.paxton.yanamix.data.media

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.data.cache.CacheScope
import me.paxton.yanamix.data.cache.CachedMediaDetailPayload
import me.paxton.yanamix.data.cache.SqlCacheLifecycle
import me.paxton.yanamix.data.cache.YanamixCache
import me.paxton.yanamix.data.cache.cachedMediaJson
import me.paxton.yanamix.data.cache.toPayload
import me.paxton.yanamix.data.server.RealServerRepository
import me.paxton.yanamix.datasource.api.DatasourceAuthRequest
import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.datasource.api.DatasourceCapabilities
import me.paxton.yanamix.datasource.api.DatasourceConnectionRequest
import me.paxton.yanamix.datasource.api.DatasourceError
import me.paxton.yanamix.datasource.api.DatasourceId
import me.paxton.yanamix.datasource.api.DatasourceIdentity
import me.paxton.yanamix.datasource.api.DatasourceKind
import me.paxton.yanamix.datasource.api.DatasourcePlayback
import me.paxton.yanamix.datasource.api.DatasourcePlaybackReporter
import me.paxton.yanamix.datasource.api.DatasourcePlaybackRequest
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.api.MediaDatasource
import me.paxton.yanamix.datasource.api.PagedResult
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainErrorCode
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.media.EpisodeSummary
import me.paxton.yanamix.domain.media.Genre
import me.paxton.yanamix.domain.media.GenreQuery
import me.paxton.yanamix.domain.media.LibraryQuery
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaImage
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.PersonDetail
import me.paxton.yanamix.domain.media.SearchQuery
import me.paxton.yanamix.domain.media.SearchResult
import me.paxton.yanamix.domain.media.SeasonSummary
import me.paxton.yanamix.domain.playback.WatchStatus
import me.paxton.yanamix.domain.playback.WatchedState
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore

@OptIn(ExperimentalCoroutinesApi::class)
class MembershipSyncConcurrencyTest {
    @Test
    fun pullActivityListsFetchesWatchHistoryAndFavoritesConcurrentlyAndPreservesMergeSemantics() = runTest {
        val watchPage1Entered = CompletableDeferred<Unit>()
        val favPage1Entered = CompletableDeferred<Unit>()
        val watchDate1 = Instant.parse("2026-08-30T10:00:10Z")
        val watchDate2 = Instant.parse("2026-08-30T10:00:05Z")
        val favDate1 = Instant.parse("2026-08-30T10:00:08Z")
        val favDate2 = Instant.parse("2026-08-30T10:00:02Z") // earliest overall

        val sharedMovie = movieItem("shared-movie", isFavorite = true, resumePositionMs = 5_000L)
        val watchOnlyMovie = movieItem("watch-only", isFavorite = false, resumePositionMs = 8_000L)
        val favOnlyMovie = movieItem("fav-only", isFavorite = true, resumePositionMs = null)

        val datasource = object : StubDatasource() {
            override suspend fun watchHistory(
                session: DatasourceAuthSession,
                query: MediaQuery,
            ): DatasourceResult<PagedResult<MediaItem>> {
                if (query.page.offset == 0) {
                    watchPage1Entered.complete(Unit)
                    // Proves favorites starts before watchHistory finishes page 1.
                    favPage1Entered.await()
                    delay(100)
                    return DatasourceResult.Success(
                        PagedResult(listOf(watchOnlyMovie), totalRecordCount = 2),
                        serverDate = watchDate1,
                    )
                }
                delay(100)
                return DatasourceResult.Success(
                    PagedResult(listOf(sharedMovie.copy(isFavorite = false)), totalRecordCount = 2),
                    serverDate = watchDate2,
                )
            }

            override suspend fun favorites(
                session: DatasourceAuthSession,
                query: MediaQuery,
            ): DatasourceResult<PagedResult<SearchResult>> {
                if (query.page.offset == 0) {
                    favPage1Entered.complete(Unit)
                    // Proves watchHistory starts before favorites finishes page 1.
                    watchPage1Entered.await()
                    delay(100)
                    return DatasourceResult.Success(
                        PagedResult(listOf(SearchResult.Media(favOnlyMovie)), totalRecordCount = 2),
                        serverDate = favDate1,
                    )
                }
                delay(100)
                return DatasourceResult.Success(
                    PagedResult(listOf(SearchResult.Media(sharedMovie)), totalRecordCount = 2),
                    serverDate = favDate2,
                )
            }
        }

        val clockTick = AtomicInteger(1_000)
        val fixture = createFixture(
            datasource = datasource,
            refreshScope = backgroundScope,
            clock = { clockTick.addAndGet(100).toLong() },
        )

        val startedAt = currentTime
        assertIs<DomainResult.Success<Unit>>(fixture.repository.synchronizeLibraryMembership(SERVER_ID))
        val elapsedMs = currentTime - startedAt

        // Two 100ms pages on each endpoint overlapped => 200ms total instead of 400ms serial.
        assertEquals(200L, elapsedMs)

        val members = fixture.cache.cachedMediaLibraryMembershipQueries
            .selectAllMediaIds(SERVER_ID.value, USER_ID.value)
            .executeAsList()
            .toSet()
        assertEquals(setOf("watch-only", "shared-movie", "fav-only"), members)

        val watermark = fixture.cache.cachedMediaSyncWatermarkQueries
            .selectByScope(SERVER_ID.value, USER_ID.value)
            .executeAsOne()
        assertEquals((favDate2 - 1.seconds).toEpochMilliseconds(), watermark.watermark_epoch_ms)
    }

    @Test
    fun pullActivityListsCancelsSiblingWhenEitherEndpointFails() = runTest {
        // Direction 1: watchHistory fails -> cancels suspended favorites.
        run {
            val favEntered = CompletableDeferred<Unit>()
            val favCancelled = CompletableDeferred<Unit>()
            val releaseWatchFailure = CompletableDeferred<Unit>()

            val datasource = object : StubDatasource() {
                override suspend fun watchHistory(
                    session: DatasourceAuthSession,
                    query: MediaQuery,
                ): DatasourceResult<PagedResult<MediaItem>> {
                    releaseWatchFailure.await()
                    return DatasourceResult.Failure(DatasourceError.NetworkFailure("watchHistory failed"))
                }

                override suspend fun favorites(
                    session: DatasourceAuthSession,
                    query: MediaQuery,
                ): DatasourceResult<PagedResult<SearchResult>> {
                    favEntered.complete(Unit)
                    try {
                        CompletableDeferred<Unit>().await()
                    } catch (e: CancellationException) {
                        favCancelled.complete(Unit)
                        throw e
                    }
                    error("unreachable")
                }
            }

            val fixture = createFixture(datasource = datasource, refreshScope = backgroundScope)
            val sync = async { fixture.repository.synchronizeLibraryMembership(SERVER_ID) }
            favEntered.await()
            releaseWatchFailure.complete(Unit)

            val failure = assertIs<DomainResult.Failure>(sync.await())
            assertIs<DomainError.NetworkFailure>(failure.error)
            favCancelled.await()
            assertNull(
                fixture.cache.cachedMediaSyncWatermarkQueries.selectByScope(SERVER_ID.value, USER_ID.value).executeAsOneOrNull(),
            )
            assertTrue(
                fixture.cache.cachedMediaLibraryMembershipQueries.selectAllMediaIds(SERVER_ID.value, USER_ID.value).executeAsList().isEmpty(),
            )
        }

        // Direction 2: favorites fails -> cancels suspended watchHistory.
        run {
            val watchEntered = CompletableDeferred<Unit>()
            val watchCancelled = CompletableDeferred<Unit>()
            val releaseFavFailure = CompletableDeferred<Unit>()

            val datasource = object : StubDatasource() {
                override suspend fun watchHistory(
                    session: DatasourceAuthSession,
                    query: MediaQuery,
                ): DatasourceResult<PagedResult<MediaItem>> {
                    watchEntered.complete(Unit)
                    try {
                        CompletableDeferred<Unit>().await()
                    } catch (e: CancellationException) {
                        watchCancelled.complete(Unit)
                        throw e
                    }
                    error("unreachable")
                }

                override suspend fun favorites(
                    session: DatasourceAuthSession,
                    query: MediaQuery,
                ): DatasourceResult<PagedResult<SearchResult>> {
                    releaseFavFailure.await()
                    return DatasourceResult.Failure(DatasourceError.ResponseFailure("favorites failed"))
                }
            }

            val fixture = createFixture(datasource = datasource, refreshScope = backgroundScope)
            val sync = async { fixture.repository.synchronizeLibraryMembership(SERVER_ID) }
            watchEntered.await()
            releaseFavFailure.complete(Unit)

            val failure = assertIs<DomainResult.Failure>(sync.await())
            assertIs<DomainError.ResponseFailure>(failure.error)
            watchCancelled.await()
            assertNull(
                fixture.cache.cachedMediaSyncWatermarkQueries.selectByScope(SERVER_ID.value, USER_ID.value).executeAsOneOrNull(),
            )
        }
    }

    @Test
    fun hydrateMembershipEpisodesBoundsSeriesConcurrencyReducesLatencyAndWritesDeterministically() = runTest {
        val seriesCount = 10
        val concurrencyLimit = 3
        val perSeriesDelayMs = 100L
        val episodes = (0 until seriesCount).map { idx ->
            episodeItem(id = "ep-$idx", seriesId = "series-$idx")
        }
        val episodeDetails = episodes.associate { ep ->
            ep.ref to episodeDetail(ep.ref.mediaId.value, requireNotNull(ep.seriesRef).mediaId.value)
        }
        val seriesDetails = (0 until seriesCount).associate { idx ->
            val seriesRef = MediaRef(SERVER_ID, MediaId("series-$idx"))
            seriesRef to seriesDetail(seriesId = "series-$idx", episodeIds = listOf("ep-$idx"))
        }

        suspend fun runWithConcurrency(limit: Int, reverseCompletionDelays: Boolean): Pair<Long, List<String>> {
            val active = AtomicInteger(0)
            val peak = AtomicInteger(0)
            val datasource = object : StubDatasource() {
                override suspend fun watchHistory(
                    session: DatasourceAuthSession,
                    query: MediaQuery,
                ): DatasourceResult<PagedResult<MediaItem>> = DatasourceResult.Success(
                    PagedResult(episodes, totalRecordCount = episodes.size),
                    serverDate = ACTIVITY_DATE,
                )

                override suspend fun favorites(
                    session: DatasourceAuthSession,
                    query: MediaQuery,
                ): DatasourceResult<PagedResult<SearchResult>> = DatasourceResult.Success(
                    PagedResult(emptyList(), totalRecordCount = 0),
                    serverDate = ACTIVITY_DATE,
                )

                override suspend fun details(
                    session: DatasourceAuthSession,
                    refs: List<MediaRef>,
                ): DatasourceResult<List<MediaDetail>> =
                    DatasourceResult.Success(refs.map { episodeDetails.getValue(it) })

                override suspend fun details(
                    session: DatasourceAuthSession,
                    ref: MediaRef,
                ): DatasourceResult<MediaDetail> {
                    val nowActive = active.incrementAndGet()
                    peak.accumulateAndGet(nowActive, ::maxOf)
                    try {
                        val idx = ref.mediaId.value.removePrefix("series-").toInt()
                        val waitMs = if (reverseCompletionDelays) {
                            // Earlier indices finish later so completion order differs from input order.
                            perSeriesDelayMs + (seriesCount - idx) * 5L
                        } else {
                            perSeriesDelayMs
                        }
                        delay(waitMs)
                        return DatasourceResult.Success(seriesDetails.getValue(ref))
                    } finally {
                        active.decrementAndGet()
                    }
                }
            }

            val fixture = createFixture(
                datasource = datasource,
                refreshScope = backgroundScope,
                seriesHydrationConcurrency = limit,
            )
            val startedAt = currentTime
            assertIs<DomainResult.Success<Unit>>(fixture.repository.synchronizeLibraryMembership(SERVER_ID))
            val elapsed = currentTime - startedAt

            assertTrue(peak.get() <= limit, "Peak concurrency ${peak.get()} exceeded bound $limit")
            assertEquals(minOf(seriesCount, limit), peak.get(), "Expected concurrency bound $limit to be saturated")

            val insertedSeriesOrder = fixture.recorder.insertedDetailMediaIds()
                .filter { it.startsWith("series-") }
            return elapsed to insertedSeriesOrder
        }

        val (serialMs, serialWriteOrder) = runWithConcurrency(limit = 1, reverseCompletionDelays = false)
        val (boundedMs, boundedWriteOrder) = runWithConcurrency(limit = concurrencyLimit, reverseCompletionDelays = false)
        val (_, reversedCompletionWriteOrder) = runWithConcurrency(limit = concurrencyLimit, reverseCompletionDelays = true)

        assertEquals(seriesCount * perSeriesDelayMs, serialMs)
        // ceil(10 / 3) * 100ms = 400ms vs 1000ms serial.
        assertEquals(400L, boundedMs)
        assertTrue(boundedMs < serialMs)

        val expectedSeriesOrder = (0 until seriesCount).map { "series-$it" }
        assertEquals(expectedSeriesOrder, serialWriteOrder)
        assertEquals(expectedSeriesOrder, boundedWriteOrder)
        assertEquals(expectedSeriesOrder, reversedCompletionWriteOrder)
    }

    @Test
    fun hydrateMembershipEpisodesCancelsSiblingSeriesFetchesOnErrorAndProtocolMismatch() = runTest {
        val episodes = (0 until 4).map { idx -> episodeItem(id = "ep-$idx", seriesId = "series-$idx") }
        val episodeDetails = episodes.associate { ep ->
            ep.ref to episodeDetail(ep.ref.mediaId.value, requireNotNull(ep.seriesRef).mediaId.value)
        }

        // Case 1: Datasource failure on series-1 cancels suspended siblings.
        run {
            val suspendedEntered = AtomicInteger(0)
            val allSiblingsEntered = CompletableDeferred<Unit>()
            val cancelledCount = AtomicInteger(0)
            val releaseFailure = CompletableDeferred<Unit>()

            val datasource = object : StubDatasource() {
                override suspend fun watchHistory(session: DatasourceAuthSession, query: MediaQuery) =
                    DatasourceResult.Success(PagedResult(episodes, totalRecordCount = episodes.size), serverDate = ACTIVITY_DATE)

                override suspend fun favorites(session: DatasourceAuthSession, query: MediaQuery) =
                    DatasourceResult.Success(PagedResult(emptyList<SearchResult>(), totalRecordCount = 0), serverDate = ACTIVITY_DATE)

                override suspend fun details(session: DatasourceAuthSession, refs: List<MediaRef>) =
                    DatasourceResult.Success(refs.map { episodeDetails.getValue(it) })

                override suspend fun details(session: DatasourceAuthSession, ref: MediaRef): DatasourceResult<MediaDetail> {
                    if (ref.mediaId.value == "series-1") {
                        releaseFailure.await()
                        return DatasourceResult.Failure(DatasourceError.NetworkFailure("series-1 boom"))
                    }
                    if (suspendedEntered.incrementAndGet() == 3) {
                        allSiblingsEntered.complete(Unit)
                    }
                    try {
                        CompletableDeferred<Unit>().await()
                    } catch (e: CancellationException) {
                        cancelledCount.incrementAndGet()
                        throw e
                    }
                    error("unreachable")
                }
            }

            val fixture = createFixture(datasource = datasource, refreshScope = backgroundScope, seriesHydrationConcurrency = 4)
            val sync = async { fixture.repository.synchronizeLibraryMembership(SERVER_ID) }
            allSiblingsEntered.await()
            releaseFailure.complete(Unit)

            val failure = assertIs<DomainResult.Failure>(sync.await())
            assertIs<DomainError.NetworkFailure>(failure.error)
            assertEquals(3, cancelledCount.get())
            assertEquals(0L, fixture.cache.cachedMediaDetailQueries.countAll().executeAsOne())
            assertNull(fixture.cache.cachedMediaSyncWatermarkQueries.selectByScope(SERVER_ID.value, USER_ID.value).executeAsOneOrNull())
        }

        // Case 2: Protocol mismatch (missing episode coverage) on series-2 cancels suspended siblings.
        run {
            val suspendedEntered = AtomicInteger(0)
            val allSiblingsEntered = CompletableDeferred<Unit>()
            val cancelledCount = AtomicInteger(0)
            val releaseMismatch = CompletableDeferred<Unit>()

            val datasource = object : StubDatasource() {
                override suspend fun watchHistory(session: DatasourceAuthSession, query: MediaQuery) =
                    DatasourceResult.Success(PagedResult(episodes, totalRecordCount = episodes.size), serverDate = ACTIVITY_DATE)

                override suspend fun favorites(session: DatasourceAuthSession, query: MediaQuery) =
                    DatasourceResult.Success(PagedResult(emptyList<SearchResult>(), totalRecordCount = 0), serverDate = ACTIVITY_DATE)

                override suspend fun details(session: DatasourceAuthSession, refs: List<MediaRef>) =
                    DatasourceResult.Success(refs.map { episodeDetails.getValue(it) })

                override suspend fun details(session: DatasourceAuthSession, ref: MediaRef): DatasourceResult<MediaDetail> {
                    if (ref.mediaId.value == "series-2") {
                        releaseMismatch.await()
                        // Missing required episode ep-2 => coversMembershipEpisodes returns false.
                        return DatasourceResult.Success(seriesDetail(seriesId = "series-2", episodeIds = listOf("other-ep")))
                    }
                    if (suspendedEntered.incrementAndGet() == 3) {
                        allSiblingsEntered.complete(Unit)
                    }
                    try {
                        CompletableDeferred<Unit>().await()
                    } catch (e: CancellationException) {
                        cancelledCount.incrementAndGet()
                        throw e
                    }
                    error("unreachable")
                }
            }

            val fixture = createFixture(datasource = datasource, refreshScope = backgroundScope, seriesHydrationConcurrency = 4)
            val sync = async { fixture.repository.synchronizeLibraryMembership(SERVER_ID) }
            allSiblingsEntered.await()
            releaseMismatch.complete(Unit)

            val failure = assertIs<DomainResult.Failure>(sync.await())
            val responseError = assertIs<DomainError.ResponseFailure>(failure.error)
            assertEquals(DomainErrorCode.MembershipMissingSeriesContext, responseError.code)
            assertEquals(3, cancelledCount.get())
            assertEquals(0L, fixture.cache.cachedMediaDetailQueries.countAll().executeAsOne())
        }
    }

    @Test
    fun staleWriteEpochRejectedAfterConcurrentSeriesHydrationAwaits() = runTest {
        val episodes = (0 until 4).map { idx -> episodeItem(id = "ep-$idx", seriesId = "series-$idx") }
        val episodeDetails = episodes.associate { ep ->
            ep.ref to episodeDetail(ep.ref.mediaId.value, requireNotNull(ep.seriesRef).mediaId.value)
        }
        val seriesDetails = (0 until 4).associate { idx ->
            val ref = MediaRef(SERVER_ID, MediaId("series-$idx"))
            ref to seriesDetail(seriesId = "series-$idx", episodeIds = listOf("ep-$idx"))
        }

        val coveringClears: List<Pair<String, suspend (SqlCacheLifecycle) -> Unit>> = listOf(
            "invalidateUser" to { lc -> lc.invalidateUser(SERVER_ID, USER_ID) },
            "invalidateServer" to { lc -> lc.invalidateServer(SERVER_ID) },
            "clearAll" to { lc -> lc.clearAll() },
        )

        for ((label, clearScope) in coveringClears) {
            val entered = AtomicInteger(0)
            val allInFlight = CompletableDeferred<Unit>()
            val releaseSeries = CompletableDeferred<Unit>()

            val datasource = object : StubDatasource() {
                override suspend fun watchHistory(session: DatasourceAuthSession, query: MediaQuery) =
                    DatasourceResult.Success(PagedResult(episodes, totalRecordCount = episodes.size), serverDate = ACTIVITY_DATE)

                override suspend fun favorites(session: DatasourceAuthSession, query: MediaQuery) =
                    DatasourceResult.Success(PagedResult(emptyList<SearchResult>(), totalRecordCount = 0), serverDate = ACTIVITY_DATE)

                override suspend fun details(session: DatasourceAuthSession, refs: List<MediaRef>) =
                    DatasourceResult.Success(refs.map { episodeDetails.getValue(it) })

                override suspend fun details(session: DatasourceAuthSession, ref: MediaRef): DatasourceResult<MediaDetail> {
                    if (entered.incrementAndGet() == 4) {
                        allInFlight.complete(Unit)
                    }
                    releaseSeries.await()
                    return DatasourceResult.Success(seriesDetails.getValue(ref))
                }
            }

            val fixture = createFixture(datasource = datasource, refreshScope = backgroundScope, seriesHydrationConcurrency = 4)
            val sync = async { fixture.repository.synchronizeLibraryMembership(SERVER_ID) }
            allInFlight.await()

            clearScope(fixture.sqlCacheLifecycle)
            releaseSeries.complete(Unit)

            val failure = assertIs<DomainResult.Failure>(sync.await())
            assertIs<DomainError.ExternalFailure>(failure.error, "[$label] Stale sync must fail after clear")
            assertEquals(0L, fixture.cache.cachedMediaDetailQueries.countAll().executeAsOne(), "[$label] No details may be written")
            assertTrue(
                fixture.cache.cachedMediaLibraryMembershipQueries.selectAllMediaIds(SERVER_ID.value, USER_ID.value).executeAsList().isEmpty(),
                "[$label] No membership rows may be written",
            )
            assertNull(
                fixture.cache.cachedMediaSyncWatermarkQueries.selectByScope(SERVER_ID.value, USER_ID.value).executeAsOneOrNull(),
                "[$label] Watermark must stay absent",
            )
            assertFalse(fixture.sqlCacheLifecycle.observeMembershipReady(SCOPE).first(), "[$label] Scope must not be marked ready")
        }
    }

    @Test
    fun hydrateMembershipEpisodesBatchesDetailAndUserStateQueriesAndHandlesHitMissCorrupt() = runTest {
        val seriesCount = 10
        val episodesPerSeries = 2
        val episodes = (0 until seriesCount).flatMap { s ->
            (0 until episodesPerSeries).map { e ->
                episodeItem(id = "ep-$s-$e", seriesId = "series-$s")
            }
        }
        val episodeDetails = episodes.associate { ep ->
            ep.ref to episodeDetail(ep.ref.mediaId.value, requireNotNull(ep.seriesRef).mediaId.value)
        }
        val seriesDetails = (0 until seriesCount).associate { s ->
            val ref = MediaRef(SERVER_ID, MediaId("series-$s"))
            ref to seriesDetail(seriesId = "series-$s", episodeIds = (0 until episodesPerSeries).map { e -> "ep-$s-$e" })
        }

        val fetchedBatchEpisodes = mutableListOf<MediaRef>()
        val fetchedSeriesRefs = CopyOnWriteArrayList<MediaRef>()
        val datasource = object : StubDatasource() {
            override suspend fun watchHistory(session: DatasourceAuthSession, query: MediaQuery) =
                DatasourceResult.Success(PagedResult(episodes, totalRecordCount = episodes.size), serverDate = ACTIVITY_DATE)

            override suspend fun favorites(session: DatasourceAuthSession, query: MediaQuery) =
                DatasourceResult.Success(PagedResult(emptyList<SearchResult>(), totalRecordCount = 0), serverDate = ACTIVITY_DATE)

            override suspend fun details(session: DatasourceAuthSession, refs: List<MediaRef>): DatasourceResult<List<MediaDetail>> {
                fetchedBatchEpisodes += refs
                return DatasourceResult.Success(refs.map { episodeDetails.getValue(it) })
            }

            override suspend fun details(session: DatasourceAuthSession, ref: MediaRef): DatasourceResult<MediaDetail> {
                fetchedSeriesRefs += ref
                return DatasourceResult.Success(seriesDetails.getValue(ref))
            }
        }

        val fixture = createFixture(datasource = datasource, refreshScope = backgroundScope, seriesHydrationConcurrency = 4)

        // Seed cache via first sync so all 20 episodes + 10 series are cached.
        assertIs<DomainResult.Success<Unit>>(fixture.repository.synchronizeLibraryMembership(SERVER_ID))

        // Warm cache sync: 0 single-row selectById, 2 batched selectByIds (1 episodes + 1 series), 2 batched effective-user-state queries.
        fixture.recorder.reset()
        assertIs<DomainResult.Success<Unit>>(fixture.repository.synchronizeLibraryMembership(SERVER_ID))
        assertEquals(0, fixture.recorder.queryCount("FROM CachedMediaDetail WHERE server_id = ? AND user_id = ? AND media_id = ?"))
        assertEquals(2, fixture.recorder.queryCount("FROM CachedMediaDetail WHERE server_id = ? AND user_id = ? AND media_id IN"))
        assertEquals(2, fixture.recorder.queryCount("state IN ('Pending', 'InFlight')"))

        // Corrupt 1 cached episode detail (malformed JSON), delete 1 episode detail (Miss),
        // corrupt 1 cached series detail (malformed JSON), and make 1 series detail incomplete (missing ep-3-1).
        fixture.cache.cachedMediaDetailQueries.insertOrReplace(
            SERVER_ID.value, USER_ID.value, "ep-0-0", "{not-valid-json", CachedMediaDetailPayload.VERSION, 1_000L,
        )
        fixture.cache.cachedMediaDetailQueries.deleteById(SERVER_ID.value, USER_ID.value, "ep-1-0")
        fixture.cache.cachedMediaDetailQueries.insertOrReplace(
            SERVER_ID.value, USER_ID.value, "series-2", "{corrupt-series", CachedMediaDetailPayload.VERSION, 1_000L,
        )
        val incompleteSeries = seriesDetail(seriesId = "series-3", episodeIds = listOf("ep-3-0"))
        fixture.cache.cachedMediaDetailQueries.insertOrReplace(
            SERVER_ID.value,
            USER_ID.value,
            "series-3",
            cachedMediaJson.encodeToString(incompleteSeries.toPayload()),
            CachedMediaDetailPayload.VERSION,
            1_000L,
        )

        fetchedBatchEpisodes.clear()
        fetchedSeriesRefs.clear()
        fixture.recorder.reset()

        assertIs<DomainResult.Success<Unit>>(fixture.repository.synchronizeLibraryMembership(SERVER_ID))

        // Only the corrupt + missing episodes were re-fetched; only the corrupt + incomplete series were re-fetched.
        assertEquals(
            setOf(MediaRef(SERVER_ID, MediaId("ep-0-0")), MediaRef(SERVER_ID, MediaId("ep-1-0"))),
            fetchedBatchEpisodes.toSet(),
        )
        assertEquals(
            setOf(MediaRef(SERVER_ID, MediaId("series-2")), MediaRef(SERVER_ID, MediaId("series-3"))),
            fetchedSeriesRefs.toSet(),
        )

        // Hydration itself uses exactly 2 batched selectByIds queries (1 episodes + 1 series) and 2 batched user-state queries.
        assertEquals(2, fixture.recorder.queryCount("FROM CachedMediaDetail WHERE server_id = ? AND user_id = ? AND media_id IN"))
        assertEquals(2, fixture.recorder.queryCount("state IN ('Pending', 'InFlight')"))
    }

    @Test
    fun rejectsNonPositiveSeriesHydrationConcurrency() = runTest {
        val datasource = StubDatasource()
        assertFailsWith<IllegalArgumentException> {
            createFixture(datasource = datasource, refreshScope = backgroundScope, seriesHydrationConcurrency = 0)
        }
        assertFailsWith<IllegalArgumentException> {
            createFixture(datasource = datasource, refreshScope = backgroundScope, seriesHydrationConcurrency = -2)
        }
    }

    private data class Fixture(
        val repository: CachingMediaRepository,
        val cache: YanamixCache,
        val sqlCacheLifecycle: SqlCacheLifecycle,
        val recorder: StatementRecorder,
    )

    private suspend fun createFixture(
        datasource: MediaDatasource,
        refreshScope: kotlinx.coroutines.CoroutineScope,
        clock: () -> Long = { 1_000L },
        seriesHydrationConcurrency: Int = MediaCacheMembership.DEFAULT_SERIES_HYDRATION_CONCURRENCY,
    ): Fixture {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(driver)
        val recorder = StatementRecorder()
        val wrappedDriver = recorder.wrap(driver)
        val cache = YanamixCache(wrappedDriver)
        val lifecycle = SqlCacheLifecycle(cache)
        val settingsStore = MemorySettingsStore()
        val tokenStore = MemoryTokenStore()
        settingsStore.writeString(
            "emby.servers",
            """{"servers":[{"id":"${SERVER_ID.value}","name":"Test","baseUrl":"https://example.test","type":"Emby","session":{"sessionId":"session-1","userId":"${USER_ID.value}","userName":"Tester"}}]}""",
        )
        tokenStore.write(RealServerRepository.tokenKey(SERVER_ID), "token-1")
        val repository = CachingMediaRepository(
            datasource = datasource,
            sqlCacheLifecycle = lifecycle,
            sharedScopeMediaGc = SharedScopeMediaGc(wrappedDriver),
            settingsStore = settingsStore,
            tokenStore = tokenStore,
            refreshScope = refreshScope,
            dataChangeBus = RealDataChangeBus(),
            clock = clock,
            storageContext = EmptyCoroutineContext,
            membershipSeriesHydrationConcurrency = seriesHydrationConcurrency,
        )
        return Fixture(repository, cache, lifecycle, recorder)
    }

    private data class RecordedStmt(val sql: String, val isQuery: Boolean, val boundStrings: List<String?>)

    private class StatementRecorder {
        val statements = CopyOnWriteArrayList<RecordedStmt>()

        fun reset() = statements.clear()

        fun queryCount(marker: String): Int =
            statements.count { it.isQuery && marker in it.sql.normalizeSql() }

        fun insertedDetailMediaIds(): List<String> =
            statements
                .filter { !it.isQuery && "INSERT OR REPLACE INTO CachedMediaDetail (" in it.sql.normalizeSql() }
                .mapNotNull { it.boundStrings.getOrNull(2) }

        fun wrap(delegate: SqlDriver): SqlDriver = object : SqlDriver by delegate {
            override fun execute(
                identifier: Int?,
                sql: String,
                parameters: Int,
                binders: (SqlPreparedStatement.() -> Unit)?,
            ): QueryResult<Long> {
                val captured = captureStrings(parameters, binders)
                statements += RecordedStmt(sql, isQuery = false, boundStrings = captured)
                return delegate.execute(identifier, sql, parameters, binders)
            }

            override fun <R> executeQuery(
                identifier: Int?,
                sql: String,
                mapper: (SqlCursor) -> QueryResult<R>,
                parameters: Int,
                binders: (SqlPreparedStatement.() -> Unit)?,
            ): QueryResult<R> {
                statements += RecordedStmt(sql, isQuery = true, boundStrings = emptyList())
                return delegate.executeQuery(identifier, sql, mapper, parameters, binders)
            }
        }

        private fun captureStrings(parameters: Int, binders: (SqlPreparedStatement.() -> Unit)?): List<String?> {
            if (binders == null || parameters == 0) return emptyList()
            val values = arrayOfNulls<String>(parameters)
            val spy = object : SqlPreparedStatement {
                override fun bindBytes(index: Int, bytes: ByteArray?) {}
                override fun bindLong(index: Int, long: Long?) {}
                override fun bindDouble(index: Int, double: Double?) {}
                override fun bindString(index: Int, string: String?) {
                    if (index in values.indices) values[index] = string
                }
                override fun bindBoolean(index: Int, boolean: Boolean?) {}
            }
            spy.binders()
            return values.toList()
        }
    }

    private open class StubDatasource : MediaDatasource {
        override val identity = DatasourceIdentity(DatasourceId("stub"), DatasourceKind.MediaServer, "Stub")
        override val capabilities = DatasourceCapabilities()
        override suspend fun testConnection(request: DatasourceConnectionRequest): DatasourceResult<Unit> = error("unused")
        override suspend fun authenticate(request: DatasourceAuthRequest): DatasourceResult<DatasourceAuthSession> = error("unused")
        override suspend fun restoreSession(session: DatasourceAuthSession): DatasourceResult<DatasourceAuthSession> =
            DatasourceResult.Success(session)
        override suspend fun logout(session: DatasourceAuthSession): DatasourceResult<Unit> = error("unused")
        override suspend fun libraries(session: DatasourceAuthSession, query: LibraryQuery): DatasourceResult<List<LibrarySummary>> = error("unused")
        override suspend fun latest(session: DatasourceAuthSession, query: MediaQuery): DatasourceResult<PagedResult<MediaItem>> = error("unused")
        override suspend fun browse(session: DatasourceAuthSession, query: MediaQuery): DatasourceResult<PagedResult<MediaItem>> = error("unused")
        override suspend fun genres(session: DatasourceAuthSession, query: GenreQuery): DatasourceResult<List<Genre>> = error("unused")
        override suspend fun search(session: DatasourceAuthSession, query: SearchQuery): DatasourceResult<PagedResult<MediaItem>> = error("unused")
        override suspend fun details(session: DatasourceAuthSession, ref: MediaRef): DatasourceResult<MediaDetail> = error("unused")
        override suspend fun personDetails(session: DatasourceAuthSession, ref: PersonRef): DatasourceResult<PersonDetail> = error("unused")
        override suspend fun setFavorite(session: DatasourceAuthSession, ref: MediaRef, favorite: Boolean): DatasourceResult<Unit> = error("unused")
        override suspend fun playback(session: DatasourceAuthSession, request: DatasourcePlaybackRequest): DatasourceResult<DatasourcePlayback> = error("unused")
        override fun playbackReporter(session: DatasourceAuthSession): DatasourcePlaybackReporter? = null
    }

    private class MemorySettingsStore : SettingsStore {
        private val strings = mutableMapOf<String, String>()
        private val booleans = mutableMapOf<String, Boolean>()
        override suspend fun readString(key: String): String? = strings[key]
        override suspend fun writeString(key: String, value: String?) {
            if (value == null) strings.remove(key) else strings[key] = value
        }
        override suspend fun readBoolean(key: String): Boolean? = booleans[key]
        override suspend fun writeBoolean(key: String, value: Boolean?) {
            if (value == null) booleans.remove(key) else booleans[key] = value
        }
    }

    private class MemoryTokenStore : TokenStore {
        private val values = mutableMapOf<String, String>()
        override suspend fun read(key: String): String? = values[key]
        override suspend fun write(key: String, value: String?) {
            if (value == null) values.remove(key) else values[key] = value
        }
    }

    private fun movieItem(id: String, isFavorite: Boolean, resumePositionMs: Long?): MediaItem = MediaItem(
        ref = MediaRef(SERVER_ID, MediaId(id)),
        title = "Movie $id",
        type = MediaType.Movie,
        libraryId = LIBRARY_ID,
        images = listOf(MediaImage("img-$id")),
        isFavorite = isFavorite,
        watchedState = if (resumePositionMs != null) {
            WatchedState(SERVER_ID, USER_ID, MediaId(id), WatchStatus.InProgress)
        } else {
            WatchedState(SERVER_ID, USER_ID, MediaId(id), WatchStatus.Unwatched)
        },
    )

    private fun episodeItem(id: String, seriesId: String): MediaItem = MediaItem(
        ref = MediaRef(SERVER_ID, MediaId(id)),
        title = "Episode $id",
        type = MediaType.Episode,
        libraryId = LIBRARY_ID,
        seriesRef = MediaRef(SERVER_ID, MediaId(seriesId)),
        seriesTitle = "Series $seriesId",
        seasonNumber = 1,
        episodeNumber = 1,
        images = listOf(MediaImage("img-$id")),
        isFavorite = false,
        watchedState = WatchedState(SERVER_ID, USER_ID, MediaId(id), WatchStatus.InProgress),
    )

    private fun episodeDetail(id: String, seriesId: String): MediaDetail = MediaDetail(
        ref = MediaRef(SERVER_ID, MediaId(id)),
        title = "Episode $id",
        type = MediaType.Episode,
        libraryId = LIBRARY_ID,
        seriesId = MediaId(seriesId),
        isFavorite = false,
        watchedState = WatchedState(SERVER_ID, USER_ID, MediaId(id), WatchStatus.InProgress),
    )

    private fun seriesDetail(seriesId: String, episodeIds: List<String>): MediaDetail = MediaDetail(
        ref = MediaRef(SERVER_ID, MediaId(seriesId)),
        title = "Series $seriesId",
        type = MediaType.Series,
        libraryId = LIBRARY_ID,
        isFavorite = false,
        watchedState = WatchedState(SERVER_ID, USER_ID, MediaId(seriesId), WatchStatus.Unwatched),
        seasons = listOf(SeasonSummary(id = MediaId("$seriesId-s1"), title = "Season 1", seasonNumber = 1, episodeCount = episodeIds.size)),
        episodes = episodeIds.mapIndexed { idx, epId ->
            EpisodeSummary(
                id = MediaId(epId),
                title = "Episode $epId",
                seasonNumber = 1,
                episodeNumber = idx + 1,
                isFavorite = false,
                watchedState = WatchedState(SERVER_ID, USER_ID, MediaId(epId), WatchStatus.InProgress),
            )
        },
    )

    private companion object {
        val SERVER_ID = ServerId("server-1")
        val USER_ID = UserId("user-1")
        val LIBRARY_ID = LibraryId("library-1")
        val SCOPE = CacheScope(SERVER_ID, USER_ID)
        val ACTIVITY_DATE = Instant.parse("2026-08-30T10:00:00Z")
    }
}

private fun String.normalizeSql(): String = trim().replace(Regex("\\s+"), " ")
