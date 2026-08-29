package me.paxton.yanamix.data.media

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import me.paxton.yanamix.data.cache.CachedMediaDetailPayload
import me.paxton.yanamix.data.cache.CachedPersonDetailPayload
import me.paxton.yanamix.data.cache.SqlCacheLifecycle
import me.paxton.yanamix.data.cache.YanamixCache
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
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PersonId
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.media.CachePolicy
import me.paxton.yanamix.domain.media.EpisodeSummary
import me.paxton.yanamix.domain.media.ExternalIdSource
import me.paxton.yanamix.domain.media.ExternalLink
import me.paxton.yanamix.domain.media.Genre
import me.paxton.yanamix.domain.media.GenreId
import me.paxton.yanamix.domain.media.MediaChapter
import me.paxton.yanamix.domain.media.MediaCredit
import me.paxton.yanamix.domain.media.SeasonSummary
import me.paxton.yanamix.domain.media.GenreQuery
import me.paxton.yanamix.domain.media.LibraryQuery
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.media.MediaCollectionCounts
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaImage
import me.paxton.yanamix.domain.media.MediaImageKind
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.media.MediaSort
import me.paxton.yanamix.domain.media.MediaSortField
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.PageRequest
import me.paxton.yanamix.domain.media.PersonDetail
import me.paxton.yanamix.domain.media.PersonSearchItem
import me.paxton.yanamix.domain.media.SearchQuery
import me.paxton.yanamix.domain.media.SearchResult
import me.paxton.yanamix.domain.media.SortDirection
import me.paxton.yanamix.domain.playback.PlaybackPosition
import me.paxton.yanamix.domain.playback.WatchStatus
import me.paxton.yanamix.domain.playback.WatchedState
import me.paxton.yanamix.domain.repository.CachedContentKind
import me.paxton.yanamix.domain.repository.DataChangeBus
import me.paxton.yanamix.domain.repository.DataChangeEvent
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.logging.currentTraceId
import me.paxton.yanamix.platform.api.logging.withNewTrace
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore

class CachingMediaRepositoryTest {
    @Test
    fun storageWorkLeavesTheCallerThread() = runTest {
        // 页面 Holder 的作用域派生自 Compose 主线程调度器，而 SQLDelight 查询 + DTO→domain 映射是阻塞调用。
        // 本仓储此前全树没有一处 withContext，缓存读因此跑在 UI 线程上、落在页面推入动画那几帧内。
        // 这里用一个具名单线程调度器代替生产的 Dispatchers.IO，断言工作确实换了线程。
        val executor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "yanamix-storage-probe")
        }
        try {
            val observedThreads = mutableSetOf<String>()
            val fixture = fixture(
                withSession = true,
                // clock() 在 withStorageErrorMapping 内部被调用（isStale / 快照写入），可当线程探针用。
                clock = {
                    observedThreads += Thread.currentThread().name
                    1_000L
                },
                storageContext = executor.asCoroutineDispatcher(),
            )

            assertSuccess(fixture.repository.libraries(LibraryQuery(serverId)))

            assertEquals(setOf("yanamix-storage-probe"), observedThreads)
            assertTrue(Thread.currentThread().name != "yanamix-storage-probe")
        } finally {
            executor.shutdown()
        }
    }

    @Test
    fun cacheOnlyMissesNeverCallDatasource() = runTest {
        val datasource = CountingMediaDatasource()
        val fixture = fixture(datasource = datasource, withSession = true)

        assertIs<DomainError.NotFound>(assertFailure(fixture.repository.libraries(LibraryQuery(serverId, cachePolicy = CachePolicy.CacheOnly))))
        assertIs<DomainError.NotFound>(assertFailure(fixture.repository.latest(MediaQuery(serverId, cachePolicy = CachePolicy.CacheOnly))))
        assertIs<DomainError.NotFound>(assertFailure(fixture.repository.browse(MediaQuery(serverId, cachePolicy = CachePolicy.CacheOnly))))
        assertIs<DomainError.NotFound>(
            assertFailure(
                fixture.repository.genres(GenreQuery(serverId, libraryId, cachePolicy = CachePolicy.CacheOnly)),
            ),
        )

        assertEquals(0, datasource.totalCacheableCalls)
    }

    @Test
    fun serverCardOverviewCapabilitiesUseTheStoredSessionInProductionRepository() = runTest {
        val datasource = CountingMediaDatasource()
        val fixture = fixture(datasource = datasource, withSession = true)

        val counts = assertSuccess(fixture.repository.collectionCounts(serverId))
        val lastPlayed = assertSuccess(fixture.repository.lastPlayedDate(serverId))

        assertEquals(12, counts.movieCount)
        assertEquals(7, counts.seriesCount)
        assertEquals(kotlin.time.Instant.parse("2026-07-10T08:00:00Z"), lastPlayed)
        assertEquals("user-1", datasource.collectionCountUserId)
        assertEquals("user-1", datasource.lastPlayedUserId)
    }

    @Test
    fun serverCardOverviewCapabilitiesWithoutStoredSessionAreUnauthorized() = runTest {
        val datasource = CountingMediaDatasource()
        val fixture = fixture(datasource = datasource, withSession = false)

        assertIs<DomainError.Unauthorized>(assertFailure(fixture.repository.collectionCounts(serverId)))
        assertIs<DomainError.Unauthorized>(assertFailure(fixture.repository.lastPlayedDate(serverId)))
        assertEquals(null, datasource.collectionCountUserId)
        assertEquals(null, datasource.lastPlayedUserId)
    }

    @Test
    fun storageCancellationIsNotMappedToDomainFailure() = runTest {
        val cancellation = CancellationException("cancelled storage read")
        val fixture = fixture(
            settingsStore = object : MemorySettingsStore() {
                override suspend fun readString(key: String): String? = throw cancellation
            },
        )

        val thrown = assertFailsWith<CancellationException> {
            fixture.repository.libraries(LibraryQuery(serverId))
        }

        assertEquals("cancelled storage read", thrown.message)
    }

    @Test
    fun usersOnTheSameServerKeepIndependentLibrarySnapshots() = runTest {
        val userOneLibrary = LibrarySummary(
            id = libraryId,
            serverId = serverId,
            name = "User One",
            supportedTypes = setOf(MediaType.Movie),
        )
        val userTwoLibrary = LibrarySummary(
            id = LibraryId("library-2"),
            serverId = serverId,
            name = "User Two",
            supportedTypes = setOf(MediaType.Series),
        )
        val datasource = CountingMediaDatasource(libraryItems = listOf(userOneLibrary))
        val fixture = fixture(datasource = datasource, withSession = true)

        assertEquals(listOf(userOneLibrary), assertSuccess(fixture.repository.libraries(LibraryQuery(serverId))))
        assertEquals(1, datasource.libraryCalls)

        writeStoredSession(fixture.settingsStore, fixture.tokenStore, userId = "user-2")
        assertIs<DomainError.NotFound>(
            assertFailure(
                fixture.repository.libraries(
                    LibraryQuery(serverId, cachePolicy = CachePolicy.CacheOnly),
                ),
            ),
        )
        assertEquals(1, datasource.libraryCalls)

        datasource.libraryItems = listOf(userTwoLibrary)
        assertEquals(listOf(userTwoLibrary), assertSuccess(fixture.repository.libraries(LibraryQuery(serverId))))
        assertEquals(2, datasource.libraryCalls)

        writeStoredSession(fixture.settingsStore, fixture.tokenStore, userId = "user-1")
        assertEquals(
            listOf(userOneLibrary),
            assertSuccess(
                fixture.repository.libraries(
                    LibraryQuery(serverId, cachePolicy = CachePolicy.CacheOnly),
                ),
            ),
        )
        assertEquals(2, datasource.libraryCalls)
    }

    @Test
    fun genreSnapshotsAreBoundToTheirExactCacheKey() = runTest {
        val first = genre("genre-1", "Action")
        val second = genre("genre-2", "Drama")
        val datasource = CountingMediaDatasource(genreItems = listOf(first))
        val logger = RecordingAppLogger()
        val fixture = fixture(datasource = datasource, withSession = true, logger = logger)
        val query = GenreQuery(serverId, libraryId)

        assertEquals(listOf(first), assertSuccess(fixture.repository.genres(query)))
        datasource.genreItems = listOf(second)
        assertEquals(listOf(second), assertSuccess(fixture.repository.genres(query.copy(cachePolicy = CachePolicy.ForceRefresh))))
        assertEquals(listOf(second), assertSuccess(fixture.repository.genres(query.copy(cachePolicy = CachePolicy.CacheOnly))))
        assertEquals(2, datasource.genreCalls)
    }

    @Test
    fun concurrentColdMissesShareOneDatasourceRequest() = runTest {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var calls = 0
        val expected = listOf(library("library-1", "Shared"))
        val base = CountingMediaDatasource()
        val datasource = object : MediaDatasource by base {
            override suspend fun libraries(
                session: DatasourceAuthSession,
                query: LibraryQuery,
            ): DatasourceResult<List<LibrarySummary>> {
                calls += 1
                entered.complete(Unit)
                release.await()
                return DatasourceResult.Success(expected)
            }
        }
        val logger = RecordingAppLogger()
        val fixture = fixture(datasource = datasource, withSession = true, logger = logger)

        val first = async { fixture.repository.libraries(LibraryQuery(serverId)) }
        entered.await()
        val second = async { fixture.repository.libraries(LibraryQuery(serverId)) }
        testScheduler.runCurrent()

        assertEquals(1, calls)
        release.complete(Unit)
        assertEquals(expected, assertSuccess(first.await()))
        assertEquals(expected, assertSuccess(second.await()))
        assertEquals(1, calls)
    }

    @Test
    fun concurrentDifferentBrowseIdentitiesDoNotFailStorageWrites() = runTest {
        val executor = Executors.newFixedThreadPool(2) { runnable ->
            Thread(runnable, "yanamix-storage-concurrency")
        }
        val bothEntered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val enteredCount = AtomicInteger()
        val expected = (1..24).map { index -> mediaItem("media-$index", "Media $index") }
        val base = CountingMediaDatasource(browseItems = expected)
        val datasource = object : MediaDatasource by base {
            override suspend fun browse(
                session: DatasourceAuthSession,
                query: MediaQuery,
            ): DatasourceResult<PagedResult<MediaItem>> {
                if (enteredCount.incrementAndGet() == 2) bothEntered.complete(Unit)
                release.await()
                return DatasourceResult.Success(PagedResult(expected))
            }
        }
        try {
            val fixture = fixture(
                datasource = datasource,
                withSession = true,
                storageContext = executor.asCoroutineDispatcher(),
            )
            val firstQuery = MediaQuery(
                serverId = serverId,
                libraryId = LibraryId("library-1"),
                mediaTypes = setOf(MediaType.Movie),
                cachePolicy = CachePolicy.ForceRefresh,
            )
            val secondQuery = firstQuery.copy(libraryId = LibraryId("library-2"))

            val first = async { fixture.repository.browse(firstQuery) }
            val second = async { fixture.repository.browse(secondQuery) }
            bothEntered.await()
            release.complete(Unit)

            val results = listOf(first.await(), second.await())
            val failures = results.filterIsInstance<DomainResult.Failure>()
            assertTrue(
                failures.isEmpty(),
                failures.joinToString { failure ->
                    val error = failure.error
                    if (error is DomainError.ExternalFailure) "${error.message} cause=${error.cause}" else error.message
                },
            )
            results.forEach { result -> assertEquals(expected, assertSuccess(result)) }
        } finally {
            executor.shutdown()
        }
    }

    @Test
    fun sessionChangeDuringRequestPreventsOldSessionSnapshotFromBeingCommitted() = runTest {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var requestUserId: String? = null
        val expected = listOf(library("library-1", "User One"))
        val base = CountingMediaDatasource()
        val datasource = object : MediaDatasource by base {
            override suspend fun libraries(
                session: DatasourceAuthSession,
                query: LibraryQuery,
            ): DatasourceResult<List<LibrarySummary>> {
                requestUserId = session.user.id.value
                entered.complete(Unit)
                release.await()
                return DatasourceResult.Success(expected)
            }
        }
        val logger = RecordingAppLogger()
        val fixture = fixture(datasource = datasource, withSession = true, logger = logger)

        val request = async { fixture.repository.libraries(LibraryQuery(serverId)) }
        entered.await()
        writeStoredSession(fixture.settingsStore, fixture.tokenStore, userId = "user-2")
        release.complete(Unit)

        assertIs<DomainError.ExternalFailure>(assertFailure(request.await()))
        assertEquals("user-1", requestUserId)
        assertIs<DomainError.NotFound>(
            assertFailure(
                fixture.repository.libraries(
                    LibraryQuery(serverId, cachePolicy = CachePolicy.CacheOnly),
                ),
            ),
        )
        val rejection = logger.entries.single { entry ->
            entry.context?.extras?.get(LogContext.EXTRA_CACHE_COMMIT_REJECTION) == "session_changed"
        }
        assertEquals(
            CacheRefreshIntent.DefaultMiss.name,
            rejection.context?.extras?.get(LogContext.EXTRA_CACHE_INTENT),
        )
        writeStoredSession(fixture.settingsStore, fixture.tokenStore, userId = "user-1")
        assertIs<DomainError.NotFound>(
            assertFailure(
                fixture.repository.libraries(
                    LibraryQuery(serverId, cachePolicy = CachePolicy.CacheOnly),
                ),
            ),
        )
    }

    @Test
    fun forceRefreshPreventsOlderStaleRefreshFromOverwritingItsSnapshot() = runTest {
        var now = 0L
        var calls = 0
        val staleEntered = CompletableDeferred<Unit>()
        val staleRelease = CompletableDeferred<Unit>()
        val forceEntered = CompletableDeferred<Unit>()
        val forceRelease = CompletableDeferred<Unit>()
        val base = CountingMediaDatasource()
        val logger = RecordingAppLogger()
        val datasource = object : MediaDatasource by base {
            override suspend fun libraries(
                session: DatasourceAuthSession,
                query: LibraryQuery,
            ): DatasourceResult<List<LibrarySummary>> = when (++calls) {
                1 -> DatasourceResult.Success(listOf(library("library-1", "Initial")))
                2 -> {
                    staleEntered.complete(Unit)
                    staleRelease.await()
                    DatasourceResult.Success(listOf(library("library-1", "Old background")))
                }
                else -> {
                    forceEntered.complete(Unit)
                    forceRelease.await()
                    DatasourceResult.Success(listOf(library("library-1", "Foreground")))
                }
            }
        }
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            clock = { now },
            cacheMaxAgeMs = 1L,
            logger = logger,
        )
        val query = LibraryQuery(serverId)

        assertEquals("Initial", assertSuccess(fixture.repository.libraries(query)).single().name)
        now = 2L
        assertEquals("Initial", assertSuccess(fixture.repository.libraries(query)).single().name)
        staleEntered.await()

        val foreground = async {
            fixture.repository.libraries(query.copy(cachePolicy = CachePolicy.ForceRefresh))
        }
        forceEntered.await()
        forceRelease.complete(Unit)
        assertEquals("Foreground", assertSuccess(foreground.await()).single().name)

        staleRelease.complete(Unit)
        testScheduler.runCurrent()
        assertTrue(
            logger.entries.none {
                it.message.startsWith("后台刷新成功") &&
                    it.context?.extras?.get(LogContext.EXTRA_REFRESH_STATUS) == LogContext.REFRESH_STATUS_SUCCESS
            },
        )
        assertEquals(
            "Foreground",
            assertSuccess(
                fixture.repository.libraries(query.copy(cachePolicy = CachePolicy.CacheOnly)),
            ).single().name,
        )
        assertEquals(3, calls)
    }

    @Test
    fun libraryMediaTypeOrderIsCanonicalAndDifferentFiltersDoNotCollide() = runTest {
        val library = library("library-1", "Movies")
        val datasource = CountingMediaDatasource(libraryItems = listOf(library))
        val fixture = fixture(datasource = datasource, withSession = true)
        val movieAndSeries = linkedSetOf(MediaType.Movie, MediaType.Series)
        val seriesAndMovie = linkedSetOf(MediaType.Series, MediaType.Movie)

        assertEquals(
            listOf(library),
            assertSuccess(fixture.repository.libraries(LibraryQuery(serverId, movieAndSeries))),
        )
        assertEquals(
            listOf(library),
            assertSuccess(
                fixture.repository.libraries(
                    LibraryQuery(serverId, seriesAndMovie, CachePolicy.CacheOnly),
                ),
            ),
        )
        assertIs<DomainError.NotFound>(
            assertFailure(
                fixture.repository.libraries(
                    LibraryQuery(serverId, setOf(MediaType.Movie), CachePolicy.CacheOnly),
                ),
            ),
        )
        assertEquals(1, datasource.libraryCalls)
    }

    @Test
    fun latestQueryDimensionsKeepIndependentSnapshots() = runTest {
        val datasource = CountingMediaDatasource()
        val fixture = fixture(datasource = datasource, withSession = true)
        val baseQuery = MediaQuery(serverId)
        val variants = listOf(
            baseQuery.copy(libraryId = libraryId),
            baseQuery.copy(genreId = GenreId("genre-1")),
            baseQuery.copy(recursive = true),
            baseQuery.copy(mediaTypes = setOf(MediaType.Series)),
            baseQuery.copy(sort = MediaSort(MediaSortField.ReleaseDate, SortDirection.Descending)),
            baseQuery.copy(page = PageRequest(offset = 10, limit = 20)),
            baseQuery.copy(favoritePeople = true),
        )

        datasource.latestItems = listOf(mediaItem("base", "Base"))
        assertEquals("Base", assertSuccess(fixture.repository.latest(baseQuery)).single().title)

        variants.forEachIndexed { index, query ->
            assertIs<DomainError.NotFound>(
                assertFailure(fixture.repository.latest(query.copy(cachePolicy = CachePolicy.CacheOnly))),
            )
            datasource.latestItems = listOf(mediaItem("variant-$index", "Variant $index"))
            assertEquals("Variant $index", assertSuccess(fixture.repository.latest(query)).single().title)
        }

        assertEquals(
            "Base",
            assertSuccess(fixture.repository.latest(baseQuery.copy(cachePolicy = CachePolicy.CacheOnly))).single().title,
        )
        assertEquals(variants.size + 1, datasource.latestCalls)
    }

    @Test
    fun libraryRefreshReplacesMembershipAndImageKinds() = runTest {
        val original = library(
            id = "library-1",
            name = "Original",
            images = listOf(
                MediaImage("primary-old", kind = MediaImageKind.Primary),
                MediaImage("backdrop-old", kind = MediaImageKind.Backdrop),
            ),
        )
        val removed = library(
            id = "library-2",
            name = "Removed",
            images = listOf(MediaImage("removed-primary", kind = MediaImageKind.Primary)),
        )
        val datasource = CountingMediaDatasource(libraryItems = listOf(original, removed))
        val fixture = fixture(datasource = datasource, withSession = true)

        assertEquals(2, assertSuccess(fixture.repository.libraries(LibraryQuery(serverId))).size)

        val refreshed = original.copy(
            name = "Refreshed",
            images = listOf(MediaImage("primary-new", kind = MediaImageKind.Primary)),
        )
        datasource.libraryItems = listOf(refreshed)
        assertEquals(
            listOf(refreshed),
            assertSuccess(
                fixture.repository.libraries(
                    LibraryQuery(serverId, cachePolicy = CachePolicy.ForceRefresh),
                ),
            ),
        )
        assertEquals(
            listOf(refreshed),
            assertSuccess(
                fixture.repository.libraries(
                    LibraryQuery(serverId, cachePolicy = CachePolicy.CacheOnly),
                ),
            ),
        )
        assertEquals(1L, fixture.cache.cachedMediaImageQueries.countAll().executeAsOne())
    }

    @Test
    fun itemRefreshReplacesMembershipAndImageKinds() = runTest {
        val original = mediaItem(
            id = "media-1",
            title = "Original",
            images = listOf(
                MediaImage("primary-old", kind = MediaImageKind.Primary),
                MediaImage("backdrop-old", kind = MediaImageKind.Backdrop),
            ),
        )
        val datasource = CountingMediaDatasource(
            browseItems = listOf(original, mediaItem("media-2", "Removed")),
        )
        val fixture = fixture(datasource = datasource, withSession = true)
        val query = MediaQuery(serverId)

        assertEquals(2, assertSuccess(fixture.repository.browse(query)).size)

        val refreshed = original.copy(
            title = "Refreshed",
            images = listOf(MediaImage("primary-new", kind = MediaImageKind.Primary)),
        )
        datasource.browseItems = listOf(refreshed)
        assertEquals(
            listOf(refreshed),
            assertSuccess(fixture.repository.browse(query.copy(cachePolicy = CachePolicy.ForceRefresh))),
        )
        assertEquals(
            listOf(refreshed),
            assertSuccess(fixture.repository.browse(query.copy(cachePolicy = CachePolicy.CacheOnly))),
        )
    }

    @Test
    fun repeatedSnapshotsRemoveUnreferencedRowsAndKeepSharedRows() = runTest {
        val shared = mediaItem(
            id = "shared",
            title = "Shared",
            images = listOf(MediaImage("shared-primary", kind = MediaImageKind.Primary)),
        )
        val removed = mediaItem(
            id = "removed",
            title = "Removed",
            images = listOf(MediaImage("removed-primary", kind = MediaImageKind.Primary)),
        )
        val current = mediaItem(
            id = "current",
            title = "Current",
            images = listOf(MediaImage("current-primary", kind = MediaImageKind.Primary)),
        )
        val datasource = CountingMediaDatasource(browseItems = listOf(shared))
        val fixture = fixture(datasource = datasource, withSession = true)
        val browseQuery = MediaQuery(serverId, cachePolicy = CachePolicy.ForceRefresh)
        val latestQuery = MediaQuery(serverId, cachePolicy = CachePolicy.ForceRefresh)

        assertEquals(listOf(shared), assertSuccess(fixture.repository.browse(browseQuery)))

        datasource.latestItems = listOf(removed)
        assertEquals(listOf(removed), assertSuccess(fixture.repository.latest(latestQuery)))

        datasource.latestItems = listOf(current)
        assertEquals(listOf(current), assertSuccess(fixture.repository.latest(latestQuery)))

        assertEquals(2L, fixture.cache.cachedMediaItemQueries.countAll().executeAsOne())
        assertEquals(2L, fixture.cache.cachedMediaImageQueries.countAll().executeAsOne())
        assertEquals(
            listOf(shared),
            assertSuccess(fixture.repository.browse(browseQuery.copy(cachePolicy = CachePolicy.CacheOnly))),
        )

        datasource.browseItems = emptyList()
        assertEquals(emptyList(), assertSuccess(fixture.repository.browse(browseQuery)))

        assertEquals(1L, fixture.cache.cachedMediaItemQueries.countAll().executeAsOne())
        assertEquals(1L, fixture.cache.cachedMediaImageQueries.countAll().executeAsOne())
        assertEquals(
            listOf(current),
            assertSuccess(fixture.repository.latest(latestQuery.copy(cachePolicy = CachePolicy.CacheOnly))),
        )
    }

    @Test
    fun browseCacheRoundTripKeepsGenresContentRatingAndTags() = runTest {
        // 推荐信息行 / 亲和度依赖 genres、contentRating、tags；缓存读写不得丢弃。
        val item = MediaItem(
            ref = MediaRef(serverId, MediaId("media-meta")),
            title = "Meta Movie",
            type = MediaType.Movie,
            libraryId = libraryId,
            contentRating = "PG-13",
            genres = listOf("Action", "Sci-Fi"),
            tags = listOf("space", "future"),
            communityRating = 8.5,
        )
        val datasource = CountingMediaDatasource(browseItems = listOf(item))
        val fixture = fixture(datasource = datasource, withSession = true)
        val query = MediaQuery(serverId)

        assertEquals(listOf(item), assertSuccess(fixture.repository.browse(query)))
        assertEquals(1, datasource.browseCalls)

        val cached = assertSuccess(fixture.repository.browse(query.copy(cachePolicy = CachePolicy.CacheOnly)))
        assertEquals(1, datasource.browseCalls, "CacheOnly 不得再打网络")
        val restored = cached.single()
        assertEquals(listOf("Action", "Sci-Fi"), restored.genres)
        assertEquals("PG-13", restored.contentRating)
        assertEquals(listOf("space", "future"), restored.tags)
        assertEquals(8.5, restored.communityRating)
    }

    @Test
    fun differentMediaCacheKeysKeepTheirOwnCompleteImageSets() = runTest {
        val browse = mediaItem(
            id = "shared-image-media",
            title = "Browse",
            images = listOf(
                MediaImage("browse-primary", kind = MediaImageKind.Primary),
                MediaImage("browse-backdrop", kind = MediaImageKind.Backdrop),
            ),
        )
        val latest = browse.copy(
            title = "Latest",
            images = listOf(MediaImage("latest-primary", kind = MediaImageKind.Primary)),
        )
        val datasource = CountingMediaDatasource(browseItems = listOf(browse), latestItems = listOf(latest))
        val fixture = fixture(datasource = datasource, withSession = true)
        val browseQuery = MediaQuery(serverId, cachePolicy = CachePolicy.ForceRefresh)
        val latestQuery = MediaQuery(serverId, cachePolicy = CachePolicy.ForceRefresh)

        assertSuccess(fixture.repository.browse(browseQuery))
        assertSuccess(fixture.repository.latest(latestQuery))

        assertEquals(
            browse.images.toSet(),
            assertSuccess(fixture.repository.browse(browseQuery.copy(cachePolicy = CachePolicy.CacheOnly))).single().images.toSet(),
        )
        assertEquals(
            latest.images.toSet(),
            assertSuccess(fixture.repository.latest(latestQuery.copy(cachePolicy = CachePolicy.CacheOnly))).single().images.toSet(),
        )

        datasource.latestItems = emptyList()
        assertEquals(emptyList(), assertSuccess(fixture.repository.latest(latestQuery)))
        assertEquals(
            browse.images.toSet(),
            assertSuccess(fixture.repository.browse(browseQuery.copy(cachePolicy = CachePolicy.CacheOnly))).single().images.toSet(),
            "清空 Latest 自身贡献不得删除 Browse 的完整图片集合",
        )
    }

    @Test
    fun sparseWatchHistoryUpdatePreservesCanonicalMediaFieldsAndImages() = runTest {
        val canonical = MediaItem(
            ref = MediaRef(serverId, MediaId("shared-media")),
            title = "Canonical Movie",
            type = MediaType.Movie,
            libraryId = libraryId,
            overview = "Long overview",
            productionYear = 2024,
            images = listOf(MediaImage("primary-url", kind = MediaImageKind.Primary)),
            genres = listOf("Drama"),
            contentRating = "PG-13",
        )
        val watch = MediaItem(
            ref = canonical.ref,
            title = canonical.title,
            type = canonical.type,
            overview = "Sparse response overview",
            productionYear = 1999,
            images = listOf(MediaImage("sparse-primary", kind = MediaImageKind.Primary)),
            genres = listOf("Sparse"),
            watchedState = WatchedState(
                serverId = serverId,
                userId = UserId("user-1"),
                mediaId = canonical.ref.mediaId,
                status = WatchStatus.InProgress,
                position = PlaybackPosition(30.seconds, 120.seconds),
            ),
        )
        val datasource = CountingMediaDatasource(
            browseItems = listOf(canonical),
            watchHistoryItems = listOf(watch),
        )
        val fixture = fixture(datasource = datasource, withSession = true)

        assertSuccess(fixture.repository.browse(MediaQuery(serverId, cachePolicy = CachePolicy.ForceRefresh)))
        assertSuccess(fixture.repository.watchHistory(MediaQuery(serverId, cachePolicy = CachePolicy.ForceRefresh)))

        val restored = assertSuccess(
            fixture.repository.browse(MediaQuery(serverId, cachePolicy = CachePolicy.CacheOnly)),
        ).single()
        assertEquals("Long overview", restored.overview)
        assertEquals(2024, restored.productionYear)
        assertEquals(listOf("Drama"), restored.genres)
        assertEquals("PG-13", restored.contentRating)
        assertEquals(listOf(MediaImage("primary-url", kind = MediaImageKind.Primary)), restored.images)
        assertEquals(WatchStatus.InProgress, restored.watchedState?.status)
        assertEquals(30.seconds, restored.watchedState?.position?.position)
    }

    @Test
    fun repeatedSparseWatchHistoryRefreshKeepsItsExistingImageContribution() = runTest {
        val first = mediaItem(
            "watch-image-media",
            "Watched",
            images = listOf(MediaImage("watch-primary", kind = MediaImageKind.Primary)),
        )
        val sparse = first.copy(images = emptyList(), watchedState = WatchedState(
            serverId = serverId,
            userId = userId,
            mediaId = first.ref.mediaId,
            status = WatchStatus.InProgress,
        ))
        val datasource = CountingMediaDatasource(
            browseItems = listOf(first),
            watchHistoryItems = listOf(first),
        )
        val fixture = fixture(datasource = datasource, withSession = true)
        val browseQuery = MediaQuery(serverId, cachePolicy = CachePolicy.ForceRefresh)
        val query = MediaQuery(
            serverId,
            mediaTypes = setOf(MediaType.Movie),
            cachePolicy = CachePolicy.ForceRefresh,
        )

        assertSuccess(fixture.repository.browse(browseQuery))
        assertSuccess(fixture.repository.watchHistory(query))
        datasource.watchHistoryItems = listOf(sparse)
        assertSuccess(fixture.repository.watchHistory(query))

        val cached = assertSuccess(
            fixture.repository.browse(browseQuery.copy(cachePolicy = CachePolicy.CacheOnly)),
        ).single()
        assertEquals(first.images, cached.images)
        assertEquals(WatchStatus.InProgress, cached.watchedState?.status)
        assertEquals(
            first.images,
            assertSuccess(fixture.repository.watchHistory(query.copy(cachePolicy = CachePolicy.CacheOnly))).single().images,
            "WatchHistory 空图片刷新应保留自身既有图片贡献",
        )
    }

    @Test
    fun watchHistoryCacheRoundTripPreservesItsOwnImagesWhenNoCanonicalSourceExists() = runTest {
        val item = mediaItem(
            "watch-only-media",
            "Watch Only",
            images = listOf(
                MediaImage("watch-primary", kind = MediaImageKind.Primary),
                MediaImage("watch-thumbnail", kind = MediaImageKind.Thumbnail),
            ),
        )
        val datasource = CountingMediaDatasource(watchHistoryItems = listOf(item))
        val fixture = fixture(datasource = datasource, withSession = true)
        val query = MediaQuery(serverId, cachePolicy = CachePolicy.ForceRefresh)

        assertEquals(item.images, assertSuccess(fixture.repository.watchHistory(query)).single().images)

        val cached = assertSuccess(
            fixture.repository.watchHistory(query.copy(cachePolicy = CachePolicy.CacheOnly)),
        ).single()

        assertEquals(item.images, cached.images)
    }

    @Test
    fun removingWatchHistoryItemDeletesOnlyItsOwnImageContribution() = runTest {
        val item = mediaItem(
            "watch-removed-media",
            "Removed From Continue Watching",
            images = listOf(MediaImage("shared-primary", kind = MediaImageKind.Primary)),
        )
        val datasource = CountingMediaDatasource(
            browseItems = listOf(item),
            watchHistoryItems = listOf(item),
        )
        val fixture = fixture(datasource = datasource, withSession = true)
        val browseQuery = MediaQuery(serverId, cachePolicy = CachePolicy.ForceRefresh)
        val watchQuery = MediaQuery(serverId, cachePolicy = CachePolicy.ForceRefresh)

        assertSuccess(fixture.repository.browse(browseQuery))
        assertSuccess(fixture.repository.watchHistory(watchQuery))
        assertEquals(
            1L,
            fixture.driver.singleLong(
                "SELECT COUNT(*) FROM CachedMediaImage " +
                    "WHERE owner_id = 'watch-removed-media' AND source_kind = 'WatchHistory'",
            ),
        )

        datasource.watchHistoryItems = emptyList()
        assertEquals(emptyList(), assertSuccess(fixture.repository.watchHistory(watchQuery)))

        assertEquals(
            0L,
            fixture.driver.singleLong(
                "SELECT COUNT(*) FROM CachedMediaImage " +
                    "WHERE owner_id = 'watch-removed-media' AND source_kind = 'WatchHistory'",
            ),
        )
        assertEquals(
            item.images,
            assertSuccess(fixture.repository.browse(browseQuery.copy(cachePolicy = CachePolicy.CacheOnly))).single().images,
            "清理 WatchHistory 自身图片贡献不得删除 Browse 图片",
        )
    }

    @Test
    fun sparseLatestAndFavoritesPreserveCanonicalFieldsWhileNewValuesStillReplaceThem() = runTest {
        val ref = MediaRef(serverId, MediaId("shared-rich-media"))
        val seriesRef = MediaRef(serverId, MediaId("series-1"))
        val full = MediaItem(
            ref = ref,
            title = "Canonical Title",
            type = MediaType.Episode,
            libraryId = libraryId,
            overview = "Canonical overview",
            runtime = 45.seconds,
            productionYear = 2024,
            productionEndYear = 2025,
            images = listOf(MediaImage("canonical-primary", kind = MediaImageKind.Primary)),
            contentRating = "TV-14",
            genres = listOf("Drama"),
            tags = listOf("canonical-tag"),
            episodeCount = 12,
            communityRating = 8.4,
            seriesRef = seriesRef,
            seriesTitle = "Canonical Series",
            seasonNumber = 1,
            episodeNumber = 2,
        )
        val sparseLatest = full.copy(
            title = "Latest Sparse",
            libraryId = null,
            overview = " ",
            runtime = null,
            productionYear = null,
            productionEndYear = null,
            images = emptyList(),
            contentRating = "",
            genres = emptyList(),
            tags = emptyList(),
            episodeCount = null,
            communityRating = null,
            seriesRef = null,
            seriesTitle = " ",
            seasonNumber = null,
            episodeNumber = null,
            isFavorite = false,
        )
        val datasource = CountingMediaDatasource(browseItems = listOf(full), latestItems = listOf(sparseLatest))
        val fixture = fixture(datasource = datasource, withSession = true)
        val browseQuery = MediaQuery(serverId, cachePolicy = CachePolicy.ForceRefresh)
        val latestQuery = MediaQuery(serverId, cachePolicy = CachePolicy.ForceRefresh)
        val favoritesQuery = MediaQuery(
            serverId,
            mediaTypes = setOf(MediaType.Episode),
            cachePolicy = CachePolicy.ForceRefresh,
        )

        assertSuccess(fixture.repository.browse(browseQuery))
        assertSuccess(fixture.repository.latest(latestQuery))
        val afterLatest = assertSuccess(
            fixture.repository.browse(browseQuery.copy(cachePolicy = CachePolicy.CacheOnly)),
        ).single()
        assertEquals(full.copy(title = "Latest Sparse"), afterLatest)

        datasource.favoriteResults = listOf(
            SearchResult.Media(sparseLatest.copy(title = "Favorite Sparse", isFavorite = true)),
        )
        assertSuccess(fixture.repository.favorites(favoritesQuery))
        val afterFavorites = assertSuccess(
            fixture.repository.browse(browseQuery.copy(cachePolicy = CachePolicy.CacheOnly)),
        ).single()
        assertEquals(full.copy(title = "Favorite Sparse", isFavorite = true), afterFavorites)

        val updated = sparseLatest.copy(
            title = "Latest Updated",
            overview = "Updated overview",
            productionYear = 2026,
            images = listOf(MediaImage("updated-primary", kind = MediaImageKind.Primary)),
            genres = listOf("Updated Genre"),
            seriesTitle = "Updated Series",
        )
        datasource.latestItems = listOf(updated)
        assertSuccess(fixture.repository.latest(latestQuery))
        val final = assertSuccess(
            fixture.repository.browse(browseQuery.copy(cachePolicy = CachePolicy.CacheOnly)),
        ).single()
        assertEquals("Latest Updated", final.title)
        assertEquals("Updated overview", final.overview)
        assertEquals(2026, final.productionYear)
        assertEquals(listOf("Updated Genre"), final.genres)
        assertEquals("Updated Series", final.seriesTitle)
        assertEquals(
            full.images,
            final.images,
            "Browse CacheOnly 必须读取 Browse 自己的完整图片贡献，不受 Latest 更新影响",
        )
        assertEquals(
            updated.images,
            assertSuccess(fixture.repository.latest(latestQuery.copy(cachePolicy = CachePolicy.CacheOnly))).single().images,
            "Latest CacheOnly 必须读取 Latest 自己的完整图片贡献",
        )
        assertEquals(true, final.isFavorite, "非 Favorites 来源更新资料时不得覆盖已建立的收藏真值")
    }

    @Test
    fun retiringAProfileContributionReprojectsFromTheRemainingSource() = runTest {
        val ref = MediaRef(serverId, MediaId("profile-fallback"))
        val browse = MediaItem(
            ref = ref,
            title = "Browse Title",
            type = MediaType.Movie,
            libraryId = libraryId,
            overview = "Browse overview",
            productionYear = 2024,
        )
        val latest = browse.copy(title = "Latest Title", overview = "Latest overview", productionYear = 2025)
        val datasource = CountingMediaDatasource(browseItems = listOf(browse), latestItems = listOf(latest))
        val fixture = fixture(datasource = datasource, withSession = true)
        val browseQuery = MediaQuery(serverId, cachePolicy = CachePolicy.ForceRefresh)
        val latestQuery = MediaQuery(serverId, cachePolicy = CachePolicy.ForceRefresh)

        assertSuccess(fixture.repository.browse(browseQuery))
        assertSuccess(fixture.repository.latest(latestQuery))
        assertEquals(
            "Latest Title",
            assertSuccess(fixture.repository.browse(browseQuery.copy(cachePolicy = CachePolicy.CacheOnly))).single().title,
        )

        datasource.latestItems = emptyList()
        assertSuccess(fixture.repository.latest(latestQuery))

        val restored = assertSuccess(
            fixture.repository.browse(browseQuery.copy(cachePolicy = CachePolicy.CacheOnly)),
        ).single()
        assertEquals("Browse Title", restored.title)
        assertEquals("Browse overview", restored.overview)
        assertEquals(2024, restored.productionYear)
        assertEquals(1L, fixture.cache.cachedMediaItemContributionQueries.countAll().executeAsOne())
    }

    @Test
    fun successfulBrowseWriteRetiresOlderFamilyVersionWithinTheSameUserScope() = runTest {
        val item = mediaItem("retirement-media", "Current")
        val datasource = CountingMediaDatasource(browseItems = listOf(item))
        val logger = RecordingAppLogger()
        val fixture = fixture(datasource = datasource, withSession = true, logger = logger)
        val query = MediaQuery(serverId, cachePolicy = CachePolicy.ForceRefresh)
        assertSuccess(fixture.repository.browse(query))

        val currentKey = assertNotNull(
            fixture.driver.singleString("SELECT cache_key FROM CacheMetadata WHERE cache_key LIKE 'browse:v8:%'"),
        )
        val oldKey = currentKey.replaceFirst("browse:v8:", "browse:v7:")
        val familyKey = currentKey.replaceFirst("browse:v8:", "browse:")
        fixture.cache.cachedMediaItemContributionQueries.insertCommit()
        val oldCommitId = fixture.cache.cachedMediaItemContributionQueries.selectLastCommitId().executeAsOne()
        fixture.cache.cachedMediaItemContributionQueries.insertOrReplace(
            serverId.value, userId.value, item.ref.mediaId.value, oldKey, "Browse", oldCommitId,
            "Old", "Movie", libraryId.value, null, null, null, null, null, null,
            null, null, null, 0L, null, null, null, null, 1L,
        )
        fixture.cache.cachedQueryResultQueries.insertOrReplace(oldKey, item.ref.mediaId.value, serverId.value, userId.value, 0L)
        fixture.cache.cachedMediaImageQueries.insertOrReplace(
            serverId.value, userId.value, "Media", item.ref.mediaId.value, oldKey, "Browse",
            "old-image", "old-image", "Primary", 1L,
        )
        fixture.cache.cacheMetadataQueries.upsert(oldKey, serverId.value, userId.value, familyKey, 1L)
        fixture.cache.cacheMetadataQueries.upsert(oldKey, serverId.value, "other-user", familyKey, 1L)

        assertSuccess(fixture.repository.browse(query))

        assertEquals(0L, fixture.driver.singleLong("SELECT COUNT(*) FROM CacheMetadata WHERE cache_key = '$oldKey' AND user_id = '${userId.value}'"))
        assertEquals(0L, fixture.driver.singleLong("SELECT COUNT(*) FROM CachedQueryResult WHERE cache_key = '$oldKey' AND user_id = '${userId.value}'"))
        assertEquals(0L, fixture.driver.singleLong("SELECT COUNT(*) FROM CachedMediaImage WHERE source_key = '$oldKey' AND user_id = '${userId.value}'"))
        assertEquals(0L, fixture.driver.singleLong("SELECT COUNT(*) FROM CachedMediaItemContribution WHERE source_key = '$oldKey' AND user_id = '${userId.value}'"))
        assertEquals(1L, fixture.driver.singleLong("SELECT COUNT(*) FROM CacheMetadata WHERE cache_key = '$oldKey' AND user_id = 'other-user'"))
        assertEquals(1L, fixture.driver.singleLong("SELECT COUNT(*) FROM CacheMetadata WHERE cache_key = '$currentKey' AND user_id = '${userId.value}'"))
        assertEquals(0L, fixture.driver.singleLong("SELECT COUNT(*) FROM CachedMediaContributionCommit WHERE commit_id = $oldCommitId"))
        val retirement = logger.entries.last { entry ->
            entry.context?.extras?.get(LogContext.EXTRA_CACHE_GC_ACTION) == "retire_endpoint_family"
        }
        assertEquals("1", retirement.context?.extras?.get(LogContext.EXTRA_CACHE_RETIRED_KEYS))
        assertEquals("1", retirement.context?.extras?.get(LogContext.EXTRA_CACHE_GC_CANDIDATES))
        assertTrue(
            logger.entries.any { it.context?.extras?.get(LogContext.EXTRA_CACHE_GC_ACTION) == "reference_safe_scope_gc" },
        )
    }

    // region ADR-0052 观看态入缓存

    @Test
    fun browseCacheRoundTripKeepsWatchedState() = runTest {
        // ADR-0052 Context 3：`toDomain` 此前无条件写 watchedState = null，且表里一列都不涉及观看态。
        // 后果是缓存命中时「播放状态」筛选把所有条目判为未观看、继续观看卡的进度条整条消失。
        val watched = WatchedState(
            serverId = serverId,
            userId = UserId("user-1"),
            mediaId = MediaId("media-watched"),
            status = WatchStatus.InProgress,
            position = PlaybackPosition(position = 90.seconds, duration = 600.seconds),
            lastPlayedDate = kotlin.time.Instant.parse("2026-08-01T12:00:00Z"),
        )
        val item = MediaItem(
            ref = MediaRef(serverId, MediaId("media-watched")),
            title = "Half Watched",
            type = MediaType.Movie,
            libraryId = libraryId,
            watchedState = watched,
        )
        val datasource = CountingMediaDatasource(browseItems = listOf(item))
        val fixture = fixture(datasource = datasource, withSession = true)
        val query = MediaQuery(serverId)

        assertEquals(listOf(item), assertSuccess(fixture.repository.browse(query)))
        assertEquals(1, datasource.browseCalls)

        val cached = assertSuccess(fixture.repository.browse(query.copy(cachePolicy = CachePolicy.CacheOnly)))
        assertEquals(1, datasource.browseCalls, "CacheOnly 不得再打网络")
        val restored = assertNotNull(cached.single().watchedState, "缓存命中必须带回观看态")
        assertEquals(WatchStatus.InProgress, restored.status)
        assertEquals(90.seconds, restored.position?.position)
        assertEquals(600.seconds, restored.position?.duration)
        assertEquals(kotlin.time.Instant.parse("2026-08-01T12:00:00Z"), restored.lastPlayedDate)
        // WatchedState 的三个身份字段不另存（就是本表主键），须由 scope 正确还原。
        assertEquals(serverId, restored.serverId)
        assertEquals(UserId("user-1"), restored.userId)
        assertEquals(MediaId("media-watched"), restored.mediaId)
    }

    @Test
    fun cacheKeepsNoWatchRecordDistinctFromExplicitlyUnwatched() = runTest {
        // ADR-0052 Decision 1 的核心不变式：四列全为 null ⇔ watchedState == null。
        // 「无观看记录（null）」与「有记录但 status=Unwatched」必须可区分——MediaBrowseSheets.kt:257
        // 的「播放状态」筛选正依赖这个区分；若把 null 折叠成 Unwatched，筛选就会静默给出错误结果。
        val noRecord = MediaItem(
            ref = MediaRef(serverId, MediaId("media-no-record")),
            title = "No Record",
            type = MediaType.Movie,
            libraryId = libraryId,
            watchedState = null,
        )
        val explicitlyUnwatched = MediaItem(
            ref = MediaRef(serverId, MediaId("media-unwatched")),
            title = "Explicitly Unwatched",
            type = MediaType.Movie,
            libraryId = libraryId,
            watchedState = WatchedState(
                serverId = serverId,
                userId = UserId("user-1"),
                mediaId = MediaId("media-unwatched"),
                status = WatchStatus.Unwatched,
            ),
        )
        val datasource = CountingMediaDatasource(browseItems = listOf(noRecord, explicitlyUnwatched))
        val fixture = fixture(datasource = datasource, withSession = true)
        val query = MediaQuery(serverId)

        assertSuccess(fixture.repository.browse(query))
        val cached = assertSuccess(fixture.repository.browse(query.copy(cachePolicy = CachePolicy.CacheOnly)))

        assertEquals(null, cached[0].watchedState, "无观看记录必须还原成 null，不得折叠成 Unwatched")
        assertEquals(
            WatchStatus.Unwatched,
            assertNotNull(cached[1].watchedState, "显式 Unwatched 记录必须保留").status,
        )
    }

    @Test
    fun corruptWatchedStatusFailsSnapshotInsteadOfDefaultingToUnwatched() = runTest {
        // ADR-0052 Decision 2：非空但无法解析的 watched_status ⇒ 整份快照 Corrupt。
        // 明禁 default-to-false（`.trellis/spec/backend/network-retry-cache-governance.md` §3）——
        // 静默降级成 Unwatched 会让筛选与角标给出错误结果且不抛异常，是最难排查的一类缺陷。
        val item = MediaItem(
            ref = MediaRef(serverId, MediaId("media-1")),
            title = "Movie",
            type = MediaType.Movie,
            libraryId = libraryId,
            watchedState = WatchedState(
                serverId = serverId,
                userId = UserId("user-1"),
                mediaId = MediaId("media-1"),
                status = WatchStatus.Watched,
            ),
        )
        val datasource = CountingMediaDatasource(browseItems = listOf(item))
        val fixture = fixture(datasource = datasource, withSession = true)

        assertEquals(1, assertSuccess(fixture.repository.browse(MediaQuery(serverId))).size)
        assertEquals(1, datasource.browseCalls)

        // 把该行的 watched_status 改成枚举里不存在的值，模拟降级安装 / 手工改库导致的损坏。
        fixture.driver.execute(
            null,
            "UPDATE CachedMediaUserState SET watched_status = 'NotAWatchStatus'",
            0,
            null,
        )

        val error = assertFailure(
            fixture.repository.browse(MediaQuery(serverId, cachePolicy = CachePolicy.CacheOnly)),
        )

        assertIs<DomainError.NotFound>(error)
        assertEquals(1, datasource.browseCalls, "CacheOnly 下损坏快照不得静默回源")
    }

    @Test
    fun corruptMediaTypeFailsSnapshotInsteadOfDefaultingToUnknown() = runTest {
        val datasource = CountingMediaDatasource(browseItems = listOf(mediaItem("media-type", "Movie")))
        val fixture = fixture(datasource = datasource, withSession = true)
        assertSuccess(fixture.repository.browse(MediaQuery(serverId)))

        fixture.driver.execute(null, "UPDATE CachedMediaItem SET type = 'NotAMediaType'", 0, null)

        assertIs<DomainError.NotFound>(
            assertFailure(fixture.repository.browse(MediaQuery(serverId, cachePolicy = CachePolicy.CacheOnly))),
        )
        assertEquals(1, datasource.browseCalls, "CacheOnly 下损坏 type 不得默认 Unknown 或静默回源")
    }

    @Test
    fun corruptImageKindFailsSnapshotInsteadOfDefaultingToPrimary() = runTest {
        val datasource = CountingMediaDatasource(
            browseItems = listOf(
                mediaItem(
                    "media-image-kind",
                    "Movie",
                    images = listOf(MediaImage("primary", kind = MediaImageKind.Primary)),
                ),
            ),
        )
        val fixture = fixture(datasource = datasource, withSession = true)
        assertSuccess(fixture.repository.browse(MediaQuery(serverId)))

        fixture.driver.execute(null, "UPDATE CachedMediaImage SET kind = 'NotAnImageKind'", 0, null)

        assertIs<DomainError.NotFound>(
            assertFailure(fixture.repository.browse(MediaQuery(serverId, cachePolicy = CachePolicy.CacheOnly))),
        )
        assertEquals(1, datasource.browseCalls, "CacheOnly 下损坏图片 kind 不得默认 Primary 或静默回源")
    }

    @Test
    fun staleAggregateProjectionVersionFailsSnapshotInsteadOfReturningUnverifiedRoot() = runTest {
        val datasource = CountingMediaDatasource(browseItems = listOf(mediaItem("media-version", "Movie")))
        val fixture = fixture(datasource = datasource, withSession = true)
        assertSuccess(fixture.repository.browse(MediaQuery(serverId)))

        fixture.driver.execute(null, "UPDATE CachedMediaItem SET aggregate_version = 0", 0, null)

        assertIs<DomainError.NotFound>(
            assertFailure(fixture.repository.browse(MediaQuery(serverId, cachePolicy = CachePolicy.CacheOnly))),
        )
        assertEquals(1, datasource.browseCalls)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun watchHistoryReturnsCachedSnapshotImmediatelyAndAlwaysRevalidates() = runTest {
        // ADR-0052 Decision 4：watchHistory 的 maxAgeMs = 0（永远重新校验），不是 12h TTL。
        // 语义 = 命中即刻返回本地快照（首屏不再等网络）+ 无条件后台刷新。
        // 这里把时钟钉死不动，证明「同一毫秒内重复读也当作陈旧」——即 0 真的不是一个时间阈值。
        val datasource = CountingMediaDatasource(
            watchHistoryItems = listOf(mediaItem("media-old", "Old Progress")),
        )
        // 后台刷新走 UnconfinedTestDispatcher 而非真实 Dispatchers.Default：
        // runTest 的 delay 是虚拟时间，配真实线程池等不到写库完成——而 writeCachedItems 是
        // 「先删旧快照再插新行」，中途读到的就是空列表（本测最初就这样红过）。
        // Unconfined 让 refreshScope.launch 就地跑到完成，刷新时序完全确定。
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            clock = { 1_000L },
            refreshScope = CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        )
        val query = MediaQuery(serverId)

        // 首读：未命中 → 回源写缓存。
        assertEquals("Old Progress", assertSuccess(fixture.repository.watchHistory(query)).single().title)
        assertEquals(1, datasource.watchHistoryCalls)

        // 服务器侧进度已变；再读应**立刻**拿到旧快照（cachedLoad 在发起刷新前已物化 read.value），
        // 同时无条件后台回源——时钟一动不动也必须回源，这正是「0 不是阈值而是不设新鲜窗口」的含义。
        datasource.watchHistoryItems = listOf(mediaItem("media-new", "New Progress"))
        assertEquals("Old Progress", assertSuccess(fixture.repository.watchHistory(query)).single().title)
        assertEquals(2, datasource.watchHistoryCalls, "时钟未推进也必须回源：maxAgeMs=0 即永远重新校验")

        // 后台刷新已落库：此后 CacheOnly（零网络）就能读到新值——即「刷新完成后更新页面」的数据前提。
        assertEquals(
            "New Progress",
            assertSuccess(
                fixture.repository.watchHistory(query.copy(cachePolicy = CachePolicy.CacheOnly)),
            ).single().title,
        )
        assertEquals(2, datasource.watchHistoryCalls)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun watchHistoryBackgroundRefreshAnnouncesItsKindOnTheBus() = runTest {
        // ADR-0052 Decision 5 + ADR-0041 Amendment：后台刷新成功后必须经总线回传，否则 SWR 只做了前半句
        // 「先给陈旧数据」，后半句「刷新完成后更新页面」对用户不可见。kind 必须是 WatchHistory
        // （而非 Browse/Latest），订阅方才能只重读继续观看那一部分。
        val datasource = CountingMediaDatasource(
            watchHistoryItems = listOf(mediaItem("media-old", "Old Progress")),
        )
        val bus = RecordingDataChangeBus()
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            clock = { 1_000L },
            refreshScope = CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
            dataChangeBus = bus,
        )
        val query = MediaQuery(serverId)

        // 首读是未命中→同步回源，不走 launchBackgroundRefresh，故不该有事件。
        assertSuccess(fixture.repository.watchHistory(query))
        assertTrue(bus.recorded.isEmpty(), "未命中的同步回源不该广播刷新事件")

        // 陈旧命中（maxAgeMs=0 ⇒ 恒陈旧）→ 后台刷新 → 成功后广播。
        assertSuccess(fixture.repository.watchHistory(query))

        val refreshed = bus.recorded.filterIsInstance<DataChangeEvent.CachedContentRefreshed>()
        assertTrue(
            refreshed.any {
                it.serverId == serverId &&
                    it.userId == UserId("user-1") &&
                    it.kind == CachedContentKind.WatchHistory
            },
            "后台刷新成功应广播 CachedContentRefreshed(WatchHistory)，实际: $refreshed",
        )
    }

    @Test
    fun watchHistoryCacheOnlyMissNeverCallsDatasource() = runTest {
        // watchHistory 成为缓存端点后，CacheOnly 必须与其余四类一致：未命中即 NotFound、零网络。
        val datasource = CountingMediaDatasource(
            watchHistoryItems = listOf(mediaItem("media-1", "Movie")),
        )
        val fixture = fixture(datasource = datasource, withSession = true)

        assertIs<DomainError.NotFound>(
            assertFailure(
                fixture.repository.watchHistory(MediaQuery(serverId, cachePolicy = CachePolicy.CacheOnly)),
            ),
        )
        assertEquals(0, datasource.watchHistoryCalls)
    }

    // endregion

    // region ADR-0053 收藏态入缓存 + 条目级零网络读

    @Test
    fun browseCacheRoundTripKeepsFavoriteFlag() = runTest {
        // ADR-0053 Decision 1：is_favorite 入缓存。此前该字段被静默丢弃（缓存表没有这一列），
        // 命中缓存后恒为 false——详情页摘要态的收藏按钮直接依赖它，丢了就会在按钮上显示错值。
        val favorite = mediaItem("media-fav", "Favorited").copy(isFavorite = true)
        val plain = mediaItem("media-plain", "Not Favorited")
        val datasource = CountingMediaDatasource(browseItems = listOf(favorite, plain))
        val fixture = fixture(datasource = datasource, withSession = true)
        val query = MediaQuery(serverId)

        assertEquals(2, assertSuccess(fixture.repository.browse(query)).size)
        assertEquals(1, datasource.browseCalls)

        val cached = assertSuccess(
            fixture.repository.browse(MediaQuery(serverId, cachePolicy = CachePolicy.CacheOnly)),
        )
        assertEquals(1, datasource.browseCalls, "CacheOnly 不得回源")
        assertEquals(true, cached.single { it.ref.mediaId.value == "media-fav" }.isFavorite)
        assertEquals(false, cached.single { it.ref.mediaId.value == "media-plain" }.isFavorite)
    }

    @Test
    fun nonFavoriteSourceLeavesIndependentFavoriteStateUnknownWhenNoAuthoritativeValueExists() = runTest {
        val datasource = CountingMediaDatasource(browseItems = listOf(mediaItem("media-unknown", "Unknown Favorite")))
        val fixture = fixture(datasource = datasource, withSession = true)

        assertEquals(1, assertSuccess(fixture.repository.browse(MediaQuery(serverId))).size)

        assertEquals(
            null,
            fixture.driver.singleLong(
                "SELECT is_favorite FROM CachedMediaUserState WHERE server_id = 'server-1' AND user_id = 'user-1' AND media_id = 'media-unknown'",
            ),
            "非收藏资料来源不得把默认 false 固化为独立用户状态真值",
        )
        assertEquals(
            false,
            assertSuccess(fixture.repository.browse(MediaQuery(serverId, cachePolicy = CachePolicy.CacheOnly))).single().isFavorite,
            "legacy 列仍可为旧条目级读提供兼容回退",
        )
    }

    @Test
    fun unknownIndependentFavoriteStateFallsBackToLegacyFavoriteValue() = runTest {
        val datasource = CountingMediaDatasource(
            browseItems = listOf(mediaItem("media-legacy", "Legacy Favorite").copy(isFavorite = true)),
        )
        val fixture = fixture(datasource = datasource, withSession = true)

        assertEquals(1, assertSuccess(fixture.repository.browse(MediaQuery(serverId))).size)
        fixture.driver.execute(
            null,
            "UPDATE CachedMediaUserState SET is_favorite = NULL WHERE media_id = 'media-legacy'",
            0,
            null,
        )

        val cached = assertSuccess(fixture.repository.browse(MediaQuery(serverId, cachePolicy = CachePolicy.CacheOnly))).single()
        assertEquals(true, cached.isFavorite, "独立状态未知时应回退 legacy 收藏值")
    }

    @Test
    fun knownIndependentFavoriteStateOverridesLegacyValue() = runTest {
        val datasource = CountingMediaDatasource(
            browseItems = listOf(mediaItem("media-conflict", "Conflicting Favorite").copy(isFavorite = true)),
        )
        val fixture = fixture(datasource = datasource, withSession = true)

        assertEquals(1, assertSuccess(fixture.repository.browse(MediaQuery(serverId))).size)
        // legacy=true，独立状态先改成 false：读取必须以独立用户状态为准。
        fixture.driver.execute(
            null,
            "UPDATE CachedMediaUserState SET is_favorite = 0 WHERE media_id = 'media-conflict'",
            0,
            null,
        )
        assertEquals(
            false,
            assertSuccess(fixture.repository.browse(MediaQuery(serverId, cachePolicy = CachePolicy.CacheOnly))).single().isFavorite,
        )

        // 反向再验证一次，避免实现只对 false/true 单向生效。
        fixture.driver.execute(
            null,
            "UPDATE CachedMediaUserState SET is_favorite = 1 WHERE media_id = 'media-conflict'",
            0,
            null,
        )
        assertEquals(
            true,
            assertSuccess(fixture.repository.browse(MediaQuery(serverId, cachePolicy = CachePolicy.CacheOnly))).single().isFavorite,
        )
    }

    @Test
    fun nullIsFavoriteFailsSnapshotInsteadOfDefaultingToNotFavorited() = runTest {
        // ADR-0053 Decision 1：收藏是 Boolean、没有「无记录」态，故 NULL 只能表示「本行写于该列
        // 存在之前」。默认成 false 会在收藏按钮上显示一个错值，且条目级读绕过查询快照、递增缓存键
        // 管不到那种旧行 ⇒ 防线必须落在映射层。
        val datasource = CountingMediaDatasource(browseItems = listOf(mediaItem("media-1", "Movie")))
        val fixture = fixture(datasource = datasource, withSession = true)

        assertEquals(1, assertSuccess(fixture.repository.browse(MediaQuery(serverId))).size)
        assertEquals(1, datasource.browseCalls)

        // 删除独立用户状态行，模拟只能回退读取 legacy CachedMediaItem 的场景，再把两处来源都置 NULL。
        fixture.driver.execute(null, "DELETE FROM CachedMediaUserState", 0, null)
        fixture.driver.execute(null, "UPDATE CachedMediaItem SET is_favorite = NULL", 0, null)

        val error = assertFailure(
            fixture.repository.browse(MediaQuery(serverId, cachePolicy = CachePolicy.CacheOnly)),
        )
        assertIs<DomainError.NotFound>(error)
        assertEquals(1, datasource.browseCalls, "CacheOnly 下损坏快照不得静默回源")
    }

    @Test
    fun cachedSummaryReturnsListWrittenRowWithoutAnyNetworkCall() = runTest {
        // ADR-0053 Decision 2：条目级读不经查询快照键，按 (serverId, userId, mediaId) 主键直取。
        // 这正是「上一页刚看过这个条目、现在进它的详情页」能命中的原因——行是列表快照写下的。
        val images = listOf(
            MediaImage("https://example.test/p?MaxWidth=140", "https://example.test/p", MediaImageKind.Primary),
            MediaImage("https://example.test/b?MaxWidth=280", "https://example.test/b", MediaImageKind.Backdrop),
        )
        val item = mediaItem("media-1", "Cached Movie", images = images).copy(
            isFavorite = true,
            overview = "Overview",
            watchedState = WatchedState(
                serverId = serverId,
                userId = UserId("user-1"),
                mediaId = MediaId("media-1"),
                status = WatchStatus.InProgress,
                position = PlaybackPosition(position = 61.seconds, duration = 120.seconds),
            ),
        )
        val datasource = CountingMediaDatasource(browseItems = listOf(item))
        val fixture = fixture(datasource = datasource, withSession = true)

        assertEquals(1, assertSuccess(fixture.repository.browse(MediaQuery(serverId))).size)
        val callsAfterSeeding = datasource.browseCalls

        val summary = assertSuccess(fixture.repository.cachedSummary(MediaRef(serverId, MediaId("media-1"))))

        assertEquals("Cached Movie", summary.title)
        assertEquals("Overview", summary.overview)
        assertEquals(true, summary.isFavorite)
        assertEquals(WatchStatus.InProgress, summary.watchedState?.status)
        assertEquals(61.seconds, summary.watchedState?.position?.position)
        // hero 主视觉要的 Backdrop 原图 URL 必须原样还原——它与真详情算出的 URL 相同，
        // 才不会在服务器详情到达时二次换图、重跑整窗毛玻璃。
        assertEquals(
            "https://example.test/b",
            summary.images.single { it.kind == MediaImageKind.Backdrop }.fullSizeUrl,
        )
        assertEquals(callsAfterSeeding, datasource.browseCalls, "条目级读必须零网络")
        assertEquals(0, datasource.detailsCalls, "条目级读不得触发 details 回源")
    }

    @Test
    fun cachedSummaryMissIsAnExplicitNotFoundWithZeroNetwork() = runTest {
        val datasource = CountingMediaDatasource()
        val fixture = fixture(datasource = datasource, withSession = true)

        val error = assertFailure(fixture.repository.cachedSummary(MediaRef(serverId, MediaId("never-cached"))))

        assertIs<DomainError.NotFound>(error)
        assertEquals(0, datasource.browseCalls)
        assertEquals(0, datasource.detailsCalls)
    }

    @Test
    fun cachedSummaryTreatsCorruptRowAsNotFoundInsteadOfReturningPartialFields() = runTest {
        // 行存在但值不可接受时不得返回「除了这一位以外都对」的半成品
        // （spec §4 CacheOnly 行：显式 NotFound、零网络）。
        val datasource = CountingMediaDatasource(browseItems = listOf(mediaItem("media-1", "Movie")))
        val fixture = fixture(datasource = datasource, withSession = true)
        assertEquals(1, assertSuccess(fixture.repository.browse(MediaQuery(serverId))).size)

        fixture.driver.execute(null, "UPDATE CachedMediaItem SET watched_status = 'NotAWatchStatus'", 0, null)

        val error = assertFailure(fixture.repository.cachedSummary(MediaRef(serverId, MediaId("media-1"))))
        assertIs<DomainError.NotFound>(error)
        assertEquals(0, datasource.detailsCalls)
    }

    // endregion

    // region ADR-0054 收藏入缓存 + 集归属四列

    @Test
    fun favoritesMediaTabRoundTripsThroughTheCacheWithZeroNetwork() = runTest {
        // ADR-0054 Decision 2：媒体收藏（电影 / 剧集 / 集 / 季）成为缓存端点，收藏页首屏因此可以
        // 直接画本地快照。此前 favorites 是直连透传（ADR-0037 §2），进页面必等一次网络往返。
        val movie = mediaItem("media-1", "Favorite Movie").copy(isFavorite = true)
        val datasource = CountingMediaDatasource(favoriteResults = listOf(SearchResult.Media(movie)))
        val fixture = fixture(datasource = datasource, withSession = true)
        val query = MediaQuery(serverId, mediaTypes = setOf(MediaType.Movie))

        assertEquals(1, assertSuccess(fixture.repository.favorites(query)).size)
        assertEquals(1, datasource.favoritesCalls)

        val cached = assertSuccess(
            fixture.repository.favorites(query.copy(cachePolicy = CachePolicy.CacheOnly)),
        )
        assertEquals(1, datasource.favoritesCalls, "CacheOnly 不得回源")
        val cachedItem = assertIs<SearchResult.Media>(cached.single()).item
        assertEquals("Favorite Movie", cachedItem.title)
        assertEquals(true, cachedItem.isFavorite)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun favoritesAlwaysRevalidatesAndAnnouncesItsOwnKindOnTheBus() = runTest {
        // ADR-0054 Decision 2：maxAgeMs = 0（与 watchHistory 同口径），不是 12h TTL——收藏集合由用户
        // 在任意客户端增删，半天不更正是不可接受的。语义 = 命中即返回本地快照 + 无条件后台刷新，
        // 刷新成功经 CachedContentRefreshed(kind = Favorites) 回传。kind 必须是 Favorites 而非
        // Browse/WatchHistory，订阅方才能只重读收藏那一部分。
        val bus = RecordingDataChangeBus()
        val datasource = CountingMediaDatasource(
            favoriteResults = listOf(SearchResult.Media(mediaItem("media-old", "Old Favorite"))),
        )
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            // 时钟钉死不动，证明「同一毫秒内重复读也当作陈旧」——0 不是时间阈值而是不设新鲜窗口。
            clock = { 1_000L },
            refreshScope = CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
            dataChangeBus = bus,
        )
        val query = MediaQuery(serverId, mediaTypes = setOf(MediaType.Movie))

        assertEquals(1, assertSuccess(fixture.repository.favorites(query)).size)
        assertEquals(1, datasource.favoritesCalls)

        datasource.favoriteResults = listOf(SearchResult.Media(mediaItem("media-new", "New Favorite")))
        val stale = assertIs<SearchResult.Media>(assertSuccess(fixture.repository.favorites(query)).single()).item
        assertEquals("Old Favorite", stale.title, "命中即刻返回旧快照，不等这次网络往返")
        assertEquals(2, datasource.favoritesCalls, "时钟未推进也必须回源：maxAgeMs=0 即永远重新校验")

        assertEquals(
            listOf(CachedContentKind.Favorites),
            bus.recorded.filterIsInstance<DataChangeEvent.CachedContentRefreshed>().map { it.kind },
        )
        // 后台刷新已落库：此后 CacheOnly（零网络）即读到新值——「刷新完成后更新页面」的数据前提。
        val refreshed = assertIs<SearchResult.Media>(
            assertSuccess(fixture.repository.favorites(query.copy(cachePolicy = CachePolicy.CacheOnly))).single(),
        ).item
        assertEquals("New Favorite", refreshed.title)
        assertEquals(2, datasource.favoritesCalls)
    }

    @Test
    fun favoritePeopleRoundTripsThroughTheCacheAndCacheOnlyStaysOffTheNetwork() = runTest {
        // ADR-0059：演员收藏改走 cachedLoad(maxAgeMs = 0)，落 CachedPersonList 整份 blob。
        // 本例取代旧的 favoritePeoplePathStaysUncachedBecauseThereIsNoPersonTable——那条钉的是
        // ADR-0054「已知未覆盖」1，本轮把那张表建出来了，故它的契约整个反过来。
        //
        // 断言三点：① 逐字段回环（收藏演员卡渲染的就是这几个字段）；
        // ② CacheOnly 命中即返回且**零网络**（此前它是显式 NotFound——那是「本地确实没有」的诚实答复，
        //    现在本地有了，再返回 NotFound 就等于把「零网络保证」变成「零结果」）；
        // ③ maxAgeMs = 0 ⇒ Default 读命中也无条件后台刷新（与媒体收藏、继续观看同口径）。
        val person = PersonSearchItem(
            ref = PersonRef(serverId, PersonId("person-1"), "Favorite Actor"),
            name = "Favorite Actor",
            overview = "Plays the one who caches things.",
            images = listOf(
                MediaImage(
                    url = "https://example.test/person-1/primary",
                    fullSizeUrl = "https://example.test/person-1/primary/full",
                    kind = MediaImageKind.Primary,
                ),
            ),
        )
        val datasource = CountingMediaDatasource(favoriteResults = listOf(SearchResult.Person(person)))
        val fixture = fixture(datasource = datasource, withSession = true)
        val query = MediaQuery(serverId, favoritePeople = true)

        assertEquals(1, assertSuccess(fixture.repository.favorites(query)).size)

        // CacheOnly 必须命中且不联网。这是本例最重要的一条：它同时证明快照真的写进去了。
        val callsBeforeCacheOnly = datasource.favoritesCalls
        val cached = assertSuccess(fixture.repository.favorites(query.copy(cachePolicy = CachePolicy.CacheOnly)))
        assertEquals(callsBeforeCacheOnly, datasource.favoritesCalls, "CacheOnly 不得回源")

        val cachedPerson = assertIs<SearchResult.Person>(cached.single()).person
        assertEquals(person.ref, cachedPerson.ref, "PersonRef 三个字段都要还原（serverId 由 scope 补回）")
        assertEquals(person.name, cachedPerson.name)
        assertEquals(person.overview, cachedPerson.overview)
        assertEquals(person.images, cachedPerson.images)
    }

    @Test
    fun episodeAttributionSurvivesTheCacheRoundTrip() = runTest {
        // ADR-0054 Decision 1：补 series_id / series_title / season_number / episode_number 四列。
        // 这四列修的是 ADR-0052 引入的在架缺陷——watchHistory 变成缓存端点后，命中路径读回的 Episode
        // 缺集归属，于是继续观看卡把**集标题当主标题**、副标题退化成同一串，且
        // toWatchHistoryNavigation() 因 seriesRef 为 null 把点击目标指向集自身而不是「剧集页 + 续播定位」。
        // 首次进入是 MISS 走网络所以正常，第二次起才退化。
        val episode = MediaItem(
            ref = MediaRef(serverId, MediaId("episode-1")),
            title = "The One With The Cache",
            type = MediaType.Episode,
            libraryId = libraryId,
            seriesRef = MediaRef(serverId, MediaId("series-9")),
            seriesTitle = "Some Series",
            seasonNumber = 2,
            episodeNumber = 7,
        )
        val datasource = CountingMediaDatasource(watchHistoryItems = listOf(episode))
        val fixture = fixture(datasource = datasource, withSession = true)
        val query = MediaQuery(serverId, mediaTypes = setOf(MediaType.Movie, MediaType.Episode))

        assertEquals(1, assertSuccess(fixture.repository.watchHistory(query)).size)

        val cached = assertSuccess(
            fixture.repository.watchHistory(query.copy(cachePolicy = CachePolicy.CacheOnly)),
        ).single()
        assertEquals(MediaRef(serverId, MediaId("series-9")), cached.seriesRef)
        assertEquals("Some Series", cached.seriesTitle)
        assertEquals(2, cached.seasonNumber)
        assertEquals(7, cached.episodeNumber)

        // 条目级读（ADR-0053）走的是另一条路径（按主键直取、绕过快照），同样必须带回集归属，
        // 否则详情页摘要态的 seriesId 会是空的。
        val summary = assertSuccess(fixture.repository.cachedSummary(MediaRef(serverId, MediaId("episode-1"))))
        assertEquals(MediaRef(serverId, MediaId("series-9")), summary.seriesRef)
        assertEquals("Some Series", summary.seriesTitle)
    }

    @Test
    fun nonEpisodeRowsKeepNullAttributionWithoutBeingTreatedAsCorrupt() = runTest {
        // 与 is_favorite 相反：集归属四列的 NULL 是**合法值**（电影本来就没有集归属），
        // 不得像 is_favorite 那样判该行损坏、把整份快照作废。
        val datasource = CountingMediaDatasource(browseItems = listOf(mediaItem("media-1", "Plain Movie")))
        val fixture = fixture(datasource = datasource, withSession = true)
        assertEquals(1, assertSuccess(fixture.repository.browse(MediaQuery(serverId))).size)

        val cached = assertSuccess(
            fixture.repository.browse(MediaQuery(serverId, cachePolicy = CachePolicy.CacheOnly)),
        ).single()
        assertEquals(null, cached.seriesRef)
        assertEquals(null, cached.seriesTitle)
        assertEquals(null, cached.seasonNumber)
        assertEquals(null, cached.episodeNumber)
        assertEquals(1, datasource.browseCalls, "NULL 集归属不是损坏，不得触发回源")
    }

    // endregion

    // region ADR-0056 详情整份入缓存

    @Test
    fun detailRoundTripsThroughTheCacheWithEveryDetailOnlyBlockIntact() = runTest {
        // ADR-0056 的全部意义：季 / 集 / 演职人员 / 章节 / 外部链接 / 外部 id / 入库时间这几块
        // **只有 details 端点才有**，摘要里根本没有。它们能原样回来，详情页下半页才可能首帧就画出来。
        val datasource = CountingMediaDatasource(detailResult = fullDetail())
        val fixture = fixture(datasource = datasource, withSession = true)
        val ref = MediaRef(serverId, MediaId("series-1"))

        assertSuccess(fixture.repository.details(ref))
        assertEquals(1, datasource.detailsCalls)

        val cached = assertSuccess(fixture.repository.cachedDetail(ref))
        assertEquals(1, datasource.detailsCalls, "条目级详情读必须零网络")
        assertEquals("Cached Series", cached.title)
        assertEquals(MediaType.Series, cached.type)
        // 详情独有的几块
        assertEquals(listOf(1), cached.seasons.map { it.seasonNumber })
        val cachedSeason = cached.seasons.single()
        assertEquals(WatchStatus.Unwatched, assertNotNull(cachedSeason.watchedState).status)
        assertEquals(true, cachedSeason.isFavorite)
        assertEquals(2, cachedSeason.unplayedItemCount)
        assertEquals(listOf("Episode 1", "Episode 2"), cached.episodes.map { it.title })
        assertEquals(listOf("Lead Actor"), cached.credits.map { it.name })
        assertEquals(listOf("Opening"), cached.chapters.map { it.title })
        assertEquals(listOf("IMDb"), cached.externalLinks.map { it.name })
        assertEquals(mapOf(ExternalIdSource.IMDB to "tt123"), cached.externalIds)
        assertEquals(fullDetail().dateCreated, cached.dateCreated)
        // 用户态与图片
        assertEquals(true, cached.isFavorite)
        assertEquals(WatchStatus.InProgress, assertNotNull(cached.watchedState).status)
        // hero 不二次换图的前提：fullSizeUrl 原样还原（与 ADR-0053 同一理由）
        assertEquals(
            "backdrop-full",
            cached.images.first { it.kind == MediaImageKind.Backdrop }.fullSizeUrl,
        )
        // 集自带的嵌套块（每集各自的 watchedState / chapters / externalLinks）也必须回来
        val firstEpisode = cached.episodes.first()
        assertEquals(WatchStatus.Watched, assertNotNull(firstEpisode.watchedState).status)
        assertEquals(listOf("Ep Chapter"), firstEpisode.chapters.map { it.title })
        assertEquals(true, firstEpisode.isFavorite)
    }

    @Test
    fun detailCacheMissIsAnExplicitNotFoundWithZeroNetwork() = runTest {
        // 没打开过的条目：本地确实没有。必须是显式 NotFound + 零网络，不得顺手回源
        // （回源是调用方自己 details() 的事，不需要第二条网络路径）。
        val datasource = CountingMediaDatasource(detailResult = fullDetail())
        val fixture = fixture(datasource = datasource, withSession = true)

        val error = assertFailure(fixture.repository.cachedDetail(MediaRef(serverId, MediaId("never-opened"))))

        assertIs<DomainError.NotFound>(error)
        assertEquals(0, datasource.detailsCalls, "未命中不得回源")
    }

    @Test
    fun detailPayloadVersionMismatchIsTreatedAsMissRatherThanCorruption() = runTest {
        // payload_version 不等 ⇒ 旧版本写下的行**本身没错**，只是结构已经不认了。
        // 按未命中处理（回源重建），而不是判损坏——判损坏会把一次正常的结构演进在日志里说成数据损坏。
        val datasource = CountingMediaDatasource(detailResult = fullDetail())
        val fixture = fixture(datasource = datasource, withSession = true)
        val ref = MediaRef(serverId, MediaId("series-1"))
        assertSuccess(fixture.repository.details(ref))
        assertSuccess(fixture.repository.cachedDetail(ref))

        // 只改版本号、**保留原样可解的 payload**，模拟「以后改了 payload 结构」。
        //
        // 这里刻意不写 `payload = "{}"`：那种 payload 无论有没有版本闸都会解码失败，于是两条路径都到
        // NotFound，本例就分辨不出「版本闸生效」还是「解码失败兜住了」——红检实测确认过它会假绿。
        // 用原样 payload 时，版本闸一旦被删就会解码成功、返回 Hit，本例随即转红。
        val stored = assertNotNull(
            fixture.cache.cachedMediaDetailQueries
                .selectById(serverId.value, userId.value, "series-1")
                .executeAsOneOrNull(),
        )
        fixture.cache.cachedMediaDetailQueries.insertOrReplace(
            server_id = serverId.value,
            user_id = userId.value,
            media_id = "series-1",
            payload = stored.payload,
            payload_version = CachedMediaDetailPayload.VERSION + 1,
            cached_at_epoch_ms = 0L,
        )

        assertIs<DomainError.NotFound>(assertFailure(fixture.repository.cachedDetail(ref)))
    }

    @Test
    fun detailPayloadThatFailsToDecodeIsNotFoundInsteadOfPartialFields() = runTest {
        // 版本对得上、却解不出来 = 行确实坏了。仍然只能给 NotFound：绝不返回半份详情
        // （spec §3：不得返回部分成功）。
        val datasource = CountingMediaDatasource(detailResult = fullDetail())
        val fixture = fixture(datasource = datasource, withSession = true)
        val ref = MediaRef(serverId, MediaId("series-1"))
        assertSuccess(fixture.repository.details(ref))

        fixture.cache.cachedMediaDetailQueries.insertOrReplace(
            server_id = serverId.value,
            user_id = userId.value,
            media_id = "series-1",
            payload = "{ this is not json",
            payload_version = CachedMediaDetailPayload.VERSION,
            cached_at_epoch_ms = 0L,
        )

        assertIs<DomainError.NotFound>(assertFailure(fixture.repository.cachedDetail(ref)))
    }

    @Test
    fun detailsStillHitsTheNetworkEveryTimeBecauseItIsNotAServeFromCacheEndpoint() = runTest {
        // ADR-0056 只加「写缓存」，**不改** details 的实时语义：它不是 cachedLoad 端点，
        // 每次调用都回源。缓存只服务下一次进入的首屏，不替这次调用作答。
        val datasource = CountingMediaDatasource(detailResult = fullDetail())
        val fixture = fixture(datasource = datasource, withSession = true)
        val ref = MediaRef(serverId, MediaId("series-1"))

        assertSuccess(fixture.repository.details(ref))
        assertSuccess(fixture.repository.details(ref))
        assertSuccess(fixture.repository.details(ref))

        assertEquals(3, datasource.detailsCalls, "details 仍是实时端点，不得被缓存挡掉")
    }

    @Test
    fun detailCacheIsScopedPerServerAndClearedWithThatServer() = runTest {
        // 详情 payload 里含该用户的观看进度与收藏态，故退出服务器必须一并清掉——
        // 否则换账号登录同一台服务器会读到上一个用户的观看态。
        val datasource = CountingMediaDatasource(detailResult = fullDetail())
        val fixture = fixture(datasource = datasource, withSession = true)
        val ref = MediaRef(serverId, MediaId("series-1"))
        assertSuccess(fixture.repository.details(ref))
        assertSuccess(fixture.repository.cachedDetail(ref))

        SqlCacheLifecycle(fixture.cache).invalidateServer(serverId)

        assertIs<DomainError.NotFound>(assertFailure(fixture.repository.cachedDetail(ref)))
    }

    // endregion

    // region ADR-0059 人物详情缓存

    @Test
    fun personDetailRoundTripsThroughTheCacheWithWorksIntact() = runTest {
        // ADR-0059 §1 的全部意义：参演电影 / 剧集两条 rail 占人物详情页的绝大部分版面，
        // 它们能原样回来，整页才可能首帧就画出来。
        val person = fullPersonDetail()
        val datasource = CountingMediaDatasource(personDetailResult = person)
        val fixture = fixture(datasource = datasource, withSession = true)

        assertSuccess(fixture.repository.personDetails(person.ref))
        assertEquals(1, datasource.personDetailsCalls)

        val cached = assertSuccess(fixture.repository.cachedPersonDetail(person.ref))
        assertEquals(1, datasource.personDetailsCalls, "缓存读必须零网络")
        assertEquals(person.ref, cached.ref, "PersonRef 三个字段都要还原（serverId 由 scope 补回）")
        assertEquals(person.name, cached.name)
        assertEquals(person.overview, cached.overview)
        assertEquals(person.images, cached.images)
        assertEquals(person.externalIds, cached.externalIds)
        assertEquals(person.movies, cached.movies, "参演电影必须逐字段回环")
        assertEquals(person.series, cached.series, "参演剧集必须逐字段回环")
    }

    @Test
    fun personDetailsStillHitsTheNetworkEveryTimeBecauseItIsNotAServeFromCacheEndpoint() = runTest {
        // ADR-0059 §3：personDetails 的实时语义一字未改——不接 cachedLoad、不设新鲜窗口、不做 SWR。
        // 缓存只负责首帧填充，陈旧窗口就是一次往返。
        val person = fullPersonDetail()
        val datasource = CountingMediaDatasource(personDetailResult = person)
        val fixture = fixture(datasource = datasource, withSession = true)

        assertSuccess(fixture.repository.personDetails(person.ref))
        assertSuccess(fixture.repository.personDetails(person.ref))
        assertSuccess(fixture.repository.personDetails(person.ref))

        assertEquals(3, datasource.personDetailsCalls, "人物详情仍是实时端点，每次进入都必须回源")
    }

    @Test
    fun personCacheMissIsAnExplicitNotFoundWithZeroNetwork() = runTest {
        // 没被打开过的人物：本地确实没有，返回显式 NotFound 而不是回源——回源是调用方
        // 自己的 personDetails 的事，不需要第二条网络路径。
        val datasource = CountingMediaDatasource(personDetailResult = fullPersonDetail())
        val fixture = fixture(datasource = datasource, withSession = true)
        val neverOpened = PersonRef(serverId, PersonId("person-never-opened"), "Nobody")

        assertIs<DomainError.NotFound>(assertFailure(fixture.repository.cachedPersonDetail(neverOpened)))
        assertEquals(0, datasource.personDetailsCalls, "缓存读不得回源")
    }

    @Test
    fun personPayloadVersionMismatchIsTreatedAsMissRatherThanCorruption() = runTest {
        // 旧版本写下的行**本身没错**，只是结构已经不认了。判损坏会把一次正常的版本演进说成数据损坏。
        // 关键写法：只改版本号、payload 保持合法——换成非法 JSON 会被解码失败那条路挡住，测不到版本这一关。
        val person = fullPersonDetail()
        val datasource = CountingMediaDatasource(personDetailResult = person)
        val fixture = fixture(datasource = datasource, withSession = true)
        assertSuccess(fixture.repository.personDetails(person.ref))
        val original = fixture.cache.cachedPersonDetailQueries
            .selectById(serverId.value, userId.value, person.ref.personId.value)
            .executeAsOne()

        fixture.cache.cachedPersonDetailQueries.insertOrReplace(
            server_id = serverId.value,
            user_id = userId.value,
            person_id = person.ref.personId.value,
            payload = original.payload,
            payload_version = CachedPersonDetailPayload.VERSION + 1,
            cached_at_epoch_ms = original.cached_at_epoch_ms,
        )

        assertIs<DomainError.NotFound>(assertFailure(fixture.repository.cachedPersonDetail(person.ref)))
    }

    @Test
    fun personPayloadThatFailsToDecodeIsNotFoundInsteadOfHalfAPerson() = runTest {
        // 不得返回部分成功（spec §3）：半个人物比没有人物更糟——页面会把「解不出来的部分」显示成「没有」。
        val person = fullPersonDetail()
        val datasource = CountingMediaDatasource(personDetailResult = person)
        val fixture = fixture(datasource = datasource, withSession = true)
        assertSuccess(fixture.repository.personDetails(person.ref))

        fixture.cache.cachedPersonDetailQueries.insertOrReplace(
            server_id = serverId.value,
            user_id = userId.value,
            person_id = person.ref.personId.value,
            payload = "{ this is not json",
            payload_version = CachedPersonDetailPayload.VERSION,
            cached_at_epoch_ms = 1L,
        )

        assertIs<DomainError.NotFound>(assertFailure(fixture.repository.cachedPersonDetail(person.ref)))
    }

    @Test
    fun personCacheIsClearedWithTheServerBecauseItIsNotReferenceCounted() = runTest {
        // 本表不被任何查询快照引用 ⇒ 不参与 ADR-0045 §3 的 reference-safe cleanup，
        // 只能由 SqlCacheLifecycle 显式清。漏了就是退出服务器后人物简介 / 头像 URL 留在磁盘上。
        val person = fullPersonDetail()
        val datasource = CountingMediaDatasource(personDetailResult = person)
        val fixture = fixture(datasource = datasource, withSession = true)
        assertSuccess(fixture.repository.personDetails(person.ref))
        assertSuccess(fixture.repository.cachedPersonDetail(person.ref))

        SqlCacheLifecycle(fixture.cache).invalidateServer(serverId)

        assertIs<DomainError.NotFound>(assertFailure(fixture.repository.cachedPersonDetail(person.ref)))
    }

    // endregion

    @Test
    fun genreRefreshReplacesMembershipAndImageKinds() = runTest {
        val original = genre(
            id = "genre-1",
            name = "Original",
            images = listOf(
                MediaImage("primary-old", kind = MediaImageKind.Primary),
                MediaImage("backdrop-old", kind = MediaImageKind.Backdrop),
            ),
        )
        val datasource = CountingMediaDatasource(
            genreItems = listOf(
                original,
                genre(
                    id = "genre-2",
                    name = "Removed",
                    images = listOf(MediaImage("removed-primary", kind = MediaImageKind.Primary)),
                ),
            ),
        )
        val fixture = fixture(datasource = datasource, withSession = true)
        val query = GenreQuery(serverId, libraryId)

        assertEquals(2, assertSuccess(fixture.repository.genres(query)).size)

        val refreshed = original.copy(
            name = "Refreshed",
            images = listOf(MediaImage("primary-new", kind = MediaImageKind.Primary)),
        )
        datasource.genreItems = listOf(refreshed)
        assertEquals(
            listOf(refreshed),
            assertSuccess(fixture.repository.genres(query.copy(cachePolicy = CachePolicy.ForceRefresh))),
        )
        assertEquals(
            listOf(refreshed),
            assertSuccess(fixture.repository.genres(query.copy(cachePolicy = CachePolicy.CacheOnly))),
        )
        assertEquals(1L, fixture.cache.cachedMediaImageQueries.countAll().executeAsOne())
    }

    @Test
    fun emptySnapshotsRoundTripWithoutNetwork() = runTest {
        val datasource = CountingMediaDatasource()
        val fixture = fixture(datasource = datasource, withSession = true)

        assertEquals(emptyList(), assertSuccess(fixture.repository.libraries(LibraryQuery(serverId))))
        assertEquals(emptyList(), assertSuccess(fixture.repository.latest(MediaQuery(serverId))))
        assertEquals(emptyList(), assertSuccess(fixture.repository.browse(MediaQuery(serverId))))
        assertEquals(emptyList(), assertSuccess(fixture.repository.genres(GenreQuery(serverId, libraryId))))
        assertEquals(4, datasource.totalCacheableCalls)

        assertEquals(
            emptyList(),
            assertSuccess(fixture.repository.libraries(LibraryQuery(serverId, cachePolicy = CachePolicy.CacheOnly))),
        )
        assertEquals(
            emptyList(),
            assertSuccess(fixture.repository.latest(MediaQuery(serverId, cachePolicy = CachePolicy.CacheOnly))),
        )
        assertEquals(
            emptyList(),
            assertSuccess(fixture.repository.browse(MediaQuery(serverId, cachePolicy = CachePolicy.CacheOnly))),
        )
        assertEquals(
            emptyList(),
            assertSuccess(
                fixture.repository.genres(GenreQuery(serverId, libraryId, cachePolicy = CachePolicy.CacheOnly)),
            ),
        )
        assertEquals(4, datasource.totalCacheableCalls)
    }

    @Test
    fun staleEmptyCacheOnlySnapshotsDoNotRefresh() = runTest {
        var now = 0L
        val datasource = CountingMediaDatasource()
        val fixture = fixture(datasource = datasource, withSession = true, clock = { now }, cacheMaxAgeMs = 1L)

        assertEquals(emptyList(), assertSuccess(fixture.repository.libraries(LibraryQuery(serverId))))
        assertEquals(emptyList(), assertSuccess(fixture.repository.latest(MediaQuery(serverId))))
        assertEquals(emptyList(), assertSuccess(fixture.repository.browse(MediaQuery(serverId))))
        assertEquals(emptyList(), assertSuccess(fixture.repository.genres(GenreQuery(serverId, libraryId))))
        assertEquals(4, datasource.totalCacheableCalls)

        now = 2L
        assertEquals(
            emptyList(),
            assertSuccess(fixture.repository.libraries(LibraryQuery(serverId, cachePolicy = CachePolicy.CacheOnly))),
        )
        assertEquals(
            emptyList(),
            assertSuccess(fixture.repository.latest(MediaQuery(serverId, cachePolicy = CachePolicy.CacheOnly))),
        )
        assertEquals(
            emptyList(),
            assertSuccess(fixture.repository.browse(MediaQuery(serverId, cachePolicy = CachePolicy.CacheOnly))),
        )
        assertEquals(
            emptyList(),
            assertSuccess(
                fixture.repository.genres(GenreQuery(serverId, libraryId, cachePolicy = CachePolicy.CacheOnly)),
            ),
        )
        testScheduler.runCurrent()

        assertEquals(4, datasource.totalCacheableCalls)
    }

    @Test
    fun staleConsumersShareOneBackgroundRefreshPerCacheKey() = runTest {
        var now = 0L
        var calls = 0
        val refreshEntered = CompletableDeferred<Unit>()
        val refreshRelease = CompletableDeferred<Unit>()
        val refreshCommitted = CompletableDeferred<Unit>()
        val dataChangeBus = object : DataChangeBus {
            private val delegate = RealDataChangeBus()
            override val events: SharedFlow<DataChangeEvent> get() = delegate.events

            override fun emit(event: DataChangeEvent) {
                if (event is DataChangeEvent.CachedContentRefreshed) refreshCommitted.complete(Unit)
                delegate.emit(event)
            }
        }
        val base = CountingMediaDatasource(
            libraryItems = listOf(library("library-1", "Original")),
        )
        val datasource = object : MediaDatasource by base {
            override suspend fun libraries(
                session: DatasourceAuthSession,
                query: LibraryQuery,
            ): DatasourceResult<List<LibrarySummary>> {
                calls += 1
                val result = base.libraries(session, query)
                if (calls == 2) {
                    refreshEntered.complete(Unit)
                    refreshRelease.await()
                }
                return result
            }
        }
        // 使用真实 Dispatchers.Default 以支持 ThreadContextElement 传播
        val realRefreshScope = CoroutineScope(SupervisorJob() + kotlinx.coroutines.Dispatchers.Default)
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            clock = { now },
            cacheMaxAgeMs = 1L,
            refreshScope = realRefreshScope,
            dataChangeBus = dataChangeBus,
        )
        val query = LibraryQuery(serverId)

        assertEquals("Original", assertSuccess(fixture.repository.libraries(query)).single().name)
        assertEquals(1, calls)

        now = 2L
        base.libraryItems = listOf(library("library-1", "Refreshed"))
        assertEquals("Original", assertSuccess(fixture.repository.libraries(query)).single().name)
        refreshEntered.await()
        assertEquals("Original", assertSuccess(fixture.repository.libraries(query)).single().name)
        refreshRelease.complete(Unit)
        refreshCommitted.await()

        assertEquals(2, calls)
        assertEquals(
            "Refreshed",
            assertSuccess(fixture.repository.libraries(query)).single().name,
        )

        realRefreshScope.cancel()
    }

    @Test
    fun staleHitBackgroundRefreshInheritsParentTraceId() = runTest {
        // 验证陈旧命中时，后台回源的 datasource 调用携带与 HIT_STALE 日志相同的 traceId（方案 A：
        // withTraceId 显式传播父 trace 进 refreshScope.launch 协程），使 datasource 触发的 HTTP
        // 日志并入「陈旧命中操作节点」，而非另起独立节点。
        var capturedTraceId: String? = null
        val baseDatasource = CountingMediaDatasource(
            latestItems = listOf(
                MediaItem(
                    ref = MediaRef(serverId, MediaId("media-1")),
                    title = "Movie",
                    type = MediaType.Movie,
                    libraryId = libraryId,
                ),
            ),
        )
        val datasource = object : MediaDatasource by baseDatasource {
            override suspend fun latest(
                session: DatasourceAuthSession,
                query: MediaQuery,
            ): DatasourceResult<PagedResult<MediaItem>> {
                // datasource 调用时捕获当前 traceId（若后台刷新正确传播，应等于父操作的 traceId）
                capturedTraceId = currentTraceId()
                return baseDatasource.latest(session, query)
            }
        }
        val logger = RecordingAppLogger()
        var now = 0L
        // 使用真实 Dispatchers.Default 以支持 ThreadContextElement 传播
        val realRefreshScope = CoroutineScope(SupervisorJob() + kotlinx.coroutines.Dispatchers.Default)
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            logger = logger,
            clock = { now },
            cacheMaxAgeMs = 1000L,
            refreshScope = realRefreshScope,
        )

        // 首次：未命中缓存 → 回源，写入缓存
        assertSuccess(fixture.repository.latest(MediaQuery(serverId)))
        val missLog = logger.entries.firstOrNull { it.context?.extras?.get(LogContext.EXTRA_CACHE_RESULT) == LogContext.CACHE_RESULT_MISS }
        assertTrue(missLog != null, "未命中日志应存在: ${logger.entries.map { it.message }}")
        assertTrue(missLog.traceId != null, "未命中日志应有 traceId")

        // 等待真实后台刷新完成
        kotlinx.coroutines.delay(200)

        logger.entries.clear()
        capturedTraceId = null

        // 令缓存陈旧：推进时钟超过 TTL
        now = 2000L

        // 再次请求：陈旧命中 → 立即返回（HIT_STALE 日志）+ 后台刷新异步进行
        assertSuccess(fixture.repository.latest(MediaQuery(serverId)))
        val staleLog = logger.entries.firstOrNull { it.context?.extras?.get(LogContext.EXTRA_CACHE_RESULT) == LogContext.CACHE_RESULT_HIT_STALE }
        assertTrue(staleLog != null, "陈旧命中日志应存在: ${logger.entries.map { "${it.message} extras=${it.context?.extras}" }}")
        val staleTraceId = staleLog.traceId
        assertTrue(staleTraceId != null, "陈旧命中日志应有 traceId")

        // 等待真实后台刷新完成
        kotlinx.coroutines.delay(500)

        // 核心断言：后台刷新的 datasource 调用应携带陈旧节点的 traceId（withTraceId 传播成功）
        assertEquals(
            staleTraceId,
            capturedTraceId,
            "陈旧命中后台回源的 datasource 调用应继承父操作的 traceId，使其触发的 HTTP 日志并入该节点",
        )

        realRefreshScope.cancel()
    }



    @Test
    fun attributionCacheWithoutSessionDoesNotWriteUnscopedRows() = runTest {
        val fixture = fixture(withSession = false)

        fixture.repository.cacheItemLibraryAttribution(
            serverId,
            mapOf(MediaId("series-1") to libraryId),
        )

        assertEquals(0L, fixture.cache.itemLibraryAttributionQueries.countAll().executeAsOne())
    }

    @Test
    fun corruptQuerySnapshotFailsWithoutPartialSuccessOrNetwork() = runTest {
        val datasource = CountingMediaDatasource(
            browseItems = listOf(
                MediaItem(
                    ref = MediaRef(serverId, MediaId("media-1")),
                    title = "Movie",
                    type = MediaType.Movie,
                    libraryId = libraryId,
                ),
            ),
        )
        val fixture = fixture(datasource = datasource, withSession = true)

        assertEquals(1, assertSuccess(fixture.repository.browse(MediaQuery(serverId))).size)
        assertEquals(1, datasource.browseCalls)
        fixture.cache.cachedMediaItemQueries.deleteAll()

        val error = assertFailure(
            fixture.repository.browse(MediaQuery(serverId, cachePolicy = CachePolicy.CacheOnly)),
        )

        assertIs<DomainError.NotFound>(error)
        assertEquals(1, datasource.browseCalls)
    }

    @Test
    fun staleHitBackgroundRefreshInheritsParentTrace() = runTest {
        var capturedTraceIdInRefresh: String? = null
        val baseDatasource = CountingMediaDatasource(
            latestItems = listOf(
                MediaItem(
                    ref = MediaRef(serverId, MediaId("media-1")),
                    title = "Movie",
                    type = MediaType.Movie,
                    libraryId = libraryId,
                ),
            ),
        )
        val datasource = object : MediaDatasource by baseDatasource {
            override suspend fun latest(
                session: DatasourceAuthSession,
                query: MediaQuery,
            ): DatasourceResult<PagedResult<MediaItem>> {
                capturedTraceIdInRefresh = currentTraceId()
                return baseDatasource.latest(session, query)
            }
        }
        val logger = RecordingAppLogger()
        var currentTime = 0L
        // 使用 Dispatchers.Default 而非 TestDispatcher，使 ThreadContextElement 能正确触发
        val realRefreshScope = CoroutineScope(SupervisorJob() + kotlinx.coroutines.Dispatchers.Default)
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            logger = logger,
            clock = { currentTime },
            cacheMaxAgeMs = 1000L,
            refreshScope = realRefreshScope,
        )

        // 首次加载：miss
        assertSuccess(fixture.repository.latest(MediaQuery(serverId)))
        val missLog = logger.entries.first { it.context?.extras?.get(LogContext.EXTRA_CACHE_RESULT) == LogContext.CACHE_RESULT_MISS }

        // 推进时间到缓存过期
        currentTime = 2000L

        // 第二次加载：hit_stale，触发后台刷新
        logger.entries.clear()
        capturedTraceIdInRefresh = null
        var parentTraceId: String? = null
        assertSuccess(fixture.repository.latest(MediaQuery(serverId)))

        val staleLog = logger.entries.first { it.context?.extras?.get(LogContext.EXTRA_CACHE_RESULT) == LogContext.CACHE_RESULT_HIT_STALE }
        parentTraceId = staleLog.traceId

        // 等待后台刷新完成（真实 Dispatchers.Default，需用 delay 等待而非 testScheduler）
        kotlinx.coroutines.delay(500)

        // 验证：后台刷新中 datasource 看到的 traceId 等于父操作的 traceId
        assertNotNull(parentTraceId, "staleLog 应捕获到父操作 traceId")
        assertEquals(parentTraceId, capturedTraceIdInRefresh, "后台刷新应继承父操作的 traceId")

        realRefreshScope.cancel()
    }

    private fun library(
        id: String,
        name: String,
        images: List<MediaImage> = emptyList(),
    ): LibrarySummary = LibrarySummary(
        id = LibraryId(id),
        serverId = serverId,
        name = name,
        supportedTypes = setOf(MediaType.Movie),
        images = images,
    )

    private fun mediaItem(
        id: String,
        title: String,
        images: List<MediaImage> = emptyList(),
    ): MediaItem = MediaItem(
        ref = MediaRef(serverId, MediaId(id)),
        title = title,
        type = MediaType.Movie,
        libraryId = libraryId,
        images = images,
    )

    /**
     * 一份**每个字段都非空**的人物详情（ADR-0059）。
     *
     * 刻意填满，理由同 [fullDetail]：本轮的价值就在于这些能否原样存取。参演作品尤其要填够字段——
     * 它是 `List<MediaItem>`，卡片上要显示年份 / 评分 / 观看态 / 集归属，任一没测到就是那一块假绿。
     */
    private fun fullPersonDetail(): PersonDetail = PersonDetail(
        ref = PersonRef(serverId, PersonId("person-1"), "Cached Actor"),
        name = "Cached Actor",
        overview = "Plays the one who caches things.",
        images = listOf(
            MediaImage(
                url = "https://example.test/person-1/primary",
                fullSizeUrl = "https://example.test/person-1/primary/full",
                kind = MediaImageKind.Primary,
            ),
        ),
        externalIds = mapOf(ExternalIdSource.TMDB to "tmdb-person-1"),
        movies = listOf(
            MediaItem(
                ref = MediaRef(serverId, MediaId("movie-1")),
                title = "Cached Movie",
                type = MediaType.Movie,
                libraryId = libraryId,
                overview = "Movie overview",
                runtime = 90.seconds,
                productionYear = 2023,
                images = listOf(MediaImage("movie-primary", kind = MediaImageKind.Primary)),
                watchedState = WatchedState(
                    serverId = serverId,
                    userId = userId,
                    mediaId = MediaId("movie-1"),
                    status = WatchStatus.InProgress,
                    position = PlaybackPosition(30.seconds, 90.seconds),
                    lastPlayedDate = Instant.fromEpochMilliseconds(1_700_000_000_000L),
                ),
                contentRating = "PG-13",
                genres = listOf("Drama"),
                tags = listOf("tag-1"),
                isFavorite = true,
                communityRating = 7.5,
            ),
        ),
        series = listOf(
            MediaItem(
                ref = MediaRef(serverId, MediaId("series-9")),
                title = "Cached Show",
                type = MediaType.Series,
                libraryId = libraryId,
                productionYear = 2020,
                productionEndYear = 2024,
                episodeCount = 30,
                communityRating = 9.1,
            ),
        ),
    )

    /**
     * 一份**每个「详情独有」块都非空**的剧集详情（ADR-0056）。
     *
     * 刻意填满：本轮的整个价值就在于这些块能否原样存取——季 / 集 / 演职人员 / 章节 / 外部链接 /
     * 外部 id / 入库时间，加上集自身嵌套的 watchedState / chapters / externalLinks。
     * 任何一块留空，round-trip 用例就会在那一块上变成假绿。
     */
    private fun fullDetail(): MediaDetail = MediaDetail(
        ref = MediaRef(serverId, MediaId("series-1")),
        title = "Cached Series",
        type = MediaType.Series,
        libraryId = libraryId,
        overview = "Overview",
        runtime = 45.seconds,
        dateCreated = Instant.fromEpochMilliseconds(1_700_000_000_000L),
        productionYear = 2024,
        productionEndYear = 2025,
        contentRating = "TV-14",
        communityRating = 8.5,
        genres = listOf("Drama"),
        externalIds = mapOf(ExternalIdSource.IMDB to "tt123"),
        externalLinks = listOf(ExternalLink("IMDb", "https://imdb.example/tt123")),
        images = listOf(
            MediaImage(url = "backdrop-thumb", fullSizeUrl = "backdrop-full", kind = MediaImageKind.Backdrop),
            MediaImage(url = "primary-thumb", fullSizeUrl = "primary-full", kind = MediaImageKind.Primary),
        ),
        credits = listOf(
            MediaCredit(
                name = "Lead Actor",
                role = "Someone",
                category = "Actor",
                image = MediaImage(url = "actor-thumb", fullSizeUrl = "actor-full"),
                personRef = PersonRef(serverId, PersonId("person-1"), "Lead Actor"),
            ),
        ),
        watchedState = WatchedState(
            serverId = serverId,
            userId = userId,
            mediaId = MediaId("series-1"),
            status = WatchStatus.InProgress,
            position = PlaybackPosition(30.seconds, 45.seconds),
            lastPlayedDate = Instant.fromEpochMilliseconds(1_700_000_500_000L),
        ),
        isFavorite = true,
        seasons = listOf(
            SeasonSummary(
                id = MediaId("season-1"),
                title = "Season 1",
                seasonNumber = 1,
                episodeCount = 2,
                communityRating = 8.0,
                overview = "Season overview",
                images = listOf(MediaImage(url = "season-thumb", fullSizeUrl = "season-full")),
                externalLinks = listOf(ExternalLink("TheMovieDb", "https://tmdb.example/s1")),
                watchedState = WatchedState(
                    serverId = serverId,
                    userId = userId,
                    mediaId = MediaId("season-1"),
                    status = WatchStatus.Unwatched,
                ),
                isFavorite = true,
                unplayedItemCount = 2,
            ),
        ),
        episodes = listOf(
            EpisodeSummary(
                id = MediaId("episode-1"),
                title = "Episode 1",
                seasonNumber = 1,
                episodeNumber = 1,
                runtime = 20.seconds,
                overview = "Ep overview",
                images = listOf(MediaImage(url = "ep-thumb", fullSizeUrl = "ep-full")),
                watchedState = WatchedState(
                    serverId = serverId,
                    userId = userId,
                    mediaId = MediaId("episode-1"),
                    status = WatchStatus.Watched,
                ),
                isFavorite = true,
                dateCreated = Instant.fromEpochMilliseconds(1_699_000_000_000L),
                externalLinks = listOf(ExternalLink("Trakt", "https://trakt.example/e1")),
                chapters = listOf(MediaChapter(title = "Ep Chapter", startPosition = 5.seconds)),
            ),
            EpisodeSummary(
                id = MediaId("episode-2"),
                title = "Episode 2",
                seasonNumber = 1,
                episodeNumber = 2,
            ),
        ),
        chapters = listOf(
            MediaChapter(title = "Opening", startPosition = 0.seconds, imageUrl = "chapter-0"),
        ),
    )

    private fun genre(
        id: String,
        name: String,
        images: List<MediaImage> = emptyList(),
    ): Genre = Genre(
        id = GenreId(id),
        serverId = serverId,
        libraryId = libraryId,
        name = name,
        images = images,
    )

    private suspend fun TestScope.fixture(
        datasource: MediaDatasource = CountingMediaDatasource(),
        withSession: Boolean = false,
        clock: () -> Long = { 1_000L },
        cacheMaxAgeMs: Long = 12 * 60 * 60 * 1000L,
        settingsStore: SettingsStore = MemorySettingsStore(),
        tokenStore: TokenStore = MemoryTokenStore(),
        logger: AppLogger? = null,
        refreshScope: CoroutineScope = backgroundScope,
        // 默认 EmptyCoroutineContext = 停留在调用方调度器，与「本参数不存在」严格等价，
        // 从而保住 runTest 虚拟时间与既有 ThreadContextElement trace 断言。
        // 生产值是 Dispatchers.IO，由 storageWorkLeavesTheCallerThread 单独钉住。
        storageContext: CoroutineContext = EmptyCoroutineContext,
        dataChangeBus: DataChangeBus = RealDataChangeBus(),
    ): Fixture {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(driver)
        val cache = YanamixCache(driver)
        if (withSession) writeStoredSession(settingsStore, tokenStore)
        return Fixture(
            repository = CachingMediaRepository(
                datasource = datasource,
                cache = cache,
                settingsStore = settingsStore,
                tokenStore = tokenStore,
                refreshScope = refreshScope,
                dataChangeBus = dataChangeBus,
                clock = clock,
                cacheMaxAgeMs = cacheMaxAgeMs,
                logger = logger,
                storageContext = storageContext,
            ),
            cache = cache,
            driver = driver,
            datasource = datasource,
            settingsStore = settingsStore,
            tokenStore = tokenStore,
        )
    }

    private suspend fun writeStoredSession(
        settingsStore: SettingsStore,
        tokenStore: TokenStore,
        userId: String = "user-1",
    ) {
        settingsStore.writeString(
            "emby.servers",
            """
            {"servers":[{"id":"${serverId.value}","baseUrl":"https://example.test","session":{"sessionId":"session-1","userId":"$userId","userName":"Demo"}}]}
            """.trimIndent(),
        )
        tokenStore.write(RealServerRepository.tokenKey(serverId), "token-1")
    }

    private fun <T> assertSuccess(result: DomainResult<T>): T = assertIs<DomainResult.Success<T>>(result).value

    private fun assertFailure(result: DomainResult<*>): DomainError = assertIs<DomainResult.Failure>(result).error

    private fun JdbcSqliteDriver.singleLong(sql: String): Long? = executeQuery(
        identifier = null,
        sql = sql,
        mapper = { cursor ->
            cursor.next().value
            QueryResult.Value(cursor.getLong(0))
        },
        parameters = 0,
        binders = null,
    ).value

    private fun JdbcSqliteDriver.singleString(sql: String): String? = executeQuery(
        identifier = null,
        sql = sql,
        mapper = { cursor ->
            if (cursor.next().value) QueryResult.Value(cursor.getString(0)) else QueryResult.Value(null)
        },
        parameters = 0,
        binders = null,
    ).value

    private data class Fixture(
        val repository: CachingMediaRepository,
        val cache: YanamixCache,
        // 直接持有 driver：损坏快照测试需要绕过 SQLDelight 类型化 API 写入非法枚举值。
        val driver: JdbcSqliteDriver,
        val datasource: MediaDatasource,
        val settingsStore: SettingsStore,
        val tokenStore: TokenStore,
    )

    /** 记录总线事件，用于验证后台刷新的回传（ADR-0041 Amendment / ADR-0052 Decision 5）。 */
    private class RecordingDataChangeBus : DataChangeBus {
        private val delegate = RealDataChangeBus()

        // 后台刷新协程在真实 Dispatchers.Default 上追加事件，测试体同时读取：用 COW 避免并发修改异常。
        val recorded = java.util.concurrent.CopyOnWriteArrayList<DataChangeEvent>()

        override val events: SharedFlow<DataChangeEvent> get() = delegate.events

        override fun emit(event: DataChangeEvent) {
            recorded += event
            delegate.emit(event)
        }
    }

    private class CountingMediaDatasource(
        var libraryItems: List<LibrarySummary> = emptyList(),
        var latestItems: List<MediaItem> = emptyList(),
        var browseItems: List<MediaItem> = emptyList(),
        var genreItems: List<Genre> = emptyList(),
        var watchHistoryItems: List<MediaItem> = emptyList(),
        var favoriteResults: List<SearchResult> = emptyList(),
        // 详情缓存（ADR-0056）：非空时 details() 返回它，供「回源一次 → 之后零网络读回」的用例使用。
        // 为 null 时保持原行为（unsupported），既有用例只数 detailsCalls、不关心返回值。
        var detailResult: MediaDetail? = null,
        // 人物详情缓存（ADR-0059）：同 [detailResult]，非空时 personDetails() 返回它。
        var personDetailResult: PersonDetail? = null,
    ) : MediaDatasource {
        override val identity = DatasourceIdentity(DatasourceId("test"), DatasourceKind.MediaServer, "Test")
        override val capabilities = DatasourceCapabilities()

        var libraryCalls = 0
            private set
        var latestCalls = 0
            private set
        var browseCalls = 0
            private set
        var genreCalls = 0
            private set
        var watchHistoryCalls = 0
            private set
        // 条目级摘要读（ADR-0053）必须零网络。数它是为了钉住「摘要读不会顺手把 details 也拉一遍」。
        var detailsCalls = 0
            private set
        // 人物详情（ADR-0059）：与 detailsCalls 同用途——钉住「仍然每次回源」。
        var personDetailsCalls = 0
            private set
        // 收藏列表（ADR-0054）：媒体路径与演员路径都走缓存（后者自 ADR-0059 起），两者都靠这个计数区分。
        var favoritesCalls = 0
            private set
        var collectionCountUserId: String? = null
            private set
        var lastPlayedUserId: String? = null
            private set

        val totalCacheableCalls: Int
            get() = libraryCalls + latestCalls + browseCalls + genreCalls

        override suspend fun testConnection(request: DatasourceConnectionRequest): DatasourceResult<Unit> =
            DatasourceResult.Success(Unit)

        override suspend fun authenticate(request: DatasourceAuthRequest): DatasourceResult<DatasourceAuthSession> = unsupported()

        override suspend fun restoreSession(session: DatasourceAuthSession): DatasourceResult<DatasourceAuthSession> =
            DatasourceResult.Success(session)

        override suspend fun logout(session: DatasourceAuthSession): DatasourceResult<Unit> = DatasourceResult.Success(Unit)

        override suspend fun libraries(
            session: DatasourceAuthSession,
            query: LibraryQuery,
        ): DatasourceResult<List<LibrarySummary>> {
            libraryCalls += 1
            return DatasourceResult.Success(libraryItems)
        }

        override suspend fun collectionCounts(
            session: DatasourceAuthSession,
        ): DatasourceResult<MediaCollectionCounts> {
            collectionCountUserId = session.user.id.value
            return DatasourceResult.Success(
                MediaCollectionCounts(
                    movieCount = 12,
                    seriesCount = 7,
                    episodeCount = null,
                    artistCount = null,
                    programCount = null,
                    trailerCount = null,
                    songCount = null,
                    albumCount = null,
                    musicVideoCount = null,
                    boxSetCount = null,
                    bookCount = null,
                    itemCount = null,
                ),
            )
        }

        override suspend fun lastPlayedDate(
            session: DatasourceAuthSession,
        ): DatasourceResult<kotlin.time.Instant?> {
            lastPlayedUserId = session.user.id.value
            return DatasourceResult.Success(kotlin.time.Instant.parse("2026-07-10T08:00:00Z"))
        }

        override suspend fun latest(
            session: DatasourceAuthSession,
            query: MediaQuery,
        ): DatasourceResult<PagedResult<MediaItem>> {
            latestCalls += 1
            return DatasourceResult.Success(PagedResult(latestItems))
        }

        override suspend fun browse(
            session: DatasourceAuthSession,
            query: MediaQuery,
        ): DatasourceResult<PagedResult<MediaItem>> {
            browseCalls += 1
            return DatasourceResult.Success(PagedResult(browseItems))
        }

        override suspend fun watchHistory(
            session: DatasourceAuthSession,
            query: MediaQuery,
        ): DatasourceResult<PagedResult<MediaItem>> {
            watchHistoryCalls += 1
            return DatasourceResult.Success(PagedResult(watchHistoryItems))
        }

        override suspend fun genres(
            session: DatasourceAuthSession,
            query: GenreQuery,
        ): DatasourceResult<List<Genre>> {
            genreCalls += 1
            return DatasourceResult.Success(genreItems)
        }

        override suspend fun favorites(
            session: DatasourceAuthSession,
            query: MediaQuery,
        ): DatasourceResult<PagedResult<SearchResult>> {
            favoritesCalls += 1
            return DatasourceResult.Success(PagedResult(favoriteResults))
        }

        override suspend fun search(
            session: DatasourceAuthSession,
            query: SearchQuery,
        ): DatasourceResult<PagedResult<MediaItem>> = unsupported()

        override suspend fun details(session: DatasourceAuthSession, ref: MediaRef): DatasourceResult<MediaDetail> {
            detailsCalls++
            return detailResult?.let { DatasourceResult.Success(it) } ?: unsupported()
        }

        override suspend fun personDetails(session: DatasourceAuthSession, ref: PersonRef): DatasourceResult<PersonDetail> {
            personDetailsCalls++
            return personDetailResult?.let { DatasourceResult.Success(it) } ?: unsupported()
        }

        override suspend fun setFavorite(
            session: DatasourceAuthSession,
            ref: MediaRef,
            favorite: Boolean,
        ): DatasourceResult<Unit> = unsupported()

        override suspend fun playback(
            session: DatasourceAuthSession,
            request: DatasourcePlaybackRequest,
        ): DatasourceResult<DatasourcePlayback> = unsupported()

        override fun playbackReporter(session: DatasourceAuthSession): DatasourcePlaybackReporter? = null

        private fun unsupported(): DatasourceResult.Failure =
            DatasourceResult.Failure(DatasourceError.Unsupported("not needed"))
    }

    // Fake datasource：在被调用时捕获当前 traceId，用于验证后台回源是否继承了父 trace。
    private class TraceCapturingDatasource(
        var libraryItems: List<LibrarySummary> = emptyList(),
    ) : MediaDatasource {
        override val identity = DatasourceIdentity(DatasourceId("test"), DatasourceKind.MediaServer, "Test")
        override val capabilities = DatasourceCapabilities()

        var libraryCalls = 0
            private set
        var lastLibrariesTraceId: String? = null
            private set

        override suspend fun testConnection(request: DatasourceConnectionRequest): DatasourceResult<Unit> =
            DatasourceResult.Success(Unit)

        override suspend fun authenticate(request: DatasourceAuthRequest): DatasourceResult<DatasourceAuthSession> = unsupported()

        override suspend fun restoreSession(session: DatasourceAuthSession): DatasourceResult<DatasourceAuthSession> =
            DatasourceResult.Success(session)

        override suspend fun logout(session: DatasourceAuthSession): DatasourceResult<Unit> = DatasourceResult.Success(Unit)

        override suspend fun libraries(
            session: DatasourceAuthSession,
            query: LibraryQuery,
        ): DatasourceResult<List<LibrarySummary>> {
            libraryCalls += 1
            lastLibrariesTraceId = currentTraceId()
            return DatasourceResult.Success(libraryItems)
        }

        override suspend fun collectionCounts(session: DatasourceAuthSession): DatasourceResult<MediaCollectionCounts> = unsupported()

        override suspend fun lastPlayedDate(session: DatasourceAuthSession): DatasourceResult<kotlin.time.Instant?> = unsupported()

        override suspend fun latest(
            session: DatasourceAuthSession,
            query: MediaQuery,
        ): DatasourceResult<PagedResult<MediaItem>> = unsupported()

        override suspend fun browse(
            session: DatasourceAuthSession,
            query: MediaQuery,
        ): DatasourceResult<PagedResult<MediaItem>> = unsupported()

        override suspend fun genres(
            session: DatasourceAuthSession,
            query: GenreQuery,
        ): DatasourceResult<List<Genre>> = unsupported()

        override suspend fun search(
            session: DatasourceAuthSession,
            query: SearchQuery,
        ): DatasourceResult<PagedResult<MediaItem>> = unsupported()

        override suspend fun details(session: DatasourceAuthSession, ref: MediaRef): DatasourceResult<MediaDetail> = unsupported()

        override suspend fun personDetails(session: DatasourceAuthSession, ref: PersonRef): DatasourceResult<PersonDetail> = unsupported()

        override suspend fun setFavorite(
            session: DatasourceAuthSession,
            ref: MediaRef,
            favorite: Boolean,
        ): DatasourceResult<Unit> = unsupported()

        override suspend fun playback(
            session: DatasourceAuthSession,
            request: DatasourcePlaybackRequest,
        ): DatasourceResult<DatasourcePlayback> = unsupported()

        override fun playbackReporter(session: DatasourceAuthSession): DatasourcePlaybackReporter? = null

        private fun unsupported(): DatasourceResult.Failure =
            DatasourceResult.Failure(DatasourceError.Unsupported("not needed"))
    }

    // Fake logger：记录所有 log 调用的 message、traceId、context，供断言验证。
    private class RecordingAppLogger : AppLogger {
        data class Entry(
            val level: LogLevel,
            val tag: String,
            val message: String,
            val traceId: String?,
            val context: LogContext?,
        )

        // CopyOnWriteArrayList 而非 mutableListOf：陈旧命中类测试用**真实** refreshScope，后台刷新协程
        // 会在测试体读取 entries 的同时追加日志，普通 ArrayList 在此并发下会抛 ConcurrentModificationException
        // （既有 flaky，实测原始代码 12 次中复现 2 次）。写少读多，COW 语义正合适：迭代器基于快照，
        // 不会与并发追加冲突。
        val entries = java.util.concurrent.CopyOnWriteArrayList<Entry>()

        override fun log(
            level: LogLevel,
            tag: String,
            message: String,
            cause: Throwable?,
            context: LogContext?,
        ) {
            entries += Entry(level, tag, message, currentTraceId(), context)
        }
    }

    private class MemoryTokenStore : TokenStore {
        private val values = mutableMapOf<String, String>()

        override suspend fun read(key: String): String? = values[key]

        override suspend fun write(key: String, value: String?) {
            if (value == null) values.remove(key) else values[key] = value
        }
    }

    private open class MemorySettingsStore : SettingsStore {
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

    private companion object {
        val serverId = ServerId("server-1")
        val libraryId = LibraryId("library-1")

        // 会话里的用户 id（fixture(withSession = true) 写入的就是这一个）。此前各处内联 UserId("user-1")，
        // 而 ADR-0056 的用例要按 (server, user, media) 主键直接改缓存行，需要一个具名引用。
        val userId = UserId("user-1")
    }
}
