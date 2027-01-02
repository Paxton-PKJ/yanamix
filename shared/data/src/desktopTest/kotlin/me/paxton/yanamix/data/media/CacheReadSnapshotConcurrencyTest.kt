package me.paxton.yanamix.data.media

import app.cash.sqldelight.db.SqlDriver
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.nio.file.Files
import java.nio.file.Path
import java.sql.Connection
import java.sql.DriverManager
import java.util.Properties
import java.util.concurrent.Callable
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import me.paxton.yanamix.data.cache.CacheRead
import me.paxton.yanamix.data.cache.CacheScope
import me.paxton.yanamix.data.cache.CachedImageOwnerKind
import me.paxton.yanamix.data.cache.CachedMediaAggregateVersion
import me.paxton.yanamix.data.cache.CachedMediaDetailPayload
import me.paxton.yanamix.data.cache.CachedPersonDetailPayload
import me.paxton.yanamix.data.cache.MediaMembershipStore
import me.paxton.yanamix.data.cache.MediaSyncWatermark
import me.paxton.yanamix.data.cache.MembershipSyncWatermark
import me.paxton.yanamix.data.cache.SqlCacheLifecycle
import me.paxton.yanamix.data.cache.YanamixCache
import me.paxton.yanamix.data.cache.cachedMediaJson
import me.paxton.yanamix.data.cache.createDesktopCacheDriver
import me.paxton.yanamix.data.cache.readMediaSummaries
import me.paxton.yanamix.data.cache.readMediaSummary
import me.paxton.yanamix.data.cache.selectEffectiveUserStates
import me.paxton.yanamix.data.cache.toPayload
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PersonId
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaImage
import me.paxton.yanamix.domain.media.MediaImageKind
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.PersonDetail
import me.paxton.yanamix.domain.playback.WatchStatus
import me.paxton.yanamix.domain.playback.WatchedState
import me.paxton.yanamix.platform.api.logging.AppLogger

/**
 * Deterministic Desktop WAL concurrency regression tests proving that multi-query cache readers
 * and reactive observers never tear into false [CacheRead.Corrupt] results when interleaved with
 * [SharedScopeMediaGc.deleteUnreferencedMediaRows], and never block on `writeLock` while a writer
 * holds an active write transaction.
 */
class CacheReadSnapshotConcurrencyTest {

    @Test
    fun readCachedItemsInterleavedWithScopeGcNeverReturnsFalseCorrupt() {
        withWalFixture("read-cached-items-gc") { fixture ->
            val cacheKey = "browse:concurrent-gc"
            fixture.cache.transaction {
                fixture.seedBrowseQuery(SCOPE, cacheKey, listOf("item-1", "item-2"))
            }

            val result = fixture.runInterleavedWithGc(
                pauseBeforeSql = { sql -> "FROM CachedMediaUserState" in sql },
                reader = { fixture.snapshots.readCachedItems(SCOPE, cacheKey) },
                retireAndGc = {
                    fixture.cache.transaction {
                        fixture.cache.cachedQueryResultQueries.deleteByCacheKey(
                            cacheKey,
                            SCOPE.serverId.value,
                            SCOPE.userId.value,
                        )
                        fixture.gc.deleteUnreferencedMediaRows(SCOPE)
                    }
                },
            )

            val hit = assertIs<CacheRead.Hit<List<MediaItem>>>(
                result,
                "Mid-snapshot GC must not tear readCachedItems into CacheRead.Corrupt",
            )
            assertEquals(listOf("item-1", "item-2"), hit.value.map { it.ref.mediaId.value })
            // Post-commit read reflects retired items cleanly.
            val after = assertIs<CacheRead.Hit<List<MediaItem>>>(fixture.snapshots.readCachedItems(SCOPE, cacheKey))
            assertEquals(emptyList(), after.value)
        }
    }

    @Test
    fun readDerivedItemsInterleavedWithScopeGcNeverReturnsFalseCorrupt() {
        withWalFixture("read-derived-items-gc") { fixture ->
            fixture.cache.transaction {
                fixture.seedMembership(SCOPE, listOf("fav-1", "fav-2"), favoriteIds = setOf("fav-1", "fav-2"))
            }

            val query = MediaQuery(SCOPE.serverId)
            val result = fixture.runInterleavedWithGc(
                pauseBeforeSql = { sql -> "FROM CachedMediaItem" in sql && "WHERE" in sql },
                reader = {
                    fixture.snapshots.readDerivedItems(
                        scope = SCOPE,
                        query = query,
                        cacheKey = "derived:favorites",
                        kind = DerivedListKind.Favorites,
                    )
                },
                retireAndGc = {
                    fixture.cache.transaction {
                        fixture.cache.cachedMediaLibraryMembershipQueries.deleteByUser(
                            SCOPE.serverId.value,
                            SCOPE.userId.value,
                        )
                        fixture.gc.deleteUnreferencedMediaRows(SCOPE)
                    }
                },
            )

            val hit = assertIs<CacheRead.Hit<List<MediaItem>>>(
                result,
                "Mid-snapshot GC must not tear readDerivedItems into CacheRead.Corrupt",
            )
            assertEquals(setOf("fav-1", "fav-2"), hit.value.map { it.ref.mediaId.value }.toSet())
            val after = assertIs<CacheRead.Hit<List<MediaItem>>>(
                fixture.snapshots.readDerivedItems(SCOPE, query, "derived:favorites", DerivedListKind.Favorites),
            )
            assertEquals(emptyList(), after.value)
        }
    }

    @Test
    fun readMediaSummaryAndSummariesInterleavedWithScopeGcNeverReturnFalseCorrupt() {
        withWalFixture("read-summary-gc") { fixture ->
            fixture.cache.transaction {
                fixture.seedBrowseQuery(SCOPE, "summary-root", listOf("sum-1", "sum-2"))
            }

            val singleResult = fixture.runInterleavedWithGc(
                pauseBeforeSql = { sql -> "FROM CachedMediaUserState" in sql },
                reader = { fixture.cache.readMediaSummary(SCOPE, MediaId("sum-1")) },
                retireAndGc = {
                    fixture.cache.transaction {
                        fixture.cache.cachedQueryResultQueries.deleteByCacheKey(
                            "summary-root",
                            SCOPE.serverId.value,
                            SCOPE.userId.value,
                        )
                        fixture.gc.deleteUnreferencedMediaRows(SCOPE)
                    }
                },
            )
            val singleHit = assertIs<CacheRead.Hit<MediaItem>>(singleResult)
            assertEquals("sum-1", singleHit.value.ref.mediaId.value)
            assertEquals(CacheRead.Miss, fixture.cache.readMediaSummary(SCOPE, MediaId("sum-1")))

            // Re-seed and test batch readMediaSummaries.
            fixture.cache.transaction {
                fixture.seedBrowseQuery(SCOPE, "summary-root-2", listOf("sum-3", "sum-4"))
            }
            val batchResult = fixture.runInterleavedWithGc(
                pauseBeforeSql = { sql -> "FROM CachedMediaUserState" in sql },
                reader = { fixture.cache.readMediaSummaries(SCOPE, listOf(MediaId("sum-3"), MediaId("sum-4"))) },
                retireAndGc = {
                    fixture.cache.transaction {
                        fixture.cache.cachedQueryResultQueries.deleteByCacheKey(
                            "summary-root-2",
                            SCOPE.serverId.value,
                            SCOPE.userId.value,
                        )
                        fixture.gc.deleteUnreferencedMediaRows(SCOPE)
                    }
                },
            )
            assertIs<CacheRead.Hit<MediaItem>>(batchResult.getValue(MediaId("sum-3")))
            assertIs<CacheRead.Hit<MediaItem>>(batchResult.getValue(MediaId("sum-4")))
        }
    }

    @Test
    fun readCachedDetailAndDetailsInterleavedWithScopeGcNeverReturnFalseCorrupt() {
        withWalFixture("read-detail-gc") { fixture ->
            val ref1 = MediaRef(SCOPE.serverId, MediaId("detail-1"))
            val ref2 = MediaRef(SCOPE.serverId, MediaId("detail-2"))
            fixture.cache.transaction {
                fixture.seedMovieDetail(SCOPE, "detail-1")
                fixture.seedMovieDetail(SCOPE, "detail-2")
            }

            val singleResult = fixture.runInterleavedWithGc(
                pauseBeforeSql = { sql -> "FROM CachedMediaUserState" in sql },
                reader = { fixture.snapshots.readCachedDetail(SCOPE, ref1) },
                retireAndGc = {
                    fixture.cache.transaction {
                        fixture.cache.cachedMediaDetailQueries.deleteById(
                            SCOPE.serverId.value,
                            SCOPE.userId.value,
                            "detail-1",
                        )
                        fixture.cache.cachedMediaDetailRefQueries.deleteByDetail(
                            SCOPE.serverId.value,
                            SCOPE.userId.value,
                            "detail-1",
                        )
                        fixture.gc.deleteUnreferencedMediaRows(SCOPE)
                    }
                },
            )
            assertIs<CacheRead.Hit<MediaDetail>>(singleResult)
            assertEquals(CacheRead.Miss, fixture.snapshots.readCachedDetail(SCOPE, ref1))

            val batchResult = fixture.runInterleavedWithGc(
                pauseBeforeSql = { sql -> "FROM CachedMediaUserState" in sql },
                reader = { fixture.snapshots.readCachedDetails(SCOPE, listOf(ref2)) },
                retireAndGc = {
                    fixture.cache.transaction {
                        fixture.cache.cachedMediaDetailQueries.deleteById(
                            SCOPE.serverId.value,
                            SCOPE.userId.value,
                            "detail-2",
                        )
                        fixture.cache.cachedMediaDetailRefQueries.deleteByDetail(
                            SCOPE.serverId.value,
                            SCOPE.userId.value,
                            "detail-2",
                        )
                        fixture.gc.deleteUnreferencedMediaRows(SCOPE)
                    }
                },
            )
            assertIs<CacheRead.Hit<MediaDetail>>(batchResult.getValue(ref2))
            assertEquals(CacheRead.Miss, fixture.snapshots.readCachedDetail(SCOPE, ref2))
        }
    }

    @Test
    fun readCachedPersonDetailInterleavedWithScopeGcNeverReturnsFalseCorrupt() {
        withWalFixture("read-person-detail-gc") { fixture ->
            val personRef = PersonRef(SCOPE.serverId, PersonId("person-1"), "Person 1")
            fixture.cache.transaction {
                fixture.seedPersonDetail(SCOPE, "person-1", movieId = "person-movie-1")
            }

            val result = fixture.runInterleavedWithGc(
                pauseBeforeSql = { sql -> "FROM CachedMediaUserState" in sql },
                reader = { fixture.snapshots.readCachedPersonDetail(SCOPE, personRef) },
                retireAndGc = {
                    fixture.cache.transaction {
                        fixture.cache.cachedPersonDetailQueries.deleteById(
                            SCOPE.serverId.value,
                            SCOPE.userId.value,
                            "person-1",
                        )
                        fixture.cache.cachedPersonDetailRefQueries.deleteByPerson(
                            SCOPE.serverId.value,
                            SCOPE.userId.value,
                            "person-1",
                        )
                        fixture.gc.deleteUnreferencedMediaRows(SCOPE)
                    }
                },
            )
            val hit = assertIs<CacheRead.Hit<PersonDetail>>(result)
            assertEquals("person-1", hit.value.ref.personId.value)
            assertEquals(CacheRead.Miss, fixture.snapshots.readCachedPersonDetail(SCOPE, personRef))
        }
    }

    @Test
    fun reactiveObserversInterleavedWithScopeGcNeverEmitFalseCorrupt() {
        withWalFixture("observers-gc") { fixture ->
            val cacheKey = "browse:obs-gc"
            val summaryRef = MediaRef(SCOPE.serverId, MediaId("obs-item-1"))
            val detailRef = MediaRef(SCOPE.serverId, MediaId("obs-detail-1"))
            val personRef = PersonRef(SCOPE.serverId, PersonId("obs-person-1"), "Obs Person")

            fixture.cache.transaction {
                fixture.seedBrowseQuery(SCOPE, cacheKey, listOf("obs-item-1"))
                fixture.seedMembership(SCOPE, listOf("obs-item-1"), favoriteIds = setOf("obs-item-1"))
                fixture.seedMovieDetail(SCOPE, "obs-detail-1")
                fixture.seedPersonDetail(SCOPE, "obs-person-1", movieId = "obs-person-movie-1")
            }

            val observerExecutor = Executors.newFixedThreadPool(2) { r ->
                Thread(r, "wal-observer-worker").apply { isDaemon = true }
            }
            val observerDispatcher = observerExecutor.asCoroutineDispatcher()
            val scope = CoroutineScope(SupervisorJob() + observerDispatcher)
            val snapshots = MediaCacheSnapshots(fixture.lifecycle, observerDispatcher)

            val browseEmissions = CopyOnWriteArrayList<CacheRead<List<MediaItem>>>()
            val derivedEmissions = CopyOnWriteArrayList<CacheRead<List<MediaItem>>>()
            val summaryEmissions = CopyOnWriteArrayList<CacheRead<MediaItem>>()
            val detailEmissions = CopyOnWriteArrayList<CacheRead<MediaDetail>>()
            val personEmissions = CopyOnWriteArrayList<CacheRead<PersonDetail>>()

            val initialReady = CountDownLatch(5)
            val postGcReady = CountDownLatch(5)
            val browseInitial = AtomicBoolean(false)
            val derivedInitial = AtomicBoolean(false)
            val summaryInitial = AtomicBoolean(false)
            val detailInitial = AtomicBoolean(false)
            val personInitial = AtomicBoolean(false)
            val browsePost = AtomicBoolean(false)
            val derivedPost = AtomicBoolean(false)
            val summaryPost = AtomicBoolean(false)
            val detailPost = AtomicBoolean(false)
            val personPost = AtomicBoolean(false)

            try {
                scope.launch {
                    snapshots.observeCachedItems(SCOPE, cacheKey).collect { read ->
                        browseEmissions += read
                        if (read is CacheRead.Hit && read.value.isNotEmpty() && browseInitial.compareAndSet(false, true)) {
                            initialReady.countDown()
                        } else if (read is CacheRead.Hit && read.value.isEmpty() && browsePost.compareAndSet(false, true)) {
                            postGcReady.countDown()
                        }
                    }
                }
                scope.launch {
                    snapshots.observeDerivedItems(SCOPE, MediaQuery(SCOPE.serverId), "derived:fav", DerivedListKind.Favorites).collect { read ->
                        derivedEmissions += read
                        if (read is CacheRead.Hit && read.value.isNotEmpty() && derivedInitial.compareAndSet(false, true)) {
                            initialReady.countDown()
                        } else if (read is CacheRead.Hit && read.value.isEmpty() && derivedPost.compareAndSet(false, true)) {
                            postGcReady.countDown()
                        }
                    }
                }
                scope.launch {
                    snapshots.observeCachedMediaSummary(SCOPE, summaryRef).collect { read ->
                        summaryEmissions += read
                        if (read is CacheRead.Hit && summaryInitial.compareAndSet(false, true)) {
                            initialReady.countDown()
                        } else if (read is CacheRead.Miss && summaryPost.compareAndSet(false, true)) {
                            postGcReady.countDown()
                        }
                    }
                }
                scope.launch {
                    snapshots.observeCachedDetail(SCOPE, detailRef).collect { read ->
                        detailEmissions += read
                        if (read is CacheRead.Hit && detailInitial.compareAndSet(false, true)) {
                            initialReady.countDown()
                        } else if (read is CacheRead.Miss && detailPost.compareAndSet(false, true)) {
                            postGcReady.countDown()
                        }
                    }
                }
                scope.launch {
                    snapshots.observeCachedPersonDetail(SCOPE, personRef).collect { read ->
                        personEmissions += read
                        if (read is CacheRead.Hit && personInitial.compareAndSet(false, true)) {
                            initialReady.countDown()
                        } else if (read is CacheRead.Miss && personPost.compareAndSet(false, true)) {
                            postGcReady.countDown()
                        }
                    }
                }

                assertTrue(initialReady.await(15, TimeUnit.SECONDS), "All five observers must emit initial Hit")

                // Retire all roots and run SharedScopeMediaGc in one write transaction.
                fixture.cache.transaction {
                    fixture.cache.cachedQueryResultQueries.deleteByCacheKey(
                        cacheKey,
                        SCOPE.serverId.value,
                        SCOPE.userId.value,
                    )
                    fixture.cache.cachedMediaLibraryMembershipQueries.deleteByUser(
                        SCOPE.serverId.value,
                        SCOPE.userId.value,
                    )
                    fixture.cache.cachedMediaDetailQueries.deleteById(
                        SCOPE.serverId.value,
                        SCOPE.userId.value,
                        "obs-detail-1",
                    )
                    fixture.cache.cachedMediaDetailRefQueries.deleteByDetail(
                        SCOPE.serverId.value,
                        SCOPE.userId.value,
                        "obs-detail-1",
                    )
                    fixture.cache.cachedPersonDetailQueries.deleteById(
                        SCOPE.serverId.value,
                        SCOPE.userId.value,
                        "obs-person-1",
                    )
                    fixture.cache.cachedPersonDetailRefQueries.deleteByPerson(
                        SCOPE.serverId.value,
                        SCOPE.userId.value,
                        "obs-person-1",
                    )
                    fixture.gc.deleteUnreferencedMediaRows(SCOPE)
                }

                assertTrue(postGcReady.await(15, TimeUnit.SECONDS), "All five observers must converge to post-GC state")

                assertTrue(browseEmissions.none { it is CacheRead.Corrupt }, "observeCachedItems emitted Corrupt: $browseEmissions")
                assertTrue(derivedEmissions.none { it is CacheRead.Corrupt }, "observeDerivedItems emitted Corrupt: $derivedEmissions")
                assertTrue(summaryEmissions.none { it is CacheRead.Corrupt }, "observeCachedMediaSummary emitted Corrupt: $summaryEmissions")
                assertTrue(detailEmissions.none { it is CacheRead.Corrupt }, "observeCachedDetail emitted Corrupt: $detailEmissions")
                assertTrue(personEmissions.none { it is CacheRead.Corrupt }, "observeCachedPersonDetail emitted Corrupt: $personEmissions")
            } finally {
                scope.cancel()
                observerExecutor.shutdownNow()
            }
        }
    }

    @Test
    fun snapshotReadersCompleteConcurrentlyWhileWriterHoldsWriteLock() {
        withWalFixture("nonblocking-readers") { fixture ->
            val cacheKey = "browse:nonblocking"
            val ref = MediaRef(SCOPE.serverId, MediaId("nb-1"))
            fixture.cache.transaction {
                fixture.seedBrowseQuery(SCOPE, cacheKey, listOf("nb-1"))
                fixture.seedMovieDetail(SCOPE, "nb-1")
            }

            val writerExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "nb-writer").apply { isDaemon = true } }
            val readerExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "nb-reader").apply { isDaemon = true } }
            val writerHoldingLock = CountDownLatch(1)
            val releaseWriter = CountDownLatch(1)
            try {
                val writer = writerExecutor.submit(Callable {
                    fixture.cache.transaction {
                        fixture.cache.cacheMetadataQueries.upsert(
                            cache_key = "unrelated-writer-key",
                            server_id = SCOPE.serverId.value,
                            user_id = SCOPE.userId.value,
                            family_key = "browse",
                            last_refresh_epoch_ms = 9_999L,
                        )
                        writerHoldingLock.countDown()
                        check(releaseWriter.await(30, TimeUnit.SECONDS)) { "writer was not released" }
                    }
                })
                assertTrue(writerHoldingLock.await(15, TimeUnit.SECONDS), "Writer must hold writeLock")

                // Every snapshot reader and EffectiveUserStateQuery must finish BEFORE releaseWriter is triggered.
                val reader = readerExecutor.submit(Callable {
                    val items = assertIs<CacheRead.Hit<List<MediaItem>>>(fixture.snapshots.readCachedItems(SCOPE, cacheKey))
                    val summary = assertIs<CacheRead.Hit<MediaItem>>(fixture.cache.readMediaSummary(SCOPE, ref.mediaId))
                    val detail = assertIs<CacheRead.Hit<MediaDetail>>(fixture.snapshots.readCachedDetail(SCOPE, ref))
                    val userStates = fixture.cache.cachedMediaUserStateQueries
                        .selectEffectiveUserStates(SCOPE.serverId.value, SCOPE.userId.value, listOf("nb-1"))
                        .executeAsList()
                    listOf(items.value.size, 1, 1, userStates.size)
                })
                assertEquals(
                    listOf(1, 1, 1, 1),
                    reader.get(5, TimeUnit.SECONDS),
                    "Snapshot readers must not block on writeLock",
                )

                releaseWriter.countDown()
                writer.get(15, TimeUnit.SECONDS)
            } finally {
                releaseWriter.countDown()
                writerExecutor.shutdownNow()
                readerExecutor.shutdownNow()
            }
        }
    }

    @Test
    fun genuineMissingUserStateStillReturnsCacheReadCorrupt() {
        withWalFixture("genuine-corrupt") { fixture ->
            val cacheKey = "browse:genuine-corrupt"
            fixture.cache.transaction {
                fixture.seedBrowseQuery(SCOPE, cacheKey, listOf("corrupt-1"))
                // Deliberately delete only CachedMediaUserState in a committed transaction to simulate true corruption.
                fixture.driver.execute(
                    null,
                    "DELETE FROM CachedMediaUserState WHERE server_id = ? AND user_id = ? AND media_id = ?",
                    3,
                ) {
                    bindString(0, SCOPE.serverId.value)
                    bindString(1, SCOPE.userId.value)
                    bindString(2, "corrupt-1")
                }
            }
            assertIs<CacheRead.Corrupt>(fixture.snapshots.readCachedItems(SCOPE, cacheKey))
            assertIs<CacheRead.Corrupt>(fixture.cache.readMediaSummary(SCOPE, MediaId("corrupt-1")))
        }
    }

    private inline fun withWalFixture(name: String, block: (WalFixture) -> Unit) {
        val directory: Path = Files.createTempDirectory("cache-read-snapshot-$name-")
        var hook: ((String) -> Unit)? = null
        val driver = createDesktopCacheDriver(
            databaseDirPath = directory.toAbsolutePath().toString(),
            logger = silentLogger(),
            connect = { url, properties ->
                val real = DriverManager.getConnection(url, properties)
                Proxy.newProxyInstance(
                    Connection::class.java.classLoader,
                    arrayOf(Connection::class.java),
                ) { _, method, args ->
                    if (method.name == "prepareStatement") {
                        val sql = args?.firstOrNull() as? String
                        if (sql != null) hook?.invoke(sql)
                    }
                    try {
                        method.invoke(real, *(args ?: emptyArray()))
                    } catch (e: InvocationTargetException) {
                        throw e.targetException
                    }
                } as Connection
            },
        )
        try {
            val cache = YanamixCache(driver)
            val lifecycle = SqlCacheLifecycle(cache)
            val snapshots = MediaCacheSnapshots(lifecycle, Dispatchers.IO)
            val gc = SharedScopeMediaGc(driver)
            block(WalFixture(driver, cache, lifecycle, snapshots, gc, setHook = { hook = it }))
        } finally {
            hook = null
            driver.close()
            Files.walk(directory).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach { Files.delete(it) } }
        }
    }

    private class WalFixture(
        val driver: SqlDriver,
        val cache: YanamixCache,
        val lifecycle: SqlCacheLifecycle,
        val snapshots: MediaCacheSnapshots,
        val gc: SharedScopeMediaGc,
        private val setHook: (((String) -> Unit)?) -> Unit,
    ) {
        fun <T> runInterleavedWithGc(
            pauseBeforeSql: (String) -> Boolean,
            reader: () -> T,
            retireAndGc: () -> Unit,
        ): T {
            val readerPaused = CountDownLatch(1)
            val writerCommitted = CountDownLatch(1)
            val pausedOnce = AtomicBoolean(false)
            val readerThreadName = "wal-interleaved-reader"
            val readerExecutor = Executors.newSingleThreadExecutor { r ->
                Thread(r, readerThreadName).apply { isDaemon = true }
            }
            val writerExecutor = Executors.newSingleThreadExecutor { r ->
                Thread(r, "wal-interleaved-writer").apply { isDaemon = true }
            }
            setHook { sql ->
                if (Thread.currentThread().name == readerThreadName && pauseBeforeSql(sql) && pausedOnce.compareAndSet(false, true)) {
                    readerPaused.countDown()
                    check(writerCommitted.await(30, TimeUnit.SECONDS)) { "Writer did not commit in time" }
                }
            }
            try {
                val readFuture = readerExecutor.submit(Callable { reader() })
                assertTrue(readerPaused.await(15, TimeUnit.SECONDS), "Reader must pause mid-snapshot before second query")
                val writeFuture = writerExecutor.submit(Callable {
                    retireAndGc()
                    writerCommitted.countDown()
                })
                writeFuture.get(15, TimeUnit.SECONDS)
                return readFuture.get(15, TimeUnit.SECONDS)
            } finally {
                setHook(null)
                writerCommitted.countDown()
                readerExecutor.shutdownNow()
                writerExecutor.shutdownNow()
            }
        }

        fun seedBrowseQuery(scope: CacheScope, cacheKey: String, mediaIds: List<String>) {
            cache.cacheMetadataQueries.upsert(
                cache_key = cacheKey,
                server_id = scope.serverId.value,
                user_id = scope.userId.value,
                family_key = "browse",
                last_refresh_epoch_ms = 1_000L,
            )
            mediaIds.forEachIndexed { index, mediaId ->
                seedMediaItem(scope, mediaId, cacheKey, isFavorite = false)
                cache.cachedQueryResultQueries.insertOrReplace(
                    cache_key = cacheKey,
                    server_id = scope.serverId.value,
                    user_id = scope.userId.value,
                    media_id = mediaId,
                    position = index.toLong(),
                )
            }
        }

        fun seedMembership(scope: CacheScope, mediaIds: List<String>, favoriteIds: Set<String>) {
            mediaIds.forEach { mediaId ->
                seedMediaItem(scope, mediaId, sourceKey = "membership", isFavorite = mediaId in favoriteIds)
            }
            MediaMembershipStore(cache).replaceMembersAndWatermark(
                serverId = scope.serverId,
                userId = scope.userId,
                members = mediaIds.map(::MediaId),
                watermark = MediaSyncWatermark(MembershipSyncWatermark(Instant.fromEpochMilliseconds(1_000L))),
                lastRefreshEpochMs = 1_000L,
            )
        }

        fun seedMediaItem(scope: CacheScope, mediaId: String, sourceKey: String, isFavorite: Boolean) {
            cache.cachedMediaItemQueries.insertOrReplaceProjected(
                server_id = scope.serverId.value,
                user_id = scope.userId.value,
                media_id = mediaId,
                title = "Title $mediaId",
                type = MediaType.Movie.name,
                library_id = LIBRARY_ID.value,
                overview = "Overview $mediaId",
                runtime_ms = 3_600_000L,
                production_year = 2024L,
                production_end_year = null,
                episode_count = null,
                community_rating = 8.0,
                genres = null,
                content_rating = null,
                tags = null,
                series_id = null,
                series_title = null,
                season_number = null,
                episode_number = null,
                aggregate_version = CachedMediaAggregateVersion,
                projected_commit_id = 1L,
                cached_at_epoch_ms = 1_000L,
            )
            cache.cachedMediaImageQueries.insertOrReplace(
                server_id = scope.serverId.value,
                user_id = scope.userId.value,
                owner_kind = CachedImageOwnerKind.Media.name,
                owner_id = mediaId,
                source_key = sourceKey,
                source_kind = "Browse",
                url = "https://example.test/$mediaId/primary",
                full_size_url = "https://example.test/$mediaId/full",
                kind = MediaImageKind.Primary.name,
                cached_at_epoch_ms = 1_000L,
            )
            seedUserState(scope, mediaId, isFavorite)
        }

        fun seedMovieDetail(scope: CacheScope, mediaId: String) {
            val detail = MediaDetail(
                ref = MediaRef(scope.serverId, MediaId(mediaId)),
                title = "Detail $mediaId",
                type = MediaType.Movie,
                libraryId = LIBRARY_ID,
                overview = "Overview $mediaId",
                watchedState = WatchedState(scope.serverId, scope.userId, MediaId(mediaId), WatchStatus.Unwatched),
                isFavorite = false,
            )
            cache.cachedMediaDetailQueries.insertOrReplace(
                server_id = scope.serverId.value,
                user_id = scope.userId.value,
                media_id = mediaId,
                payload = cachedMediaJson.encodeToString(detail.toPayload()),
                payload_version = CachedMediaDetailPayload.VERSION,
                cached_at_epoch_ms = 1_000L,
            )
            cache.cachedMediaDetailRefQueries.insertOrReplace(
                server_id = scope.serverId.value,
                user_id = scope.userId.value,
                detail_media_id = mediaId,
                ref_media_id = mediaId,
                ref_kind = "Movie",
                payload_version = CachedMediaDetailPayload.VERSION,
            )
            seedUserState(scope, mediaId, isFavorite = false)
        }

        fun seedPersonDetail(scope: CacheScope, personId: String, movieId: String) {
            val movie = MediaItem(
                ref = MediaRef(scope.serverId, MediaId(movieId)),
                title = "Movie $movieId",
                type = MediaType.Movie,
                libraryId = LIBRARY_ID,
                isFavorite = false,
            )
            val detail = PersonDetail(
                ref = PersonRef(scope.serverId, PersonId(personId), "Person $personId"),
                name = "Person $personId",
                overview = "Bio $personId",
                movies = listOf(movie),
            )
            cache.cachedPersonDetailQueries.insertOrReplace(
                server_id = scope.serverId.value,
                user_id = scope.userId.value,
                person_id = personId,
                payload = cachedMediaJson.encodeToString(detail.toPayload()),
                payload_version = CachedPersonDetailPayload.VERSION,
                cached_at_epoch_ms = 1_000L,
            )
            cache.cachedPersonDetailRefQueries.insertOrReplace(
                server_id = scope.serverId.value,
                user_id = scope.userId.value,
                person_id = personId,
                ref_media_id = movieId,
                ref_kind = "Movie",
                payload_version = CachedPersonDetailPayload.VERSION,
            )
            seedUserState(scope, movieId, isFavorite = false)
        }

        fun seedUserState(scope: CacheScope, mediaId: String, isFavorite: Boolean) {
            cache.cachedMediaUserStateQueries.insertOrReplace(
                server_id = scope.serverId.value,
                user_id = scope.userId.value,
                media_id = mediaId,
                watched_status = WatchStatus.Unwatched.name,
                playback_position_ms = null,
                playback_duration_ms = null,
                last_played_epoch_ms = null,
                is_favorite = if (isFavorite) 1L else 0L,
                unplayed_item_count = null,
                cached_at_epoch_ms = 1_000L,
            )
        }
    }

    private fun silentLogger(): AppLogger =
        Proxy.newProxyInstance(AppLogger::class.java.classLoader, arrayOf(AppLogger::class.java)) { _, _, _ -> null } as AppLogger

    private companion object {
        val SCOPE = CacheScope(ServerId("server-wal-conc"), UserId("user-wal-conc"))
        val LIBRARY_ID = LibraryId("lib-1")
    }
}
