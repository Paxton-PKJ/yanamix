package me.paxton.yanamix.data.media

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.withContext
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.sql.Connection
import java.sql.DriverManager
import java.sql.SQLException
import java.util.Properties
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.reflect.KClass
import kotlin.io.path.createTempDirectory
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import me.paxton.yanamix.data.aggregation.RealAggregateContentUseCase
import me.paxton.yanamix.data.aggregation.ServerResourceUpdate
import me.paxton.yanamix.data.cache.CacheRead
import me.paxton.yanamix.data.cache.CacheScope
import me.paxton.yanamix.data.cache.CachedMediaDetailPayload
import me.paxton.yanamix.data.cache.CachedPersonDetailPayload
import me.paxton.yanamix.data.cache.MediaMembershipStore
import me.paxton.yanamix.data.cache.MediaSummaryBatchSize
import me.paxton.yanamix.data.cache.MembershipSyncWatermark
import me.paxton.yanamix.data.cache.MediaSyncWatermark
import me.paxton.yanamix.data.cache.SelectEffectiveByMediaIds
import me.paxton.yanamix.data.cache.SerializedWriteSqliteDriver
import me.paxton.yanamix.data.cache.createDesktopCacheDriver
import me.paxton.yanamix.data.cache.SqlCacheLifecycle
import me.paxton.yanamix.data.cache.YanamixCache
import me.paxton.yanamix.data.cache.readMediaSummaries
import me.paxton.yanamix.data.cache.readMediaSummary
import me.paxton.yanamix.data.cache.selectEffectiveUserStates
import me.paxton.yanamix.data.sync.PendingOperationStore
import me.paxton.yanamix.data.sync.PendingOperationInput
import me.paxton.yanamix.data.sync.PendingOperationKind
import me.paxton.yanamix.data.sync.PendingOperationSynchronizer
import me.paxton.yanamix.data.sync.enqueueProgress
import me.paxton.yanamix.data.fake.FakeLibraryCategoryPreferenceRepository
import me.paxton.yanamix.data.fake.FakeServerRepository
import me.paxton.yanamix.data.playback.PlaybackTracksCacheStore
import me.paxton.yanamix.data.server.RealServerRepository
import me.paxton.yanamix.datasource.api.DatasourcePlaybackSource
import me.paxton.yanamix.datasource.api.PlaybackDelivery
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerMediaDelivery
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerTracks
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
import me.paxton.yanamix.datasource.api.PlaybackProgressReport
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
import me.paxton.yanamix.domain.media.TagId
import me.paxton.yanamix.domain.playback.PlaybackPosition
import me.paxton.yanamix.domain.playback.WatchStatus
import me.paxton.yanamix.domain.playback.WatchedState
import me.paxton.yanamix.domain.repository.CachedContentKind
import me.paxton.yanamix.domain.repository.DataChangeBus
import me.paxton.yanamix.domain.repository.DataChangeEvent
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.domain.repository.Resource
import me.paxton.yanamix.domain.repository.ServerRepository
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.domain.settings.LibraryCategoryPreference
import me.paxton.yanamix.domain.settings.LibraryCategoryVisibility
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogDomain
import me.paxton.yanamix.platform.api.logging.LogEntry
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.logging.currentPageScope
import me.paxton.yanamix.platform.api.logging.currentTraceId
import me.paxton.yanamix.platform.api.logging.withNewTrace
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore
import me.paxton.yanamix.platform.api.network.NetworkMonitor
import me.paxton.yanamix.platform.api.network.NetworkState
import me.paxton.yanamix.playback.testing.FakePlaybackReporter

@OptIn(ExperimentalCoroutinesApi::class)
class CachingMediaRepositoryTest {
    @Test
    fun countingDatasourceHonorsMediaTypeFilterWhenBrowseQueryHandlerIsAbsent() = runTest {
        val movie = mediaItem("fake-movie", "Fake movie").copy(type = MediaType.Movie)
        val episode = mediaItem("fake-episode", "Fake episode").copy(type = MediaType.Episode)
        val fixture = fixture(datasource = CountingMediaDatasource(browseItems = listOf(movie, episode)), withSession = true)

        val result = assertSuccess(fixture.repository.browseOnce(
            MediaQuery(serverId, mediaTypes = setOf(MediaType.Episode), cachePolicy = CachePolicy.ForceRefresh),
        ))

        assertEquals(listOf(episode.ref), result.map { it.ref })
    }

    @Test
    fun repositoryMapsDatasourceFailuresAndDoesNotRetryReadRequests() = runTest {
        suspend fun verify(error: DatasourceError, expected: KClass<out DomainError>) {
            val calls = AtomicInteger(0)
            val base = CountingMediaDatasource()
            val datasource = object : MediaDatasource by base {
                override suspend fun browse(
                    session: DatasourceAuthSession,
                    query: MediaQuery,
                ): DatasourceResult<PagedResult<MediaItem>> {
                    calls.incrementAndGet()
                    return DatasourceResult.Failure(error)
                }
            }
            val fixture = fixture(datasource = datasource, withSession = true)

            val mapped = assertFailure(fixture.repository.browseOnce(MediaQuery(serverId)))

            assertEquals(expected, mapped::class)
            assertEquals(1, calls.get(), "读路径不应因错误分类新增自动重试")
        }

        verify(DatasourceError.InvalidSession("expired"), DomainError.Unauthorized::class)
        verify(DatasourceError.NetworkFailure("offline"), DomainError.NetworkFailure::class)
        verify(DatasourceError.ResponseFailure("server", statusCode = 503), DomainError.ResponseFailure::class)
        // 远端 404 映射为 NotFound（分支 2 第 8 项，docs/adr/fda442c3-d651-4b68-ad56-19b9aa094fe0-queue-user-scope-blocking-and-permission-errors.md）；
        // 其它 4xx 仍是不可重试的 ResponseFailure。
        verify(DatasourceError.ResponseFailure("client", statusCode = 404), DomainError.NotFound::class)
        verify(DatasourceError.ResponseFailure("client", statusCode = 400), DomainError.ResponseFailure::class)
        verify(DatasourceError.PermissionDenied("forbidden"), DomainError.PermissionDenied::class)
    }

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

    /**
     * 取消时机 (c)：收藏入队已提交、还没返回给调用方时被取消。
     *
     * 取消点选在**入队留证日志**（存储块内提交之后的第一个同步动作），而不是数据变更总线：
     * `emit` 在正确实现里本就位于提交回调内，由它触发取消会让用例看不见「回调是否真的在块内」
     * ——那恰恰是本条要断言的事。断言 `FavoriteChanged` 恰好一次：`emit` 若被挪到 `enqueue`
     * 返回之后，调用方被取消时它根本走不到，事件就丢了。
     */
    @Test
    fun favoriteChangedEmittedOnceWhenCallerCancelledAfterCommit() = runTest {
        val executor = Executors.newSingleThreadExecutor { Thread(it, "yanamix-favorite-store") }
        try {
            val dispatcher = executor.asCoroutineDispatcher()
            var callerJob: Job? = null
            val logger = RecordingAppLogger { callerJob?.cancel() }
            val bus = RecordingDataChangeBus()
            val fixture = fixture(
                withSession = true,
                storageContext = dispatcher,
                pendingOperationStorageContext = dispatcher,
                dataChangeBus = bus,
                logger = logger,
            )
            val ref = MediaRef(serverId, MediaId("media-1"))

            var result: DomainResult<Unit>? = null
            val caller = async {
                callerJob = currentCoroutineContext()[Job]
                result = fixture.repository.setFavorite(ref, favorite = true)
            }

            assertFailsWith<CancellationException> { caller.await() }
            assertNull(result, "被取消的调用方不得拿到返回值")
            assertEquals(1, bus.recorded.size, "提交后发出的 FavoriteChanged 必须恰好一次")
            assertEquals(DataChangeEvent.FavoriteChanged(ref, true), bus.recorded.single())
            assertEquals(
                1,
                fixture.cache.pendingOperationQueries.selectPending().executeAsList().size,
                "行必须已经提交",
            )
        } finally {
            executor.shutdown()
        }
    }

    /**
     * 归属缓存写入（入口 8）此前是本仓储唯一一处没有 `withContext` 的对外方法：调用方是
     * `LibraryBrowserStateHolder` 在收集回调里发起的，即 Compose 主线程。这里断言语句实际执行
     * 的线程就是注入的存储上下文，而不是调用方线程。
     */
    @Test
    fun cacheItemLibraryAttributionWritesOnStorageContext() = runTest {
        val executor = Executors.newSingleThreadExecutor { Thread(it, "yanamix-attribution-store") }
        try {
            val statementThreads = java.util.concurrent.CopyOnWriteArrayList<String>()
            val recorder = SqlStatementRecorder(
                onExecute = { statementThreads += Thread.currentThread().name },
                onQuery = { statementThreads += Thread.currentThread().name },
            )
            val fixture = fixture(
                withSession = true,
                storageContext = executor.asCoroutineDispatcher(),
                statementRecorder = recorder,
            )
            val callerThread = Thread.currentThread().name
            statementThreads.clear()

            fixture.repository.cacheItemLibraryAttribution(
                serverId,
                mapOf(MediaId("media-1") to libraryId),
            )

            assertTrue(statementThreads.isNotEmpty(), "本用例必须真的产生语句，否则线程断言是空转")
            assertEquals(
                setOf("yanamix-attribution-store"),
                statementThreads.toSet(),
                "归属缓存写入必须整体跑在注入的存储上下文上",
            )
            assertNotEquals(callerThread, statementThreads.first())
            assertEquals(
                1,
                fixture.cache.itemLibraryAttributionQueries
                    .selectByServerAndItem(serverId.value, userId.value, "media-1")
                    .executeAsList()
                    .size,
                "归属行必须真的落库",
            )
        } finally {
            executor.shutdown()
        }
    }

    @Test
    fun repositoryConstructionDoesNotQueryMembershipState() = runTest {
        val recorder = SqlStatementRecorder()

        fixture(
            datasource = CountingMediaDatasource(),
            withSession = true,
            statementRecorder = recorder,
        )

        assertTrue(
            recorder.statements.none { it.isQuery },
            "Repository construction must not execute blocking membership SQL.",
        )
    }

    @Test
    fun membershipScopeInitializationIsLazyOffCallerThreadAndMemoized() = runTest {
        val storage = Executors.newSingleThreadExecutor { Thread(it, "membership-storage") }.asCoroutineDispatcher()
        try {
            val recorder = SqlStatementRecorder()
            val fixture = fixture(withSession = true, statementRecorder = recorder, storageContext = storage)
            assertEquals(0, recorder.statements.size)
            MediaMembershipStore(fixture.cache).replaceMembersAndWatermark(
                serverId,
                userId,
                emptyList(),
                MediaSyncWatermark(MembershipSyncWatermark(Instant.fromEpochMilliseconds(1L))),
                lastRefreshEpochMs = 1_000L,
            )
            recorder.reset()
            // P5o.2 换载具：browse 不再读就绪门，observeFavorites 才是 memo 生命周期的载具。
            val query = MediaQuery(serverId, mediaTypes = setOf(MediaType.Movie), cachePolicy = CachePolicy.CacheOnly)

            val first = fixture.repository.observeFavorites(query).first()

            assertEquals(emptyList(), first.value, "First demand must hydrate the persisted scope, not assume Miss.")
            val initializations = recorder.statements.filter { it.sql.contains("watermark_epoch_ms IS NOT NULL") }
            assertEquals(1, initializations.size)
            assertTrue(initializations.single().threadName.startsWith("membership-storage"))
            assertTrue(recorder.statements.filter { it.isQuery }.all { it.threadName.startsWith("membership-storage") })
            recorder.reset()

            assertEquals(first, fixture.repository.observeFavorites(query).first())
            assertEquals(emptyList(), assertSuccess(fixture.repository.favoritesOnce(query)))
            assertTrue(recorder.statements.none { it.sql.contains("watermark_epoch_ms IS NOT NULL") })
        } finally {
            storage.close()
        }
    }

    @Test
    fun membershipScopeReadFailureIsMappedForSuspendAndFlowReads() = runTest {
        val recorder = SqlStatementRecorder { sql ->
            if (sql.contains("watermark_epoch_ms IS NOT NULL")) error("membership scope read failed")
        }
        val fixture = fixture(withSession = true, statementRecorder = recorder)
        assertTrue(recorder.statements.isEmpty())
        // P5o.2 换载具：browse 不再读就绪门，就绪状态读失败的映射改由 favorites 验证。
        val query = MediaQuery(serverId, mediaTypes = setOf(MediaType.Movie), cachePolicy = CachePolicy.CacheOnly)

        val suspendFailure = assertIs<DomainError.StorageFailure>(assertFailure(fixture.repository.favoritesOnce(query)))
        val flowFailure = assertIs<DomainError.StorageFailure>(fixture.repository.observeFavorites(query).first().lastFailure)

        assertEquals("membership scope read failed", suspendFailure.cause)
        assertEquals(suspendFailure, flowFailure)
        assertEquals(2, recorder.statements.count { it.sql.contains("watermark_epoch_ms IS NOT NULL") })
    }

    /**
     * P5o.3 主判据（ADR-0069 §4.8.3 → P5p.2 §4.10 延续）：首次接触零库枚举；
     * P5p.2 后更无首次/增量分叉——所有 sync 都只拉两份清单。
     * P7.5：双轴水位已合并为单值（ADR-0069 §4.10 v1.37），断言单值与就绪集合。
     */
    @Test
    fun firstContactSyncNeverEnumeratesLibrariesAndWritesSyncWatermarkFromUserBootstrap() = runTest {
        val historyItem = mediaItem("contact-history", "Contact history")
        val favoriteItem = mediaItem("contact-favorite", "Contact favorite")
        val browseOnly = mediaItem("browse-only", "Browse only")
        val secondLibrary = LibraryId("library-2")
        val datasource = CountingMediaDatasource(
            libraryItems = listOf(library(libraryId.value, "One"), library(secondLibrary.value, "Two")),
            browseItems = listOf(browseOnly),
            watchHistoryItems = listOf(historyItem),
            favoriteResults = listOf(SearchResult.Media(favoriteItem)),
            // browseServerDate 必须给值：红态（旧代码首次接触先全量枚举）下枚举响应缺 Date 会
            // ResponseFailure 早退，红停在 assertSuccess 而非「libraries==0」被测断言（P5o.3-补）。
            browseServerDate = Instant.parse("2026-08-30T07:30:51Z"),
            activityServerDate = Instant.parse("2026-08-30T07:30:51Z"),
        )
        val fixture = fixture(datasource = datasource, withSession = true)
        // 前提：新 scope——无水位、无成员、无基线标记。
        assertEquals(MediaSyncWatermark(null), MediaMembershipStore(fixture.cache).watermark(serverId, userId))
        assertEquals(0L, fixture.driver.singleLong("SELECT COUNT(*) FROM CachedMediaLibraryMembership"))
        assertEquals(0L, fixture.driver.singleLong("SELECT COUNT(*) FROM CacheMetadata"))

        assertSuccess(fixture.repository.synchronizeLibraryMembership(serverId))

        // a) 零库枚举：libraries 与 browse 都不被调用（旧代码为 1 与 N=2）。
        assertEquals(0, datasource.libraryCalls, "首次接触不得取库清单")
        assertEquals(0, datasource.browseCalls, "首次接触不得逐库枚举")
        // b) 只有 user bootstrap 的两个请求。
        assertEquals(1, datasource.watchHistoryCalls)
        assertEquals(1, datasource.favoritesCalls)
        // c) 水位同源于清单的服务器 Date（已含 -1s 重叠边界；P7.5 起单值）。
        val watermark = MediaMembershipStore(fixture.cache).watermark(serverId, userId)
        val baseline = Instant.parse("2026-08-30T07:30:51Z") - 1.seconds
        assertEquals(baseline, watermark.watermark?.value, "水位 = 清单 serverDate - 1s")
        // d) P5p.2：基线标记已随增量轴删除（旧 CacheMetadata 行不清理，P7）。
        // e) 投影就绪：favorites(CacheOnly) 走派生 Hit。
        assertEquals(
            setOf("contact-history", "contact-favorite"),
            assertSuccess(fixture.repository.favoritesOnce(MediaQuery(serverId, cachePolicy = CachePolicy.CacheOnly)))
                .map { (it as SearchResult.Media).item.ref.mediaId.value }.toSet(),
        )
        // f) 成员表只含 user bootstrap 带回的条目，不含仅 browseItems 里的条目。
        assertEquals(
            setOf("contact-history", "contact-favorite"),
            MediaMembershipStore(fixture.cache).allMediaIds(serverId, userId).map { it.value }.toSet(),
        )
    }

    /** P5o.3 护栏 b：user bootstrap 失败 ⇒ 双轴水位都不写、无基线标记、投影未就绪。 */
    @Test
    fun firstContactWithFailingUserBootstrapWritesNoWatermarkAndStaysUninitialized() = runTest {
        // CountingMediaDatasource 的 favorites() 不读 favoriteFailure（那是 setFavorite 的失败位），
        // 用覆写 watchHistory 注入 user bootstrap 失败。
        val base = CountingMediaDatasource(
            browseItems = listOf(mediaItem("should-not-matter", "Should not matter")),
            // 红态同样需要 browseServerDate：旧代码 metadata 全量先成功提交（半初始化），
            // 红才落在「零水位」被测断言上，而不是停在错误类型断言（P5o.3-补）。
            browseServerDate = Instant.parse("2026-08-30T07:30:51Z"),
        )
        val datasource = object : MediaDatasource by base {
            override suspend fun watchHistory(
                session: DatasourceAuthSession,
                query: MediaQuery,
            ): DatasourceResult<PagedResult<MediaItem>> =
                DatasourceResult.Failure(DatasourceError.NetworkFailure("bootstrap failed"))
        }
        val fixture = fixture(datasource = datasource, withSession = true)

        val error = assertFailure(fixture.repository.synchronizeLibraryMembership(serverId))

        assertIs<DomainError.NetworkFailure>(error)
        assertEquals(MediaSyncWatermark(null), MediaMembershipStore(fixture.cache).watermark(serverId, userId),
            "user bootstrap 失败不得写任何水位")
        assertEquals(0L, fixture.driver.singleLong("SELECT COUNT(*) FROM CacheMetadata"),
            "user bootstrap 失败不得写基线标记")
        assertEquals(0L, fixture.driver.singleLong("SELECT COUNT(*) FROM CachedMediaLibraryMembership"))
        assertIs<DomainError.NotFound>(assertFailure(fixture.repository.favoritesOnce(
            MediaQuery(serverId, mediaTypes = setOf(MediaType.Movie), cachePolicy = CachePolicy.CacheOnly))))
    }

    /**
     * P5o.3 护栏 c → P5p.2 改写（ADR-0069 §4.10）：同步拉的是**完整清单**，替换是设计语义
     * （清单外远端成员退休）；护栏改为「成员表删除只允许 deleteRemoteByScope（local_intent = 0
     * 限定），本机声明行（intent=1）不得被 sync 删除」。
     */
    @Test
    fun syncDeletesOnlyRemoteMembersOutsideCurrentList() = runTest {
        val item = mediaItem("replace-only", "Replace only")
        val localClaim = mediaItem("replace-local-claim", "Replace local claim").copy(isFavorite = false)
        val recorder = SqlStatementRecorder()
        val datasource = CountingMediaDatasource(
            browseItems = listOf(item, localClaim),
            watchHistoryItems = listOf(item),
            favoriteResults = emptyList(),
        )
        val fixture = fixture(datasource = datasource, withSession = true, statementRecorder = recorder)
        assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId)))
        // 既有远端成员（清单外，应退休）+ 本机声明（清单外，应保留 intent=1）。
        fixture.cache.cachedMediaLibraryMembershipQueries.insertOrIgnore(
            serverId.value, userId.value, "replace-remote-absent")
        fixture.cache.cachedMediaLibraryMembershipQueries.insertOrReplaceLocal(
            serverId.value, userId.value, localClaim.ref.mediaId.value)
        recorder.reset()
        assertSuccess(fixture.repository.synchronizeLibraryMembership(serverId))

        // 成员表删除只允许 deleteRemoteByScope（local_intent = 0 限定）。
        assertTrue(
            recorder.statements.none {
                it.sql.contains("DELETE FROM CachedMediaLibraryMembership") && !it.sql.contains("local_intent = 0")
            },
            "sync 的成员删除必须限定 local_intent = 0，不得删除本机声明行",
        )
        assertTrue(
            recorder.statements.any { it.sql.contains("INSERT OR IGNORE INTO CachedMediaLibraryMembership") },
            "sync 必须经 insertOrIgnore 写入清单成员",
        )
        // 行级护栏：清单外远端成员退休；清单外本机声明保留 intent=1；清单内条目为远端成员。
        assertEquals(0L, fixture.driver.singleLong(
            "SELECT COUNT(*) FROM CachedMediaLibraryMembership WHERE media_id = 'replace-remote-absent'"),
            "清单外的远端成员必须退休")
        assertEquals(1L, fixture.driver.singleLong(
            "SELECT COUNT(*) FROM CachedMediaLibraryMembership WHERE media_id = 'replace-local-claim' AND local_intent = 1"),
            "清单外的本机声明行不得被 sync 删除")
        assertEquals(1L, fixture.driver.singleLong(
            "SELECT COUNT(*) FROM CachedMediaLibraryMembership WHERE media_id = 'replace-only' AND local_intent = 0"),
            "清单内条目以远端成员入表")
    }

    /** P5o.3 护栏 d → P5p.2 改写：第二次 sync 与第一次同形态——两份清单各拉一次、零 browse、零库枚举。 */
    @Test
    fun secondSyncTakesTheSameListShapeAsTheFirst() = runTest {
        val item = mediaItem("second-sync", "Second sync")
        val base = CountingMediaDatasource(
            watchHistoryItems = listOf(item),
            favoriteResults = listOf(SearchResult.Media(item)),
            activityServerDate = Instant.parse("2026-08-30T07:30:51Z"),
        )
        val fixture = fixture(datasource = base, withSession = true)
        assertSuccess(fixture.repository.synchronizeLibraryMembership(serverId))
        assertEquals(1, base.watchHistoryCalls)
        assertEquals(1, base.favoritesCalls)
        assertEquals(0, base.browseCalls, "第一次 sync 不得 browse（无枚举、无增量）")
        assertNotNull(MediaMembershipStore(fixture.cache).watermark(serverId, userId).watermark)

        assertSuccess(fixture.repository.synchronizeLibraryMembership(serverId))

        // P5p.2：无首次/增量分叉——第二次与第一次完全同形态。
        assertEquals(2, base.watchHistoryCalls, "每次 sync 各拉一次 Resume 清单")
        assertEquals(2, base.favoritesCalls, "每次 sync 各拉一次收藏清单")
        assertEquals(0, base.browseCalls, "任何 sync 都不得 browse（无枚举、无增量）")
        assertEquals(0, base.libraryCalls, "任何 sync 都不得取库清单")
    }
    @Test
    fun concurrentMembershipSyncsPublishBothScopesAfterOneLazyLoad() = runTest {
        val otherServer = ServerId("server-2")
        val servers = listOf(serverId, otherServer)
        val requestsEntered = AtomicInteger()
        val release = CompletableDeferred<Unit>()
        val datasource = object : MediaDatasource by CountingMediaDatasource() {
            // P5p.2：sync 只拉清单，并发交错点从 browse 改为 watchHistory（两台服务器的
            // 清单拉取在此真正交错，闩锁语义与原 browse 版一致）。
            override suspend fun watchHistory(
                session: DatasourceAuthSession,
                query: MediaQuery,
            ): DatasourceResult<PagedResult<MediaItem>> {
                if (requestsEntered.incrementAndGet() == servers.size) release.complete(Unit)
                release.await()
                return DatasourceResult.Success(
                    PagedResult(emptyList(), totalRecordCount = 0),
                    serverDate = Instant.parse("2026-08-30T07:30:51Z"),
                )
            }
        }
        val recorder = SqlStatementRecorder()
        val fixture = fixture(datasource = datasource, statementRecorder = recorder, storageContext = Dispatchers.IO)
        fixture.settingsStore.writeString(
            "emby.servers",
            """{"servers":[{"id":"server-1","name":"server-1","type":"Emby","baseUrl":"https://one.test","session":{"sessionId":"s1","userId":"user-1","userName":"One"}},{"id":"server-2","name":"server-2","type":"Emby","baseUrl":"https://two.test","session":{"sessionId":"s2","userId":"user-1","userName":"Two"}}]}""",
        )
        servers.forEach { fixture.tokenStore.write(RealServerRepository.tokenKey(it), "token") }
        // P5o.2 换载具：browse 不再读就绪门，「双 scope 一次惰性 memo 加载」改由 favorites 观察。
        servers.map { id ->
            async(Dispatchers.Default) {
                assertIs<DomainError.NotFound>(fixture.repository.observeFavorites(
                    MediaQuery(id, mediaTypes = setOf(MediaType.Movie), cachePolicy = CachePolicy.CacheOnly),
                ).first().lastFailure)
            }
        }.awaitAll()
        assertEquals(1, recorder.statements.count { it.sql.contains("watermark_epoch_ms IS NOT NULL") })

        servers.map { id ->
            async(Dispatchers.Default) { assertSuccess(fixture.repository.synchronizeLibraryMembership(id)) }
        }.awaitAll()

        servers.forEach { id ->
            assertEquals(emptyList(), fixture.repository.observeFavorites(
                MediaQuery(id, mediaTypes = setOf(MediaType.Movie), cachePolicy = CachePolicy.CacheOnly),
            ).first().value)
        }
        assertEquals(1, recorder.statements.count { it.sql.contains("watermark_epoch_ms IS NOT NULL") })
    }

    @Test
    fun clearAllInvalidatesMembershipProjectionAndBrowseRecovers() = runTest {
        assertMembershipRefreshRecovers(SqlCacheLifecycle::clearAll)
    }

    @Test
    fun activeBrowseSubscriptionRevalidatesAfterClearAllWithoutNotFound() = runTest {
        val before = mediaItem("live-before-clear", "Before clear")
        val after = mediaItem("live-after-clear", "After clear")
        val release = CompletableDeferred<Unit>()
        var recovering = false
        var recoveryCalls = 0
        val base = CountingMediaDatasource(
            secondaryBrowseItems = listOf(before),
            browseItems = listOf(before),
            browseServerDate = Instant.parse("2026-08-30T07:30:51Z"),
            browseTotalRecordCount = 1,
        )
        val datasource = object : MediaDatasource by base {
            override suspend fun browse(
                session: DatasourceAuthSession,
                query: MediaQuery,
            ): DatasourceResult<PagedResult<MediaItem>> {
                if (recovering) {
                    recoveryCalls += 1
                    release.await()
                }
                return base.browse(session, query)
            }
        }
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            refreshScope = backgroundScope,
            storageContext = StandardTestDispatcher(testScheduler),
        )
        // P7.1 换载具：latest 退役，种子改经 genreId 分裂维度写第二份 browse 快照（主查询的
        // browse 快照保持缺失，后续订阅的 DefaultMiss 恢复路径不变）。
        assertSuccess(
            fixture.repository.browseOnce(
                MediaQuery(serverId, genreId = secondarySnapshotGenreId, cachePolicy = CachePolicy.ForceRefresh),
            ),
        )
        fixture.repository.onSessionUpdated(serverId)
        testScheduler.runCurrent()
        val emissions = mutableListOf<Resource<List<MediaItem>>>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observeBrowse(MediaQuery(serverId)).collect { emissions += it }
        }
        testScheduler.runCurrent()
        assertEquals(listOf(before), emissions.last().value)
        assertTrue(job.isActive)
        val countBeforeClear = emissions.size
        recovering = true
        base.browseItems = listOf(after)

        // Keep the page subscription alive: clearing must reselect its SQL source and revalidate,
        // not just make a newly created subscription recover as covered by P5g.
        fixture.sqlCacheLifecycle.clearAll()
        testScheduler.runCurrent()
        assertTrue(job.isActive)
        assertTrue(emissions.size > countBeforeClear)
        assertTrue(emissions.last().isRevalidating, "The existing subscription must revalidate after its cache is cleared")
        assertEquals(1, recoveryCalls)
        release.complete(Unit)
        testScheduler.runCurrent()
        assertEquals(1L, fixture.driver.singleLong("SELECT COUNT(*) FROM CachedQueryResult WHERE media_id = 'live-after-clear'"))
        assertEquals(listOf(after), emissions.last().value)
        assertFalse(emissions.last().isRevalidating)
        assertNull(emissions.last().lastFailure)
        assertTrue(emissions.none { it.lastFailure is DomainError.NotFound })
        assertTrue(job.isActive)
        println("P5 gate 5: same subscription received committed live-after-clear without NotFound")
        job.cancel()
    }

    @Test
    fun activeCacheOnlyBrowseReportsClearAndRecoversWithoutAutomaticNetwork() = runTest {
        // P5o.2：browse 恒走快照。初始化阶段需补种 browse 快照（fixture 的 onSessionUpdated 只建
        // 投影，不写 browse 快照），否则首发射是 NotFound 而非内容——那是快照 Miss，不是本测试要的
        // 「清除后报真实缺失」。
        val before = mediaItem("cache-only-live-before", "Before")
        val after = mediaItem("cache-only-live-after", "After")
        val datasource = CountingMediaDatasource(
            secondaryBrowseItems = listOf(before), browseItems = listOf(before),
            browseServerDate = Instant.parse("2026-08-30T07:30:51Z"), browseTotalRecordCount = 1,
        )
        val fixture = initializedLiveMembershipFixture(datasource)
        assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId, cachePolicy = CachePolicy.ForceRefresh)))
        val emissions = mutableListOf<Resource<List<MediaItem>>>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observeBrowse(MediaQuery(serverId, cachePolicy = CachePolicy.CacheOnly))
                .collect { emissions += it }
        }
        testScheduler.runCurrent()
        assertEquals(listOf(before), emissions.last().value)
        val calls = datasource.totalCacheableCalls

        fixture.sqlCacheLifecycle.clearAll()
        testScheduler.runCurrent()
        assertTrue(job.isActive)
        assertNull(emissions.last().value)
        assertIs<DomainError.NotFound>(emissions.last().lastFailure)
        assertFalse(emissions.last().isRevalidating)
        assertEquals(calls, datasource.totalCacheableCalls)

        datasource.browseItems = listOf(after)
        assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId, cachePolicy = CachePolicy.ForceRefresh)))
        testScheduler.runCurrent()
        // P5o.2：browse 恒走快照，显式 ForceRefresh 重建快照后同一订阅从 SQL 订阅自动恢复。
        assertEquals(listOf(after), emissions.last().value)
        assertNull(emissions.last().lastFailure)
        assertEquals(calls + 1, datasource.totalCacheableCalls, "Only the explicit refresh may access the network")
        assertTrue(job.isActive)
        job.cancel()
    }

    @Test
    fun activeBrowseIgnoresClearsOfOtherServersAndUsers() = runTest {
        val item = mediaItem("live-scope", "Scope")
        val datasource = CountingMediaDatasource(
            secondaryBrowseItems = listOf(item), browseItems = listOf(item),
            browseServerDate = Instant.parse("2026-08-30T07:30:51Z"), browseTotalRecordCount = 1,
        )
        val fixture = initializedLiveMembershipFixture(datasource)
        val emissions = mutableListOf<Resource<List<MediaItem>>>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observeBrowse(MediaQuery(serverId)).collect { emissions += it }
        }
        testScheduler.runCurrent()
        val initial = emissions.toList()
        val calls = datasource.totalCacheableCalls

        fixture.sqlCacheLifecycle.invalidateServer(ServerId("other-server"))
        fixture.sqlCacheLifecycle.invalidateUser(serverId, UserId("other-user"))
        testScheduler.runCurrent()

        assertEquals(initial, emissions, "Unrelated table invalidation must not recreate this scope's subscription")
        assertEquals(listOf(item), emissions.last().value)
        assertEquals(calls, datasource.totalCacheableCalls)
        assertTrue(job.isActive)
        job.cancel()
    }

    @Test
    fun activeBrowseRetainsItsClearWhenAnotherScopeIsClearedBeforeCollection() = runTest {
        val before = mediaItem("conflated-before", "Before")
        val after = mediaItem("conflated-after", "After")
        val datasource = CountingMediaDatasource(
            secondaryBrowseItems = listOf(before), browseItems = listOf(before),
            browseServerDate = Instant.parse("2026-08-30T07:30:51Z"), browseTotalRecordCount = 1,
        )
        val fixture = initializedLiveMembershipFixture(datasource)
        val emissions = mutableListOf<Resource<List<MediaItem>>>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observeBrowse(MediaQuery(serverId)).collect { emissions += it }
        }
        testScheduler.runCurrent()
        assertEquals(listOf(before), emissions.last().value)
        val calls = datasource.totalCacheableCalls
        datasource.browseItems = listOf(after)

        // Neither notification is consumed until both clears complete. A last-event-only flow
        // would lose our user clear when the other server becomes the most recent event.
        fixture.sqlCacheLifecycle.invalidateUser(serverId, userId)
        fixture.sqlCacheLifecycle.invalidateServer(ServerId("other-server"))
        testScheduler.runCurrent()

        assertEquals(listOf(after), emissions.last().value)
        assertEquals(calls + 1, datasource.totalCacheableCalls)
        assertTrue(emissions.all { it.lastFailure == null })
        assertTrue(job.isActive)
        job.cancel()
    }

    @Test
    fun activeBrowsePreservesNetworkFailureAfterClear() = runTest {
        val item = mediaItem("network-before-clear", "Before")
        val datasource = CountingMediaDatasource(
            secondaryBrowseItems = listOf(item), browseItems = listOf(item),
            browseServerDate = Instant.parse("2026-08-30T07:30:51Z"), browseTotalRecordCount = 1,
        )
        val fixture = initializedLiveMembershipFixture(datasource)
        val emissions = mutableListOf<Resource<List<MediaItem>>>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observeBrowse(MediaQuery(serverId)).collect { emissions += it }
        }
        testScheduler.runCurrent()
        assertEquals(listOf(item), emissions.last().value)
        val calls = datasource.browseCalls
        datasource.browseFailure = DatasourceError.NetworkFailure("clear recovery offline")

        fixture.sqlCacheLifecycle.clearAll()
        testScheduler.runCurrent()

        assertEquals("clear recovery offline", assertIs<DomainError.NetworkFailure>(emissions.last().lastFailure).message)
        assertFalse(emissions.last().isRevalidating)
        assertTrue(emissions.none { it.lastFailure is DomainError.NotFound })
        assertEquals(calls + 1, datasource.browseCalls)
        assertTrue(job.isActive)
        job.cancel()
    }

    @Test
    fun activeBrowseRetainsRolledBackContentWhenClearThrows() = runTest {
        val item = mediaItem("rollback-live", "Rollback")
        val datasource = CountingMediaDatasource(
            secondaryBrowseItems = listOf(item), browseItems = listOf(item),
            browseServerDate = Instant.parse("2026-08-30T07:30:51Z"), browseTotalRecordCount = 1,
        )
        val fixture = initializedLiveMembershipFixture(datasource)
        val emissions = mutableListOf<Resource<List<MediaItem>>>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observeBrowse(MediaQuery(serverId)).collect { emissions += it }
        }
        testScheduler.runCurrent()
        assertEquals(listOf(item), emissions.last().value)
        val calls = datasource.totalCacheableCalls
        fixture.driver.execute(
            null,
            "CREATE TRIGGER reject_gate5_clear BEFORE DELETE ON CachedMediaSyncWatermark BEGIN SELECT RAISE(ABORT, 'gate5-clear-rejected'); END",
            0,
        )

        val failure = assertFailsWith<java.sql.SQLException> { fixture.sqlCacheLifecycle.clearAll() }
        assertTrue(failure.message.orEmpty().contains("gate5-clear-rejected"))
        testScheduler.runCurrent()

        assertEquals(listOf(item), emissions.last().value)
        assertNull(emissions.last().lastFailure)
        assertEquals(listOf(item), assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId, cachePolicy = CachePolicy.CacheOnly))))
        assertEquals(calls, datasource.totalCacheableCalls, "A rolled back clear must not invent a cache miss")
        assertTrue(job.isActive)
        job.cancel()
    }

    @Test
    fun cancellingActiveBrowseCancelsItsClearRecoveryWithoutCommitting() = runTest {
        val before = mediaItem("cancel-live-before", "Before")
        val after = mediaItem("cancel-live-after", "After")
        val release = CompletableDeferred<Unit>()
        var recovering = false
        var recoveryCancelled = false
        var recoveryCalls = 0
        val base = CountingMediaDatasource(
            secondaryBrowseItems = listOf(before), browseItems = listOf(before),
            browseServerDate = Instant.parse("2026-08-30T07:30:51Z"), browseTotalRecordCount = 1,
        )
        val datasource = object : MediaDatasource by base {
            override suspend fun browse(session: DatasourceAuthSession, query: MediaQuery): DatasourceResult<PagedResult<MediaItem>> {
                if (recovering) {
                    recoveryCalls += 1
                    try {
                        release.await()
                    } catch (error: CancellationException) {
                        recoveryCancelled = true
                        throw error
                    }
                }
                return base.browse(session, query)
            }
        }
        val fixture = initializedLiveMembershipFixture(datasource)
        val emissions = mutableListOf<Resource<List<MediaItem>>>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observeBrowse(MediaQuery(serverId)).collect { emissions += it }
        }
        testScheduler.runCurrent()
        assertEquals(listOf(before), emissions.last().value)
        recovering = true
        base.browseItems = listOf(after)
        fixture.sqlCacheLifecycle.clearAll()
        testScheduler.runCurrent()
        assertTrue(emissions.last().isRevalidating)
        assertEquals(1, recoveryCalls)

        job.cancel()
        job.join()
        testScheduler.runCurrent()
        release.complete(Unit)
        testScheduler.runCurrent()

        assertTrue(recoveryCancelled)
        assertEquals(1, recoveryCalls, "No active waiter remains to restart production")
        assertEquals(0L, fixture.driver.singleLong("SELECT COUNT(*) FROM CachedQueryResult"))
        assertTrue(emissions.all { it.lastFailure == null })
    }

    private suspend fun TestScope.initializedLiveMembershipFixture(datasource: MediaDatasource): Fixture {
        val fixture = fixture(datasource = datasource, withSession = true, storageContext = StandardTestDispatcher(testScheduler))
        // P7.1 换载具：latest 退役，种子改经 genreId 分裂维度写第二份 browse 快照（调用方把原
        // latestItems 换成了 secondaryBrowseItems，主 browse 快照保持缺失、订阅仍走 DefaultMiss）。
        assertSuccess(
            fixture.repository.browseOnce(
                MediaQuery(serverId, genreId = secondarySnapshotGenreId, cachePolicy = CachePolicy.ForceRefresh),
            ),
        )
        fixture.repository.onSessionUpdated(serverId)
        testScheduler.runCurrent()
        return fixture
    }

    @Test
    fun invalidateServerInvalidatesMembershipProjectionAndBrowseRecovers() = runTest {
        assertMembershipRefreshRecovers({ it.invalidateServer(serverId) })
    }

    @Test
    fun invalidateUserInvalidatesMembershipProjectionAndBrowseRecovers() = runTest {
        assertMembershipRefreshRecovers({ it.invalidateUser(serverId, userId) })
    }

    @Test
    fun successfulRefreshAfterMembershipClearNeverReportsRevalidationFailure() = runTest {
        assertMembershipRefreshRecovers(SqlCacheLifecycle::clearAll) { terminal, _ ->
            assertNull(
                terminal.lastFailure,
                "A committed successful refresh must not become CacheRevalidation.Failed on reread",
            )
        }
    }

    private suspend fun TestScope.assertMembershipRefreshRecovers(
        // 清理入口改为 suspend（ADR-0051 v1.2）：它们要把整段删除事务搬到 storageContext 上。
        invalidate: suspend (SqlCacheLifecycle) -> Unit,
        verifyTerminal: (Resource<List<MediaItem>>, MediaItem) -> Unit = { terminal, refreshed ->
            assertEquals(listOf(refreshed), terminal.value, "A successful refresh after invalidation must return its content, not NotFound")
        },
    ) {
        val original = mediaItem("before-clear", "Before clear")
        val refreshed = mediaItem("after-clear", "After clear")
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var cleared = false
        // P5o.3 换种数方式：成员经 user bootstrap（watchHistory）种入；observeBrowse 的
        // DefaultMiss 恢复走 browse。P7.1 换载具：原 latest 种子改经 genreId 分裂维度的第二份
        // browse 快照。保留 browseItems 供 browse DefaultMiss 恢复；watchHistory 提供成员种子。
        val base = CountingMediaDatasource(
            secondaryBrowseItems = listOf(original),
            browseItems = listOf(original),
            watchHistoryItems = listOf(original),
            browseServerDate = Instant.parse("2026-08-30T07:30:51Z"),
            activityServerDate = Instant.parse("2026-08-30T07:30:51Z"),
            browseTotalRecordCount = 1,
        )
        val datasource = object : MediaDatasource by base {
            override suspend fun browse(
                session: DatasourceAuthSession,
                query: MediaQuery,
            ): DatasourceResult<PagedResult<MediaItem>> {
                if (cleared) {
                    entered.complete(Unit)
                    release.await()
                }
                return base.browse(session, query)
            }
        }
        val fixture = fixture(datasource = datasource, withSession = true)
        val query = MediaQuery(serverId)
        // P7.1 换载具：原 latest 种子改经 genreId 分裂维度写第二份 browse 快照（主键保持缺失）。
        assertSuccess(
            fixture.repository.browseOnce(
                query.copy(genreId = secondarySnapshotGenreId, cachePolicy = CachePolicy.ForceRefresh),
            ),
        )
        assertSuccess(fixture.repository.synchronizeLibraryMembership(serverId))
        // P5o.2 换载具：browse 恒走快照，此处改经 favorites 派生读验证已同步投影可读
        // （mediaItem 默认 isFavorite=true，favorites 返回该成员）。
        assertEquals(
            listOf(original.ref),
            assertSuccess(fixture.repository.favoritesOnce(query.copy(cachePolicy = CachePolicy.CacheOnly)))
                .map { (it as SearchResult.Media).item.ref },
        )
        println("P5g: synchronized projection returned before-clear")

        invalidate(fixture.sqlCacheLifecycle)
        cleared = true
        base.browseItems = listOf(refreshed)
        base.watchHistoryItems = listOf(refreshed)
        val callsBeforeRefresh = base.browseCalls
        val emissions = mutableListOf<Resource<List<MediaItem>>>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observeBrowse(query).collect { emissions += it }
        }
        testScheduler.runCurrent()
        assertTrue(entered.isCompleted, "DefaultMiss must start a datasource refresh after invalidation")
        assertEquals(null, emissions.last().value)
        assertTrue(emissions.last().isRevalidating)
        println("P5g: production clear -> DefaultMiss -> datasource refresh running")

        release.complete(Unit)
        testScheduler.advanceUntilIdle()
        assertEquals(callsBeforeRefresh + 1, base.browseCalls)
        assertEquals(1L, fixture.driver.singleLong("SELECT COUNT(*) FROM CachedQueryResult WHERE media_id = 'after-clear'"))
        println("P5g: datasource succeeded and after-clear snapshot was committed")
        val terminal = emissions.last()
        println("P5g: reread value=${terminal.value?.map { it.ref.mediaId.value }} lastFailure=${terminal.lastFailure}")
        verifyTerminal(terminal, refreshed)
        assertEquals(null, terminal.lastFailure)
        assertTrue(emissions.all { it.lastFailure == null }, "Successful DefaultMiss refresh must never emit CacheRevalidation.Failed")
        assertFalse(terminal.isRevalidating)
        // P5o.2 换载具：browse 恒走快照，终态「成功刷新内容可读回」改经 favorites 验证。
        // 清除把成员/水位一并删掉，observeBrowse 的 DefaultMiss 刷新只重建 browse 快照；
        // 派生 favorites 可读的前提是投影重建，故此处先重跑同步，再断言派生收藏含 refreshed
        // （其 isFavorite 继承 mediaItem 默认 true，在派生收藏候选中）。
        // P5o.3：重建投影的 sync 是首次接触形态（零 browse），终态 browse 计数只 +1。
        assertSuccess(fixture.repository.synchronizeLibraryMembership(serverId))
        assertEquals(
            listOf(refreshed.ref),
            assertSuccess(fixture.repository.favoritesOnce(query)).map { (it as SearchResult.Media).item.ref },
        )
        assertEquals(callsBeforeRefresh + 1, base.browseCalls)
    }

    @Test
    fun cacheOnlyAfterMembershipClearIsMissWithoutNetwork() = runTest {
        val invalidations = listOf<suspend (SqlCacheLifecycle) -> Unit>(
            SqlCacheLifecycle::clearAll,
            { it.invalidateServer(serverId) },
            { it.invalidateUser(serverId, userId) },
        )
        for (invalidate in invalidations) {
            val item = mediaItem("cache-only-clear", "CacheOnly clear")
            val datasource = CountingMediaDatasource(
                secondaryBrowseItems = listOf(item),
                watchHistoryItems = listOf(item),
                activityServerDate = Instant.parse("2026-08-30T07:30:51Z"),
            )
            val fixture = fixture(datasource = datasource, withSession = true)
            // P5o.2 换载具：browse 恒走快照，「清除后派生投影 Miss 且零网络」改由 favorites 验证。
            // P7.1 换载具：原 latest 种子改经 genreId 分裂维度（不落主 browse 快照，零干扰）。
            val query = MediaQuery(serverId, mediaTypes = setOf(MediaType.Movie), cachePolicy = CachePolicy.CacheOnly)
            assertSuccess(
                fixture.repository.browseOnce(
                    query.copy(genreId = secondarySnapshotGenreId, cachePolicy = CachePolicy.ForceRefresh),
                ),
            )
            assertSuccess(fixture.repository.synchronizeLibraryMembership(serverId))
            assertEquals(listOf(item.ref), assertSuccess(fixture.repository.favoritesOnce(query)).map { (it as SearchResult.Media).item.ref })
            val callsBeforeClear = datasource.totalCacheableCalls

            invalidate(fixture.sqlCacheLifecycle)

            assertIs<DomainError.NotFound>(assertFailure(fixture.repository.favoritesOnce(query)))
            val resource = fixture.repository.observeFavorites(query).first()
            assertNull(resource.value)
            assertIs<DomainError.NotFound>(resource.lastFailure)
            assertFalse(resource.isRevalidating)
            assertEquals(callsBeforeClear, datasource.totalCacheableCalls, "CacheOnly must not turn a cleared projection into network access")
        }
    }

    @Test
    fun membershipClearReloadsMemoOnceAndKeepsReadQueryCosts() = runTest {
        // P5o.3 换种数方式：item 经 user bootstrap（watchHistory）种入成员表（原经全量枚举）。
        val item = mediaItem("read-cost", "Read cost")
        val datasource = CountingMediaDatasource(
            secondaryBrowseItems = listOf(item),
            watchHistoryItems = listOf(item),
            activityServerDate = Instant.parse("2026-08-30T07:30:51Z"),
        )
        val recorder = SqlStatementRecorder()
        val fixture = fixture(datasource = datasource, withSession = true, statementRecorder = recorder)
        // P5o.2 换载具：browse 恒走快照，memo 与派生读成本断言改由 favorites 观察。
        // 原断言（browse 载具）→ 新断言（favorites 载具）等价性：两者都经 observeCachedResource →
        // observeCached lambda → isMembershipProjectionInitialized / readDerivedItems 同一条链，
        // 换的只是外层端点，被测的 memo/派生语句形态不变。
        val query = MediaQuery(serverId, mediaTypes = setOf(MediaType.Movie), cachePolicy = CachePolicy.CacheOnly)
        // P7.1 换载具：原 latest 种子改经 genreId 分裂维度写第二份 browse 快照（mediaTypes 亦与
        // 主查询分裂，不落主键；其贡献行/摘要行与 latest 写入同构）。
        assertSuccess(
            fixture.repository.browseOnce(
                query.copy(mediaTypes = emptySet(), genreId = secondarySnapshotGenreId, cachePolicy = CachePolicy.ForceRefresh),
            ),
        )
        assertSuccess(fixture.repository.synchronizeLibraryMembership(serverId))
        assertEquals(listOf(item.ref), assertSuccess(fixture.repository.favoritesOnce(query)).map { (it as SearchResult.Media).item.ref })
        assertEquals(1, recorder.statements.count { "watermark_epoch_ms IS NOT NULL" in it.sql })
        recorder.reset()
        assertEquals(listOf(item.ref), fixture.repository.observeFavorites(query).first().value?.map { (it as SearchResult.Media).item.ref })
        // Favorites 派生读语句构成（批量读后实测重定，5 条）：
        //   1 CachedMediaSyncWatermark 水位（derivedLastLoadedAt）+ 1 selectAllMediaIds +
        //   批量摘要 3 条（selectByIds + selectByOwnerIds + selectEffectiveUserStates）。
        //   就绪门查询不出现：observeCachedResource 在此之前已有一次 suspend favorites 读把 memo 灌好。
        assertEquals(5, recorder.statements.count { it.isQuery }, "Derived favorites read: watermark + member IDs + 3 batched summary queries")
        assertEquals(1, recorder.statements.count { it.isQuery && "CachedMediaSyncWatermark" in it.sql })

        fixture.sqlCacheLifecycle.clearAll()
        recorder.reset()
        assertIs<DomainError.NotFound>(fixture.repository.observeFavorites(query).first().lastFailure)
        assertEquals(2, recorder.statements.count { it.isQuery }, "One lazy memo reload plus the missing snapshot")
        assertEquals(1, recorder.statements.count { "watermark_epoch_ms IS NOT NULL" in it.sql })

        recorder.reset()
        assertIs<DomainError.NotFound>(assertFailure(fixture.repository.favoritesOnce(query)))
        assertEquals(1, recorder.statements.count { it.isQuery }, "Subsequent misses must not query membership readiness again")

        // 清除后的恢复：原测试经 browse(Default) 重建 legacy 快照。favorites 派生读没有「回源重建」
        // 概念——它的材料就是成员表/摘要行，清除把它们全删了。等价的恢复路径是重新执行成员同步：
        // 同一订阅读回派生结果，语句形态回到上面的派生读构成（5 条）。latest 的 Default 刷新
        // 只重建 legacy 快照、对派生 favorites 无贡献，不再作为恢复手段。
        assertSuccess(fixture.repository.synchronizeLibraryMembership(serverId))
        recorder.reset()
        assertEquals(listOf(item.ref), fixture.repository.observeFavorites(query).first().value?.map { (it as SearchResult.Media).item.ref })
        assertEquals(5, recorder.statements.count { it.isQuery }, "The restored projection keeps the derived favorites read contract")
        println("P5o.2 SQL: derived favorites N=1: 5; first cleared Miss: 2; repeated Miss: 1; restored projection: 5")
    }

    @Test
    fun membershipSyncCrossingClearReloadsCommittedProjection() = runTest {
        val item = mediaItem("sync-across-clear", "Sync across clear")
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var blockSync = false
        val base = CountingMediaDatasource(
            secondaryBrowseItems = listOf(item),
            watchHistoryItems = listOf(item),
            activityServerDate = Instant.parse("2026-08-30T07:30:51Z"),
        )
        val datasource = object : MediaDatasource by base {
            // P5p.2：sync 只拉清单，跨清除的挂起点从 metadata 增量 browse 改为 Resume 清单请求。
            override suspend fun watchHistory(session: DatasourceAuthSession, query: MediaQuery): DatasourceResult<PagedResult<MediaItem>> {
                if (blockSync) {
                    entered.complete(Unit)
                    release.await()
                }
                return base.watchHistory(session, query)
            }
        }
        val fixture = fixture(datasource = datasource, withSession = true)
        val query = MediaQuery(serverId, cachePolicy = CachePolicy.CacheOnly)
        // P7.1 换载具：原 latest 种子改经 genreId 分裂维度（只写第二份 browse 快照，不落主键）。
        assertSuccess(
            fixture.repository.browseOnce(
                query.copy(genreId = secondarySnapshotGenreId, cachePolicy = CachePolicy.ForceRefresh),
            ),
        )
        assertSuccess(fixture.repository.synchronizeLibraryMembership(serverId))
        // P5o.2 换载具：browse 恒走快照（种子只写了第二份快照），投影可读改经 favorites 验证。
        assertEquals(
            listOf(item.ref),
            assertSuccess(fixture.repository.favoritesOnce(query)).map { (it as SearchResult.Media).item.ref },
        )
        blockSync = true
        val syncing = async { fixture.repository.synchronizeLibraryMembership(serverId) }
        entered.await()

        fixture.sqlCacheLifecycle.clearAll()
        assertIs<DomainError.NotFound>(assertFailure(fixture.repository.browseOnce(query)))
        // Restore only the entity through another endpoint while the pre-clear sync is suspended.
        // P7.1 换载具：原 latest 恢复改经 genreId 分裂维度的 browse。
        assertSuccess(
            fixture.repository.browseOnce(
                query.copy(genreId = secondarySnapshotGenreId, cachePolicy = CachePolicy.ForceRefresh),
            ),
        )
        release.complete(Unit)
        // Write-epoch fencing rejects any in-flight sync started before clearAll so pre-clear rows cannot resurrect.
        assertIs<DomainError.ExternalFailure>(assertFailure(syncing.await()))
        assertEquals(0L, fixture.driver.singleLong("SELECT COUNT(*) FROM CachedMediaSyncWatermark"))
        assertEquals(0L, fixture.driver.singleLong("SELECT COUNT(*) FROM CachedMediaLibraryMembership"))
        assertIs<DomainError.NotFound>(assertFailure(fixture.repository.favoritesOnce(query)))

        // A fresh post-clear sync commits cleanly and re-enables derived projection reads.
        blockSync = false
        assertSuccess(fixture.repository.synchronizeLibraryMembership(serverId))
        val callsAfterSync = base.totalCacheableCalls
        // P5o.2 换载具：browse 恒走快照，「同步提交的投影仍可读」改经 favorites 派生读验证。
        assertEquals(
            listOf(item.ref),
            assertSuccess(fixture.repository.favoritesOnce(query)).map { (it as SearchResult.Media).item.ref },
        )
        assertEquals(
            listOf(item.ref),
            fixture.repository.observeFavorites(query).first().value?.map { (it as SearchResult.Media).item.ref },
        )
        assertEquals(callsAfterSync, base.totalCacheableCalls)
    }

    @Test
    fun inFlightWritesStartedBeforeClearAllOrInvalidateServerAreRejectedAndWriteZeroRows() = runTest {
        suspend fun verifyFencedBy(invalidate: suspend (SqlCacheLifecycle) -> Unit) {
            val mediaRef = MediaRef(serverId, MediaId("fenced-movie"))
            val personRef = PersonRef(serverId, PersonId("fenced-person"), name = "Fenced Person")
            val librariesEntered = CompletableDeferred<Unit>()
            val detailsEntered = CompletableDeferred<Unit>()
            val personEntered = CompletableDeferred<Unit>()
            val attributionEntered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()

            val base = CountingMediaDatasource(
                detailResult = fullDetail().copy(ref = mediaRef),
                personDetailResult = fullPersonDetail().copy(ref = personRef),
            )
            val datasource = object : MediaDatasource by base {
                override suspend fun libraries(session: DatasourceAuthSession, query: LibraryQuery): DatasourceResult<List<LibrarySummary>> {
                    librariesEntered.complete(Unit)
                    release.await()
                    return base.libraries(session, query)
                }

                override suspend fun details(session: DatasourceAuthSession, ref: MediaRef): DatasourceResult<MediaDetail> {
                    detailsEntered.complete(Unit)
                    release.await()
                    return base.details(session, ref)
                }

                override suspend fun personDetails(session: DatasourceAuthSession, ref: PersonRef): DatasourceResult<PersonDetail> {
                    personEntered.complete(Unit)
                    release.await()
                    return base.personDetails(session, ref)
                }

                override suspend fun resolveLibraryId(session: DatasourceAuthSession, ref: MediaRef): DatasourceResult<LibraryId?> {
                    attributionEntered.complete(Unit)
                    release.await()
                    return DatasourceResult.Success(libraryId)
                }
            }
            val fixture = fixture(datasource = datasource, withSession = true)

            val librariesCall = async { fixture.repository.libraries(LibraryQuery(serverId, cachePolicy = CachePolicy.ForceRefresh)) }
            val detailsCall = async { fixture.repository.details(mediaRef) }
            val personCall = async { fixture.repository.personDetails(personRef) }
            val attributionCall = async { fixture.repository.resolveItemLibraryId(mediaRef) }

            librariesEntered.await()
            detailsEntered.await()
            personEntered.await()
            attributionEntered.await()

            invalidate(fixture.sqlCacheLifecycle)
            release.complete(Unit)

            assertIs<DomainError.ExternalFailure>(assertFailure(librariesCall.await()))
            assertIs<DomainError.ExternalFailure>(assertFailure(detailsCall.await()))
            assertIs<DomainError.ExternalFailure>(assertFailure(personCall.await()))
            assertEquals(libraryId, assertSuccess(attributionCall.await()))

            assertIs<DomainError.NotFound>(
                assertFailure(fixture.repository.libraries(LibraryQuery(serverId, cachePolicy = CachePolicy.CacheOnly))),
            )
            assertIs<DomainError.NotFound>(assertFailure(fixture.repository.cachedDetail(mediaRef)))
            assertIs<DomainError.NotFound>(assertFailure(fixture.repository.cachedPersonDetail(personRef)))
            assertNull(
                fixture.cache.itemLibraryAttributionQueries
                    .selectByServerAndItem(serverId.value, "user-1", mediaRef.mediaId.value)
                    .executeAsOneOrNull(),
            )
            fixture.driver.close()
        }

        verifyFencedBy { it.clearAll() }
        verifyFencedBy { it.invalidateServer(serverId) }
    }

    @Test
    fun observeGenresPausesDuringClearAllAndAutomaticallyRefreshesAfterward() = runTest {
        val v1 = listOf(genre("g-1", "Action"))
        val v2 = listOf(genre("g-2", "Sci-Fi"))
        val datasource = CountingMediaDatasource(genreItems = v1)
        val fixture = fixture(datasource = datasource, withSession = true)
        val query = GenreQuery(serverId, libraryId)

        assertEquals(v1, assertSuccess(fixture.repository.genres(query)))

        val observed = MutableStateFlow<Resource<List<Genre>>?>(null)
        val emitted = mutableListOf<Resource<List<Genre>>>()
        val collector = backgroundScope.launch {
            fixture.repository.observeGenres(query).collect { resource ->
                emitted += resource
                observed.value = resource
            }
        }
        testScheduler.runCurrent()
        assertEquals(v1, observed.value?.value)

        datasource.genreItems = v2
        fixture.sqlCacheLifecycle.clearAll()
        testScheduler.runCurrent()

        val latest = assertNotNull(observed.value)
        assertEquals(v2, latest.value)
        assertNull(latest.lastFailure)
        assertFalse(latest.isRevalidating)
        assertTrue(
            emitted.none { it.lastFailure is DomainError.NotFound },
            "observeGenres must pause during clearAll instead of emitting DomainError.NotFound: $emitted",
        )
        collector.cancel()
        fixture.driver.close()
    }

    @Test
    fun concurrentDeleteServerWithInFlightMediaAndPlaybackWritesLeavesZeroRows() = runTest {
        val mediaRef = MediaRef(serverId, MediaId("delete-movie"))
        val personRef = PersonRef(serverId, PersonId("delete-person"), name = "Delete Person")
        val librariesEntered = CompletableDeferred<Unit>()
        val detailsEntered = CompletableDeferred<Unit>()
        val personEntered = CompletableDeferred<Unit>()
        val attributionEntered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()

        val base = CountingMediaDatasource(
            detailResult = fullDetail().copy(ref = mediaRef),
            personDetailResult = fullPersonDetail().copy(ref = personRef),
        )
        val datasource = object : MediaDatasource by base {
            override suspend fun libraries(session: DatasourceAuthSession, query: LibraryQuery): DatasourceResult<List<LibrarySummary>> {
                librariesEntered.complete(Unit)
                release.await()
                return base.libraries(session, query)
            }

            override suspend fun details(session: DatasourceAuthSession, ref: MediaRef): DatasourceResult<MediaDetail> {
                detailsEntered.complete(Unit)
                release.await()
                return base.details(session, ref)
            }

            override suspend fun personDetails(session: DatasourceAuthSession, ref: PersonRef): DatasourceResult<PersonDetail> {
                personEntered.complete(Unit)
                release.await()
                return base.personDetails(session, ref)
            }

            override suspend fun resolveLibraryId(session: DatasourceAuthSession, ref: MediaRef): DatasourceResult<LibraryId?> {
                attributionEntered.complete(Unit)
                release.await()
                return DatasourceResult.Success(libraryId)
            }
        }
        val settingsStore = MemorySettingsStore()
        val tokenStore = MemoryTokenStore()
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            settingsStore = settingsStore,
            tokenStore = tokenStore,
        )
        val playbackTracksCache = PlaybackTracksCacheStore(
            cache = fixture.cache,
            sqlCacheLifecycle = fixture.sqlCacheLifecycle,
            storageContext = EmptyCoroutineContext,
        )
        val serverRepository = RealServerRepository(
            datasource = datasource,
            settingsStore = settingsStore,
            tokenStore = tokenStore,
            invalidateServerCache = { fixture.sqlCacheLifecycle.invalidateServer(it) },
            invalidateInFlightCache = { fixture.inFlightCoordinator.invalidateServer(it.value) },
        )

        val scope = CacheScope(serverId, UserId("user-1"))
        val playbackSessionBefore = assertNotNull(readStoredSession(serverId, settingsStore, tokenStore))
        val playbackEpochBefore = fixture.sqlCacheLifecycle.currentWriteEpoch(scope)

        val librariesCall = async { fixture.repository.libraries(LibraryQuery(serverId, cachePolicy = CachePolicy.ForceRefresh)) }
        val detailsCall = async { fixture.repository.details(mediaRef) }
        val personCall = async { fixture.repository.personDetails(personRef) }
        val attributionCall = async { fixture.repository.resolveItemLibraryId(mediaRef) }

        librariesEntered.await()
        detailsEntered.await()
        personEntered.await()
        attributionEntered.await()

        assertSuccess(serverRepository.deleteServer(serverId))
        release.complete(Unit)

        librariesCall.await()
        detailsCall.await()
        personCall.await()
        attributionCall.await()

        val playbackWritten = playbackTracksCache.writeFenced(
            ref = mediaRef,
            userId = scope.userId,
            playback = DatasourcePlayback(
                serverId = serverId,
                mediaId = mediaRef.mediaId,
                playSessionId = "ps-1",
                sources = listOf(
                    DatasourcePlaybackSource(
                        id = "file-1:direct",
                        mediaSourceId = "file-1",
                        uri = "https://stream.example.test/video.mkv",
                        delivery = PlaybackDelivery.Direct,
                        container = "mkv",
                    ),
                ),
            ),
            media = PlayerMedia(
                id = mediaRef.mediaId.value,
                title = "Delete Movie",
                sources = listOf(
                    PlayerMediaSource(
                        id = "file-1:direct",
                        uri = "https://stream.example.test/video.mkv",
                        delivery = PlayerMediaDelivery.Direct,
                        container = "mkv",
                        tracks = PlayerTracks(),
                    ),
                ),
            ),
            expectedWriteEpoch = playbackEpochBefore,
            validateSession = {
                readStoredSession(serverId, settingsStore, tokenStore)?.fingerprint() == playbackSessionBefore.fingerprint()
            },
        )
        assertFalse(playbackWritten)

        listOf(
            "CachedLibrary",
            "CachedGenre",
            "CachedMediaItem",
            "CachedMediaItemContribution",
            "CachedMediaImage",
            "CachedMediaUserState",
            "CachedQueryResult",
            "CacheMetadata",
            "ItemLibraryAttribution",
            "CachedMediaDetail",
            "CachedPlaybackTracks",
            "CachedPersonDetail",
            "CachedPersonList",
        ).forEach { table ->
            val count = fixture.driver.executeQuery(
                identifier = null,
                sql = "SELECT COUNT(*) FROM $table WHERE server_id = ?",
                mapper = { cursor ->
                    cursor.next().value
                    QueryResult.Value(cursor.getLong(0) ?: 0L)
                },
                parameters = 1,
                binders = { bindString(0, serverId.value) },
            ).value
            assertEquals(0L, count, "$table must have zero rows for deleted server ${serverId.value}")
        }
        fixture.driver.close()
    }

    @Test
    fun concurrentMembershipSyncsForSameScopeCoalesceFetchAndCommitOnce() = runTest {
        val item = mediaItem("coalesced-member", "Coalesced Member")
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var watchHistoryCalls = 0
        var favoritesCalls = 0
        val base = CountingMediaDatasource(
            watchHistoryItems = listOf(item),
            favoriteResults = listOf(SearchResult.Media(item)),
            activityServerDate = Instant.parse("2026-08-30T07:30:51Z"),
        )
        val datasource = object : MediaDatasource by base {
            override suspend fun watchHistory(
                session: DatasourceAuthSession,
                query: MediaQuery,
            ): DatasourceResult<PagedResult<MediaItem>> {
                watchHistoryCalls++
                entered.complete(Unit)
                release.await()
                return base.watchHistory(session, query)
            }

            override suspend fun favorites(
                session: DatasourceAuthSession,
                query: MediaQuery,
            ): DatasourceResult<PagedResult<SearchResult>> {
                favoritesCalls++
                return base.favorites(session, query)
            }
        }
        val logger = RecordingAppLogger()
        val fixture = fixture(datasource = datasource, withSession = true, logger = logger)
        val scope = CacheScope(serverId, userId)
        val readiness = mutableListOf<Boolean>()
        val readyJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.sqlCacheLifecycle.observeMembershipReady(scope).collect { readiness += it }
        }

        val first = async { fixture.repository.synchronizeLibraryMembership(serverId) }
        entered.await()
        val second = async { fixture.repository.synchronizeLibraryMembership(serverId) }
        testScheduler.runCurrent()

        release.complete(Unit)
        assertSuccess(first.await())
        assertSuccess(second.await())
        testScheduler.runCurrent()

        assertEquals(1, watchHistoryCalls, "Overlapping membership syncs for the same scope must share one watchHistory fetch")
        assertEquals(1, favoritesCalls, "Overlapping membership syncs for the same scope must share one favorites fetch")
        assertEquals(1, commitTimingSummaries(logger).size, "Coalesced membership syncs must commit once")
        assertEquals(listOf(false, true), readiness)
        assertEquals(1L, fixture.driver.singleLong("SELECT COUNT(*) FROM CachedMediaSyncWatermark"))
        assertEquals(1L, fixture.driver.singleLong("SELECT COUNT(*) FROM CachedMediaLibraryMembership"))
        readyJob.cancel()
    }

    @Test
    fun staleSlowMembershipSyncCannotOverwriteNewerCompletedSync() = runTest {
        val staleItem = mediaItem("stale-member", "Stale Member")
        val freshItem = mediaItem("fresh-member", "Fresh Member")
        val staleDate = Instant.parse("2026-08-30T07:00:00Z")
        val freshDate = Instant.parse("2026-08-30T08:00:00Z")
        val slowEntered = CompletableDeferred<Unit>()
        val releaseSlow = CompletableDeferred<Unit>()
        var watchHistoryAttempt = 0
        val coordinator = CacheInFlightCoordinator()
        val base = CountingMediaDatasource()
        val datasource = object : MediaDatasource by base {
            override suspend fun watchHistory(
                session: DatasourceAuthSession,
                query: MediaQuery,
            ): DatasourceResult<PagedResult<MediaItem>> {
                val attempt = ++watchHistoryAttempt
                return if (attempt == 1) {
                    slowEntered.complete(Unit)
                    releaseSlow.await()
                    DatasourceResult.Success(
                        PagedResult(listOf(staleItem), totalRecordCount = 1),
                        serverDate = staleDate,
                    )
                } else {
                    DatasourceResult.Success(
                        PagedResult(listOf(freshItem), totalRecordCount = 1),
                        serverDate = freshDate,
                    )
                }
            }

            override suspend fun favorites(
                session: DatasourceAuthSession,
                query: MediaQuery,
            ): DatasourceResult<PagedResult<SearchResult>> {
                val item = if (watchHistoryAttempt == 1) staleItem else freshItem
                val date = if (watchHistoryAttempt == 1) staleDate else freshDate
                return DatasourceResult.Success(
                    PagedResult(listOf(SearchResult.Media(item)), totalRecordCount = 1),
                    serverDate = date,
                )
            }
        }
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            inFlightCoordinator = coordinator,
        )

        val slowSync = async { fixture.repository.synchronizeLibraryMembership(serverId) }
        slowEntered.await()

        // Invalidate the slow in-flight sync so a newer sync can run and complete first.
        coordinator.invalidateServer(serverId.value)
        assertSuccess(fixture.repository.synchronizeLibraryMembership(serverId))

        releaseSlow.complete(Unit)
        assertIs<DomainError.ExternalFailure>(assertFailure(slowSync.await()))

        val memberIds = fixture.cache.cachedMediaLibraryMembershipQueries
            .selectAllMediaIds(serverId.value, userId.value)
            .executeAsList()
        assertEquals(listOf(freshItem.ref.mediaId.value), memberIds)
        val watermark = fixture.cache.cachedMediaSyncWatermarkQueries
            .selectByScope(serverId.value, userId.value)
            .executeAsOneOrNull()
        assertEquals((freshDate - 1.seconds).toEpochMilliseconds(), watermark?.watermark_epoch_ms)
    }

    @Test
    fun midFetchInvalidationsRejectMembershipCommitWithoutWritingRowsOrPublishingReady() = runTest {
        val scenarios: List<Pair<String, suspend (Fixture, CacheInFlightCoordinator) -> Unit>> = listOf(
            "CacheInFlightCoordinator.invalidateServer" to { _, coordinator ->
                coordinator.invalidateServer(serverId.value)
            },
            "SqlCacheLifecycle.invalidateServer" to { fixture, _ ->
                fixture.sqlCacheLifecycle.invalidateServer(serverId)
            },
            "SqlCacheLifecycle.invalidateUser" to { fixture, _ ->
                fixture.sqlCacheLifecycle.invalidateUser(serverId, userId)
            },
            "SqlCacheLifecycle.clearAll" to { fixture, _ ->
                fixture.sqlCacheLifecycle.clearAll()
            },
        )

        for ((label, invalidate) in scenarios) {
            val item = mediaItem("invalidated-$label", "Invalidated $label")
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val coordinator = CacheInFlightCoordinator()
            val base = CountingMediaDatasource(
                watchHistoryItems = listOf(item),
                favoriteResults = listOf(SearchResult.Media(item)),
                activityServerDate = Instant.parse("2026-08-30T07:30:51Z"),
            )
            val datasource = object : MediaDatasource by base {
                override suspend fun watchHistory(
                    session: DatasourceAuthSession,
                    query: MediaQuery,
                ): DatasourceResult<PagedResult<MediaItem>> {
                    entered.complete(Unit)
                    release.await()
                    return base.watchHistory(session, query)
                }
            }
            val fixture = fixture(
                datasource = datasource,
                withSession = true,
                inFlightCoordinator = coordinator,
            )
            val scope = CacheScope(serverId, userId)
            val readiness = mutableListOf<Boolean>()
            val readyJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                fixture.sqlCacheLifecycle.observeMembershipReady(scope).collect { readiness += it }
            }

            val syncing = async { fixture.repository.synchronizeLibraryMembership(serverId) }
            entered.await()

            invalidate(fixture, coordinator)
            release.complete(Unit)

            assertIs<DomainError.ExternalFailure>(
                assertFailure(syncing.await()),
                "Expected superseded failure after $label",
            )
            testScheduler.runCurrent()

            assertEquals(
                0L,
                fixture.driver.singleLong("SELECT COUNT(*) FROM CachedMediaSyncWatermark"),
                "Watermark must remain absent after $label",
            )
            assertEquals(
                0L,
                fixture.driver.singleLong("SELECT COUNT(*) FROM CachedMediaLibraryMembership"),
                "Membership table must remain empty after $label",
            )
            assertEquals(
                0L,
                fixture.driver.singleLong("SELECT COUNT(*) FROM CachedMediaItem"),
                "Media item table must remain empty after $label",
            )
            assertEquals(
                listOf(false),
                readiness,
                "Rejected commit after $label must never publish membership readiness",
            )
            readyJob.cancel()
        }
    }

    @Test
    fun sameAccountReloginRunsIndependentMembershipSyncWhileOldSyncIsRejectedWithoutReadyOrTokenLeak() = runTest {
        val oldToken = "secret-old-token-alpha-9182"
        val newToken = "secret-new-token-beta-4736"
        val staleItem = mediaItem("relogin-stale", "Relogin Stale")
        val freshItem = mediaItem("relogin-fresh", "Relogin Fresh")
        val staleDate = Instant.parse("2026-08-30T07:00:00Z")
        val freshDate = Instant.parse("2026-08-30T08:00:00Z")

        // Case 1: Old sync is released BEFORE new sync commits -> old sync must not write or publish stale ready;
        // duplicate concurrent calls in the new valid session still coalesce into one fetch and one commit.
        run {
            val oldEntered = CompletableDeferred<Unit>()
            val releaseOld = CompletableDeferred<Unit>()
            val newEntered = CompletableDeferred<Unit>()
            val releaseNew = CompletableDeferred<Unit>()
            var oldWatchHistoryCalls = 0
            var newWatchHistoryCalls = 0
            var newFavoritesCalls = 0
            val base = CountingMediaDatasource()
            val datasource = object : MediaDatasource by base {
                override suspend fun watchHistory(
                    session: DatasourceAuthSession,
                    query: MediaQuery,
                ): DatasourceResult<PagedResult<MediaItem>> = when (session.accessToken) {
                    oldToken -> {
                        oldWatchHistoryCalls++
                        oldEntered.complete(Unit)
                        releaseOld.await()
                        DatasourceResult.Success(
                            PagedResult(listOf(staleItem), totalRecordCount = 1),
                            serverDate = staleDate,
                        )
                    }
                    newToken -> {
                        newWatchHistoryCalls++
                        newEntered.complete(Unit)
                        releaseNew.await()
                        DatasourceResult.Success(
                            PagedResult(listOf(freshItem), totalRecordCount = 1),
                            serverDate = freshDate,
                        )
                    }
                    else -> error("Unexpected token: ${session.accessToken}")
                }

                override suspend fun favorites(
                    session: DatasourceAuthSession,
                    query: MediaQuery,
                ): DatasourceResult<PagedResult<SearchResult>> = when (session.accessToken) {
                    oldToken -> DatasourceResult.Success(
                        PagedResult(listOf(SearchResult.Media(staleItem)), totalRecordCount = 1),
                        serverDate = staleDate,
                    )
                    newToken -> {
                        newFavoritesCalls++
                        DatasourceResult.Success(
                            PagedResult(listOf(SearchResult.Media(freshItem)), totalRecordCount = 1),
                            serverDate = freshDate,
                        )
                    }
                    else -> error("Unexpected token: ${session.accessToken}")
                }
            }
            val logger = RecordingAppLogger()
            val coordinatorEvents = mutableListOf<CacheCoordinationEvent>()
            val coordinator = CacheInFlightCoordinator { coordinatorEvents += it }
            val fixture = fixture(
                datasource = datasource,
                withSession = false,
                logger = logger,
                inFlightCoordinator = coordinator,
            )
            writeStoredSession(fixture.settingsStore, fixture.tokenStore, sessionId = "session-1", token = oldToken)
            val scope = CacheScope(serverId, userId)
            val readiness = mutableListOf<Boolean>()
            val readyJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                fixture.sqlCacheLifecycle.observeMembershipReady(scope).collect { readiness += it }
            }

            val oldSync = async { fixture.repository.synchronizeLibraryMembership(serverId) }
            oldEntered.await()

            // Re-login / rotate token on the same server and user while the old ForceRefresh is still suspended.
            writeStoredSession(fixture.settingsStore, fixture.tokenStore, sessionId = "session-2", token = newToken)

            val newSyncFirst = async { fixture.repository.synchronizeLibraryMembership(serverId) }
            newEntered.await()
            val newSyncSecond = async { fixture.repository.synchronizeLibraryMembership(serverId) }
            testScheduler.runCurrent()

            // Release the old sync while the new sync is still suspended: old sync must fail, write zero rows,
            // and never publish stale readiness.
            releaseOld.complete(Unit)
            assertIs<DomainError.ExternalFailure>(assertFailure(oldSync.await()))
            testScheduler.runCurrent()
            assertEquals(0L, fixture.driver.singleLong("SELECT COUNT(*) FROM CachedMediaLibraryMembership"))
            assertEquals(0L, fixture.driver.singleLong("SELECT COUNT(*) FROM CachedMediaSyncWatermark"))
            assertEquals(listOf(false), readiness, "Rejected old sync must not publish stale readiness")

            // Release the new session's sync: both concurrent callers in the new session succeed via one fetch/commit.
            releaseNew.complete(Unit)
            assertSuccess(newSyncFirst.await())
            assertSuccess(newSyncSecond.await())
            testScheduler.runCurrent()

            assertEquals(1, oldWatchHistoryCalls)
            assertEquals(1, newWatchHistoryCalls, "Duplicate syncs in the new valid session must coalesce")
            assertEquals(1, newFavoritesCalls, "Duplicate syncs in the new valid session must coalesce")
            assertEquals(listOf(false, true), readiness)
            assertEquals(
                listOf(freshItem.ref.mediaId.value),
                fixture.cache.cachedMediaLibraryMembershipQueries
                    .selectAllMediaIds(serverId.value, userId.value)
                    .executeAsList(),
            )
            assertEquals(
                (freshDate - 1.seconds).toEpochMilliseconds(),
                fixture.cache.cachedMediaSyncWatermarkQueries
                    .selectByScope(serverId.value, userId.value)
                    .executeAsOneOrNull()
                    ?.watermark_epoch_ms,
            )

            // Verify tokens are never exposed in logs, coordinator identities, or persisted SQL cache keys.
            logger.entries.forEach { entry ->
                assertFalse(entry.message.contains(oldToken), "Log message must not expose old token: ${entry.message}")
                assertFalse(entry.message.contains(newToken), "Log message must not expose new token: ${entry.message}")
                entry.context?.extras?.forEach { (k, v) ->
                    assertFalse(k.contains(oldToken) || v.contains(oldToken), "Log extra must not expose old token: $k=$v")
                    assertFalse(k.contains(newToken) || v.contains(newToken), "Log extra must not expose new token: $k=$v")
                }
            }
            coordinatorEvents.forEach { event ->
                val text = event.identity.toString()
                assertFalse(text.contains(oldToken), "CacheIdentity.toString() must not expose old token: $text")
                assertFalse(text.contains(newToken), "CacheIdentity.toString() must not expose new token: $text")
                assertFalse(event.identity.cacheKey.contains(oldToken), "cacheKey must not expose old token")
                assertFalse(event.identity.cacheKey.contains(newToken), "cacheKey must not expose new token")
            }
            val persistedKeys = mutableListOf<String>()
            fixture.driver.executeQuery(
                identifier = null,
                sql = "SELECT source_key FROM CachedMediaItemContribution UNION SELECT cache_key FROM CacheMetadata",
                mapper = { cursor ->
                    while (cursor.next().value) {
                        cursor.getString(0)?.let { persistedKeys += it }
                    }
                    QueryResult.Unit
                },
                parameters = 0,
            )
            assertTrue(persistedKeys.isNotEmpty(), "Expected persisted membership contribution source_key")
            persistedKeys.forEach { key ->
                assertFalse(key.contains(oldToken), "Persisted cache_key must not expose old token: $key")
                assertFalse(key.contains(newToken), "Persisted cache_key must not expose new token: $key")
            }
            readyJob.cancel()
        }

        // Case 2: New sync completes FIRST, then old sync is released -> old sync must be rejected and
        // must not overwrite the new session's committed rows or watermark.
        run {
            val oldEntered = CompletableDeferred<Unit>()
            val releaseOld = CompletableDeferred<Unit>()
            val base = CountingMediaDatasource()
            val datasource = object : MediaDatasource by base {
                override suspend fun watchHistory(
                    session: DatasourceAuthSession,
                    query: MediaQuery,
                ): DatasourceResult<PagedResult<MediaItem>> = when (session.accessToken) {
                    oldToken -> {
                        oldEntered.complete(Unit)
                        releaseOld.await()
                        DatasourceResult.Success(
                            PagedResult(listOf(staleItem), totalRecordCount = 1),
                            serverDate = staleDate,
                        )
                    }
                    newToken -> DatasourceResult.Success(
                        PagedResult(listOf(freshItem), totalRecordCount = 1),
                        serverDate = freshDate,
                    )
                    else -> error("Unexpected token: ${session.accessToken}")
                }

                override suspend fun favorites(
                    session: DatasourceAuthSession,
                    query: MediaQuery,
                ): DatasourceResult<PagedResult<SearchResult>> = when (session.accessToken) {
                    oldToken -> DatasourceResult.Success(
                        PagedResult(listOf(SearchResult.Media(staleItem)), totalRecordCount = 1),
                        serverDate = staleDate,
                    )
                    newToken -> DatasourceResult.Success(
                        PagedResult(listOf(SearchResult.Media(freshItem)), totalRecordCount = 1),
                        serverDate = freshDate,
                    )
                    else -> error("Unexpected token: ${session.accessToken}")
                }
            }
            val fixture = fixture(datasource = datasource, withSession = false)
            writeStoredSession(fixture.settingsStore, fixture.tokenStore, sessionId = "session-1", token = oldToken)

            val oldSync = async { fixture.repository.synchronizeLibraryMembership(serverId) }
            oldEntered.await()

            writeStoredSession(fixture.settingsStore, fixture.tokenStore, sessionId = "session-2", token = newToken)
            assertSuccess(fixture.repository.synchronizeLibraryMembership(serverId))

            releaseOld.complete(Unit)
            assertIs<DomainError.ExternalFailure>(assertFailure(oldSync.await()))

            assertEquals(
                listOf(freshItem.ref.mediaId.value),
                fixture.cache.cachedMediaLibraryMembershipQueries
                    .selectAllMediaIds(serverId.value, userId.value)
                    .executeAsList(),
            )
            assertEquals(
                (freshDate - 1.seconds).toEpochMilliseconds(),
                fixture.cache.cachedMediaSyncWatermarkQueries
                    .selectByScope(serverId.value, userId.value)
                    .executeAsOneOrNull()
                    ?.watermark_epoch_ms,
            )
        }
    }

    @Test
    fun invalidatingOtherUserOrServerDoesNotRejectCurrentMembershipSync() = runTest {
        val item = mediaItem("scoped-member", "Scoped Member")
        val activityDate = Instant.parse("2026-08-30T07:30:51Z")
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val base = CountingMediaDatasource(
            watchHistoryItems = listOf(item),
            favoriteResults = listOf(SearchResult.Media(item)),
            activityServerDate = activityDate,
        )
        val datasource = object : MediaDatasource by base {
            override suspend fun watchHistory(
                session: DatasourceAuthSession,
                query: MediaQuery,
            ): DatasourceResult<PagedResult<MediaItem>> {
                entered.complete(Unit)
                release.await()
                return base.watchHistory(session, query)
            }
        }
        val fixture = fixture(datasource = datasource, withSession = true)
        val scope = CacheScope(serverId, userId)
        val readiness = mutableListOf<Boolean>()
        val readyJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.sqlCacheLifecycle.observeMembershipReady(scope).collect { readiness += it }
        }

        val syncing = async { fixture.repository.synchronizeLibraryMembership(serverId) }
        entered.await()

        // Clearing an unrelated user on the same server and an unrelated server must NOT invalidate this scope.
        fixture.sqlCacheLifecycle.invalidateUser(serverId, UserId("other-user"))
        fixture.sqlCacheLifecycle.invalidateServer(ServerId("other-server"))
        release.complete(Unit)

        assertSuccess(syncing.await())
        testScheduler.runCurrent()

        assertEquals(
            listOf(item.ref.mediaId.value),
            fixture.cache.cachedMediaLibraryMembershipQueries
                .selectAllMediaIds(serverId.value, userId.value)
                .executeAsList(),
        )
        assertEquals(
            (activityDate - 1.seconds).toEpochMilliseconds(),
            fixture.cache.cachedMediaSyncWatermarkQueries
                .selectByScope(serverId.value, userId.value)
                .executeAsOneOrNull()
                ?.watermark_epoch_ms,
        )
        assertEquals(listOf(false, true), readiness)
        readyJob.cancel()
    }

    @Test
    fun reloginWhileOldMembershipSyncWaitsForWriteLockRejectsOldCommitAndAllowsNewSync() = runTest {
        val oldToken = "secret-lock-wait-token-old-111"
        val newToken = "secret-lock-wait-token-new-222"
        val staleItem = mediaItem("stale-lock-wait", "Stale Lock Wait")
        val freshItem = mediaItem("fresh-lock-wait", "Fresh Lock Wait")
        val staleDate = Instant.parse("2026-08-30T07:00:00Z")
        val freshDate = Instant.parse("2026-08-30T08:00:00Z")
        val attributionItem = mediaItem("lock-holder-item", "Lock Holder")

        val executor = Executors.newFixedThreadPool(2) { runnable ->
            Thread(runnable, "membership-lock-wait-test").apply { isDaemon = true }
        }
        val holderInWriteLock = CompletableDeferred<Unit>()
        val releaseHolder = CompletableDeferred<Unit>()
        val oldFavoritesReturned = CompletableDeferred<Unit>()
        val oldFingerprintChecked = CompletableDeferred<Unit>()
        val oldWaitingOnWriteLock = CompletableDeferred<Unit>()
        val clockReadsAfterFingerprint = AtomicInteger(0)
        val monoTick = AtomicInteger(0)

        try {
            val recorder = SqlStatementRecorder(onExecute = { sql ->
                if (sql.contains("ItemLibraryAttribution")) {
                    holderInWriteLock.complete(Unit)
                    runBlocking { releaseHolder.await() }
                }
            })
            val backingTokens = MemoryTokenStore()
            val observingTokens = object : TokenStore by backingTokens {
                override suspend fun read(key: String): String? {
                    val value = backingTokens.read(key)
                    if (oldFavoritesReturned.isCompleted && value == oldToken) {
                        oldFingerprintChecked.complete(Unit)
                    }
                    return value
                }
            }
            val base = CountingMediaDatasource()
            val datasource = object : MediaDatasource by base {
                override suspend fun watchHistory(
                    session: DatasourceAuthSession,
                    query: MediaQuery,
                ): DatasourceResult<PagedResult<MediaItem>> = when (session.accessToken) {
                    oldToken -> DatasourceResult.Success(
                        PagedResult(listOf(staleItem), totalRecordCount = 1),
                        serverDate = staleDate,
                    )
                    newToken -> DatasourceResult.Success(
                        PagedResult(listOf(freshItem), totalRecordCount = 1),
                        serverDate = freshDate,
                    )
                    else -> error("Unexpected token: ${session.accessToken}")
                }

                override suspend fun favorites(
                    session: DatasourceAuthSession,
                    query: MediaQuery,
                ): DatasourceResult<PagedResult<SearchResult>> = when (session.accessToken) {
                    oldToken -> {
                        oldFavoritesReturned.complete(Unit)
                        DatasourceResult.Success(
                            PagedResult(listOf(SearchResult.Media(staleItem)), totalRecordCount = 1),
                            serverDate = staleDate,
                        )
                    }
                    newToken -> DatasourceResult.Success(
                        PagedResult(listOf(SearchResult.Media(freshItem)), totalRecordCount = 1),
                        serverDate = freshDate,
                    )
                    else -> error("Unexpected token: ${session.accessToken}")
                }
            }
            val logger = RecordingAppLogger()
            val fixture = fixture(
                datasource = datasource,
                withSession = false,
                tokenStore = observingTokens,
                logger = logger,
                storageContext = executor.asCoroutineDispatcher(),
                statementRecorder = recorder,
                monotonicClock = {
                    if (oldFingerprintChecked.isCompleted && !oldWaitingOnWriteLock.isCompleted) {
                        // After pre-lock SessionCheck reads token:
                        // 1: close(SessionCheck), 2: open(BusinessLockWait), 3: waitStart() right before cacheWriteMutex.withLock.
                        if (clockReadsAfterFingerprint.incrementAndGet() >= 3) {
                            oldWaitingOnWriteLock.complete(Unit)
                        }
                    }
                    monoTick.incrementAndGet().toLong() * 1_000L
                },
            )
            writeStoredSession(fixture.settingsStore, backingTokens, sessionId = "session-1", token = oldToken)
            val scope = CacheScope(serverId, userId)
            val readiness = mutableListOf<Boolean>()
            val readyJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                fixture.sqlCacheLifecycle.observeMembershipReady(scope).collect { readiness += it }
            }

            // 1. Occupy cacheWriteMutex with another write.
            val holder = backgroundScope.launch {
                fixture.repository.cacheItemLibraryAttribution(
                    serverId,
                    mapOf(attributionItem.ref.mediaId to libraryId),
                )
            }
            holderInWriteLock.await()

            // 2. Start old membership sync; wait until it has passed pre-lock fingerprint check and entered write-lock wait.
            val oldSync = async { fixture.repository.synchronizeLibraryMembership(serverId) }
            oldWaitingOnWriteLock.await()

            // 3. Re-login same server & same user with a new token, WITHOUT clearing cache tables.
            writeStoredSession(fixture.settingsStore, backingTokens, sessionId = "session-2", token = newToken)

            // 4. Release cacheWriteMutex so old sync acquires the lock.
            releaseHolder.complete(Unit)
            holder.join()

            // 5. Old sync must be rejected inside write lock without writing stale items/watermark or publishing ready.
            assertIs<DomainError.ExternalFailure>(assertFailure(oldSync.await()))
            testScheduler.runCurrent()

            assertEquals(
                emptyList(),
                fixture.cache.cachedMediaLibraryMembershipQueries
                    .selectAllMediaIds(serverId.value, userId.value)
                    .executeAsList(),
                "Rejected old sync must not write membership rows",
            )
            assertNull(
                fixture.cache.cachedMediaSyncWatermarkQueries
                    .selectByScope(serverId.value, userId.value)
                    .executeAsOneOrNull(),
                "Rejected old sync must not write watermark",
            )
            assertEquals(listOf(false), readiness, "Rejected old sync must not publish stale ready")
            assertTrue(
                commitTimingSummaries(logger).any { entry ->
                    commitTimingExtras(entry)[LogContext.CACHE_TIMING_OUTCOME] == LogContext.CACHE_TIMING_OUTCOME_REJECTED_SESSION
                },
                "Old sync rejected after lock wait must record rejected_session outcome",
            )

            // 6. New login sync must commit cleanly and publish ready.
            assertSuccess(fixture.repository.synchronizeLibraryMembership(serverId))
            testScheduler.runCurrent()
            assertEquals(
                listOf(freshItem.ref.mediaId.value),
                fixture.cache.cachedMediaLibraryMembershipQueries
                    .selectAllMediaIds(serverId.value, userId.value)
                    .executeAsList(),
            )
            assertEquals(
                (freshDate - 1.seconds).toEpochMilliseconds(),
                fixture.cache.cachedMediaSyncWatermarkQueries
                    .selectByScope(serverId.value, userId.value)
                    .executeAsOneOrNull()
                    ?.watermark_epoch_ms,
            )
            assertEquals(listOf(false, true), readiness)

            // 7. No raw token may appear in logs.
            logger.entries.forEach { entry ->
                assertFalse(entry.message.contains(oldToken), "Log message must not expose old token")
                assertFalse(entry.message.contains(newToken), "Log message must not expose new token")
                entry.context?.extras?.values?.forEach { extra ->
                    assertFalse(extra.contains(oldToken), "Log extra must not expose old token")
                    assertFalse(extra.contains(newToken), "Log extra must not expose new token")
                }
            }
            readyJob.cancel()
        } finally {
            releaseHolder.complete(Unit)
            executor.shutdownNow()
        }
    }

    @Test
    fun clearBetweenMemoUpdateAndReadyPublishDoesNotRepublishStaleReady() = runTest {
        val item = mediaItem("ready-race-item", "Ready Race Item")
        val activityDate = Instant.parse("2026-08-30T07:30:51Z")
        val scope = CacheScope(serverId, userId)

        // All three invalidations covering the current scope must prevent stale ready publication
        // even when the clear completes strictly between membershipStateMutex unlock and publishMembershipReady.
        val coveringClears: List<Pair<String, suspend (SqlCacheLifecycle) -> Unit>> = listOf(
            "invalidateUser" to { lc -> lc.invalidateUser(serverId, userId) },
            "invalidateServer" to { lc -> lc.invalidateServer(serverId) },
            "clearAll" to { lc -> lc.clearAll() },
        )
        for ((label, clearScope) in coveringClears) {
            val base = CountingMediaDatasource(
                watchHistoryItems = listOf(item),
                favoriteResults = listOf(SearchResult.Media(item)),
                activityServerDate = activityDate,
            )
            val fixture = fixture(datasource = base, withSession = true)
            val beforePublishEntered = CompletableDeferred<Unit>()
            val releasePublish = CompletableDeferred<Unit>()
            val commits = MediaCacheCommitPipeline(
                fixture.sqlCacheLifecycle,
                fixture.inFlightCoordinator,
                ::currentMonotonicNanos,
                null,
            ) { sid -> readStoredSession(sid, fixture.settingsStore, fixture.tokenStore) }
            val snapshots = MediaCacheSnapshots(fixture.sqlCacheLifecycle, EmptyCoroutineContext)
            val writes = MediaCacheWrites(
                fixture.sqlCacheLifecycle,
                SharedScopeMediaGc(fixture.driver),
                { 1_000L },
                null,
                commits,
            ) { sid -> readStoredSession(sid, fixture.settingsStore, fixture.tokenStore) }
            val membership = MediaCacheMembership(
                datasource = base,
                sqlCacheLifecycle = fixture.sqlCacheLifecycle,
                refreshScope = backgroundScope,
                clock = { 1_000L },
                logger = null,
                storageContext = EmptyCoroutineContext,
                snapshots = snapshots,
                writes = writes,
                commits = commits,
                readSession = { sid -> readStoredSession(sid, fixture.settingsStore, fixture.tokenStore) },
                beforePublishMembershipReady = {
                    beforePublishEntered.complete(Unit)
                    releasePublish.await()
                },
            )
            // Pre-load memo so markMembershipProjectionInitialized exercises in-memory memo update.
            assertFalse(membership.isMembershipProjectionInitialized(scope))
            val readiness = mutableListOf<Boolean>()
            val readyJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                fixture.sqlCacheLifecycle.observeMembershipReady(scope).collect { readiness += it }
            }

            val syncing = async { membership.synchronizeLibraryMembership(serverId) }
            beforePublishEntered.await()

            // Verify "update memo before notify" invariant: memo is already true while ready has not been published yet.
            assertTrue(
                membership.isMembershipProjectionInitialized(scope),
                "[$label] Memo must be updated before publishMembershipReady runs",
            )
            assertEquals(listOf(false), readiness, "[$label] Ready must not be published before hook releases")

            // Complete the scope-covering clear in the window between memo unlock and publishMembershipReady.
            clearScope(fixture.sqlCacheLifecycle)
            releasePublish.complete(Unit)
            assertSuccess(syncing.await())
            testScheduler.runCurrent()

            assertEquals(
                listOf(false),
                readiness,
                "[$label] Stale ready must not be re-published after scope clear completed",
            )
            assertFalse(
                membership.isMembershipProjectionInitialized(scope),
                "[$label] Cleared scope must not report initialized after clear",
            )
            assertNull(
                fixture.cache.cachedMediaSyncWatermarkQueries
                    .selectByScope(serverId.value, userId.value)
                    .executeAsOneOrNull(),
            )
            readyJob.cancel()
        }

        // Clearing an unrelated user or server in the same window must still allow ready publication.
        run {
            val base = CountingMediaDatasource(
                watchHistoryItems = listOf(item),
                favoriteResults = listOf(SearchResult.Media(item)),
                activityServerDate = activityDate,
            )
            val fixture = fixture(datasource = base, withSession = true)
            val beforePublishEntered = CompletableDeferred<Unit>()
            val releasePublish = CompletableDeferred<Unit>()
            val commits = MediaCacheCommitPipeline(
                fixture.sqlCacheLifecycle,
                fixture.inFlightCoordinator,
                ::currentMonotonicNanos,
                null,
            ) { sid -> readStoredSession(sid, fixture.settingsStore, fixture.tokenStore) }
            val snapshots = MediaCacheSnapshots(fixture.sqlCacheLifecycle, EmptyCoroutineContext)
            val writes = MediaCacheWrites(
                fixture.sqlCacheLifecycle,
                SharedScopeMediaGc(fixture.driver),
                { 1_000L },
                null,
                commits,
            ) { sid -> readStoredSession(sid, fixture.settingsStore, fixture.tokenStore) }
            val membership = MediaCacheMembership(
                datasource = base,
                sqlCacheLifecycle = fixture.sqlCacheLifecycle,
                refreshScope = backgroundScope,
                clock = { 1_000L },
                logger = null,
                storageContext = EmptyCoroutineContext,
                snapshots = snapshots,
                writes = writes,
                commits = commits,
                readSession = { sid -> readStoredSession(sid, fixture.settingsStore, fixture.tokenStore) },
                beforePublishMembershipReady = {
                    beforePublishEntered.complete(Unit)
                    releasePublish.await()
                },
            )
            val readiness = mutableListOf<Boolean>()
            val readyJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                fixture.sqlCacheLifecycle.observeMembershipReady(scope).collect { readiness += it }
            }

            val syncing = async { membership.synchronizeLibraryMembership(serverId) }
            beforePublishEntered.await()

            fixture.sqlCacheLifecycle.invalidateUser(serverId, UserId("other-user"))
            fixture.sqlCacheLifecycle.invalidateServer(ServerId("other-server"))
            releasePublish.complete(Unit)
            assertSuccess(syncing.await())
            testScheduler.runCurrent()

            assertEquals(listOf(false, true), readiness)
            assertTrue(membership.isMembershipProjectionInitialized(scope))
            readyJob.cancel()
        }
    }

    @Test
    fun postClearSyncBeforeSuspendedWatchHistoryExitsRunsIndependentlyWithoutStaleOverwrite() = runTest {
        val sameToken = "secret-same-session-token-7741"
        val staleItem = mediaItem("pre-clear-watch-stale", "Pre Clear Watch Stale")
        val freshItem = mediaItem("post-clear-watch-fresh", "Post Clear Watch Fresh")
        val staleDate = Instant.parse("2026-08-30T07:00:00Z")
        val freshDate = Instant.parse("2026-08-30T08:00:00Z")
        val scope = CacheScope(serverId, userId)

        val coveringClears: List<Pair<String, suspend (SqlCacheLifecycle) -> Unit>> = listOf(
            "invalidateUser" to { lc -> lc.invalidateUser(serverId, userId) },
            "invalidateServer" to { lc -> lc.invalidateServer(serverId) },
            "clearAll" to { lc -> lc.clearAll() },
        )

        for ((label, clearScope) in coveringClears) {
            val aEntered = CompletableDeferred<Unit>()
            val releaseA = CompletableDeferred<Unit>()
            val bEntered = CompletableDeferred<Unit>()
            val releaseB = CompletableDeferred<Unit>()
            var watchHistoryCalls = 0
            var favoritesCalls = 0
            val base = CountingMediaDatasource()
            val datasource = object : MediaDatasource by base {
                override suspend fun watchHistory(
                    session: DatasourceAuthSession,
                    query: MediaQuery,
                ): DatasourceResult<PagedResult<MediaItem>> {
                    val attempt = ++watchHistoryCalls
                    return if (attempt == 1) {
                        aEntered.complete(Unit)
                        releaseA.await()
                        DatasourceResult.Success(
                            PagedResult(listOf(staleItem), totalRecordCount = 1),
                            serverDate = staleDate,
                        )
                    } else {
                        bEntered.complete(Unit)
                        releaseB.await()
                        DatasourceResult.Success(
                            PagedResult(listOf(freshItem), totalRecordCount = 1),
                            serverDate = freshDate,
                        )
                    }
                }

                override suspend fun favorites(
                    session: DatasourceAuthSession,
                    query: MediaQuery,
                ): DatasourceResult<PagedResult<SearchResult>> {
                    favoritesCalls++
                    val isStale = releaseA.isCompleted && watchHistoryCalls == 1
                    val item = if (isStale) staleItem else freshItem
                    val date = if (isStale) staleDate else freshDate
                    return DatasourceResult.Success(
                        PagedResult(listOf(SearchResult.Media(item)), totalRecordCount = 1),
                        serverDate = date,
                    )
                }
            }
            val logger = RecordingAppLogger()
            val coordinatorEvents = mutableListOf<CacheCoordinationEvent>()
            val coordinator = CacheInFlightCoordinator { coordinatorEvents += it }
            val fixture = fixture(
                datasource = datasource,
                withSession = false,
                logger = logger,
                inFlightCoordinator = coordinator,
            )
            writeStoredSession(fixture.settingsStore, fixture.tokenStore, sessionId = "session-same", token = sameToken)
            val readiness = mutableListOf<Boolean>()
            val readyJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                fixture.sqlCacheLifecycle.observeMembershipReady(scope).collect { readiness += it }
            }

            // 1. Suspend A in watchHistory.
            val syncA = async { fixture.repository.synchronizeLibraryMembership(serverId) }
            aEntered.await()

            // 2. Complete current-scope clear while keeping the exact same account, session, and credentials.
            clearScope(fixture.sqlCacheLifecycle)

            // 3. Before releasing A, start B (and a concurrent B2 in the same post-clear epoch).
            val syncB = async { fixture.repository.synchronizeLibraryMembership(serverId) }
            bEntered.await()
            val syncB2 = async { fixture.repository.synchronizeLibraryMembership(serverId) }
            testScheduler.runCurrent()

            releaseB.complete(Unit)
            assertSuccess(syncB.await())
            assertSuccess(syncB2.await())
            testScheduler.runCurrent()

            assertEquals(2, watchHistoryCalls, "[$label] B must run an independent fetch while B2 coalesces with B")
            assertEquals(1, favoritesCalls, "[$label] B and B2 must share a single post-clear favorites fetch")
            assertEquals(
                listOf(freshItem.ref.mediaId.value),
                fixture.cache.cachedMediaLibraryMembershipQueries
                    .selectAllMediaIds(serverId.value, userId.value)
                    .executeAsList(),
                "[$label] B must commit fresh membership rows",
            )
            assertEquals(
                (freshDate - 1.seconds).toEpochMilliseconds(),
                fixture.cache.cachedMediaSyncWatermarkQueries
                    .selectByScope(serverId.value, userId.value)
                    .executeAsOneOrNull()
                    ?.watermark_epoch_ms,
                "[$label] B must commit fresh watermark",
            )
            assertEquals(listOf(false, true), readiness, "[$label] B must publish membership readiness")

            // 4. Release A after B has committed: A must fail and must not overwrite B's rows, watermark, or ready.
            releaseA.complete(Unit)
            assertIs<DomainError.ExternalFailure>(
                assertFailure(syncA.await()),
                "[$label] Pre-clear A must be rejected after release",
            )
            testScheduler.runCurrent()

            assertEquals(
                listOf(freshItem.ref.mediaId.value),
                fixture.cache.cachedMediaLibraryMembershipQueries
                    .selectAllMediaIds(serverId.value, userId.value)
                    .executeAsList(),
                "[$label] Releasing A must not overwrite B's membership rows",
            )
            assertEquals(
                (freshDate - 1.seconds).toEpochMilliseconds(),
                fixture.cache.cachedMediaSyncWatermarkQueries
                    .selectByScope(serverId.value, userId.value)
                    .executeAsOneOrNull()
                    ?.watermark_epoch_ms,
                "[$label] Releasing A must not overwrite B's watermark",
            )
            assertEquals(listOf(false, true), readiness, "[$label] Ready state must remain true after A exits")

            // 5. Neither raw tokens nor epoch/generation objects may appear in logs or CacheIdentity.toString().
            logger.entries.forEach { entry ->
                assertFalse(entry.message.contains(sameToken), "[$label] Log message must not expose token")
                assertFalse(entry.message.contains("WriteEpoch("), "[$label] Log message must not expose WriteEpoch")
                assertFalse(entry.message.contains("ReadGeneration("), "[$label] Log message must not expose ReadGeneration")
                entry.context?.extras?.forEach { (k, v) ->
                    assertFalse(k.contains(sameToken) || v.contains(sameToken), "[$label] Log extra must not expose token: $k=$v")
                    assertFalse(v.contains("WriteEpoch(") || v.contains("ReadGeneration("), "[$label] Log extra must not expose epoch: $k=$v")
                }
            }
            coordinatorEvents.forEach { event ->
                val text = event.identity.toString()
                assertFalse(text.contains(sameToken), "[$label] CacheIdentity.toString() must not expose token: $text")
                assertFalse(text.contains("ReadGeneration("), "[$label] CacheIdentity.toString() must not expose ReadGeneration: $text")
                assertFalse(text.contains("java.lang.Object@"), "[$label] CacheIdentity.toString() must not expose epoch object hash: $text")
            }
            readyJob.cancel()
        }

        // Clearing an unrelated user or server must NOT break deduplication for the current scope.
        run {
            val aEntered = CompletableDeferred<Unit>()
            val releaseA = CompletableDeferred<Unit>()
            var watchHistoryCalls = 0
            var favoritesCalls = 0
            val base = CountingMediaDatasource(
                watchHistoryItems = listOf(freshItem),
                favoriteResults = listOf(SearchResult.Media(freshItem)),
                activityServerDate = freshDate,
            )
            val datasource = object : MediaDatasource by base {
                override suspend fun watchHistory(
                    session: DatasourceAuthSession,
                    query: MediaQuery,
                ): DatasourceResult<PagedResult<MediaItem>> {
                    watchHistoryCalls++
                    aEntered.complete(Unit)
                    releaseA.await()
                    return base.watchHistory(session, query)
                }

                override suspend fun favorites(
                    session: DatasourceAuthSession,
                    query: MediaQuery,
                ): DatasourceResult<PagedResult<SearchResult>> {
                    favoritesCalls++
                    return base.favorites(session, query)
                }
            }
            val fixture = fixture(datasource = datasource, withSession = true)

            val syncA = async { fixture.repository.synchronizeLibraryMembership(serverId) }
            aEntered.await()

            fixture.sqlCacheLifecycle.invalidateUser(serverId, UserId("other-user"))
            fixture.sqlCacheLifecycle.invalidateServer(ServerId("other-server"))

            val syncB = async { fixture.repository.synchronizeLibraryMembership(serverId) }
            testScheduler.runCurrent()

            releaseA.complete(Unit)
            assertSuccess(syncA.await())
            assertSuccess(syncB.await())

            assertEquals(1, watchHistoryCalls, "Unrelated user/server clears must not break same-scope deduplication")
            assertEquals(1, favoritesCalls, "Unrelated user/server clears must not break same-scope deduplication")
        }
    }

    @Test
    fun postClearSyncWhileCommittedOldSyncPausedBeforePublishReadyFetchesAndCommitsFreshState() = runTest {
        val sameToken = "secret-before-publish-token-3398"
        val staleItem = mediaItem("pre-clear-publish-stale", "Pre Clear Publish Stale")
        val freshItem = mediaItem("post-clear-publish-fresh", "Post Clear Publish Fresh")
        val staleDate = Instant.parse("2026-08-30T07:00:00Z")
        val freshDate = Instant.parse("2026-08-30T08:00:00Z")
        val scope = CacheScope(serverId, userId)

        val coveringClears: List<Pair<String, suspend (SqlCacheLifecycle) -> Unit>> = listOf(
            "invalidateUser" to { lc -> lc.invalidateUser(serverId, userId) },
            "invalidateServer" to { lc -> lc.invalidateServer(serverId) },
            "clearAll" to { lc -> lc.clearAll() },
        )

        for ((label, clearScope) in coveringClears) {
            var watchHistoryCalls = 0
            var favoritesCalls = 0
            val base = CountingMediaDatasource()
            val datasource = object : MediaDatasource by base {
                override suspend fun watchHistory(
                    session: DatasourceAuthSession,
                    query: MediaQuery,
                ): DatasourceResult<PagedResult<MediaItem>> {
                    val attempt = ++watchHistoryCalls
                    val item = if (attempt == 1) staleItem else freshItem
                    val date = if (attempt == 1) staleDate else freshDate
                    return DatasourceResult.Success(
                        PagedResult(listOf(item), totalRecordCount = 1),
                        serverDate = date,
                    )
                }

                override suspend fun favorites(
                    session: DatasourceAuthSession,
                    query: MediaQuery,
                ): DatasourceResult<PagedResult<SearchResult>> {
                    val attempt = ++favoritesCalls
                    val item = if (attempt == 1) staleItem else freshItem
                    val date = if (attempt == 1) staleDate else freshDate
                    return DatasourceResult.Success(
                        PagedResult(listOf(SearchResult.Media(item)), totalRecordCount = 1),
                        serverDate = date,
                    )
                }
            }
            val logger = RecordingAppLogger()
            val coordinatorEvents = mutableListOf<CacheCoordinationEvent>()
            val coordinator = CacheInFlightCoordinator { coordinatorEvents += it }
            val fixture = fixture(
                datasource = datasource,
                withSession = false,
                logger = logger,
                inFlightCoordinator = coordinator,
            )
            writeStoredSession(fixture.settingsStore, fixture.tokenStore, sessionId = "session-same", token = sameToken)

            val aBeforePublishEntered = CompletableDeferred<Unit>()
            val releaseA = CompletableDeferred<Unit>()
            var beforePublishCalls = 0
            val commits = MediaCacheCommitPipeline(
                fixture.sqlCacheLifecycle,
                fixture.inFlightCoordinator,
                ::currentMonotonicNanos,
                logger,
            ) { sid -> readStoredSession(sid, fixture.settingsStore, fixture.tokenStore) }
            val snapshots = MediaCacheSnapshots(fixture.sqlCacheLifecycle, EmptyCoroutineContext)
            val writes = MediaCacheWrites(
                fixture.sqlCacheLifecycle,
                SharedScopeMediaGc(fixture.driver),
                { 1_000L },
                logger,
                commits,
            ) { sid -> readStoredSession(sid, fixture.settingsStore, fixture.tokenStore) }
            val membership = MediaCacheMembership(
                datasource = datasource,
                sqlCacheLifecycle = fixture.sqlCacheLifecycle,
                refreshScope = backgroundScope,
                clock = { 1_000L },
                logger = logger,
                storageContext = EmptyCoroutineContext,
                snapshots = snapshots,
                writes = writes,
                commits = commits,
                readSession = { sid -> readStoredSession(sid, fixture.settingsStore, fixture.tokenStore) },
                beforePublishMembershipReady = {
                    if (++beforePublishCalls == 1) {
                        aBeforePublishEntered.complete(Unit)
                        releaseA.await()
                    }
                },
            )
            val readiness = mutableListOf<Boolean>()
            val readyJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                fixture.sqlCacheLifecycle.observeMembershipReady(scope).collect { readiness += it }
            }

            // 1. Pause committed-but-unreturned A in beforePublishMembershipReady.
            val syncA = async { membership.synchronizeLibraryMembership(serverId) }
            aBeforePublishEntered.await()
            assertEquals(1, watchHistoryCalls)
            assertEquals(1, favoritesCalls)
            assertEquals(listOf(false), readiness)

            // 2. Clear the current scope while A is paused (same account/session/credentials retained).
            clearScope(fixture.sqlCacheLifecycle)
            assertNull(
                fixture.cache.cachedMediaSyncWatermarkQueries
                    .selectByScope(serverId.value, userId.value)
                    .executeAsOneOrNull(),
                "[$label] Clear must delete A's committed watermark",
            )

            // 3. Start B after clear (before releasing A), then release A.
            val syncB = async { membership.synchronizeLibraryMembership(serverId) }
            testScheduler.runCurrent()

            releaseA.complete(Unit)
            assertSuccess(syncA.await())
            assertSuccess(syncB.await())
            testScheduler.runCurrent()

            // 4. Directly verify B's network calls, persisted rows, watermark, and ready state (not just return value).
            assertEquals(2, watchHistoryCalls, "[$label] B must perform its own watchHistory fetch instead of joining A")
            assertEquals(2, favoritesCalls, "[$label] B must perform its own favorites fetch instead of joining A")
            assertEquals(
                listOf(freshItem.ref.mediaId.value),
                fixture.cache.cachedMediaLibraryMembershipQueries
                    .selectAllMediaIds(serverId.value, userId.value)
                    .executeAsList(),
                "[$label] B must persist fresh membership rows after clear",
            )
            assertEquals(
                (freshDate - 1.seconds).toEpochMilliseconds(),
                fixture.cache.cachedMediaSyncWatermarkQueries
                    .selectByScope(serverId.value, userId.value)
                    .executeAsOneOrNull()
                    ?.watermark_epoch_ms,
                "[$label] B must persist fresh sync watermark after clear",
            )
            assertEquals(listOf(false, true), readiness, "[$label] B must publish membership readiness")
            assertTrue(membership.isMembershipProjectionInitialized(scope), "[$label] Projection must be initialized after B commits")

            // 5. No raw token or epoch object may appear in logs or CacheIdentity.toString().
            logger.entries.forEach { entry ->
                assertFalse(entry.message.contains(sameToken), "[$label] Log message must not expose token")
                assertFalse(entry.message.contains("WriteEpoch("), "[$label] Log message must not expose WriteEpoch")
                assertFalse(entry.message.contains("ReadGeneration("), "[$label] Log message must not expose ReadGeneration")
                entry.context?.extras?.forEach { (k, v) ->
                    assertFalse(k.contains(sameToken) || v.contains(sameToken), "[$label] Log extra must not expose token: $k=$v")
                    assertFalse(v.contains("WriteEpoch(") || v.contains("ReadGeneration("), "[$label] Log extra must not expose epoch: $k=$v")
                }
            }
            coordinatorEvents.forEach { event ->
                val text = event.identity.toString()
                assertFalse(text.contains(sameToken), "[$label] CacheIdentity.toString() must not expose token: $text")
                assertFalse(text.contains("ReadGeneration("), "[$label] CacheIdentity.toString() must not expose ReadGeneration: $text")
                assertFalse(text.contains("java.lang.Object@"), "[$label] CacheIdentity.toString() must not expose epoch object hash: $text")
            }
            readyJob.cancel()
        }
    }

    @Test
    fun membershipSyncCoordinatorExitRacePreventsDuplicateProducerAndStaleOverwrite() = runTest {
        val otherServerId = ServerId("server-other")
        val initialItem = mediaItem("member-initial", "Initial Member")
        val bItem = mediaItem("member-b", "B Member")
        val cItem = mediaItem("member-c-newer", "C Newer Member")
        val initialDate = Instant.parse("2026-08-30T07:00:00Z")
        val bDate = Instant.parse("2026-08-30T08:00:00Z")
        val cDate = Instant.parse("2026-08-30T09:00:00Z")

        val aEntered = CompletableDeferred<Unit>()
        val releaseA = CompletableDeferred<Unit>()
        val bEntered = CompletableDeferred<Unit>()
        val releaseB = CompletableDeferred<Unit>()
        val dCommitEntered = CompletableDeferred<Unit>()
        val releaseDCommit = CompletableDeferred<Unit>()
        var armNextSessionRead = false
        var watchHistoryCalls = 0
        var favoritesCalls = 0
        val coordinatorEvents = mutableListOf<CacheCoordinationEvent>()
        val coordinator = CacheInFlightCoordinator { coordinatorEvents += it }

        val settingsStore = object : MemorySettingsStore() {
            override suspend fun readString(key: String): String? {
                if (armNextSessionRead && key == "emby.servers") {
                    armNextSessionRead = false
                    dCommitEntered.complete(Unit)
                    releaseDCommit.await()
                }
                return super.readString(key)
            }
        }
        val base = CountingMediaDatasource(libraryItems = listOf(library("lib-other", "Other Lib")))
        val datasource = object : MediaDatasource by base {
            override suspend fun libraries(
                session: DatasourceAuthSession,
                query: LibraryQuery,
            ): DatasourceResult<List<LibrarySummary>> {
                val result = base.libraries(session, query)
                if (session.serverId == otherServerId) {
                    armNextSessionRead = true
                }
                return result
            }

            override suspend fun watchHistory(
                session: DatasourceAuthSession,
                query: MediaQuery,
            ): DatasourceResult<PagedResult<MediaItem>> {
                val attempt = ++watchHistoryCalls
                return when (attempt) {
                    1 -> {
                        aEntered.complete(Unit)
                        releaseA.await()
                        DatasourceResult.Success(
                            PagedResult(listOf(initialItem), totalRecordCount = 1),
                            serverDate = initialDate,
                        )
                    }
                    2 -> {
                        bEntered.complete(Unit)
                        releaseB.await()
                        DatasourceResult.Success(
                            PagedResult(listOf(bItem), totalRecordCount = 1),
                            serverDate = bDate,
                        )
                    }
                    else -> {
                        DatasourceResult.Success(
                            PagedResult(listOf(cItem), totalRecordCount = 1),
                            serverDate = cDate,
                        )
                    }
                }
            }

            override suspend fun favorites(
                session: DatasourceAuthSession,
                query: MediaQuery,
            ): DatasourceResult<PagedResult<SearchResult>> {
                val attempt = ++favoritesCalls
                val (item, date) = when (attempt) {
                    1 -> initialItem to initialDate
                    2 -> bItem to bDate
                    else -> cItem to cDate
                }
                return DatasourceResult.Success(
                    PagedResult(listOf(SearchResult.Media(item)), totalRecordCount = 1),
                    serverDate = date,
                )
            }
        }

        val fixture = fixture(
            datasource = datasource,
            withSession = false,
            settingsStore = settingsStore,
            inFlightCoordinator = coordinator,
        )
        // Store two server sessions so D on otherServerId can hold its own identity state.mutex inside commitIfCurrent.
        fixture.settingsStore.writeString(
            "emby.servers",
            """{"servers":[{"id":"${serverId.value}","name":"Primary","type":"Emby","baseUrl":"https://one.test","session":{"sessionId":"s1","userId":"${userId.value}","userName":"One"}},{"id":"${otherServerId.value}","name":"Other","type":"Emby","baseUrl":"https://other.test","session":{"sessionId":"s2","userId":"${userId.value}","userName":"Two"}}]}""",
        )
        fixture.tokenStore.write(RealServerRepository.tokenKey(serverId), "primary-token")
        fixture.tokenStore.write(RealServerRepository.tokenKey(otherServerId), "other-token")

        // 1. A occupies membership key K and suspends in watchHistory; D on otherServerId suspends inside commitIfCurrent holding state_X.mutex.
        val syncA = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            fixture.repository.synchronizeLibraryMembership(serverId)
        }
        aEntered.await()

        val taskD = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            fixture.repository.libraries(LibraryQuery(otherServerId, cachePolicy = CachePolicy.ForceRefresh))
        }
        dCommitEntered.await()

        // 2. invalidateServer(otherServerId) holds registryMutex waiting on state_X.mutex; B on K queues on registryMutex.
        val invOther = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            coordinator.invalidateServer(otherServerId.value)
        }
        val syncB = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            fixture.repository.synchronizeLibraryMembership(serverId)
        }
        testScheduler.runCurrent()

        // 3. Release A so A commits and queues on registryMutex in finally BEHIND B, then release D so B enters watchHistory and A exits.
        releaseA.complete(Unit)
        testScheduler.runCurrent()
        releaseDCommit.complete(Unit)
        bEntered.await()
        assertSuccess(syncA.await())
        taskD.await()
        invOther.await()
        testScheduler.runCurrent()

        // 4. While B is still suspended in watchHistory, start C for the exact same session and write epoch.
        val syncC = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            fixture.repository.synchronizeLibraryMembership(serverId)
        }
        testScheduler.runCurrent()

        // C must join B rather than launching a second concurrent producer that commits ahead of B.
        assertFalse(syncC.isCompleted, "C must join in-flight B instead of starting an independent producer")
        assertEquals(2, watchHistoryCalls, "Only A and B should have called watchHistory; C must coalesce with B")

        // Release B and verify single commit with no reverse overwrite of members or watermark.
        releaseB.complete(Unit)
        assertSuccess(syncB.await())
        assertSuccess(syncC.await())

        assertEquals(2, watchHistoryCalls, "B and C must share a single watchHistory fetch")
        assertEquals(2, favoritesCalls, "B and C must share a single favorites fetch")
        assertEquals(
            listOf(bItem.ref.mediaId.value),
            fixture.cache.cachedMediaLibraryMembershipQueries
                .selectAllMediaIds(serverId.value, userId.value)
                .executeAsList(),
            "Persisted membership rows must match B's single authoritative commit with no stale overwrite",
        )
        assertEquals(
            (bDate - 1.seconds).toEpochMilliseconds(),
            fixture.cache.cachedMediaSyncWatermarkQueries
                .selectByScope(serverId.value, userId.value)
                .executeAsOneOrNull()
                ?.watermark_epoch_ms,
            "Persisted watermark must match B's single authoritative commit with no stale overwrite",
        )
        val membershipEvents = coordinatorEvents.filter { it.identity.cacheKey.startsWith("membership:") }
        assertTrue(
            membershipEvents.any { it.coordination == LogContext.CACHE_COORDINATION_JOINED },
            "C must be recorded as joined to B: $membershipEvents",
        )

        // 5. Verify registration was reclaimed after B and C exited (a fresh sync starts at generation 1).
        val eventsBeforeFresh = coordinatorEvents.size
        assertSuccess(fixture.repository.synchronizeLibraryMembership(serverId))
        val freshEvent = coordinatorEvents.drop(eventsBeforeFresh).first { it.identity.cacheKey.startsWith("membership:") }
        assertEquals(1L, freshEvent.generation, "Reclaimed membership IdentityState must restart at generation 1")
    }
    @Test
    fun cacheOnlyMissesNeverCallDatasource() = runTest {
        val datasource = CountingMediaDatasource()
        val fixture = fixture(datasource = datasource, withSession = true)

        assertIs<DomainError.NotFound>(assertFailure(fixture.repository.libraries(LibraryQuery(serverId, cachePolicy = CachePolicy.CacheOnly))))
        // P7.1：latest 随旧 suspend 读退役，CacheOnly Miss 零网络的守卫由 libraries/browse/genres 三端点承担。
        assertIs<DomainError.NotFound>(assertFailure(fixture.repository.browseOnce(MediaQuery(serverId, cachePolicy = CachePolicy.CacheOnly))))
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
    fun storageFailureIsNotMappedToRetryableExternalFailure() = runTest {
        val storageFailure = IllegalArgumentException("corrupt local state")
        val settingsStore = object : MemorySettingsStore() {
            override suspend fun readString(key: String): String? = throw storageFailure
        }
        val fixture = fixture(settingsStore = settingsStore)

        val error = assertIs<DomainError.StorageFailure>(
            assertFailure(fixture.repository.libraries(LibraryQuery(serverId))),
        )

        assertEquals("corrupt local state", error.cause)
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
    fun genresFlowDistinguishesNeverLoadedFromLoadedEmptyAndEmitsAfterCacheWrite() = runTest {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val base = CountingMediaDatasource()
        val datasource = object : MediaDatasource by base {
            override suspend fun genres(
                session: DatasourceAuthSession,
                query: GenreQuery,
            ): DatasourceResult<List<Genre>> {
                entered.complete(Unit)
                release.await()
                return DatasourceResult.Success(emptyList())
            }
        }
        val fixture = fixture(datasource = datasource, withSession = true, clock = { 1_000L })
        val emissions = mutableListOf<Resource<List<Genre>>>()

        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observeGenres(GenreQuery(serverId, libraryId)).collect { emissions += it }
        }
        testScheduler.runCurrent()

        assertTrue(entered.isCompleted, "A never-loaded reactive read must start the server load")
        val neverLoaded = emissions.first()
        assertEquals(null, neverLoaded.value)
        assertEquals(Resource.Origin.None, neverLoaded.origin)
        assertEquals(null, neverLoaded.lastLoadedAt)
        assertTrue(neverLoaded.isRevalidating)

        release.complete(Unit)
        testScheduler.advanceUntilIdle()

        assertTrue(emissions.size >= 2, "The cache transaction must invalidate and re-emit the subscribed query")
        val loadedEmpty = emissions.last()
        assertEquals(emptyList(), loadedEmpty.value)
        assertEquals(Resource.Origin.Cache, loadedEmpty.origin)
        assertEquals(Instant.fromEpochMilliseconds(1_000L), loadedEmpty.lastLoadedAt)
        assertFalse(loadedEmpty.isRevalidating)
        assertEquals(null, loadedEmpty.lastFailure)
    }

    @Test
    fun genresFlowJoiningExistingSuspendRefreshReachesTerminalResource() = runTest {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val expected = listOf(genre("genre-1", "Shared"))
        val base = CountingMediaDatasource()
        val datasource = object : MediaDatasource by base {
            override suspend fun genres(
                session: DatasourceAuthSession,
                query: GenreQuery,
            ): DatasourceResult<List<Genre>> {
                entered.complete(Unit)
                release.await()
                return DatasourceResult.Success(expected)
            }
        }
        val fixture = fixture(datasource = datasource, withSession = true)
        val suspendRead = async { fixture.repository.genres(GenreQuery(serverId, libraryId)) }
        entered.await()
        val emissions = mutableListOf<Resource<List<Genre>>>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observeGenres(GenreQuery(serverId, libraryId)).collect { emissions += it }
        }
        testScheduler.runCurrent()

        release.complete(Unit)
        assertEquals(expected, assertSuccess(suspendRead.await()))
        testScheduler.advanceUntilIdle()

        val terminal = emissions.last()
        assertEquals(expected, terminal.value)
        assertFalse(terminal.isRevalidating)
        assertEquals(null, terminal.lastFailure)
    }

    @Test
    fun genresFlowKeepsCachedContentWhenRevalidationFails() = runTest {
        var now = 0L
        val cached = genre("genre-1", "Cached")
        val datasource = CountingMediaDatasource(genreItems = listOf(cached))
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            clock = { now },
            cacheMaxAgeMs = 1L,
        )
        assertEquals(listOf(cached), assertSuccess(fixture.repository.genres(GenreQuery(serverId, libraryId))))

        now = 2L
        datasource.genreFailure = DatasourceError.NetworkFailure("offline")
        val emissions = mutableListOf<Resource<List<Genre>>>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observeGenres(GenreQuery(serverId, libraryId)).collect { emissions += it }
        }
        testScheduler.advanceUntilIdle()

        assertTrue(emissions.any { it.value == listOf(cached) && it.isRevalidating })
        val failed = emissions.last()
        assertEquals(listOf(cached), failed.value)
        assertEquals(Resource.Origin.Cache, failed.origin)
        assertFalse(failed.isRevalidating)
        assertIs<DomainError.NetworkFailure>(failed.lastFailure)

        val emissionCount = emissions.size
        fixture.cache.cachedMediaImageQueries.insertOrReplace(
            server_id = serverId.value,
            user_id = userId.value,
            owner_kind = "Media",
            owner_id = "unrelated-media",
            source_key = "unrelated-source",
            source_kind = "Browse",
            url = "unrelated-url",
            full_size_url = null,
            kind = MediaImageKind.Primary.name,
            cached_at_epoch_ms = now,
        )
        testScheduler.runCurrent()

        assertEquals(emissionCount, emissions.size, "Unrelated table invalidation must not re-emit the same Resource")
        assertIs<DomainError.NetworkFailure>(emissions.last().lastFailure)
    }

    @Test
    fun genresFlowReadsContentImagesAndMetadataWithOneSelect() = runTest {
        val expected = genre(
            "genre-1",
            "Action",
            images = listOf(MediaImage("primary", "full", MediaImageKind.Primary)),
        )
        val recorder = SqlStatementRecorder()
        val datasource = CountingMediaDatasource(genreItems = listOf(expected))
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            statementRecorder = recorder,
        )
        assertSuccess(fixture.repository.genres(GenreQuery(serverId, libraryId)))
        recorder.reset()

        val resource = fixture.repository.observeGenres(
            GenreQuery(serverId, libraryId, CachePolicy.CacheOnly),
        ).first()

        assertEquals(listOf(expected), resource.value)
        val selects = recorder.statements.filter { it.isQuery }
        assertEquals(1, selects.size)
        val sql = selects.single().sql
        assertTrue("CacheMetadata" in sql)
        assertTrue("CachedGenre" in sql)
        assertTrue("CachedMediaImage" in sql)
    }

    @Test
    fun cacheOnlyGenresFlowRecoversWhenTheSnapshotIsWrittenLater() = runTest {
        val expected = genre("genre-1", "Later")
        val fixture = fixture(
            datasource = CountingMediaDatasource(genreItems = listOf(expected)),
            withSession = true,
            clock = { 1_000L },
        )
        val emissions = mutableListOf<Resource<List<Genre>>>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observeGenres(
                GenreQuery(serverId, libraryId, CachePolicy.CacheOnly),
            ).collect { emissions += it }
        }
        testScheduler.runCurrent()
        assertIs<DomainError.NotFound>(emissions.last().lastFailure)

        assertEquals(
            listOf(expected),
            assertSuccess(
                fixture.repository.genres(
                    GenreQuery(serverId, libraryId, CachePolicy.ForceRefresh),
                ),
            ),
        )
        testScheduler.advanceUntilIdle()

        val recovered = emissions.last()
        assertEquals(listOf(expected), recovered.value)
        assertEquals(null, recovered.lastFailure)
    }

    @Test
    fun browseFlowDistinguishesNeverLoadedFromLoadedEmptyAndEmitsAfterCacheWrite() = runTest {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val base = CountingMediaDatasource()
        val datasource = object : MediaDatasource by base {
            override suspend fun browse(
                session: DatasourceAuthSession,
                query: MediaQuery,
            ): DatasourceResult<PagedResult<MediaItem>> {
                entered.complete(Unit)
                release.await()
                return DatasourceResult.Success(PagedResult(emptyList()))
            }
        }
        val fixture = fixture(datasource = datasource, withSession = true, clock = { 1_000L })
        val emissions = mutableListOf<Resource<List<MediaItem>>>()

        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observeBrowse(MediaQuery(serverId)).collect { emissions += it }
        }
        testScheduler.runCurrent()

        assertTrue(entered.isCompleted, "A never-loaded reactive read must start the server load")
        val neverLoaded = emissions.first()
        assertEquals(null, neverLoaded.value)
        assertEquals(Resource.Origin.None, neverLoaded.origin)
        assertEquals(null, neverLoaded.lastLoadedAt)
        assertTrue(neverLoaded.isRevalidating)

        release.complete(Unit)
        testScheduler.advanceUntilIdle()

        assertTrue(emissions.size >= 2, "The cache transaction must invalidate and re-emit the subscribed query")
        val loadedEmpty = emissions.last()
        assertEquals(emptyList(), loadedEmpty.value)
        assertEquals(Resource.Origin.Cache, loadedEmpty.origin)
        assertEquals(Instant.fromEpochMilliseconds(1_000L), loadedEmpty.lastLoadedAt)
        assertFalse(loadedEmpty.isRevalidating)
        assertEquals(null, loadedEmpty.lastFailure)
    }

    @Test
    fun watchHistoryFlowDistinguishesNeverLoadedFromLoadedEmptyAndEmitsAfterCacheWrite() = runTest {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val base = CountingMediaDatasource()
        val datasource = object : MediaDatasource by base {
            override suspend fun watchHistory(
                session: DatasourceAuthSession,
                query: MediaQuery,
            ): DatasourceResult<PagedResult<MediaItem>> {
                entered.complete(Unit)
                release.await()
                return DatasourceResult.Success(PagedResult(emptyList()))
            }
        }
        val fixture = fixture(datasource = datasource, withSession = true, clock = { 1_000L })
        val emissions = mutableListOf<Resource<List<MediaItem>>>()

        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observeWatchHistory(MediaQuery(serverId)).collect { emissions += it }
        }
        testScheduler.runCurrent()

        assertTrue(entered.isCompleted)
        assertEquals(null, emissions.first().value)
        assertTrue(emissions.first().isRevalidating)

        release.complete(Unit)
        testScheduler.advanceUntilIdle()

        val loadedEmpty = emissions.last()
        assertEquals(emptyList(), loadedEmpty.value)
        assertEquals(Instant.fromEpochMilliseconds(1_000L), loadedEmpty.lastLoadedAt)
        assertFalse(loadedEmpty.isRevalidating)
        assertEquals(null, loadedEmpty.lastFailure)
    }

    @Test
    fun favoritesFlowEmitsMediaResultsAfterCacheWrite() = runTest {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val expected = mediaItem("favorite-1", "Favorite").copy(isFavorite = true)
        val base = CountingMediaDatasource()
        val datasource = object : MediaDatasource by base {
            override suspend fun favorites(
                session: DatasourceAuthSession,
                query: MediaQuery,
            ): DatasourceResult<PagedResult<SearchResult>> {
                entered.complete(Unit)
                release.await()
                return DatasourceResult.Success(PagedResult(listOf(SearchResult.Media(expected))))
            }
        }
        val fixture = fixture(datasource = datasource, withSession = true, clock = { 1_000L })
        val emissions = mutableListOf<Resource<List<SearchResult>>>()

        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observeFavorites(MediaQuery(serverId)).collect { emissions += it }
        }
        testScheduler.runCurrent()

        assertTrue(entered.isCompleted)
        assertTrue(emissions.first().isRevalidating)

        release.complete(Unit)
        testScheduler.advanceUntilIdle()

        val loaded = emissions.last()
        assertEquals(listOf(SearchResult.Media(expected)), loaded.value)
        assertEquals(Instant.fromEpochMilliseconds(1_000L), loaded.lastLoadedAt)
        assertFalse(loaded.isRevalidating)
        assertEquals(null, loaded.lastFailure)
    }

    @Test
    fun favoritesFlowEmitsPeopleResultsAfterCacheWrite() = runTest {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val person = PersonSearchItem(
            ref = PersonRef(serverId, PersonId("person-1"), "Favorite Actor"),
            name = "Favorite Actor",
            overview = "Reactive person cache",
            images = listOf(MediaImage("person-primary", kind = MediaImageKind.Primary)),
        )
        val base = CountingMediaDatasource()
        val datasource = object : MediaDatasource by base {
            override suspend fun favorites(
                session: DatasourceAuthSession,
                query: MediaQuery,
            ): DatasourceResult<PagedResult<SearchResult>> {
                entered.complete(Unit)
                release.await()
                return DatasourceResult.Success(PagedResult(listOf(SearchResult.Person(person))))
            }
        }
        val fixture = fixture(datasource = datasource, withSession = true, clock = { 1_000L })
        val emissions = mutableListOf<Resource<List<SearchResult>>>()

        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observeFavorites(
                MediaQuery(serverId, favoritePeople = true),
            ).collect { emissions += it }
        }
        testScheduler.runCurrent()

        assertTrue(entered.isCompleted)
        assertTrue(emissions.first().isRevalidating)

        release.complete(Unit)
        testScheduler.advanceUntilIdle()

        val loaded = emissions.last()
        assertEquals(listOf(SearchResult.Person(person)), loaded.value)
        assertEquals(Instant.fromEpochMilliseconds(1_000L), loaded.lastLoadedAt)
        assertFalse(loaded.isRevalidating)
        assertEquals(null, loaded.lastFailure)
    }

    @Test
    fun librariesFlowDistinguishesNeverLoadedFromLoadedEmptyAndEmitsAfterCacheWrite() = runTest {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val base = CountingMediaDatasource()
        val datasource = object : MediaDatasource by base {
            override suspend fun libraries(
                session: DatasourceAuthSession,
                query: LibraryQuery,
            ): DatasourceResult<List<LibrarySummary>> {
                entered.complete(Unit)
                release.await()
                return DatasourceResult.Success(emptyList())
            }
        }
        val fixture = fixture(datasource = datasource, withSession = true, clock = { 1_000L })
        val emissions = mutableListOf<Resource<List<LibrarySummary>>>()

        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observeLibraries(LibraryQuery(serverId)).collect { emissions += it }
        }
        testScheduler.runCurrent()

        assertTrue(entered.isCompleted)
        assertEquals(null, emissions.first().value)
        assertTrue(emissions.first().isRevalidating)

        release.complete(Unit)
        testScheduler.advanceUntilIdle()

        val loadedEmpty = emissions.last()
        assertEquals(emptyList(), loadedEmpty.value)
        assertEquals(Instant.fromEpochMilliseconds(1_000L), loadedEmpty.lastLoadedAt)
        assertFalse(loadedEmpty.isRevalidating)
        assertEquals(null, loadedEmpty.lastFailure)
    }

    @Test
    fun browseFlowKeepsCachedContentWhenRevalidationFails() = runTest {
        var now = 0L
        var fail = false
        val cached = mediaItem("media-1", "Cached").copy(isFavorite = true)
        val base = CountingMediaDatasource(browseItems = listOf(cached))
        val datasource = object : MediaDatasource by base {
            override suspend fun browse(
                session: DatasourceAuthSession,
                query: MediaQuery,
            ): DatasourceResult<PagedResult<MediaItem>> = if (fail) {
                DatasourceResult.Failure(DatasourceError.NetworkFailure("offline"))
            } else {
                base.browse(session, query)
            }
        }
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            clock = { now },
            cacheMaxAgeMs = 1L,
        )
        assertEquals(listOf(cached), assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId))))

        now = 2L
        fail = true
        val emissions = mutableListOf<Resource<List<MediaItem>>>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observeBrowse(MediaQuery(serverId)).collect { emissions += it }
        }
        testScheduler.advanceUntilIdle()

        assertTrue(emissions.any { it.value == listOf(cached) && it.isRevalidating })
        val failed = emissions.last()
        assertEquals(listOf(cached), failed.value)
        assertEquals(Resource.Origin.Cache, failed.origin)
        assertFalse(failed.isRevalidating)
        assertIs<DomainError.NetworkFailure>(failed.lastFailure)
    }

    @Test
    fun browseNotificationControlMeasuresReadsAndPreservesImageAndUserUpdates() = runTest {
        val expected = mediaItem(
            "media-1", "Cached", images = listOf(MediaImage("primary", "full", MediaImageKind.Primary)),
        ).copy(isFavorite = true)
        val recorder = SqlStatementRecorder()
        val fixture = fixture(
            datasource = CountingMediaDatasource(browseItems = listOf(expected)),
            withSession = true,
            statementRecorder = recorder,
        )
        assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId)))
        val resources = mutableListOf<Resource<List<MediaItem>>>()
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observeBrowse(MediaQuery(serverId, cachePolicy = CachePolicy.CacheOnly))
                .collect { resources += it }
        }
        try {
            testScheduler.runCurrent()
            assertEquals(listOf(expected), resources.last().value)
            val beforeUnchangedNotification = resources.size
            recorder.reset()
            // A table notification with an unchanged projection models the read cost of an
            // unrelated write. It deliberately does not claim to replay the startup symptom.
            fixture.driver.notifyListeners("CachedMediaImage")
            testScheduler.runCurrent()
            val unchangedSelects = recorder.statements.count { it.isQuery }
            assertEquals(beforeUnchangedNotification, resources.size)

            recorder.reset()
            fixture.driver.execute(null,
                "UPDATE CachedMediaImage SET url = 'changed-primary', full_size_url = 'changed-full' WHERE owner_kind = 'Media' AND owner_id = 'media-1'",
                0)
            fixture.driver.notifyListeners("CachedMediaImage")
            testScheduler.runCurrent()
            val imageSelects = recorder.statements.count { it.isQuery }
            assertEquals("changed-primary", resources.last().value!!.single().images.single().url)
            assertEquals("changed-full", resources.last().value!!.single().images.single().fullSizeUrl)
            assertEquals(beforeUnchangedNotification + 1, resources.size)

            recorder.reset()
            fixture.driver.execute(null, "UPDATE CachedMediaUserState SET is_favorite = 0 WHERE media_id = 'media-1'", 0)
            fixture.driver.notifyListeners("CachedMediaUserState")
            testScheduler.runCurrent()
            val userSelects = recorder.statements.count { it.isQuery }
            assertFalse(resources.last().value!!.single().isFavorite)
            assertEquals("changed-primary", resources.last().value!!.single().images.single().url)
            assertEquals(beforeUnchangedNotification + 2, resources.size)
            // Observations, not a new query budget or an assertion locking in redundant reads.
            println("STARTUP_CACHE_NOTIFICATION_CONTROL unchanged_selects=$unchangedSelects image_change_selects=$imageSelects user_change_selects=$userSelects")
        } finally {
            collector.cancel()
            collector.join()
            fixture.driver.close()
        }
    }

    @Test
    fun browseFlowReadsFreshnessAndAllProjectionTablesWithoutMetadataPointQuery() = runTest {
        val expected = mediaItem(
            "media-1",
            "Cached",
            images = listOf(MediaImage("primary", "full", MediaImageKind.Primary)),
        ).copy(isFavorite = true)
        val recorder = SqlStatementRecorder()
        val fixture = fixture(
            datasource = CountingMediaDatasource(browseItems = listOf(expected)),
            withSession = true,
            statementRecorder = recorder,
        )
        assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId)))
        recorder.reset()

        val resource = fixture.repository.observeBrowse(
            MediaQuery(serverId, cachePolicy = CachePolicy.CacheOnly),
        ).first()

        assertEquals(listOf(expected), resource.value)
        val selects = recorder.statements.filter { it.isQuery }
        assertEquals(3, selects.size, "Reuse the item row already joined by the snapshot query")
        val snapshotSql = selects.first().sql
        assertTrue("CacheMetadata" in snapshotSql)
        assertTrue("CachedQueryResult" in snapshotSql)
        assertTrue("CachedMediaItem" in snapshotSql)
        assertTrue("CachedMediaUserState" in snapshotSql)
        assertTrue("CachedMediaImage" in snapshotSql)
        assertTrue(selects.any { "PendingOperation" in it.sql && "LEFT JOIN" in it.sql })
        assertEquals(1, selects.count { "CacheMetadata" in it.sql })
        assertFalse(selects.any { "SELECT * FROM CachedMediaItem WHERE" in it.sql })
    }

    @Test
    fun browseSnapshotJoinPreservesAllItemFieldsNullsAndServerOrder() = runTest {
        val episode = mediaItem("episode", "Episode").copy(
            type = MediaType.Episode,
            overview = "Overview",
            runtime = 3300.seconds,
            productionYear = 2001,
            productionEndYear = 2003,
            episodeCount = 12,
            communityRating = 8.25,
            genres = listOf("Drama,Adventure", "Science Fiction"),
            contentRating = "PG",
            tags = listOf("First,Second", "Third"),
            seriesRef = MediaRef(serverId, MediaId("series")),
            seriesTitle = "Series",
            seasonNumber = 1,
            episodeNumber = 2,
            images = listOf(MediaImage("episode-primary", "episode-full", MediaImageKind.Primary)),
            isFavorite = true,
        )
        val movie = mediaItem("movie", "Movie").copy(
            libraryId = null, overview = null, runtime = null, productionYear = null,
            productionEndYear = null, episodeCount = null, communityRating = null,
            genres = emptyList(), contentRating = null, tags = emptyList(),
            seriesRef = null, seriesTitle = null, seasonNumber = null, episodeNumber = null,
            images = emptyList(), isFavorite = false,
        )
        val expected = listOf(episode, movie)
        val fixture = fixture(datasource = CountingMediaDatasource(browseItems = expected), withSession = true)
        assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId)))
        assertEquals(expected, fixture.repository.observeBrowse(
            MediaQuery(serverId, cachePolicy = CachePolicy.CacheOnly),
        ).first().value)
    }

    @Test
    fun cacheOnlyBrowseFlowRecoversWhenTheSnapshotIsWrittenLater() = runTest {
        val expected = mediaItem("media-1", "Later").copy(isFavorite = true)
        val fixture = fixture(
            datasource = CountingMediaDatasource(browseItems = listOf(expected)),
            withSession = true,
            clock = { 1_000L },
        )
        val emissions = mutableListOf<Resource<List<MediaItem>>>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observeBrowse(
                MediaQuery(serverId, cachePolicy = CachePolicy.CacheOnly),
            ).collect { emissions += it }
        }
        testScheduler.runCurrent()

        assertIs<DomainError.NotFound>(emissions.last().lastFailure)

        assertEquals(
            listOf(expected),
            assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId, cachePolicy = CachePolicy.ForceRefresh))),
        )
        testScheduler.advanceUntilIdle()

        val recovered = emissions.last()
        assertEquals(listOf(expected), recovered.value)
        assertEquals(null, recovered.lastFailure)
        assertFalse(recovered.isRevalidating)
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
        // 两个线程共用内存 JDBC 连接会触发表锁。这里要覆盖实际桌面驱动的事务与读回交错。
        val directory = createTempDirectory("concurrent-browse").toFile()
        val driver = createDesktopCacheDriver(directory.absolutePath, RecordingAppLogger())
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
                initializedDriver = driver,
            )
            val firstQuery = MediaQuery(
                serverId = serverId,
                libraryId = LibraryId("library-1"),
                mediaTypes = setOf(MediaType.Movie),
                cachePolicy = CachePolicy.ForceRefresh,
            )
            val secondQuery = firstQuery.copy(libraryId = LibraryId("library-2"))

            val first = async { fixture.repository.browseOnce(firstQuery) }
            val second = async { fixture.repository.browseOnce(secondQuery) }
            bothEntered.await()
            release.complete(Unit)

            val results = listOf(first.await(), second.await())
            assertEquals(2, enteredCount.get())
            val failures = results.filterIsInstance<DomainResult.Failure>()
            assertTrue(
                failures.isEmpty(),
                failures.joinToString { failure ->
                    when (val error = failure.error) {
                        is DomainError.StorageFailure -> "${error.message} cause=${error.cause}"
                        is DomainError.ExternalFailure -> "${error.message} cause=${error.cause}"
                        else -> error.message
                    }
                },
            )
            results.forEach { result -> assertEquals(expected, assertSuccess(result)) }
        } finally {
            executor.shutdown()
            driver.close()
            directory.deleteRecursively()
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
    fun browseQueryDimensionsKeepIndependentSnapshots() = runTest {
        // P7.1：由 latestQueryDimensionsKeepIndependentSnapshots 迁移——latest 退役，同一
        // 「不同查询维度 ⇒ 不同快照键」属性改由 browse 载具守住（browseCacheKey 与原
        // latestCacheKey 维度结构相同：libraryId/genreId/mediaTypes/recursive/sort/page/favoritePeople）。
        // handler 不做维度过滤，与原 latest 替身「latestItems 原样返回」同构——本测试只关心键的
        // 分裂，不关心替身的过滤语义。
        var currentItems: List<MediaItem> = emptyList()
        val datasource = CountingMediaDatasource(
            browseQueryHandler = { _ -> DatasourceResult.Success(PagedResult(currentItems)) },
        )
        val fixture = fixture(datasource = datasource, withSession = true)
        val baseQuery = MediaQuery(serverId)
        val variants = listOf(
            baseQuery.copy(libraryId = libraryId),
            baseQuery.copy(genreId = GenreId("genre-1")),
            baseQuery.copy(genreName = "Action"),
            baseQuery.copy(tagId = TagId("tag-1")),
            baseQuery.copy(recursive = true),
            baseQuery.copy(mediaTypes = setOf(MediaType.Series)),
            baseQuery.copy(sort = MediaSort(MediaSortField.ReleaseDate, SortDirection.Descending)),
            baseQuery.copy(page = PageRequest(offset = 10, limit = 20)),
            baseQuery.copy(favoritePeople = true),
        )

        currentItems = listOf(mediaItem("base", "Base"))
        assertEquals("Base", assertSuccess(fixture.repository.browseOnce(baseQuery)).single().title)

        variants.forEachIndexed { index, query ->
            assertIs<DomainError.NotFound>(
                assertFailure(fixture.repository.browseOnce(query.copy(cachePolicy = CachePolicy.CacheOnly))),
            )
            currentItems = listOf(mediaItem("variant-$index", "Variant $index"))
            assertEquals("Variant $index", assertSuccess(fixture.repository.browseOnce(query)).single().title)
        }

        assertEquals(
            "Base",
            assertSuccess(fixture.repository.browseOnce(baseQuery.copy(cachePolicy = CachePolicy.CacheOnly))).single().title,
        )
        assertEquals(variants.size + 1, datasource.browseCalls)
    }

    @Test
    fun browseCacheKeyNormalizesBlankGenreNameAndEscapesColonsAndPercent() {
        val scope = CacheScope(serverId, userId)
        val baseQuery = MediaQuery(serverId)
        val baseKey = baseQuery.browseCacheKey(scope)

        assertTrue(baseKey.startsWith("browse:v9:"))
        assertEquals(baseKey, baseQuery.copy(genreName = "").browseCacheKey(scope))
        assertEquals(baseKey, baseQuery.copy(genreName = "   \t ").browseCacheKey(scope))

        val colonGenreKey = baseQuery.copy(genreName = "Sci:Fi").browseCacheKey(scope)
        val splitGenreAndTagKey = baseQuery.copy(genreName = "Sci", tagId = TagId("Fi")).browseCacheKey(scope)
        val percentEncodedGenreKey = baseQuery.copy(genreName = "Sci%3AFi").browseCacheKey(scope)

        assertNotEquals(colonGenreKey, splitGenreAndTagKey)
        assertNotEquals(colonGenreKey, percentEncodedGenreKey)
        assertEquals(baseKey.split(':').size, colonGenreKey.split(':').size)
        assertEquals(colonGenreKey.replaceFirst("browse:v9:", "browse:"), cacheFamilyKey(colonGenreKey))
        assertTrue(colonGenreKey.contains("Sci%3AFi"))
        assertTrue(percentEncodedGenreKey.contains("Sci%253AFi"))

        // 真实 v8（无尾部两段）与未设 genreName/tagId 的 v9 必须落到同一 family_key，
        // 而任一非空筛选组合保留独立 family_key，互不碰撞。
        val sampleScope = CacheScope(ServerId("s"), UserId("u"))
        val sampleQuery = MediaQuery(
            serverId = ServerId("s"),
            libraryId = LibraryId("lib"),
            mediaTypes = setOf(MediaType.Movie),
            recursive = true,
            page = PageRequest(offset = 0, limit = 20),
        )
        val legacyV8Key = "browse:v8:s:u:lib::Movie:true:::0:20:false"
        val unfilteredV9Key = "browse:v9:s:u:lib::Movie:true:::0:20:false::"
        assertEquals(legacyV8Key, sampleQuery.legacyBrowseV8CacheKey(sampleScope))
        assertEquals(unfilteredV9Key, sampleQuery.browseCacheKey(sampleScope))
        val legacyFamilyKey = cacheFamilyKey(legacyV8Key)
        assertEquals("browse:s:u:lib::Movie:true:::0:20:false", legacyFamilyKey)
        assertEquals(legacyFamilyKey, cacheFamilyKey(unfilteredV9Key))

        val genreOnlyFamily = cacheFamilyKey(sampleQuery.copy(genreName = "Action").browseCacheKey(sampleScope))
        val tagOnlyFamily = cacheFamilyKey(sampleQuery.copy(tagId = TagId("tag-1")).browseCacheKey(sampleScope))
        val genreAndTagFamily = cacheFamilyKey(
            sampleQuery.copy(genreName = "Action", tagId = TagId("tag-1")).browseCacheKey(sampleScope),
        )
        assertEquals(
            4,
            setOf(legacyFamilyKey, genreOnlyFamily, tagOnlyFamily, genreAndTagFamily).size,
        )
    }

    /** 构造升级前的真实 browse:v8 键（不含 v9 追加的 genreName 与 tagId 两段）。 */
    private fun MediaQuery.legacyBrowseV8CacheKey(scope: CacheScope): String = buildString {
        append("browse:v8:").append(scope.serverId.value).append(":").append(scope.userId.value)
        append(":").append(libraryId?.value.orEmpty())
        append(":").append(genreId?.value.orEmpty())
        append(":").append(mediaTypes.map { it.name }.sorted().joinToString(","))
        append(":").append(recursive?.toString().orEmpty())
        append(":").append(sort?.field?.name.orEmpty())
        append(":").append(sort?.direction?.name.orEmpty())
        append(":").append(page.offset)
        append(":").append(page.limit?.toString().orEmpty())
        append(":").append(favoritePeople)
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

        assertEquals(2, assertSuccess(fixture.repository.browseOnce(query)).size)

        val refreshed = original.copy(
            title = "Refreshed",
            images = listOf(MediaImage("primary-new", kind = MediaImageKind.Primary)),
        )
        datasource.browseItems = listOf(refreshed)
        assertEquals(
            listOf(refreshed),
            assertSuccess(fixture.repository.browseOnce(query.copy(cachePolicy = CachePolicy.ForceRefresh))),
        )
        assertEquals(
            listOf(refreshed),
            assertSuccess(fixture.repository.browseOnce(query.copy(cachePolicy = CachePolicy.CacheOnly))),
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
        // P7.1 换载具：原 latestQuery 改为 genreId 分裂维度的第二份 browse 快照（键不同、互不覆盖）。
        val browseQuery = MediaQuery(serverId, cachePolicy = CachePolicy.ForceRefresh)
        val secondaryQuery = MediaQuery(serverId, genreId = secondarySnapshotGenreId, cachePolicy = CachePolicy.ForceRefresh)

        assertEquals(listOf(shared), assertSuccess(fixture.repository.browseOnce(browseQuery)))

        datasource.secondaryBrowseItems = listOf(removed)
        assertEquals(listOf(removed), assertSuccess(fixture.repository.browseOnce(secondaryQuery)))

        datasource.secondaryBrowseItems = listOf(current)
        assertEquals(listOf(current), assertSuccess(fixture.repository.browseOnce(secondaryQuery)))

        assertEquals(2L, fixture.cache.cachedMediaItemQueries.countAll().executeAsOne())
        assertEquals(2L, fixture.cache.cachedMediaImageQueries.countAll().executeAsOne())
        assertEquals(
            listOf(shared),
            assertSuccess(fixture.repository.browseOnce(browseQuery.copy(cachePolicy = CachePolicy.CacheOnly))),
        )

        datasource.browseItems = emptyList()
        assertEquals(emptyList(), assertSuccess(fixture.repository.browseOnce(browseQuery)))

        assertEquals(1L, fixture.cache.cachedMediaItemQueries.countAll().executeAsOne())
        assertEquals(1L, fixture.cache.cachedMediaImageQueries.countAll().executeAsOne())
        assertEquals(
            listOf(current),
            assertSuccess(fixture.repository.browseOnce(secondaryQuery.copy(cachePolicy = CachePolicy.CacheOnly))),
        )
    }

    @Test
    fun listRefreshBatchesProjectionReadsAndUsesOneCanonicalWritePerItem() = runTest {
        val itemCount = 20
        val items = (1..itemCount).map { index -> mediaItem("batch-$index", "Batch $index") }
        val datasource = CountingMediaDatasource(browseItems = items)
        val statementRecorder = SqlStatementRecorder()
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            statementRecorder = statementRecorder,
        )
        statementRecorder.reset()

        assertEquals(
            items,
            assertSuccess(
                fixture.repository.browseOnce(MediaQuery(serverId, cachePolicy = CachePolicy.ForceRefresh)),
            ),
        )

        val contributionBatchReads = statementRecorder.statements.filter { statement ->
            statement.isQuery &&
                statement.parameters == itemCount + 2 &&
                statement.sql.contains("FROM CachedMediaItemContribution") &&
                statement.sql.contains("media_id IN")
        }
        val userStateBatchReads = statementRecorder.statements.filter { statement ->
            statement.isQuery &&
                statement.parameters == itemCount + 2 &&
                statement.sql.contains("FROM CachedMediaUserState") &&
                statement.sql.contains("media_id IN")
        }
        val canonicalWrites = statementRecorder.statements.filter { statement ->
            !statement.isQuery && statement.sql.trimStart().startsWith("INSERT OR REPLACE INTO CachedMediaItem (")
        }
        // P7.1（C 类，旧断言值 → 新断言值）：userState 批量读 1 → 3、总数公式 itemCount+2 → itemCount+4。
        // 差额来源（逐条 file:line）：
        //   ① 1 次：reprojectMediaRoots 的 selectByMediaIds（CachingMediaRepository.kt:3297-3299，
        //      写路径内部、两条路径共有——原断言计的就是它）；
        //   ② +1：Flow 刷新成功后的 readCached 重读（:688 `val reread = readCached(...)`，其
        //      readCachedItems 调 selectEffectiveUserStates——suspend ForceRefresh 直接返回 refresh
        //      结果，无此重读）；
        //   ③ +1：SQL 订阅在写事务失效后的重发射（observeCachedItems :1492-1500 的
        //      asFlow().mapToList().map { readCachedItems } —— suspend 路径无订阅）。
        // 每次读仍是单条 22 参数批量语句、规范写仍每条目一次——被测属性不变。
        assertEquals(1, contributionBatchReads.size)
        assertEquals(3, userStateBatchReads.size)
        assertEquals(itemCount, canonicalWrites.size)
        assertEquals(itemCount + 4, contributionBatchReads.size + userStateBatchReads.size + canonicalWrites.size)
        assertFalse(
            statementRecorder.statements.any { it.sql.contains("UPDATE CachedMediaItem SET") },
            "canonical projection must not write the same row twice",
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
            isFavorite = true,
        )
        val datasource = CountingMediaDatasource(browseItems = listOf(item))
        val fixture = fixture(datasource = datasource, withSession = true)
        val query = MediaQuery(serverId)

        assertEquals(listOf(item), assertSuccess(fixture.repository.browseOnce(query)))
        assertEquals(1, datasource.browseCalls)

        val cached = assertSuccess(fixture.repository.browseOnce(query.copy(cachePolicy = CachePolicy.CacheOnly)))
        assertEquals(1, datasource.browseCalls, "CacheOnly 不得再打网络")
        val restored = cached.single()
        assertEquals(listOf("Action", "Sci-Fi"), restored.genres)
        assertEquals("PG-13", restored.contentRating)
        assertEquals(listOf("space", "future"), restored.tags)
        assertEquals(8.5, restored.communityRating)
    }

    @Test
    fun membershipWatermarkUsesServerDateMinusOneSecondAndCommitsWithMembers() = runTest {
        // P5o.3 换载具：原测试经 metadata 全量枚举断言「成员由枚举提交、水位=serverDate-1s」。
        // 全量已移除，成员与两轴水位现由 user bootstrap 提交——改经 user 轴种入并断言同一
        // serverDate-1s 语义（user 轴的 serverDate 即 activityServerDate）。
        val serverDate = Instant.parse("2026-08-30T07:30:51Z")
        val item = mediaItem("membership-1", "Membership")
        val datasource = CountingMediaDatasource(
            watchHistoryItems = listOf(item),
            favoriteResults = listOf(SearchResult.Media(item)),
            activityServerDate = serverDate,
        )
        val fixture = fixture(datasource = datasource, withSession = true, clock = { 1_000L })

        assertSuccess(fixture.repository.synchronizeLibraryMembership(serverId))

        assertEquals(
            listOf("membership-1"),
            fixture.cache.cachedMediaLibraryMembershipQueries
                .selectAllMediaIds(serverId.value, userId.value)
                .executeAsList(),
        )
        assertEquals(
            serverDate.minus(1.seconds).toEpochMilliseconds(),
            fixture.cache.cachedMediaSyncWatermarkQueries
                .selectByScope(serverId.value, userId.value)
                .executeAsOne()
                .watermark_epoch_ms,
        )
    }
    @Test
    fun membershipFailureWithDateDoesNotAdvanceWatermark() = runTest {
        // P5p.2：失败注入点从 metadata 增量 browse 改为清单请求（watchHistory）；
        // 失败响应即便带 Date 也不得推进水位（ADR-0069 §3.2）。
        val base = CountingMediaDatasource()
        val datasource = object : MediaDatasource by base {
            override suspend fun watchHistory(session: DatasourceAuthSession, query: MediaQuery): DatasourceResult<PagedResult<MediaItem>> =
                DatasourceResult.Failure(
                    DatasourceError.ResponseFailure("list failed", 500),
                    serverDate = Instant.parse("2026-08-30T07:30:51Z"),
                )
        }
        val fixture = fixture(datasource = datasource, withSession = true)
        val before = MediaSyncWatermark(MembershipSyncWatermark(Instant.parse("2026-08-30T07:00:00Z")))
        MediaMembershipStore(fixture.cache).writeWatermark(serverId, userId, before)

        assertIs<DomainResult.Failure>(fixture.repository.synchronizeLibraryMembership(serverId))
        assertEquals(before, MediaMembershipStore(fixture.cache).watermark(serverId, userId))
    }

    @Test
    fun membershipWriteFailureWithDateDoesNotAdvanceWatermark() = runTest {
        // 「查询成功、带 Date，但落库失败」⇒ 水位不得前进（ADR-0069 §3.2）。
        // 失败点直接注入成员写语句；P5p.2 起清单必须非空（watchHistory 带回条目），
        // 否则空成员集不会触发 INSERT、注入点失效。
        val datasource = CountingMediaDatasource(
            watchHistoryItems = listOf(mediaItem("membership-write-fail", "Write fail")),
        )
        val recorder = SqlStatementRecorder(
            onExecute = { sql ->
                if (sql.contains("INSERT") && sql.contains("CachedMediaLibraryMembership")) {
                    throw IllegalStateException("membership write failed")
                }
            },
        )
        val fixture = fixture(datasource = datasource, withSession = true, statementRecorder = recorder)
        val before = MediaSyncWatermark(MembershipSyncWatermark(Instant.parse("2026-08-30T07:00:00Z")))
        MediaMembershipStore(fixture.cache).writeWatermark(serverId, userId, before)

        assertIs<DomainResult.Failure>(fixture.repository.synchronizeLibraryMembership(serverId))
        assertEquals(before, MediaMembershipStore(fixture.cache).watermark(serverId, userId))
    }

    @Test
    fun membershipSyncPreservesDatasourceErrorClassification() = runTest {
        // P5p.2：失败注入点从 metadata 增量 browse 改为清单请求（watchHistory），
        // 三类数据源错误经清单路径映射到同一 DomainError 分类。
        suspend fun verify(error: DatasourceError, expected: KClass<out DomainError>) {
            val base = CountingMediaDatasource()
            val datasource = object : MediaDatasource by base {
                override suspend fun watchHistory(session: DatasourceAuthSession, query: MediaQuery): DatasourceResult<PagedResult<MediaItem>> =
                    DatasourceResult.Failure(error)
            }
            val fixture = fixture(datasource = datasource, withSession = true)
            val failure = assertFailure(fixture.repository.synchronizeLibraryMembership(serverId))
            assertEquals(expected, failure::class)
        }

        verify(DatasourceError.ResponseFailure("server", 503), DomainError.ResponseFailure::class)
        verify(DatasourceError.NetworkFailure("offline"), DomainError.NetworkFailure::class)
        verify(DatasourceError.InvalidSession("expired"), DomainError.Unauthorized::class)
    }

    @Test
    fun offlineFavoriteAppearsInLocallyDerivedFavorites() = runTest {
        // P5o.3 换种数方式：经 user bootstrap（watchHistory）种入 item，断言不变。
        val item = mediaItem("offline-favorite", "Offline Favorite").copy(isFavorite = false)
        val datasource = CountingMediaDatasource(
            watchHistoryItems = listOf(item),
            activityServerDate = Instant.parse("2026-08-30T07:30:51Z"),
        )
        val fixture = fixture(datasource = datasource, withSession = true)
        assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId)))
        assertSuccess(fixture.repository.synchronizeLibraryMembership(serverId))
        fixture.pendingOperationStore.enqueue(
            PendingOperationInput("server-1", "user-1", item.ref.mediaId.value, PendingOperationKind.SetFavorite, "true"),
        )

        val favorites = assertSuccess(
            fixture.repository.favoritesOnce(
                MediaQuery(serverId, mediaTypes = setOf(MediaType.Movie), cachePolicy = CachePolicy.CacheOnly),
            ),
        )
        assertEquals(listOf(item.ref.mediaId.value), favorites.map { (it as SearchResult.Media).item.ref.mediaId.value })
    }

    /**
     * BR.2-F1：聚合收藏的隐藏分类过滤在**离线**时不得依赖联网。
     *
     * 场景：库清单、条目摘要 / 用户态、成员投影与分类偏好在**在线**时准备好；随后网络断开，
     * 聚合收藏以 `ForceRefresh` 订阅。数据层（本地 SQL 派生 + 待同步队列）本身离线可用，但过滤
     * 读库清单一旦跟着外层策略联网，整次发射就会被辅助读的网络失败吞成 `value = null`，
     * 用户看到的是「收藏没了」。
     *
     * 判据全部是行为级的（不看实现里传了哪个常量）：离线订阅期间只出现可见库的本地收藏且无外层
     * Failure；订阅建立时收藏刷新确实试过网络、而库清单一次都没试；离线收藏 / 取消收藏后聚合收藏
     * 就地出现 / 消失且不产生任何新的收藏或库清单请求。隐藏库条目全程不得出现——本修复只放宽
     * 「读库清单走哪里」，不放宽过滤本身。
     */
    @Test
    fun aggregateFavoritesReflectOfflineLocalWritesThroughRealFiltering() = runTest {
        val hiddenLibrary = LibraryId("br2-hidden")
        val anchor = mediaItem("br2-anchor", "Anchor").copy(isFavorite = true)
        val candidate = mediaItem("br2-candidate", "Candidate").copy(isFavorite = false)
        val hidden = mediaItem("br2-hidden-item", "Hidden")
            .copy(libraryId = hiddenLibrary, isFavorite = true)
        val base = CountingMediaDatasource(
            libraryItems = listOf(
                library(libraryId.value, "BR2 visible"),
                library(hiddenLibrary.value, "BR2 hidden"),
            ),
            browseItems = listOf(anchor, candidate, hidden),
            watchHistoryItems = listOf(anchor, candidate, hidden),
            favoriteResults = listOf(SearchResult.Media(anchor), SearchResult.Media(hidden)),
            activityServerDate = Instant.parse("2026-08-30T07:30:51Z"),
        )
        // 只覆写两条读路径、其余原样委托 base（不改既有夹具定义）。断网后两条各自计数，于是
        // 「谁在离线时还去联网」在断言里可判定，而不是靠读代码相信。
        val datasource = object : MediaDatasource by base {
            var offline = false
            var offlineLibraryAttempts = 0
            var offlineFavoritesAttempts = 0

            override suspend fun libraries(
                session: DatasourceAuthSession,
                query: LibraryQuery,
            ): DatasourceResult<List<LibrarySummary>> {
                if (!offline) return base.libraries(session, query)
                offlineLibraryAttempts += 1
                return DatasourceResult.Failure(DatasourceError.NetworkFailure("br2 offline"))
            }

            override suspend fun favorites(
                session: DatasourceAuthSession,
                query: MediaQuery,
            ): DatasourceResult<PagedResult<SearchResult>> {
                if (!offline) return base.favorites(session, query)
                offlineFavoritesAttempts += 1
                return DatasourceResult.Failure(DatasourceError.NetworkFailure("br2 offline"))
            }
        }
        val fixture = fixture(datasource = datasource, withSession = true)

        // 在线准备：库清单 / 分类偏好 / 条目摘要与用户态 / 成员投影。
        assertSuccess(fixture.repository.libraries(LibraryQuery(serverId)))
        assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId)))
        assertSuccess(fixture.repository.synchronizeLibraryMembership(serverId))
        val categoryPreferenceRepo = FakeLibraryCategoryPreferenceRepository()
        assertSuccess(
            categoryPreferenceRepo.set(
                serverId,
                LibraryCategoryPreference(
                    entries = listOf(
                        LibraryCategoryVisibility(libraryId, visible = true),
                        LibraryCategoryVisibility(hiddenLibrary, visible = false),
                    ),
                ),
            ),
        )
        // 只覆写 servers()，其余沿用共享替身；不改 FakeServerRepository（其它用例依赖它）。
        val serverRepository = object : ServerRepository by FakeServerRepository() {
            override suspend fun servers(): DomainResult<List<ServerProfile>> = DomainResult.Success(
                listOf(
                    ServerProfile(
                        id = serverId,
                        name = "BR2",
                        baseUrl = "https://br2.example.test",
                        participatesInAggregation = true,
                    ),
                ),
            )
        }
        val useCase = RealAggregateContentUseCase(
            mediaRepository = fixture.repository,
            serverRepository = serverRepository,
            categoryPreferenceRepo = categoryPreferenceRepo,
        )

        datasource.offline = true
        // 外层 Failure 与 Updated 分开保存：把外层失败静默丢掉的话，「订阅根本没建立」会被读成
        // 「没有新结果」，后面的断言随之假绿。
        val outerFailures = mutableListOf<DomainError>()
        val updated = mutableListOf<ServerResourceUpdate.Updated<SearchResult>>()
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            useCase.observeFavorites(
                mediaTypes = setOf(MediaType.Movie),
                favoritePeople = false,
                cachePolicy = CachePolicy.ForceRefresh,
            ).collect { emission ->
                when (emission) {
                    is DomainResult.Success -> when (val update = emission.value) {
                        is ServerResourceUpdate.Initialized -> Unit
                        is ServerResourceUpdate.Updated -> updated += update
                    }
                    is DomainResult.Failure -> outerFailures += emission.error
                }
            }
        }
        try {
            runCurrent()

            assertEquals(emptyList(), outerFailures, "聚合收藏外层不得失败")
            assertNotNull(updated.lastOrNull(), "离线订阅必须至少发出一发本地结果")
            assertEquals(listOf(anchor.ref.mediaId.value), favoriteIds(updated.last().resource))
            assertTrue(datasource.offlineFavoritesAttempts > 0, "收藏刷新确实试过网络")
            assertEquals(0, datasource.offlineLibraryAttempts, "离线时隐藏分类过滤不得读库清单联网")
            val favoritesAttemptsBeforeLocalWrites = datasource.offlineFavoritesAttempts

            assertSuccess(fixture.repository.setFavorite(candidate.ref, favorite = true))
            runCurrent()
            assertEquals(
                setOf(anchor.ref.mediaId.value, candidate.ref.mediaId.value),
                favoriteIds(updated.last().resource).toSet(),
                "离线收藏必须就地出现在聚合收藏里",
            )

            assertSuccess(fixture.repository.setFavorite(candidate.ref, favorite = false))
            runCurrent()
            assertEquals(listOf(anchor.ref.mediaId.value), favoriteIds(updated.last().resource))

            assertEquals(0, datasource.offlineLibraryAttempts, "本地写入后仍不得读库清单联网")
            assertEquals(
                favoritesAttemptsBeforeLocalWrites,
                datasource.offlineFavoritesAttempts,
                "本地写反映不产生任何新的收藏网络请求",
            )
        } finally {
            collector.cancelAndJoin()
            fixture.driver.close()
        }
    }

    /**
     * ADR-0072 决策 A 的主判据：**取消一条 Pending 收藏后，存活订阅上的列表与摘要回到服务端
     * 确认值**，且取消路径上没有任何通知代码——回退只能由 SQL 派生发生。
     *
     * 判据刻意是行为级的（列表内容 + 摘要的 isFavorite），不是「`PendingOperation` 表里那行没了」：
     * 后者是删行的实现细节，即使把删行换成绕过生成语句的裸 SQL 也照样为真。
     */
    @Test
    fun cancellingPendingFavoriteRevertsLiveListAndSummaryBySqlDerivationOnly() = runTest {
        val first = mediaItem("cancel-favorite-a", "Cancel Favorite A").copy(isFavorite = false)
        val second = mediaItem("cancel-favorite-b", "Cancel Favorite B").copy(isFavorite = false)
        val datasource = CountingMediaDatasource(
            browseItems = listOf(first, second),
            watchHistoryItems = listOf(first, second),
            activityServerDate = Instant.parse("2026-08-30T07:30:51Z"),
        )
        val fixture = fixture(datasource = datasource, withSession = true)
        assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId)))
        assertSuccess(fixture.repository.synchronizeLibraryMembership(serverId))
        val query = MediaQuery(serverId, mediaTypes = setOf(MediaType.Movie), cachePolicy = CachePolicy.CacheOnly)

        val listEmissions = mutableListOf<Resource<List<SearchResult>>>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observeFavorites(query).collect { listEmissions += it }
        }
        val summaryEmissions = mutableListOf<Resource<MediaItem>>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observeCachedSummary(first.ref).collect { summaryEmissions += it }
        }
        runCurrent()
        assertEquals(emptyList(), favoriteIds(listEmissions.last()))
        assertEquals(false, summaryEmissions.last().value?.isFavorite)
        val networkCallsBefore = datasource.allDatasourceCalls()

        val firstOperation = fixture.pendingOperationStore.enqueue(
            PendingOperationInput(
                serverId.value,
                "user-1",
                first.ref.mediaId.value,
                PendingOperationKind.SetFavorite,
                "true",
            ),
        )
        fixture.pendingOperationStore.enqueue(
            PendingOperationInput(
                serverId.value,
                "user-1",
                second.ref.mediaId.value,
                PendingOperationKind.SetFavorite,
                "true",
            ),
        )
        runCurrent()
        assertEquals(listOf(first.ref.mediaId.value, second.ref.mediaId.value), favoriteIds(listEmissions.last()))
        assertEquals(true, summaryEmissions.last().value?.isFavorite)

        assertTrue(fixture.pendingOperationStore.cancelPending(firstOperation.id))
        runCurrent()

        assertEquals(listOf(second.ref.mediaId.value), favoriteIds(listEmissions.last()))
        assertEquals(false, summaryEmissions.last().value?.isFavorite)
        assertEquals(networkCallsBefore, datasource.allDatasourceCalls(), "取消全程不得产生任何网络调用")
    }

    private fun favoriteIds(resource: Resource<List<SearchResult>>): List<String> =
        resource.value.orEmpty().map { (it as SearchResult.Media).item.ref.mediaId.value }

    private fun CountingMediaDatasource.allDatasourceCalls(): Int =
        // 比既有的 totalCacheableCalls 更宽：取消路径上任何一类请求都不该发生，包括读路径清单。
        libraryCalls + latestCalls + browseCalls + genreCalls + watchHistoryCalls +
            detailsCalls + personDetailsCalls + favoritesCalls + favoriteCalls + resolveLibraryCalls

    @Test
    fun localEpisodeFavoriteJoinsInitializedProjectionWithoutNetwork() = runTest {
        val root = mediaItem("local-owner-series", "Local owner series").copy(
            type = MediaType.Series,
            isFavorite = false,
        )
        val episode = mediaItem("local-owner-episode", "Local owner episode").copy(
            type = MediaType.Episode,
            seriesRef = root.ref,
            isFavorite = false,
        )
        // P5o.3 换种数方式：原测试经全量枚举把 root 种进成员表。全量已移除，改为经 user
        // bootstrap（watchHistory 返回 root）种入；browseItems 供 browse 预写 episode 摘要
        // （本地收藏准入的可读材料），episode 仍由本地收藏操作准入（被测机制）。
        val datasource = CountingMediaDatasource(
            libraryItems = listOf(library(libraryId.value, "Cached library")),
            browseItems = listOf(root, episode),
            watchHistoryItems = listOf(root),
            activityServerDate = Instant.parse("2026-08-30T07:30:51Z"),
        )
        val fixture = fixture(datasource = datasource, withSession = true, storageContext = StandardTestDispatcher(testScheduler))
        assertSuccess(fixture.repository.libraries(LibraryQuery(serverId)))
        assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId, mediaTypes = setOf(MediaType.Episode))))
        fixture.repository.onSessionUpdated(serverId)
        testScheduler.runCurrent()
        val members = MediaMembershipStore(fixture.cache)
        assertNotNull(members.watermark(serverId, userId).watermark)
        assertEquals(listOf(root.ref.mediaId), members.allMediaIds(serverId, userId))

        val query = MediaQuery(serverId, mediaTypes = setOf(MediaType.Episode), cachePolicy = CachePolicy.CacheOnly)
        val emissions = mutableListOf<Resource<List<SearchResult>>>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observeFavorites(query).collect { emissions += it }
        }
        testScheduler.runCurrent()
        assertEquals(emptyList(), emissions.last().value)
        val calls = datasource.totalCacheableCalls + datasource.detailsCalls + datasource.watchHistoryCalls + datasource.favoritesCalls + datasource.favoriteCalls

        assertSuccess(fixture.repository.setFavorite(episode.ref, favorite = true))
        testScheduler.runCurrent()

        assertEquals(listOf(episode.ref), emissions.last().value?.map { (it as SearchResult.Media).item.ref })
        assertEquals(listOf(episode.ref), assertSuccess(fixture.repository.favoritesOnce(query)).map { (it as SearchResult.Media).item.ref })
        assertEquals(calls, datasource.totalCacheableCalls + datasource.detailsCalls + datasource.watchHistoryCalls + datasource.favoritesCalls + datasource.favoriteCalls)
        assertTrue(emissions.all { it.lastFailure == null })
        assertTrue(job.isActive)
        job.cancel()
    }

    /**
     * ADR-0069 §4.7 装置：一台可被 metadata 轴按库枚举的服务器。库清单只有一个库，
     * 逐库枚举按 `query.mediaTypes` 收敛，故 metadata 轴只会看到 Movie/Series。
     */
    private fun readinessDatasource(vararg items: MediaItem): CountingMediaDatasource = CountingMediaDatasource(
        libraryItems = listOf(library(libraryId.value, "Cached library")),
        browseQueryHandler = { query ->
            val filtered = items.filter { query.mediaTypes.isEmpty() || it.type in query.mediaTypes }
            DatasourceResult.Success(
                PagedResult(filtered, totalRecordCount = filtered.size),
                serverDate = Instant.parse("2026-08-30T07:30:51Z"),
            )
        },
    )

    private fun CountingMediaDatasource.networkCalls(): Int =
        totalCacheableCalls + detailsCalls + watchHistoryCalls + favoritesCalls + favoriteCalls

    /**
     * ADR-0069 §4.7 主判据：**在投影就绪之前建立的长寿订阅**必须在投影就绪后自行重选 SQL 上游，
     * 使随后的本地写入立即出现在同一条订阅里，且就绪之后零网络。
     *
     * 修复前必红：读源分支在 `observeCachedResource` 内只求值一次，而投影就绪只改内存备忘录、
     * 不推进任何订阅可见的状态 ⇒ 该订阅永久绑死 legacy 分支。legacy 的成员集就是服务器收藏快照，
     * 本地条目从未写进去，所以它即便重新发射也不可能包含本地收藏——真机上表现为
     * 收藏页 / 继续观看必须手动刷新才出现（判据 4 第 3/4/7/8 项）。
     */
    @Test
    fun liveSubscriptionCreatedBeforeReadinessReselectsDerivedSourceAndShowsLocalWrite() = runTest {
        val root = mediaItem("readiness-series", "Readiness series").copy(type = MediaType.Series, isFavorite = false)
        val episode = mediaItem("readiness-episode", "Readiness episode")
            .copy(type = MediaType.Episode, seriesRef = root.ref, isFavorite = false)
        val datasource = readinessDatasource(root, episode)
        val fixture = fixture(datasource = datasource, withSession = true, storageContext = StandardTestDispatcher(testScheduler))
        assertSuccess(fixture.repository.libraries(LibraryQuery(serverId)))
        assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId, mediaTypes = setOf(MediaType.Episode))))
        // 订阅刻意建立在同步之前：此刻没有 metadata 水位，读源必然选中 legacy 分支。
        assertNull(MediaMembershipStore(fixture.cache).watermark(serverId, userId).watermark)

        val query = MediaQuery(serverId, mediaTypes = setOf(MediaType.Episode), cachePolicy = CachePolicy.CacheOnly)
        val emissions = mutableListOf<Resource<List<SearchResult>>>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observeFavorites(query).collect { emissions += it }
        }
        testScheduler.runCurrent()
        assertNull(emissions.last().value, "投影未就绪且无收藏快照时，legacy 分支只能报真实缺失")

        fixture.repository.onSessionUpdated(serverId)
        testScheduler.runCurrent()
        assertNotNull(MediaMembershipStore(fixture.cache).watermark(serverId, userId).watermark)
        val callsAfterReady = datasource.networkCalls()

        assertSuccess(fixture.repository.setFavorite(episode.ref, favorite = true))
        testScheduler.runCurrent()

        assertEquals(
            listOf(episode.ref),
            emissions.last().value?.map { (it as SearchResult.Media).item.ref },
            "已存活的订阅必须在投影就绪后重选 derived 上游，使本地收藏立即可见",
        )
        assertNull(emissions.last().lastFailure)
        assertEquals(callsAfterReady, datasource.networkCalls(), "就绪后的重选与本地写入都不得联网")
        assertTrue(job.isActive)
        job.cancel()
    }

    /**
     * ADR-0069 §4.7 反向护栏：投影**未**就绪时，本地写入不得让订阅切到 derived 上游。
     * 没有这条，「无条件走 derived」这种偷懒实现也能让主判据变绿，
     * 却会把无水位 scope 的近空投影当成成功结果发出去（§4.6 否决 R3 的同一类危害）。
     */
    @Test
    fun localWriteWithoutProjectionReadinessMustNotSelectDerivedSource() = runTest {
        val root = mediaItem("unready-series", "Unready series").copy(type = MediaType.Series, isFavorite = false)
        val episode = mediaItem("unready-episode", "Unready episode")
            .copy(type = MediaType.Episode, seriesRef = root.ref, isFavorite = false)
        val datasource = readinessDatasource(root, episode)
        val fixture = fixture(datasource = datasource, withSession = true, storageContext = StandardTestDispatcher(testScheduler))
        assertSuccess(fixture.repository.libraries(LibraryQuery(serverId)))
        assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId, mediaTypes = setOf(MediaType.Episode))))

        val query = MediaQuery(serverId, mediaTypes = setOf(MediaType.Episode), cachePolicy = CachePolicy.CacheOnly)
        val emissions = mutableListOf<Resource<List<SearchResult>>>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observeFavorites(query).collect { emissions += it }
        }
        testScheduler.runCurrent()

        // 全程不做成员同步：投影始终未就绪。
        assertSuccess(fixture.repository.setFavorite(episode.ref, favorite = true))
        testScheduler.runCurrent()

        assertNull(MediaMembershipStore(fixture.cache).watermark(serverId, userId).watermark)
        assertNull(emissions.last().value, "投影未就绪时不得切到 derived 上游")
        assertIs<DomainError.NotFound>(emissions.last().lastFailure)
        assertTrue(job.isActive)
        job.cancel()
    }

    /**
     * ADR-0069 §4.7 反向护栏：就绪只驱动**一次**重选。重复发布同一 scope 的就绪
     * 不得重建 SQL 上游（一次重建必然重新执行源查询，故用「没有任何新 SQL 语句」判定），
     * 更不得触发任何网络请求。
     */
    @Test
    fun redundantReadinessSignalsNeitherResubscribeNorIssueRequests() = runTest {
        val root = mediaItem("idempotent-series", "Idempotent series").copy(type = MediaType.Series, isFavorite = false)
        val datasource = readinessDatasource(root)
        val recorder = SqlStatementRecorder()
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            statementRecorder = recorder,
            storageContext = StandardTestDispatcher(testScheduler),
        )
        assertSuccess(fixture.repository.libraries(LibraryQuery(serverId)))
        val query = MediaQuery(serverId, cachePolicy = CachePolicy.CacheOnly)
        val emissions = mutableListOf<Resource<List<SearchResult>>>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observeFavorites(query).collect { emissions += it }
        }
        testScheduler.runCurrent()
        fixture.repository.onSessionUpdated(serverId)
        testScheduler.runCurrent()
        assertNotNull(MediaMembershipStore(fixture.cache).watermark(serverId, userId).watermark)
        val statementsAfterReady = recorder.statements.size
        val callsAfterReady = datasource.networkCalls()
        val emissionsAfterReady = emissions.size

        repeat(3) { fixture.sqlCacheLifecycle.publishMembershipReady(CacheScope(serverId, userId)) }
        testScheduler.runCurrent()

        assertEquals(statementsAfterReady, recorder.statements.size, "重复的就绪信号不得重建 SQL 上游")
        assertEquals(callsAfterReady, datasource.networkCalls(), "就绪重选不得发网络请求")
        assertEquals(emissionsAfterReady, emissions.size, "重复的就绪信号不得产生额外发射")
        assertTrue(job.isActive)
        job.cancel()
    }

    /**
     * ADR-0069 §4.7 反向护栏：就绪翻转发生在 `ForceRefresh` **在飞期间**时，
     * 既不得取消该请求（丢失刷新），也不得重算刷新意图（重复发一次请求）。
     * 这正是本节否决「把就绪并入 ReadGeneration」的那条边界：外层 flatMapLatest 会连带取消
     * `inFlightCoordinator.execute`，随后按新内层重算 intent ⇒ 同一次刷新发两遍。
     */
    @Test
    fun readinessDuringForceRefreshNeitherLosesNorDuplicatesTheRequest() = runTest {
        // P5o.2 换载具：browse 不再开就绪重选，本护栏改由 observeFavorites 观察——
        // 就绪翻转发生在 ForceRefresh 在飞期间时不得取消/重发请求。favorites 的 ForceRefresh
        // 走 datasource.favorites（readinessDatasource 未配置 favoritesItems，恒空），
        // 被测的是「订阅 + 在飞刷新 + 就绪翻转」的组合，结果内容无关紧要。
        val release = CompletableDeferred<Unit>()
        val favoritesCalls = AtomicInteger()
        val base = readinessDatasource()
        val datasource = object : MediaDatasource by base {
            override suspend fun favorites(
                session: DatasourceAuthSession,
                query: MediaQuery,
            ): DatasourceResult<PagedResult<SearchResult>> {
                favoritesCalls.incrementAndGet()
                release.await()
                return base.favorites(session, query)
            }
        }
        val fixture = fixture(datasource = datasource, withSession = true, storageContext = StandardTestDispatcher(testScheduler))
        val emissions = mutableListOf<Resource<List<SearchResult>>>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observeFavorites(
                MediaQuery(serverId, mediaTypes = setOf(MediaType.Movie), cachePolicy = CachePolicy.ForceRefresh),
            ).collect { emissions += it }
        }
        testScheduler.runCurrent()
        assertEquals(1, favoritesCalls.get(), "订阅建立时应恰好发起一次 ForceRefresh")

        fixture.sqlCacheLifecycle.publishMembershipReady(CacheScope(serverId, userId))
        testScheduler.runCurrent()
        assertEquals(1, favoritesCalls.get(), "就绪翻转不得取消并重发在飞的 ForceRefresh")

        release.complete(Unit)
        testScheduler.runCurrent()
        assertEquals(1, favoritesCalls.get())
        assertEquals(emptyList(), emissions.last().value, "在飞的刷新结果必须正常落地")
        assertNull(emissions.last().lastFailure)
        assertFalse(emissions.last().isRevalidating)
        assertTrue(job.isActive)
        job.cancel()
    }

    /**
     * ADR-0069 §4.7 反向护栏：清除完成必须与就绪位重置是同一次状态转换。
     *
     * 两件事一起钉住：清除后同一订阅退回 legacy 且必须报**真实缺失**（不得用空列表冒充成功——
     * 那正是「信号说 ready、而 derivedLastLoadedAt 为 null」的形态）；以及清除后重新武装——
     * 若清除时不移除就绪位，后续那次成功同步的 publish 会被 `distinctUntilChanged` 吞掉，
     * 该订阅从此再收不到重选触发。
     */
    @Test
    fun clearingScopeResetsReadinessSoALaterSyncReselectsAgain() = runTest {
        val root = mediaItem("cleared-readiness-series", "Cleared readiness series")
            .copy(type = MediaType.Series, isFavorite = false)
        val datasource = readinessDatasource(root)
        val fixture = fixture(datasource = datasource, withSession = true, storageContext = StandardTestDispatcher(testScheduler))
        assertSuccess(fixture.repository.libraries(LibraryQuery(serverId)))
        val query = MediaQuery(serverId, cachePolicy = CachePolicy.CacheOnly)
        val emissions = mutableListOf<Resource<List<SearchResult>>>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observeFavorites(query).collect { emissions += it }
        }
        testScheduler.runCurrent()
        fixture.repository.onSessionUpdated(serverId)
        testScheduler.runCurrent()
        // derived 上游：成员里没有收藏条目，故是 Hit(empty) 而不是 Miss。
        assertEquals(emptyList(), emissions.last().value)
        assertNull(emissions.last().lastFailure)

        fixture.sqlCacheLifecycle.invalidateUser(serverId, userId)
        testScheduler.runCurrent()
        assertNull(MediaMembershipStore(fixture.cache).watermark(serverId, userId).watermark)
        assertNull(emissions.last().value, "清除后必须退回 legacy 并报真实缺失")
        assertIs<DomainError.NotFound>(emissions.last().lastFailure, "不得用空列表冒充成功")

        assertSuccess(fixture.repository.libraries(LibraryQuery(serverId)))
        fixture.repository.onSessionUpdated(serverId)
        testScheduler.runCurrent()

        assertNotNull(MediaMembershipStore(fixture.cache).watermark(serverId, userId).watermark)
        assertEquals(emptyList(), emissions.last().value, "清除后再次就绪，同一订阅必须能重新选回 derived")
        assertNull(emissions.last().lastFailure)
        assertTrue(job.isActive)
        job.cancel()
    }

    /**
     * ADR-0069 §4.7 失效模式 1 的专测：就绪信号**早于**投影可用性备忘录写入会让缺陷原样复现。
     *
     * 此处直接构造「早发一格」：先发布就绪（此时既无水位、备忘录也说未就绪），再完成同步。
     * 就绪集合单向新增且经 `distinctUntilChanged`，第二次 publish 不再产生信号 ⇒ 该订阅
     * 收不到任何重选触发，永久绑死 legacy。**这就是生产代码必须把 publishMembershipReady
     * 严格排在 markMembershipProjectionInitialized 的临界区之后的原因**，不靠注释保证。
     */
    @Test
    fun readinessPublishedBeforeProjectionMemoLeavesTheSubscriptionOnLegacy() = runTest {
        val root = mediaItem("premature-series", "Premature series").copy(type = MediaType.Series, isFavorite = false)
        val episode = mediaItem("premature-episode", "Premature episode")
            .copy(type = MediaType.Episode, seriesRef = root.ref, isFavorite = false)
        val datasource = readinessDatasource(root, episode)
        val fixture = fixture(datasource = datasource, withSession = true, storageContext = StandardTestDispatcher(testScheduler))
        assertSuccess(fixture.repository.libraries(LibraryQuery(serverId)))
        assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId, mediaTypes = setOf(MediaType.Episode))))
        val query = MediaQuery(serverId, mediaTypes = setOf(MediaType.Episode), cachePolicy = CachePolicy.CacheOnly)
        val emissions = mutableListOf<Resource<List<SearchResult>>>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observeFavorites(query).collect { emissions += it }
        }
        testScheduler.runCurrent()

        fixture.sqlCacheLifecycle.publishMembershipReady(CacheScope(serverId, userId))
        testScheduler.runCurrent()
        fixture.repository.onSessionUpdated(serverId)
        testScheduler.runCurrent()
        assertNotNull(MediaMembershipStore(fixture.cache).watermark(serverId, userId).watermark)

        assertSuccess(fixture.repository.setFavorite(episode.ref, favorite = true))
        testScheduler.runCurrent()

        assertNull(
            emissions.last().value,
            "早发的就绪信号被 distinctUntilChanged 吞掉后续 publish ⇒ 订阅绑死 legacy；故生产必须严格后置发布",
        )
        assertTrue(job.isActive)
        job.cancel()
    }

    // ------------------------------------------------------------------
    // P5n .2f-b：derived 读批量化。等价性 + 四条反向护栏。
    // ------------------------------------------------------------------

    /**
     * .2f-b 等价性判据（最重要的一条）。混合 fixture 覆盖七种形态：
     * 本地 pending 收藏、本地 pending 已看、本地进度覆盖、缺摘要行的成员、
     * 旧 payload 版本的详情行、跨库成员、重复 id。断言批量入口与逐条入口
     * 对**每个** id 给出完全相同的 CacheRead 种类与内容（Corrupt 连 reason 文本都比）。
     *
     * 逐条 `readMediaSummary` 是 oracle——它是批量化之前生产逐字使用的代码路径，
     * 且 `admitLocalMember` 仍在线上用它（保留逐条入口的依据之一）。
     */
    @Test
    fun batchedSummaryReadMatchesPerItemReadOnMixedFixture() = runTest {
        val fixture = fixture(withSession = true)
        try {
            val scope = CacheScope(serverId, userId)
            val mixedIds = mixedBatchFixture(fixture, scope)
            val idsWithDuplicates = mixedIds + mixedIds.take(3)

            val batched = fixture.cache.readMediaSummaries(scope, idsWithDuplicates.map { MediaId(it) })
            idsWithDuplicates.map { MediaId(it) }.forEach { id ->
                val perItem = fixture.cache.readMediaSummary(scope, id)
                val batch = batched[id]
                assertNotNull(batch, "批量结果必须覆盖请求中的每个 id，包括重复 id：${id.value}")
                assertEquals(perItem::class, batch::class, "id=${id.value} 的 CacheRead 种类必须一致")
                when (perItem) {
                    is CacheRead.Hit -> assertEquals(
                        perItem.value, (batch as CacheRead.Hit).value, "id=${id.value} 的内容必须逐字段一致",
                    )
                    is CacheRead.Corrupt -> assertEquals(
                        perItem.reason, (batch as CacheRead.Corrupt).reason, "id=${id.value} 的 Corrupt reason 文本必须一致",
                    )
                    CacheRead.Miss -> Unit
                }
            }
        } finally {
            fixture.driver.close()
        }
    }

    /**
     * 护栏 a：成员引用缺摘要行时仍返回 Corrupt，且 reason 含具体 media_id——防批量化静默跳过。
     *
     * 该 Corrupt 在 `cachedLoad` 里的两个出口：CacheOnly 折叠成 NotFound；Default 把 reason 写进
     * 「缓存快照损坏」日志后再回源。后者是 reason **带 id 文本**唯一可观察的生产出口，故用
     * RecordingAppLogger 断言日志点名 `batch-missing-row`。CacheOnly 的 NotFound 形态同样不
     * 是静默成功，但它不带 id，不能单独作为本护栏的判据。
     */
    @Test
    fun batchedDerivedReadStillReportsMissingMemberRowWithConcreteId() = runTest {
        val logger = RecordingAppLogger()
        val fixture = fixture(withSession = true, logger = logger)
        try {
            val scope = CacheScope(serverId, userId)
            // 刻意不用 mixedBatchFixture：它含 batch-corrupt-type，而 readDerivedItems 按
            // 成员顺序返回**首个** Corrupt（与逐条读一致），会先点名它。本护栏只要缺行这一种
            // 异常形态，让 batch-missing-row 成为唯一也即首个损坏源。
            val items = (0 until 5).map { index ->
                mediaItem("batch-clean-$index", "Clean $index").copy(libraryId = libraryId)
            }
            seedBatchMembers(fixture, scope, items)
            // 一个引用了不存在的摘要行的成员：直插成员表，绕过准入校验。
            fixture.cache.cachedMediaLibraryMembershipQueries.insertOrIgnore(
                serverId.value, userId.value, "batch-missing-row",
            )
            // Default：cachedLoad 记「缓存快照损坏，丢弃并回源联网（<reason>）」后回源。
            // CountingMediaDatasource 的 favorites 默认 Unsupported，回源失败无妨——本断言只看日志。
            fixture.repository.favoritesOnce(MediaQuery(serverId))
            val corruptLog = logger.entries.firstOrNull {
                it.message.contains("缓存快照损坏") || it.message.contains("Corrupt")
            }
            assertNotNull(corruptLog, "必须有一条携带损坏 reason 的缓存日志")
            assertTrue(
                corruptLog.message.contains("batch-missing-row"),
                "缺摘要行的成员必须在损坏 reason 里点名具体 id，而不是被批量化静默丢掉：${corruptLog.message}",
            )
        } finally {
            fixture.driver.close()
        }
    }

    /** 护栏 b：批量语句数 == 3⌈N/900⌉，不得退化成 N 次。 */
    @Test
    fun batchedSummaryReadIssuesExactlyThreeQueriesPerBatch() = runTest {
        val statements = SqlStatementRecorder()
        val fixture = fixture(withSession = true, statementRecorder = statements)
        try {
            val scope = CacheScope(serverId, userId)
            val ids = (0 until 1_801).map { "batch-count-$it" }
            val items = ids.mapIndexed { index, id ->
                mediaItem(id, "Item $index").copy(libraryId = LibraryId("count-lib-${index % 3}"))
            }
            seedBatchMembers(fixture, scope, items)

            statements.reset()
            val results = fixture.cache.readMediaSummaries(scope, ids.map { MediaId(it) })
            assertEquals(1_801, results.size)
            val queries = statements.statements.filter { it.isQuery }
            assertEquals(
                3 * ceilDiv(1_801, MediaSummaryBatchSize),
                queries.size,
                "批量读语句数必须是 3⌈N/B⌉（B=${MediaSummaryBatchSize}），不得退化成 N 次",
            )
        } finally {
            fixture.driver.close()
        }
    }

    /** 护栏 c：N 恰好等于 B、等于 B+1（901）与 2B+1（1801）的边界结果正确。 */
    @Test
    fun batchedDerivedReadBoundariesAreExact() = runTest {
        val statements = SqlStatementRecorder()
        val fixture = fixture(withSession = true, statementRecorder = statements)
        try {
            val scope = CacheScope(serverId, userId)
            for (n in listOf(MediaSummaryBatchSize, MediaSummaryBatchSize + 1, 2 * MediaSummaryBatchSize + 1)) {
                val ids = (0 until n).map { "batch-bound-${n}-$it" }
                val items = ids.mapIndexed { index, id ->
                    mediaItem(id, "Boundary $index").copy(libraryId = LibraryId("bound-lib"))
                }
                seedBatchMembers(fixture, scope, items)

                statements.reset()
                val read = fixture.cache.readMediaSummaries(scope, ids.map { MediaId(it) })
                assertEquals(n, read.size, "N=$n：每个 id 都必须有结果")
                read.values.forEach { readItem ->
                    assertTrue(readItem is CacheRead.Hit, "N=$n：全部命中，无 Miss/Corrupt")
                }
                val queries = statements.statements.filter { it.isQuery }
                assertEquals(
                    3 * ceilDiv(n, MediaSummaryBatchSize), queries.size,
                    "N=$n：语句数应为 3⌈N/B⌉",
                )
            }
        } finally {
            fixture.driver.close()
        }
    }

    /** 护栏 d：空成员集仍 Hit(emptyList)，不得变 Miss。 */
    @Test
    fun emptyMembershipStillHitsWithEmptyListUnderBatchedRead() = runTest {
        val fixture = fixture(withSession = true)
        try {
            val scope = CacheScope(serverId, userId)
            mixedBatchFixture(fixture, scope)
            // 建水位但成员为空：一个没有成员行的 scope 只能另建——直接用别的 scope 名。
            val emptyScope = CacheScope(serverId, UserId("user-empty"))
            fixture.cache.cachedMediaSyncWatermarkQueries.upsert(
                server_id = emptyScope.serverId.value,
                user_id = emptyScope.userId.value,
                watermark_epoch_ms = 900L,
                last_refresh_epoch_ms = 1_000L,
            )
            // readDerivedItems 的空成员分支在 memberIds.isEmpty() 时直接 Hit(emptyList)，
            // 这里经生产入口验证该语义未随批量化改变。
            val read = fixture.cache.readMediaSummaries(emptyScope, emptyList())
            assertTrue(read.isEmpty(), "空 id 列表应返回空 map，不得抛错或发查询")
        } finally {
            fixture.driver.close()
        }
    }

    /**
     * 构造 .2f-b 混合 fixture，返回全部参与的 media id（含特意准备的异常形态）。
     * 覆盖：普通行、不可解析 type（Corrupt）、本地 pending 收藏、本地 pending 已看、
     * 本地进度覆盖、缺独立用户态行、跨库成员、重复 id（由调用方重复拼接构造）。
     */
    private suspend fun mixedBatchFixture(fixture: Fixture, scope: CacheScope): List<String> {
        val ids = (0 until 20).map { "batch-normal-$it" } + listOf(
            "batch-corrupt-type", "batch-pending-favorite", "batch-pending-watched",
            "batch-progress-override", "batch-missing-userstate", "batch-cross-library",
        )
        val items = ids.mapIndexed { index, id ->
            mediaItem(id, "Mixed $index").copy(
                libraryId = LibraryId("mix-lib-${index % 4}"),
                isFavorite = index % 3 == 0,
            )
        }
        seedBatchMembers(fixture, scope, items)

        // 不可解析 type：绕过类型化 API 直接写非法枚举值（与既有 corrupt 快照用例同一手法）。
        fixture.cache.cachedMediaItemQueries.insertOrReplaceProjected(
            server_id = scope.serverId.value, user_id = scope.userId.value,
            media_id = "batch-corrupt-type", title = "Corrupt", type = "NotAType",
            library_id = libraryId.value, overview = null, runtime_ms = null,
            production_year = null, production_end_year = null, episode_count = null,
            community_rating = null, genres = null, content_rating = null, tags = null,
            series_id = null, series_title = null,
            season_number = null, episode_number = null,
            aggregate_version = me.paxton.yanamix.data.cache.CachedMediaAggregateVersion,
            projected_commit_id = 1L, cached_at_epoch_ms = 1_000L,
        )

        // 本地 pending：走生产入队（同一事务写成员 + PendingOperation）。
        fixture.pendingOperationStore.enqueue(
            PendingOperationInput(
                "server-1", "user-1", "batch-pending-favorite", PendingOperationKind.SetFavorite, "true",
            ),
        )
        fixture.pendingOperationStore.enqueue(
            PendingOperationInput(
                "server-1", "user-1", "batch-pending-watched", PendingOperationKind.SetWatched, "true",
            ),
        )
        fixture.pendingOperationStore.enqueue(
            PendingOperationInput(
                "server-1", "user-1", "batch-progress-override", PendingOperationKind.SetProgress,
                """{"positionMs":60000,"durationMs":3600000,"lastPlayedEpochMs":1000}""",
            ),
        )
        return ids
    }

    /** 按生产写入形状装成员（不绕过 SQLDelight 类型化 API）。 */
    private fun seedBatchMembers(fixture: Fixture, scope: CacheScope, items: List<MediaItem>) {
        fixture.cache.transaction {
            items.forEach { item ->
                fixture.cache.cachedMediaItemQueries.insertOrReplaceProjected(
                    server_id = scope.serverId.value,
                    user_id = scope.userId.value,
                    media_id = item.ref.mediaId.value,
                    title = item.title,
                    type = item.type.name,
                    library_id = item.libraryId?.value,
                    overview = item.overview,
                    runtime_ms = item.runtime?.inWholeMilliseconds,
                    production_year = item.productionYear?.toLong(),
                    production_end_year = item.productionEndYear?.toLong(),
                    episode_count = item.episodeCount?.toLong(),
                    community_rating = item.communityRating,
                    genres = null,
                    content_rating = item.contentRating,
                    tags = null,
                    series_id = item.seriesRef?.mediaId?.value,
                    series_title = item.seriesTitle,
                    season_number = item.seasonNumber?.toLong(),
                    episode_number = item.episodeNumber?.toLong(),
                    aggregate_version = me.paxton.yanamix.data.cache.CachedMediaAggregateVersion,
                    projected_commit_id = 1L,
                    cached_at_epoch_ms = 1_000L,
                )
                // P5p.1：成员表无库维度，每个种入条目都入成员表（不再以 libraryId 为条件）。
                fixture.cache.cachedMediaLibraryMembershipQueries.insertOrIgnore(
                    scope.serverId.value, scope.userId.value, item.ref.mediaId.value,
                )
                // P7.3：legacy 用户态列删除后，独立表行是 is_favorite 的唯一来源——
                // 种入条目须同时种独立行，否则 toDomain 判 Corrupt（除调用方刻意构造
                // batch-missing-userstate 这类形态外）。原经 legacy 列兜底的种数改在此处。
                fixture.cache.cachedMediaUserStateQueries.insertOrReplace(
                    server_id = scope.serverId.value,
                    user_id = scope.userId.value,
                    media_id = item.ref.mediaId.value,
                    watched_status = item.watchedState?.status?.name,
                    playback_position_ms = item.watchedState?.position?.position?.inWholeMilliseconds,
                    playback_duration_ms = item.watchedState?.position?.duration?.inWholeMilliseconds,
                    last_played_epoch_ms = item.watchedState?.lastPlayedDate?.toEpochMilliseconds(),
                    is_favorite = if (item.isFavorite) 1L else 0L,
                    unplayed_item_count = null,
                    cached_at_epoch_ms = 1_000L,
                )
            }
            fixture.cache.cachedMediaSyncWatermarkQueries.upsert(
                server_id = scope.serverId.value,
                user_id = scope.userId.value,
                watermark_epoch_ms = 900L,
                last_refresh_epoch_ms = 1_000L,
            )
        }
    }

    private fun ceilDiv(a: Int, b: Int): Int = (a + b - 1) / b

    @Test
    fun localMembershipBeyondSqliteBindLimitDoesNotBreakSnapshotWrites() = runTest {
        val local = mediaItem("limit-local-0", "Local material", listOf(MediaImage("local-material-image")))
            .copy(isFavorite = false)
        val fresh = mediaItem("limit-fresh", "Fresh material").copy(isFavorite = false)
        val datasource = CountingMediaDatasource(browseItems = listOf(local))
        val statements = SqlStatementRecorder()
        val fixture = fixture(datasource = datasource, withSession = true, statementRecorder = statements)
        try {
            val connection = assertIs<JdbcSqliteDriver>(fixture.driver).getConnection()
            val variableLimit = connection.createStatement().use { statement ->
                statement.executeQuery("PRAGMA compile_options").use { rows ->
                    buildList {
                        while (rows.next()) add(rows.getString(1))
                    }.single { it.startsWith("MAX_VARIABLE_NUMBER=") }.substringAfter('=').toInt()
                }
            }
            assertTrue(variableLimit > 0)
            // Verify the actual connection accepts the compiled upper bound and rejects the next
            // parameter index. Do not assume the default limit or lower it to make the test fail.
            connection.prepareStatement("SELECT ?$variableLimit").use {
                assertEquals(variableLimit, it.parameterMetaData.parameterCount)
            }
            val beyondLimit = assertFailsWith<java.sql.SQLException> {
                connection.prepareStatement("SELECT ?${variableLimit + 1}").use { }
            }
            assertTrue(beyondLimit.message.orEmpty().contains("variable number"))
            // Twice the measured native limit is a stress-fixture size, never a production cap.
            val memberCount = Math.multiplyExact(variableLimit, 2)
            println("P5H_BIND_LIMIT sqlite=${connection.metaData.databaseProductVersion} variableLimit=$variableLimit localMembers=$memberCount")

            // Seed through production writes, then clone the exact persisted row shape in this
            // isolated database. The trigger uses a different query so it does not also introduce
            // an oversized response/reprojection list unrelated to the protected-GC bind defect.
            assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId, libraryId = libraryId)))
            fixture.repository.cacheItemLibraryAttribution(serverId, mapOf(local.ref.mediaId to libraryId))
            assertSuccess(fixture.repository.setFavorite(local.ref, true))
            val intent = fixture.pendingOperationStore.pendingOperations().single()
            fixture.pendingOperationStore.markInFlight(intent.id)
            assertTrue(fixture.pendingOperationStore.completeFavorite(intent.id, true, 2_000L))
            fixture.cloneLocalMaterial(local.ref.mediaId.value, memberCount)
            fixture.cache.cachedQueryResultQueries.deleteByUser(serverId.value, userId.value)
            assertEquals(memberCount.toLong(), fixture.driver.singleLong("SELECT COUNT(*) FROM CachedMediaLibraryMembership"))
            assertEquals(0L, fixture.driver.singleLong("SELECT COUNT(*) FROM PendingOperation"))

            datasource.browseItems = listOf(fresh)
            statements.reset()
            val result = fixture.repository.browseOnce(MediaQuery(serverId, cachePolicy = CachePolicy.ForceRefresh))
            println("P5H_BIND_WRITE maxParameters=${statements.statements.maxOf { it.parameters }} result=${result::class.simpleName} failure=${(result as? DomainResult.Failure)?.error}")
            assertEquals(listOf(fresh.ref), assertSuccess(result).map { it.ref })

            for (table in listOf("CachedMediaItem", "CachedMediaItemContribution", "CachedMediaUserState")) {
                assertEquals(memberCount + 1L, fixture.driver.singleLong("SELECT COUNT(*) FROM $table"), table)
            }
            assertEquals(memberCount.toLong(), fixture.driver.singleLong("SELECT COUNT(*) FROM CachedMediaImage"))
            assertEquals(memberCount.toLong(), fixture.driver.singleLong("SELECT COUNT(*) FROM CachedMediaLibraryMembership"))
            for (index in listOf(0, memberCount / 2, memberCount - 1)) {
                val summary = assertSuccess(fixture.repository.cachedSummary(MediaRef(serverId, MediaId("limit-local-$index"))))
                assertTrue(summary.isFavorite)
                assertEquals(local.images, summary.images)
            }
            assertEquals(2, datasource.browseCalls)
            assertEquals(0, datasource.detailsCalls)
            assertEquals(0, datasource.favoriteCalls)
        } finally {
            fixture.driver.close()
        }
    }

    @Test
    fun localMaterialGcKeepsOnlyExactScopeClaimsWithoutDetailRoots() = runTest {
        verifyLocalMaterialGc(withDetail = false)
    }

    @Test
    fun localMaterialGcKeepsOnlyExactScopeClaimsWithDetailRoots() = runTest {
        verifyLocalMaterialGc(withDetail = true)
    }

    private suspend fun TestScope.verifyLocalMaterialGc(withDetail: Boolean) {
        val detail = fullDetail()
        val local = mediaItem("gc-local", "Local", listOf(MediaImage("gc-local-image"))).copy(isFavorite = false)
        val remote = mediaItem("gc-remote", "Remote").copy(isFavorite = false)
        val foreignServer = mediaItem("gc-foreign-server", "Foreign server").copy(isFavorite = false)
        val foreignUser = mediaItem("gc-foreign-user", "Foreign user").copy(isFavorite = false)
        val pending = mediaItem("gc-pending", "Pending").copy(isFavorite = false)
        val inFlight = mediaItem("gc-inflight", "InFlight").copy(isFavorite = false)
        val detailRoot = mediaItem(detail.ref.mediaId.value, detail.title, listOf(MediaImage("gc-detail-image")))
            .copy(type = MediaType.Series, isFavorite = false)
        val original = listOf(local, remote, foreignServer, foreignUser, pending, inFlight, detailRoot)
        val fresh = mediaItem("gc-fresh", "Fresh").copy(isFavorite = false)
        val datasource = CountingMediaDatasource(browseItems = original, detailResult = detail)
        val fixture = fixture(datasource = datasource, withSession = true)
        try {
            assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId, libraryId = libraryId)))
            if (withDetail) assertSuccess(fixture.repository.details(detail.ref))
            fixture.repository.cacheItemLibraryAttribution(serverId, mapOf(local.ref.mediaId to libraryId))
            assertSuccess(fixture.repository.setFavorite(local.ref, true))
            val acknowledged = fixture.pendingOperationStore.pendingOperations().single()
            fixture.pendingOperationStore.markInFlight(acknowledged.id)
            assertTrue(fixture.pendingOperationStore.completeFavorite(acknowledged.id, true, 2_000L))
            assertSuccess(fixture.repository.setFavorite(pending.ref, true))
            assertSuccess(fixture.repository.setFavorite(inFlight.ref, true))
            fixture.pendingOperationStore.markInFlight(fixture.pendingOperationStore.pendingOperations()
                .single { it.entityId == inFlight.ref.mediaId.value }.id)
            fixture.cache.cachedMediaLibraryMembershipQueries.insertOrIgnore(
                serverId.value, userId.value, remote.ref.mediaId.value)
            fixture.copyMaterialToScope(foreignServer.ref.mediaId.value, "other-server", userId.value)
            fixture.copyMaterialToScope(foreignUser.ref.mediaId.value, serverId.value, "other-user")
            // P5p.1（ADR-0069 §4.10）：准入不再要求库证据——pending/inFlight 的本地收藏在入队
            // 事务里同样建立 intent=1 声明（HEAD 上它们因无归属行被 MissingLibrary 挡在成员表外，
            // 故旧断言只有 gc-local）。
            assertEquals(
                listOf(inFlight.ref.mediaId.value, local.ref.mediaId.value, pending.ref.mediaId.value),
                fixture.cache.cachedMediaLibraryMembershipQueries
                    .selectLocallyOwnedMediaIds(serverId.value, userId.value).executeAsList(),
            )
            fixture.cache.cachedQueryResultQueries.deleteByUser(serverId.value, userId.value)
            datasource.browseItems = listOf(fresh)

            assertEquals(listOf(fresh.ref), assertSuccess(fixture.repository.browseOnce(
                MediaQuery(serverId, cachePolicy = CachePolicy.ForceRefresh))).map { it.ref })

            // P5o.1（ADR-0069 §4.8.1）：remote 在上方经 insertOrIgnore 落的是 intent=0 成员行。
            // 成员关系本身即 GC 根、与来源无关，故其材料同样被保留；「被回收」名单只剩
            // 跨 scope 材料（foreignServer / foreignUser——本 scope 无其成员行）。
            val kept = listOf(local, remote, pending, inFlight) + if (withDetail) listOf(detailRoot) else emptyList()
            for (item in original) {
                if (item in kept) {
                    val summary = assertSuccess(fixture.repository.cachedSummary(item.ref))
                    assertEquals(item.images, summary.images, "withDetail=$withDetail")
                    // remote 的收藏值是 browse 写入的 false（未被 setFavorite 触达）。
                    if (item != detailRoot && item != remote) assertTrue(summary.isFavorite)
                    assertEquals(1, fixture.cache.cachedMediaItemContributionQueries
                        .selectByMediaIds(serverId.value, userId.value, listOf(item.ref.mediaId.value)).executeAsList().size)
                    assertEquals(1, fixture.cache.cachedMediaUserStateQueries
                        .selectByMediaIds(serverId.value, userId.value, listOf(item.ref.mediaId.value)).executeAsList().size)
                } else {
                    assertIs<DomainError.NotFound>(assertFailure(fixture.repository.cachedSummary(item.ref)))
                    assertEquals(emptyList(), fixture.cache.cachedMediaItemContributionQueries
                        .selectByMediaIds(serverId.value, userId.value, listOf(item.ref.mediaId.value)).executeAsList())
                    assertEquals(emptyList(), fixture.cache.cachedMediaUserStateQueries
                        .selectByMediaIds(serverId.value, userId.value, listOf(item.ref.mediaId.value)).executeAsList())
                }
            }
            assertEquals(1, fixture.cache.cachedMediaItemQueries
                .selectByIds("other-server", userId.value, listOf(foreignServer.ref.mediaId.value)).executeAsList().size)
            assertEquals(1, fixture.cache.cachedMediaItemQueries
                .selectByIds(serverId.value, "other-user", listOf(foreignUser.ref.mediaId.value)).executeAsList().size)
            assertEquals(listOf(pending.ref.mediaId.value), fixture.pendingOperationStore.pendingOperations().map { it.entityId })
            assertEquals(listOf(inFlight.ref.mediaId.value), fixture.cache.pendingOperationQueries.selectInFlight().executeAsList().map { it.entity_id })
        } finally {
            fixture.driver.close()
        }
    }

    @Test
    fun localMaterialSurvivesQueryVersionRetirementWithoutDetailRoots() = runTest {
        verifyLocalMaterialVersionRetirement(withDetail = false)
    }

    @Test
    fun localMaterialSurvivesQueryVersionRetirementWithDetailRoots() = runTest {
        verifyLocalMaterialVersionRetirement(withDetail = true)
    }

    private suspend fun TestScope.verifyLocalMaterialVersionRetirement(withDetail: Boolean) {
        val detail = fullDetail()
        val local = mediaItem("version-local", "Local", listOf(MediaImage("version-local-image"))).copy(isFavorite = false)
        val remote = mediaItem("version-remote", "Remote", listOf(MediaImage("version-remote-image"))).copy(isFavorite = false)
        val detailRoot = mediaItem(detail.ref.mediaId.value, detail.title, listOf(MediaImage("version-detail-image")))
            .copy(type = MediaType.Series, isFavorite = false)
        val fresh = mediaItem("version-fresh", "Fresh").copy(isFavorite = false)
        val datasource = CountingMediaDatasource(browseItems = listOf(local, remote, detailRoot), detailResult = detail)
        val fixture = fixture(datasource = datasource, withSession = true)
        try {
            assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId)))
            if (withDetail) assertSuccess(fixture.repository.details(detail.ref))
            fixture.repository.cacheItemLibraryAttribution(serverId, mapOf(local.ref.mediaId to libraryId))
            assertSuccess(fixture.repository.setFavorite(local.ref, true))
            val intent = fixture.pendingOperationStore.pendingOperations().single()
            fixture.pendingOperationStore.markInFlight(intent.id)
            assertTrue(fixture.pendingOperationStore.completeFavorite(intent.id, true, 2_000L))
            val currentKey = fixture.cache.cachedMediaItemContributionQueries
                .selectByMediaIds(serverId.value, userId.value, listOf(local.ref.mediaId.value)).executeAsOne().source_key
            val oldKey = currentKey.replaceFirst(Regex(":v[0-9]+:"), ":v0:")
            assertFalse(oldKey == currentKey)
            for ((table, key) in listOf("CacheMetadata" to "cache_key", "CachedQueryResult" to "cache_key",
                "CachedMediaItemContribution" to "source_key", "CachedMediaImage" to "source_key")) {
                fixture.driver.execute(null, "UPDATE $table SET $key = ? WHERE $key = ?", 2) {
                    bindString(0, oldKey)
                    bindString(1, currentKey)
                }
            }
            datasource.browseItems = listOf(fresh)

            assertEquals(listOf(fresh.ref), assertSuccess(fixture.repository.browseOnce(
                MediaQuery(serverId, cachePolicy = CachePolicy.ForceRefresh))).map { it.ref })

            val summary = assertSuccess(fixture.repository.cachedSummary(local.ref))
            assertEquals(local.images, summary.images, "withDetail=$withDetail")
            assertTrue(summary.isFavorite)
            assertEquals(oldKey, fixture.cache.cachedMediaItemContributionQueries
                .selectByMediaIds(serverId.value, userId.value, listOf(local.ref.mediaId.value)).executeAsOne().source_key)
            assertIs<DomainError.NotFound>(assertFailure(fixture.repository.cachedSummary(remote.ref)))
            if (withDetail) assertEquals(detailRoot.images, assertSuccess(fixture.repository.cachedSummary(detailRoot.ref)).images)
            else assertIs<DomainError.NotFound>(assertFailure(fixture.repository.cachedSummary(detailRoot.ref)))
            assertEquals(0L, fixture.driver.singleLong("SELECT COUNT(*) FROM CacheMetadata WHERE cache_key LIKE '%:v0:%'"))
            assertEquals(0L, fixture.driver.singleLong("SELECT COUNT(*) FROM CachedQueryResult WHERE cache_key LIKE '%:v0:%'"))
        } finally {
            fixture.driver.close()
        }
    }

    /**
     * P5o.4 护栏 → P5p.2 改写（ADR-0069 §4.8.4 + §4.10）：清单不含 local ⇒ 本机声明不被观察
     * （intent=1 保留、行保留——sync 的成员删除只限 local_intent = 0）；清单外远端成员退休
     * （完整清单替换语义）。已确认的 committed 收藏被对账清零（清单 = 服务器真值；确认时刻
     * 早于本次响应，不受守卫保护）——有效收藏消失是设计行为，重收藏由队列/下次同步自愈。
     * 材料仍可读（摘要与图片不被 GC）。
     */
    @Test
    fun unobservedLocalMemberKeepsOwnershipAndStaysReadableAcrossListSync() = runTest {
        val local = mediaItem("local-retained", "Locally retained", listOf(MediaImage("retained-image")))
            .copy(isFavorite = false)
        val remoteOnly = mediaItem("remote-retired", "Remote only").copy(isFavorite = false)
        var now = 1_000L
        val datasource = CountingMediaDatasource(
            // 构造期 browse 写两条的摘要；两份清单都为空——local 与 remoteOnly 均不在服务器清单。
            browseItems = listOf(local, remoteOnly),
            watchHistoryItems = emptyList(),
            favoriteResults = emptyList(),
        )
        val fixture = fixture(datasource = datasource, withSession = true, clock = { now },
            storageContext = StandardTestDispatcher(testScheduler))
        assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId, mediaTypes = setOf(MediaType.Movie))))
        assertSuccess(fixture.repository.setFavorite(local.ref, favorite = true))
        val pending = fixture.pendingOperationStore.pendingOperations().single()
        fixture.pendingOperationStore.markInFlight(pending.id)
        assertTrue(fixture.pendingOperationStore.completeFavorite(pending.id, favorite = true, responseReceivedAtEpochMs = 2_000L))
        assertEquals(emptyList(), fixture.pendingOperationStore.pendingOperations())
        // 既有远端成员（清单外）：P5p.2 替换语义下应退休。
        fixture.cache.cachedMediaLibraryMembershipQueries.insertOrIgnore(
            serverId.value, userId.value, remoteOnly.ref.mediaId.value)
        seedDualAxisWatermarks(fixture)

        now = 3_000L
        assertSuccess(fixture.repository.synchronizeLibraryMembership(serverId))

        // 未被清单观察：local 的本地所有权声明保持 intent=1、行保留。
        assertEquals(1L, fixture.driver.singleLong(
            "SELECT local_intent FROM CachedMediaLibraryMembership WHERE media_id = 'local-retained'"))
        // 清单外远端成员退休（P5p.2：完整清单替换）。
        assertEquals(0L, fixture.driver.singleLong(
            "SELECT COUNT(*) FROM CachedMediaLibraryMembership WHERE media_id = 'remote-retired'"))
        assertEquals(listOf(local.ref.mediaId), MediaMembershipStore(fixture.cache).allMediaIds(serverId, userId))
        // committed 收藏被对账清零（确认早于响应，2_000 < 3_000）：有效态 false，收藏派生为空。
        assertEquals(0L, fixture.driver.singleLong(
            "SELECT is_favorite FROM CachedMediaUserState WHERE media_id = 'local-retained'"))
        assertEquals(
            emptyList(),
            assertSuccess(fixture.repository.favoritesOnce(
                MediaQuery(serverId, mediaTypes = setOf(MediaType.Movie), cachePolicy = CachePolicy.CacheOnly),
            )),
        )
        // 材料仍可读：摘要与图片不被 GC，重新本地收藏的准入材料完整。
        val summary = assertSuccess(fixture.repository.cachedSummary(local.ref))
        assertEquals(local.images, summary.images)
        assertFalse(summary.isFavorite)
    }

    @Test
    fun localWatchedWriteAddsMemberWithoutInitializingProjection() = runTest {
        val item = mediaItem("local-watched", "Local watched").copy(isFavorite = false)
        val datasource = CountingMediaDatasource(browseItems = listOf(item))
        val bus = RecordingDataChangeBus()
        val fixture = fixture(datasource = datasource, withSession = true, dataChangeBus = bus)
        assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId)))
        fixture.repository.cacheItemLibraryAttribution(serverId, mapOf(item.ref.mediaId to libraryId))
        bus.recorded.clear()
        val calls = datasource.totalCacheableCalls + datasource.detailsCalls

        assertSuccess(fixture.userDataUseCase().markWatched(item.ref))

        val members = MediaMembershipStore(fixture.cache)
        assertEquals(listOf(item.ref.mediaId), members.allMediaIds(serverId, userId))
        assertEquals(MediaSyncWatermark(null), members.watermark(serverId, userId))
        assertEquals("Watched", fixture.pendingOperationStore.pendingOperations().single().payload)
        assertEquals(listOf(DataChangeEvent.WatchedChanged(item.ref, true)), bus.recorded.toList())
        assertEquals(WatchStatus.Watched, assertSuccess(fixture.repository.cachedSummary(item.ref)).watchedState?.status)
        assertSuccess(fixture.userDataUseCase().markUnwatched(item.ref))
        assertEquals(listOf(item.ref.mediaId), members.allMediaIds(serverId, userId))
        assertEquals("Unwatched", fixture.pendingOperationStore.pendingOperations().single().payload)
        assertEquals(calls, datasource.totalCacheableCalls + datasource.detailsCalls)
    }

    @Test
    fun localFavoriteMemberFailureRollsBackIntentAndSignalsOnFileDatabase() = runTest {
        verifyLocalWriteRollback(watched = false, failingTable = "CachedMediaLibraryMembership")
    }

    @Test
    fun localWatchedMemberFailureRollsBackIntentAndSignalsOnFileDatabase() = runTest {
        verifyLocalWriteRollback(watched = true, failingTable = "CachedMediaLibraryMembership")
    }

    @Test
    fun localIntentFailureCannotLeaveMemberOnFileDatabase() = runTest {
        verifyLocalWriteRollback(watched = false, failingTable = "PendingOperation")
        verifyLocalWriteRollback(watched = true, failingTable = "PendingOperation")
    }

    @Test
    fun localMembershipFailureRestoresCoalescedIntentAndExistingClaim() = runTest {
        for (watched in listOf(false, true)) {
            var now = 1_000L
            val item = mediaItem("local-coalesced", "Local coalesced").copy(isFavorite = false)
            val bus = RecordingDataChangeBus()
            val fixture = fixture(datasource = CountingMediaDatasource(browseItems = listOf(item)),
                withSession = true, clock = { now }, dataChangeBus = bus,
                driverFactory = { JdbcSqliteDriver("jdbc:sqlite:${createTempDirectory("p5h-coalescing").resolve("cache.db")}") })
            try {
                assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId)))
                fixture.repository.cacheItemLibraryAttribution(serverId, mapOf(item.ref.mediaId to libraryId))
                assertSuccess(fixture.writeLocalTestIntent(item.ref, watched, value = true))
                val first = fixture.pendingOperationStore.pendingOperations().single()
                fixture.pendingOperationStore.markInFlight(first.id)
                fixture.pendingOperationStore.markRetry(first.id, 9_000L, "NetworkFailure", "fixture")
                val previous = fixture.pendingOperationStore.pendingOperations().single()
                bus.recorded.clear()
                now = 2_000L
                fixture.driver.execute(null,
                    "CREATE TRIGGER p5h_member_abort BEFORE INSERT ON CachedMediaLibraryMembership BEGIN SELECT RAISE(ABORT, 'p5h member failure'); END;",
                    0, null)

                assertFailure(fixture.writeLocalTestIntent(item.ref, watched, value = false))

                assertEquals(previous, fixture.pendingOperationStore.pendingOperations().single())
                assertEquals(listOf(item.ref.mediaId), MediaMembershipStore(fixture.cache).allMediaIds(serverId, userId))
                assertEquals(1L, fixture.driver.singleLong("SELECT local_intent FROM CachedMediaLibraryMembership"))
                assertEquals(emptyList(), bus.recorded.toList())
                val summary = assertSuccess(fixture.repository.cachedSummary(item.ref))
                if (watched) assertEquals(WatchStatus.Watched, summary.watchedState?.status) else assertTrue(summary.isFavorite)
            } finally {
                fixture.driver.close()
            }
        }
    }

    /**
     * P5p.5b 判定树适配：原 `localMembershipRequiresIndependentReadableSummaryAndLogsSkips`
     * 缓存了剧集详情再 markWatched——.5b 后该集会被派生准入（AddedFromSeriesDetail），原断言
     * 前提失效。改为**不缓存任何剧集上下文**（无详情、无摘要）：SetWatched 路径仍
     * MissingSummary，日志卫生断言（LogDomain.Playback + 不携带 media id）不变。
     * SetFavorite 路径的对应护栏见 `episodeWithoutAnyCachedContextStillSkipsAsMissingSummary`。
     */
    @Test
    fun watchedWithoutAnyCachedContextStillSkipsAsMissingSummaryAndLogsSkip() = runTest {
        val detail = fullDetail()
        val logger = RecordingAppLogger()
        val fixture = fixture(datasource = CountingMediaDatasource(), withSession = true, logger = logger)
        val ref = MediaRef(serverId, detail.episodes.first().id)
        logger.entries.clear()

        assertSuccess(fixture.userDataUseCase().markWatched(ref))

        assertEquals(emptyList(), MediaMembershipStore(fixture.cache).allMediaIds(serverId, userId))
        assertEquals(emptyList(), fixture.cache.cachedMediaItemQueries.selectByIds(serverId.value, userId.value, listOf(ref.mediaId.value)).executeAsList())
        assertEquals(1, fixture.pendingOperationStore.pendingOperations().size)
        // P5p.5a：入队 Debug 日志同 tag——跳过日志按 Warning 级别区分。
        val log = logger.entries.single { it.tag == "PendingOperationStore" && it.level == LogLevel.Warning }
        assertTrue(log.message.contains("reason=MissingSummary"))
        assertEquals(LogDomain.Playback, log.context?.domain)
        // P5p.1：并入已删 localMembershipRejectsUnconfirmedParentIds 的日志卫生护栏——
        // 跳过日志不得携带 media id（消息模板只有 reason/kind，无插值点）。
        assertFalse(log.message.contains(ref.mediaId.value))
    }

    @Test
    fun localMembershipRejectsCorruptSummaryAndCanonicalImage() = runTest {
        for (corruption in listOf("UPDATE CachedMediaItem SET type = 'invalid-type'", "UPDATE CachedMediaImage SET kind = 'invalid-kind'")) {
            val item = mediaItem("corrupt-local", "Corrupt local", listOf(MediaImage("fixture-image"))).copy(isFavorite = false)
            val logger = RecordingAppLogger()
            val fixture = fixture(datasource = CountingMediaDatasource(browseItems = listOf(item)), withSession = true, logger = logger)
            assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId)))
            fixture.repository.cacheItemLibraryAttribution(serverId, mapOf(item.ref.mediaId to libraryId))
            fixture.driver.execute(null, corruption, 0, null)
            logger.entries.clear()

            assertSuccess(fixture.repository.setFavorite(item.ref, true))

            assertEquals(emptyList(), MediaMembershipStore(fixture.cache).allMediaIds(serverId, userId))
            assertEquals(1, fixture.pendingOperationStore.pendingOperations().size)
            // P5p.5a：入队 Debug 日志同 tag——跳过日志按 Warning 级别区分。
            assertTrue(logger.entries.single { it.tag == "PendingOperationStore" && it.level == LogLevel.Warning }.message.contains("reason=CorruptSummary"))
        }
    }

    /**
     * P5o.4（ADR-0069 §4.8.4）：远端 upsert 观察到该媒体即释放其本地所有权（intent 1→0），
     * 且释放幂等。原 P5h 测试 localMembershipOwnershipSurvivesRemoteUpsertAndIsIdempotent
     * 断言「远端 upsert 后 intent 仍为 1」，编码的正是被本次推翻的「增量不降级」语义。
     */
    @Test
    fun remoteUpsertReleasesLocalOwnershipIdempotently() = runTest {
        for (remoteFirst in listOf(false, true)) {
            val item = mediaItem("overlapping-owner", "Overlapping owner").copy(isFavorite = false)
            val fixture = fixture(datasource = CountingMediaDatasource(browseItems = listOf(item)), withSession = true)
            assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId)))
            fixture.repository.cacheItemLibraryAttribution(serverId, mapOf(item.ref.mediaId to libraryId))
            val store = MediaMembershipStore(fixture.cache)
            val remote = listOf(item.ref.mediaId)
            if (remoteFirst) store.replaceMembersAndWatermark(serverId, userId, remote, MediaSyncWatermark(null), 1L)
            assertSuccess(fixture.repository.setFavorite(item.ref, true))
            assertSuccess(fixture.repository.setFavorite(item.ref, false))
            // 前置（remoteFirst=false 变体）：任何 upsert 之前 intent==1——本地写入与其队列
            // 状态本身不释放所有权，释放只来自 sync 路径的观察。
            if (!remoteFirst) {
                assertEquals(1L, fixture.driver.singleLong("SELECT local_intent FROM CachedMediaLibraryMembership"),
                    "队列确认本身不释放本地所有权")
            }
            store.replaceMembersAndWatermark(serverId, userId, remote, MediaSyncWatermark(null), 2L)

            assertEquals(0L, fixture.driver.singleLong("SELECT local_intent FROM CachedMediaLibraryMembership"))
            assertEquals(1L, fixture.driver.singleLong("SELECT COUNT(*) FROM CachedMediaLibraryMembership"))
            assertEquals(listOf(item.ref.mediaId), store.allMediaIds(serverId, userId))
            // 幂等：重复 upsert 不产生第二行，也不影响已释放的 intent。
            store.replaceMembersAndWatermark(serverId, userId, remote, MediaSyncWatermark(null), 3L)
            assertEquals(1L, fixture.driver.singleLong("SELECT COUNT(*) FROM CachedMediaLibraryMembership"))
            assertEquals(0L, fixture.driver.singleLong("SELECT local_intent FROM CachedMediaLibraryMembership"))
            assertFalse(assertSuccess(fixture.repository.cachedSummary(item.ref)).isFavorite)
        }
    }

    /**
     * P5o.4 测试共用构造：建立一条**已确认**的本地所有权声明。流程与原 P5h 测试
     * fullMembershipEnumerationTransfersObservedLocalOwnership… 的本地声明构造一致：
     * libraries（种 CachedLibrary，供准入认证与增量枚举的库清单）→ browse（写摘要）→
     * setFavorite(true) → markInFlight → completeFavorite → 断言 local_intent = 1。
     */
    private suspend fun TestScope.establishConfirmedLocalClaim(
        datasource: CountingMediaDatasource,
        item: MediaItem,
    ): Fixture {
        val fixture = fixture(datasource = datasource, withSession = true, storageContext = StandardTestDispatcher(testScheduler))
        assertSuccess(fixture.repository.libraries(LibraryQuery(serverId)))
        assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId, mediaTypes = setOf(MediaType.Movie))))
        assertSuccess(fixture.repository.setFavorite(item.ref, favorite = true))
        val pending = fixture.pendingOperationStore.pendingOperations().single()
        fixture.pendingOperationStore.markInFlight(pending.id)
        assertTrue(fixture.pendingOperationStore.completeFavorite(pending.id, favorite = true, responseReceivedAtEpochMs = 2_000L))
        assertEquals(1L, fixture.driver.singleLong(
            "SELECT COUNT(*) FROM CachedMediaLibraryMembership WHERE local_intent = 1"))
        return fixture
    }

    /** 预种双轴水位 + user 标记，使 sync 走两条增量路径（不 bootstrap）。 */
    private fun seedDualAxisWatermarks(fixture: Fixture) {
        MediaMembershipStore(fixture.cache).writeWatermark(
            serverId, userId,
            MediaSyncWatermark(MembershipSyncWatermark(Instant.parse("2026-08-20T00:00:00Z"))),
        )
        fixture.cache.cacheMetadataQueries.upsert(
            "membership:server-1:user-1:user-episode-baseline:v1", serverId.value, userId.value,
            "membership:server-1:user-1:user-episode-baseline:v1", 1_000L)
    }

    /**
     * P5o.4 主判据（ADR-0069 §4.8.4）→ P5p.2 改写（§4.10）：观察源从 metadata 增量改为
     * **收藏清单**——清单观察到本地声明的媒体 ⇒ 同一事务内释放其本地所有权（local_intent
     * 1→0），成员行保留（insertOrIgnore 命中同 PK，仍 1 行），已确认的用户态不受释放影响
     * （确认时刻晚于响应或仍在清单 ⇒ 守卫/清单保护其 committed 收藏）。
     */
    @Test
    fun listObservationReleasesObservedLocalOwnership() = runTest {
        val local = mediaItem("ownership-handoff", "Ownership handoff").copy(isFavorite = false)
        val datasource = CountingMediaDatasource(
            // 构造期 browse（establishConfirmedLocalClaim 的准入材料）；观察来自收藏清单。
            browseItems = listOf(local),
            watchHistoryItems = emptyList(),
            favoriteResults = listOf(SearchResult.Media(mediaItem("ownership-handoff", "Ownership handoff"))),
            activityServerDate = Instant.parse("2026-09-01T08:00:00Z"),
        )
        val fixture = establishConfirmedLocalClaim(datasource, local)
        seedDualAxisWatermarks(fixture)

        assertSuccess(fixture.repository.synchronizeLibraryMembership(serverId))

        assertEquals(0L, fixture.driver.singleLong(
            "SELECT COUNT(*) FROM CachedMediaLibraryMembership WHERE media_id = 'ownership-handoff' AND local_intent = 1",
        ))
        assertEquals(1L, fixture.driver.singleLong("SELECT COUNT(*) FROM CachedMediaLibraryMembership"))
        assertEquals(listOf(local.ref.mediaId), MediaMembershipStore(fixture.cache).allMediaIds(serverId, userId))
        val favorite = assertSuccess(fixture.repository.favoritesOnce(
            MediaQuery(serverId, mediaTypes = setOf(MediaType.Movie), cachePolicy = CachePolicy.CacheOnly),
        )).single() as SearchResult.Media
        assertEquals(local.ref, favorite.item.ref)
        assertTrue(favorite.item.isFavorite)
    }

    /** P5o.4 护栏 a：user 轴（bootstrap）的观察同样释放本地所有权，不得依赖 metadata 轴。 */
    @Test
    fun userAxisObservationReleasesLocalOwnership() = runTest {
        val local = mediaItem("user-axis-handoff", "User axis handoff").copy(isFavorite = false)
        val datasource = CountingMediaDatasource(
            libraryItems = listOf(library(libraryId.value, "Local library")),
            // 构造期 browse（establishConfirmedLocalClaim 的准入材料）返回 local；
            // 观察只能来自 Resume 清单（watchHistory）。
            browseQueryHandler = { query ->
                val items = listOf(local).filter { query.mediaTypes.isEmpty() || it.type in query.mediaTypes }
                DatasourceResult.Success(
                    PagedResult(items, totalRecordCount = items.size),
                    serverDate = Instant.parse("2026-09-01T08:00:00Z"),
                )
            },
            watchHistoryItems = listOf(local),
            activityServerDate = Instant.parse("2026-09-01T08:00:00Z"),
        )
        val fixture = establishConfirmedLocalClaim(datasource, local)
        // 只预种 metadata 水位：user 轴为 null ⇒ bootstrap。
        MediaMembershipStore(fixture.cache).writeWatermark(
            serverId, userId,
            MediaSyncWatermark(MembershipSyncWatermark(Instant.parse("2026-08-20T00:00:00Z"))),
        )

        assertSuccess(fixture.repository.synchronizeLibraryMembership(serverId))

        assertEquals(0L, fixture.driver.singleLong(
            "SELECT COUNT(*) FROM CachedMediaLibraryMembership WHERE media_id = 'user-axis-handoff' AND local_intent = 1",
        ))
        assertEquals(1L, fixture.driver.singleLong("SELECT COUNT(*) FROM CachedMediaLibraryMembership"))
        assertEquals(listOf(local.ref.mediaId), MediaMembershipStore(fixture.cache).allMediaIds(serverId, userId))
        val favorite = assertSuccess(fixture.repository.favoritesOnce(
            MediaQuery(serverId, mediaTypes = setOf(MediaType.Movie), cachePolicy = CachePolicy.CacheOnly),
        )).single() as SearchResult.Media
        assertEquals(local.ref, favorite.item.ref)
        assertTrue(favorite.item.isFavorite)
    }

    /**
     * P5o.4 护栏 c：释放语句按 [MediaSummaryBatchSize] 分批——K 个观察 id 恰好 ⌈K/900⌉ 条
     * UPDATE，空集零语句；无本地行也要执行（语句数与是否有 intent=1 行无关）。
     */
    @Test
    fun ownershipReleaseIsBatchedPerNineHundredObservedIds() = runTest {
        val recorder = SqlStatementRecorder()
        val fixture = fixture(withSession = true, statementRecorder = recorder)
        try {
            val store = MediaMembershipStore(fixture.cache)
            for (k in listOf(0, MediaSummaryBatchSize, MediaSummaryBatchSize + 1, 2 * MediaSummaryBatchSize + 1)) {
                recorder.reset()
                val ids = (0 until k).map { MediaId("release-batch-$k-$it") }
                store.replaceMembersAndWatermark(
                    serverId, userId, ids,
                    MediaSyncWatermark(null), 1_000L,
                )
                val releaseStatements = recorder.statements
                    .filter { it.sql.contains("UPDATE CachedMediaLibraryMembership") }
                assertEquals(ceilDiv(k, MediaSummaryBatchSize), releaseStatements.size,
                    "K=$k：释放语句数必须是 ⌈K/${MediaSummaryBatchSize}⌉，不得退化成逐条或一条不分批")
            }
        } finally {
            fixture.driver.close()
        }
    }

    @Test
    fun localMembershipClaimsFollowExplicitCacheClearButIntentsSurvive() = runTest {
        for (clear in listOf("server", "user", "all")) {
            val item = mediaItem("clear-local", "Clear local").copy(isFavorite = false)
            val fixture = fixture(datasource = CountingMediaDatasource(browseItems = listOf(item)), withSession = true)
            assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId)))
            fixture.repository.cacheItemLibraryAttribution(serverId, mapOf(item.ref.mediaId to libraryId))
            assertSuccess(fixture.repository.setFavorite(item.ref, true))
            assertEquals(listOf(item.ref.mediaId), MediaMembershipStore(fixture.cache).allMediaIds(serverId, userId))

            when (clear) {
                "server" -> fixture.sqlCacheLifecycle.invalidateServer(serverId)
                "user" -> fixture.sqlCacheLifecycle.invalidateUser(serverId, userId)
                "all" -> fixture.sqlCacheLifecycle.clearAll()
            }

            assertEquals(emptyList(), MediaMembershipStore(fixture.cache).allMediaIds(serverId, userId))
            assertEquals(0L, fixture.driver.singleLong("SELECT COUNT(*) FROM CachedMediaItem"))
            assertEquals(1, fixture.pendingOperationStore.pendingOperations().size)
        }
    }

    @Test
    fun remoteMemberSummaryIsProtectedFromGcWithoutSnapshotOrPendingOperation() = runTest {
        // P5o.1 主判据（ADR-0069 §4.8.1）：成员关系本身即 GC 根，与来源无关。user 轴写入的远端成员
        // （local_intent=0）在条目不在任何 CachedQueryResult 快照、也无 Pending/InFlight 操作时，
        // 必须仍能保护四表行。旧谓词只认 local_intent=1，四表行会被 GC 删掉，readDerivedItems 随即
        // 报 Corrupt("Membership references missing media row")，收藏/继续观看整体不可读。
        val item = mediaItem("remote-member", "Remote member", listOf(MediaImage("remote-member-image")))
        val fixture = fixture(datasource = CountingMediaDatasource(browseItems = listOf(item)), withSession = true)
        try {
            // user 轴同步路径先落成员与水位（insertOrIgnore → local_intent=0；metadata 水位使投影
            // 就绪，这也是 P5o.3 去掉全量枚举后 metadata 轴仍会写的形态）。
            MediaMembershipStore(fixture.cache).replaceMembersAndWatermark(
                serverId,
                userId,
                listOf(item.ref.mediaId),
                MediaSyncWatermark(MembershipSyncWatermark(Instant.fromEpochMilliseconds(1_000L))),
                1_000L,
            )
            // 生产写入路径建立四表行（Item / Contribution / UserState / Image）。
            assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId)))
            // 撤掉快照兜底：生产对应快照 family 退休（retireOlderQueryVersions 删 CachedQueryResult 行）。
            fixture.driver.execute(null,
                "DELETE FROM CachedQueryResult WHERE server_id = ? AND user_id = ?", 2) {
                bindString(0, serverId.value)
                bindString(1, userId.value)
            }
            // 前提核对：无快照、无 pending、无 detail 根；成员行在且确实是远端来源。
            assertEquals(0L, fixture.driver.singleLong("SELECT COUNT(*) FROM CachedQueryResult"))
            assertEquals(0L, fixture.driver.singleLong("SELECT COUNT(*) FROM PendingOperation"))
            assertEquals(0L, fixture.driver.singleLong("SELECT COUNT(*) FROM CachedMediaDetail"))
            assertEquals(1L, fixture.driver.singleLong("SELECT COUNT(*) FROM CachedMediaLibraryMembership"))
            assertEquals(0L, fixture.driver.singleLong(
                "SELECT COUNT(*) FROM CachedMediaLibraryMembership WHERE local_intent = 1"))
            assertEquals(1L, fixture.driver.singleLong("SELECT COUNT(*) FROM CachedMediaItem WHERE media_id = 'remote-member'"))
            assertEquals(1L, fixture.driver.singleLong("SELECT COUNT(*) FROM CachedMediaItemContribution WHERE media_id = 'remote-member'"))
            assertEquals(1L, fixture.driver.singleLong("SELECT COUNT(*) FROM CachedMediaUserState WHERE media_id = 'remote-member'"))
            assertEquals(1L, fixture.driver.singleLong("SELECT COUNT(*) FROM CachedMediaImage WHERE owner_id = 'remote-member'"))

            // 触发引用安全 GC：用另一个 cacheKey 的空结果 browse（datasource 按请求 libraryId 过滤，
            // gc-trigger 库恒空）。刻意不用写入条目的那个 key——同 key 替换会经快照退休路径删贡献行，
            // 那是另一条语义，与本判据无关。
            assertSuccess(fixture.repository.browseOnce(
                MediaQuery(serverId, libraryId = LibraryId("gc-trigger"), cachePolicy = CachePolicy.ForceRefresh)))

            // 四表行必须全部仍在：成员关系本身即 GC 根，与来源无关。
            assertEquals(1L, fixture.driver.singleLong("SELECT COUNT(*) FROM CachedMediaItem WHERE media_id = 'remote-member'"))
            assertEquals(1L, fixture.driver.singleLong("SELECT COUNT(*) FROM CachedMediaItemContribution WHERE media_id = 'remote-member'"))
            assertEquals(1L, fixture.driver.singleLong("SELECT COUNT(*) FROM CachedMediaUserState WHERE media_id = 'remote-member'"))
            assertEquals(1L, fixture.driver.singleLong("SELECT COUNT(*) FROM CachedMediaImage WHERE owner_id = 'remote-member'"))

            // 派生读必须 Hit：红态此处是 Corrupt("Membership references missing media row: remote-member")
            // 经 CacheOnly 收敛为 NotFound，收藏列表不可读。
            val favorites = assertSuccess(fixture.repository.favoritesOnce(
                MediaQuery(serverId, mediaTypes = setOf(MediaType.Movie), cachePolicy = CachePolicy.CacheOnly)))
            assertEquals(listOf(item.ref), favorites.map { (it as SearchResult.Media).item.ref })
        } finally {
            fixture.driver.close()
        }
    }

    @Test
    fun orphanWithoutMembershipSnapshotOrPendingIsStillCollected() = runTest {
        // P5o.1 反向护栏：无成员行、无快照、无 pending 的孤儿条目仍必须被 GC 回收——
        // 防止「成员保护」被放宽成「永不删除」。
        val item = mediaItem("gc-orphan", "GC orphan", listOf(MediaImage("gc-orphan-image")))
        val fixture = fixture(datasource = CountingMediaDatasource(browseItems = listOf(item)), withSession = true)
        try {
            assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId)))
            fixture.driver.execute(null,
                "DELETE FROM CachedQueryResult WHERE server_id = ? AND user_id = ?", 2) {
                bindString(0, serverId.value)
                bindString(1, userId.value)
            }
            assertEquals(0L, fixture.driver.singleLong("SELECT COUNT(*) FROM CachedQueryResult"))
            assertEquals(0L, fixture.driver.singleLong("SELECT COUNT(*) FROM CachedMediaLibraryMembership"))
            assertEquals(0L, fixture.driver.singleLong("SELECT COUNT(*) FROM PendingOperation"))

            assertSuccess(fixture.repository.browseOnce(
                MediaQuery(serverId, libraryId = LibraryId("gc-trigger"), cachePolicy = CachePolicy.ForceRefresh)))

            assertEquals(0L, fixture.driver.singleLong("SELECT COUNT(*) FROM CachedMediaItem WHERE media_id = 'gc-orphan'"))
            assertEquals(0L, fixture.driver.singleLong("SELECT COUNT(*) FROM CachedMediaItemContribution WHERE media_id = 'gc-orphan'"))
            assertEquals(0L, fixture.driver.singleLong("SELECT COUNT(*) FROM CachedMediaUserState WHERE media_id = 'gc-orphan'"))
            assertEquals(0L, fixture.driver.singleLong("SELECT COUNT(*) FROM CachedMediaImage WHERE owner_id = 'gc-orphan'"))
        } finally {
            fixture.driver.close()
        }
    }

    @Test
    fun gcRootRetiresWithMembershipRow() = runTest {
        // P5o.1 护栏：GC 根随成员退休而退休。成员行在 ⇒ 四表行存活；成员行消失（P5o.4 起
        // sync 路径不再删除成员，此处以直删 SQL 模拟显式清除）⇒ 同条目下一次 GC 可回收。
        val item = mediaItem("retiring-member", "Retiring member", listOf(MediaImage("retiring-member-image")))
        val fixture = fixture(datasource = CountingMediaDatasource(browseItems = listOf(item)), withSession = true)
        try {
            MediaMembershipStore(fixture.cache).replaceMembersAndWatermark(
                serverId,
                userId,
                listOf(item.ref.mediaId),
                MediaSyncWatermark(MembershipSyncWatermark(Instant.fromEpochMilliseconds(1_000L))),
                1_000L,
            )
            assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId)))
            fixture.driver.execute(null,
                "DELETE FROM CachedQueryResult WHERE server_id = ? AND user_id = ?", 2) {
                bindString(0, serverId.value)
                bindString(1, userId.value)
            }

            // 第一次 GC：成员行在，四表行必须存活。
            assertSuccess(fixture.repository.browseOnce(
                MediaQuery(serverId, libraryId = LibraryId("gc-trigger"), cachePolicy = CachePolicy.ForceRefresh)))
            assertEquals(1L, fixture.driver.singleLong("SELECT COUNT(*) FROM CachedMediaItem WHERE media_id = 'retiring-member'"))
            assertEquals(1L, fixture.driver.singleLong("SELECT COUNT(*) FROM CachedMediaItemContribution WHERE media_id = 'retiring-member'"))
            assertEquals(1L, fixture.driver.singleLong("SELECT COUNT(*) FROM CachedMediaUserState WHERE media_id = 'retiring-member'"))
            assertEquals(1L, fixture.driver.singleLong("SELECT COUNT(*) FROM CachedMediaImage WHERE owner_id = 'retiring-member'"))

            // 成员退休：模拟显式清除删掉成员行（sync 路径只 insertOrIgnore，不删除成员）。
            fixture.driver.execute(null,
                "DELETE FROM CachedMediaLibraryMembership WHERE server_id = ? AND user_id = ?", 2) {
                bindString(0, serverId.value)
                bindString(1, userId.value)
            }
            assertEquals(0L, fixture.driver.singleLong("SELECT COUNT(*) FROM CachedMediaLibraryMembership"))

            // 第二次 GC：无成员、无快照、无 pending ⇒ 四表行回收。
            assertSuccess(fixture.repository.browseOnce(
                MediaQuery(serverId, libraryId = LibraryId("gc-trigger"), cachePolicy = CachePolicy.ForceRefresh)))
            assertEquals(0L, fixture.driver.singleLong("SELECT COUNT(*) FROM CachedMediaItem WHERE media_id = 'retiring-member'"))
            assertEquals(0L, fixture.driver.singleLong("SELECT COUNT(*) FROM CachedMediaItemContribution WHERE media_id = 'retiring-member'"))
            assertEquals(0L, fixture.driver.singleLong("SELECT COUNT(*) FROM CachedMediaUserState WHERE media_id = 'retiring-member'"))
            assertEquals(0L, fixture.driver.singleLong("SELECT COUNT(*) FROM CachedMediaImage WHERE owner_id = 'retiring-member'"))
        } finally {
            fixture.driver.close()
        }
    }

    @Test
    fun productionSessionHookInitializesMembershipWithoutDirectSyncCall() = runTest {
        // P5o.3 换种数方式：原测试经全量枚举把 item 种进成员表；改为经 user bootstrap
        // （watchHistory 返回 item）种入，断言不变。
        val item = mediaItem("production-hook-favorite", "Production Hook Favorite").copy(isFavorite = false)
        val datasource = CountingMediaDatasource(
            watchHistoryItems = listOf(item),
            activityServerDate = Instant.parse("2026-08-30T07:30:51Z"),
        )
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            refreshScope = CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        )
        assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId)))

        // This is the same callback invoked by RealServerRepository after durable login/session restore.
        fixture.repository.onSessionUpdated(serverId)

        fixture.pendingOperationStore.enqueue(
            PendingOperationInput("server-1", "user-1", item.ref.mediaId.value, PendingOperationKind.SetFavorite, "true"),
        )
        val favorites = assertSuccess(
            fixture.repository.favoritesOnce(
                MediaQuery(serverId, mediaTypes = setOf(MediaType.Movie), cachePolicy = CachePolicy.CacheOnly),
            ),
        )
        assertEquals(listOf(item.ref.mediaId.value), favorites.map { (it as SearchResult.Media).item.ref.mediaId.value })
    }

    /**
     * `.4` 主判据：一次成员投影同步的「开始 → 两次取数 → 引用清理 → 成功」必须共享同一个 traceId。
     *
     * 在此之前整条同步没有 trace 作用域，实测一次同步在查看器里散成 6 个以上互不相干的顶层条目
     * （开始/成功素行、引用清理素行、协调器素行、以及「获取继续观看」「获取收藏列表」两个孤儿节点）。
     * 两次取数经 datasource 调用，故由 [CountingMediaDatasource] 就地观察其协程 traceId。
     */
    @Test
    fun membershipSyncSharesOneTraceFromStartToFinish() = runTest {
        val item = mediaItem("membership-trace-item", "Membership trace item").copy(isFavorite = false)
        val logger = RecordingAppLogger()
        val datasource = CountingMediaDatasource(
            watchHistoryItems = listOf(item),
            activityServerDate = Instant.parse("2026-08-30T07:30:51Z"),
        )
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            logger = logger,
            refreshScope = CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        )

        fixture.repository.onSessionUpdated(serverId)
        testScheduler.runCurrent()

        val started = logger.entries.single {
            it.context?.extras?.get(LogContext.EXTRA_MEMBERSHIP_SYNC_STATUS) == LogContext.MEMBERSHIP_SYNC_STARTED
        }
        val succeeded = logger.entries.single {
            it.context?.extras?.get(LogContext.EXTRA_MEMBERSHIP_SYNC_STATUS) == LogContext.MEMBERSHIP_SYNC_SUCCEEDED
        }
        val gcEntries = logger.entries.filter {
            it.context?.extras?.get(LogContext.EXTRA_CACHE_GC_ACTION) == "reference_safe_scope_gc"
        }
        assertTrue(gcEntries.isNotEmpty(), "成员同步必须产生引用安全清理日志（它是同一条写入点在同步作用域下的表现）")

        val traceIds = listOf(
            started.traceId,
            datasource.watchHistoryTraceId,
            datasource.favoritesTraceId,
            gcEntries.last().traceId,
            succeeded.traceId,
        )
        assertTrue(
            traceIds.all { it != null },
            "开始 / 两次取数 / 引用清理 / 成功五处都必须带 traceId，为 null 时它们在查看器里裂成互不相干的条目：$traceIds",
        )
        assertEquals(1, traceIds.toSet().size, "成员同步全程必须共享同一 traceId：$traceIds")
    }

    /**
     * `.4` 护栏：trace 的粒度是**单台服务器的一次同步**，不是「一次会话恢复」。两台服务器各调一次
     * `onSessionUpdated` 必须各持独立 trace，否则它们的日志会并进同一个操作节点、彼此失去边界。
     */
    @Test
    fun concurrentServerSyncsDoNotShareATrace() = runTest {
        val logger = RecordingAppLogger()
        val datasource = CountingMediaDatasource()
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            logger = logger,
            refreshScope = CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        )

        fixture.repository.onSessionUpdated(serverId)
        fixture.repository.onSessionUpdated(ServerId("server-2"))
        testScheduler.runCurrent()

        val traceIds = logger.entries
            .filter {
                it.context?.extras?.get(LogContext.EXTRA_MEMBERSHIP_SYNC_STATUS) == LogContext.MEMBERSHIP_SYNC_STARTED
            }
            .map { it.traceId }
        assertEquals(2, traceIds.size, "两台服务器各应留一条 started 日志：$traceIds")
        assertTrue(traceIds.all { it != null }, "两台服务器的同步都必须带 traceId：$traceIds")
        assertNotEquals(traceIds[0], traceIds[1], "两台服务器的同步必须各自持有独立 trace：$traceIds")
    }

    /**
     * `.8` 主判据（写入口一）：[CachingMediaRepository.setFavorite] 必须自建 trace。
     *
     * 它是**本地收藏写入的入口**，其 P5p.5a 入队留证日志此前没有 trace 作用域——同文件全部读路径都包了
     * `withNewTrace`，唯独两处写入口（本处与 `RealMediaUserDataUseCase.writeWatchState`）漏掉，真机实测
     * 这两处贡献了本次运行剩余 10 条素行中的 3 条。红态：入队日志的 `traceId` 为 null。
     */
    @Test
    fun setFavoriteEnqueueLogOpensATrace() = runTest {
        val item = mediaItem("favorite-trace-item", "Favorite trace item").copy(isFavorite = false)
        val logger = RecordingAppLogger()
        val fixture = fixture(
            datasource = CountingMediaDatasource(browseItems = listOf(item)),
            withSession = true,
            logger = logger,
        )

        assertSuccess(fixture.repository.setFavorite(item.ref, favorite = true))

        val enqueued = logger.entries.single {
            it.context?.extras?.get(LogContext.EXTRA_PENDING_OPERATION_SYNC_STATUS) ==
                LogContext.PENDING_OPERATION_STATUS_ENQUEUED
        }
        assertNotNull(
            enqueued.traceId,
            "入队日志必须带 traceId：为 null 时它在查看器里是没有操作节点的素行——${enqueued.message}",
        )
    }

    /**
     * `.4`：成员同步的日志必须标注来源为「后台同步」（[LogEntry.PAGE_SCOPE_SYNC]）。否则它在查看器里
     * 与「从收藏页发起」显示完全一样（都退回业务域标签），用户无从区分「我刚点的」与「它自己在跑」。
     */
    @Test
    fun membershipSyncCarriesSyncOrigin() = runTest {
        val logger = RecordingAppLogger()
        val datasource = CountingMediaDatasource()
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            logger = logger,
            refreshScope = CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        )

        fixture.repository.onSessionUpdated(serverId)
        testScheduler.runCurrent()

        val statusEntries = logger.entries.filter {
            it.context?.extras?.get(LogContext.EXTRA_MEMBERSHIP_SYNC_STATUS) in setOf(
                LogContext.MEMBERSHIP_SYNC_STARTED,
                LogContext.MEMBERSHIP_SYNC_SUCCEEDED,
            )
        }
        assertEquals(2, statusEntries.size, "一次同步应有开始与成功两条状态日志")
        assertTrue(
            statusEntries.all { it.pageScope == LogEntry.PAGE_SCOPE_SYNC },
            "两条状态日志的来源都必须是后台同步：${statusEntries.map { it.pageScope }}",
        )
    }

    /**
     * `.4`：`launch(start = CoroutineStart.UNDISPATCHED)` 的「同步起步」必须未被包裹破坏——协程体要在
     * `onSessionUpdated` **返回之前**执行到第一个挂起点，即 started 日志此刻已写入。这是登录/会话恢复
     * 不等后台枚举的语义保证，故不靠推理、用测试钉住。
     */
    @Test
    fun membershipSyncStillStartsUndispatched() = runTest {
        val logger = RecordingAppLogger()
        val datasource = CountingMediaDatasource()
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            logger = logger,
            refreshScope = CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        )

        fixture.repository.onSessionUpdated(serverId)

        // 尚未 runCurrent()：UNDISPATCHED 起步必须已经同步执行到第一个挂起点并写下 started 日志。
        assertTrue(
            logger.entries.any {
                it.context?.extras?.get(LogContext.EXTRA_MEMBERSHIP_SYNC_STATUS) == LogContext.MEMBERSHIP_SYNC_STARTED
            },
            "onSessionUpdated 返回时 started 日志必须已同步写入（UNDISPATCHED 起步未被破坏）",
        )

        testScheduler.runCurrent()
    }

    @Test
    fun onlineColdStartRestoreSessionInitializesMembershipProjectionThroughProductionHook() = runTest {
        // P5o.3 换种数方式：经 user bootstrap（watchHistory）种入 item，断言不变。
        val item = mediaItem("restore-hook-item", "Restore hook item").copy(isFavorite = false)
        val logger = RecordingAppLogger()
        val datasource = CountingMediaDatasource(
            watchHistoryItems = listOf(item),
            activityServerDate = Instant.parse("2026-08-30T07:30:51Z"),
        )
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            logger = logger,
            refreshScope = CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        )
        val serverRepository = RealServerRepository(
            datasource = datasource,
            settingsStore = fixture.settingsStore,
            tokenStore = fixture.tokenStore,
            invalidateServerCache = {},
            onSessionUpdated = { serverId -> fixture.repository.onSessionUpdated(serverId) },
        )

        // This is the production cold-start route: currentUser -> restoreSession -> callback.
        val restored = serverRepository.currentUser(serverId)
        assertTrue(restored is DomainResult.Success<*>, "restore result=$restored")
        testScheduler.runCurrent()

        assertNotNull(MediaMembershipStore(fixture.cache).watermark(serverId, userId).watermark)
        assertEquals(listOf(item.ref.mediaId), MediaMembershipStore(fixture.cache).allMediaIds(serverId, userId))
        assertTrue(logger.entries.any {
            it.context?.extras?.get(LogContext.EXTRA_MEMBERSHIP_SYNC_STATUS) == LogContext.MEMBERSHIP_SYNC_STARTED
        })
        assertTrue(logger.entries.any {
            it.context?.extras?.get(LogContext.EXTRA_MEMBERSHIP_SYNC_STATUS) == LogContext.MEMBERSHIP_SYNC_SUCCEEDED
        })
        assertTrue(logger.entries.filter {
            it.context?.extras?.get(LogContext.EXTRA_MEMBERSHIP_SYNC_STATUS) != null
        }.all { it.tag == "CachingMediaRepository" && it.context?.domain == LogDomain.Library })
    }

    @Test
    fun productionHookLogsMembershipFailureReasonTypeAfterRestore() = runTest {
        // P5o.3：首次接触不再走 browse，失败注入点改为 user bootstrap 的 watchHistory。
        val logger = RecordingAppLogger()
        val base = CountingMediaDatasource()
        val datasource = object : MediaDatasource by base {
            override suspend fun watchHistory(
                session: DatasourceAuthSession,
                query: MediaQuery,
            ): DatasourceResult<PagedResult<MediaItem>> =
                DatasourceResult.Failure(DatasourceError.NetworkFailure("offline"))
        }
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            logger = logger,
            refreshScope = CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        )
        val serverRepository = RealServerRepository(
            datasource = datasource,
            settingsStore = fixture.settingsStore,
            tokenStore = fixture.tokenStore,
            invalidateServerCache = {},
            onSessionUpdated = { serverId -> fixture.repository.onSessionUpdated(serverId) },
        )

        val restored = serverRepository.currentUser(serverId)
        assertTrue(restored is DomainResult.Success<*>, "restore result=$restored")
        testScheduler.runCurrent()

        val failed = logger.entries.first {
            it.context?.extras?.get(LogContext.EXTRA_MEMBERSHIP_SYNC_STATUS) == LogContext.MEMBERSHIP_SYNC_FAILED
        }
        assertEquals("NetworkFailure", failed.context?.extras?.get(LogContext.EXTRA_MEMBERSHIP_SYNC_ERROR_KIND))
        assertEquals(LogDomain.Library, failed.context?.domain)
        assertEquals("CachingMediaRepository", failed.tag)
    }

    @Test
    fun productionHookRecordsMembershipStorageFailureDetailAfterRestore() = runTest {
        // P5i 现场：成员同步失败的 error_kind 全为 StorageFailure，但 withStorageErrorMapping 构造 StorageFailure
        // 时携带的异常原文（error.message）被 membershipSyncContext 丢弃，现场只能看到 error_kind，无法定位存储
        // 失败来源。这里让 browse 在同步内抛带唯一标记的异常，经 withStorageErrorMapping 收敛为
        // StorageFailure(cause=标记)，断言失败日志必须带上该原文，而不仅是 error_kind。
        // P5o.3：首次接触不再走 browse，异常注入点改为 user bootstrap 的 watchHistory。
        val marker = "membership-storage-probe-7f3c9a"
        val logger = RecordingAppLogger()
        val base = CountingMediaDatasource()
        val datasource = object : MediaDatasource by base {
            override suspend fun watchHistory(
                session: DatasourceAuthSession,
                query: MediaQuery,
            ): DatasourceResult<PagedResult<MediaItem>> = throw IllegalStateException(marker)
        }
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            logger = logger,
            refreshScope = CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        )
        val serverRepository = RealServerRepository(
            datasource = datasource,
            settingsStore = fixture.settingsStore,
            tokenStore = fixture.tokenStore,
            invalidateServerCache = {},
            onSessionUpdated = { serverId -> fixture.repository.onSessionUpdated(serverId) },
        )

        val restored = serverRepository.currentUser(serverId)
        assertTrue(restored is DomainResult.Success<*>, "restore result=$restored")
        testScheduler.runCurrent()

        val failed = logger.entries.first {
            it.context?.extras?.get(LogContext.EXTRA_MEMBERSHIP_SYNC_STATUS) == LogContext.MEMBERSHIP_SYNC_FAILED
        }
        // 走 withStorageErrorMapping 的 catch 分支时 error_kind 收敛为 StorageFailure。
        assertEquals("StorageFailure", failed.context?.extras?.get(LogContext.EXTRA_MEMBERSHIP_SYNC_ERROR_KIND))
        // 关键断言：失败上下文必须带上底层异常原文。此处用字面量键而非新增常量，使打补丁前的源码（尚无该常量）
        // 也能编译，从而得到「编译通过、断言失败」的干净红；字面量值与 LogContext.EXTRA_MEMBERSHIP_SYNC_ERROR_DETAIL 一致。
        val detail = assertNotNull(
            failed.context?.extras?.get("membership.sync.error_detail"),
            "membership sync failure must record the underlying exception detail",
        )
        assertTrue(
            detail.contains(marker),
            "error detail should carry the original exception text; was: $detail",
        )
    }

    @Test
    fun productionSessionHookRemovesWatchedEpisodeAndAddsNextEpisode() = runTest {
        val detail = fullDetail().let { original ->
            original.copy(
                watchedState = null,
                episodes = original.episodes.mapIndexed { index, episode ->
                    episode.copy(watchedState = WatchedState(
                        serverId, userId, episode.id,
                        if (index == 0) WatchStatus.InProgress else WatchStatus.Unwatched,
                        if (index == 0) PlaybackPosition(30.seconds, 60.seconds) else null,
                    ))
                },
            )
        }
        // P5o.3 换种数方式：root 经 user bootstrap（watchHistory）种入成员表；剧集上下文由
        // details() 提前缓存（hydrate 会复用），断言不变。
        val root = mediaItem(detail.ref.mediaId.value, detail.title).copy(type = MediaType.Series)
        val datasource = CountingMediaDatasource(
            detailResult = detail,
            watchHistoryItems = listOf(root),
            activityServerDate = Instant.parse("2026-08-30T07:30:51Z"),
        )
        val fixture = fixture(datasource = datasource, withSession = true, storageContext = StandardTestDispatcher(testScheduler))
        assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId)))
        assertSuccess(fixture.repository.details(detail.ref))
        fixture.repository.onSessionUpdated(serverId)
        testScheduler.runCurrent()

        val query = MediaQuery(serverId, cachePolicy = CachePolicy.CacheOnly)
        val emissions = mutableListOf<Resource<List<MediaItem>>>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observeWatchHistory(query).collect { emissions += it }
        }
        testScheduler.runCurrent()
        assertEquals(listOf(detail.episodes.first().id), emissions.last().value?.map { it.ref.mediaId })
        val calls = datasource.totalCacheableCalls + datasource.detailsCalls + datasource.watchHistoryCalls + datasource.favoritesCalls

        fixture.pendingOperationStore.enqueue(PendingOperationInput(
            serverId.value, userId.value, detail.episodes.first().id.value,
            PendingOperationKind.SetWatched, WatchStatus.Watched.name,
        ))
        testScheduler.runCurrent()

        assertEquals(listOf(detail.episodes[1].id), assertSuccess(fixture.repository.watchHistoryOnce(query)).map { it.ref.mediaId })
        assertEquals(listOf(detail.episodes[1].id), emissions.last().value?.map { it.ref.mediaId })
        assertTrue(emissions.all { it.lastFailure == null })
        assertEquals(calls, datasource.totalCacheableCalls + datasource.detailsCalls + datasource.watchHistoryCalls + datasource.favoritesCalls)
        assertTrue(job.isActive)
        job.cancel()
    }

    @Test
    fun productionSessionHookAddsNewOfflinePlaybackToWatchHistory() = runTest {
        // P5o.3 换种数方式：item 经 user bootstrap（watchHistory）种入成员表，断言不变。
        val item = mediaItem("production-hook-progress", "Production hook progress").copy(
            watchedState = WatchedState(serverId, userId, MediaId("production-hook-progress"), WatchStatus.Unwatched),
        )
        val datasource = CountingMediaDatasource(
            watchHistoryItems = listOf(item),
            activityServerDate = Instant.parse("2026-08-30T07:30:51Z"),
        )
        val fixture = fixture(datasource = datasource, withSession = true, storageContext = StandardTestDispatcher(testScheduler))
        assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId)))
        fixture.repository.onSessionUpdated(serverId)
        testScheduler.runCurrent()
        val query = MediaQuery(serverId, cachePolicy = CachePolicy.CacheOnly)
        val emissions = mutableListOf<Resource<List<MediaItem>>>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observeWatchHistory(query).collect { emissions += it }
        }
        testScheduler.runCurrent()
        assertEquals(emptyList(), emissions.last().value)
        assertEquals(emptyList(), assertSuccess(fixture.repository.watchHistoryOnce(query)))
        val calls = datasource.totalCacheableCalls + datasource.detailsCalls + datasource.watchHistoryCalls + datasource.favoritesCalls

        fixture.pendingOperationStore.enqueueProgress(
            PlaybackProgressReport(serverId = serverId, userId = userId, mediaId = item.ref.mediaId,
                position = 30.seconds, duration = 60.seconds),
            lastPlayedEpochMs = 2_000L,
        )
        testScheduler.runCurrent()

        val history = assertSuccess(fixture.repository.watchHistoryOnce(query))
        assertEquals(listOf(item.ref), history.map { it.ref })
        assertEquals(history, emissions.last().value)
        assertEquals(30.seconds, history.single().watchedState?.position?.position)
        assertEquals(60.seconds, history.single().watchedState?.position?.duration)
        assertEquals(calls, datasource.totalCacheableCalls + datasource.detailsCalls + datasource.watchHistoryCalls + datasource.favoritesCalls)
        assertTrue(emissions.all { it.lastFailure == null })
        job.cancel()
    }

    @Test
    fun productionSessionHookDerivesSeasonUnplayedCount() = runTest {
        val detail = fullDetail().let { original ->
            original.copy(watchedState = null, episodes = original.episodes.map { episode ->
                episode.copy(watchedState = WatchedState(serverId, userId, episode.id, WatchStatus.Unwatched))
            })
        }
        val root = mediaItem(detail.ref.mediaId.value, detail.title).copy(type = MediaType.Series)
        val datasource = CountingMediaDatasource(
            browseItems = listOf(root), detailResult = detail,
            browseQueryHandler = { query ->
                val items = listOf(root).filter { query.mediaTypes.isEmpty() || it.type in query.mediaTypes }
                DatasourceResult.Success(PagedResult(items, totalRecordCount = items.size),
                    serverDate = Instant.parse("2026-08-30T07:30:51Z"))
            },
        )
        val recorder = SqlStatementRecorder()
        val fixture = fixture(datasource = datasource, withSession = true, statementRecorder = recorder,
            storageContext = StandardTestDispatcher(testScheduler))
        assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId)))
        assertSuccess(fixture.repository.details(detail.ref))
        fixture.repository.onSessionUpdated(serverId)
        testScheduler.runCurrent()
        val emissions = mutableListOf<Resource<MediaDetail>>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observeDetails(detail.ref).collect { emissions += it }
        }
        testScheduler.runCurrent()
        assertEquals(2, assertSuccess(fixture.repository.cachedDetail(detail.ref)).seasons.single().unplayedItemCount)
        assertEquals(2, emissions.last().value?.seasons?.single()?.unplayedItemCount)
        val calls = datasource.totalCacheableCalls + datasource.detailsCalls + datasource.watchHistoryCalls + datasource.favoritesCalls

        fixture.pendingOperationStore.enqueue(PendingOperationInput(
            serverId.value, userId.value, detail.episodes.first().id.value,
            PendingOperationKind.SetWatched, WatchStatus.Watched.name,
        ))
        testScheduler.runCurrent()
        recorder.reset()
        assertEquals(1, assertSuccess(fixture.repository.cachedDetail(detail.ref)).seasons.single().unplayedItemCount)
        assertEquals(2, recorder.statements.count { it.isQuery }, "The count must reuse the already-read episode states")
        assertEquals(1, emissions.last().value?.seasons?.single()?.unplayedItemCount)
        assertEquals(2, datasource.detailResult!!.seasons.single().unplayedItemCount)
        assertEquals(calls, datasource.totalCacheableCalls + datasource.detailsCalls + datasource.watchHistoryCalls + datasource.favoritesCalls)
        assertTrue(emissions.all { it.lastFailure == null })
        job.cancel()
    }

    @Test
    fun seasonCountPreservesServerValueForIncompleteOrUnknownEpisodes() = runTest {
        val original = fullDetail()
        val cases = listOf(
            original.copy(episodes = original.episodes.take(1)),
            original.copy(seasons = original.seasons.map { it.copy(episodeCount = null) }),
            original, // The second episode has no confirmed watched state.
        )
        for (detail in cases) {
            val datasource = CountingMediaDatasource(detailResult = detail)
            val fixture = fixture(datasource = datasource, withSession = true)
            assertSuccess(fixture.repository.details(detail.ref))
            assertEquals(2, assertSuccess(fixture.repository.cachedDetail(detail.ref)).seasons.single().unplayedItemCount)
            assertEquals(1, datasource.detailsCalls)
        }
    }

    @Test
    fun productionSessionHookKeepsOldSnapshotDuringAsyncProjectionWindow() = runTest {
        // P5o.2 语义修订：原测试断言「异步投影窗口内 browse 读到旧快照、提交后切到新派生结果」。
        // browse 恒走快照后，「提交后切新」不再成立——browse 快照只由 browse 自身回源改写。
        // 保留并收紧的是另一半：异步窗口内 CacheOnly 零网络、且同步提交不污染 browse 快照。
        val old = mediaItem("async-window-item", "Existing snapshot")
        val updated = mediaItem("async-window-new", "New projection")
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var syncing = false
        var browseCalls = 0
        val base = CountingMediaDatasource(
            browseItems = listOf(old),
            secondaryBrowseItems = listOf(updated),
            watchHistoryItems = listOf(updated),
            browseServerDate = Instant.parse("2026-08-30T07:30:51Z"),
            activityServerDate = Instant.parse("2026-08-30T07:30:51Z"),
            browseTotalRecordCount = 1,
        )
        val datasource = object : MediaDatasource by base {
            // P5o.3：首次接触 sync 不再走 browse，阻塞点改在 user bootstrap 的 watchHistory；
            // browse 计数器继续盯 browse 本身（同步全程不得触碰它）。
            override suspend fun watchHistory(
                session: DatasourceAuthSession,
                query: MediaQuery,
            ): DatasourceResult<PagedResult<MediaItem>> {
                if (syncing) {
                    entered.complete(Unit)
                    release.await()
                }
                return base.watchHistory(session, query)
            }

            override suspend fun browse(
                session: DatasourceAuthSession,
                query: MediaQuery,
            ): DatasourceResult<PagedResult<MediaItem>> {
                browseCalls += 1
                return base.browse(session, query)
            }
        }
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            refreshScope = CoroutineScope(coroutineContext + dispatcher),
            storageContext = dispatcher,
        )
        assertEquals(listOf(old), assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId))))
        // Cache the new entity through a different snapshot key, leaving the old browse snapshot intact.
        // P7.1 换载具：原 latest 端点改经 genreId 分裂维度的第二份 browse 快照。
        assertEquals(
            listOf(updated),
            assertSuccess(
                fixture.repository.browseOnce(
                    MediaQuery(serverId, genreId = secondarySnapshotGenreId, cachePolicy = CachePolicy.ForceRefresh),
                ),
            ),
        )
        base.browseItems = listOf(updated)
        val query = MediaQuery(serverId, cachePolicy = CachePolicy.CacheOnly)
        val callsBeforeHook = browseCalls

        syncing = true
        fixture.repository.onSessionUpdated(serverId)
        entered.await()
        val callsDuringWindow = browseCalls
        // P5o.3：首次接触 sync 不走 browse（成员由 user bootstrap 种入），窗口内 browse 计数不变。
        assertEquals(callsBeforeHook, callsDuringWindow)

        // The production hook is fire-and-forget. Until its IO work commits, a list read intentionally
        // stays on the old CachedQueryResult snapshot; this is a designed transition window, not a race.
        // P5o.2：browse 恒走快照，本测试的「过渡窗口」语义对快照路径天然成立（browse 快照不被
        // 同步改写）。被测机制改为：同步提交后 browse 快照**仍**是旧内容——快照只由 browse 自身的
        // 回源改写。终态断言确认旧快照未被同步窗口污染。
        assertEquals(listOf(old), assertSuccess(fixture.repository.browseOnce(query)))
        val oldResource = fixture.repository.observeBrowse(query).first()
        assertEquals(listOf(old), oldResource.value)
        assertEquals(null, oldResource.lastFailure)
        assertEquals(callsDuringWindow, browseCalls, "CacheOnly must not turn the transition window into network access")

        release.complete(Unit)
        testScheduler.advanceUntilIdle()
        assertEquals(listOf(old), assertSuccess(fixture.repository.browseOnce(query)))
        assertEquals(listOf(old), fixture.repository.observeBrowse(query).first().value)
        assertEquals(callsDuringWindow, browseCalls)
    }

    @Test
    fun offlineWatchedEpisodeLeavesNextEpisodeInLocallyDerivedWatchHistory() = runTest {
        val seriesRef = MediaRef(serverId, MediaId("series-1"))
        val first = mediaItem("episode-1", "Episode 1").copy(
            type = MediaType.Episode,
            seriesRef = seriesRef,
            seriesTitle = "Series",
            episodeNumber = 1,
            watchedState = WatchedState(serverId, userId, MediaId("episode-1"), WatchStatus.InProgress),
        )
        val next = mediaItem("episode-2", "Episode 2").copy(
            type = MediaType.Episode,
            seriesRef = seriesRef,
            seriesTitle = "Series",
            episodeNumber = 2,
        )
        // P5o.3 换种数方式：series 根经 user bootstrap（watchHistory）种入成员表；剧集上下文
        // 由 details() 提前缓存，断言不变。
        val datasource = CountingMediaDatasource(
            watchHistoryItems = listOf(mediaItem("series-1", "Series").copy(type = MediaType.Series, isFavorite = false)),
            detailResult = fullDetail().copy(
                ref = seriesRef,
                title = "Series",
                watchedState = null,
                isFavorite = false,
                episodes = listOf(
                    EpisodeSummary(
                        id = first.ref.mediaId,
                        title = first.title,
                        seasonNumber = 1,
                        episodeNumber = 1,
                        watchedState = first.watchedState,
                    ),
                    EpisodeSummary(
                        id = next.ref.mediaId,
                        title = next.title,
                        seasonNumber = 1,
                        episodeNumber = 2,
                    ),
                ),
            ),
            activityServerDate = Instant.parse("2026-08-30T07:30:51Z"),
        )
        val fixture = fixture(datasource = datasource, withSession = true)
        assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId)))
        assertSuccess(fixture.repository.details(seriesRef))
        assertSuccess(fixture.repository.synchronizeLibraryMembership(serverId))
        fixture.pendingOperationStore.enqueue(
            PendingOperationInput("server-1", "user-1", first.ref.mediaId.value, PendingOperationKind.SetWatched, WatchStatus.Watched.name),
        )

        val history = assertSuccess(fixture.repository.watchHistoryOnce(
            MediaQuery(serverId, mediaTypes = setOf(MediaType.Movie, MediaType.Episode), cachePolicy = CachePolicy.CacheOnly),
        ))
        assertEquals(listOf("episode-2"), history.map { it.ref.mediaId.value })
    }

    @Test
    fun offlineNewInProgressItemAppearsInLocallyDerivedWatchHistory() = runTest {
        // P5o.3 换种数方式：item 经 user bootstrap（watchHistory）种入成员表，断言不变。
        val item = mediaItem("offline-progress", "Offline Progress").copy(
            watchedState = WatchedState(serverId, userId, MediaId("offline-progress"), WatchStatus.InProgress),
        )
        val datasource = CountingMediaDatasource(
            watchHistoryItems = listOf(item),
            activityServerDate = Instant.parse("2026-08-30T07:30:51Z"),
        )
        val fixture = fixture(datasource = datasource, withSession = true)
        assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId)))
        assertSuccess(fixture.repository.synchronizeLibraryMembership(serverId))

        val history = assertSuccess(fixture.repository.watchHistoryOnce(MediaQuery(serverId, cachePolicy = CachePolicy.CacheOnly)))
        assertEquals(listOf(item.ref.mediaId.value), history.map { it.ref.mediaId.value })
    }

    @Test
    fun seasonUnplayedItemCountIsDerivedFromLocalEpisodeStates() = runTest {
        val cache = YanamixCache(JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { YanamixCache.Schema.create(it) })
        val store = me.paxton.yanamix.data.cache.MediaMembershipStore(cache)
        cache.cachedMediaUserStateQueries.insertOrReplace("server-1", "user-1", "episode-1", WatchStatus.Watched.name, null, null, null, 0L, null, 1L)
        cache.cachedMediaUserStateQueries.insertOrReplace("server-1", "user-1", "episode-2", WatchStatus.InProgress.name, null, null, null, 0L, null, 1L)

        assertEquals(1, store.unplayedItemCount(ServerId("server-1"), UserId("user-1"), listOf(MediaId("episode-1"), MediaId("episode-2"))))
    }

    @Test
    fun userDeltaFetchesUnknownEpisodeDetailsWithoutOpeningSeries() = runTest {
        val datasource = remoteEpisodeDatasource()
        val fixture = fixture(datasource = datasource, withSession = true, storageContext = StandardTestDispatcher(testScheduler))
        assertEquals(0L, fixture.cache.cachedMediaDetailQueries.countAll().executeAsOne())
        fixture.repository.onSessionUpdated(serverId)
        testScheduler.runCurrent()
        fixture.repository.onSessionUpdated(serverId)
        testScheduler.runCurrent()
        assertTrue(datasource.batches.isEmpty())
        assertTrue(datasource.seriesRequests.isEmpty())

        datasource.externallyPlayed = true
        fixture.repository.onSessionUpdated(serverId)
        testScheduler.runCurrent()

        assertEquals(listOf(listOf(datasource.episode.ref)), datasource.batches)
        assertEquals(listOf(datasource.root.ref), datasource.seriesRequests)
        val calls = datasource.requestCount
        val history = assertSuccess(fixture.repository.watchHistoryOnce(MediaQuery(serverId, cachePolicy = CachePolicy.CacheOnly)))
        assertEquals(listOf(datasource.episode.ref), history.map { it.ref })
        // P5p.2：归属解析已删——摘要 libraryId 保持清单响应原值（集的直接父级），
        // 不再归一化为顶层库。
        assertEquals(LibraryId("season-parent-not-library"), history.single().libraryId,
            "P5p.2 起 libraryId 保持响应原值，不再解析顶层库")
        assertEquals(30.seconds, history.single().watchedState?.position?.position)
        val watermark = MediaMembershipStore(fixture.cache).watermark(serverId, userId)
        // P5p.2：水位同取清单 serverDate（min(Resume, 收藏) = deltaDate）- 1s；P7.5 起单值。
        assertEquals(datasource.deltaDate - 1.seconds, watermark.watermark?.value)
        assertEquals(calls, datasource.requestCount)
    }

    /** P5p.2 改写：无水位分叉（原「旧水位未覆盖 Episode 不得跳过 bootstrap」前提已废）；断言保留——清单含 episode ⇒ 集级补齐。 */
    @Test
    fun episodesInActivityListAreHydratedRegardlessOfWatermark() = runTest {
        val datasource = remoteEpisodeDatasource().apply { initialActivityHasEpisode = true }
        val fixture = fixture(datasource = datasource, withSession = true, storageContext = StandardTestDispatcher(testScheduler))
        fixture.repository.onSessionUpdated(serverId)
        testScheduler.runCurrent()

        assertTrue(datasource.activityQueries.isNotEmpty(), "Resume 清单必须被拉取")
        assertEquals(listOf(listOf(datasource.episode.ref)), datasource.batches)
        assertEquals(listOf(datasource.episode.ref), assertSuccess(
            fixture.repository.watchHistoryOnce(MediaQuery(serverId, cachePolicy = CachePolicy.CacheOnly)),
        ).map { it.ref })
        assertEquals(datasource.initialUserDate - 1.seconds,
            MediaMembershipStore(fixture.cache).watermark(serverId, userId).watermark?.value)
    }

    @Test
    fun initialUserSyncNeverEnumeratesAllEpisodes() = runTest {
        val datasource = remoteEpisodeDatasource().apply { initialActivityHasEpisode = true }
        val fixture = fixture(datasource = datasource, withSession = true, storageContext = StandardTestDispatcher(testScheduler))
        fixture.repository.onSessionUpdated(serverId)
        testScheduler.runCurrent()

        assertTrue(datasource.activityQueries.isNotEmpty(), "An empty user watermark must bootstrap from bounded user activity")
        // P5p.2/.4：同步不得发任何 browse（零枚举、零增量）——原断言只查「集级全量 browse」。
        assertTrue(datasource.browseQueries.isEmpty(), "同步不得发 browse")
        assertEquals(listOf(listOf(datasource.episode.ref)), datasource.batches)
        assertEquals(listOf(datasource.root.ref), datasource.seriesRequests)
        assertEquals(listOf(datasource.episode.ref), assertSuccess(
            fixture.repository.watchHistoryOnce(MediaQuery(serverId, cachePolicy = CachePolicy.CacheOnly)),
        ).map { it.ref })
        assertEquals(datasource.initialUserDate - 1.seconds,
            MediaMembershipStore(fixture.cache).watermark(serverId, userId).watermark?.value)
    }

    private fun remoteEpisodeDatasource(): RemoteEpisodeDatasource {
        val original = fullDetail()
        val episodes = original.episodes.mapIndexed { index, episode ->
            episode.copy(watchedState = WatchedState(serverId, userId, episode.id,
                if (index == 0) WatchStatus.InProgress else WatchStatus.Unwatched,
                if (index == 0) PlaybackPosition(30.seconds, 60.seconds) else null))
        }
        val detail = original.copy(watchedState = null, episodes = episodes)
        val root = mediaItem(detail.ref.mediaId.value, detail.title).copy(type = MediaType.Series)
        val first = episodes.first()
        val episode = mediaItem(first.id.value, first.title).copy(
            type = MediaType.Episode, libraryId = LibraryId("season-parent-not-library"),
            seriesRef = root.ref, seriesTitle = root.title, seasonNumber = first.seasonNumber,
            episodeNumber = first.episodeNumber, watchedState = first.watchedState,
        )
        return RemoteEpisodeDatasource(root, episode, detail)
    }

    @Test
    fun episodeDetailFailureDoesNotAdvanceUserWatermark() = runTest {
        val failures = listOf(
            DatasourceError.NetworkFailure("episode offline") to DomainError.NetworkFailure::class,
            DatasourceError.ResponseFailure("episode rejected", 503) to DomainError.ResponseFailure::class,
            DatasourceError.InvalidSession("episode unauthorized") to DomainError.Unauthorized::class,
        )
        for ((failure, expectedType) in failures) {
            val datasource = remoteEpisodeDatasource()
            val fixture = initializedRemoteEpisodeFixture(datasource)
            val before = MediaMembershipStore(fixture.cache).watermark(serverId, userId)
            datasource.externallyPlayed = true
            datasource.batchFailure = failure

            assertEquals(expectedType, assertFailure(fixture.repository.synchronizeLibraryMembership(serverId))::class)
            val after = MediaMembershipStore(fixture.cache).watermark(serverId, userId)
            assertEquals(before.watermark, after.watermark)
            // P5p.2：清单拉取失败 ⇒ 整体失败（P7.5 后单值水位，等价于水位不动）。
            assertEquals(0L, fixture.cache.cachedMediaDetailQueries.countAll().executeAsOne())
            assertTrue(MediaMembershipStore(fixture.cache).allMediaIds(serverId, userId).none { it == datasource.episode.ref.mediaId })
        }
    }

    @Test
    fun incompleteDuplicateAndForeignEpisodeBatchesDoNotAdvanceUserWatermark() = runTest {
        val transformations: List<(List<MediaDetail>) -> List<MediaDetail>> = listOf(
            { it.take(1) },
            { listOf(it.first(), it.first()) },
            { it.mapIndexed { index, detail -> if (index == 0) detail.copy(ref = MediaRef(ServerId("foreign"), detail.ref.mediaId)) else detail } },
        )
        for (transform in transformations) {
            val datasource = remoteEpisodeDatasource()
            val fixture = initializedRemoteEpisodeFixture(datasource)
            val before = MediaMembershipStore(fixture.cache).watermark(serverId, userId)
            datasource.extraDeltaEpisode = datasource.episode.copy(
                ref = MediaRef(serverId, MediaId("episode-2")), title = "Episode 2", episodeNumber = 2,
                watchedState = datasource.episode.watchedState?.copy(mediaId = MediaId("episode-2")),
            )
            datasource.externallyPlayed = true
            datasource.batchTransform = transform

            assertIs<DomainError.ResponseFailure>(assertFailure(fixture.repository.synchronizeLibraryMembership(serverId)))
            assertEquals(2, datasource.batches.single().size)
            assertEquals(before.watermark, MediaMembershipStore(fixture.cache).watermark(serverId, userId).watermark)
            assertEquals(0L, fixture.cache.cachedMediaDetailQueries.countAll().executeAsOne())
        }
    }

    /** P5p.2：Library 解析已随归属解析删除；保留 Series 上下文不完整的失败变体。 */
    @Test
    fun missingEpisodeContextDoesNotAdvanceUserWatermark() = runTest {
        val datasource = remoteEpisodeDatasource()
        val fixture = initializedRemoteEpisodeFixture(datasource)
        val before = MediaMembershipStore(fixture.cache).watermark(serverId, userId)
        datasource.externallyPlayed = true
        datasource.seriesResult = datasource.seriesResult.copy(episodes = datasource.seriesResult.episodes.take(1))

        assertIs<DomainError.ResponseFailure>(assertFailure(fixture.repository.synchronizeLibraryMembership(serverId)))
        assertEquals(before, MediaMembershipStore(fixture.cache).watermark(serverId, userId))
        assertEquals(0L, fixture.cache.cachedMediaDetailQueries.countAll().executeAsOne())
    }

    @Test
    fun episodeHydrationCommitFailureRollsBackAllUserBatchRows() = runTest {
        val datasource = remoteEpisodeDatasource()
        val fixture = initializedRemoteEpisodeFixture(datasource)
        val before = MediaMembershipStore(fixture.cache).watermark(serverId, userId)
        val userEpoch = assertNotNull(before.watermark).value.toEpochMilliseconds()
        fixture.driver.execute(null, """
            CREATE TRIGGER reject_gate3_user BEFORE INSERT ON CachedMediaSyncWatermark
            WHEN NEW.watermark_epoch_ms > $userEpoch
            BEGIN SELECT RAISE(ABORT, 'gate3-user-commit-rejected'); END
        """.trimIndent(), 0)
        datasource.externallyPlayed = true

        val failure = assertIs<DomainError.StorageFailure>(assertFailure(fixture.repository.synchronizeLibraryMembership(serverId)))
        assertTrue(failure.cause.orEmpty().contains("gate3-user-commit-rejected"))
        val after = MediaMembershipStore(fixture.cache).watermark(serverId, userId)
        assertEquals(before.watermark, after.watermark)
        // P5p.2：提交失败 ⇒ 整体回滚（P7.5 后单值水位，等价于水位不动）。
        assertEquals(0L, fixture.cache.cachedMediaDetailQueries.countAll().executeAsOne())
        assertEquals(0L, fixture.driver.singleLong("SELECT COUNT(*) FROM CachedMediaItem WHERE media_id = 'episode-1'"))
        // P5p.2：sync 不再写 ItemLibraryAttribution（归属解析已删），该表本就零行。
        assertEquals(0L, fixture.driver.singleLong("SELECT COUNT(*) FROM ItemLibraryAttribution WHERE item_id = 'episode-1'"))
        assertTrue(MediaMembershipStore(fixture.cache).allMediaIds(serverId, userId).none { it == datasource.episode.ref.mediaId })
    }

    @Test
    fun episodeHydrationCancellationAndSessionChangeRejectCommit() = runTest {
        for (switchUser in listOf(false, true)) {
            val datasource = remoteEpisodeDatasource()
            val fixture = initializedRemoteEpisodeFixture(datasource)
            val before = MediaMembershipStore(fixture.cache).watermark(serverId, userId)
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            datasource.beforeBatch = { entered.complete(Unit); release.await() }
            datasource.externallyPlayed = true
            val syncing = async { fixture.repository.synchronizeLibraryMembership(serverId) }
            entered.await()

            if (switchUser) {
                writeStoredSession(fixture.settingsStore, fixture.tokenStore, userId = "user-2")
                release.complete(Unit)
                assertIs<DomainError.ExternalFailure>(assertFailure(syncing.await()))
            } else {
                syncing.cancel()
                assertFailsWith<CancellationException> { syncing.await() }
                release.complete(Unit)
            }
            testScheduler.runCurrent()
            assertEquals(before.watermark, MediaMembershipStore(fixture.cache).watermark(serverId, userId).watermark)
            assertEquals(0L, fixture.cache.cachedMediaDetailQueries.countAll().executeAsOne())
            assertEquals(0L, fixture.driver.singleLong("SELECT COUNT(*) FROM CachedMediaItem WHERE user_id = 'user-2'"))
        }
    }

    @Test
    fun replayedEpisodeDeltaKeepsPendingOverlayAndUntouchedMetadata() = runTest {
        val datasource = remoteEpisodeDatasource()
        val fixture = initializedRemoteEpisodeFixture(datasource)
        val untouchedSeries = datasource.root.copy(
            ref = MediaRef(serverId, MediaId("untouched-series")), title = "Untouched series")
        // P5p.2：「未触动的元数据」与剧集上下文都经**收藏清单**进入成员表（P5p 前由 metadata
        // 枚举带入）；被测不变量 = 重复 sync 不重取可用详情、不退休清单内成员。
        datasource.favoriteItems = listOf(datasource.root, untouchedSeries)
        // 媒体类型必须显式给：RemoteEpisodeDatasource 的 browse 按 mediaTypes 过滤，
        // 空集合会把全部条目滤掉、摘要一行都写不进。
        assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId, mediaTypes = setOf(MediaType.Series))))
        datasource.externallyPlayed = true
        assertSuccess(fixture.repository.synchronizeLibraryMembership(serverId))
        fixture.pendingOperationStore.enqueue(PendingOperationInput(serverId.value, userId.value,
            datasource.episode.ref.mediaId.value, PendingOperationKind.SetWatched, WatchStatus.Watched.name))
        val batches = datasource.batches.size
        val seriesRequests = datasource.seriesRequests.size

        assertSuccess(fixture.repository.synchronizeLibraryMembership(serverId))

        assertEquals(batches, datasource.batches.size, "A usable episode detail must not be fetched again on replay")
        assertEquals(seriesRequests, datasource.seriesRequests.size)
        assertEquals(1L, fixture.driver.singleLong("SELECT COUNT(*) FROM CachedMediaLibraryMembership WHERE media_id = 'episode-1'"))
        assertEquals(WatchStatus.Watched, assertSuccess(fixture.repository.cachedDetail(datasource.episode.ref)).watchedState?.status)
        assertNull(assertSuccess(fixture.repository.cachedSummary(datasource.episode.ref)).watchedState?.position,
            "An intentional effective null must not resurrect the legacy resume position")
        val history = assertSuccess(fixture.repository.watchHistoryOnce(MediaQuery(serverId, cachePolicy = CachePolicy.CacheOnly)))
        assertEquals(listOf(MediaId("episode-2")), history.map { it.ref.mediaId })
        // 「清单内条目仍在派生候选里」经 favorites 验证（untouched-series 在收藏清单 ⇒ 成员）。
        assertTrue(assertSuccess(fixture.repository.favoritesOnce(MediaQuery(serverId, cachePolicy = CachePolicy.CacheOnly)))
            .any { (it as SearchResult.Media).item.ref.mediaId == MediaId("untouched-series") })
        val watermark = MediaMembershipStore(fixture.cache).watermark(serverId, userId)
        // P5p.2：水位同取清单 serverDate（deltaDate）- 1s；P7.5 起单值。
        assertEquals(datasource.deltaDate - 1.seconds, watermark.watermark?.value)
    }

    /** P5p.2 改写：重复 sync 与第一次同形态，清单内集成员不因重复同步退休（无 metadata 轴可「替换」它）。 */
    @Test
    fun repeatSyncRetainsUserEpisodeMembership() = runTest {
        val datasource = remoteEpisodeDatasource()
        val fixture = initializedRemoteEpisodeFixture(datasource)
        datasource.externallyPlayed = true
        assertSuccess(fixture.repository.synchronizeLibraryMembership(serverId))
        val before = MediaMembershipStore(fixture.cache).watermark(serverId, userId)

        assertSuccess(fixture.repository.synchronizeLibraryMembership(serverId))

        assertTrue(MediaMembershipStore(fixture.cache).allMediaIds(serverId, userId).contains(datasource.episode.ref.mediaId),
            "重复同步不得退休清单内的集成员")
        assertEquals(before.watermark, MediaMembershipStore(fixture.cache).watermark(serverId, userId).watermark)
    }

    /** P5p.2：清单响应缺 Date ⇒ 整体失败，两条水位都不动（替换/对账/水位同事务，无独立轴可半提交）。 */
    @Test
    fun activityWithoutDateDoesNotAdvanceAnyWatermark() = runTest {
        val datasource = remoteEpisodeDatasource().apply { activityDate = null }
        val fixture = fixture(datasource = datasource, withSession = true, storageContext = StandardTestDispatcher(testScheduler))
        val before = MediaSyncWatermark(MembershipSyncWatermark(Instant.parse("2026-08-30T07:00:00Z")))
        MediaMembershipStore(fixture.cache).writeWatermark(serverId, userId, before)
        assertIs<DomainError.ResponseFailure>(assertFailure(fixture.repository.synchronizeLibraryMembership(serverId)))
        assertEquals(before, MediaMembershipStore(fixture.cache).watermark(serverId, userId),
            "缺 Date 的清单响应不得推进任何水位")
        datasource.activityDate = datasource.initialUserDate
        assertSuccess(fixture.repository.synchronizeLibraryMembership(serverId))
        // P7.5：双轴断言合一为单值（同一 serverDate−1s）。
        assertEquals(datasource.initialUserDate - 1.seconds, MediaMembershipStore(fixture.cache).watermark(serverId, userId).watermark?.value)
    }

    private suspend fun TestScope.initializedRemoteEpisodeFixture(datasource: RemoteEpisodeDatasource): Fixture {
        val fixture = fixture(datasource = datasource, withSession = true, storageContext = StandardTestDispatcher(testScheduler))
        fixture.repository.onSessionUpdated(serverId)
        testScheduler.runCurrent()
        assertNotNull(MediaMembershipStore(fixture.cache).watermark(serverId, userId).watermark)
        return fixture
    }

    private class RemoteEpisodeDatasource(
        val root: MediaItem,
        val episode: MediaItem,
        private val seriesDetail: MediaDetail,
    ) : MediaDatasource by CountingMediaDatasource() {
        var externallyPlayed = false
        var initialActivityHasEpisode = false
        val initialUserDate = Instant.parse("2026-08-30T07:31:21Z")
        val deltaDate = Instant.parse("2026-08-30T07:32:41Z")
        var activityDate: Instant? = initialUserDate
        var batchFailure: DatasourceError? = null
        var batchTransform: (List<MediaDetail>) -> List<MediaDetail> = { it }
        var beforeBatch: suspend () -> Unit = {}
        var extraDeltaEpisode: MediaItem? = null
        var favoriteItems: List<MediaItem> = emptyList()
        var seriesResult = seriesDetail
        val browseQueries = mutableListOf<MediaQuery>()
        val activityQueries = mutableListOf<MediaQuery>()
        val batches = mutableListOf<List<MediaRef>>()
        val seriesRequests = mutableListOf<MediaRef>()
        val requestCount: Int get() = browseQueries.size + activityQueries.size + batches.size + seriesRequests.size

        override suspend fun browse(session: DatasourceAuthSession, query: MediaQuery): DatasourceResult<PagedResult<MediaItem>> {
            browseQueries += query
            // P5p.3：minDate 分支已删——同步自 P5p.2 起不再 browse，本覆写只剩构造期 browse
            // （无水位参数）一条路径。
            val items = listOf(root, root.copy(ref = MediaRef(serverId, MediaId("untouched-series")), title = "Untouched series"))
                .filter { it.type in query.mediaTypes }
            return DatasourceResult.Success(PagedResult(items, totalRecordCount = items.size), serverDate = activityDate)
        }

        override suspend fun watchHistory(session: DatasourceAuthSession, query: MediaQuery): DatasourceResult<PagedResult<MediaItem>> {
            activityQueries += query
            // P5p.2：Resume 清单 = 增量语义的等价替身——externallyPlayed 时带回「外部播放过的集」
            // （含 extraDeltaEpisode），serverDate 推进到 deltaDate（原 user 轴增量的日期建模）。
            val items = if (initialActivityHasEpisode || externallyPlayed) {
                listOf(episode) + listOfNotNull(extraDeltaEpisode)
            } else emptyList()
            val date = if (externallyPlayed) deltaDate else activityDate
            return DatasourceResult.Success(PagedResult(items, totalRecordCount = items.size), serverDate = date)
        }

        override suspend fun favorites(session: DatasourceAuthSession, query: MediaQuery): DatasourceResult<PagedResult<SearchResult>> {
            activityQueries += query
            // P5p.2：收藏清单可种入任意条目（剧集上下文用例需要 Series 进成员表）。
            val date = if (externallyPlayed) deltaDate else activityDate
            return DatasourceResult.Success(
                PagedResult(favoriteItems.map { SearchResult.Media(it) }, totalRecordCount = favoriteItems.size),
                serverDate = date?.plus(10.seconds),
            )
        }

        override suspend fun details(session: DatasourceAuthSession, refs: List<MediaRef>): DatasourceResult<List<MediaDetail>> {
            batches += refs.toList()
            beforeBatch()
            batchFailure?.let { return DatasourceResult.Failure(it) }
            val known = (listOf(episode) + listOfNotNull(extraDeltaEpisode)).associateBy { it.ref }
            val details = refs.map { ref ->
                val item = known.getValue(ref)
                MediaDetail(ref = ref, title = item.title, type = MediaType.Episode,
                    seriesId = root.ref.mediaId, libraryId = item.libraryId,
                    watchedState = item.watchedState, isFavorite = item.isFavorite)
            }
            return DatasourceResult.Success(batchTransform(details), serverDate = Instant.parse("2031-01-01T00:00:00Z"))
        }

        override suspend fun details(session: DatasourceAuthSession, ref: MediaRef): DatasourceResult<MediaDetail> {
            seriesRequests += ref
            assertEquals(root.ref, ref)
            return DatasourceResult.Success(seriesResult)
        }

        // P5p.3：resolveLibraryId 覆写已删——归属解析不在同步路径，解析请求（若有）落入
        // CountingMediaDatasource 的 resolveLibraryCalls 计数（「零 Ancestors」护栏）。
    }

    /**
     * P5o.2 主判据（ADR-0069 §4.8.2）：Browse 恒走 CachedQueryResult 快照，
     * 即使投影已就绪、且成员表内容与快照不同。成员表派生内容（local-member-only）必须不出现。
     * P7.1：原 latest 半边随旧 suspend latest 读一并删除（latest 端点已退役）。
     */
    @Test
    fun browseReadsSnapshotEvenWhenMembershipProjectionIsInitialized() = runTest {
        val snapshotItem = mediaItem("snapshot-item", "Snapshot item")
        // memberOnly 放在另一库：经库限定 browse 写入其摘要行（生产路径），但不进主查询的快照。
        val memberLibrary = LibraryId("member-library")
        val memberOnly = mediaItem("member-only", "Member only").copy(libraryId = memberLibrary)
        val datasource = CountingMediaDatasource(
            // 替身遵守库限定查询语义（P5n 教训）：主查询（libraryId=null）只见 snapshotItem。
            browseQueryHandler = { query ->
                val items = (if (query.libraryId == memberLibrary) listOf(memberOnly) else listOf(snapshotItem))
                    .filter { query.mediaTypes.isEmpty() || it.type in query.mediaTypes }
                DatasourceResult.Success(
                    PagedResult(items, totalRecordCount = items.size),
                    serverDate = Instant.parse("2026-08-30T07:30:51Z"),
                )
            },
        )
        val recorder = SqlStatementRecorder()
        val fixture = fixture(datasource = datasource, withSession = true, statementRecorder = recorder)
        // 快照：经生产写入路径用同一查询形状写 CachedQueryResult（browseCacheKey 含 libraryId=null 段）。
        val browseQuery = MediaQuery(serverId, cachePolicy = CachePolicy.ForceRefresh)
        assertEquals(listOf(snapshotItem.ref), assertSuccess(fixture.repository.browseOnce(browseQuery)).map { it.ref })
        assertEquals(
            listOf(memberOnly.ref),
            assertSuccess(fixture.repository.browseOnce(
                MediaQuery(serverId, libraryId = memberLibrary, cachePolicy = CachePolicy.ForceRefresh),
            )).map { it.ref },
        )
        // 投影就绪 + 成员表只含另一条目（user 轴路径，intent=0）。
        MediaMembershipStore(fixture.cache).replaceMembersAndWatermark(
            serverId,
            userId,
            listOf(memberOnly.ref.mediaId),
            MediaSyncWatermark(MembershipSyncWatermark(Instant.fromEpochMilliseconds(1_000L))),
            1_000L,
        )
        assertNotNull(MediaMembershipStore(fixture.cache).watermark(serverId, userId).watermark)
        // memberOnly 需有可读摘要，否则派生路径对它返回 Corrupt 而非派生内容，主判据会被
        // 「NotFound/Corrupt 不同于快照内容」这种不同机制的红污染。
        assertEquals(1L, fixture.driver.singleLong("SELECT COUNT(*) FROM CachedMediaItem WHERE media_id = 'member-only'"))

        recorder.reset()
        assertEquals(
            listOf(snapshotItem.ref),
            assertSuccess(fixture.repository.browseOnce(browseQuery.copy(cachePolicy = CachePolicy.CacheOnly))).map { it.ref },
        )
        // 读路径不读成员表、不读投影就绪水位。
        assertTrue(
            recorder.statements.none { "CachedMediaLibraryMembership" in it.sql },
            "Browse 读不得触碰成员表",
        )
        assertTrue(
            recorder.statements.none { "watermark_epoch_ms IS NOT NULL" in it.sql },
            "Browse 读不得查询投影就绪水位",
        )
    }

    /** P5o.2 护栏 a：Favorites/WatchHistory 在投影就绪时仍走派生路径（仍查成员表）。 */
    @Test
    fun favoritesAndWatchHistoryStillReadDerivedWhenProjectionIsInitialized() = runTest {
        val favorite = mediaItem("derived-favorite", "Derived favorite")
        val datasource = CountingMediaDatasource(
            browseItems = listOf(favorite),
            browseServerDate = Instant.parse("2026-08-30T07:30:51Z"),
            browseTotalRecordCount = 1,
        )
        val recorder = SqlStatementRecorder()
        val fixture = fixture(datasource = datasource, withSession = true, statementRecorder = recorder)
        assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId, cachePolicy = CachePolicy.ForceRefresh)))
        MediaMembershipStore(fixture.cache).replaceMembersAndWatermark(
            serverId,
            userId,
            listOf(favorite.ref.mediaId),
            MediaSyncWatermark(MembershipSyncWatermark(Instant.fromEpochMilliseconds(1_000L))),
            1_000L,
        )

        recorder.reset()
        val favorites = assertSuccess(fixture.repository.favoritesOnce(
            MediaQuery(serverId, mediaTypes = setOf(MediaType.Movie), cachePolicy = CachePolicy.CacheOnly)))
        assertEquals(listOf(favorite.ref), favorites.map { (it as SearchResult.Media).item.ref })
        assertTrue(recorder.statements.any { "CachedMediaLibraryMembership" in it.sql && it.isQuery },
            "Favorites 派生读必须查成员表")

        recorder.reset()
        assertSuccess(fixture.repository.watchHistoryOnce(MediaQuery(serverId, cachePolicy = CachePolicy.CacheOnly)))
        assertTrue(recorder.statements.any { "CachedMediaLibraryMembership" in it.sql && it.isQuery },
            "WatchHistory 派生读必须查成员表")
    }

    /**
     * P5p.1 主判据（ADR-0069 §4.10）：本机准入不再解析库——本地有可读摘要即入成员表。
     * 摘要 libraryId 刻意为 null、不调 libraries()（不种 CachedLibrary）、不写任何归属行；
     * HEAD 上三条归属路径全废 ⇒ 恒 MissingLibrary ⇒ 成员 0 行（红 expected:<1> but was:<0>）。
     */
    @Test
    fun localFavoriteIsAdmittedWithoutAnyLibraryEvidence() = runTest {
        val logger = RecordingAppLogger()
        val item = mediaItem("no-library-local", "No library local").copy(libraryId = null, isFavorite = false)
        val datasource = CountingMediaDatasource(browseItems = listOf(item))
        val fixture = fixture(datasource = datasource, withSession = true, logger = logger)
        assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId)))
        assertEquals(0, datasource.libraryCalls, "准入不得依赖库清单")
        // 投影就绪（metadata 水位 + lastRefresh 非空）；成员表仍为空——成员只能来自本地准入。
        fixture.cache.cachedMediaSyncWatermarkQueries.upsert(
            server_id = serverId.value,
            user_id = userId.value,
            watermark_epoch_ms = 1_000L,
            last_refresh_epoch_ms = 1_000L,
        )

        assertSuccess(fixture.repository.setFavorite(item.ref, favorite = true))

        assertEquals(1L, fixture.driver.singleLong("SELECT COUNT(*) FROM CachedMediaLibraryMembership"))
        assertEquals(1L, fixture.driver.singleLong("SELECT local_intent FROM CachedMediaLibraryMembership"))
        assertEquals(
            listOf(item.ref),
            assertSuccess(fixture.repository.favoritesOnce(MediaQuery(serverId, cachePolicy = CachePolicy.CacheOnly)))
                .map { (it as SearchResult.Media).item.ref },
        )
        assertTrue(
            logger.entries.none { it.tag == "PendingOperationStore" && it.message.contains("reason=") },
            "无库证据不再是准入跳过原因",
        )
    }

    /**
     * P5p.1 主判据（ADR-0069 §4.10）：带 libraryId 的收藏查询退回服务器快照，不再按库派生。
     * 库标签由页面自带 ParentId 接口提供（快照端点自带库限定），成员表不再有库维度。
     * HEAD 上该读走 selectByLibrary 成员派生（红 expected:<[snapshot-item]> but was:<[member-only]>）。
     */
    @Test
    fun libraryScopedFavoritesReadServerSnapshotNotMembership() = runTest {
        val snapshotItem = mediaItem("snapshot-item", "Snapshot item")
        val memberOnly = mediaItem("member-only", "Member only").copy(isFavorite = true)
        val datasource = CountingMediaDatasource(
            browseItems = listOf(memberOnly),
            watchHistoryItems = listOf(memberOnly),
            favoriteResults = emptyList(),
            activityServerDate = Instant.parse("2026-08-30T07:30:51Z"),
        )
        val fixture = fixture(datasource = datasource, withSession = true)
        // 投影就绪 + member-only 入成员表（生产 user bootstrap 路径；favoriteResults 此刻为空，
        // snapshot-item 不得经 bootstrap 进成员表）。
        assertSuccess(fixture.repository.synchronizeLibraryMembership(serverId))
        assertEquals(
            listOf(memberOnly.ref.mediaId),
            MediaMembershipStore(fixture.cache).allMediaIds(serverId, userId),
        )

        // 快照：带 libraryId 的收藏查询在线一次，服务器返回 snapshot-item。
        datasource.favoriteResults = listOf(SearchResult.Media(snapshotItem))
        val libraryScoped = MediaQuery(
            serverId, libraryId = libraryId, mediaTypes = setOf(MediaType.Movie),
            cachePolicy = CachePolicy.ForceRefresh,
        )
        assertEquals(
            listOf(snapshotItem.ref),
            assertSuccess(fixture.repository.favoritesOnce(libraryScoped)).map { (it as SearchResult.Media).item.ref },
        )

        assertEquals(
            listOf(snapshotItem.ref),
            assertSuccess(fixture.repository.favoritesOnce(libraryScoped.copy(cachePolicy = CachePolicy.CacheOnly)))
                .map { (it as SearchResult.Media).item.ref },
            "带 libraryId 的 CacheOnly 读必须返回服务器快照，不是成员表派生",
        )
    }

    /**
     * P5p.2 主判据（ADR-0069 §4.10）：同步唯一路径 = Resume + 收藏两份完整清单。
     * 零库枚举、零 MinDate 增量、零逐条祖先链。HEAD 上预种双轴水位 + user 标记后走
     * 按库增量枚举（N 次 browse）+ user 轴增量（1 次 browse）⇒ 红 expected:<0> but was:<N>。
     */
    @Test
    fun syncPullsResumeAndFavoritesListsOnlyAndNeverEnumeratesOrResolvesLibraries() = runTest {
        val secondLibrary = LibraryId("library-2")
        val resumeItem = mediaItem("list-resume", "List resume")
        val favoriteItem = mediaItem("list-favorite", "List favorite")
        val datasource = CountingMediaDatasource(
            libraryItems = listOf(library(libraryId.value, "One"), library(secondLibrary.value, "Two")),
            // browseItems + browseServerDate：HEAD 红态的增量轴走默认 browse，缺 Date 会让红停在
            // assertSuccess 而非被测断言（P5o.3 踩过的假红）。
            browseItems = listOf(mediaItem("browse-only", "Browse only")),
            browseServerDate = Instant.parse("2026-09-10T08:00:00Z"),
            watchHistoryItems = listOf(resumeItem),
            favoriteResults = listOf(SearchResult.Media(favoriteItem)),
            activityServerDate = Instant.parse("2026-09-12T08:00:00Z"),
        )
        val fixture = fixture(datasource = datasource, withSession = true)
        seedDualAxisWatermarks(fixture)

        assertSuccess(fixture.repository.synchronizeLibraryMembership(serverId))

        assertEquals(0, datasource.browseCalls, "同步不得枚举库或拉增量")
        assertEquals(0, datasource.libraryCalls, "同步不得取库清单")
        assertEquals(0, datasource.resolveLibraryCalls, "同步不得逐条祖先链解析归属")
        assertEquals(1, datasource.watchHistoryCalls, "Resume 清单恰好拉取一次")
        assertEquals(1, datasource.favoritesCalls, "收藏清单恰好拉取一次")
        assertEquals(
            setOf(resumeItem.ref.mediaId, favoriteItem.ref.mediaId),
            MediaMembershipStore(fixture.cache).allMediaIds(serverId, userId).toSet(),
            "成员 = 两份清单条目的并集",
        )
        val watermark = MediaMembershipStore(fixture.cache).watermark(serverId, userId)
        val expected = Instant.parse("2026-09-12T08:00:00Z") - 1.seconds
        assertEquals(expected, watermark.watermark?.value, "水位 = 清单 serverDate - 1s")
    }

    /**
     * P5p.2 主判据（ADR-0069 §4.10）：全列表对账——收藏清单不含的成员条目，committed
     * is_favorite 清零（别的设备取消收藏）。HEAD 增量不会清 ⇒ 红 expected:<[]> but was:<[item]>。
     */
    @Test
    fun syncReconcilesFavoriteRemovedOnAnotherDevice() = runTest {
        var now = 1_000L
        val item = mediaItem("unfavorited-elsewhere", "Unfavorited elsewhere")
        val datasource = CountingMediaDatasource(
            browseItems = listOf(item),
            browseServerDate = Instant.parse("2026-09-10T08:00:00Z"),
            watchHistoryItems = emptyList(),
            favoriteResults = emptyList(),
            activityServerDate = Instant.parse("2026-09-12T08:00:00Z"),
        )
        val fixture = fixture(datasource = datasource, withSession = true, clock = { now })
        assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId)))
        fixture.cache.cachedMediaLibraryMembershipQueries.insertOrIgnore(
            serverId.value, userId.value, item.ref.mediaId.value)
        seedDualAxisWatermarks(fixture)
        now = 2_000L

        assertSuccess(fixture.repository.synchronizeLibraryMembership(serverId))

        assertEquals(
            emptyList(),
            assertSuccess(fixture.repository.favoritesOnce(MediaQuery(serverId, cachePolicy = CachePolicy.CacheOnly)))
                .map { (it as SearchResult.Media).item.ref },
            "另一台设备已取消收藏：收藏派生不得再返回该条目",
        )
        assertEquals(
            0L,
            fixture.driver.singleLong("SELECT is_favorite FROM CachedMediaUserState WHERE media_id = 'unfavorited-elsewhere'"),
            "committed 收藏值必须被对账清零",
        )
    }

    /**
     * P5p.2 主判据（ADR-0069 §4.10）：完整清单 ⇒ 替换是正确语义——清单外的远端成员退休；
     * local_intent=1 的本机声明保留（清单外不被观察），清单内的本机声明被观察释放。
     * HEAD 增量只 upsert 不删除 ⇒ 红 expected:<0> but was:<1>。
     */
    @Test
    fun syncRetiresRemoteMembersAbsentFromListsAndKeepsLocalClaims() = runTest {
        var now = 1_000L
        val remoteOnly = mediaItem("retire-remote", "Retire remote")
        val localKept = mediaItem("retire-local", "Retire local").copy(isFavorite = false)
        val localObserved = mediaItem("retire-observed", "Retire observed").copy(isFavorite = false)
        val datasource = CountingMediaDatasource(
            browseItems = listOf(remoteOnly, localKept, localObserved),
            browseServerDate = Instant.parse("2026-09-10T08:00:00Z"),
            watchHistoryItems = emptyList(),
            favoriteResults = listOf(SearchResult.Media(mediaItem("retire-observed", "Retire observed"))),
            activityServerDate = Instant.parse("2026-09-12T08:00:00Z"),
        )
        val fixture = fixture(datasource = datasource, withSession = true, clock = { now })
        assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId)))
        fixture.cache.cachedMediaLibraryMembershipQueries.insertOrIgnore(
            serverId.value, userId.value, remoteOnly.ref.mediaId.value)
        assertSuccess(fixture.repository.setFavorite(localKept.ref, favorite = true))
        assertSuccess(fixture.repository.setFavorite(localObserved.ref, favorite = true))
        seedDualAxisWatermarks(fixture)
        now = 2_000L

        assertSuccess(fixture.repository.synchronizeLibraryMembership(serverId))

        assertEquals(0L, fixture.driver.singleLong(
            "SELECT COUNT(*) FROM CachedMediaLibraryMembership WHERE media_id = 'retire-remote'"),
            "清单外的远端成员必须退休")
        assertEquals(1L, fixture.driver.singleLong(
            "SELECT local_intent FROM CachedMediaLibraryMembership WHERE media_id = 'retire-local'"),
            "清单外的本机声明保留")
        assertEquals(0L, fixture.driver.singleLong(
            "SELECT local_intent FROM CachedMediaLibraryMembership WHERE media_id = 'retire-observed'"),
            "清单内的本机声明被观察释放")
    }

    /**
     * P5p.2 护栏：对账不碰 pending 覆盖层、不清比列表响应更晚写入的 committed 行。
     * 变异红：去掉 cached_at_epoch_ms < ? 守卫 ⇒ (b) 变红（ newer-commit 被误清）。
     */
    @Test
    fun reconciliationLeavesPendingOverlayAndNewerCommitsUntouched() = runTest {
        var now = 1_000L
        // (a) 离线收藏（pending SetFavorite=true）：列表不含 ⇒ committed 被对账清零，有效态仍 true。
        val pendingFavorite = mediaItem("pending-favorite", "Pending favorite")
        // (b) committed 行 cached_at 晚于列表响应（队列在响应之后确认的形态）⇒ 守卫保护。
        val newerCommit = mediaItem("newer-commit", "Newer commit")
        val datasource = CountingMediaDatasource(
            browseItems = listOf(pendingFavorite, newerCommit),
            browseServerDate = Instant.parse("2026-09-10T08:00:00Z"),
            watchHistoryItems = emptyList(),
            favoriteResults = emptyList(),
            activityServerDate = Instant.parse("2026-09-12T08:00:00Z"),
        )
        val fixture = fixture(datasource = datasource, withSession = true, clock = { now })
        assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId)))
        fixture.cache.cachedMediaLibraryMembershipQueries.insertOrIgnore(
            serverId.value, userId.value, newerCommit.ref.mediaId.value)
        assertSuccess(fixture.repository.setFavorite(pendingFavorite.ref, favorite = true))
        fixture.driver.execute(null,
            "UPDATE CachedMediaUserState SET cached_at_epoch_ms = 5000 WHERE media_id = 'newer-commit'", 0, null)
        seedDualAxisWatermarks(fixture)
        now = 2_000L

        assertSuccess(fixture.repository.synchronizeLibraryMembership(serverId))

        assertTrue(
            assertSuccess(fixture.repository.cachedSummary(pendingFavorite.ref)).isFavorite,
            "pending 覆盖层不受对账影响：有效态仍为收藏",
        )
        assertEquals(
            0L,
            fixture.driver.singleLong("SELECT is_favorite FROM CachedMediaUserState WHERE media_id = 'pending-favorite'"),
            "列表不含的 committed 收藏被对账清零（pending 仍在，有效态不受影响）",
        )
        assertEquals(
            1L,
            fixture.driver.singleLong("SELECT is_favorite FROM CachedMediaUserState WHERE media_id = 'newer-commit'"),
            "cached_at 晚于列表响应的 committed 行不被对账",
        )
    }

    @Test
    fun syncReconcilesDroppedResumeMovieAndDetailEpisodeClearsInProgressAndHealsZeroPositionRows() = runTest {
        var now = 1_000L
        val droppedMovie = mediaItem("dropped-resume-movie", "Dropped resume movie").copy(
            isFavorite = false,
            watchedState = WatchedState(
                serverId = serverId,
                userId = userId,
                mediaId = MediaId("dropped-resume-movie"),
                status = WatchStatus.InProgress,
                position = PlaybackPosition(60.seconds, 120.seconds),
                lastPlayedDate = Instant.fromEpochMilliseconds(1_700_000_000_000L),
            ),
        )
        val poisonedMovie = mediaItem("poisoned-resume-movie", "Poisoned resume movie").copy(
            isFavorite = false,
            watchedState = WatchedState(
                serverId = serverId,
                userId = userId,
                mediaId = MediaId("poisoned-resume-movie"),
                status = WatchStatus.InProgress,
                position = PlaybackPosition(0.seconds, 120.seconds),
                lastPlayedDate = Instant.fromEpochMilliseconds(1_700_000_000_000L),
            ),
        )
        val watchedWithPos = mediaItem("watched-with-pos", "Watched with position").copy(
            isFavorite = false,
            watchedState = WatchedState(
                serverId = serverId,
                userId = userId,
                mediaId = MediaId("watched-with-pos"),
                status = WatchStatus.Watched,
                position = PlaybackPosition(20.seconds, 120.seconds),
            ),
        )
        val baseDetail = fullDetail()
        val seriesDetail = baseDetail.copy(
            watchedState = WatchedState(serverId, userId, baseDetail.ref.mediaId, WatchStatus.Unwatched),
            isFavorite = true,
            episodes = baseDetail.episodes.mapIndexed { index, episode ->
                if (index == 0) {
                    episode.copy(
                        watchedState = WatchedState(
                            serverId = serverId,
                            userId = userId,
                            mediaId = episode.id,
                            status = WatchStatus.InProgress,
                            position = PlaybackPosition(30.seconds, 45.seconds),
                            lastPlayedDate = Instant.fromEpochMilliseconds(1_700_000_000_000L),
                        ),
                    )
                } else {
                    episode.copy(
                        watchedState = WatchedState(serverId, userId, episode.id, WatchStatus.Unwatched),
                    )
                }
            },
        )
        val seriesItem = mediaItem(seriesDetail.ref.mediaId.value, seriesDetail.title).copy(
            type = MediaType.Series,
            isFavorite = true,
            watchedState = WatchedState(serverId, userId, seriesDetail.ref.mediaId, WatchStatus.Unwatched),
        )
        val droppedEpisodeId = seriesDetail.episodes.first().id
        val datasource = CountingMediaDatasource(
            browseItems = listOf(droppedMovie, poisonedMovie, watchedWithPos, seriesItem),
            detailResult = seriesDetail,
            browseServerDate = Instant.parse("2026-09-10T08:00:00Z"),
            watchHistoryItems = emptyList(),
            favoriteResults = listOf(SearchResult.Media(seriesItem)),
            activityServerDate = Instant.parse("2026-09-12T08:00:00Z"),
        )
        val fixture = fixture(datasource = datasource, withSession = true, clock = { now })
        assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId)))
        assertSuccess(fixture.repository.details(seriesDetail.ref))
        // Locally favorite the two movies so they remain in membership (local_intent = 1) after sync.
        assertSuccess(fixture.repository.setFavorite(droppedMovie.ref, favorite = true))
        assertSuccess(fixture.repository.setFavorite(poisonedMovie.ref, favorite = true))
        // Seed membership for the watched item and the detail-cached episode that was previously in Resume.
        fixture.cache.cachedMediaLibraryMembershipQueries.insertOrIgnore(
            serverId.value, userId.value, watchedWithPos.ref.mediaId.value,
        )
        fixture.cache.cachedMediaLibraryMembershipQueries.insertOrIgnore(
            serverId.value, userId.value, droppedEpisodeId.value,
        )
        seedDualAxisWatermarks(fixture)
        now = 2_000L

        assertSuccess(fixture.repository.synchronizeLibraryMembership(serverId))

        // Committed user state: InProgress cleared to NULL and position zeroed for dropped, poisoned, and episode rows,
        // while duration and last_played_epoch_ms remain intact.
        assertEquals(0L, fixture.driver.singleLong("SELECT playback_position_ms FROM CachedMediaUserState WHERE media_id = 'dropped-resume-movie'"))
        assertNull(fixture.driver.singleString("SELECT watched_status FROM CachedMediaUserState WHERE media_id = 'dropped-resume-movie'"))
        assertEquals(120_000L, fixture.driver.singleLong("SELECT playback_duration_ms FROM CachedMediaUserState WHERE media_id = 'dropped-resume-movie'"))
        assertEquals(1_700_000_000_000L, fixture.driver.singleLong("SELECT last_played_epoch_ms FROM CachedMediaUserState WHERE media_id = 'dropped-resume-movie'"))
        assertEquals(0L, fixture.driver.singleLong("SELECT playback_position_ms FROM CachedMediaUserState WHERE media_id = 'poisoned-resume-movie'"))
        assertNull(fixture.driver.singleString("SELECT watched_status FROM CachedMediaUserState WHERE media_id = 'poisoned-resume-movie'"))
        assertEquals(0L, fixture.driver.singleLong("SELECT playback_position_ms FROM CachedMediaUserState WHERE media_id = '${droppedEpisodeId.value}'"))
        assertNull(fixture.driver.singleString("SELECT watched_status FROM CachedMediaUserState WHERE media_id = '${droppedEpisodeId.value}'"))
        assertEquals(45_000L, fixture.driver.singleLong("SELECT playback_duration_ms FROM CachedMediaUserState WHERE media_id = '${droppedEpisodeId.value}'"))
        assertEquals(1_700_000_000_000L, fixture.driver.singleLong("SELECT last_played_epoch_ms FROM CachedMediaUserState WHERE media_id = '${droppedEpisodeId.value}'"))
        // Existing Watched status is preserved while position is zeroed.
        assertEquals(0L, fixture.driver.singleLong("SELECT playback_position_ms FROM CachedMediaUserState WHERE media_id = 'watched-with-pos'"))
        assertEquals(WatchStatus.Watched.name, fixture.driver.singleString("SELECT watched_status FROM CachedMediaUserState WHERE media_id = 'watched-with-pos'"))

        // Reconciled (NULL, 0, duration, lastPlayed) rows must remain unknown (watchedState == null),
        // never fabricated into explicit Unwatched and never re-entering Continue Watching.
        val droppedSummary = assertSuccess(fixture.repository.cachedSummary(droppedMovie.ref))
        assertNull(droppedSummary.watchedState)
        assertTrue(droppedSummary.isFavorite)
        val poisonedSummary = assertSuccess(fixture.repository.cachedSummary(poisonedMovie.ref))
        assertNull(poisonedSummary.watchedState)
        assertTrue(poisonedSummary.isFavorite)

        // Continue Watching (derived WatchHistory) must no longer contain any of the dropped items.
        assertEquals(
            emptyList(),
            assertSuccess(fixture.repository.watchHistoryOnce(MediaQuery(serverId, cachePolicy = CachePolicy.CacheOnly)))
                .map { it.ref },
        )
        // Favorited movies and series remain in Favorites.
        assertEquals(
            setOf(droppedMovie.ref, poisonedMovie.ref, seriesItem.ref),
            assertSuccess(fixture.repository.favoritesOnce(MediaQuery(serverId, cachePolicy = CachePolicy.CacheOnly)))
                .map { (it as SearchResult.Media).item.ref }
                .toSet(),
        )
        // Cached series detail remains readable (not Corrupt) and falls back to server unplayedItemCount.
        val cachedDetail = assertSuccess(fixture.repository.cachedDetail(seriesDetail.ref))
        assertNull(cachedDetail.episodes.first().watchedState)
        assertEquals(2, cachedDetail.seasons.single().unplayedItemCount)
    }

    @Test
    fun resumeReconciliationKeepsPendingOverlaysAndNewerCommitsIntact() = runTest {
        var now = 1_000L
        val pendingProgress = mediaItem("pending-progress-movie", "Pending progress movie").copy(
            isFavorite = false,
            watchedState = WatchedState(
                serverId = serverId,
                userId = userId,
                mediaId = MediaId("pending-progress-movie"),
                status = WatchStatus.InProgress,
                position = PlaybackPosition(30.seconds, 120.seconds),
                lastPlayedDate = Instant.fromEpochMilliseconds(1_000L),
            ),
        )
        val pendingWatched = mediaItem("pending-watched-movie", "Pending watched movie").copy(
            isFavorite = false,
            watchedState = WatchedState(
                serverId = serverId,
                userId = userId,
                mediaId = MediaId("pending-watched-movie"),
                status = WatchStatus.InProgress,
                position = PlaybackPosition(30.seconds, 120.seconds),
                lastPlayedDate = Instant.fromEpochMilliseconds(1_000L),
            ),
        )
        val newerResume = mediaItem("newer-resume-movie", "Newer resume movie").copy(
            isFavorite = false,
            watchedState = WatchedState(
                serverId = serverId,
                userId = userId,
                mediaId = MediaId("newer-resume-movie"),
                status = WatchStatus.InProgress,
                position = PlaybackPosition(45.seconds, 120.seconds),
            ),
        )
        val datasource = CountingMediaDatasource(
            browseItems = listOf(pendingProgress, pendingWatched, newerResume),
            browseServerDate = Instant.parse("2026-09-10T08:00:00Z"),
            watchHistoryItems = emptyList(),
            favoriteResults = emptyList(),
            activityServerDate = Instant.parse("2026-09-12T08:00:00Z"),
        )
        val fixture = fixture(datasource = datasource, withSession = true, clock = { now })
        assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId)))
        val progressOp = fixture.pendingOperationStore.enqueueProgress(
            PlaybackProgressReport(
                serverId = serverId,
                userId = userId,
                mediaId = pendingProgress.ref.mediaId,
                position = 90.seconds,
                duration = 120.seconds,
            ),
            lastPlayedEpochMs = 1_500L,
        )
        fixture.pendingOperationStore.enqueue(
            PendingOperationInput(
                serverId = serverId.value,
                userId = userId.value,
                entityId = pendingWatched.ref.mediaId.value,
                kind = PendingOperationKind.SetWatched,
                payload = WatchStatus.Watched.name,
            ),
        )
        fixture.cache.cachedMediaLibraryMembershipQueries.insertOrIgnore(
            serverId.value, userId.value, newerResume.ref.mediaId.value,
        )
        fixture.driver.execute(
            null,
            "UPDATE CachedMediaUserState SET cached_at_epoch_ms = 5000 WHERE media_id = 'newer-resume-movie'",
            0,
            null,
        )
        seedDualAxisWatermarks(fixture)
        now = 2_000L

        assertSuccess(fixture.repository.synchronizeLibraryMembership(serverId))

        // Committed rows for older entries are reconciled.
        assertNull(fixture.driver.singleString("SELECT watched_status FROM CachedMediaUserState WHERE media_id = 'pending-progress-movie'"))
        assertEquals(0L, fixture.driver.singleLong("SELECT playback_position_ms FROM CachedMediaUserState WHERE media_id = 'pending-progress-movie'"))
        assertNull(fixture.driver.singleString("SELECT watched_status FROM CachedMediaUserState WHERE media_id = 'pending-watched-movie'"))
        // Newer committed row (cached_at >= responseReceivedAt) is untouched.
        assertEquals(WatchStatus.InProgress.name, fixture.driver.singleString("SELECT watched_status FROM CachedMediaUserState WHERE media_id = 'newer-resume-movie'"))
        assertEquals(45_000L, fixture.driver.singleLong("SELECT playback_position_ms FROM CachedMediaUserState WHERE media_id = 'newer-resume-movie'"))

        // Effective projection must NOT fabricate watched_status = InProgress for Pending SetProgress.
        val pendingEffective = fixture.cache.cachedMediaUserStateQueries
            .selectEffectiveUserStates(serverId.value, userId.value, listOf(pendingProgress.ref.mediaId.value))
            .executeAsOne()
        assertNull(pendingEffective.watched_status)
        assertEquals(90_000L, pendingEffective.playback_position_ms)

        // Effective overlays still win in domain reads and Continue Watching while Pending.
        val effectiveProgress = assertSuccess(fixture.repository.cachedSummary(pendingProgress.ref))
        assertEquals(WatchStatus.InProgress, effectiveProgress.watchedState?.status)
        assertEquals(90.seconds, effectiveProgress.watchedState?.position?.position)
        val effectiveWatched = assertSuccess(fixture.repository.cachedSummary(pendingWatched.ref))
        assertEquals(WatchStatus.Watched, effectiveWatched.watchedState?.status)
        val historyPending = assertSuccess(fixture.repository.watchHistoryOnce(MediaQuery(serverId, cachePolicy = CachePolicy.CacheOnly)))
        assertEquals(listOf(pendingProgress.ref), historyPending.map { it.ref })

        // Transition SetProgress to InFlight: effective watched_status stays NULL, committed row stays untouched,
        // and the item remains in Continue Watching.
        fixture.pendingOperationStore.markInFlight(progressOp.id)
        val inFlightEffective = fixture.cache.cachedMediaUserStateQueries
            .selectEffectiveUserStates(serverId.value, userId.value, listOf(pendingProgress.ref.mediaId.value))
            .executeAsOne()
        assertNull(inFlightEffective.watched_status)
        assertEquals(90_000L, inFlightEffective.playback_position_ms)
        assertNull(fixture.driver.singleString("SELECT watched_status FROM CachedMediaUserState WHERE media_id = 'pending-progress-movie'"))
        val effectiveInFlight = assertSuccess(fixture.repository.cachedSummary(pendingProgress.ref))
        assertEquals(WatchStatus.InProgress, effectiveInFlight.watchedState?.status)
        assertEquals(90.seconds, effectiveInFlight.watchedState?.position?.position)
        val historyInFlight = assertSuccess(fixture.repository.watchHistoryOnce(MediaQuery(serverId, cachePolicy = CachePolicy.CacheOnly)))
        assertEquals(listOf(pendingProgress.ref), historyInFlight.map { it.ref })
    }

    @Test
    fun resumeReconciliationInterleavingPreservesSetWatchedAndSetProgressOrderInBothDirections() = runTest {
        var now = 1_000L
        val progressThenWatched = mediaItem("progress-then-watched", "Progress then watched").copy(
            isFavorite = false,
            watchedState = WatchedState(
                serverId = serverId,
                userId = userId,
                mediaId = MediaId("progress-then-watched"),
                status = WatchStatus.InProgress,
                position = PlaybackPosition(30.seconds, 120.seconds),
                lastPlayedDate = Instant.fromEpochMilliseconds(1_000L),
            ),
        )
        val watchedThenProgress = mediaItem("watched-then-progress", "Watched then progress").copy(
            isFavorite = false,
            watchedState = WatchedState(
                serverId = serverId,
                userId = userId,
                mediaId = MediaId("watched-then-progress"),
                status = WatchStatus.InProgress,
                position = PlaybackPosition(30.seconds, 120.seconds),
                lastPlayedDate = Instant.fromEpochMilliseconds(1_000L),
            ),
        )
        val confirmedWatchedWithNewProgress = mediaItem("confirmed-watched-new-progress", "Confirmed watched new progress").copy(
            isFavorite = false,
            watchedState = WatchedState(
                serverId = serverId,
                userId = userId,
                mediaId = MediaId("confirmed-watched-new-progress"),
                status = WatchStatus.Watched,
                position = PlaybackPosition(15.seconds, 120.seconds),
                lastPlayedDate = Instant.fromEpochMilliseconds(1_000L),
            ),
        )
        val datasource = CountingMediaDatasource(
            browseItems = listOf(progressThenWatched, watchedThenProgress, confirmedWatchedWithNewProgress),
            browseServerDate = Instant.parse("2026-09-10T08:00:00Z"),
            watchHistoryItems = emptyList(),
            favoriteResults = emptyList(),
            activityServerDate = Instant.parse("2026-09-12T08:00:00Z"),
        )
        val fixture = fixture(datasource = datasource, withSession = true, clock = { now })
        assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId)))

        // Order 1: InFlight SetProgress followed by newer Pending SetWatched -> SetWatched wins, excluded from Continue Watching.
        val firstProgressOp = fixture.pendingOperationStore.enqueueProgress(
            PlaybackProgressReport(
                serverId = serverId,
                userId = userId,
                mediaId = progressThenWatched.ref.mediaId,
                position = 60.seconds,
                duration = 120.seconds,
            ),
            lastPlayedEpochMs = 1_500L,
        )
        fixture.pendingOperationStore.markInFlight(firstProgressOp.id)
        fixture.pendingOperationStore.enqueue(
            PendingOperationInput(
                serverId = serverId.value,
                userId = userId.value,
                entityId = progressThenWatched.ref.mediaId.value,
                kind = PendingOperationKind.SetWatched,
                payload = WatchStatus.Watched.name,
            ),
        )

        // Order 2: Pending SetWatched followed by newer Pending SetProgress -> watched_status preserved, positive progress enters Continue Watching.
        fixture.pendingOperationStore.enqueue(
            PendingOperationInput(
                serverId = serverId.value,
                userId = userId.value,
                entityId = watchedThenProgress.ref.mediaId.value,
                kind = PendingOperationKind.SetWatched,
                payload = WatchStatus.Watched.name,
            ),
        )
        val secondProgressOp = fixture.pendingOperationStore.enqueueProgress(
            PlaybackProgressReport(
                serverId = serverId,
                userId = userId,
                mediaId = watchedThenProgress.ref.mediaId,
                position = 75.seconds,
                duration = 120.seconds,
            ),
            lastPlayedEpochMs = 1_600L,
        )

        // Confirmed Watched + newer Pending/InFlight SetProgress -> confirmed Watched is NOT rewritten, positive progress enters Continue Watching.
        val thirdProgressOp = fixture.pendingOperationStore.enqueueProgress(
            PlaybackProgressReport(
                serverId = serverId,
                userId = userId,
                mediaId = confirmedWatchedWithNewProgress.ref.mediaId,
                position = 40.seconds,
                duration = 120.seconds,
            ),
            lastPlayedEpochMs = 1_700L,
        )

        seedDualAxisWatermarks(fixture)
        now = 2_000L
        assertSuccess(fixture.repository.synchronizeLibraryMembership(serverId))

        // Committed rows: old InProgress cleared to NULL/0, confirmed Watched preserved with position 0.
        assertNull(fixture.driver.singleString("SELECT watched_status FROM CachedMediaUserState WHERE media_id = 'progress-then-watched'"))
        assertNull(fixture.driver.singleString("SELECT watched_status FROM CachedMediaUserState WHERE media_id = 'watched-then-progress'"))
        assertEquals(WatchStatus.Watched.name, fixture.driver.singleString("SELECT watched_status FROM CachedMediaUserState WHERE media_id = 'confirmed-watched-new-progress'"))
        assertEquals(0L, fixture.driver.singleLong("SELECT playback_position_ms FROM CachedMediaUserState WHERE media_id = 'confirmed-watched-new-progress'"))

        // Order 1 assertions: SetWatched wins over earlier InFlight SetProgress.
        val effectiveOrder1 = fixture.cache.cachedMediaUserStateQueries
            .selectEffectiveUserStates(serverId.value, userId.value, listOf(progressThenWatched.ref.mediaId.value))
            .executeAsOne()
        assertEquals(WatchStatus.Watched.name, effectiveOrder1.watched_status)
        assertNull(effectiveOrder1.playback_position_ms)
        val summaryOrder1 = assertSuccess(fixture.repository.cachedSummary(progressThenWatched.ref))
        assertEquals(WatchStatus.Watched, summaryOrder1.watchedState?.status)
        assertNull(summaryOrder1.watchedState?.position)

        // Order 2 assertions: SetWatched status preserved while newer SetProgress position wins.
        val effectiveOrder2 = fixture.cache.cachedMediaUserStateQueries
            .selectEffectiveUserStates(serverId.value, userId.value, listOf(watchedThenProgress.ref.mediaId.value))
            .executeAsOne()
        assertEquals(WatchStatus.Watched.name, effectiveOrder2.watched_status)
        assertEquals(75_000L, effectiveOrder2.playback_position_ms)
        val summaryOrder2 = assertSuccess(fixture.repository.cachedSummary(watchedThenProgress.ref))
        assertEquals(WatchStatus.Watched, summaryOrder2.watchedState?.status)
        assertEquals(75.seconds, summaryOrder2.watchedState?.position?.position)

        // Confirmed Watched + newer SetProgress: confirmed status preserved, positive position wins.
        val effectiveOrder3 = fixture.cache.cachedMediaUserStateQueries
            .selectEffectiveUserStates(serverId.value, userId.value, listOf(confirmedWatchedWithNewProgress.ref.mediaId.value))
            .executeAsOne()
        assertEquals(WatchStatus.Watched.name, effectiveOrder3.watched_status)
        assertEquals(40_000L, effectiveOrder3.playback_position_ms)

        // Continue Watching contains Order 2 and Confirmed+Progress, but NOT Order 1.
        val historyPending = assertSuccess(fixture.repository.watchHistoryOnce(MediaQuery(serverId, cachePolicy = CachePolicy.CacheOnly)))
        assertEquals(
            setOf(watchedThenProgress.ref, confirmedWatchedWithNewProgress.ref),
            historyPending.map { it.ref }.toSet(),
        )

        // Transition newer SetProgress ops to InFlight and verify the same behavior holds.
        fixture.pendingOperationStore.markInFlight(secondProgressOp.id)
        fixture.pendingOperationStore.markInFlight(thirdProgressOp.id)
        val historyInFlight = assertSuccess(fixture.repository.watchHistoryOnce(MediaQuery(serverId, cachePolicy = CachePolicy.CacheOnly)))
        assertEquals(
            setOf(watchedThenProgress.ref, confirmedWatchedWithNewProgress.ref),
            historyInFlight.map { it.ref }.toSet(),
        )
        assertEquals(WatchStatus.Watched.name, fixture.driver.singleString("SELECT watched_status FROM CachedMediaUserState WHERE media_id = 'confirmed-watched-new-progress'"))
    }

    @Test
    fun watchHistoryExcludesZeroAndNegativePositionInProgressWhileKeepingNullPositionInProgress() = runTest {
        val zeroPos = mediaItem("inprogress-zero-pos", "InProgress zero pos").copy(
            isFavorite = false,
            watchedState = WatchedState(
                serverId = serverId,
                userId = userId,
                mediaId = MediaId("inprogress-zero-pos"),
                status = WatchStatus.InProgress,
                position = PlaybackPosition(0.seconds, 120.seconds),
            ),
        )
        val negativePos = mediaItem("inprogress-negative-pos", "InProgress negative pos").copy(
            isFavorite = false,
            watchedState = WatchedState(
                serverId = serverId,
                userId = userId,
                mediaId = MediaId("inprogress-negative-pos"),
                status = WatchStatus.InProgress,
                position = PlaybackPosition((-5).seconds, 120.seconds),
            ),
        )
        val nullPos = mediaItem("inprogress-null-pos", "InProgress null pos").copy(
            isFavorite = false,
            watchedState = WatchedState(
                serverId = serverId,
                userId = userId,
                mediaId = MediaId("inprogress-null-pos"),
                status = WatchStatus.InProgress,
                position = null,
            ),
        )
        val unwatchedWithPos = mediaItem("unwatched-positive-pos", "Unwatched positive pos").copy(
            isFavorite = false,
            watchedState = WatchedState(
                serverId = serverId,
                userId = userId,
                mediaId = MediaId("unwatched-positive-pos"),
                status = WatchStatus.Unwatched,
                position = PlaybackPosition(15.seconds, 120.seconds),
            ),
        )
        val fixture = fixture(withSession = true)
        seedBatchMembers(fixture, CacheScope(serverId, userId), listOf(zeroPos, negativePos, nullPos, unwatchedWithPos))
        fixture.cache.cachedMediaSyncWatermarkQueries.upsert(serverId.value, userId.value, 1_000L, 1_000L)

        val history = assertSuccess(fixture.repository.watchHistoryOnce(MediaQuery(serverId, cachePolicy = CachePolicy.CacheOnly)))
        assertEquals(
            setOf(nullPos.ref, unwatchedWithPos.ref),
            history.map { it.ref }.toSet(),
        )
    }

    @Test
    fun syncIncludesSeasonFavoritesWithoutAddingSeasonToWatchHistoryOrHydratingDetails() = runTest {
        val season = mediaItem("fav-season-1", "Season 1").copy(
            type = MediaType.Season,
            seriesRef = MediaRef(serverId, MediaId("series-1")),
            seriesTitle = "Series 1",
            seasonNumber = 1,
            isFavorite = true,
        )
        val movie = mediaItem("fav-movie-1", "Movie 1").copy(isFavorite = true)
        val datasource = CountingMediaDatasource(
            watchHistoryItems = emptyList(),
            favoriteResults = listOf(SearchResult.Media(season), SearchResult.Media(movie)),
            activityServerDate = Instant.parse("2026-09-12T08:00:00Z"),
        )
        val fixture = fixture(datasource = datasource, withSession = true)

        assertSuccess(fixture.repository.synchronizeLibraryMembership(serverId))

        assertEquals(
            listOf(setOf(MediaType.Movie, MediaType.Series, MediaType.Episode)),
            datasource.watchHistoryQueries.map { it.mediaTypes },
            "watchHistory 同步必须保持仅拉取 Movie、Series、Episode",
        )
        assertEquals(
            listOf(setOf(MediaType.Movie, MediaType.Series, MediaType.Season, MediaType.Episode)),
            datasource.favoriteQueries.map { it.mediaTypes },
            "favorites 同步必须包含 MediaType.Season",
        )
        assertEquals(0, datasource.detailsCalls, "Season 收藏不得触发 Episode 详情补取")
        assertEquals(
            setOf(season.ref.mediaId, movie.ref.mediaId),
            MediaMembershipStore(fixture.cache).allMediaIds(serverId, userId).toSet(),
            "收藏的 Season 必须进入 CachedMediaLibraryMembership",
        )

        val seasonFavorites = assertSuccess(
            fixture.repository.favoritesOnce(
                MediaQuery(serverId, mediaTypes = setOf(MediaType.Season), cachePolicy = CachePolicy.CacheOnly),
            ),
        ).map { (it as SearchResult.Media).item }
        assertEquals(listOf(season.ref), seasonFavorites.map { it.ref })
        assertTrue(seasonFavorites.single().isFavorite)

        val watchHistory = assertSuccess(
            fixture.repository.watchHistoryOnce(
                MediaQuery(serverId, cachePolicy = CachePolicy.CacheOnly),
            ),
        )
        assertEquals(emptyList(), watchHistory, "仅收藏的 Season 不得出现在继续观看派生列表中")
    }

    @Test
    fun syncPreservesSeasonFavoritesAcrossReconciliationAndReleasesLocalIntent() = runTest {
        var now = 1_000L
        val syncedSeason = mediaItem("synced-season", "Synced Season").copy(
            type = MediaType.Season,
            seriesRef = MediaRef(serverId, MediaId("series-1")),
            seriesTitle = "Series 1",
            seasonNumber = 1,
            isFavorite = true,
        )
        val localSeason = mediaItem("local-season", "Local Season").copy(
            type = MediaType.Season,
            seriesRef = MediaRef(serverId, MediaId("series-2")),
            seriesTitle = "Series 2",
            seasonNumber = 2,
            isFavorite = false,
        )
        val datasource = CountingMediaDatasource(
            browseItems = listOf(localSeason),
            browseServerDate = Instant.parse("2026-09-10T08:00:00Z"),
            watchHistoryItems = emptyList(),
            favoriteResults = listOf(SearchResult.Media(syncedSeason)),
            activityServerDate = Instant.parse("2026-09-12T08:00:00Z"),
        )
        val fixture = fixture(datasource = datasource, withSession = true, clock = { now })

        // First sync initializes membership with syncedSeason.
        assertSuccess(fixture.repository.synchronizeLibraryMembership(serverId))

        // Cache localSeason summary and favorite it locally so it enters membership with local_intent = 1.
        assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId)))
        assertSuccess(fixture.repository.setFavorite(localSeason.ref, favorite = true))
        assertEquals(
            1L,
            fixture.driver.singleLong(
                "SELECT local_intent FROM CachedMediaLibraryMembership WHERE media_id = 'local-season'",
            ),
        )

        // Second sync returns both syncedSeason and localSeason in favorites.
        now = 2_000L
        datasource.favoriteResults = listOf(
            SearchResult.Media(syncedSeason),
            SearchResult.Media(localSeason.copy(isFavorite = true)),
        )
        datasource.activityServerDate = Instant.parse("2026-09-12T09:00:00Z")
        assertSuccess(fixture.repository.synchronizeLibraryMembership(serverId))

        val seasonFavorites = assertSuccess(
            fixture.repository.favoritesOnce(
                MediaQuery(serverId, mediaTypes = setOf(MediaType.Season), cachePolicy = CachePolicy.CacheOnly),
            ),
        ).map { (it as SearchResult.Media).item.ref }.toSet()
        assertEquals(
            setOf(syncedSeason.ref, localSeason.ref),
            seasonFavorites,
            "后续成员同步对账不得清除仍处于收藏列表中的 Season",
        )
        assertEquals(
            1L,
            fixture.driver.singleLong("SELECT is_favorite FROM CachedMediaUserState WHERE media_id = 'synced-season'"),
        )
        assertEquals(
            1L,
            fixture.driver.singleLong("SELECT is_favorite FROM CachedMediaUserState WHERE media_id = 'local-season'"),
        )
        assertEquals(
            0L,
            fixture.driver.singleLong(
                "SELECT local_intent FROM CachedMediaLibraryMembership WHERE media_id = 'local-season'",
            ),
            "本机收藏的 Season 被远端清单观察后应释放 local_intent",
        )
    }

    @Test
    fun syncReconcilesSeasonFavoriteRemovedOnServer() = runTest {
        var now = 1_000L
        val season = mediaItem("removed-season", "Removed Season").copy(
            type = MediaType.Season,
            seriesRef = MediaRef(serverId, MediaId("series-1")),
            seriesTitle = "Series 1",
            seasonNumber = 1,
            isFavorite = true,
        )
        val datasource = CountingMediaDatasource(
            watchHistoryItems = emptyList(),
            favoriteResults = listOf(SearchResult.Media(season)),
            activityServerDate = Instant.parse("2026-09-12T08:00:00Z"),
        )
        val fixture = fixture(datasource = datasource, withSession = true, clock = { now })

        assertSuccess(fixture.repository.synchronizeLibraryMembership(serverId))
        assertEquals(
            listOf(season.ref),
            assertSuccess(
                fixture.repository.favoritesOnce(
                    MediaQuery(serverId, mediaTypes = setOf(MediaType.Season), cachePolicy = CachePolicy.CacheOnly),
                ),
            ).map { (it as SearchResult.Media).item.ref },
        )

        // Another device unfavorites the season on the server.
        now = 2_000L
        datasource.favoriteResults = emptyList()
        datasource.activityServerDate = Instant.parse("2026-09-12T09:00:00Z")
        assertSuccess(fixture.repository.synchronizeLibraryMembership(serverId))

        assertEquals(
            emptyList(),
            assertSuccess(
                fixture.repository.favoritesOnce(
                    MediaQuery(serverId, mediaTypes = setOf(MediaType.Season), cachePolicy = CachePolicy.CacheOnly),
                ),
            ),
            "远端取消收藏的 Season 必须在后续同步后从收藏列表中移除",
        )
        assertEquals(
            0L,
            fixture.driver.singleLong("SELECT is_favorite FROM CachedMediaUserState WHERE media_id = 'removed-season'"),
            "远端取消收藏的 Season 的 committed is_favorite 必须被对账清零",
        )
    }

    /**
     * P5p.2 主判据（ADR-0069 §4.10 + favoritesCacheKey v2）：不同库的收藏快照各自独立。
     * HEAD 共用键（favorites:v1 不含 libraryId）⇒ B 的刷新覆盖 A ⇒ 红 expected:<[a]> but was:<[b]>。
     */
    @Test
    fun libraryScopedFavoritesUseSeparateSnapshotsPerLibrary() = runTest {
        val libraryA = LibraryId("library-a")
        val libraryB = LibraryId("library-b")
        val itemA = mediaItem("scoped-a", "Scoped A")
        val itemB = mediaItem("scoped-b", "Scoped B")
        val datasource = CountingMediaDatasource(
            watchHistoryItems = emptyList(),
            favoriteResults = listOf(SearchResult.Media(itemA)),
        )
        val fixture = fixture(datasource = datasource, withSession = true)
        // 在线刷新 A（结果 [itemA]）。
        val queryA = MediaQuery(
            serverId, libraryId = libraryA, mediaTypes = setOf(MediaType.Movie),
            cachePolicy = CachePolicy.ForceRefresh,
        )
        assertEquals(
            listOf(itemA.ref),
            assertSuccess(fixture.repository.favoritesOnce(queryA)).map { (it as SearchResult.Media).item.ref },
        )
        // 在线刷新 B（结果 [itemB]）。
        datasource.favoriteResults = listOf(SearchResult.Media(itemB))
        assertEquals(
            listOf(itemB.ref),
            assertSuccess(fixture.repository.favoritesOnce(queryA.copy(libraryId = libraryB)))
                .map { (it as SearchResult.Media).item.ref },
        )

        assertEquals(
            listOf(itemA.ref),
            assertSuccess(fixture.repository.favoritesOnce(queryA.copy(cachePolicy = CachePolicy.CacheOnly)))
                .map { (it as SearchResult.Media).item.ref },
            "不同库的收藏快照必须各自独立，B 的刷新不得覆盖 A",
        )
    }

    /**
     * P5p.5b 主判据（ADR-0069 §4.5 v1.34）：本地无独立摘要但已缓存其所属剧集详情时，集收藏
     * 准入从详情 blob 派生集摘要（服务器给过的数据，非伪造）并入成员表——零网络。
     * 红：HEAD 准入 Miss ⇒ MissingSummary ⇒ 成员 0 行（expected:<1> but was:<0>）。
     */
    @Test
    fun episodeFavoritedFromCachedSeriesDetailIsAdmittedAndDerivedWithoutNetwork() = runTest {
        val logger = RecordingAppLogger()
        val detail = fullDetail()
        val episodeRef = MediaRef(serverId, detail.episodes.first().id)
        val datasource = CountingMediaDatasource(detailResult = detail)
        val fixture = fixture(datasource = datasource, withSession = true, logger = logger)
        // 投影就绪（水位 + lastRefresh 非空），成员表仍空——成员只能来自本地准入。
        MediaMembershipStore(fixture.cache).replaceMembersAndWatermark(
            serverId, userId, emptyList(),
            MediaSyncWatermark(MembershipSyncWatermark(Instant.fromEpochMilliseconds(1_000L))), 1_000L,
        )
        // 在线一次：缓存剧集详情（含集清单）。详情路径只写 blob + 用户态，不写集摘要——.5b 的前提。
        assertSuccess(fixture.repository.details(detail.ref))
        assertEquals(
            0,
            fixture.cache.cachedMediaItemQueries
                .selectByIds(serverId.value, userId.value, listOf(episodeRef.mediaId.value)).executeAsList().size,
            "详情路径不写集摘要",
        )
        val calls = datasource.networkCalls()

        assertSuccess(fixture.repository.setFavorite(episodeRef, favorite = true))

        assertEquals(
            1L,
            fixture.driver.singleLong("SELECT COUNT(*) FROM CachedMediaLibraryMembership WHERE media_id = 'episode-1'"),
            "已缓存剧集详情的集收藏必须被准入",
        )
        assertEquals(1L, fixture.driver.singleLong(
            "SELECT local_intent FROM CachedMediaLibraryMembership WHERE media_id = 'episode-1'"))
        val summary = assertSuccess(fixture.repository.cachedSummary(episodeRef))
        assertEquals(detail.ref, summary.seriesRef, "派生摘要必须挂回所属剧集")
        assertEquals(
            listOf(episodeRef),
            assertSuccess(fixture.repository.favoritesOnce(
                MediaQuery(serverId, mediaTypes = setOf(MediaType.Episode), cachePolicy = CachePolicy.CacheOnly),
            )).map { (it as SearchResult.Media).item.ref },
            "派生收藏读必须返回该集",
        )
        assertEquals(calls, datasource.networkCalls(), "派生准入不得联网")
        assertTrue(
            logger.entries.none { it.tag == "PendingOperationStore" && it.level == LogLevel.Warning },
            "派生准入不是跳过（无 MissingSummary 警告）",
        )
    }

    /** P5p.5b 护栏：无任何已缓存剧集上下文 ⇒ 仍 MissingSummary，成员 0 行（红绿同形，护栏用例）。 */
    @Test
    fun episodeWithoutAnyCachedContextStillSkipsAsMissingSummary() = runTest {
        val logger = RecordingAppLogger()
        val detail = fullDetail()
        val episodeRef = MediaRef(serverId, detail.episodes.first().id)
        // 不调 details()：不缓存任何剧集上下文。
        val datasource = CountingMediaDatasource(detailResult = detail)
        val fixture = fixture(datasource = datasource, withSession = true, logger = logger)

        assertSuccess(fixture.repository.setFavorite(episodeRef, favorite = true))

        assertEquals(0L, fixture.driver.singleLong("SELECT COUNT(*) FROM CachedMediaLibraryMembership"))
        assertEquals(1, fixture.pendingOperationStore.pendingOperations().size)
        val log = logger.entries.single { it.tag == "PendingOperationStore" && it.level == LogLevel.Warning }
        assertTrue(log.message.contains("reason=MissingSummary"))
    }

    /**
     * P5p.5b 护栏：派生摘要经一次引用安全 GC 后四表行仍在、派生读 Hit（不是
     * Corrupt("Membership references missing media row")）。红：HEAD 未派生 ⇒ 成员 0、
     * 派生读空（expected:<[episode-1]> but was:<[]>）。
     */
    @Test
    fun materializedEpisodeSummarySurvivesGcAndReadsBackWithoutCorrupt() = runTest {
        val detail = fullDetail()
        val episodeRef = MediaRef(serverId, detail.episodes.first().id)
        val datasource = CountingMediaDatasource(detailResult = detail)
        val fixture = fixture(datasource = datasource, withSession = true)
        MediaMembershipStore(fixture.cache).replaceMembersAndWatermark(
            serverId, userId, emptyList(),
            MediaSyncWatermark(MembershipSyncWatermark(Instant.fromEpochMilliseconds(1_000L))), 1_000L,
        )
        assertSuccess(fixture.repository.details(detail.ref))
        assertSuccess(fixture.repository.setFavorite(episodeRef, favorite = true))

        // 触发引用安全 GC：另一 cacheKey 的空结果 browse（gc-trigger 库恒空）。
        assertSuccess(fixture.repository.browseOnce(
            MediaQuery(serverId, libraryId = LibraryId("gc-trigger"), cachePolicy = CachePolicy.ForceRefresh)))

        assertEquals(1L, fixture.driver.singleLong("SELECT COUNT(*) FROM CachedMediaItem WHERE media_id = 'episode-1'"))
        assertEquals(1L, fixture.driver.singleLong("SELECT COUNT(*) FROM CachedMediaItemContribution WHERE media_id = 'episode-1'"))
        assertEquals(1L, fixture.driver.singleLong("SELECT COUNT(*) FROM CachedMediaUserState WHERE media_id = 'episode-1'"))
        assertEquals(1L, fixture.driver.singleLong("SELECT COUNT(*) FROM CachedMediaLibraryMembership WHERE media_id = 'episode-1'"))
        assertEquals(
            listOf(episodeRef),
            assertSuccess(fixture.repository.favoritesOnce(
                MediaQuery(serverId, mediaTypes = setOf(MediaType.Episode), cachePolicy = CachePolicy.CacheOnly),
            )).map { (it as SearchResult.Media).item.ref },
            "派生摘要经 GC 后必须仍可读（Hit 而非 Corrupt）",
        )
    }

    /** P5o.2 护栏 c：observeBrowse 不再依赖就绪重选——就绪翻转不触发重订阅、不发新请求。 */
    @Test
    fun membershipReadinessDoesNotResubscribeBrowse() = runTest {
        val item = mediaItem("resubscribe-guard", "Resubscribe guard")
        val release = CompletableDeferred<Unit>()
        val browseCalls = AtomicInteger()
        val base = CountingMediaDatasource(browseItems = listOf(item))
        val datasource = object : MediaDatasource by base {
            override suspend fun browse(
                session: DatasourceAuthSession,
                query: MediaQuery,
            ): DatasourceResult<PagedResult<MediaItem>> {
                browseCalls.incrementAndGet()
                release.await()
                return base.browse(session, query)
            }
        }
        val fixture = fixture(datasource = datasource, withSession = true, storageContext = StandardTestDispatcher(testScheduler))
        val emissions = mutableListOf<Resource<List<MediaItem>>>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observeBrowse(MediaQuery(serverId, cachePolicy = CachePolicy.ForceRefresh))
                .collect { emissions += it }
        }
        testScheduler.runCurrent()
        assertEquals(1, browseCalls.get())

        // 就绪翻转：browse 既不重订 SQL 源（无新发射），也不取消/重发在飞请求。
        fixture.sqlCacheLifecycle.publishMembershipReady(CacheScope(serverId, userId))
        testScheduler.runCurrent()
        assertEquals(1, browseCalls.get(), "就绪翻转不得触发 browse 的任何新请求")

        release.complete(Unit)
        testScheduler.runCurrent()
        assertEquals(1, browseCalls.get())
        assertEquals(listOf(item), emissions.last().value)
        assertNull(emissions.last().lastFailure)
        job.cancel()
    }

    @Test
    fun createdAtBrowseKeepsServerSnapshotOrderWhenMembershipProjectionIsEnabled() = runTest {
        // P5o.2 后 browse 恒走快照，本测试退化为快照路径的 CreatedAt 顺序回归护栏
        // （派生分支的 CreatedAt 守卫仍由 readDerivedItems :1544 覆盖、由 Favorites/WatchHistory 路径到达）。
        val newest = mediaItem("created-newest", "Zeta")
        val older = mediaItem("created-older", "Alpha")
        val query = MediaQuery(
            serverId = serverId,
            sort = MediaSort(MediaSortField.CreatedAt, me.paxton.yanamix.domain.media.SortDirection.Descending),
            cachePolicy = CachePolicy.ForceRefresh,
        )
        val fixture = fixture(
            datasource = CountingMediaDatasource(
                browseItems = listOf(newest, older),
                browseServerDate = Instant.parse("2026-08-30T07:30:51Z"),
                browseTotalRecordCount = 2,
            ),
            withSession = true,
        )
        assertEquals(listOf(newest, older), assertSuccess(fixture.repository.browseOnce(query)))
        assertSuccess(fixture.repository.synchronizeLibraryMembership(serverId))

        assertEquals(
            listOf(newest.ref.mediaId.value, older.ref.mediaId.value),
            assertSuccess(fixture.repository.browseOnce(query.copy(cachePolicy = CachePolicy.CacheOnly)))
                .map { it.ref.mediaId.value },
        )
    }

    @Test
    fun derivedResourceUsesMembershipCommitTimeNotPlaybackTime() = runTest {
        val item = mediaItem("freshness-item", "Freshness").copy(
            watchedState = WatchedState(
                serverId,
                userId,
                MediaId("freshness-item"),
                WatchStatus.InProgress,
                lastPlayedDate = Instant.parse("2030-01-01T00:00:00Z"),
            ),
        )
        val fixture = fixture(
            datasource = CountingMediaDatasource(
                browseItems = listOf(item),
                browseServerDate = Instant.parse("2026-08-30T07:30:51Z"),
                browseTotalRecordCount = 1,
            ),
            withSession = true,
            clock = { 123_456L },
        )
        assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId)))
        assertSuccess(fixture.repository.synchronizeLibraryMembership(serverId))

        val resource = fixture.repository.observeBrowse(MediaQuery(serverId, cachePolicy = CachePolicy.CacheOnly))
            .first { it.value != null }
        assertEquals(Instant.fromEpochMilliseconds(123_456L), resource.lastLoadedAt)
    }

    @Test
    fun initializedEmptyMembershipIsAHitWhileUnsynchronizedScopeIsAMiss() = runTest {
        val datasource = CountingMediaDatasource(
            browseItems = emptyList(),
            browseServerDate = Instant.parse("2026-08-30T07:30:51Z"),
            browseTotalRecordCount = 0,
        )
        val unsynchronized = fixture(datasource = datasource, withSession = true)
        // P5o.2 换载具：browse 恒走快照（无快照即 NotFound），「初始化即 Hit(空) vs 未同步 Miss」
        // 的派生语义对 Favorites 仍成立且正是要保住的——改由 favorites 验证。
        val query = MediaQuery(serverId, mediaTypes = setOf(MediaType.Movie), cachePolicy = CachePolicy.CacheOnly)
        assertIs<DomainError.NotFound>(assertFailure(unsynchronized.repository.favoritesOnce(query)))

        assertSuccess(unsynchronized.repository.synchronizeLibraryMembership(serverId))
        assertEquals(emptyList(), assertSuccess(unsynchronized.repository.favoritesOnce(query)))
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
        val datasource = CountingMediaDatasource(browseItems = listOf(browse), secondaryBrowseItems = listOf(latest))
        val fixture = fixture(datasource = datasource, withSession = true)
        // P7.1 换载具：原 latestQuery 改为 genreId 分裂维度的第二份 browse 快照。
        val browseQuery = MediaQuery(serverId, cachePolicy = CachePolicy.ForceRefresh)
        val secondaryQuery = MediaQuery(serverId, genreId = secondarySnapshotGenreId, cachePolicy = CachePolicy.ForceRefresh)

        assertSuccess(fixture.repository.browseOnce(browseQuery))
        assertSuccess(fixture.repository.browseOnce(secondaryQuery))

        assertEquals(
            browse.images.toSet(),
            assertSuccess(fixture.repository.browseOnce(browseQuery.copy(cachePolicy = CachePolicy.CacheOnly))).single().images.toSet(),
        )
        assertEquals(
            latest.images.toSet(),
            assertSuccess(fixture.repository.browseOnce(secondaryQuery.copy(cachePolicy = CachePolicy.CacheOnly))).single().images.toSet(),
        )

        datasource.secondaryBrowseItems = emptyList()
        assertEquals(emptyList(), assertSuccess(fixture.repository.browseOnce(secondaryQuery)))
        assertEquals(
            browse.images.toSet(),
            assertSuccess(fixture.repository.browseOnce(browseQuery.copy(cachePolicy = CachePolicy.CacheOnly))).single().images.toSet(),
            "清空第二快照自身贡献不得删除 Browse 的完整图片集合",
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
            isFavorite = true,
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

        assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId, cachePolicy = CachePolicy.ForceRefresh)))
        assertSuccess(fixture.repository.watchHistoryOnce(MediaQuery(serverId, cachePolicy = CachePolicy.ForceRefresh)))

        val restored = assertSuccess(
            fixture.repository.browseOnce(MediaQuery(serverId, cachePolicy = CachePolicy.CacheOnly)),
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
    fun sparseBrowseAfterWatchHistoryPreservesEstablishedWatchedState() = runTest {
        val watched = mediaItem("shared-media", "Shared Media").copy(
            watchedState = WatchedState(
                serverId = serverId,
                userId = userId,
                mediaId = MediaId("shared-media"),
                status = WatchStatus.InProgress,
                position = PlaybackPosition(30.seconds, 120.seconds),
                lastPlayedDate = Instant.fromEpochMilliseconds(1_700_000_000_000L),
            ),
        )
        val datasource = CountingMediaDatasource(
            watchHistoryItems = listOf(watched),
            browseItems = listOf(mediaItem("shared-media", "Shared Media")),
        )
        val fixture = fixture(datasource = datasource, withSession = true)

        assertSuccess(
            fixture.repository.watchHistoryOnce(MediaQuery(serverId, cachePolicy = CachePolicy.ForceRefresh)),
        )
        assertSuccess(
            fixture.repository.browseOnce(MediaQuery(serverId, cachePolicy = CachePolicy.ForceRefresh)),
        )

        val userState = fixture.cache.cachedMediaUserStateQueries
            .selectByMediaIds(serverId.value, userId.value, listOf("shared-media"))
            .executeAsOne()
        assertEquals(WatchStatus.InProgress.name, userState.watched_status)
        assertEquals(30.seconds.inWholeMilliseconds, userState.playback_position_ms)
        assertEquals(120.seconds.inWholeMilliseconds, userState.playback_duration_ms)
        assertEquals(1_700_000_000_000L, userState.last_played_epoch_ms)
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

        assertSuccess(fixture.repository.browseOnce(browseQuery))
        assertSuccess(fixture.repository.watchHistoryOnce(query))
        datasource.watchHistoryItems = listOf(sparse)
        assertSuccess(fixture.repository.watchHistoryOnce(query))

        val cached = assertSuccess(
            fixture.repository.browseOnce(browseQuery.copy(cachePolicy = CachePolicy.CacheOnly)),
        ).single()
        assertEquals(first.images, cached.images)
        assertEquals(WatchStatus.InProgress, cached.watchedState?.status)
        assertEquals(
            first.images,
            assertSuccess(fixture.repository.watchHistoryOnce(query.copy(cachePolicy = CachePolicy.CacheOnly))).single().images,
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

        assertEquals(item.images, assertSuccess(fixture.repository.watchHistoryOnce(query)).single().images)

        val cached = assertSuccess(
            fixture.repository.watchHistoryOnce(query.copy(cachePolicy = CachePolicy.CacheOnly)),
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

        assertSuccess(fixture.repository.browseOnce(browseQuery))
        assertSuccess(fixture.repository.watchHistoryOnce(watchQuery))
        assertEquals(
            1L,
            fixture.driver.singleLong(
                "SELECT COUNT(*) FROM CachedMediaImage " +
                    "WHERE owner_id = 'watch-removed-media' AND source_kind = 'WatchHistory'",
            ),
        )

        datasource.watchHistoryItems = emptyList()
        assertEquals(emptyList(), assertSuccess(fixture.repository.watchHistoryOnce(watchQuery)))

        assertEquals(
            0L,
            fixture.driver.singleLong(
                "SELECT COUNT(*) FROM CachedMediaImage " +
                    "WHERE owner_id = 'watch-removed-media' AND source_kind = 'WatchHistory'",
            ),
        )
        assertEquals(
            item.images,
            assertSuccess(fixture.repository.browseOnce(browseQuery.copy(cachePolicy = CachePolicy.CacheOnly))).single().images,
            "清理 WatchHistory 自身图片贡献不得删除 Browse 图片",
        )
    }

    @Test
    fun sparseSecondaryAndFavoritesPreserveCanonicalFieldsWhileNewValuesStillReplaceThem() = runTest {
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
            isFavorite = true,
        )
        val sparseSecondary = full.copy(
            title = "Secondary Sparse",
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
        val datasource = CountingMediaDatasource(browseItems = listOf(full), secondaryBrowseItems = listOf(sparseSecondary))
        val fixture = fixture(datasource = datasource, withSession = true)
        // P7.1 换载具：原 latestQuery 改为 genreId 分裂维度的第二份 browse 快照（沿用「稀疏来源
        // 不得清空已有规范字段、新值仍要覆盖」的被测语义，换的只是第二来源的身份）。
        val browseQuery = MediaQuery(serverId, cachePolicy = CachePolicy.ForceRefresh)
        val secondaryQuery = MediaQuery(serverId, genreId = secondarySnapshotGenreId, cachePolicy = CachePolicy.ForceRefresh)
        val favoritesQuery = MediaQuery(
            serverId,
            mediaTypes = setOf(MediaType.Episode),
            cachePolicy = CachePolicy.ForceRefresh,
        )

        assertSuccess(fixture.repository.browseOnce(browseQuery))
        assertSuccess(fixture.repository.browseOnce(secondaryQuery))
        val afterSecondary = assertSuccess(
            fixture.repository.browseOnce(browseQuery.copy(cachePolicy = CachePolicy.CacheOnly)),
        ).single()
        assertEquals(full.copy(title = "Secondary Sparse", isFavorite = false), afterSecondary)

        datasource.favoriteResults = listOf(
            SearchResult.Media(sparseSecondary.copy(title = "Favorite Sparse", isFavorite = true)),
        )
        assertSuccess(fixture.repository.favoritesOnce(favoritesQuery))
        val afterFavorites = assertSuccess(
            fixture.repository.browseOnce(browseQuery.copy(cachePolicy = CachePolicy.CacheOnly)),
        ).single()
        assertEquals(full.copy(title = "Favorite Sparse", isFavorite = true), afterFavorites)

        val updated = sparseSecondary.copy(
            title = "Secondary Updated",
            overview = "Updated overview",
            productionYear = 2026,
            images = listOf(MediaImage("updated-primary", kind = MediaImageKind.Primary)),
            genres = listOf("Updated Genre"),
            seriesTitle = "Updated Series",
        )
        datasource.secondaryBrowseItems = listOf(updated)
        assertSuccess(fixture.repository.browseOnce(secondaryQuery))
        val final = assertSuccess(
            fixture.repository.browseOnce(browseQuery.copy(cachePolicy = CachePolicy.CacheOnly)),
        ).single()
        assertEquals("Secondary Updated", final.title)
        assertEquals("Updated overview", final.overview)
        assertEquals(2026, final.productionYear)
        assertEquals(listOf("Updated Genre"), final.genres)
        assertEquals("Updated Series", final.seriesTitle)
        assertEquals(
            full.images,
            final.images,
            "Browse CacheOnly 必须读取 Browse 自己的完整图片贡献，不受第二快照更新影响",
        )
        assertEquals(
            updated.images,
            assertSuccess(fixture.repository.browseOnce(secondaryQuery.copy(cachePolicy = CachePolicy.CacheOnly))).single().images,
            "第二快照 CacheOnly 必须读取它自己的完整图片贡献",
        )
        assertEquals(false, final.isFavorite, "稠密的非 Favorites 来源应以最新服务器收藏值为准")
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
            isFavorite = true,
        )
        val secondary = browse.copy(title = "Secondary Title", overview = "Secondary overview", productionYear = 2025)
        val datasource = CountingMediaDatasource(browseItems = listOf(browse), secondaryBrowseItems = listOf(secondary))
        val fixture = fixture(datasource = datasource, withSession = true)
        // P7.1 换载具：原 latestQuery 改为 genreId 分裂维度的第二份 browse 快照。
        val browseQuery = MediaQuery(serverId, cachePolicy = CachePolicy.ForceRefresh)
        val secondaryQuery = MediaQuery(serverId, genreId = secondarySnapshotGenreId, cachePolicy = CachePolicy.ForceRefresh)

        assertSuccess(fixture.repository.browseOnce(browseQuery))
        assertSuccess(fixture.repository.browseOnce(secondaryQuery))
        assertEquals(
            "Secondary Title",
            assertSuccess(fixture.repository.browseOnce(browseQuery.copy(cachePolicy = CachePolicy.CacheOnly))).single().title,
        )

        datasource.secondaryBrowseItems = emptyList()
        assertSuccess(fixture.repository.browseOnce(secondaryQuery))

        val restored = assertSuccess(
            fixture.repository.browseOnce(browseQuery.copy(cachePolicy = CachePolicy.CacheOnly)),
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
        assertSuccess(fixture.repository.browseOnce(query))

        val currentKey = assertNotNull(
            fixture.driver.singleString("SELECT cache_key FROM CacheMetadata WHERE cache_key LIKE 'browse:v9:%'"),
        )
        val scope = CacheScope(serverId, userId)
        val oldKey = query.legacyBrowseV8CacheKey(scope)
        val familyKey = oldKey.replaceFirst("browse:v8:", "browse:")
        assertEquals("${oldKey.replaceFirst("browse:v8:", "browse:v9:")}::", currentKey)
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
        // Same media id, different endpoint family: browse retirement must not delete this source.
        val foreignFamilyKey = "latest:v7:${serverId.value}:${userId.value}:fixture"
        fixture.cache.cachedMediaItemContributionQueries.insertCommit()
        val foreignCommitId = fixture.cache.cachedMediaItemContributionQueries.selectLastCommitId().executeAsOne()
        fixture.cache.cachedMediaItemContributionQueries.insertOrReplace(
            serverId.value, userId.value, item.ref.mediaId.value, foreignFamilyKey, "Latest", foreignCommitId,
            "Latest source", "Movie", libraryId.value, null, null, null, null, null, null,
            null, null, null, 0L, null, null, null, null, 1L,
        )
        fixture.cache.cacheMetadataQueries.upsert(
            foreignFamilyKey, serverId.value, userId.value, "latest:", 1L,
        )

        assertSuccess(fixture.repository.browseOnce(query))

        assertEquals(0L, fixture.driver.singleLong("SELECT COUNT(*) FROM CacheMetadata WHERE cache_key = '$oldKey' AND user_id = '${userId.value}'"))
        assertEquals(0L, fixture.driver.singleLong("SELECT COUNT(*) FROM CachedQueryResult WHERE cache_key = '$oldKey' AND user_id = '${userId.value}'"))
        assertEquals(0L, fixture.driver.singleLong("SELECT COUNT(*) FROM CachedMediaImage WHERE source_key = '$oldKey' AND user_id = '${userId.value}'"))
        assertEquals(0L, fixture.driver.singleLong("SELECT COUNT(*) FROM CachedMediaItemContribution WHERE source_key = '$oldKey' AND user_id = '${userId.value}'"))
        assertEquals(1L, fixture.driver.singleLong("SELECT COUNT(*) FROM CacheMetadata WHERE cache_key = '$oldKey' AND user_id = 'other-user'"))
        assertEquals(1L, fixture.driver.singleLong("SELECT COUNT(*) FROM CacheMetadata WHERE cache_key = '$currentKey' AND user_id = '${userId.value}'"))
        assertEquals(0L, fixture.driver.singleLong("SELECT COUNT(*) FROM CachedMediaContributionCommit WHERE commit_id = $oldCommitId"))
        assertEquals(1L, fixture.driver.singleLong("SELECT COUNT(*) FROM CachedMediaItemContribution WHERE source_key = '$foreignFamilyKey'"))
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
            isFavorite = true,
        )
        val datasource = CountingMediaDatasource(browseItems = listOf(item))
        val fixture = fixture(datasource = datasource, withSession = true)
        val query = MediaQuery(serverId)

        assertEquals(listOf(item), assertSuccess(fixture.repository.browseOnce(query)))
        assertEquals(1, datasource.browseCalls)

        val cached = assertSuccess(fixture.repository.browseOnce(query.copy(cachePolicy = CachePolicy.CacheOnly)))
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
            isFavorite = true,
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
            isFavorite = true,
        )
        val datasource = CountingMediaDatasource(browseItems = listOf(noRecord, explicitlyUnwatched))
        val fixture = fixture(datasource = datasource, withSession = true)
        val query = MediaQuery(serverId)

        assertSuccess(fixture.repository.browseOnce(query))
        val cached = assertSuccess(fixture.repository.browseOnce(query.copy(cachePolicy = CachePolicy.CacheOnly)))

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

        assertEquals(1, assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId))).size)
        assertEquals(1, datasource.browseCalls)

        // 把该行的 watched_status 改成枚举里不存在的值，模拟降级安装 / 手工改库导致的损坏。
        fixture.driver.execute(
            null,
            "UPDATE CachedMediaUserState SET watched_status = 'NotAWatchStatus'",
            0,
            null,
        )

        val error = assertFailure(
            fixture.repository.browseOnce(MediaQuery(serverId, cachePolicy = CachePolicy.CacheOnly)),
        )

        assertIs<DomainError.NotFound>(error)
        assertEquals(1, datasource.browseCalls, "CacheOnly 下损坏快照不得静默回源")
    }

    @Test
    fun corruptMediaTypeFailsSnapshotInsteadOfDefaultingToUnknown() = runTest {
        val datasource = CountingMediaDatasource(browseItems = listOf(mediaItem("media-type", "Movie")))
        val fixture = fixture(datasource = datasource, withSession = true)
        assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId)))

        fixture.driver.execute(null, "UPDATE CachedMediaItem SET type = 'NotAMediaType'", 0, null)

        assertIs<DomainError.NotFound>(
            assertFailure(fixture.repository.browseOnce(MediaQuery(serverId, cachePolicy = CachePolicy.CacheOnly))),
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
        assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId)))

        fixture.driver.execute(null, "UPDATE CachedMediaImage SET kind = 'NotAnImageKind'", 0, null)

        assertIs<DomainError.NotFound>(
            assertFailure(fixture.repository.browseOnce(MediaQuery(serverId, cachePolicy = CachePolicy.CacheOnly))),
        )
        assertEquals(1, datasource.browseCalls, "CacheOnly 下损坏图片 kind 不得默认 Primary 或静默回源")
    }

    @Test
    fun staleAggregateProjectionVersionFailsSnapshotInsteadOfReturningUnverifiedRoot() = runTest {
        val datasource = CountingMediaDatasource(browseItems = listOf(mediaItem("media-version", "Movie")))
        val fixture = fixture(datasource = datasource, withSession = true)
        assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId)))

        fixture.driver.execute(null, "UPDATE CachedMediaItem SET aggregate_version = 0", 0, null)

        assertIs<DomainError.NotFound>(
            assertFailure(fixture.repository.browseOnce(MediaQuery(serverId, cachePolicy = CachePolicy.CacheOnly))),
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
        assertEquals("Old Progress", assertSuccess(fixture.repository.watchHistoryOnce(query)).single().title)
        assertEquals(1, datasource.watchHistoryCalls)

        // 服务器侧进度已变；再读应**立刻**拿到旧快照（cachedLoad 在发起刷新前已物化 read.value），
        // 同时无条件后台回源——时钟一动不动也必须回源，这正是「0 不是阈值而是不设新鲜窗口」的含义。
        datasource.watchHistoryItems = listOf(mediaItem("media-new", "New Progress"))
        assertEquals("Old Progress", assertSuccess(fixture.repository.watchHistoryOnce(query)).single().title)
        assertEquals(2, datasource.watchHistoryCalls, "时钟未推进也必须回源：maxAgeMs=0 即永远重新校验")

        // 后台刷新已落库：此后 CacheOnly（零网络）就能读到新值——即「刷新完成后更新页面」的数据前提。
        assertEquals(
            "New Progress",
            assertSuccess(
                fixture.repository.watchHistoryOnce(query.copy(cachePolicy = CachePolicy.CacheOnly)),
            ).single().title,
        )
        assertEquals(2, datasource.watchHistoryCalls)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun watchHistoryBackgroundRefreshCommitsToCacheWithoutBroadcastingAnyEvent() = runTest {
        // ADR-0052 Decision 5 + ADR-0041 Amendment 曾要求后台刷新成功后经总线回传，否则 SWR 只做了
        // 前半句「先给陈旧数据」，后半句「刷新完成后更新页面」对用户不可见。
        // P2d 起后半句由 SQL 订阅在落库时完成（ADR-0066 §7），该事件退役——本例反过来钉住
        // 「不再广播任何事件」，同时证明刷新确实落了库（后半句的数据前提仍然成立）。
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

        // 首读是未命中→同步回源，不走 launchBackgroundRefresh。
        assertSuccess(fixture.repository.watchHistoryOnce(query))
        assertTrue(bus.recorded.isEmpty(), "未命中的同步回源不该广播任何事件")

        // 陈旧命中（maxAgeMs=0 ⇒ 恒陈旧）→ 后台刷新，此时返回的仍是旧快照。
        datasource.watchHistoryItems = listOf(mediaItem("media-new", "New Progress"))
        assertEquals("Old Progress", assertSuccess(fixture.repository.watchHistoryOnce(query)).single().title)

        assertTrue(bus.recorded.isEmpty(), "后台刷新提交不得再广播缓存刷新事件，实际: ${bus.recorded}")

        // 后半句的数据前提：刷新已落库，此后 CacheOnly（零网络）即读到新值。
        // 页面看到它的通道是 observeWatchHistory 的 SQL 订阅，不再是一条事件。
        assertEquals(
            "New Progress",
            assertSuccess(
                fixture.repository.watchHistoryOnce(query.copy(cachePolicy = CachePolicy.CacheOnly)),
            ).single().title,
        )
        assertEquals(2, datasource.watchHistoryCalls)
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
                fixture.repository.watchHistoryOnce(MediaQuery(serverId, cachePolicy = CachePolicy.CacheOnly)),
            ),
        )
        assertEquals(0, datasource.watchHistoryCalls)
    }

    // endregion

    // region ADR-0053 收藏态入缓存 + 条目级零网络读

    @Test
    fun favoritesCacheRoundTripKeepsAuthoritativeFavoriteFlags() = runTest {
        // ADR-0053 Decision 1：is_favorite 入缓存。此前该字段被静默丢弃（缓存表没有这一列），
        // 命中缓存后恒为 false——详情页摘要态的收藏按钮直接依赖它，丢了就会在按钮上显示错值。
        val favorite = mediaItem("media-fav", "Favorited").copy(isFavorite = true)
        val plain = mediaItem("media-plain", "Not Favorited").copy(isFavorite = false)
        val datasource = CountingMediaDatasource(
            favoriteResults = listOf(SearchResult.Media(favorite), SearchResult.Media(plain)),
        )
        val fixture = fixture(datasource = datasource, withSession = true)
        val query = MediaQuery(serverId)

        assertEquals(2, assertSuccess(fixture.repository.favoritesOnce(query)).size)
        assertEquals(1, datasource.favoritesCalls)

        val cached = assertSuccess(
            fixture.repository.favoritesOnce(MediaQuery(serverId, cachePolicy = CachePolicy.CacheOnly)),
        )
        assertEquals(1, datasource.favoritesCalls, "CacheOnly 不得回源")
        val cachedItems = cached.map { assertIs<SearchResult.Media>(it).item }
        assertEquals(true, cachedItems.single { it.ref.mediaId.value == "media-fav" }.isFavorite)
        assertEquals(false, cachedItems.single { it.ref.mediaId.value == "media-plain" }.isFavorite)
    }

    @Test
    fun nonFavoriteSourcePersistsExplicitFalseAndCachedReadIsAllowed() = runTest {
        val datasource = CountingMediaDatasource(
            browseItems = listOf(mediaItem("media-unknown", "Unknown Favorite").copy(isFavorite = false)),
        )
        val fixture = fixture(datasource = datasource, withSession = true)

        assertEquals(1, assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId))).size)

        assertEquals(
            0L,
            fixture.driver.singleLong(
                "SELECT is_favorite FROM CachedMediaUserState WHERE server_id = 'server-1' AND user_id = 'user-1' AND media_id = 'media-unknown'",
            ),
            "带 EnableUserData 的 MediaItem 来源必须保留服务器明确返回的 false",
        )
        // P7.3：legacy CachedMediaItem.is_favorite 列已删；favorite_hint 只留在 contribution
        //（CachedMediaItemContribution.favorite_hint）——按 ADR-0065 §6 提升独立表值。
        assertEquals(
            false,
            assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId, cachePolicy = CachePolicy.CacheOnly)))
                .single()
                .isFavorite,
        )
    }

    @Test
    fun corruptFavoriteRowSelfHealsToAReadableHitAfterSuccessfulRefresh() = runTest {
        val datasource = CountingMediaDatasource(
            browseItems = listOf(mediaItem("media-self-heal", "Self Heal").copy(isFavorite = false)),
        )
        val fixture = fixture(datasource = datasource, withSession = true)
        val query = MediaQuery(serverId)

        assertEquals(1, assertSuccess(fixture.repository.browseOnce(query)).size)
        // P7.3：legacy 列已删，双 NULL 只剩独立表 NULL——自愈路径 = 回源时 writeUserStates
        // 把 is_favorite 写成 0/1。
        fixture.driver.execute(
            null,
            "UPDATE CachedMediaUserState SET is_favorite = NULL WHERE media_id = 'media-self-heal'",
            0,
            null,
        )

        val emissions = mutableListOf<Resource<List<MediaItem>>>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observeBrowse(query).collect { emissions += it }
        }
        testScheduler.advanceUntilIdle()

        val healed = emissions.last()
        assertEquals(listOf("Self Heal"), healed.value?.map { it.title })
        assertEquals(Resource.Origin.Cache, healed.origin)
        assertFalse(healed.isRevalidating)
        assertEquals(null, healed.lastFailure)
        assertEquals(2, datasource.browseCalls, "一次初始种入 + 一次成功回源即可完成自愈")
        assertEquals(
            0L,
            fixture.driver.singleLong(
                "SELECT is_favorite FROM CachedMediaUserState WHERE media_id = 'media-self-heal'",
            ),
        )
    }

    /**
     * 回源成功、但把刚写进去的东西读回来时判 `Corrupt` 时，**不得**发出
     * 「不在加载 + 从未加载过 + 也没有失败」这组字段组合。
     *
     * ## 为什么断言的是「组合不可能」而不是某个字段等于某个值
     *
     * 该组合在逻辑上不可能成立：既然不在加载、又从未加载成功、又没有任何失败，那么这个
     * `Resource` 既不会变成内容、也不会变成错误，**没有任何后续事件能让它离开这个状态**。
     * ADR-0066 §1 的四条判据表里没有这一行——它只规定了「`value == null &&
     * lastLoadedAt == null` ⇒ 全屏加载态」，前提是加载**确实还在进行**。
     * `Resource.init` 也只钉了 `value == null ⟺ origin == None`，没钉这条。
     *
     * 这正是本缺陷躲过 1606 条测试的那个维度：既有断言全在问「某字段对不对」，
     * 没有一条问「这组字段合起来是否可能」。所以这里断言的是**不变量**。
     *
     * ## 场景为何真实
     *
     * 这里刻意把条目类型设为 Unknown，使重投影删除 canonical 行，保持一个真实的「成功回源后
     * 读回 Corrupt」场景；favorite hint=0 的正常自愈由相邻用例单独覆盖。
     * 2026-09-01 现场：28 个条目、52/57 个缓存键命中同一条判据。
     */
    @Test
    fun refreshedThenCorruptRereadNeverEmitsAnUnreachableIdleNeverLoadedResource() = runTest {
        val datasource = CountingMediaDatasource(
            browseItems = listOf(
                mediaItem("media-unknown", "Unknown Favorite").copy(type = MediaType.Unknown, isFavorite = false),
            ),
        )
        val fixture = fixture(datasource = datasource, withSession = true)

        val emissions = mutableListOf<Resource<List<MediaItem>>>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observeBrowse(MediaQuery(serverId)).collect { emissions += it }
        }
        testScheduler.advanceUntilIdle()

        // 回源确实发生且确实成功了——否则这条用例测的就不是「成功后读回损坏」那条路径。
        assertEquals(1, datasource.browseCalls, "本用例要求回源恰好发生一次")

        val stuck = emissions.filter {
            it.value == null && !it.isRevalidating && it.lastLoadedAt == null && it.lastFailure == null
        }
        assertTrue(
            stuck.isEmpty(),
            "不得发出「不在加载 + 从未加载 + 无失败」的 Resource：该组合无后继事件，页面永久停在加载态。" +
                "实际发出 ${stuck.size} 次，全部发射为 $emissions",
        )
        assertTrue(
            emissions.any { it.lastFailure is DomainError.Validation },
            "回源成功但读回 Corrupt 必须以不可重试的 Validation 失败表达",
        )
    }

    /**
     * 上一条的对照：让「读回损坏」可寻址**不得**换来一个自动重试环。
     *
     * 损坏是确定性的（同一份数据每次读都坏），因此若把它表达成一个可重试失败，
     * 聚合页的 `shouldAutoRetry` 会在 `value == null` + `ExternalFailure` 下反复触发：
     * 重试 ⇒ 回源成功 ⇒ 读回仍损坏 ⇒ 再重试。**把静止的死状态换成无限网络环比现状更糟。**
     * 沿用 P2d `contentWithFailedRevalidationKeepsItemsAndDoesNotRetryOnItsOwn` 的形状：
     * 数回源次数，断言它不因订阅期内的重读而增长。
     */
    @Test
    fun corruptRereadDoesNotDriveAnAutomaticRefreshLoop() = runTest {
        val datasource = CountingMediaDatasource(
            browseItems = listOf(
                mediaItem("media-unknown", "Unknown Favorite").copy(type = MediaType.Unknown, isFavorite = false),
            ),
        )
        val fixture = fixture(datasource = datasource, withSession = true)

        val emissions = mutableListOf<Resource<List<MediaItem>>>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observeBrowse(MediaQuery(serverId)).collect { emissions += it }
        }
        testScheduler.advanceUntilIdle()
        val afterFirstPass = datasource.browseCalls

        // 再推进调度器：损坏是稳定的，不得由此自发产生新的回源。
        testScheduler.advanceUntilIdle()
        assertEquals(
            afterFirstPass,
            datasource.browseCalls,
            "读回损坏不得自发触发新的回源（增长即说明出现了确定性失败驱动的重试环）",
        )
        assertEquals(1, afterFirstPass, "订阅期内回源恰好一次")
    }

    @Test
    fun unrelatedListRefreshPreservesExistingUnplayedItemCount() = runTest {
        val datasource = CountingMediaDatasource(browseItems = listOf(mediaItem("season-1", "Season")))
        val fixture = fixture(datasource = datasource, withSession = true)
        assertEquals(1, assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId))).size)
        fixture.driver.execute(
            null,
            "UPDATE CachedMediaUserState SET unplayed_item_count = 7 WHERE media_id = 'season-1'",
            0,
            null,
        )

        assertEquals(
            1,
            assertSuccess(
                fixture.repository.browseOnce(MediaQuery(serverId, cachePolicy = CachePolicy.ForceRefresh)),
            ).size,
        )

        assertEquals(
            7L,
            fixture.driver.singleLong(
                "SELECT unplayed_item_count FROM CachedMediaUserState WHERE media_id = 'season-1'",
            ),
        )
    }

    @Test
    fun detailSnapshotReferencesProtectNestedMediaRowsFromGc() = runTest {
        val protectedIds = listOf("series-1", "season-1", "episode-1", "episode-2")
        val protectedItems = protectedIds.map { id ->
            mediaItem(
                id = id,
                title = id,
                images = listOf(MediaImage("$id-primary", kind = MediaImageKind.Primary)),
            )
        }
        val datasource = CountingMediaDatasource(
            browseItems = protectedItems,
            detailResult = fullDetail(),
        )
        val fixture = fixture(datasource = datasource, withSession = true)
        val query = MediaQuery(serverId, cachePolicy = CachePolicy.ForceRefresh)
        assertEquals(protectedItems, assertSuccess(fixture.repository.browseOnce(query)))
        val detailRef = MediaRef(serverId, MediaId("series-1"))
        assertSuccess(fixture.repository.details(detailRef))
        assertSuccess(fixture.repository.cachedDetail(detailRef))
        val storedDetail = fixture.cache.cachedMediaDetailQueries
            .selectByScope(serverId.value, userId.value)
            .executeAsOne()
        val storedPayload = Json.decodeFromString<CachedMediaDetailPayload>(storedDetail.payload)
        assertEquals(
            protectedIds.toSet(),
            buildSet {
                add(storedDetail.media_id)
                storedPayload.seriesId?.let(::add)
                storedPayload.seasons.mapTo(this) { it.id }
                storedPayload.episodes.mapTo(this) { it.id }
            },
        )

        datasource.browseItems = listOf(mediaItem("unrelated", "Unrelated"))
        assertEquals(datasource.browseItems, assertSuccess(fixture.repository.browseOnce(query)))

        assertEquals(
            protectedIds.toSet(),
            fixture.cache.cachedMediaItemQueries
                .selectByIds(serverId.value, userId.value, protectedIds)
                .executeAsList()
                .map { it.media_id }
                .toSet(),
        )
        assertEquals(
            protectedIds.toSet(),
            fixture.cache.cachedMediaItemContributionQueries
                .selectByMediaIds(serverId.value, userId.value, protectedIds)
                .executeAsList()
                .map { it.media_id }
                .toSet(),
        )
        assertEquals(
            protectedIds.toSet(),
            fixture.cache.cachedMediaUserStateQueries
                .selectByMediaIds(serverId.value, userId.value, protectedIds)
                .executeAsList()
                .map { it.media_id }
                .toSet(),
        )
        assertEquals(
            protectedIds.toSet(),
            fixture.cache.cachedMediaImageQueries
                .selectByOwnerIds(serverId.value, userId.value, "Media", protectedIds)
                .executeAsList()
                .map { it.owner_id }
                .toSet(),
        )
    }

    @Test
    fun detailEndpointUserStatesSurviveUnrelatedListGc() = runTest {
        val protectedIds = listOf("series-1", "season-1", "episode-1", "episode-2")
        val datasource = CountingMediaDatasource(
            detailResult = fullDetail(),
            browseItems = listOf(mediaItem("unrelated", "Unrelated")),
        )
        val fixture = fixture(datasource = datasource, withSession = true)

        assertSuccess(fixture.repository.details(MediaRef(serverId, MediaId("series-1"))))
        assertEquals(
            protectedIds.toSet(),
            fixture.cache.cachedMediaUserStateQueries
                .selectByMediaIds(serverId.value, userId.value, protectedIds)
                .executeAsList()
                .map { it.media_id }
                .toSet(),
        )

        assertSuccess(
            fixture.repository.browseOnce(MediaQuery(serverId, cachePolicy = CachePolicy.ForceRefresh)),
        )

        assertEquals(
            protectedIds.toSet(),
            fixture.cache.cachedMediaUserStateQueries
                .selectByMediaIds(serverId.value, userId.value, protectedIds)
                .executeAsList()
                .map { it.media_id }
                .toSet(),
        )
    }

    @Test
    fun detailSnapshotRootsSurviveOlderFamilyRetirementWhileUnprotectedRowsAreCollected() = runTest {
        val protectedId = "series-1"
        val unprotectedId = "retired-unprotected"
        val datasource = CountingMediaDatasource(
            browseItems = listOf(mediaItem("current", "Current")),
            detailResult = fullDetail(),
        )
        val fixture = fixture(datasource = datasource, withSession = true)
        val query = MediaQuery(serverId, cachePolicy = CachePolicy.ForceRefresh)
        assertEquals(datasource.browseItems, assertSuccess(fixture.repository.browseOnce(query)))
        assertSuccess(fixture.repository.details(MediaRef(serverId, MediaId(protectedId))))

        val currentKey = assertNotNull(
            fixture.driver.singleString("SELECT cache_key FROM CacheMetadata WHERE cache_key LIKE 'browse:v9:%'"),
        )
        val scope = CacheScope(serverId, userId)
        val oldKey = query.legacyBrowseV8CacheKey(scope)
        val familyKey = oldKey.replaceFirst("browse:v8:", "browse:")
        assertEquals("${oldKey.replaceFirst("browse:v8:", "browse:v9:")}::", currentKey)
        fixture.cache.transaction {
            fixture.cache.cachedMediaItemContributionQueries.insertCommit()
            val oldCommitId = fixture.cache.cachedMediaItemContributionQueries.selectLastCommitId().executeAsOne()
            listOf(protectedId, unprotectedId).forEach { mediaId ->
                fixture.cache.cachedMediaItemContributionQueries.insertOrReplace(
                    server_id = serverId.value,
                    user_id = userId.value,
                    media_id = mediaId,
                    source_key = oldKey,
                    source_kind = "Browse",
                    commit_id = oldCommitId,
                    title = mediaId,
                    type = "Movie",
                    library_id = libraryId.value,
                    overview = null,
                    runtime_ms = null,
                    production_year = null,
                    production_end_year = null,
                    episode_count = null,
                    community_rating = null,
                    genres = null,
                    content_rating = null,
                    tags = null,
                    favorite_hint = 0L,
                    series_id = null,
                    series_title = null,
                    season_number = null,
                    episode_number = null,
                    cached_at_epoch_ms = 1L,
                )
                fixture.cache.cachedQueryResultQueries.insertOrReplace(
                    oldKey, mediaId, serverId.value, userId.value, 0L,
                )
                fixture.cache.cachedMediaUserStateQueries.insertOrReplace(
                    server_id = serverId.value,
                    user_id = userId.value,
                    media_id = mediaId,
                    watched_status = null,
                    playback_position_ms = null,
                    playback_duration_ms = null,
                    last_played_epoch_ms = null,
                    is_favorite = 0L,
                    unplayed_item_count = null,
                    cached_at_epoch_ms = 1L,
                )
                fixture.cache.cachedMediaImageQueries.insertOrReplace(
                    serverId.value, userId.value, "Media", mediaId, oldKey, "Browse",
                    "$mediaId-image", "$mediaId-image", "Primary", 1L,
                )
            }
            fixture.cache.cacheMetadataQueries.upsert(
                oldKey, serverId.value, userId.value, familyKey, 1L,
            )
        }

        datasource.browseItems = listOf(mediaItem("current", "Current refreshed"))
        assertEquals(datasource.browseItems, assertSuccess(fixture.repository.browseOnce(query)))

        assertEquals(
            0L,
            fixture.driver.singleLong(
                "SELECT COUNT(*) FROM CacheMetadata WHERE cache_key = '$oldKey' AND user_id = '${userId.value}'",
            ),
        )
        assertEquals(
            0L,
            fixture.driver.singleLong(
                "SELECT COUNT(*) FROM CachedQueryResult WHERE cache_key = '$oldKey' AND user_id = '${userId.value}'",
            ),
        )
        listOf(
            "CachedMediaItem" to "media_id",
            "CachedMediaItemContribution" to "media_id",
            "CachedMediaUserState" to "media_id",
            "CachedMediaImage" to "owner_id",
        ).forEach { (table, idColumn) ->
            assertEquals(
                1L,
                fixture.driver.singleLong(
                    "SELECT COUNT(*) FROM $table WHERE $idColumn = '$protectedId' AND user_id = '${userId.value}'",
                ),
                "$table 必须保留详情引用的旧 family 条目",
            )
            assertEquals(
                0L,
                fixture.driver.singleLong(
                    "SELECT COUNT(*) FROM $table WHERE $idColumn = '$unprotectedId' AND user_id = '${userId.value}'",
                ),
                "$table 必须删除未被详情引用的旧 family 条目",
            )
        }
    }

    @Test
    fun realV8BrowseSnapshotRetiresOnV9WriteWhilePreservingMemberDetailOtherUserAndV9FilterCombinations() = runTest {
        val detailProtectedId = "series-1"
        val memberProtectedId = "member-protected-v8"
        val unprotectedId = "unprotected-v8"
        val currentId = "current-v9"
        val baseQuery = MediaQuery(
            serverId = serverId,
            libraryId = libraryId,
            mediaTypes = setOf(MediaType.Movie),
            recursive = true,
            page = PageRequest(offset = 0, limit = 20),
            cachePolicy = CachePolicy.ForceRefresh,
        )
        val filteredQueries = listOf(
            "genre-only" to baseQuery.copy(genreName = "Action"),
            "tag-only" to baseQuery.copy(tagId = TagId("tag-1")),
            "genre-and-tag" to baseQuery.copy(genreName = "Action", tagId = TagId("tag-1")),
            "escaped-genre" to baseQuery.copy(genreName = "Sci:Fi"),
        )
        val datasource = CountingMediaDatasource(
            browseQueryHandler = { query ->
                val item = when {
                    query.genreName == "Action" && query.tagId == TagId("tag-1") -> mediaItem("v9-genre-tag", "GenreAndTag")
                    query.genreName == "Action" -> mediaItem("v9-genre", "GenreOnly")
                    query.tagId == TagId("tag-1") -> mediaItem("v9-tag", "TagOnly")
                    query.genreName == "Sci:Fi" -> mediaItem("v9-escaped", "EscapedGenre")
                    else -> mediaItem(currentId, "UnfilteredV9")
                }
                DatasourceResult.Success(PagedResult(listOf(item)))
            },
            detailResult = fullDetail(),
        )
        val fixture = fixture(datasource = datasource, withSession = true)
        val scope = CacheScope(serverId, userId)

        // 建立详情保护、成员保护，以及全部 v9 筛选组合的既有快照。
        assertSuccess(fixture.repository.details(MediaRef(serverId, MediaId(detailProtectedId))))
        fixture.cache.cachedMediaLibraryMembershipQueries.insertOrIgnore(
            serverId.value, userId.value, memberProtectedId,
        )
        filteredQueries.forEach { (_, q) ->
            assertSuccess(fixture.repository.browseOnce(q))
        }

        // 注入升级前的真实 browse:v8 快照及其真实 family_key（均不含尾部 `::`）。
        val oldKey = baseQuery.legacyBrowseV8CacheKey(scope)
        val oldFamilyKey = oldKey.replaceFirst("browse:v8:", "browse:")
        val v9Key = baseQuery.browseCacheKey(scope)
        assertEquals("${oldKey.replaceFirst("browse:v8:", "browse:v9:")}::", v9Key)
        assertFalse(oldKey.endsWith("::"))
        assertFalse(oldFamilyKey.endsWith("::"))

        val otherUser = "other-user"
        fixture.cache.transaction {
            fixture.cache.cachedMediaItemContributionQueries.insertCommit()
            val oldCommitId = fixture.cache.cachedMediaItemContributionQueries.selectLastCommitId().executeAsOne()
            listOf(detailProtectedId, memberProtectedId, unprotectedId).forEach { mediaId ->
                fixture.cache.cachedMediaItemContributionQueries.insertOrReplace(
                    server_id = serverId.value,
                    user_id = userId.value,
                    media_id = mediaId,
                    source_key = oldKey,
                    source_kind = "Browse",
                    commit_id = oldCommitId,
                    title = "Old $mediaId",
                    type = "Movie",
                    library_id = libraryId.value,
                    overview = null,
                    runtime_ms = null,
                    production_year = null,
                    production_end_year = null,
                    episode_count = null,
                    community_rating = null,
                    genres = null,
                    content_rating = null,
                    tags = null,
                    favorite_hint = 0L,
                    series_id = null,
                    series_title = null,
                    season_number = null,
                    episode_number = null,
                    cached_at_epoch_ms = 1L,
                )
                fixture.cache.cachedQueryResultQueries.insertOrReplace(
                    oldKey, mediaId, serverId.value, userId.value, 0L,
                )
                fixture.cache.cachedMediaUserStateQueries.insertOrReplace(
                    server_id = serverId.value,
                    user_id = userId.value,
                    media_id = mediaId,
                    watched_status = null,
                    playback_position_ms = null,
                    playback_duration_ms = null,
                    last_played_epoch_ms = null,
                    is_favorite = 0L,
                    unplayed_item_count = null,
                    cached_at_epoch_ms = 1L,
                )
                fixture.cache.cachedMediaImageQueries.insertOrReplace(
                    serverId.value, userId.value, "Media", mediaId, oldKey, "Browse",
                    "old-$mediaId-img", "old-$mediaId-img", "Primary", 1L,
                )
            }
            fixture.cache.cachedMediaImageQueries.insertOrReplace(
                serverId.value, userId.value, "Library", libraryId.value, oldKey, "Browse",
                "old-lib-img", "old-lib-img", "Primary", 1L,
            )
            fixture.cache.cacheMetadataQueries.upsert(oldKey, serverId.value, userId.value, oldFamilyKey, 1L)

            // 同键写入另一用户作用域，验证退休严格按用户隔离。
            fixture.cache.cachedMediaItemContributionQueries.insertOrReplace(
                server_id = serverId.value,
                user_id = otherUser,
                media_id = unprotectedId,
                source_key = oldKey,
                source_kind = "Browse",
                commit_id = oldCommitId,
                title = "Other user v8",
                type = "Movie",
                library_id = libraryId.value,
                overview = null,
                runtime_ms = null,
                production_year = null,
                production_end_year = null,
                episode_count = null,
                community_rating = null,
                genres = null,
                content_rating = null,
                tags = null,
                favorite_hint = 0L,
                series_id = null,
                series_title = null,
                season_number = null,
                episode_number = null,
                cached_at_epoch_ms = 1L,
            )
            fixture.cache.cachedQueryResultQueries.insertOrReplace(
                oldKey, unprotectedId, serverId.value, otherUser, 0L,
            )
            fixture.cache.cachedMediaImageQueries.insertOrReplace(
                serverId.value, otherUser, "Media", unprotectedId, oldKey, "Browse",
                "other-user-img", "other-user-img", "Primary", 1L,
            )
            fixture.cache.cacheMetadataQueries.upsert(oldKey, serverId.value, otherUser, oldFamilyKey, 1L)
        }

        // 执行未筛选 v9 写入，触发真实 v8 退休。
        assertEquals(listOf(currentId), assertSuccess(fixture.repository.browseOnce(baseQuery)).map { it.ref.mediaId.value })

        // 1. 当前用户的真实 v8 元数据、快照、非媒体图片及不受保护的贡献/图片/根条目必须退出。
        assertEquals(0L, fixture.driver.singleLong("SELECT COUNT(*) FROM CacheMetadata WHERE cache_key = '$oldKey' AND user_id = '${userId.value}'"))
        assertEquals(0L, fixture.driver.singleLong("SELECT COUNT(*) FROM CachedQueryResult WHERE cache_key = '$oldKey' AND user_id = '${userId.value}'"))
        assertEquals(0L, fixture.driver.singleLong("SELECT COUNT(*) FROM CachedMediaImage WHERE source_key = '$oldKey' AND owner_kind = 'Library' AND user_id = '${userId.value}'"))
        assertEquals(0L, fixture.driver.singleLong("SELECT COUNT(*) FROM CachedMediaItemContribution WHERE source_key = '$oldKey' AND media_id = '$unprotectedId' AND user_id = '${userId.value}'"))
        assertEquals(0L, fixture.driver.singleLong("SELECT COUNT(*) FROM CachedMediaImage WHERE source_key = '$oldKey' AND owner_kind = 'Media' AND owner_id = '$unprotectedId' AND user_id = '${userId.value}'"))
        assertEquals(0L, fixture.driver.singleLong("SELECT COUNT(*) FROM CachedMediaItem WHERE media_id = '$unprotectedId' AND user_id = '${userId.value}'"))
        assertEquals(0L, fixture.driver.singleLong("SELECT COUNT(*) FROM CachedMediaUserState WHERE media_id = '$unprotectedId' AND user_id = '${userId.value}'"))

        // 2. 仍受成员保护或详情保护的贡献与图片必须保留。
        assertEquals(1L, fixture.driver.singleLong("SELECT COUNT(*) FROM CachedMediaItemContribution WHERE source_key = '$oldKey' AND media_id = '$memberProtectedId' AND user_id = '${userId.value}'"))
        assertEquals(1L, fixture.driver.singleLong("SELECT COUNT(*) FROM CachedMediaImage WHERE source_key = '$oldKey' AND owner_kind = 'Media' AND owner_id = '$memberProtectedId' AND user_id = '${userId.value}'"))
        assertEquals(1L, fixture.driver.singleLong("SELECT COUNT(*) FROM CachedMediaItemContribution WHERE source_key = '$oldKey' AND media_id = '$detailProtectedId' AND user_id = '${userId.value}'"))
        assertEquals(1L, fixture.driver.singleLong("SELECT COUNT(*) FROM CachedMediaImage WHERE source_key = '$oldKey' AND owner_kind = 'Media' AND owner_id = '$detailProtectedId' AND user_id = '${userId.value}'"))

        // 3. 其他用户的 v8 元数据、快照、贡献与图片不受影响。
        assertEquals(1L, fixture.driver.singleLong("SELECT COUNT(*) FROM CacheMetadata WHERE cache_key = '$oldKey' AND user_id = '$otherUser'"))
        assertEquals(1L, fixture.driver.singleLong("SELECT COUNT(*) FROM CachedQueryResult WHERE cache_key = '$oldKey' AND user_id = '$otherUser'"))
        assertEquals(1L, fixture.driver.singleLong("SELECT COUNT(*) FROM CachedMediaItemContribution WHERE source_key = '$oldKey' AND user_id = '$otherUser'"))
        assertEquals(1L, fixture.driver.singleLong("SELECT COUNT(*) FROM CachedMediaImage WHERE source_key = '$oldKey' AND user_id = '$otherUser'"))

        // 4. 所有 v9 筛选组合均未被误删，且缓存只读仍能命中各自隔离的快照。
        filteredQueries.forEach { (label, q) ->
            val key = q.browseCacheKey(scope)
            assertEquals(
                1L,
                fixture.driver.singleLong("SELECT COUNT(*) FROM CacheMetadata WHERE cache_key = '$key' AND user_id = '${userId.value}'"),
                "v9 筛选组合 $label 的元数据不得被误删",
            )
            assertEquals(
                1,
                assertSuccess(fixture.repository.browseOnce(q.copy(cachePolicy = CachePolicy.CacheOnly))).size,
                "v9 筛选组合 $label 的快照不得被误删",
            )
        }

        // 5. 刷新任一 v9 筛选组合时，不得误删未筛选 v9 或其他 v9 筛选组合。
        assertSuccess(fixture.repository.browseOnce(filteredQueries.first().second))
        assertEquals(
            1L,
            fixture.driver.singleLong("SELECT COUNT(*) FROM CacheMetadata WHERE cache_key = '$v9Key' AND user_id = '${userId.value}'"),
        )
        assertEquals(
            listOf(currentId),
            assertSuccess(fixture.repository.browseOnce(baseQuery.copy(cachePolicy = CachePolicy.CacheOnly))).map { it.ref.mediaId.value },
        )
        filteredQueries.forEach { (label, q) ->
            val key = q.browseCacheKey(scope)
            assertEquals(
                1L,
                fixture.driver.singleLong("SELECT COUNT(*) FROM CacheMetadata WHERE cache_key = '$key' AND user_id = '${userId.value}'"),
                "刷新其他筛选组合后，$label 的元数据不得被误删",
            )
        }
    }

    /**
     * P7.3 改写（原 unknownIndependentFavoriteStateFallsBackToLegacyFavoriteValue，回退语义随
     * legacy 列删除推翻）：独立表 is_favorite 为 NULL ⇒ 无 legacy 回退，CacheOnly 读显式
     * NotFound；Default 读回源自愈（writeUserStates 写回 0/1 后可读）。ADR-0065 §5 单 NULL 判据。
     * 本条同时是 ADR-0070 判据 3 的主判据（mapper 回退分支已删）。
     */
    @Test
    fun independentFavoriteNullIsCorruptWithoutAnyLegacyFallback() = runTest {
        val datasource = CountingMediaDatasource(
            browseItems = listOf(mediaItem("media-legacy", "Legacy Favorite").copy(isFavorite = true)),
        )
        val fixture = fixture(datasource = datasource, withSession = true)

        assertEquals(1, assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId))).size)
        assertEquals(1, datasource.browseCalls)
        fixture.driver.execute(
            null,
            "UPDATE CachedMediaUserState SET is_favorite = NULL WHERE media_id = 'media-legacy'",
            0,
            null,
        )

        // CacheOnly：判 Corrupt ⇒ 折叠为 NotFound，零网络（不返回伪造值）。
        val error = assertFailure(
            fixture.repository.browseOnce(MediaQuery(serverId, cachePolicy = CachePolicy.CacheOnly)),
        )
        assertIs<DomainError.NotFound>(error)
        assertEquals(1, datasource.browseCalls, "CacheOnly 下独立表 NULL 不得静默回源")

        // Default：回源自愈——终态写回 is_favorite=1（原值），可读。
        val healed = fixture.repository.observeBrowse(MediaQuery(serverId)).first { !it.isRevalidating }
        assertEquals(1, healed.value?.size)
        assertEquals(true, healed.value?.single()?.isFavorite)
        assertEquals(2, datasource.browseCalls, "Default 下独立表 NULL ⇒ 回源一次自愈")
    }

    /** P7.3 改名（原 …OverridesLegacyValue）：legacy 列已删，断言核心 = 独立表值生效（双向）。 */
    @Test
    fun independentUserStateOwnsTheFavoriteValue() = runTest {
        val datasource = CountingMediaDatasource(
            browseItems = listOf(mediaItem("media-conflict", "Conflicting Favorite").copy(isFavorite = true)),
        )
        val fixture = fixture(datasource = datasource, withSession = true)

        assertEquals(1, assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId))).size)
        // 种入时 true；独立状态改成 false 后读取必须以独立表为准。
        fixture.driver.execute(
            null,
            "UPDATE CachedMediaUserState SET is_favorite = 0 WHERE media_id = 'media-conflict'",
            0,
            null,
        )
        assertEquals(
            false,
            assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId, cachePolicy = CachePolicy.CacheOnly))).single().isFavorite,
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
            assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId, cachePolicy = CachePolicy.CacheOnly))).single().isFavorite,
        )
    }

    @Test
    fun nullIsFavoriteFailsSnapshotInsteadOfDefaultingToNotFavorited() = runTest {
        // ADR-0053 Decision 1：收藏是 Boolean、没有「无记录」态，故 NULL 只能表示「本行写于该列
        // 存在之前」。默认成 false 会在收藏按钮上显示一个错值，且条目级读绕过查询快照、递增缓存键
        // 管不到那种旧行 ⇒ 防线必须落在映射层。
        val datasource = CountingMediaDatasource(browseItems = listOf(mediaItem("media-1", "Movie")))
        val fixture = fixture(datasource = datasource, withSession = true)

        assertEquals(1, assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId))).size)
        assertEquals(1, datasource.browseCalls)

        // 删除独立用户状态行（P7.3：唯一来源即唯一 NULL 判据，legacy 列已删）。
        fixture.driver.execute(null, "DELETE FROM CachedMediaUserState", 0, null)

        val error = assertFailure(
            fixture.repository.browseOnce(MediaQuery(serverId, cachePolicy = CachePolicy.CacheOnly)),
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
        val recorder = SqlStatementRecorder()
        val fixture = fixture(datasource = datasource, withSession = true, statementRecorder = recorder)

        assertEquals(1, assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId))).size)
        val callsAfterSeeding = datasource.browseCalls
        recorder.reset()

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
        val summaryQueries = recorder.statements.filter { it.isQuery }
        assertEquals(3, summaryQueries.size, "摘要命中必须保持条目/图片/用户态三条 SQL")
        assertTrue(summaryQueries.any { it.sql.contains("FROM CachedMediaItem") })
        assertTrue(summaryQueries.any { it.sql.contains("FROM CachedMediaImage") })
        assertTrue(summaryQueries.any { it.sql.contains("FROM CachedMediaUserState") })
    }

    /**
     * P7.3 改写（原 cachedSummaryFallsBackToLegacyPlayback…，回退语义随 legacy 列删除推翻）：
     * 独立表无观看态 ⇒ watchedState == null（ADR-0065 §5 第一条：「无观看记录」由独立表行的
     * 四列全 NULL 表达），不回退任何旧值。
     */
    @Test
    fun cachedSummaryWithoutIndependentWatchedStateYieldsNullWatchedState() = runTest {
        val item = mediaItem("legacy-position", "Legacy position").copy(
            watchedState = WatchedState(
                serverId, userId, MediaId("legacy-position"), WatchStatus.InProgress,
                PlaybackPosition(30.seconds, 60.seconds),
            ),
        )
        val fixture = fixture(datasource = CountingMediaDatasource(browseItems = listOf(item)), withSession = true)
        assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId)))
        fixture.driver.execute(null, "UPDATE CachedMediaUserState SET watched_status = NULL, playback_position_ms = NULL, playback_duration_ms = NULL, last_played_epoch_ms = NULL WHERE media_id = 'legacy-position'", 0, null)

        val cached = assertSuccess(fixture.repository.cachedSummary(item.ref))
        assertEquals(null, cached.watchedState, "独立表无观看态 ⇒ watchedState == null（无 legacy 回退）")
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
        assertEquals(1, assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId))).size)

        // P7.3：watched_status 已不在 CachedMediaItem 上（独立表列），改经独立表构造同款
        // 不可解析枚举——toDomain 对 userState.watched_status 的解析失败同样判 Corrupt。
        fixture.driver.execute(null, "UPDATE CachedMediaUserState SET watched_status = 'NotAWatchStatus' WHERE media_id = 'media-1'", 0, null)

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

        assertEquals(1, assertSuccess(fixture.repository.favoritesOnce(query)).size)
        assertEquals(1, datasource.favoritesCalls)

        val cached = assertSuccess(
            fixture.repository.favoritesOnce(query.copy(cachePolicy = CachePolicy.CacheOnly)),
        )
        assertEquals(1, datasource.favoritesCalls, "CacheOnly 不得回源")
        val cachedItem = assertIs<SearchResult.Media>(cached.single()).item
        assertEquals("Favorite Movie", cachedItem.title)
        assertEquals(true, cachedItem.isFavorite)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun favoritesAlwaysRevalidatesAndCommitsWithoutBroadcastingAnyEvent() = runTest {
        // ADR-0054 Decision 2：maxAgeMs = 0（与 watchHistory 同口径），不是 12h TTL——收藏集合由用户
        // 在任意客户端增删，半天不更正是不可接受的。语义 = 命中即返回本地快照 + 无条件后台刷新。
        // 刷新结果原先经 CachedContentRefreshed(kind = Favorites) 回传，P2d 起改由 SQL 订阅承担
        // （ADR-0066 §7），故本例钉住「不再广播」+「仍然落库」。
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

        assertEquals(1, assertSuccess(fixture.repository.favoritesOnce(query)).size)
        assertEquals(1, datasource.favoritesCalls)

        datasource.favoriteResults = listOf(SearchResult.Media(mediaItem("media-new", "New Favorite")))
        val stale = assertIs<SearchResult.Media>(assertSuccess(fixture.repository.favoritesOnce(query)).single()).item
        assertEquals("Old Favorite", stale.title, "命中即刻返回旧快照，不等这次网络往返")
        assertEquals(2, datasource.favoritesCalls, "时钟未推进也必须回源：maxAgeMs=0 即永远重新校验")

        assertTrue(bus.recorded.isEmpty(), "后台刷新提交不得再广播缓存刷新事件，实际: ${bus.recorded}")
        // 后台刷新已落库：此后 CacheOnly（零网络）即读到新值——「刷新完成后更新页面」的数据前提。
        val refreshed = assertIs<SearchResult.Media>(
            assertSuccess(fixture.repository.favoritesOnce(query.copy(cachePolicy = CachePolicy.CacheOnly))).single(),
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

        assertEquals(1, assertSuccess(fixture.repository.favoritesOnce(query)).size)

        // CacheOnly 必须命中且不联网。这是本例最重要的一条：它同时证明快照真的写进去了。
        val callsBeforeCacheOnly = datasource.favoritesCalls
        val cached = assertSuccess(fixture.repository.favoritesOnce(query.copy(cachePolicy = CachePolicy.CacheOnly)))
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
            isFavorite = true,
        )
        val datasource = CountingMediaDatasource(watchHistoryItems = listOf(episode))
        val fixture = fixture(datasource = datasource, withSession = true)
        val query = MediaQuery(serverId, mediaTypes = setOf(MediaType.Movie, MediaType.Episode))

        assertEquals(1, assertSuccess(fixture.repository.watchHistoryOnce(query)).size)

        val cached = assertSuccess(
            fixture.repository.watchHistoryOnce(query.copy(cachePolicy = CachePolicy.CacheOnly)),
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
        assertEquals(1, assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId))).size)

        val cached = assertSuccess(
            fixture.repository.browseOnce(MediaQuery(serverId, cachePolicy = CachePolicy.CacheOnly)),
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
    fun cachedSummaryFlowEmitsAfterAListWrite() = runTest {
        val item = mediaItem("media-1", "Reactive Summary").copy(isFavorite = true)
        val datasource = CountingMediaDatasource(browseItems = listOf(item))
        val fixture = fixture(datasource = datasource, withSession = true, clock = { 2_000L })
        val emissions = mutableListOf<Resource<MediaItem>>()

        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observeCachedSummary(item.ref).collect { emissions += it }
        }
        testScheduler.runCurrent()

        val neverLoaded = emissions.first()
        assertEquals(null, neverLoaded.value)
        assertEquals(Resource.Origin.None, neverLoaded.origin)
        assertEquals(null, neverLoaded.lastLoadedAt)
        assertFalse(neverLoaded.isRevalidating)

        assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId, cachePolicy = CachePolicy.ForceRefresh)))
        testScheduler.advanceUntilIdle()

        val loaded = emissions.last()
        assertEquals(item, loaded.value)
        assertEquals(Resource.Origin.Cache, loaded.origin)
        assertEquals(Instant.fromEpochMilliseconds(2_000L), loaded.lastLoadedAt)
        assertFalse(loaded.isRevalidating)
        assertEquals(null, loaded.lastFailure)
    }

    @Test
    fun detailsFlowEmitsNeverLoadedThenCachedDetailAfterWrite() = runTest {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val expected = fullDetail().copy(seasons = emptyList(), episodes = emptyList())
        val base = CountingMediaDatasource(detailResult = expected)
        val datasource = object : MediaDatasource by base {
            override suspend fun details(
                session: DatasourceAuthSession,
                ref: MediaRef,
            ): DatasourceResult<MediaDetail> {
                entered.complete(Unit)
                release.await()
                return DatasourceResult.Success(expected)
            }
        }
        val fixture = fixture(datasource = datasource, withSession = true, clock = { 1_000L })
        val emissions = mutableListOf<Resource<MediaDetail>>()

        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observeDetails(expected.ref).collect { emissions += it }
        }
        testScheduler.runCurrent()

        assertTrue(entered.isCompleted)
        val neverLoaded = emissions.first()
        assertEquals(null, neverLoaded.value)
        assertEquals(Resource.Origin.None, neverLoaded.origin)
        assertEquals(null, neverLoaded.lastLoadedAt)
        assertTrue(neverLoaded.isRevalidating)

        release.complete(Unit)
        testScheduler.advanceUntilIdle()

        assertTrue(emissions.size >= 2, "The detail cache transaction must invalidate and re-emit the subscribed read")
        val loaded = emissions.last()
        assertEquals(expected, loaded.value)
        assertEquals(Resource.Origin.Cache, loaded.origin)
        assertEquals(Instant.fromEpochMilliseconds(1_000L), loaded.lastLoadedAt)
        assertFalse(loaded.isRevalidating)
        assertEquals(null, loaded.lastFailure)
    }

    @Test
    fun detailsFlowKeepsCachedContentWhenRealtimeLoadFails() = runTest {
        val expected = fullDetail()
        var fail = false
        val base = CountingMediaDatasource(detailResult = expected)
        val datasource = object : MediaDatasource by base {
            override suspend fun details(
                session: DatasourceAuthSession,
                ref: MediaRef,
            ): DatasourceResult<MediaDetail> = if (fail) {
                DatasourceResult.Failure(DatasourceError.NetworkFailure("offline"))
            } else {
                DatasourceResult.Success(expected)
            }
        }
        val fixture = fixture(datasource = datasource, withSession = true)
        assertSuccess(fixture.repository.details(expected.ref))
        fail = true

        val failed = fixture.repository.observeDetails(expected.ref).first { it.lastFailure != null }

        assertEquals(expected, failed.value)
        assertEquals(Resource.Origin.Cache, failed.origin)
        assertFalse(failed.isRevalidating)
        assertIs<DomainError.NetworkFailure>(failed.lastFailure)
    }

    @Test
    fun detailsFlowRejectsAResponseAfterTheSessionUserChanges() = runTest {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val expected = fullDetail()
        val base = CountingMediaDatasource(detailResult = expected)
        val datasource = object : MediaDatasource by base {
            override suspend fun details(
                session: DatasourceAuthSession,
                ref: MediaRef,
            ): DatasourceResult<MediaDetail> {
                entered.complete(Unit)
                release.await()
                return DatasourceResult.Success(expected)
            }
        }
        val fixture = fixture(datasource = datasource, withSession = true)
        val emissions = mutableListOf<Resource<MediaDetail>>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observeDetails(expected.ref).collect { emissions += it }
        }
        entered.await()

        writeStoredSession(fixture.settingsStore, fixture.tokenStore, userId = "user-2")
        release.complete(Unit)
        testScheduler.advanceUntilIdle()

        val failed = emissions.last()
        assertEquals(null, failed.value)
        assertFalse(failed.isRevalidating)
        assertIs<DomainError.ExternalFailure>(failed.lastFailure)
        assertEquals(
            null,
            fixture.cache.cachedMediaDetailQueries
                .selectById(serverId.value, "user-1", expected.ref.mediaId.value)
                .executeAsOneOrNull(),
        )
        assertEquals(
            null,
            fixture.cache.cachedMediaDetailQueries
                .selectById(serverId.value, "user-2", expected.ref.mediaId.value)
                .executeAsOneOrNull(),
        )
    }

    @Test
    fun detailsFlowReadsBlobAndAllUserStatesWithTwoSqlQueries() = runTest {
        val expected = fullDetail()
        val gate = CompletableDeferred<Unit>()
        val recorder = SqlStatementRecorder()
        val base = CountingMediaDatasource(detailResult = expected)
        val datasource = object : MediaDatasource by base {
            override suspend fun details(
                session: DatasourceAuthSession,
                ref: MediaRef,
            ): DatasourceResult<MediaDetail> {
                gate.await()
                return DatasourceResult.Success(expected)
            }
        }
        val fixture = fixture(
            datasource = base,
            withSession = true,
            statementRecorder = recorder,
        )
        assertSuccess(fixture.repository.details(expected.ref))
        val observedRepository = CachingMediaRepository(
            datasource = datasource,
            sqlCacheLifecycle = fixture.sqlCacheLifecycle,
            // 必须复用夹具的组件：它由记录器包装后的 driver 构造；另建一个会绕开 SqlStatementRecorder。
            sharedScopeMediaGc = fixture.sharedScopeMediaGc,
            settingsStore = fixture.settingsStore,
            tokenStore = fixture.tokenStore,
            refreshScope = backgroundScope,
            dataChangeBus = RealDataChangeBus(),
            storageContext = EmptyCoroutineContext,
        )
        recorder.reset()

        val cached = observedRepository.observeDetails(expected.ref).first { it.value != null }

        assertEquals(expected, cached.value)
        val queries = recorder.statements.filter { it.isQuery }
        assertEquals(2, queries.size)
        assertTrue(queries.any { it.sql.contains("FROM CachedMediaDetail") })
        assertTrue(queries.any { it.sql.contains("FROM CachedMediaUserState") && it.sql.contains("media_id IN") })
    }

    @Test
    fun detailsFlowPreservesPendingAndInFlightOverlaysAndStaysLiveAfterRefresh() = runTest {
        val baseDetail = fullDetail()
        val initial = baseDetail.copy(
            isFavorite = false,
            overview = "Cached overview",
            episodes = baseDetail.episodes.map { episode ->
                episode.copy(
                    watchedState = WatchedState(serverId, userId, episode.id, WatchStatus.Unwatched),
                    isFavorite = false,
                )
            },
        )
        val refreshed = initial.copy(
            overview = "Fresh server overview",
            isFavorite = false,
        )
        var serverDetail = initial
        val base = CountingMediaDatasource(detailResult = initial)
        val datasource = object : MediaDatasource by base {
            override suspend fun details(
                session: DatasourceAuthSession,
                ref: MediaRef,
            ): DatasourceResult<MediaDetail> = DatasourceResult.Success(serverDetail)
        }
        // Fixed clock verifies monotonic commit timestamps when a row already exists at the same millisecond.
        val fixture = fixture(datasource = datasource, withSession = true, clock = { 1_000L })
        assertSuccess(fixture.repository.details(initial.ref))

        fixture.pendingOperationStore.enqueue(
            PendingOperationInput(
                serverId = serverId.value,
                userId = userId.value,
                entityId = initial.ref.mediaId.value,
                kind = PendingOperationKind.SetFavorite,
                payload = "true",
            ),
        )
        val ep1Watched = fixture.pendingOperationStore.enqueue(
            PendingOperationInput(
                serverId = serverId.value,
                userId = userId.value,
                entityId = initial.episodes[0].id.value,
                kind = PendingOperationKind.SetWatched,
                payload = WatchStatus.Watched.name,
            ),
        )
        fixture.pendingOperationStore.markInFlight(ep1Watched.id)
        fixture.pendingOperationStore.enqueue(
            PendingOperationInput(
                serverId = serverId.value,
                userId = userId.value,
                entityId = initial.episodes[1].id.value,
                kind = PendingOperationKind.SetProgress,
                payload = """{"positionMs":90000,"durationMs":3600000,"lastPlayedEpochMs":1500}""",
            ),
        )

        serverDetail = refreshed
        val emissions = mutableListOf<Resource<MediaDetail>>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observeDetails(initial.ref).collect { emissions += it }
        }
        testScheduler.advanceUntilIdle()

        val serverEmission = emissions.firstOrNull { it.origin == Resource.Origin.Server }
        assertNotNull(serverEmission, "observeDetails must emit a Resource.Origin.Server terminal turn")
        assertFalse(serverEmission.isRevalidating)
        assertEquals("Fresh server overview", serverEmission.value?.overview)
        assertEquals(true, serverEmission.value?.isFavorite)
        assertEquals(WatchStatus.Watched, serverEmission.value?.episodes?.get(0)?.watchedState?.status)
        assertEquals(90_000L, serverEmission.value?.episodes?.get(1)?.watchedState?.position?.position?.inWholeMilliseconds)
        assertTrue(
            emissions.mapNotNull { it.value }.all { it.isFavorite },
            "Pending favorite overlay must never revert to raw server payload during refresh",
        )

        val idle = emissions.last()
        assertEquals(Resource.Origin.Cache, idle.origin)
        assertEquals(Instant.fromEpochMilliseconds(1_001L), idle.lastLoadedAt)
        assertFalse(idle.isRevalidating)
        assertEquals("Fresh server overview", idle.value?.overview)
        assertEquals(true, idle.value?.isFavorite)

        // Subsequent local toggle must flow immediately after returning to Idle.
        fixture.pendingOperationStore.enqueue(
            PendingOperationInput(
                serverId = serverId.value,
                userId = userId.value,
                entityId = initial.ref.mediaId.value,
                kind = PendingOperationKind.SetFavorite,
                payload = "false",
            ),
        )
        testScheduler.advanceUntilIdle()

        assertEquals(false, emissions.last().value?.isFavorite)
        job.cancel()
    }

    @Test
    fun detailsFlowCompletesRevalidationWhenNewerCachedUserStateIsPreserved() = runTest {
        val newerLocal = fullDetail().copy(
            overview = "Initial overview",
            isFavorite = true,
            watchedState = WatchedState(serverId, userId, MediaId("series-1"), WatchStatus.Watched),
        )
        val staleServer = newerLocal.copy(
            overview = "Updated metadata from older response",
            isFavorite = false,
            watchedState = WatchedState(serverId, userId, MediaId("series-1"), WatchStatus.Unwatched),
        )
        var now = 5_000L
        var serverDetail = newerLocal
        val base = CountingMediaDatasource(detailResult = newerLocal)
        val datasource = object : MediaDatasource by base {
            override suspend fun details(
                session: DatasourceAuthSession,
                ref: MediaRef,
            ): DatasourceResult<MediaDetail> = DatasourceResult.Success(serverDetail)
        }
        val fixture = fixture(datasource = datasource, withSession = true, clock = { now })
        assertSuccess(fixture.repository.details(newerLocal.ref))

        now = 1_000L
        serverDetail = staleServer
        val emissions = mutableListOf<Resource<MediaDetail>>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observeDetails(newerLocal.ref).collect { emissions += it }
        }
        testScheduler.advanceUntilIdle()

        val serverEmission = emissions.firstOrNull { it.origin == Resource.Origin.Server }
        assertNotNull(serverEmission)
        assertEquals("Updated metadata from older response", serverEmission.value?.overview)
        assertEquals(true, serverEmission.value?.isFavorite)
        assertEquals(WatchStatus.Watched, serverEmission.value?.watchedState?.status)

        val idle = emissions.last()
        assertEquals(Resource.Origin.Cache, idle.origin)
        assertFalse(idle.isRevalidating)
        assertEquals("Updated metadata from older response", idle.value?.overview)
        assertEquals(true, idle.value?.isFavorite)
        assertEquals(WatchStatus.Watched, idle.value?.watchedState?.status)

        fixture.pendingOperationStore.enqueue(
            PendingOperationInput(
                serverId = serverId.value,
                userId = userId.value,
                entityId = newerLocal.ref.mediaId.value,
                kind = PendingOperationKind.SetFavorite,
                payload = "false",
            ),
        )
        testScheduler.advanceUntilIdle()

        assertEquals(false, emissions.last().value?.isFavorite)
        job.cancel()
    }

    @Test
    fun detailsFlowHandlesCacheWriteFailureWithOverlayWithoutStallingLaterUpdates() = runTest {
        val baseDetail = fullDetail()
        val initial = baseDetail.copy(
            title = "Cached Series",
            overview = "Cached overview",
            isFavorite = false,
            seasons = baseDetail.seasons.mapIndexed { idx, s ->
                if (idx == 0) s.copy(title = "Cached Season 1") else s
            },
            episodes = baseDetail.episodes.mapIndexed { idx, ep ->
                if (idx == 0) ep.copy(title = "Cached Episode 1") else ep
            },
        )
        val refreshed = initial.copy(
            title = "Refreshed Series",
            overview = "Refreshed despite write failure",
            isFavorite = false,
            seasons = initial.seasons.mapIndexed { idx, s ->
                if (idx == 0) s.copy(title = "Refreshed Season 1") else s
            },
            episodes = initial.episodes.mapIndexed { idx, ep ->
                if (idx == 0) ep.copy(title = "Refreshed Episode 1") else ep
            },
        )
        val laterPersisted = initial.copy(
            title = "Persisted Series",
            overview = "Persisted new overview",
            isFavorite = false,
            seasons = initial.seasons.mapIndexed { idx, s ->
                if (idx == 0) s.copy(title = "Persisted Season 1") else s
            },
            episodes = initial.episodes.mapIndexed { idx, ep ->
                if (idx == 0) ep.copy(title = "Persisted Episode 1") else ep
            },
        )
        var now = 1_000L
        var failDetailWrite = false
        var serverDetail = initial
        val recorder = SqlStatementRecorder(onExecute = { sql ->
            if (failDetailWrite && sql.contains("INSERT OR REPLACE INTO CachedMediaDetail")) {
                error("Simulated detail cache write failure")
            }
        })
        val base = CountingMediaDatasource(detailResult = initial)
        val datasource = object : MediaDatasource by base {
            override suspend fun details(
                session: DatasourceAuthSession,
                ref: MediaRef,
            ): DatasourceResult<MediaDetail> = DatasourceResult.Success(serverDetail)
        }
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            clock = { now },
            statementRecorder = recorder,
        )
        assertSuccess(fixture.repository.details(initial.ref))
        fixture.pendingOperationStore.enqueue(
            PendingOperationInput(
                serverId = serverId.value,
                userId = userId.value,
                entityId = initial.ref.mediaId.value,
                kind = PendingOperationKind.SetFavorite,
                payload = "true",
            ),
        )

        failDetailWrite = true
        now = 2_000L
        serverDetail = refreshed
        val emissions = mutableListOf<Resource<MediaDetail>>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observeDetails(initial.ref).collect { emissions += it }
        }
        testScheduler.advanceUntilIdle()

        val serverEmission = emissions.firstOrNull { it.origin == Resource.Origin.Server }
        assertNotNull(serverEmission)
        assertEquals("Refreshed despite write failure", serverEmission.value?.overview)
        assertEquals("Refreshed Series", serverEmission.value?.title)
        assertEquals("Refreshed Season 1", serverEmission.value?.seasons?.first()?.title)
        assertEquals("Refreshed Episode 1", serverEmission.value?.episodes?.first()?.title)
        assertEquals(true, serverEmission.value?.isFavorite)
        assertFalse(serverEmission.isRevalidating)
        assertEquals(null, serverEmission.lastFailure)

        val idle = emissions.last()
        assertEquals(Resource.Origin.Cache, idle.origin)
        assertFalse(idle.isRevalidating)
        assertEquals("Refreshed despite write failure", idle.value?.overview)
        assertEquals("Refreshed Series", idle.value?.title)
        assertEquals("Refreshed Season 1", idle.value?.seasons?.first()?.title)
        assertEquals("Refreshed Episode 1", idle.value?.episodes?.first()?.title)
        assertEquals(true, idle.value?.isFavorite)

        // Mutating favorite alone while old blob is still in SQLite must update favorite
        // WITHOUT rolling back the refreshed overview/structure to the old DB blob.
        now = 2_500L
        fixture.pendingOperationStore.enqueue(
            PendingOperationInput(
                serverId = serverId.value,
                userId = userId.value,
                entityId = initial.ref.mediaId.value,
                kind = PendingOperationKind.SetFavorite,
                payload = "false",
            ),
        )
        testScheduler.advanceUntilIdle()

        val afterFavoriteChange = emissions.last()
        assertEquals(false, afterFavoriteChange.value?.isFavorite)
        assertEquals(
            "Refreshed despite write failure",
            afterFavoriteChange.value?.overview,
            "Favorite-only update after write failure must not revert refreshed overview to old blob",
        )
        assertEquals("Refreshed Series", afterFavoriteChange.value?.title)
        assertEquals("Refreshed Season 1", afterFavoriteChange.value?.seasons?.first()?.title)
        assertEquals("Refreshed Episode 1", afterFavoriteChange.value?.episodes?.first()?.title)
        assertEquals(null, afterFavoriteChange.lastFailure)
        assertFalse(afterFavoriteChange.isRevalidating)

        // Once a genuinely newer structural snapshot commits to SQLite, it must take over cleanly.
        failDetailWrite = false
        now = 3_000L
        serverDetail = laterPersisted
        assertSuccess(fixture.repository.details(initial.ref))
        testScheduler.advanceUntilIdle()

        val afterNewPersistedSnapshot = emissions.last()
        assertEquals("Persisted new overview", afterNewPersistedSnapshot.value?.overview)
        assertEquals("Persisted Series", afterNewPersistedSnapshot.value?.title)
        assertEquals("Persisted Season 1", afterNewPersistedSnapshot.value?.seasons?.first()?.title)
        assertEquals("Persisted Episode 1", afterNewPersistedSnapshot.value?.episodes?.first()?.title)
        assertEquals(false, afterNewPersistedSnapshot.value?.isFavorite)
        assertEquals(null, afterNewPersistedSnapshot.lastFailure)
        assertFalse(afterNewPersistedSnapshot.isRevalidating)
        job.cancel()
    }

    @Test
    fun detailsFlowEndsRefreshWithErrorAndRecoversWhenCacheClearedRightAfterCommit() = runTest {
        val initial = fullDetail().copy(overview = "Cached overview", isFavorite = false)
        val refreshed = initial.copy(overview = "Fresh server overview", isFavorite = false)
        val recovered = initial.copy(overview = "Recovered overview", isFavorite = false)
        var serverDetail = initial
        var now = 1_000L
        var armedForPostCommitClear = false
        var commitObserved = false
        var clearTriggered = false
        val postCommitCleared = CompletableDeferred<Unit>()
        val refreshEntered = CompletableDeferred<Unit>()
        val refreshRelease = CompletableDeferred<Unit>()
        var triggerPostCommitClear: (() -> Unit)? = null
        val recorder = SqlStatementRecorder(
            onExecute = { sql ->
                if (armedForPostCommitClear && sql.contains("INSERT OR REPLACE INTO CachedMediaDetail")) {
                    commitObserved = true
                }
            },
            onQuery = { sql ->
                if (armedForPostCommitClear && commitObserved && !clearTriggered && sql.contains("FROM CachedMediaDetail")) {
                    clearTriggered = true
                    triggerPostCommitClear?.invoke()
                    postCommitCleared.complete(Unit)
                }
            },
        )
        val base = CountingMediaDatasource(detailResult = initial)
        val datasource = object : MediaDatasource by base {
            override suspend fun details(
                session: DatasourceAuthSession,
                ref: MediaRef,
            ): DatasourceResult<MediaDetail> {
                if (armedForPostCommitClear && !refreshEntered.isCompleted) {
                    refreshEntered.complete(Unit)
                    refreshRelease.await()
                }
                return DatasourceResult.Success(serverDetail)
            }
        }
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            clock = { now },
            statementRecorder = recorder,
        )
        assertSuccess(fixture.repository.details(initial.ref))
        fixture.pendingOperationStore.enqueue(
            PendingOperationInput(
                serverId = serverId.value,
                userId = userId.value,
                entityId = initial.ref.mediaId.value,
                kind = PendingOperationKind.SetFavorite,
                payload = "true",
            ),
        )

        triggerPostCommitClear = {
            kotlinx.coroutines.CoroutineScope(EmptyCoroutineContext).launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { fixture.sqlCacheLifecycle.clearAll() }
        }

        armedForPostCommitClear = true
        now = 2_000L
        serverDetail = refreshed
        val emissions = mutableListOf<Resource<MediaDetail>>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observeDetails(initial.ref).collect { emissions += it }
        }
        refreshEntered.await()
        refreshRelease.complete(Unit)
        postCommitCleared.await()
        testScheduler.advanceUntilIdle()

        assertTrue(clearTriggered, "Post-commit clear signal must have fired before read-back")
        assertTrue(emissions.none { it.origin == Resource.Origin.Server }, "Cleared read-back must not emit Server success")
        val failed = emissions.last()
        assertFalse(failed.isRevalidating, "Refresh must end instead of hanging when cache is cleared after commit")
        assertEquals("Cached overview", failed.value?.overview)
        assertEquals(true, failed.value?.isFavorite)
        assertEquals(Resource.Origin.Cache, failed.origin)
        assertIs<DomainError.NotFound>(failed.lastFailure)

        // Subsequent valid update must recover on the same live subscription.
        armedForPostCommitClear = false
        now = 3_000L
        serverDetail = recovered
        assertSuccess(fixture.repository.details(initial.ref))
        testScheduler.advanceUntilIdle()

        val afterRecovery = emissions.last()
        assertFalse(afterRecovery.isRevalidating)
        assertEquals(null, afterRecovery.lastFailure)
        assertEquals("Recovered overview", afterRecovery.value?.overview)
        assertEquals(true, afterRecovery.value?.isFavorite)
        job.cancel()
    }

    @Test
    fun detailsFlowEndsRefreshWithErrorAndRecoversWhenPostCommitReadBackIsCorrupt() = runTest {
        val initial = fullDetail().copy(overview = "Cached overview", isFavorite = false)
        val refreshed = initial.copy(overview = "Fresh server overview", isFavorite = false)
        val recovered = initial.copy(overview = "Recovered overview", isFavorite = false)
        var serverDetail = initial
        var now = 1_000L
        var armedForCorrupt = false
        var commitObserved = false
        var corruptTriggered = false
        val postCommitCorrupted = CompletableDeferred<Unit>()
        val refreshEntered = CompletableDeferred<Unit>()
        val refreshRelease = CompletableDeferred<Unit>()
        var triggerPostCommitCorrupt: (() -> Unit)? = null
        val recorder = SqlStatementRecorder(
            onExecute = { sql ->
                if (armedForCorrupt && sql.contains("INSERT OR REPLACE INTO CachedMediaDetail")) {
                    commitObserved = true
                }
            },
            onQuery = { sql ->
                if (armedForCorrupt && commitObserved && !corruptTriggered && sql.contains("FROM CachedMediaDetail")) {
                    corruptTriggered = true
                    triggerPostCommitCorrupt?.invoke()
                    postCommitCorrupted.complete(Unit)
                }
            },
        )
        val base = CountingMediaDatasource(detailResult = initial)
        val datasource = object : MediaDatasource by base {
            override suspend fun details(
                session: DatasourceAuthSession,
                ref: MediaRef,
            ): DatasourceResult<MediaDetail> {
                if (armedForCorrupt && !refreshEntered.isCompleted) {
                    refreshEntered.complete(Unit)
                    refreshRelease.await()
                }
                return DatasourceResult.Success(serverDetail)
            }
        }
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            clock = { now },
            statementRecorder = recorder,
        )
        assertSuccess(fixture.repository.details(initial.ref))
        fixture.pendingOperationStore.enqueue(
            PendingOperationInput(
                serverId = serverId.value,
                userId = userId.value,
                entityId = initial.ref.mediaId.value,
                kind = PendingOperationKind.SetFavorite,
                payload = "true",
            ),
        )

        triggerPostCommitCorrupt = {
            fixture.driver.execute(
                identifier = null,
                sql = "UPDATE CachedMediaDetail SET payload = '{corrupt' WHERE media_id = '${initial.ref.mediaId.value}'",
                parameters = 0,
                binders = null,
            )
        }

        armedForCorrupt = true
        now = 2_000L
        serverDetail = refreshed
        val emissions = mutableListOf<Resource<MediaDetail>>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observeDetails(initial.ref).collect { emissions += it }
        }
        refreshEntered.await()
        refreshRelease.complete(Unit)
        postCommitCorrupted.await()
        testScheduler.advanceUntilIdle()

        assertTrue(corruptTriggered, "Post-commit corrupt signal must have fired before read-back")
        assertTrue(emissions.none { it.origin == Resource.Origin.Server }, "Corrupt read-back must not emit Server success")
        val failed = emissions.last()
        assertFalse(failed.isRevalidating, "Refresh must end instead of hanging when read-back is Corrupt")
        assertEquals("Cached overview", failed.value?.overview)
        assertEquals(true, failed.value?.isFavorite)
        assertEquals(Resource.Origin.Cache, failed.origin)
        assertIs<DomainError.Validation>(failed.lastFailure)

        // Subsequent valid update must recover on the same live subscription.
        armedForCorrupt = false
        now = 3_000L
        serverDetail = recovered
        assertSuccess(fixture.repository.details(initial.ref))
        testScheduler.advanceUntilIdle()

        val afterRecovery = emissions.last()
        assertFalse(afterRecovery.isRevalidating)
        assertEquals(null, afterRecovery.lastFailure)
        assertEquals("Recovered overview", afterRecovery.value?.overview)
        assertEquals(true, afterRecovery.value?.isFavorite)
        job.cancel()
    }

    @Test
    fun detailsFlowReportsStorageFailureWhenEffectiveUserStateOverlayReadFailsAfterWriteFailure() = runTest {
        val baseDetail = fullDetail()
        val initial = baseDetail.copy(
            overview = "Cached overview",
            isFavorite = false,
            episodes = baseDetail.episodes.map { episode ->
                episode.copy(
                    watchedState = WatchedState(serverId, userId, episode.id, WatchStatus.Unwatched),
                    isFavorite = false,
                )
            },
        )
        val refreshed = initial.copy(overview = "Fresh un-overlaid overview", isFavorite = false)
        var failDetailWrite = false
        var failOverlayRead = false
        var serverDetail = initial
        val refreshEntered = CompletableDeferred<Unit>()
        val refreshRelease = CompletableDeferred<Unit>()
        val recorder = SqlStatementRecorder(
            onExecute = { sql ->
                if (failDetailWrite && sql.contains("INSERT OR REPLACE INTO CachedMediaDetail")) {
                    failOverlayRead = true
                    error("Simulated detail cache write failure")
                }
            },
            onQuery = { sql ->
                if (failOverlayRead && sql.contains("FROM CachedMediaUserState") && sql.contains("PendingOperation")) {
                    error("Simulated effective user state read failure")
                }
            },
        )
        val base = CountingMediaDatasource(detailResult = initial)
        val datasource = object : MediaDatasource by base {
            override suspend fun details(
                session: DatasourceAuthSession,
                ref: MediaRef,
            ): DatasourceResult<MediaDetail> {
                if (failDetailWrite && !refreshEntered.isCompleted) {
                    refreshEntered.complete(Unit)
                    refreshRelease.await()
                }
                return DatasourceResult.Success(serverDetail)
            }
        }
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            clock = { 2_000L },
            statementRecorder = recorder,
        )
        assertSuccess(fixture.repository.details(initial.ref))
        fixture.pendingOperationStore.enqueue(
            PendingOperationInput(
                serverId = serverId.value,
                userId = userId.value,
                entityId = initial.ref.mediaId.value,
                kind = PendingOperationKind.SetFavorite,
                payload = "true",
            ),
        )
        val ep0Watched = fixture.pendingOperationStore.enqueue(
            PendingOperationInput(
                serverId = serverId.value,
                userId = userId.value,
                entityId = initial.episodes[0].id.value,
                kind = PendingOperationKind.SetWatched,
                payload = WatchStatus.Watched.name,
            ),
        )
        fixture.pendingOperationStore.markInFlight(ep0Watched.id)

        failDetailWrite = true
        serverDetail = refreshed
        val emissions = mutableListOf<Resource<MediaDetail>>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observeDetails(initial.ref).collect { emissions += it }
        }
        refreshEntered.await()
        refreshRelease.complete(Unit)
        testScheduler.advanceUntilIdle()

        assertTrue(
            emissions.none { it.origin == Resource.Origin.Server },
            "Overlay read failure after write failure must not be reported as Origin.Server success",
        )
        val failed = emissions.last()
        assertFalse(failed.isRevalidating)
        assertEquals(Resource.Origin.Cache, failed.origin)
        assertEquals("Cached overview", failed.value?.overview)
        assertEquals(true, failed.value?.isFavorite)
        assertEquals(WatchStatus.Watched, failed.value?.episodes?.get(0)?.watchedState?.status)
        assertIs<DomainError.StorageFailure>(failed.lastFailure)

        // Subsequent valid update must recover on the same live subscription.
        failDetailWrite = false
        failOverlayRead = false
        fixture.pendingOperationStore.enqueue(
            PendingOperationInput(
                serverId = serverId.value,
                userId = userId.value,
                entityId = initial.ref.mediaId.value,
                kind = PendingOperationKind.SetFavorite,
                payload = "false",
            ),
        )
        testScheduler.advanceUntilIdle()

        val recovered = emissions.last()
        assertFalse(recovered.isRevalidating)
        assertEquals(null, recovered.lastFailure)
        assertEquals(false, recovered.value?.isFavorite)
        job.cancel()
    }

    @Test
    fun detailsFlowDeliversUniqueServerTerminalBeforeCacheWhenForwardingIsPausedOnCommit() = runTest {
        val initial = fullDetail().copy(overview = "Cached overview", isFavorite = false)
        val refreshed = initial.copy(overview = "Fresh server overview", isFavorite = false)
        var serverDetail = initial
        var now = 1_000L
        var pauseOnRefresh = false
        val dispatcher = ControllableTestDispatcher()
        val refreshEntered = CompletableDeferred<Unit>()
        val refreshRelease = CompletableDeferred<Unit>()
        val collectorPaused = CompletableDeferred<Unit>()
        val collectorResume = CompletableDeferred<Unit>()
        val base = CountingMediaDatasource(detailResult = initial)
        val datasource = object : MediaDatasource by base {
            override suspend fun details(
                session: DatasourceAuthSession,
                ref: MediaRef,
            ): DatasourceResult<MediaDetail> {
                if (pauseOnRefresh) {
                    refreshEntered.complete(Unit)
                    refreshRelease.await()
                    dispatcher.deferDispatches = true
                }
                return DatasourceResult.Success(serverDetail)
            }
        }
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            clock = { now },
            storageContext = dispatcher,
        )
        assertSuccess(fixture.repository.details(initial.ref))
        fixture.pendingOperationStore.enqueue(
            PendingOperationInput(
                serverId = serverId.value,
                userId = userId.value,
                entityId = initial.ref.mediaId.value,
                kind = PendingOperationKind.SetFavorite,
                payload = "true",
            ),
        )

        pauseOnRefresh = true
        now = 2_000L
        serverDetail = refreshed
        val emissions = mutableListOf<Resource<MediaDetail>>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observeDetails(initial.ref).collect { resource ->
                emissions += resource
                if (emissions.size == 1 && resource.isRevalidating) {
                    collectorPaused.complete(Unit)
                    collectorResume.await()
                }
            }
        }
        collectorPaused.await()
        refreshEntered.await()
        refreshRelease.complete(Unit)
        dispatcher.drainLifo()
        collectorResume.complete(Unit)
        dispatcher.resumeAndDrain()
        testScheduler.advanceUntilIdle()

        val serverEmissions = emissions.filter { it.origin == Resource.Origin.Server }
        assertEquals(1, serverEmissions.size, "Exactly one Origin.Server terminal emission must be observed")
        val server = serverEmissions.single()
        assertFalse(server.isRevalidating)
        assertEquals(null, server.lastFailure)
        assertEquals("Fresh server overview", server.value?.overview)
        assertEquals(true, server.value?.isFavorite)

        val idle = emissions.last()
        assertEquals(Resource.Origin.Cache, idle.origin)
        assertFalse(idle.isRevalidating)
        assertEquals("Fresh server overview", idle.value?.overview)
        assertEquals(true, idle.value?.isFavorite)

        // Subsequent Cache update must still flow normally.
        pauseOnRefresh = false
        fixture.pendingOperationStore.enqueue(
            PendingOperationInput(
                serverId = serverId.value,
                userId = userId.value,
                entityId = initial.ref.mediaId.value,
                kind = PendingOperationKind.SetFavorite,
                payload = "false",
            ),
        )
        dispatcher.resumeAndDrain()
        testScheduler.advanceUntilIdle()

        val updated = emissions.last()
        assertEquals(Resource.Origin.Cache, updated.origin)
        assertFalse(updated.isRevalidating)
        assertEquals(false, updated.value?.isFavorite)
        job.cancel()
    }

    @Test
    fun detailsFlowDeliversUniqueServerTerminalBeforeCacheWhenForwardingIsPausedOnWriteFailureOverlay() = runTest {
        val initial = fullDetail().copy(overview = "Cached overview", isFavorite = false)
        val refreshed = initial.copy(overview = "Refreshed despite write failure", isFavorite = false)
        var serverDetail = initial
        var failDetailWrite = false
        val dispatcher = ControllableTestDispatcher()
        val refreshEntered = CompletableDeferred<Unit>()
        val refreshRelease = CompletableDeferred<Unit>()
        val collectorPaused = CompletableDeferred<Unit>()
        val collectorResume = CompletableDeferred<Unit>()
        val recorder = SqlStatementRecorder(
            onExecute = { sql ->
                if (failDetailWrite && sql.contains("INSERT OR REPLACE INTO CachedMediaDetail")) {
                    error("Simulated detail cache write failure")
                }
            },
        )
        val base = CountingMediaDatasource(detailResult = initial)
        val datasource = object : MediaDatasource by base {
            override suspend fun details(
                session: DatasourceAuthSession,
                ref: MediaRef,
            ): DatasourceResult<MediaDetail> {
                if (failDetailWrite) {
                    refreshEntered.complete(Unit)
                    refreshRelease.await()
                    dispatcher.deferDispatches = true
                }
                return DatasourceResult.Success(serverDetail)
            }
        }
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            clock = { 2_000L },
            storageContext = dispatcher,
            statementRecorder = recorder,
        )
        assertSuccess(fixture.repository.details(initial.ref))
        fixture.pendingOperationStore.enqueue(
            PendingOperationInput(
                serverId = serverId.value,
                userId = userId.value,
                entityId = initial.ref.mediaId.value,
                kind = PendingOperationKind.SetFavorite,
                payload = "true",
            ),
        )

        failDetailWrite = true
        serverDetail = refreshed
        val emissions = mutableListOf<Resource<MediaDetail>>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observeDetails(initial.ref).collect { resource ->
                emissions += resource
                if (emissions.size == 1 && resource.isRevalidating) {
                    collectorPaused.complete(Unit)
                    collectorResume.await()
                }
            }
        }
        collectorPaused.await()
        refreshEntered.await()
        refreshRelease.complete(Unit)
        dispatcher.drainLifo()
        collectorResume.complete(Unit)
        dispatcher.resumeAndDrain()
        testScheduler.advanceUntilIdle()

        val serverEmissions = emissions.filter { it.origin == Resource.Origin.Server }
        assertEquals(1, serverEmissions.size, "Exactly one Origin.Server terminal emission must be observed")
        val server = serverEmissions.single()
        assertFalse(server.isRevalidating)
        assertEquals(null, server.lastFailure)
        assertEquals("Refreshed despite write failure", server.value?.overview)
        assertEquals(true, server.value?.isFavorite)

        val idle = emissions.last()
        assertEquals(Resource.Origin.Cache, idle.origin)
        assertFalse(idle.isRevalidating)
        assertEquals(true, idle.value?.isFavorite)

        failDetailWrite = false
        fixture.pendingOperationStore.enqueue(
            PendingOperationInput(
                serverId = serverId.value,
                userId = userId.value,
                entityId = initial.ref.mediaId.value,
                kind = PendingOperationKind.SetFavorite,
                payload = "false",
            ),
        )
        dispatcher.resumeAndDrain()
        testScheduler.advanceUntilIdle()

        val updated = emissions.last()
        assertEquals(Resource.Origin.Cache, updated.origin)
        assertFalse(updated.isRevalidating)
        assertEquals(false, updated.value?.isFavorite)
        job.cancel()
    }

    @Test
    fun detailsFlowReportsStorageFailureAndRetainsTrustedContentWhenVerificationReadThrows() = runTest {
        val initial = fullDetail().copy(overview = "Stale overview", isFavorite = false)
        val refreshed = initial.copy(overview = "Fresh overview", isFavorite = false)
        val recovered = initial.copy(overview = "Recovered overview", isFavorite = false)
        var serverDetail = initial
        var now = 1_000L
        var armVerificationFailure = false
        var queriesSinceArmed = 0
        var verificationFailureTriggered = false
        val recorder = SqlStatementRecorder(
            onQuery = { sql ->
                if (armVerificationFailure && sql.contains("FROM CachedMediaDetail")) {
                    queriesSinceArmed += 1
                    if (queriesSinceArmed == 2) {
                        verificationFailureTriggered = true
                        error("Simulated post-confirmation verification read failure")
                    }
                }
            },
        )
        val base = CountingMediaDatasource(detailResult = initial)
        val datasource = object : MediaDatasource by base {
            override suspend fun details(
                session: DatasourceAuthSession,
                ref: MediaRef,
            ): DatasourceResult<MediaDetail> = DatasourceResult.Success(serverDetail)
        }
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            clock = { now },
            statementRecorder = recorder,
        )
        assertSuccess(fixture.repository.details(initial.ref))
        val staleRow = fixture.cache.cachedMediaDetailQueries
            .selectById(serverId.value, userId.value, initial.ref.mediaId.value)
            .executeAsOne()

        now = 2_000L
        serverDetail = refreshed
        val emissions = mutableListOf<Resource<MediaDetail>>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observeDetails(initial.ref).collect { emissions += it }
        }
        testScheduler.advanceUntilIdle()
        assertEquals("Fresh overview", emissions.last().value?.overview)
        assertEquals(Instant.fromEpochMilliseconds(2_000L), emissions.last().lastLoadedAt)

        // Trigger a lagging snapshot (< confirmedCommitEpochMs) and make the synchronous re-verification throw.
        armVerificationFailure = true
        queriesSinceArmed = 0
        fixture.cache.cachedMediaDetailQueries.insertOrReplace(
            server_id = staleRow.server_id,
            user_id = staleRow.user_id,
            media_id = staleRow.media_id,
            payload_version = staleRow.payload_version,
            payload = staleRow.payload,
            cached_at_epoch_ms = 1_000L,
        )
        testScheduler.advanceUntilIdle()

        assertTrue(verificationFailureTriggered, "Re-verification read must have been invoked and thrown")
        val failed = emissions.last()
        assertFalse(failed.isRevalidating)
        assertEquals(Resource.Origin.Cache, failed.origin)
        assertEquals("Fresh overview", failed.value?.overview, "Must retain trusted content instead of adopting stale snapshot")
        assertEquals(Instant.fromEpochMilliseconds(2_000L), failed.lastLoadedAt)
        assertIs<DomainError.StorageFailure>(failed.lastFailure)

        // Subsequent valid update on the same subscription must recover cleanly.
        armVerificationFailure = false
        now = 3_000L
        serverDetail = recovered
        assertSuccess(fixture.repository.details(initial.ref))
        testScheduler.advanceUntilIdle()

        val afterRecovery = emissions.last()
        assertFalse(afterRecovery.isRevalidating)
        assertEquals(null, afterRecovery.lastFailure)
        assertEquals("Recovered overview", afterRecovery.value?.overview)
        assertEquals(Instant.fromEpochMilliseconds(3_000L), afterRecovery.lastLoadedAt)
        job.cancel()
    }

    @Test
    fun detailsFlowDoesNotRollBackSameTimestampPendingFavoriteOrProgressDuringPostCommitReadBack() = runTest {
        val baseDetail = fullDetail()
        val initial = baseDetail.copy(
            overview = "Cached overview",
            isFavorite = false,
            episodes = baseDetail.episodes.map { episode ->
                episode.copy(
                    watchedState = WatchedState(serverId, userId, episode.id, WatchStatus.Unwatched),
                    isFavorite = false,
                )
            },
        )
        val refreshed = initial.copy(overview = "Fresh overview", isFavorite = false)
        var serverDetail = initial
        var now = 1_000L
        var armed = false
        var commitObserved = false
        var effectiveStateQueriesAfterCommit = 0
        var injectedAfterReadBack = false
        var injectSameTimestampMutations: (() -> Unit)? = null
        val refreshEntered = CompletableDeferred<Unit>()
        val refreshRelease = CompletableDeferred<Unit>()
        val recorder = SqlStatementRecorder(
            onExecute = { sql ->
                if (armed && sql.contains("INSERT OR REPLACE INTO CachedMediaDetail")) {
                    commitObserved = true
                }
            },
            afterQuery = { sql ->
                if (armed && commitObserved && !injectedAfterReadBack && sql.contains("FROM CachedMediaUserState") && sql.contains("PendingOperation")) {
                    effectiveStateQueriesAfterCommit += 1
                    if (effectiveStateQueriesAfterCommit == 2) {
                        injectedAfterReadBack = true
                        injectSameTimestampMutations?.invoke()
                    }
                }
            },
        )
        val base = CountingMediaDatasource(detailResult = initial)
        val datasource = object : MediaDatasource by base {
            override suspend fun details(
                session: DatasourceAuthSession,
                ref: MediaRef,
            ): DatasourceResult<MediaDetail> {
                if (armed && !refreshEntered.isCompleted) {
                    refreshEntered.complete(Unit)
                    refreshRelease.await()
                }
                return DatasourceResult.Success(serverDetail)
            }
        }
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            clock = { now },
            storageContext = UnconfinedTestDispatcher(testScheduler),
            statementRecorder = recorder,
        )
        assertSuccess(fixture.repository.details(initial.ref))

        injectSameTimestampMutations = {
            kotlinx.coroutines.CoroutineScope(EmptyCoroutineContext).launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                fixture.pendingOperationStore.enqueue(
                    PendingOperationInput(
                        serverId = serverId.value,
                        userId = userId.value,
                        entityId = initial.ref.mediaId.value,
                        kind = PendingOperationKind.SetFavorite,
                        payload = "true",
                    ),
                )
                val progressOp = fixture.pendingOperationStore.enqueueProgress(
                    PlaybackProgressReport(
                        serverId = serverId,
                        userId = userId,
                        mediaId = initial.episodes[1].id,
                        position = 90.seconds,
                        duration = 1800.seconds,
                    ),
                    lastPlayedEpochMs = 2_000L,
                )
                fixture.pendingOperationStore.markInFlight(progressOp.id)
            }
        }

        armed = true
        now = 2_000L
        serverDetail = refreshed
        val emissions = mutableListOf<Resource<MediaDetail>>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observeDetails(initial.ref).collect { emissions += it }
        }
        refreshEntered.await()
        refreshRelease.complete(Unit)
        testScheduler.advanceUntilIdle()

        assertTrue(injectedAfterReadBack, "Same-timestamp local mutations must have been injected around readBack")
        assertEquals(1, emissions.count { it.origin == Resource.Origin.Server })
        val settled = emissions.last()
        assertFalse(settled.isRevalidating)
        assertEquals(null, settled.lastFailure)
        assertEquals("Fresh overview", settled.value?.overview)
        assertEquals(true, settled.value?.isFavorite, "Same-timestamp Pending favorite must not be rolled back by readBack")
        assertEquals(
            90_000L,
            settled.value?.episodes?.get(1)?.watchedState?.position?.position?.inWholeMilliseconds,
            "Same-timestamp InFlight progress must not be rolled back by readBack",
        )

        // Subsequent update on the same subscription continues to work.
        armed = false
        fixture.pendingOperationStore.enqueue(
            PendingOperationInput(
                serverId = serverId.value,
                userId = userId.value,
                entityId = initial.ref.mediaId.value,
                kind = PendingOperationKind.SetFavorite,
                payload = "false",
            ),
        )
        testScheduler.advanceUntilIdle()

        assertEquals(false, emissions.last().value?.isFavorite)
        job.cancel()
    }

    @Test
    fun detailsFlowRetainsContentAndRecoversWhenCacheClearedAfterSuccessfulHandoff() = runTest {
        val initial = fullDetail().copy(overview = "Cached overview", isFavorite = false)
        val refreshed = initial.copy(overview = "Fresh server overview", isFavorite = false)
        val recovered = initial.copy(overview = "Recovered overview", isFavorite = false)
        var serverDetail = initial
        var now = 1_000L
        val base = CountingMediaDatasource(detailResult = initial)
        val datasource = object : MediaDatasource by base {
            override suspend fun details(
                session: DatasourceAuthSession,
                ref: MediaRef,
            ): DatasourceResult<MediaDetail> = DatasourceResult.Success(serverDetail)
        }
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            clock = { now },
            storageContext = UnconfinedTestDispatcher(testScheduler),
        )
        assertSuccess(fixture.repository.details(initial.ref))

        now = 2_000L
        serverDetail = refreshed
        val emissions = mutableListOf<Resource<MediaDetail>>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observeDetails(initial.ref).collect { emissions += it }
        }
        testScheduler.advanceUntilIdle()

        assertTrue(emissions.any { it.origin == Resource.Origin.Server })
        val settled = emissions.last()
        assertEquals(Resource.Origin.Cache, settled.origin)
        assertFalse(settled.isRevalidating)
        assertEquals(null, settled.lastFailure)
        assertEquals("Fresh server overview", settled.value?.overview)

        // Clear cache AFTER full Server -> Cache/Idle handoff.
        fixture.sqlCacheLifecycle.clearAll()
        testScheduler.advanceUntilIdle()

        assertTrue(job.isActive, "Original collector job must stay alive after post-handoff clearAll()")
        val afterClear = emissions.last()
        assertFalse(afterClear.isRevalidating)
        assertIs<DomainError.NotFound>(afterClear.lastFailure)
        assertEquals(Resource.Origin.Cache, afterClear.origin)
        assertEquals("Fresh server overview", afterClear.value?.overview)

        // Writing a new detail must recover on the SAME collector job and clear the error.
        now = 3_000L
        serverDetail = recovered
        assertSuccess(fixture.repository.details(initial.ref))
        testScheduler.advanceUntilIdle()

        val afterRecovery = emissions.last()
        assertFalse(afterRecovery.isRevalidating)
        assertEquals(null, afterRecovery.lastFailure)
        assertEquals(Resource.Origin.Cache, afterRecovery.origin)
        assertEquals("Recovered overview", afterRecovery.value?.overview)
        job.cancel()
    }

    @Test
    fun detailsFlowRetainsContentAndRecoversWhenCacheCorruptedAfterSuccessfulHandoff() = runTest {
        val initial = fullDetail().copy(overview = "Cached overview", isFavorite = false)
        val refreshed = initial.copy(overview = "Fresh server overview", isFavorite = false)
        val recovered = initial.copy(overview = "Recovered overview", isFavorite = false)
        var serverDetail = initial
        var now = 1_000L
        val base = CountingMediaDatasource(detailResult = initial)
        val datasource = object : MediaDatasource by base {
            override suspend fun details(
                session: DatasourceAuthSession,
                ref: MediaRef,
            ): DatasourceResult<MediaDetail> = DatasourceResult.Success(serverDetail)
        }
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            clock = { now },
            storageContext = UnconfinedTestDispatcher(testScheduler),
        )
        assertSuccess(fixture.repository.details(initial.ref))

        now = 2_000L
        serverDetail = refreshed
        val emissions = mutableListOf<Resource<MediaDetail>>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observeDetails(initial.ref).collect { emissions += it }
        }
        testScheduler.advanceUntilIdle()

        assertTrue(emissions.any { it.origin == Resource.Origin.Server })
        assertEquals(Resource.Origin.Cache, emissions.last().origin)
        assertEquals("Fresh server overview", emissions.last().value?.overview)

        // Corrupt cached row AFTER full Server -> Cache/Idle handoff and notify SQLDelight listeners.
        fixture.driver.execute(
            identifier = null,
            sql = "UPDATE CachedMediaDetail SET payload = '{corrupt' WHERE media_id = '${initial.ref.mediaId.value}'",
            parameters = 0,
            binders = null,
        )
        fixture.driver.notifyListeners("CachedMediaDetail")
        testScheduler.advanceUntilIdle()

        assertTrue(job.isActive, "Original collector job must stay alive after post-handoff corruption")
        val afterCorrupt = emissions.last()
        assertFalse(afterCorrupt.isRevalidating)
        assertIs<DomainError.Validation>(afterCorrupt.lastFailure)
        assertEquals(Resource.Origin.Cache, afterCorrupt.origin)
        assertEquals("Fresh server overview", afterCorrupt.value?.overview)

        // Writing a new detail must recover on the SAME collector job and clear the error.
        now = 3_000L
        serverDetail = recovered
        assertSuccess(fixture.repository.details(initial.ref))
        testScheduler.advanceUntilIdle()

        val afterRecovery = emissions.last()
        assertFalse(afterRecovery.isRevalidating)
        assertEquals(null, afterRecovery.lastFailure)
        assertEquals(Resource.Origin.Cache, afterRecovery.origin)
        assertEquals("Recovered overview", afterRecovery.value?.overview)
        job.cancel()
    }

    @Test
    fun detailsFlowDoesNotEmitOldAccountPayloadAfterSameServerAccountSwitch() = runTest {
        val initial = fullDetail().copy(overview = "User A cached overview", isFavorite = false)
        val refreshedA = initial.copy(overview = "User A fresh overview", isFavorite = false)
        val userBDetail = initial.copy(overview = "User B fresh overview", isFavorite = false)
        var now = 1_000L
        val base = CountingMediaDatasource(detailResult = initial)
        val datasource = object : MediaDatasource by base {
            override suspend fun details(
                session: DatasourceAuthSession,
                ref: MediaRef,
            ): DatasourceResult<MediaDetail> = DatasourceResult.Success(
                when (session.user.id.value) {
                    "user-2" -> userBDetail
                    else -> if (now == 1_000L) initial else refreshedA
                },
            )
        }
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            clock = { now },
            storageContext = UnconfinedTestDispatcher(testScheduler),
        )
        assertSuccess(fixture.repository.details(initial.ref))

        now = 2_000L
        val emissionsA = mutableListOf<Resource<MediaDetail>>()
        val jobA = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observeDetails(initial.ref).collect { emissionsA += it }
        }
        testScheduler.advanceUntilIdle()

        assertTrue(emissionsA.any { it.origin == Resource.Origin.Server })
        val settled = emissionsA.last()
        assertEquals(Resource.Origin.Cache, settled.origin)
        assertFalse(settled.isRevalidating)
        assertEquals(null, settled.lastFailure)
        assertEquals("User A fresh overview", settled.value?.overview)

        val seen = emissionsA.size
        writeStoredSession(fixture.settingsStore, fixture.tokenStore, userId = "user-2")
        fixture.pendingOperationStore.enqueue(
            PendingOperationInput(
                serverId = serverId.value,
                userId = userId.value,
                entityId = initial.ref.mediaId.value,
                kind = PendingOperationKind.SetFavorite,
                payload = "true",
            ),
        )
        testScheduler.advanceUntilIdle()

        val afterSwitch = emissionsA.drop(seen)
        assertTrue(
            afterSwitch.none { it.value != null },
            "Old account subscription must never emit non-null User A payload after switching to User B, got: $afterSwitch",
        )
        assertEquals(null, emissionsA.last().value)

        // User B's own subscription works normally and never sees User A's content.
        now = 3_000L
        val emissionsB = mutableListOf<Resource<MediaDetail>>()
        val jobB = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observeDetails(initial.ref).collect { emissionsB += it }
        }
        testScheduler.advanceUntilIdle()

        assertTrue(emissionsB.none { it.value?.overview?.contains("User A") == true })
        assertTrue(emissionsB.any { it.origin == Resource.Origin.Server && it.value?.overview == "User B fresh overview" })
        val settledB = emissionsB.last()
        assertEquals(Resource.Origin.Cache, settledB.origin)
        assertFalse(settledB.isRevalidating)
        assertEquals(null, settledB.lastFailure)
        assertEquals("User B fresh overview", settledB.value?.overview)
        jobA.cancel()
        jobB.cancel()
    }

    @Test
    fun detailsFlowHandlesCacheWriteFailureOnFirstOpenWithoutPriorRowAndObservesNewItems() = runTest {
        val baseDetail = fullDetail()
        val addedEpisode = baseDetail.episodes.first().copy(
            id = MediaId("ep-new-99"),
            title = "Brand New Episode",
            episodeNumber = 99,
            isFavorite = false,
            watchedState = WatchedState(
                serverId = serverId,
                userId = userId,
                mediaId = MediaId("ep-new-99"),
                status = WatchStatus.Unwatched,
            ),
        )
        val refreshed = baseDetail.copy(
            title = "Refreshed Series",
            overview = "Refreshed on first open despite write failure",
            isFavorite = false,
            seasons = baseDetail.seasons.mapIndexed { idx, s ->
                if (idx == 0) s.copy(title = "Refreshed Season 1") else s
            },
            episodes = baseDetail.episodes.mapIndexed { idx, ep ->
                if (idx == 0) ep.copy(title = "Refreshed Episode 1") else ep
            } + addedEpisode,
        )
        val laterPersisted = refreshed.copy(
            title = "Persisted Series",
            overview = "Persisted new overview",
            seasons = refreshed.seasons.mapIndexed { idx, s ->
                if (idx == 0) s.copy(title = "Persisted Season 1") else s
            },
            episodes = refreshed.episodes.mapIndexed { idx, ep ->
                if (idx == 0) ep.copy(title = "Persisted Episode 1") else ep
            },
        )
        var now = 2_000L
        var failDetailWrite = true
        var serverDetail = refreshed
        var detailCalls = 0
        val recorder = SqlStatementRecorder(onExecute = { sql ->
            if (failDetailWrite && sql.contains("INSERT OR REPLACE INTO CachedMediaDetail")) {
                error("Simulated detail cache write failure")
            }
        })
        val base = CountingMediaDatasource(detailResult = refreshed)
        val datasource = object : MediaDatasource by base {
            override suspend fun details(
                session: DatasourceAuthSession,
                ref: MediaRef,
            ): DatasourceResult<MediaDetail> {
                detailCalls += 1
                return DatasourceResult.Success(serverDetail)
            }
        }
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            clock = { now },
            statementRecorder = recorder,
        )
        // Intentionally NO warm details() write — first open with no prior structural row in SQLite.
        fixture.pendingOperationStore.enqueue(
            PendingOperationInput(
                serverId = serverId.value,
                userId = userId.value,
                entityId = refreshed.ref.mediaId.value,
                kind = PendingOperationKind.SetFavorite,
                payload = "true",
            ),
        )

        val emissions = mutableListOf<Resource<MediaDetail>>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observeDetails(refreshed.ref).collect { emissions += it }
        }
        testScheduler.advanceUntilIdle()

        val serverEmission = emissions.firstOrNull { it.origin == Resource.Origin.Server }
        assertNotNull(serverEmission)
        assertEquals("Refreshed on first open despite write failure", serverEmission.value?.overview)
        assertEquals(true, serverEmission.value?.isFavorite)
        assertFalse(serverEmission.isRevalidating)
        assertEquals(null, serverEmission.lastFailure)
        assertEquals(1, detailCalls)

        // Mutating favorite on root AND progress/favorite on the newly added episode must update reactively.
        now = 2_500L
        fixture.pendingOperationStore.enqueue(
            PendingOperationInput(
                serverId = serverId.value,
                userId = userId.value,
                entityId = refreshed.ref.mediaId.value,
                kind = PendingOperationKind.SetFavorite,
                payload = "false",
            ),
        )
        fixture.pendingOperationStore.enqueue(
            PendingOperationInput(
                serverId = serverId.value,
                userId = userId.value,
                entityId = addedEpisode.id.value,
                kind = PendingOperationKind.SetFavorite,
                payload = "true",
            ),
        )
        fixture.pendingOperationStore.enqueue(
            PendingOperationInput(
                serverId = serverId.value,
                userId = userId.value,
                entityId = addedEpisode.id.value,
                kind = PendingOperationKind.SetProgress,
                payload = """{"positionMs":120000,"durationMs":600000,"lastPlayedEpochMs":2500}""",
            ),
        )
        testScheduler.advanceUntilIdle()

        val afterMutations = emissions.last()
        assertEquals(false, afterMutations.value?.isFavorite)
        assertEquals("Refreshed on first open despite write failure", afterMutations.value?.overview)
        val updatedNewEpisode = afterMutations.value?.episodes?.firstOrNull { it.id == addedEpisode.id }
        assertNotNull(updatedNewEpisode)
        assertEquals(true, updatedNewEpisode.isFavorite)
        assertEquals(120_000L, updatedNewEpisode.watchedState?.position?.position?.inWholeMilliseconds)
        assertEquals(1, detailCalls, "Must not issue extra network calls to observe user state updates")
        assertEquals(null, afterMutations.lastFailure)
        assertFalse(afterMutations.isRevalidating)

        // Once a genuinely newer persisted structural snapshot commits to SQLite, it must take over cleanly.
        failDetailWrite = false
        now = 3_000L
        serverDetail = laterPersisted
        assertSuccess(fixture.repository.details(refreshed.ref))
        testScheduler.advanceUntilIdle()

        val afterPersistedTakeover = emissions.last()
        assertEquals("Persisted new overview", afterPersistedTakeover.value?.overview)
        assertEquals("Persisted Series", afterPersistedTakeover.value?.title)
        assertEquals(false, afterPersistedTakeover.value?.isFavorite)
        assertEquals(true, afterPersistedTakeover.value?.episodes?.firstOrNull { it.id == addedEpisode.id }?.isFavorite)
        assertEquals(null, afterPersistedTakeover.lastFailure)
        assertFalse(afterPersistedTakeover.isRevalidating)
        job.cancel()
    }

    @Test
    fun detailsFlowReportsSafeStorageFailureAndRecoversWhenSessionStorageCorrupted() = runTest {
        val initial = fullDetail().copy(overview = "Cached overview", isFavorite = false)
        val refreshed = initial.copy(overview = "Fresh server overview", isFavorite = false)
        val recovered = initial.copy(overview = "Recovered overview", isFavorite = false)
        var serverDetail = initial
        var now = 1_000L
        val base = CountingMediaDatasource(detailResult = initial)
        val datasource = object : MediaDatasource by base {
            override suspend fun details(
                session: DatasourceAuthSession,
                ref: MediaRef,
            ): DatasourceResult<MediaDetail> = DatasourceResult.Success(serverDetail)
        }
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            clock = { now },
            storageContext = UnconfinedTestDispatcher(testScheduler),
        )
        assertSuccess(fixture.repository.details(initial.ref))

        now = 2_000L
        serverDetail = refreshed
        val emissions = mutableListOf<Resource<MediaDetail>>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observeDetails(initial.ref).collect { emissions += it }
        }
        testScheduler.advanceUntilIdle()

        assertTrue(emissions.any { it.origin == Resource.Origin.Server })
        assertEquals("Fresh server overview", emissions.last().value?.overview)

        // Corrupt emby.servers JSON and clear cache.
        fixture.settingsStore.writeString("emby.servers", "{")
        fixture.sqlCacheLifecycle.clearAll()
        testScheduler.advanceUntilIdle()

        assertTrue(job.isActive, "Collector job must stay alive so it can recover after storage repair")
        val afterCorruptSession = emissions.last()
        assertEquals(null, afterCorruptSession.value)
        assertEquals(Resource.Origin.None, afterCorruptSession.origin)
        assertFalse(afterCorruptSession.isRevalidating)
        val storageFailure = assertIs<DomainError.StorageFailure>(afterCorruptSession.lastFailure)
        assertFalse(storageFailure.message.contains("{"), "Error message must not leak raw config JSON")
        assertFalse((storageFailure.cause ?: "").contains("{"), "Error cause must not leak raw config JSON")

        // Repair session storage and write a new detail; the same subscription must recover cleanly.
        writeStoredSession(fixture.settingsStore, fixture.tokenStore, userId = "user-1")
        now = 3_000L
        serverDetail = recovered
        assertSuccess(fixture.repository.details(initial.ref))
        testScheduler.advanceUntilIdle()

        val afterRecovery = emissions.last()
        assertFalse(afterRecovery.isRevalidating)
        assertEquals(null, afterRecovery.lastFailure)
        assertEquals(Resource.Origin.Cache, afterRecovery.origin)
        assertEquals("Recovered overview", afterRecovery.value?.overview)
        job.cancel()
    }

    @Test
    fun detailsFlowDelayedSameTimestampStaleHitDoesNotRollbackOverlaidEmissionsAndAllowsLaterSameTimestampMutation() = runTest {
        val baseDetail = fullDetail()
        val initial = baseDetail.copy(
            overview = "Stale overview",
            isFavorite = false,
            episodes = baseDetail.episodes.mapIndexed { idx, ep ->
                if (idx == 1) {
                    ep.copy(
                        watchedState = WatchedState(
                            serverId = serverId,
                            userId = userId,
                            mediaId = ep.id,
                            status = WatchStatus.Unwatched,
                        ),
                    )
                } else {
                    ep
                }
            },
        )
        val refreshed = initial.copy(overview = "Fresh overview", isFavorite = false)
        var serverDetail = initial
        var now = 1_000L
        val dispatcher = ControllableTestDispatcher()
        var armed = false
        var commitObserved = false
        var staleHitDeferred = false
        var mutationsInjected = false
        val refreshEntered = CompletableDeferred<Unit>()
        val refreshRelease = CompletableDeferred<Unit>()
        var injectSameTimestampMutations: (() -> Unit)? = null
        val recorder = SqlStatementRecorder(
            onExecute = { sql ->
                if (armed && sql.contains("INSERT OR REPLACE INTO CachedMediaDetail")) {
                    commitObserved = true
                }
            },
            onQuery = { sql ->
                if (armed && commitObserved && staleHitDeferred && !mutationsInjected && sql.contains("FROM CachedMediaDetail")) {
                    mutationsInjected = true
                    injectSameTimestampMutations?.invoke()
                }
            },
            afterQuery = { sql ->
                if (armed && commitObserved && !staleHitDeferred && sql.contains("FROM CachedMediaUserState") && sql.contains("PendingOperation")) {
                    staleHitDeferred = true
                    dispatcher.deferDispatches = true
                }
            },
        )
        val base = CountingMediaDatasource(detailResult = initial)
        val datasource = object : MediaDatasource by base {
            override suspend fun details(
                session: DatasourceAuthSession,
                ref: MediaRef,
            ): DatasourceResult<MediaDetail> {
                if (armed && !refreshEntered.isCompleted) {
                    refreshEntered.complete(Unit)
                    refreshRelease.await()
                }
                return DatasourceResult.Success(serverDetail)
            }
        }
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            clock = { now },
            storageContext = dispatcher,
            statementRecorder = recorder,
        )
        assertSuccess(fixture.repository.details(initial.ref))

        injectSameTimestampMutations = {
            kotlinx.coroutines.CoroutineScope(EmptyCoroutineContext).launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                fixture.pendingOperationStore.enqueue(
                    PendingOperationInput(
                        serverId = serverId.value,
                        userId = userId.value,
                        entityId = initial.ref.mediaId.value,
                        kind = PendingOperationKind.SetFavorite,
                        payload = "true",
                    ),
                )
                val progressOp = fixture.pendingOperationStore.enqueueProgress(
                    PlaybackProgressReport(
                        serverId = serverId,
                        userId = userId,
                        mediaId = initial.episodes[1].id,
                        position = 90.seconds,
                        duration = 1800.seconds,
                    ),
                    lastPlayedEpochMs = 2_000L,
                )
                fixture.pendingOperationStore.markInFlight(progressOp.id)
            }
        }

        armed = true
        now = 2_000L
        serverDetail = refreshed
        val emissions = mutableListOf<Resource<MediaDetail>>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observeDetails(initial.ref).collect { emissions += it }
        }
        refreshEntered.await()
        refreshRelease.complete(Unit)
        dispatcher.drainLifoKeepingOldest(1)

        assertTrue(staleHitDeferred, "Pre-mutation same-timestamp Hit must have been assembled and deferred")
        assertTrue(mutationsInjected, "Same-timestamp Pending/InFlight mutations must have been injected before readBack")
        assertEquals(1, emissions.count { it.origin == Resource.Origin.Server })
        assertEquals(true, emissions.last().value?.isFavorite)
        assertEquals(90_000L, emissions.last().value?.episodes?.get(1)?.watchedState?.position?.position?.inWholeMilliseconds)

        // Release the delayed stale same-timestamp Hit (isFavorite=false, old progress).
        dispatcher.resumeAndDrain()
        testScheduler.advanceUntilIdle()

        val firstOverlaidIndex = emissions.indexOfFirst {
            it.value?.overview == "Fresh overview" &&
                it.value?.isFavorite == true &&
                it.value?.episodes?.get(1)?.watchedState?.position?.position?.inWholeMilliseconds == 90_000L
        }
        assertTrue(firstOverlaidIndex >= 0, "Expected overlaid fresh emission to be observed")
        val sequenceAfterOverlay = emissions.subList(firstOverlaidIndex, emissions.size)
        sequenceAfterOverlay.forEachIndexed { offset, emission ->
            assertEquals("Fresh overview", emission.value?.overview, "Overview regressed at offset $offset")
            assertEquals(true, emission.value?.isFavorite, "Delayed same-timestamp Hit rolled back favorite at offset $offset")
            assertEquals(
                90_000L,
                emission.value?.episodes?.get(1)?.watchedState?.position?.position?.inWholeMilliseconds,
                "Delayed same-timestamp Hit rolled back progress at offset $offset",
            )
            assertEquals(null, emission.lastFailure, "Unexpected failure at offset $offset")
        }

        // Legitimate subsequent same-timestamp mutation (un-favorite) must still take effect.
        armed = false
        fixture.pendingOperationStore.enqueue(
            PendingOperationInput(
                serverId = serverId.value,
                userId = userId.value,
                entityId = initial.ref.mediaId.value,
                kind = PendingOperationKind.SetFavorite,
                payload = "false",
            ),
        )
        dispatcher.resumeAndDrain()
        testScheduler.advanceUntilIdle()

        val afterUnfavorite = emissions.last()
        assertEquals(false, afterUnfavorite.value?.isFavorite)
        assertEquals("Fresh overview", afterUnfavorite.value?.overview)
        assertEquals(90_000L, afterUnfavorite.value?.episodes?.get(1)?.watchedState?.position?.position?.inWholeMilliseconds)
        job.cancel()
    }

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
    fun detailPayloadContainsStructureOnlyAtRootSeasonAndEpisodeLevels() = runTest {
        val fixture = fixture(
            datasource = CountingMediaDatasource(detailResult = fullDetail()),
            withSession = true,
        )
        val ref = MediaRef(serverId, MediaId("series-1"))
        assertSuccess(fixture.repository.details(ref))

        val stored = fixture.cache.cachedMediaDetailQueries
            .selectById(serverId.value, userId.value, ref.mediaId.value)
            .executeAsOne()
        val root = Json.parseToJsonElement(stored.payload).jsonObject
        val season = root.getValue("se").jsonArray.single().jsonObject
        val episode = root.getValue("ep").jsonArray.first().jsonObject

        assertFalse("ws" in root)
        assertFalse("fav" in root)
        assertFalse("ws" in season)
        assertFalse("fav" in season)
        assertFalse("uic" in season)
        assertFalse("ws" in episode)
        assertFalse("fav" in episode)
        assertEquals(3L, stored.payload_version)
    }

    @Test
    fun cachedDetailReadsBlobAndAllUserStatesWithTwoSqlQueries() = runTest {
        val statementRecorder = SqlStatementRecorder()
        val fixture = fixture(
            datasource = CountingMediaDatasource(detailResult = fullDetail()),
            withSession = true,
            statementRecorder = statementRecorder,
        )
        val ref = MediaRef(serverId, MediaId("series-1"))
        assertSuccess(fixture.repository.details(ref))
        statementRecorder.reset()

        assertSuccess(fixture.repository.cachedDetail(ref))

        val queries = statementRecorder.statements.filter { it.isQuery }
        assertEquals(2, queries.size)
        assertTrue(queries.any { it.sql.contains("FROM CachedMediaDetail") })
        assertTrue(queries.any { it.sql.contains("FROM CachedMediaUserState") && it.sql.contains("media_id IN") })
        assertTrue(queries.any { it.sql.contains("PendingOperation") && it.sql.contains("LEFT JOIN") })
    }

    @Test
    fun cachedDetailWithoutAuthoritativeUserStateIsRejectedInsteadOfDefaultingFavorite() = runTest {
        val fixture = fixture(
            datasource = CountingMediaDatasource(detailResult = fullDetail()),
            withSession = true,
        )
        val ref = MediaRef(serverId, MediaId("series-1"))
        assertSuccess(fixture.repository.details(ref))
        fixture.driver.execute(
            identifier = null,
            sql = "DELETE FROM CachedMediaUserState WHERE media_id = 'series-1'",
            parameters = 0,
            binders = null,
        )

        assertIs<DomainError.NotFound>(assertFailure(fixture.repository.cachedDetail(ref)))
    }

    @Test
    fun favoriteMutationIsVisibleWhenCachedDetailIsReadOnReentry() = runTest {
        val ref = MediaRef(serverId, MediaId("series-1"))
        val datasource = CountingMediaDatasource(detailResult = fullDetail().copy(isFavorite = false))
        val fixture = fixture(datasource = datasource, withSession = true)

        assertEquals(false, assertSuccess(fixture.repository.details(ref)).isFavorite)
        assertEquals(false, assertSuccess(fixture.repository.cachedDetail(ref)).isFavorite)

        assertSuccess(fixture.repository.setFavorite(ref, favorite = true))

        assertEquals(true, assertSuccess(fixture.repository.cachedDetail(ref)).isFavorite)
    }

    @Test
    fun staleRefreshCannotOverwriteLocalFavoriteBeforeSyncAndConfirmedValueRemainsAfterSync() = runTest {
        val ref = MediaRef(serverId, MediaId("series-1"))
        val refreshEntered = CompletableDeferred<Unit>()
        val refreshRelease = CompletableDeferred<Unit>()
        val base = CountingMediaDatasource(detailResult = fullDetail().copy(isFavorite = false))
        var detailCalls = 0
        val datasource = object : MediaDatasource by base {
            override suspend fun details(session: DatasourceAuthSession, ref: MediaRef): DatasourceResult<MediaDetail> {
                detailCalls += 1
                if (detailCalls == 2) {
                    refreshEntered.complete(Unit)
                    refreshRelease.await()
                }
                return DatasourceResult.Success(fullDetail().copy(isFavorite = false))
            }
        }
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            refreshScope = CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
            clock = { 1_000L },
        )

        assertEquals(false, assertSuccess(fixture.repository.details(ref)).isFavorite)
        assertSuccess(fixture.repository.setFavorite(ref, favorite = true))

        val refresh = async { fixture.repository.details(ref) }
        refreshEntered.await()
        assertEquals(true, assertSuccess(fixture.repository.cachedDetail(ref)).isFavorite)
        refreshRelease.complete(Unit)
        assertEquals(false, assertSuccess(refresh.await()).isFavorite)
        assertEquals(true, assertSuccess(fixture.repository.cachedDetail(ref)).isFavorite)

        val monitor = ControlledNetworkMonitor(online = true)
        val synchronizer = PendingOperationSynchronizer(
            store = fixture.pendingOperationStore,
            datasource = datasource,
            settingsStore = fixture.settingsStore,
            tokenStore = fixture.tokenStore,
            networkMonitor = monitor,
            scope = backgroundScope,
            clock = { 2_000L },
            backoffDelay = { _ -> },
        )
        synchronizer.drainOnce()

        assertEquals(0L, fixture.pendingOperationStore.countByBucket("server-1", "user-1", "series-1"))
        assertEquals(true, assertSuccess(fixture.repository.cachedDetail(ref)).isFavorite)
    }

    @Test
    fun staleRefreshCannotOverwriteLocalWatchedBeforeSyncAndConfirmedValueRemainsAfterSync() = runTest {
        val ref = MediaRef(serverId, MediaId("series-1"))
        val refreshEntered = CompletableDeferred<Unit>()
        val refreshRelease = CompletableDeferred<Unit>()
        val oldDetail = fullDetail().copy(
            watchedState = fullDetail().watchedState?.copy(status = WatchStatus.Unwatched),
        )
        val reporter = FakePlaybackReporter()
        val base = CountingMediaDatasource(
            detailResult = oldDetail,
            playbackReporterInstance = reporter,
        )
        var detailCalls = 0
        val datasource = object : MediaDatasource by base {
            override suspend fun details(session: DatasourceAuthSession, ref: MediaRef): DatasourceResult<MediaDetail> {
                detailCalls += 1
                if (detailCalls == 2) {
                    refreshEntered.complete(Unit)
                    refreshRelease.await()
                }
                return DatasourceResult.Success(oldDetail)
            }
        }
        val fixture = fixture(datasource = datasource, withSession = true, clock = { 1_000L })
        assertEquals(WatchStatus.Unwatched, assertSuccess(fixture.repository.details(ref)).watchedState?.status)

        assertSuccess(fixture.userDataUseCase().markWatched(ref))
        val refresh = async { fixture.repository.details(ref) }
        refreshEntered.await()
        assertEquals(WatchStatus.Watched, assertSuccess(fixture.repository.cachedDetail(ref)).watchedState?.status)
        assertNull(assertSuccess(fixture.repository.cachedDetail(ref)).watchedState?.position)
        refreshRelease.complete(Unit)
        assertEquals(WatchStatus.Unwatched, assertSuccess(refresh.await()).watchedState?.status)
        assertEquals(WatchStatus.Watched, assertSuccess(fixture.repository.cachedDetail(ref)).watchedState?.status)

        val synchronizer = PendingOperationSynchronizer(
            store = fixture.pendingOperationStore,
            datasource = datasource,
            settingsStore = fixture.settingsStore,
            tokenStore = fixture.tokenStore,
            networkMonitor = ControlledNetworkMonitor(online = true),
            scope = backgroundScope,
            clock = { 2_000L },
            backoffDelay = { _ -> },
        )
        synchronizer.drainOnce()

        assertEquals(1, reporter.watchStates.size)
        assertEquals(WatchStatus.Watched, reporter.watchStates.single().status)
        assertEquals(0L, fixture.pendingOperationStore.countByBucket("server-1", "user-1", "series-1"))
        val confirmed = fixture.cache.cachedMediaUserStateQueries
            .selectByMediaIds(serverId.value, userId.value, listOf(ref.mediaId.value))
            .executeAsOne()
        assertEquals(WatchStatus.Watched.name, confirmed.watched_status)
        assertNull(confirmed.playback_position_ms)
        assertNull(confirmed.playback_duration_ms)
        assertNull(confirmed.last_played_epoch_ms)
        assertEquals(WatchStatus.Watched, assertSuccess(fixture.repository.cachedDetail(ref)).watchedState?.status)
    }

    @Test
    fun offlineFavoriteChangesUiWithoutNetworkAndConvergesWhenOnline() = runTest {
        val ref = MediaRef(serverId, MediaId("series-1"))
        val datasource = CountingMediaDatasource(detailResult = fullDetail().copy(isFavorite = false))
        val fixture = fixture(datasource = datasource, withSession = true)
        assertSuccess(fixture.repository.details(ref))

        val monitor = ControlledNetworkMonitor(online = false)
        val syncScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val synchronizer = PendingOperationSynchronizer(
            store = fixture.pendingOperationStore,
            datasource = datasource,
            settingsStore = fixture.settingsStore,
            tokenStore = fixture.tokenStore,
            networkMonitor = monitor,
            scope = syncScope,
            clock = { 2_000L },
            backoffDelay = { _ -> },
        )
        synchronizer.start()
        assertSuccess(fixture.repository.setFavorite(ref, favorite = true))
        assertEquals(true, assertSuccess(fixture.repository.cachedDetail(ref)).isFavorite)
        assertEquals(1L, fixture.pendingOperationStore.countByBucket("server-1", "user-1", "series-1"))
        assertEquals(0, datasource.favoriteCalls)

        monitor.setOnline(true)
        testScheduler.advanceUntilIdle()
        assertEquals(1, datasource.favoriteCalls)
        assertEquals(0L, fixture.pendingOperationStore.countByBucket("server-1", "user-1", "series-1"))
        synchronizer.stop()
        syncScope.cancel()
    }

    @Test
    fun offlineWatchedChangesUiWithoutNetworkAndConvergesWhenOnline() = runTest {
        val ref = MediaRef(serverId, MediaId("series-1"))
        val reporter = FakePlaybackReporter()
        val datasource = CountingMediaDatasource(
            detailResult = fullDetail().copy(watchedState = fullDetail().watchedState?.copy(status = WatchStatus.Unwatched)),
            playbackReporterInstance = reporter,
        )
        val fixture = fixture(datasource = datasource, withSession = true)
        assertSuccess(fixture.repository.details(ref))

        val monitor = ControlledNetworkMonitor(online = false)
        val syncScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val synchronizer = PendingOperationSynchronizer(
            store = fixture.pendingOperationStore,
            datasource = datasource,
            settingsStore = fixture.settingsStore,
            tokenStore = fixture.tokenStore,
            networkMonitor = monitor,
            scope = syncScope,
            clock = { 2_000L },
            backoffDelay = { _ -> },
        )
        synchronizer.start()
        assertSuccess(fixture.userDataUseCase().markWatched(ref))
        assertEquals(WatchStatus.Watched, assertSuccess(fixture.repository.cachedDetail(ref)).watchedState?.status)
        assertEquals(1L, fixture.pendingOperationStore.countByBucket("server-1", "user-1", "series-1"))
        assertEquals(0, reporter.watchStates.size)

        monitor.setOnline(true)
        testScheduler.advanceUntilIdle()
        assertEquals(1, reporter.watchStates.size)
        assertEquals(0L, fixture.pendingOperationStore.countByBucket("server-1", "user-1", "series-1"))
        assertEquals(WatchStatus.Watched, assertSuccess(fixture.repository.cachedDetail(ref)).watchedState?.status)
        synchronizer.stop()
        syncScope.cancel()
    }

    @Test
    fun failedWatchedDoesNotParticipateInEffectiveOverlay() = runTest {
        val cache = YanamixCache(JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { YanamixCache.Schema.create(it) })
        val store = PendingOperationStore(cache, clock = { 100L })
        cache.cachedMediaUserStateQueries.insertOrReplace(
            "server-1", "user-1", "media-1", WatchStatus.Unwatched.name,
            30_000L, 60_000L, 1_700_000_000_000L, 0L, null, 10L,
        )
        val operation = store.enqueue(
            PendingOperationInput("server-1", "user-1", "media-1", PendingOperationKind.SetWatched, WatchStatus.Watched.name),
        )
        val optimistic = cache.cachedMediaUserStateQueries
            .selectEffectiveUserStates("server-1", "user-1", listOf("media-1"))
            .executeAsOne()
        assertEquals(WatchStatus.Watched.name, optimistic.watched_status)
        assertNull(optimistic.playback_position_ms)

        store.markInFlight(operation.id)
        store.markFailed(operation.id, "ResponseFailure", "404", responseReceivedAtEpochMs = 200L)
        val confirmed = cache.cachedMediaUserStateQueries
            .selectEffectiveUserStates("server-1", "user-1", listOf("media-1"))
            .executeAsOne()
        assertEquals(WatchStatus.Unwatched.name, confirmed.watched_status)
        assertEquals(30_000L, confirmed.playback_position_ms)
        assertEquals(1, store.failedByBucket("server-1", "user-1", "media-1").size)
    }

    @Test
    fun pendingWatchedProjectionKeepsAllFourGeneratedColumnsNullable() = runTest {
        val cache = YanamixCache(JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { YanamixCache.Schema.create(it) })
        val store = PendingOperationStore(cache, clock = { 100L })
        store.enqueue(
            PendingOperationInput("server-1", "user-1", "media-1", PendingOperationKind.SetWatched, WatchStatus.Watched.name),
        )

        // Executing a pending-only row is intentional: if SQLDelight ever infers a non-null CASE
        // result, its generated cursor mapper would throw before these assertions. This pins the
        // generated nullable contract at runtime for status + all three playback columns.
        val effective: SelectEffectiveByMediaIds = cache.cachedMediaUserStateQueries
            .selectEffectiveByMediaIds("server-1", "user-1", listOf("media-1"))
            .executeAsOne()
        assertNullableWatchedProjection(effective)
        assertEquals(WatchStatus.Watched.name, effective.watched_status)
        assertNull(effective.playback_position_ms)
        assertNull(effective.playback_duration_ms)
        assertNull(effective.last_played_epoch_ms)
    }

    private fun assertNullableWatchedProjection(projection: SelectEffectiveByMediaIds) {
        // The generated query model is the contract under test: executing a pending-only row keeps
        // all four nullable values at runtime, while these explicit assignments keep the test tied
        // to the generated projection rather than a hand-written mapper shape.
        val status: String? = projection.watched_status
        val position: Long? = projection.playback_position_ms
        val duration: Long? = projection.playback_duration_ms
        val lastPlayed: Long? = projection.last_played_epoch_ms
        assertNull(position)
        assertNull(duration)
        assertNull(lastPlayed)
        assertEquals(WatchStatus.Watched.name, status)
    }

    @Test
    fun transientFavoriteFailureUsesVirtualExponentialBackoffWithoutBusyRetry() = runTest {
        val ref = MediaRef(serverId, MediaId("series-1"))
        var now = 1_000L
        val datasource = CountingMediaDatasource(
            detailResult = fullDetail().copy(isFavorite = false),
            favoriteFailure = DatasourceError.NetworkFailure("offline"),
        )
        val fixture = fixture(datasource = datasource, withSession = true, clock = { now })
        assertSuccess(fixture.repository.details(ref))
        assertSuccess(fixture.repository.setFavorite(ref, favorite = true))

        val delays = mutableListOf<Long>()
        val synchronizer = PendingOperationSynchronizer(
            store = fixture.pendingOperationStore,
            datasource = datasource,
            settingsStore = fixture.settingsStore,
            tokenStore = fixture.tokenStore,
            networkMonitor = ControlledNetworkMonitor(online = true),
            scope = backgroundScope,
            clock = { now },
            backoffDelay = { duration -> delays += duration.inWholeMilliseconds },
        )
        val expectedDelays = listOf(2_000L, 4_000L, 8_000L, 16_000L, 30_000L, 30_000L)
        expectedDelays.forEachIndexed { index, expectedDelay ->
            synchronizer.drainOnce()
            testScheduler.advanceUntilIdle()
            assertEquals(index + 1, datasource.favoriteCalls)
            assertEquals(expectedDelays.take(index + 1), delays)

            // The persisted next-attempt gate prevents a second request before virtual time advances.
            synchronizer.drainOnce()
            assertEquals(index + 1, datasource.favoriteCalls)
            now += expectedDelay
        }

        datasource.favoriteFailure = null
        synchronizer.drainOnce()
        assertEquals(expectedDelays.size + 1, datasource.favoriteCalls)
        assertEquals(0L, fixture.pendingOperationStore.countByBucket("server-1", "user-1", "series-1"))
    }

    @Test
    fun pendingOnlyFavoriteTimestampDoesNotRewriteResourceFreshness() = runTest {
        var now = 1_000L
        val ref = MediaRef(serverId, MediaId("series-1"))
        val datasource = CountingMediaDatasource(detailResult = fullDetail().copy(isFavorite = false))
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            clock = { now },
            cacheMaxAgeMs = 5_000L,
        )
        assertSuccess(fixture.repository.details(ref))
        fixture.driver.execute(null, "DELETE FROM CachedMediaUserState WHERE media_id = 'series-1'", 0, null)
        now = 2_000L
        assertSuccess(fixture.repository.setFavorite(ref, favorite = true))

        val effective = fixture.cache.cachedMediaUserStateQueries
            .selectEffectiveUserStates(serverId.value, userId.value, listOf(ref.mediaId.value))
            .executeAsOne()
        assertEquals(1L, effective.is_favorite)
        assertEquals(2_000L, effective.cached_at_epoch_ms)

        now = 2_500L
        val resource = fixture.repository.observeDetails(ref).first()
        assertTrue(
            assertNotNull(resource.lastLoadedAt).toEpochMilliseconds() != effective.cached_at_epoch_ms,
            "Resource.lastLoadedAt must not reuse the pending enqueue timestamp",
        )
    }

    @Test
    fun synchronizerStartIsIdempotentAndDoesNotMultiplyNetworkRequests() = runTest {
        val ref = MediaRef(serverId, MediaId("series-1"))
        val datasource = CountingMediaDatasource(detailResult = fullDetail().copy(isFavorite = false))
        val fixture = fixture(datasource = datasource, withSession = true)
        assertSuccess(fixture.repository.details(ref))
        assertSuccess(fixture.repository.setFavorite(ref, favorite = true))

        val syncScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val synchronizer = PendingOperationSynchronizer(
            store = fixture.pendingOperationStore,
            datasource = datasource,
            settingsStore = fixture.settingsStore,
            tokenStore = fixture.tokenStore,
            networkMonitor = ControlledNetworkMonitor(online = true),
            scope = syncScope,
            clock = { 2_000L },
            backoffDelay = { _ -> },
        )
        val first = synchronizer.start()
        val second = synchronizer.start()
        assertSame(first, second)
        testScheduler.advanceUntilIdle()

        assertEquals(1, datasource.favoriteCalls)
        assertEquals(0L, fixture.pendingOperationStore.countByBucket("server-1", "user-1", "series-1"))
        synchronizer.stop()
        syncScope.cancel()
    }

    @Test
    fun repositoryFavoriteWriteProtectsRowsFromReferenceSafeGc() = runTest {
        val ref = MediaRef(serverId, MediaId("media-gc"))
        val fixture = fixture(
            datasource = CountingMediaDatasource(
                browseItems = listOf(mediaItem(ref.mediaId.value, "GC protected").copy(isFavorite = false)),
            ),
            withSession = true,
        )
        assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId)))
        assertSuccess(fixture.repository.setFavorite(ref, favorite = true))
        fixture.driver.execute(null, "DELETE FROM CachedQueryResult", 0, null)

        fixture.cache.cachedMediaItemQueries.deleteUnreferencedByScopeWithPendingOperations("server-1", "user-1")
        fixture.cache.cachedMediaItemContributionQueries
            .deleteUnreferencedByScopeWithPendingOperations("server-1", "user-1")
        fixture.cache.cachedMediaUserStateQueries
            .deleteUnreferencedByScopeWithPendingOperations("server-1", "user-1")

        assertEquals(1, fixture.cache.cachedMediaItemQueries.selectByIds("server-1", "user-1", listOf("media-gc"))
            .executeAsList().size)
        assertEquals(1, fixture.cache.cachedMediaItemContributionQueries
            .selectByMediaIds("server-1", "user-1", listOf("media-gc")).executeAsList().size)
        assertEquals(1, fixture.cache.cachedMediaUserStateQueries
            .selectByMediaIds("server-1", "user-1", listOf("media-gc")).executeAsList().size)
    }

    @Test
    fun detailWritePreservesEstablishedWatchedStateWhenTheResponseDoesNotProvideOne() = runTest {
        val ref = MediaRef(serverId, MediaId("series-1"))
        val datasource = CountingMediaDatasource(
            detailResult = fullDetail().copy(watchedState = null),
        )
        val fixture = fixture(datasource = datasource, withSession = true)
        fixture.cache.cachedMediaUserStateQueries.insertOrReplace(
            server_id = serverId.value,
            user_id = userId.value,
            media_id = ref.mediaId.value,
            watched_status = WatchStatus.InProgress.name,
            playback_position_ms = 30.seconds.inWholeMilliseconds,
            playback_duration_ms = 45.seconds.inWholeMilliseconds,
            last_played_epoch_ms = 1_700_000_500_000L,
            is_favorite = 0L,
            unplayed_item_count = 7L,
            cached_at_epoch_ms = 1L,
        )

        assertSuccess(fixture.repository.details(ref))

        val stored = fixture.cache.cachedMediaUserStateQueries
            .selectByMediaIds(serverId.value, userId.value, listOf(ref.mediaId.value))
            .executeAsOne()
        assertEquals(WatchStatus.InProgress.name, stored.watched_status)
        assertEquals(30.seconds.inWholeMilliseconds, stored.playback_position_ms)
        assertEquals(45.seconds.inWholeMilliseconds, stored.playback_duration_ms)
        assertEquals(1_700_000_500_000L, stored.last_played_epoch_ms)
        assertEquals(7L, stored.unplayed_item_count)
        assertEquals(1L, stored.is_favorite, "详情响应提供的收藏真值仍应替换旧值")
    }

    @Test
    fun seasonDetailClearsAnOlderUnplayedCountWhenTheLatestValueIsUnknown() = runTest {
        val detail = fullDetail().let { current ->
            current.copy(seasons = current.seasons.map { it.copy(unplayedItemCount = null) })
        }
        val fixture = fixture(
            datasource = CountingMediaDatasource(detailResult = detail),
            withSession = true,
        )
        fixture.cache.cachedMediaUserStateQueries.insertOrReplace(
            server_id = serverId.value,
            user_id = userId.value,
            media_id = "season-1",
            watched_status = null,
            playback_position_ms = null,
            playback_duration_ms = null,
            last_played_epoch_ms = null,
            is_favorite = 0L,
            unplayed_item_count = 7L,
            cached_at_epoch_ms = 1L,
        )

        assertSuccess(fixture.repository.details(MediaRef(serverId, MediaId("series-1"))))

        assertEquals(
            null,
            fixture.driver.singleLong(
                "SELECT unplayed_item_count FROM CachedMediaUserState WHERE media_id = 'season-1'",
            ),
        )
    }

    @Test
    fun olderListRefreshBackfillsNullFavoriteFromCompleteProgressWithoutRollingBackNewerProgress() = runTest {
        val now = 200L
        val ref = MediaRef(serverId, MediaId("media-backfill-list"))
        val datasource = CountingMediaDatasource(
            browseItems = listOf(mediaItem(ref.mediaId.value, "Backfill List").copy(isFavorite = true)),
        )
        val fixture = fixture(datasource = datasource, withSession = true, clock = { now })

        val pending = fixture.pendingOperationStore.enqueueProgress(
            PlaybackProgressReport(
                serverId = serverId,
                userId = userId,
                mediaId = ref.mediaId,
                position = 45.seconds,
                duration = 120.seconds,
            ),
            lastPlayedEpochMs = 1_700_000_000_000L,
        )
        fixture.pendingOperationStore.markInFlight(pending.id)
        assertTrue(
            fixture.pendingOperationStore.completeProgress(
                id = pending.id,
                positionMs = 45_000L,
                durationMs = 120_000L,
                lastPlayedEpochMs = 1_700_000_000_000L,
                responseReceivedAtEpochMs = 500L,
            ),
        )
        assertNull(
            fixture.cache.cachedMediaUserStateQueries
                .selectByMediaIds(serverId.value, userId.value, listOf(ref.mediaId.value))
                .executeAsOne()
                .is_favorite,
        )

        // Older list refresh (now = 200L < 500L): must backfill null is_favorite without
        // overwriting newer progress or rolling back cached_at_epoch_ms.
        val refreshed = assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId, cachePolicy = CachePolicy.ForceRefresh)))
        val item = refreshed.single()
        assertTrue(item.isFavorite)
        val watched = assertNotNull(item.watchedState)
        assertEquals(WatchStatus.InProgress, watched.status)
        assertEquals(45_000L, watched.position?.position?.inWholeMilliseconds)
        assertEquals(120_000L, watched.position?.duration?.inWholeMilliseconds)
        assertEquals(1_700_000_000_000L, watched.lastPlayedDate?.toEpochMilliseconds())

        val stored = fixture.cache.cachedMediaUserStateQueries
            .selectByMediaIds(serverId.value, userId.value, listOf(ref.mediaId.value))
            .executeAsOne()
        assertEquals(1L, stored.is_favorite)
        assertEquals(500L, stored.cached_at_epoch_ms)
        assertNull(stored.watched_status)
        assertEquals(45_000L, stored.playback_position_ms)

        // Cache-only read must succeed (not CacheRead.Corrupt).
        val cached = assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId, cachePolicy = CachePolicy.CacheOnly)))
        assertEquals(1, cached.size)
        assertTrue(cached.single().isFavorite)
        assertEquals(WatchStatus.InProgress, cached.single().watchedState?.status)
    }

    @Test
    fun olderListRefreshDoesNotOverwriteNewerConfirmedFavoriteAndRespectsPendingFavoriteOverlay() = runTest {
        val now = 200L
        val ref = MediaRef(serverId, MediaId("media-preserve-fav"))
        val datasource = CountingMediaDatasource(
            browseItems = listOf(mediaItem(ref.mediaId.value, "Preserve Fav").copy(isFavorite = false)),
        )
        val fixture = fixture(datasource = datasource, withSession = true, clock = { now })

        val favOp = fixture.pendingOperationStore.enqueue(
            PendingOperationInput(
                serverId = serverId.value,
                userId = userId.value,
                entityId = ref.mediaId.value,
                kind = PendingOperationKind.SetFavorite,
                payload = "true",
            ),
        )
        fixture.pendingOperationStore.markInFlight(favOp.id)
        assertTrue(fixture.pendingOperationStore.completeFavorite(favOp.id, favorite = true, responseReceivedAtEpochMs = 500L))

        val refreshed = assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId, cachePolicy = CachePolicy.ForceRefresh)))
        assertTrue(refreshed.single().isFavorite, "older refresh must not roll back newer confirmed favorite")
        val stored = fixture.cache.cachedMediaUserStateQueries
            .selectByMediaIds(serverId.value, userId.value, listOf(ref.mediaId.value))
            .executeAsOne()
        assertEquals(1L, stored.is_favorite)
        assertEquals(500L, stored.cached_at_epoch_ms)

        // Now test pending SetFavorite overlay when an older refresh backfills a null is_favorite.
        val refPending = MediaRef(serverId, MediaId("media-backfill-pending-fav"))
        datasource.browseItems = listOf(mediaItem(refPending.mediaId.value, "Pending Fav").copy(isFavorite = false))
        val watchedOp = fixture.pendingOperationStore.enqueue(
            PendingOperationInput(
                serverId = serverId.value,
                userId = userId.value,
                entityId = refPending.mediaId.value,
                kind = PendingOperationKind.SetWatched,
                payload = WatchStatus.Watched.name,
            ),
        )
        fixture.pendingOperationStore.markInFlight(watchedOp.id)
        assertTrue(fixture.pendingOperationStore.completeWatched(watchedOp.id, WatchStatus.Watched, responseReceivedAtEpochMs = 500L))
        fixture.pendingOperationStore.enqueue(
            PendingOperationInput(
                serverId = serverId.value,
                userId = userId.value,
                entityId = refPending.mediaId.value,
                kind = PendingOperationKind.SetFavorite,
                payload = "true",
            ),
        )

        val pendingRefreshed = assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId, cachePolicy = CachePolicy.ForceRefresh)))
        assertTrue(pendingRefreshed.single().isFavorite, "pending SetFavorite must still overlay backfilled is_favorite on read")
        val storedPending = fixture.cache.cachedMediaUserStateQueries
            .selectByMediaIds(serverId.value, userId.value, listOf(refPending.mediaId.value))
            .executeAsOne()
        assertEquals(0L, storedPending.is_favorite)
        assertEquals(500L, storedPending.cached_at_epoch_ms)
    }

    @Test
    fun olderDetailRefreshBackfillsNullFavoriteFromCompleteWatchedWithoutRollingBackNewerConfirmation() = runTest {
        val now = 200L
        val ref = MediaRef(serverId, MediaId("series-1"))
        val datasource = CountingMediaDatasource(
            detailResult = fullDetail().copy(isFavorite = true, watchedState = null),
        )
        val fixture = fixture(datasource = datasource, withSession = true, clock = { now })

        val watchedOp = fixture.pendingOperationStore.enqueue(
            PendingOperationInput(
                serverId = serverId.value,
                userId = userId.value,
                entityId = ref.mediaId.value,
                kind = PendingOperationKind.SetWatched,
                payload = WatchStatus.Watched.name,
            ),
        )
        fixture.pendingOperationStore.markInFlight(watchedOp.id)
        assertTrue(fixture.pendingOperationStore.completeWatched(watchedOp.id, WatchStatus.Watched, responseReceivedAtEpochMs = 500L))
        assertNull(
            fixture.cache.cachedMediaUserStateQueries
                .selectByMediaIds(serverId.value, userId.value, listOf(ref.mediaId.value))
                .executeAsOne()
                .is_favorite,
        )

        assertSuccess(fixture.repository.details(ref))

        val stored = fixture.cache.cachedMediaUserStateQueries
            .selectByMediaIds(serverId.value, userId.value, listOf(ref.mediaId.value))
            .executeAsOne()
        assertEquals(1L, stored.is_favorite)
        assertEquals(WatchStatus.Watched.name, stored.watched_status)
        assertEquals(500L, stored.cached_at_epoch_ms)

        val cachedDetail = assertSuccess(fixture.repository.cachedDetail(ref))
        assertTrue(cachedDetail.isFavorite)
        assertEquals(WatchStatus.Watched, cachedDetail.watchedState?.status)
    }

    @Test
    fun nullWatchedStatusReconciledZeroPositionStaysUnknownWhilePositiveProgressStillResumes() = runTest {
        val baseDetail = fullDetail()
        val seriesDetail = baseDetail.copy(
            watchedState = WatchedState(serverId, userId, baseDetail.ref.mediaId, WatchStatus.Unwatched),
            isFavorite = true,
            episodes = baseDetail.episodes.mapIndexed { index, episode ->
                if (index == 0) {
                    episode.copy(
                        watchedState = WatchedState(
                            serverId = serverId,
                            userId = userId,
                            mediaId = episode.id,
                            status = WatchStatus.InProgress,
                            position = PlaybackPosition(30.seconds, 90.seconds),
                        ),
                    )
                } else {
                    episode.copy(
                        watchedState = WatchedState(serverId, userId, episode.id, WatchStatus.Unwatched),
                    )
                }
            },
        )
        val reconciledMovie = mediaItem("reconciled-zero-movie", "Reconciled zero movie").copy(
            isFavorite = true,
            watchedState = WatchedState(
                serverId = serverId,
                userId = userId,
                mediaId = MediaId("reconciled-zero-movie"),
                status = WatchStatus.InProgress,
                position = PlaybackPosition(30.seconds, 90.seconds),
            ),
        )
        val progressMovie = mediaItem("progress-null-status-movie", "Progress null status movie").copy(
            isFavorite = false,
            watchedState = null,
        )
        val datasource = CountingMediaDatasource(
            browseItems = listOf(reconciledMovie, progressMovie),
            detailResult = seriesDetail,
        )
        val fixture = fixture(datasource = datasource, withSession = true, clock = { 1_000L })
        assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId)))
        assertSuccess(fixture.repository.details(seriesDetail.ref))
        fixture.cache.cachedMediaLibraryMembershipQueries.insertOrIgnore(
            serverId.value, userId.value, reconciledMovie.ref.mediaId.value,
        )
        fixture.cache.cachedMediaLibraryMembershipQueries.insertOrIgnore(
            serverId.value, userId.value, progressMovie.ref.mediaId.value,
        )
        fixture.cache.cachedMediaSyncWatermarkQueries.upsert(serverId.value, userId.value, 1_000L, 1_000L)

        // Simulate #45 reconciliation output: (watched_status = NULL, position = 0, duration = 90000, last_played = 1).
        val firstEpisodeId = seriesDetail.episodes.first().id
        for (mediaId in listOf(reconciledMovie.ref.mediaId.value, firstEpisodeId.value)) {
            fixture.driver.execute(
                null,
                "UPDATE CachedMediaUserState SET watched_status = NULL, playback_position_ms = 0, playback_duration_ms = 90000, last_played_epoch_ms = 1, is_favorite = 1 WHERE media_id = '$mediaId'",
                0,
                null,
            )
        }
        // Enqueue positive SetProgress on a row whose watched_status is NULL.
        val progressOp = fixture.pendingOperationStore.enqueueProgress(
            PlaybackProgressReport(
                serverId = serverId,
                userId = userId,
                mediaId = progressMovie.ref.mediaId,
                position = 45.seconds,
                duration = 90.seconds,
            ),
            lastPlayedEpochMs = 1_500L,
        )

        // Reconciled (NULL, 0, 90000, 1) row must stay unknown (watchedState == null) and not enter Continue Watching,
        // and season unplayedItemCount must fall back to the server value instead of treating the episode as Unwatched.
        val reconciledSummary = assertSuccess(fixture.repository.cachedSummary(reconciledMovie.ref))
        assertNull(reconciledSummary.watchedState)
        assertTrue(reconciledSummary.isFavorite)
        val cachedDetail = assertSuccess(fixture.repository.cachedDetail(seriesDetail.ref))
        assertNull(cachedDetail.episodes.first().watchedState)
        assertEquals(2, cachedDetail.seasons.single().unplayedItemCount)

        // Positive progress with null watched_status is still resumable and displayable in Pending, InFlight, and confirmed states.
        val historyPending = assertSuccess(fixture.repository.watchHistoryOnce(MediaQuery(serverId, cachePolicy = CachePolicy.CacheOnly)))
        assertEquals(listOf(progressMovie.ref), historyPending.map { it.ref })
        assertEquals(WatchStatus.InProgress, historyPending.single().watchedState?.status)
        assertEquals(45.seconds, historyPending.single().watchedState?.position?.position)

        fixture.pendingOperationStore.markInFlight(progressOp.id)
        val historyInFlight = assertSuccess(fixture.repository.watchHistoryOnce(MediaQuery(serverId, cachePolicy = CachePolicy.CacheOnly)))
        assertEquals(listOf(progressMovie.ref), historyInFlight.map { it.ref })

        assertTrue(
            fixture.pendingOperationStore.completeProgress(
                id = progressOp.id,
                positionMs = 45_000L,
                durationMs = 90_000L,
                lastPlayedEpochMs = 1_500L,
                responseReceivedAtEpochMs = 2_000L,
            ),
        )
        assertNull(
            fixture.driver.singleString("SELECT watched_status FROM CachedMediaUserState WHERE media_id = '${progressMovie.ref.mediaId.value}'"),
            "completeProgress must not write back a fabricated watched_status",
        )
        val historyConfirmed = assertSuccess(fixture.repository.watchHistoryOnce(MediaQuery(serverId, cachePolicy = CachePolicy.CacheOnly)))
        assertEquals(listOf(progressMovie.ref), historyConfirmed.map { it.ref })
        assertEquals(WatchStatus.InProgress, historyConfirmed.single().watchedState?.status)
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

        fixture.sqlCacheLifecycle.invalidateServer(serverId)

        assertIs<DomainError.NotFound>(assertFailure(fixture.repository.cachedDetail(ref)))
    }

    // endregion

    // region ADR-0059 人物详情缓存

    @Test
    fun personDetailsFlowEmitsNeverLoadedThenCachedPersonAfterWrite() = runTest {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val expected = fullPersonDetail().copy(movies = emptyList(), series = emptyList())
        val base = CountingMediaDatasource(personDetailResult = expected)
        val datasource = object : MediaDatasource by base {
            override suspend fun personDetails(
                session: DatasourceAuthSession,
                ref: PersonRef,
            ): DatasourceResult<PersonDetail> {
                entered.complete(Unit)
                release.await()
                return DatasourceResult.Success(expected)
            }
        }
        val fixture = fixture(datasource = datasource, withSession = true, clock = { 3_000L })
        val emissions = mutableListOf<Resource<PersonDetail>>()

        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observePersonDetails(expected.ref).collect { emissions += it }
        }
        testScheduler.runCurrent()

        assertTrue(entered.isCompleted)
        val neverLoaded = emissions.first()
        assertEquals(null, neverLoaded.value)
        assertEquals(Resource.Origin.None, neverLoaded.origin)
        assertEquals(null, neverLoaded.lastLoadedAt)
        assertTrue(neverLoaded.isRevalidating)

        release.complete(Unit)
        testScheduler.advanceUntilIdle()

        val loaded = emissions.last()
        assertEquals(expected, loaded.value)
        assertEquals(Resource.Origin.Cache, loaded.origin)
        assertEquals(Instant.fromEpochMilliseconds(3_000L), loaded.lastLoadedAt)
        assertFalse(loaded.isRevalidating)
        assertEquals(null, loaded.lastFailure)
    }

    @Test
    fun personDetailsFlowKeepsCachedContentWhenRealtimeLoadFails() = runTest {
        val expected = fullPersonDetail()
        var fail = false
        val base = CountingMediaDatasource(personDetailResult = expected)
        val datasource = object : MediaDatasource by base {
            override suspend fun personDetails(
                session: DatasourceAuthSession,
                ref: PersonRef,
            ): DatasourceResult<PersonDetail> = if (fail) {
                DatasourceResult.Failure(DatasourceError.NetworkFailure("offline"))
            } else {
                DatasourceResult.Success(expected)
            }
        }
        val fixture = fixture(datasource = datasource, withSession = true)
        assertSuccess(fixture.repository.personDetails(expected.ref))
        fail = true

        val failed = fixture.repository.observePersonDetails(expected.ref).first { it.lastFailure != null }

        assertEquals(expected, failed.value)
        assertEquals(Resource.Origin.Cache, failed.origin)
        assertFalse(failed.isRevalidating)
        assertIs<DomainError.NetworkFailure>(failed.lastFailure)
    }

    @Test
    fun personDetailsFlowPreservesPendingAndInFlightOverlaysAndStaysLiveAfterRefresh() = runTest {
        val initial = fullPersonDetail()
        val refreshed = initial.copy(
            overview = "Updated person biography",
            movies = initial.movies.map { it.copy(isFavorite = false) },
            series = initial.series.map {
                it.copy(
                    watchedState = it.watchedState?.copy(status = WatchStatus.Unwatched, position = null),
                    isFavorite = false,
                )
            },
        )
        var serverPerson = initial
        val base = CountingMediaDatasource(personDetailResult = initial)
        val datasource = object : MediaDatasource by base {
            override suspend fun personDetails(
                session: DatasourceAuthSession,
                ref: PersonRef,
            ): DatasourceResult<PersonDetail> = DatasourceResult.Success(serverPerson)
        }
        val fixture = fixture(datasource = datasource, withSession = true, clock = { 3_000L })
        assertSuccess(fixture.repository.personDetails(initial.ref))

        val movieId = initial.movies.first().ref.mediaId.value
        val seriesId = initial.series.first().ref.mediaId.value
        fixture.pendingOperationStore.enqueue(
            PendingOperationInput(
                serverId = serverId.value,
                userId = userId.value,
                entityId = movieId,
                kind = PendingOperationKind.SetFavorite,
                payload = "true",
            ),
        )
        val watchedOp = fixture.pendingOperationStore.enqueue(
            PendingOperationInput(
                serverId = serverId.value,
                userId = userId.value,
                entityId = seriesId,
                kind = PendingOperationKind.SetWatched,
                payload = WatchStatus.Watched.name,
            ),
        )
        fixture.pendingOperationStore.markInFlight(watchedOp.id)

        serverPerson = refreshed
        val emissions = mutableListOf<Resource<PersonDetail>>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observePersonDetails(initial.ref).collect { emissions += it }
        }
        testScheduler.advanceUntilIdle()

        val serverEmission = emissions.firstOrNull { it.origin == Resource.Origin.Server }
        assertNotNull(serverEmission)
        assertFalse(serverEmission.isRevalidating)
        assertEquals("Updated person biography", serverEmission.value?.overview)
        assertEquals(true, serverEmission.value?.movies?.first()?.isFavorite)
        assertEquals(WatchStatus.Watched, serverEmission.value?.series?.first()?.watchedState?.status)
        assertTrue(
            emissions.mapNotNull { it.value }.all { it.movies.first().isFavorite },
            "Pending favorite overlay on person works must never revert during refresh",
        )

        val idle = emissions.last()
        assertEquals(Resource.Origin.Cache, idle.origin)
        assertEquals(Instant.fromEpochMilliseconds(3_001L), idle.lastLoadedAt)
        assertFalse(idle.isRevalidating)
        assertEquals(true, idle.value?.movies?.first()?.isFavorite)

        fixture.pendingOperationStore.enqueue(
            PendingOperationInput(
                serverId = serverId.value,
                userId = userId.value,
                entityId = movieId,
                kind = PendingOperationKind.SetFavorite,
                payload = "false",
            ),
        )
        testScheduler.advanceUntilIdle()

        assertEquals(false, emissions.last().value?.movies?.first()?.isFavorite)
        job.cancel()
    }

    @Test
    fun personDetailsFlowCompletesRevalidationWhenNewerCachedUserStateIsPreserved() = runTest {
        val basePerson = fullPersonDetail()
        val newerLocal = basePerson.copy(
            overview = "Initial person overview",
            movies = basePerson.movies.map { it.copy(isFavorite = true) },
        )
        val staleServer = newerLocal.copy(
            overview = "Stale server person overview",
            movies = newerLocal.movies.map { it.copy(isFavorite = false) },
        )
        var now = 5_000L
        var serverPerson = newerLocal
        val base = CountingMediaDatasource(personDetailResult = newerLocal)
        val datasource = object : MediaDatasource by base {
            override suspend fun personDetails(
                session: DatasourceAuthSession,
                ref: PersonRef,
            ): DatasourceResult<PersonDetail> = DatasourceResult.Success(serverPerson)
        }
        val fixture = fixture(datasource = datasource, withSession = true, clock = { now })
        assertSuccess(fixture.repository.personDetails(newerLocal.ref))

        now = 1_000L
        serverPerson = staleServer
        val emissions = mutableListOf<Resource<PersonDetail>>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observePersonDetails(newerLocal.ref).collect { emissions += it }
        }
        testScheduler.advanceUntilIdle()

        val serverEmission = emissions.firstOrNull { it.origin == Resource.Origin.Server }
        assertNotNull(serverEmission)
        assertEquals("Stale server person overview", serverEmission.value?.overview)
        assertEquals(true, serverEmission.value?.movies?.first()?.isFavorite)

        val idle = emissions.last()
        assertEquals(Resource.Origin.Cache, idle.origin)
        assertFalse(idle.isRevalidating)
        assertEquals("Stale server person overview", idle.value?.overview)
        assertEquals(true, idle.value?.movies?.first()?.isFavorite)

        fixture.pendingOperationStore.enqueue(
            PendingOperationInput(
                serverId = serverId.value,
                userId = userId.value,
                entityId = newerLocal.movies.first().ref.mediaId.value,
                kind = PendingOperationKind.SetFavorite,
                payload = "false",
            ),
        )
        testScheduler.advanceUntilIdle()

        assertEquals(false, emissions.last().value?.movies?.first()?.isFavorite)
        job.cancel()
    }

    @Test
    fun personDetailsFlowHandlesCacheWriteFailureWithOverlayWithoutStallingLaterUpdates() = runTest {
        val basePerson = fullPersonDetail()
        val initial = basePerson.copy(
            name = "Cached Actor",
            overview = "Cached bio",
            movies = basePerson.movies.map { it.copy(title = "Cached Movie", isFavorite = false) },
            series = basePerson.series.map { it.copy(title = "Cached Show") },
        )
        val refreshed = initial.copy(
            name = "Refreshed Actor",
            overview = "Refreshed bio despite write failure",
            movies = initial.movies.map { it.copy(title = "Refreshed Movie") },
            series = initial.series.map { it.copy(title = "Refreshed Show") },
        )
        val laterPersisted = initial.copy(
            name = "Persisted Actor",
            overview = "Persisted new bio",
            movies = initial.movies.map { it.copy(title = "Persisted Movie") },
            series = initial.series.map { it.copy(title = "Persisted Show") },
        )
        var now = 1_000L
        var failPersonWrite = false
        var serverPerson = initial
        val recorder = SqlStatementRecorder(onExecute = { sql ->
            if (failPersonWrite && sql.contains("INSERT OR REPLACE INTO CachedPersonDetail")) {
                error("Simulated person detail cache write failure")
            }
        })
        val base = CountingMediaDatasource(personDetailResult = initial)
        val datasource = object : MediaDatasource by base {
            override suspend fun personDetails(
                session: DatasourceAuthSession,
                ref: PersonRef,
            ): DatasourceResult<PersonDetail> = DatasourceResult.Success(serverPerson)
        }
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            clock = { now },
            statementRecorder = recorder,
        )
        assertSuccess(fixture.repository.personDetails(initial.ref))
        val movieId = initial.movies.first().ref.mediaId.value
        fixture.pendingOperationStore.enqueue(
            PendingOperationInput(
                serverId = serverId.value,
                userId = userId.value,
                entityId = movieId,
                kind = PendingOperationKind.SetFavorite,
                payload = "true",
            ),
        )

        failPersonWrite = true
        now = 2_000L
        serverPerson = refreshed
        val emissions = mutableListOf<Resource<PersonDetail>>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observePersonDetails(initial.ref).collect { emissions += it }
        }
        testScheduler.advanceUntilIdle()

        val serverEmission = emissions.firstOrNull { it.origin == Resource.Origin.Server }
        assertNotNull(serverEmission)
        assertEquals("Refreshed bio despite write failure", serverEmission.value?.overview)
        assertEquals("Refreshed Actor", serverEmission.value?.name)
        assertEquals("Refreshed Movie", serverEmission.value?.movies?.first()?.title)
        assertEquals("Refreshed Show", serverEmission.value?.series?.first()?.title)
        assertEquals(true, serverEmission.value?.movies?.first()?.isFavorite)
        assertFalse(serverEmission.isRevalidating)
        assertEquals(null, serverEmission.lastFailure)

        val idle = emissions.last()
        assertEquals(Resource.Origin.Cache, idle.origin)
        assertFalse(idle.isRevalidating)
        assertEquals("Refreshed bio despite write failure", idle.value?.overview)
        assertEquals("Refreshed Actor", idle.value?.name)
        assertEquals("Refreshed Movie", idle.value?.movies?.first()?.title)
        assertEquals("Refreshed Show", idle.value?.series?.first()?.title)
        assertEquals(true, idle.value?.movies?.first()?.isFavorite)

        // Mutating favorite alone while old blob is still in SQLite must update favorite
        // WITHOUT rolling back the refreshed bio/structure to the old DB blob.
        now = 2_500L
        fixture.pendingOperationStore.enqueue(
            PendingOperationInput(
                serverId = serverId.value,
                userId = userId.value,
                entityId = movieId,
                kind = PendingOperationKind.SetFavorite,
                payload = "false",
            ),
        )
        testScheduler.advanceUntilIdle()

        val afterFavoriteChange = emissions.last()
        assertEquals(false, afterFavoriteChange.value?.movies?.first()?.isFavorite)
        assertEquals(
            "Refreshed bio despite write failure",
            afterFavoriteChange.value?.overview,
            "Favorite-only update after write failure must not revert refreshed bio to old blob",
        )
        assertEquals("Refreshed Actor", afterFavoriteChange.value?.name)
        assertEquals("Refreshed Movie", afterFavoriteChange.value?.movies?.first()?.title)
        assertEquals("Refreshed Show", afterFavoriteChange.value?.series?.first()?.title)
        assertEquals(null, afterFavoriteChange.lastFailure)
        assertFalse(afterFavoriteChange.isRevalidating)

        // Once a genuinely newer structural snapshot commits to SQLite, it must take over cleanly.
        failPersonWrite = false
        now = 3_000L
        serverPerson = laterPersisted
        assertSuccess(fixture.repository.personDetails(initial.ref))
        testScheduler.advanceUntilIdle()

        val afterNewPersistedSnapshot = emissions.last()
        assertEquals("Persisted new bio", afterNewPersistedSnapshot.value?.overview)
        assertEquals("Persisted Actor", afterNewPersistedSnapshot.value?.name)
        assertEquals("Persisted Movie", afterNewPersistedSnapshot.value?.movies?.first()?.title)
        assertEquals("Persisted Show", afterNewPersistedSnapshot.value?.series?.first()?.title)
        assertEquals(false, afterNewPersistedSnapshot.value?.movies?.first()?.isFavorite)
        assertEquals(null, afterNewPersistedSnapshot.lastFailure)
        assertFalse(afterNewPersistedSnapshot.isRevalidating)
        job.cancel()
    }

    @Test
    fun personDetailsFlowEndsRefreshWithErrorAndRecoversWhenCacheClearedRightAfterCommit() = runTest {
        val initial = fullPersonDetail().copy(
            overview = "Cached bio",
            movies = fullPersonDetail().movies.map { it.copy(isFavorite = false) },
        )
        val refreshed = initial.copy(overview = "Fresh server bio")
        val recovered = initial.copy(overview = "Recovered bio")
        var serverPerson = initial
        var now = 1_000L
        var armedForPostCommitClear = false
        var commitObserved = false
        var clearTriggered = false
        val postCommitCleared = CompletableDeferred<Unit>()
        val refreshEntered = CompletableDeferred<Unit>()
        val refreshRelease = CompletableDeferred<Unit>()
        var triggerPostCommitClear: (() -> Unit)? = null
        val recorder = SqlStatementRecorder(
            onExecute = { sql ->
                if (armedForPostCommitClear && sql.contains("INSERT OR REPLACE INTO CachedPersonDetail")) {
                    commitObserved = true
                }
            },
            onQuery = { sql ->
                if (armedForPostCommitClear && commitObserved && !clearTriggered && sql.contains("FROM CachedPersonDetail")) {
                    clearTriggered = true
                    triggerPostCommitClear?.invoke()
                    postCommitCleared.complete(Unit)
                }
            },
        )
        val base = CountingMediaDatasource(personDetailResult = initial)
        val datasource = object : MediaDatasource by base {
            override suspend fun personDetails(
                session: DatasourceAuthSession,
                ref: PersonRef,
            ): DatasourceResult<PersonDetail> {
                if (armedForPostCommitClear && !refreshEntered.isCompleted) {
                    refreshEntered.complete(Unit)
                    refreshRelease.await()
                }
                return DatasourceResult.Success(serverPerson)
            }
        }
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            clock = { now },
            statementRecorder = recorder,
        )
        assertSuccess(fixture.repository.personDetails(initial.ref))
        val movieId = initial.movies.first().ref.mediaId.value
        fixture.pendingOperationStore.enqueue(
            PendingOperationInput(
                serverId = serverId.value,
                userId = userId.value,
                entityId = movieId,
                kind = PendingOperationKind.SetFavorite,
                payload = "true",
            ),
        )

        triggerPostCommitClear = {
            kotlinx.coroutines.CoroutineScope(EmptyCoroutineContext).launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { fixture.sqlCacheLifecycle.clearAll() }
        }

        armedForPostCommitClear = true
        now = 2_000L
        serverPerson = refreshed
        val emissions = mutableListOf<Resource<PersonDetail>>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observePersonDetails(initial.ref).collect { emissions += it }
        }
        refreshEntered.await()
        refreshRelease.complete(Unit)
        postCommitCleared.await()
        testScheduler.advanceUntilIdle()

        assertTrue(clearTriggered, "Post-commit clear signal must have fired before read-back")
        assertTrue(emissions.none { it.origin == Resource.Origin.Server }, "Cleared read-back must not emit Server success")
        val failed = emissions.last()
        assertFalse(failed.isRevalidating, "Refresh must end instead of hanging when cache is cleared after commit")
        assertEquals("Cached bio", failed.value?.overview)
        assertEquals(true, failed.value?.movies?.first()?.isFavorite)
        assertEquals(Resource.Origin.Cache, failed.origin)
        assertIs<DomainError.NotFound>(failed.lastFailure)

        // Subsequent valid update must recover on the same live subscription.
        armedForPostCommitClear = false
        now = 3_000L
        serverPerson = recovered
        assertSuccess(fixture.repository.personDetails(initial.ref))
        testScheduler.advanceUntilIdle()

        val afterRecovery = emissions.last()
        assertFalse(afterRecovery.isRevalidating)
        assertEquals(null, afterRecovery.lastFailure)
        assertEquals("Recovered bio", afterRecovery.value?.overview)
        assertEquals(true, afterRecovery.value?.movies?.first()?.isFavorite)
        job.cancel()
    }

    @Test
    fun personDetailsFlowEndsRefreshWithErrorAndRecoversWhenPostCommitReadBackIsCorrupt() = runTest {
        val initial = fullPersonDetail().copy(
            overview = "Cached bio",
            movies = fullPersonDetail().movies.map { it.copy(isFavorite = false) },
        )
        val refreshed = initial.copy(overview = "Fresh server bio")
        val recovered = initial.copy(overview = "Recovered bio")
        var serverPerson = initial
        var now = 1_000L
        var armedForCorrupt = false
        var commitObserved = false
        var corruptTriggered = false
        val postCommitCorrupted = CompletableDeferred<Unit>()
        val refreshEntered = CompletableDeferred<Unit>()
        val refreshRelease = CompletableDeferred<Unit>()
        var triggerPostCommitCorrupt: (() -> Unit)? = null
        val recorder = SqlStatementRecorder(
            onExecute = { sql ->
                if (armedForCorrupt && sql.contains("INSERT OR REPLACE INTO CachedPersonDetail")) {
                    commitObserved = true
                }
            },
            onQuery = { sql ->
                if (armedForCorrupt && commitObserved && !corruptTriggered && sql.contains("FROM CachedPersonDetail")) {
                    corruptTriggered = true
                    triggerPostCommitCorrupt?.invoke()
                    postCommitCorrupted.complete(Unit)
                }
            },
        )
        val base = CountingMediaDatasource(personDetailResult = initial)
        val datasource = object : MediaDatasource by base {
            override suspend fun personDetails(
                session: DatasourceAuthSession,
                ref: PersonRef,
            ): DatasourceResult<PersonDetail> {
                if (armedForCorrupt && !refreshEntered.isCompleted) {
                    refreshEntered.complete(Unit)
                    refreshRelease.await()
                }
                return DatasourceResult.Success(serverPerson)
            }
        }
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            clock = { now },
            statementRecorder = recorder,
        )
        assertSuccess(fixture.repository.personDetails(initial.ref))
        val movieId = initial.movies.first().ref.mediaId.value
        fixture.pendingOperationStore.enqueue(
            PendingOperationInput(
                serverId = serverId.value,
                userId = userId.value,
                entityId = movieId,
                kind = PendingOperationKind.SetFavorite,
                payload = "true",
            ),
        )

        triggerPostCommitCorrupt = {
            fixture.driver.execute(
                identifier = null,
                sql = "UPDATE CachedPersonDetail SET payload = '{corrupt' WHERE person_id = '${initial.ref.personId.value}'",
                parameters = 0,
                binders = null,
            )
        }

        armedForCorrupt = true
        now = 2_000L
        serverPerson = refreshed
        val emissions = mutableListOf<Resource<PersonDetail>>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observePersonDetails(initial.ref).collect { emissions += it }
        }
        refreshEntered.await()
        refreshRelease.complete(Unit)
        postCommitCorrupted.await()
        testScheduler.advanceUntilIdle()

        assertTrue(corruptTriggered, "Post-commit corrupt signal must have fired before read-back")
        assertTrue(emissions.none { it.origin == Resource.Origin.Server }, "Corrupt read-back must not emit Server success")
        val failed = emissions.last()
        assertFalse(failed.isRevalidating, "Refresh must end instead of hanging when read-back is Corrupt")
        assertEquals("Cached bio", failed.value?.overview)
        assertEquals(true, failed.value?.movies?.first()?.isFavorite)
        assertEquals(Resource.Origin.Cache, failed.origin)
        assertIs<DomainError.Validation>(failed.lastFailure)

        // Subsequent valid update must recover on the same live subscription.
        armedForCorrupt = false
        now = 3_000L
        serverPerson = recovered
        assertSuccess(fixture.repository.personDetails(initial.ref))
        testScheduler.advanceUntilIdle()

        val afterRecovery = emissions.last()
        assertFalse(afterRecovery.isRevalidating)
        assertEquals(null, afterRecovery.lastFailure)
        assertEquals("Recovered bio", afterRecovery.value?.overview)
        assertEquals(true, afterRecovery.value?.movies?.first()?.isFavorite)
        job.cancel()
    }

    @Test
    fun personDetailsFlowReportsStorageFailureWhenEffectiveUserStateOverlayReadFailsAfterWriteFailure() = runTest {
        val basePerson = fullPersonDetail()
        val initial = basePerson.copy(
            overview = "Cached bio",
            movies = basePerson.movies.map {
                it.copy(
                    isFavorite = false,
                    watchedState = WatchedState(serverId, userId, it.ref.mediaId, WatchStatus.Unwatched),
                )
            },
        )
        val refreshed = initial.copy(overview = "Fresh un-overlaid bio")
        var failPersonWrite = false
        var failOverlayRead = false
        var serverPerson = initial
        val refreshEntered = CompletableDeferred<Unit>()
        val refreshRelease = CompletableDeferred<Unit>()
        val recorder = SqlStatementRecorder(
            onExecute = { sql ->
                if (failPersonWrite && sql.contains("INSERT OR REPLACE INTO CachedPersonDetail")) {
                    failOverlayRead = true
                    error("Simulated person detail cache write failure")
                }
            },
            onQuery = { sql ->
                if (failOverlayRead && sql.contains("FROM CachedMediaUserState") && sql.contains("PendingOperation")) {
                    error("Simulated effective user state read failure")
                }
            },
        )
        val base = CountingMediaDatasource(personDetailResult = initial)
        val datasource = object : MediaDatasource by base {
            override suspend fun personDetails(
                session: DatasourceAuthSession,
                ref: PersonRef,
            ): DatasourceResult<PersonDetail> {
                if (failPersonWrite && !refreshEntered.isCompleted) {
                    refreshEntered.complete(Unit)
                    refreshRelease.await()
                }
                return DatasourceResult.Success(serverPerson)
            }
        }
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            clock = { 4_000L },
            statementRecorder = recorder,
        )
        assertSuccess(fixture.repository.personDetails(initial.ref))
        val movieId = initial.movies.first().ref.mediaId.value
        fixture.pendingOperationStore.enqueue(
            PendingOperationInput(
                serverId = serverId.value,
                userId = userId.value,
                entityId = movieId,
                kind = PendingOperationKind.SetFavorite,
                payload = "true",
            ),
        )
        val watchedOp = fixture.pendingOperationStore.enqueue(
            PendingOperationInput(
                serverId = serverId.value,
                userId = userId.value,
                entityId = movieId,
                kind = PendingOperationKind.SetWatched,
                payload = WatchStatus.Watched.name,
            ),
        )
        fixture.pendingOperationStore.markInFlight(watchedOp.id)

        failPersonWrite = true
        serverPerson = refreshed
        val emissions = mutableListOf<Resource<PersonDetail>>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observePersonDetails(initial.ref).collect { emissions += it }
        }
        refreshEntered.await()
        refreshRelease.complete(Unit)
        testScheduler.advanceUntilIdle()

        assertTrue(
            emissions.none { it.origin == Resource.Origin.Server },
            "Overlay read failure after write failure must not be reported as Origin.Server success",
        )
        val failed = emissions.last()
        assertFalse(failed.isRevalidating)
        assertEquals(Resource.Origin.Cache, failed.origin)
        assertEquals("Cached bio", failed.value?.overview)
        assertEquals(true, failed.value?.movies?.first()?.isFavorite)
        assertEquals(WatchStatus.Watched, failed.value?.movies?.first()?.watchedState?.status)
        assertIs<DomainError.StorageFailure>(failed.lastFailure)

        // Subsequent valid update must recover on the same live subscription.
        failPersonWrite = false
        failOverlayRead = false
        fixture.pendingOperationStore.enqueue(
            PendingOperationInput(
                serverId = serverId.value,
                userId = userId.value,
                entityId = movieId,
                kind = PendingOperationKind.SetFavorite,
                payload = "false",
            ),
        )
        testScheduler.advanceUntilIdle()

        val recovered = emissions.last()
        assertFalse(recovered.isRevalidating)
        assertEquals(null, recovered.lastFailure)
        assertEquals(false, recovered.value?.movies?.first()?.isFavorite)
        job.cancel()
    }

    @Test
    fun personDetailsFlowDeliversUniqueServerTerminalBeforeCacheWhenForwardingIsPausedOnCommit() = runTest {
        val basePerson = fullPersonDetail()
        val initial = basePerson.copy(
            overview = "Cached bio",
            movies = basePerson.movies.map { it.copy(isFavorite = false) },
        )
        val refreshed = initial.copy(overview = "Fresh person bio")
        val movieId = initial.movies.first().ref.mediaId.value
        var serverPerson = initial
        var now = 1_000L
        var pauseOnRefresh = false
        val dispatcher = ControllableTestDispatcher()
        val refreshEntered = CompletableDeferred<Unit>()
        val refreshRelease = CompletableDeferred<Unit>()
        val collectorPaused = CompletableDeferred<Unit>()
        val collectorResume = CompletableDeferred<Unit>()
        val base = CountingMediaDatasource(personDetailResult = initial)
        val datasource = object : MediaDatasource by base {
            override suspend fun personDetails(
                session: DatasourceAuthSession,
                ref: PersonRef,
            ): DatasourceResult<PersonDetail> {
                if (pauseOnRefresh) {
                    refreshEntered.complete(Unit)
                    refreshRelease.await()
                    dispatcher.deferDispatches = true
                }
                return DatasourceResult.Success(serverPerson)
            }
        }
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            clock = { now },
            storageContext = dispatcher,
        )
        assertSuccess(fixture.repository.personDetails(initial.ref))
        fixture.pendingOperationStore.enqueue(
            PendingOperationInput(
                serverId = serverId.value,
                userId = userId.value,
                entityId = movieId,
                kind = PendingOperationKind.SetFavorite,
                payload = "true",
            ),
        )

        pauseOnRefresh = true
        now = 2_000L
        serverPerson = refreshed
        val emissions = mutableListOf<Resource<PersonDetail>>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observePersonDetails(initial.ref).collect { resource ->
                emissions += resource
                if (emissions.size == 1 && resource.isRevalidating) {
                    collectorPaused.complete(Unit)
                    collectorResume.await()
                }
            }
        }
        collectorPaused.await()
        refreshEntered.await()
        refreshRelease.complete(Unit)
        dispatcher.drainLifo()
        collectorResume.complete(Unit)
        dispatcher.resumeAndDrain()
        testScheduler.advanceUntilIdle()

        val serverEmissions = emissions.filter { it.origin == Resource.Origin.Server }
        assertEquals(1, serverEmissions.size, "Exactly one Origin.Server terminal emission must be observed")
        val server = serverEmissions.single()
        assertFalse(server.isRevalidating)
        assertEquals(null, server.lastFailure)
        assertEquals("Fresh person bio", server.value?.overview)
        assertEquals(true, server.value?.movies?.first()?.isFavorite)

        val idle = emissions.last()
        assertEquals(Resource.Origin.Cache, idle.origin)
        assertFalse(idle.isRevalidating)
        assertEquals("Fresh person bio", idle.value?.overview)
        assertEquals(true, idle.value?.movies?.first()?.isFavorite)

        pauseOnRefresh = false
        fixture.pendingOperationStore.enqueue(
            PendingOperationInput(
                serverId = serverId.value,
                userId = userId.value,
                entityId = movieId,
                kind = PendingOperationKind.SetFavorite,
                payload = "false",
            ),
        )
        dispatcher.resumeAndDrain()
        testScheduler.advanceUntilIdle()

        val updated = emissions.last()
        assertEquals(Resource.Origin.Cache, updated.origin)
        assertFalse(updated.isRevalidating)
        assertEquals(false, updated.value?.movies?.first()?.isFavorite)
        job.cancel()
    }

    @Test
    fun personDetailsFlowDeliversUniqueServerTerminalBeforeCacheWhenForwardingIsPausedOnWriteFailureOverlay() = runTest {
        val basePerson = fullPersonDetail()
        val initial = basePerson.copy(
            overview = "Cached bio",
            movies = basePerson.movies.map { it.copy(isFavorite = false) },
        )
        val refreshed = initial.copy(overview = "Refreshed bio despite write failure")
        val movieId = initial.movies.first().ref.mediaId.value
        var serverPerson = initial
        var failPersonWrite = false
        val dispatcher = ControllableTestDispatcher()
        val refreshEntered = CompletableDeferred<Unit>()
        val refreshRelease = CompletableDeferred<Unit>()
        val collectorPaused = CompletableDeferred<Unit>()
        val collectorResume = CompletableDeferred<Unit>()
        val recorder = SqlStatementRecorder(
            onExecute = { sql ->
                if (failPersonWrite && sql.contains("INSERT OR REPLACE INTO CachedPersonDetail")) {
                    error("Simulated person detail cache write failure")
                }
            },
        )
        val base = CountingMediaDatasource(personDetailResult = initial)
        val datasource = object : MediaDatasource by base {
            override suspend fun personDetails(
                session: DatasourceAuthSession,
                ref: PersonRef,
            ): DatasourceResult<PersonDetail> {
                if (failPersonWrite) {
                    refreshEntered.complete(Unit)
                    refreshRelease.await()
                    dispatcher.deferDispatches = true
                }
                return DatasourceResult.Success(serverPerson)
            }
        }
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            clock = { 2_000L },
            storageContext = dispatcher,
            statementRecorder = recorder,
        )
        assertSuccess(fixture.repository.personDetails(initial.ref))
        fixture.pendingOperationStore.enqueue(
            PendingOperationInput(
                serverId = serverId.value,
                userId = userId.value,
                entityId = movieId,
                kind = PendingOperationKind.SetFavorite,
                payload = "true",
            ),
        )

        failPersonWrite = true
        serverPerson = refreshed
        val emissions = mutableListOf<Resource<PersonDetail>>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observePersonDetails(initial.ref).collect { resource ->
                emissions += resource
                if (emissions.size == 1 && resource.isRevalidating) {
                    collectorPaused.complete(Unit)
                    collectorResume.await()
                }
            }
        }
        collectorPaused.await()
        refreshEntered.await()
        refreshRelease.complete(Unit)
        dispatcher.drainLifo()
        collectorResume.complete(Unit)
        dispatcher.resumeAndDrain()
        testScheduler.advanceUntilIdle()

        val serverEmissions = emissions.filter { it.origin == Resource.Origin.Server }
        assertEquals(1, serverEmissions.size, "Exactly one Origin.Server terminal emission must be observed")
        val server = serverEmissions.single()
        assertFalse(server.isRevalidating)
        assertEquals(null, server.lastFailure)
        assertEquals("Refreshed bio despite write failure", server.value?.overview)
        assertEquals(true, server.value?.movies?.first()?.isFavorite)

        val idle = emissions.last()
        assertEquals(Resource.Origin.Cache, idle.origin)
        assertFalse(idle.isRevalidating)
        assertEquals(true, idle.value?.movies?.first()?.isFavorite)

        failPersonWrite = false
        fixture.pendingOperationStore.enqueue(
            PendingOperationInput(
                serverId = serverId.value,
                userId = userId.value,
                entityId = movieId,
                kind = PendingOperationKind.SetFavorite,
                payload = "false",
            ),
        )
        dispatcher.resumeAndDrain()
        testScheduler.advanceUntilIdle()

        val updated = emissions.last()
        assertEquals(Resource.Origin.Cache, updated.origin)
        assertFalse(updated.isRevalidating)
        assertEquals(false, updated.value?.movies?.first()?.isFavorite)
        job.cancel()
    }

    @Test
    fun personDetailsFlowReportsStorageFailureAndRetainsTrustedContentWhenVerificationReadThrows() = runTest {
        val initial = fullPersonDetail().copy(overview = "Stale bio")
        val refreshed = initial.copy(overview = "Fresh bio")
        val recovered = initial.copy(overview = "Recovered bio")
        var serverPerson = initial
        var now = 1_000L
        var armVerificationFailure = false
        var queriesSinceArmed = 0
        var verificationFailureTriggered = false
        val recorder = SqlStatementRecorder(
            onQuery = { sql ->
                if (armVerificationFailure && sql.contains("FROM CachedPersonDetail")) {
                    queriesSinceArmed += 1
                    if (queriesSinceArmed == 2) {
                        verificationFailureTriggered = true
                        error("Simulated post-confirmation person verification read failure")
                    }
                }
            },
        )
        val base = CountingMediaDatasource(personDetailResult = initial)
        val datasource = object : MediaDatasource by base {
            override suspend fun personDetails(
                session: DatasourceAuthSession,
                ref: PersonRef,
            ): DatasourceResult<PersonDetail> = DatasourceResult.Success(serverPerson)
        }
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            clock = { now },
            statementRecorder = recorder,
        )
        assertSuccess(fixture.repository.personDetails(initial.ref))
        val staleRow = fixture.cache.cachedPersonDetailQueries
            .selectById(serverId.value, userId.value, initial.ref.personId.value)
            .executeAsOne()

        now = 2_000L
        serverPerson = refreshed
        val emissions = mutableListOf<Resource<PersonDetail>>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observePersonDetails(initial.ref).collect { emissions += it }
        }
        testScheduler.advanceUntilIdle()
        assertEquals("Fresh bio", emissions.last().value?.overview)
        assertEquals(Instant.fromEpochMilliseconds(2_000L), emissions.last().lastLoadedAt)

        armVerificationFailure = true
        queriesSinceArmed = 0
        fixture.cache.cachedPersonDetailQueries.insertOrReplace(
            server_id = staleRow.server_id,
            user_id = staleRow.user_id,
            person_id = staleRow.person_id,
            payload_version = staleRow.payload_version,
            payload = staleRow.payload,
            cached_at_epoch_ms = 1_000L,
        )
        testScheduler.advanceUntilIdle()

        assertTrue(verificationFailureTriggered, "Re-verification read must have been invoked and thrown")
        val failed = emissions.last()
        assertFalse(failed.isRevalidating)
        assertEquals(Resource.Origin.Cache, failed.origin)
        assertEquals("Fresh bio", failed.value?.overview, "Must retain trusted content instead of adopting stale snapshot")
        assertEquals(Instant.fromEpochMilliseconds(2_000L), failed.lastLoadedAt)
        assertIs<DomainError.StorageFailure>(failed.lastFailure)

        armVerificationFailure = false
        now = 3_000L
        serverPerson = recovered
        assertSuccess(fixture.repository.personDetails(initial.ref))
        testScheduler.advanceUntilIdle()

        val afterRecovery = emissions.last()
        assertFalse(afterRecovery.isRevalidating)
        assertEquals(null, afterRecovery.lastFailure)
        assertEquals("Recovered bio", afterRecovery.value?.overview)
        assertEquals(Instant.fromEpochMilliseconds(3_000L), afterRecovery.lastLoadedAt)
        job.cancel()
    }

    @Test
    fun personDetailsFlowDoesNotRollBackSameTimestampPendingFavoriteOrProgressDuringPostCommitReadBack() = runTest {
        val basePerson = fullPersonDetail()
        val initial = basePerson.copy(
            overview = "Cached bio",
            movies = basePerson.movies.map {
                it.copy(
                    isFavorite = false,
                    watchedState = WatchedState(serverId, userId, it.ref.mediaId, WatchStatus.Unwatched),
                )
            },
        )
        val refreshed = initial.copy(overview = "Fresh bio")
        val movieRef = initial.movies.first().ref
        var serverPerson = initial
        var now = 1_000L
        var armed = false
        var commitObserved = false
        var effectiveStateQueriesAfterCommit = 0
        var injectedAfterReadBack = false
        var injectSameTimestampMutations: (() -> Unit)? = null
        val refreshEntered = CompletableDeferred<Unit>()
        val refreshRelease = CompletableDeferred<Unit>()
        val recorder = SqlStatementRecorder(
            onExecute = { sql ->
                if (armed && sql.contains("INSERT OR REPLACE INTO CachedPersonDetail")) {
                    commitObserved = true
                }
            },
            afterQuery = { sql ->
                if (armed && commitObserved && !injectedAfterReadBack && sql.contains("FROM CachedMediaUserState") && sql.contains("PendingOperation")) {
                    effectiveStateQueriesAfterCommit += 1
                    if (effectiveStateQueriesAfterCommit == 2) {
                        injectedAfterReadBack = true
                        injectSameTimestampMutations?.invoke()
                    }
                }
            },
        )
        val base = CountingMediaDatasource(personDetailResult = initial)
        val datasource = object : MediaDatasource by base {
            override suspend fun personDetails(
                session: DatasourceAuthSession,
                ref: PersonRef,
            ): DatasourceResult<PersonDetail> {
                if (armed && !refreshEntered.isCompleted) {
                    refreshEntered.complete(Unit)
                    refreshRelease.await()
                }
                return DatasourceResult.Success(serverPerson)
            }
        }
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            clock = { now },
            storageContext = UnconfinedTestDispatcher(testScheduler),
            statementRecorder = recorder,
        )
        assertSuccess(fixture.repository.personDetails(initial.ref))

        injectSameTimestampMutations = {
            kotlinx.coroutines.CoroutineScope(EmptyCoroutineContext).launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                fixture.pendingOperationStore.enqueue(
                    PendingOperationInput(
                        serverId = serverId.value,
                        userId = userId.value,
                        entityId = movieRef.mediaId.value,
                        kind = PendingOperationKind.SetFavorite,
                        payload = "true",
                    ),
                )
                val progressOp = fixture.pendingOperationStore.enqueueProgress(
                    PlaybackProgressReport(
                        serverId = serverId,
                        userId = userId,
                        mediaId = movieRef.mediaId,
                        position = 90.seconds,
                        duration = 1800.seconds,
                    ),
                    lastPlayedEpochMs = 2_000L,
                )
                fixture.pendingOperationStore.markInFlight(progressOp.id)
            }
        }

        armed = true
        now = 2_000L
        serverPerson = refreshed
        val emissions = mutableListOf<Resource<PersonDetail>>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observePersonDetails(initial.ref).collect { emissions += it }
        }
        refreshEntered.await()
        refreshRelease.complete(Unit)
        testScheduler.advanceUntilIdle()

        assertTrue(injectedAfterReadBack, "Same-timestamp local mutations must have been injected around readBack")
        assertEquals(1, emissions.count { it.origin == Resource.Origin.Server })
        val settled = emissions.last()
        assertFalse(settled.isRevalidating)
        assertEquals(null, settled.lastFailure)
        assertEquals("Fresh bio", settled.value?.overview)
        assertEquals(true, settled.value?.movies?.first()?.isFavorite, "Same-timestamp Pending favorite must not be rolled back by readBack")
        assertEquals(
            90_000L,
            settled.value?.movies?.first()?.watchedState?.position?.position?.inWholeMilliseconds,
            "Same-timestamp InFlight progress must not be rolled back by readBack",
        )

        armed = false
        fixture.pendingOperationStore.enqueue(
            PendingOperationInput(
                serverId = serverId.value,
                userId = userId.value,
                entityId = movieRef.mediaId.value,
                kind = PendingOperationKind.SetFavorite,
                payload = "false",
            ),
        )
        testScheduler.advanceUntilIdle()

        assertEquals(false, emissions.last().value?.movies?.first()?.isFavorite)
        job.cancel()
    }

    @Test
    fun personDetailsFlowRetainsContentAndRecoversWhenCacheClearedAfterSuccessfulHandoff() = runTest {
        val initial = fullPersonDetail().copy(
            overview = "Cached bio",
            movies = fullPersonDetail().movies.map { it.copy(isFavorite = false) },
        )
        val refreshed = initial.copy(overview = "Fresh server bio")
        val recovered = initial.copy(overview = "Recovered bio")
        var serverPerson = initial
        var now = 1_000L
        val base = CountingMediaDatasource(personDetailResult = initial)
        val datasource = object : MediaDatasource by base {
            override suspend fun personDetails(
                session: DatasourceAuthSession,
                ref: PersonRef,
            ): DatasourceResult<PersonDetail> = DatasourceResult.Success(serverPerson)
        }
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            clock = { now },
            storageContext = UnconfinedTestDispatcher(testScheduler),
        )
        assertSuccess(fixture.repository.personDetails(initial.ref))

        now = 2_000L
        serverPerson = refreshed
        val emissions = mutableListOf<Resource<PersonDetail>>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observePersonDetails(initial.ref).collect { emissions += it }
        }
        testScheduler.advanceUntilIdle()

        assertTrue(emissions.any { it.origin == Resource.Origin.Server })
        val settled = emissions.last()
        assertEquals(Resource.Origin.Cache, settled.origin)
        assertFalse(settled.isRevalidating)
        assertEquals(null, settled.lastFailure)
        assertEquals("Fresh server bio", settled.value?.overview)

        // Clear cache AFTER full Server -> Cache/Idle handoff.
        fixture.sqlCacheLifecycle.clearAll()
        testScheduler.advanceUntilIdle()

        assertTrue(job.isActive, "Original collector job must stay alive after post-handoff clearAll()")
        val afterClear = emissions.last()
        assertFalse(afterClear.isRevalidating)
        assertIs<DomainError.NotFound>(afterClear.lastFailure)
        assertEquals(Resource.Origin.Cache, afterClear.origin)
        assertEquals("Fresh server bio", afterClear.value?.overview)

        // Writing a new person detail must recover on the SAME collector job and clear the error.
        now = 3_000L
        serverPerson = recovered
        assertSuccess(fixture.repository.personDetails(initial.ref))
        testScheduler.advanceUntilIdle()

        val afterRecovery = emissions.last()
        assertFalse(afterRecovery.isRevalidating)
        assertEquals(null, afterRecovery.lastFailure)
        assertEquals(Resource.Origin.Cache, afterRecovery.origin)
        assertEquals("Recovered bio", afterRecovery.value?.overview)
        job.cancel()
    }

    @Test
    fun personDetailsFlowRetainsContentAndRecoversWhenCacheCorruptedAfterSuccessfulHandoff() = runTest {
        val initial = fullPersonDetail().copy(
            overview = "Cached bio",
            movies = fullPersonDetail().movies.map { it.copy(isFavorite = false) },
        )
        val refreshed = initial.copy(overview = "Fresh server bio")
        val recovered = initial.copy(overview = "Recovered bio")
        var serverPerson = initial
        var now = 1_000L
        val base = CountingMediaDatasource(personDetailResult = initial)
        val datasource = object : MediaDatasource by base {
            override suspend fun personDetails(
                session: DatasourceAuthSession,
                ref: PersonRef,
            ): DatasourceResult<PersonDetail> = DatasourceResult.Success(serverPerson)
        }
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            clock = { now },
            storageContext = UnconfinedTestDispatcher(testScheduler),
        )
        assertSuccess(fixture.repository.personDetails(initial.ref))

        now = 2_000L
        serverPerson = refreshed
        val emissions = mutableListOf<Resource<PersonDetail>>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observePersonDetails(initial.ref).collect { emissions += it }
        }
        testScheduler.advanceUntilIdle()

        assertTrue(emissions.any { it.origin == Resource.Origin.Server })
        assertEquals(Resource.Origin.Cache, emissions.last().origin)
        assertEquals("Fresh server bio", emissions.last().value?.overview)

        // Corrupt cached person row AFTER full Server -> Cache/Idle handoff and notify SQLDelight listeners.
        fixture.driver.execute(
            identifier = null,
            sql = "UPDATE CachedPersonDetail SET payload = '{corrupt' WHERE person_id = '${initial.ref.personId.value}'",
            parameters = 0,
            binders = null,
        )
        fixture.driver.notifyListeners("CachedPersonDetail")
        testScheduler.advanceUntilIdle()

        assertTrue(job.isActive, "Original collector job must stay alive after post-handoff corruption")
        val afterCorrupt = emissions.last()
        assertFalse(afterCorrupt.isRevalidating)
        assertIs<DomainError.Validation>(afterCorrupt.lastFailure)
        assertEquals(Resource.Origin.Cache, afterCorrupt.origin)
        assertEquals("Fresh server bio", afterCorrupt.value?.overview)

        // Writing a new person detail must recover on the SAME collector job and clear the error.
        now = 3_000L
        serverPerson = recovered
        assertSuccess(fixture.repository.personDetails(initial.ref))
        testScheduler.advanceUntilIdle()

        val afterRecovery = emissions.last()
        assertFalse(afterRecovery.isRevalidating)
        assertEquals(null, afterRecovery.lastFailure)
        assertEquals(Resource.Origin.Cache, afterRecovery.origin)
        assertEquals("Recovered bio", afterRecovery.value?.overview)
        job.cancel()
    }

    @Test
    fun personDetailsFlowDoesNotEmitOldAccountPayloadAfterSameServerAccountSwitch() = runTest {
        val initial = fullPersonDetail().copy(
            overview = "User A cached bio",
            movies = fullPersonDetail().movies.map { it.copy(isFavorite = false) },
        )
        val refreshedA = initial.copy(overview = "User A fresh bio")
        val userBPerson = initial.copy(overview = "User B fresh bio")
        var now = 1_000L
        val base = CountingMediaDatasource(personDetailResult = initial)
        val datasource = object : MediaDatasource by base {
            override suspend fun personDetails(
                session: DatasourceAuthSession,
                ref: PersonRef,
            ): DatasourceResult<PersonDetail> = DatasourceResult.Success(
                when (session.user.id.value) {
                    "user-2" -> userBPerson
                    else -> if (now == 1_000L) initial else refreshedA
                },
            )
        }
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            clock = { now },
            storageContext = UnconfinedTestDispatcher(testScheduler),
        )
        assertSuccess(fixture.repository.personDetails(initial.ref))

        now = 2_000L
        val emissionsA = mutableListOf<Resource<PersonDetail>>()
        val jobA = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observePersonDetails(initial.ref).collect { emissionsA += it }
        }
        testScheduler.advanceUntilIdle()

        assertTrue(emissionsA.any { it.origin == Resource.Origin.Server })
        val settled = emissionsA.last()
        assertEquals(Resource.Origin.Cache, settled.origin)
        assertFalse(settled.isRevalidating)
        assertEquals(null, settled.lastFailure)
        assertEquals("User A fresh bio", settled.value?.overview)

        val seen = emissionsA.size
        writeStoredSession(fixture.settingsStore, fixture.tokenStore, userId = "user-2")
        fixture.pendingOperationStore.enqueue(
            PendingOperationInput(
                serverId = serverId.value,
                userId = userId.value,
                entityId = initial.movies.first().ref.mediaId.value,
                kind = PendingOperationKind.SetFavorite,
                payload = "true",
            ),
        )
        testScheduler.advanceUntilIdle()

        val afterSwitch = emissionsA.drop(seen)
        assertTrue(
            afterSwitch.none { it.value != null },
            "Old account subscription must never emit non-null User A payload after switching to User B, got: $afterSwitch",
        )
        assertEquals(null, emissionsA.last().value)

        // User B's own subscription works normally and never sees User A's content.
        now = 3_000L
        val emissionsB = mutableListOf<Resource<PersonDetail>>()
        val jobB = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observePersonDetails(initial.ref).collect { emissionsB += it }
        }
        testScheduler.advanceUntilIdle()

        assertTrue(emissionsB.none { it.value?.overview?.contains("User A") == true })
        assertTrue(emissionsB.any { it.origin == Resource.Origin.Server && it.value?.overview == "User B fresh bio" })
        val settledB = emissionsB.last()
        assertEquals(Resource.Origin.Cache, settledB.origin)
        assertFalse(settledB.isRevalidating)
        assertEquals(null, settledB.lastFailure)
        assertEquals("User B fresh bio", settledB.value?.overview)
        jobA.cancel()
        jobB.cancel()
    }

    @Test
    fun personDetailsFlowHandlesCacheWriteFailureOnFirstOpenWithoutPriorRowAndObservesNewItems() = runTest {
        val basePerson = fullPersonDetail()
        val addedMovie = basePerson.movies.first().copy(
            ref = MediaRef(serverId, MediaId("movie-new-99")),
            title = "Brand New Movie",
            isFavorite = false,
            watchedState = WatchedState(
                serverId = serverId,
                userId = userId,
                mediaId = MediaId("movie-new-99"),
                status = WatchStatus.Unwatched,
            ),
        )
        val refreshed = basePerson.copy(
            name = "Refreshed Actor",
            overview = "Refreshed bio on first open despite write failure",
            movies = basePerson.movies.map { it.copy(title = "Refreshed Movie", isFavorite = false) } + addedMovie,
            series = basePerson.series.map { it.copy(title = "Refreshed Show") },
        )
        val laterPersisted = refreshed.copy(
            name = "Persisted Actor",
            overview = "Persisted new bio",
            movies = refreshed.movies.mapIndexed { idx, m ->
                if (idx == 0) m.copy(title = "Persisted Movie") else m
            },
            series = refreshed.series.map { it.copy(title = "Persisted Show") },
        )
        var now = 2_000L
        var failPersonWrite = true
        var serverPerson = refreshed
        var personDetailCalls = 0
        val recorder = SqlStatementRecorder(onExecute = { sql ->
            if (failPersonWrite && sql.contains("INSERT OR REPLACE INTO CachedPersonDetail")) {
                error("Simulated person detail cache write failure")
            }
        })
        val base = CountingMediaDatasource(personDetailResult = refreshed)
        val datasource = object : MediaDatasource by base {
            override suspend fun personDetails(
                session: DatasourceAuthSession,
                ref: PersonRef,
            ): DatasourceResult<PersonDetail> {
                personDetailCalls += 1
                return DatasourceResult.Success(serverPerson)
            }
        }
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            clock = { now },
            statementRecorder = recorder,
        )
        // Intentionally NO warm personDetails() write — first open with no prior structural row in SQLite.
        val firstMovieId = refreshed.movies.first().ref.mediaId.value
        fixture.pendingOperationStore.enqueue(
            PendingOperationInput(
                serverId = serverId.value,
                userId = userId.value,
                entityId = firstMovieId,
                kind = PendingOperationKind.SetFavorite,
                payload = "true",
            ),
        )

        val emissions = mutableListOf<Resource<PersonDetail>>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observePersonDetails(refreshed.ref).collect { emissions += it }
        }
        testScheduler.advanceUntilIdle()

        val serverEmission = emissions.firstOrNull { it.origin == Resource.Origin.Server }
        assertNotNull(serverEmission)
        assertEquals("Refreshed bio on first open despite write failure", serverEmission.value?.overview)
        assertEquals(true, serverEmission.value?.movies?.first()?.isFavorite)
        assertFalse(serverEmission.isRevalidating)
        assertEquals(null, serverEmission.lastFailure)
        assertEquals(1, personDetailCalls)

        // Mutating favorite on first movie AND favorite/progress on the newly added movie must update reactively.
        now = 2_500L
        fixture.pendingOperationStore.enqueue(
            PendingOperationInput(
                serverId = serverId.value,
                userId = userId.value,
                entityId = firstMovieId,
                kind = PendingOperationKind.SetFavorite,
                payload = "false",
            ),
        )
        fixture.pendingOperationStore.enqueue(
            PendingOperationInput(
                serverId = serverId.value,
                userId = userId.value,
                entityId = addedMovie.ref.mediaId.value,
                kind = PendingOperationKind.SetFavorite,
                payload = "true",
            ),
        )
        fixture.pendingOperationStore.enqueue(
            PendingOperationInput(
                serverId = serverId.value,
                userId = userId.value,
                entityId = addedMovie.ref.mediaId.value,
                kind = PendingOperationKind.SetProgress,
                payload = """{"positionMs":180000,"durationMs":900000,"lastPlayedEpochMs":2500}""",
            ),
        )
        testScheduler.advanceUntilIdle()

        val afterMutations = emissions.last()
        assertEquals(false, afterMutations.value?.movies?.first()?.isFavorite)
        assertEquals("Refreshed bio on first open despite write failure", afterMutations.value?.overview)
        val updatedNewMovie = afterMutations.value?.movies?.firstOrNull { it.ref.mediaId == addedMovie.ref.mediaId }
        assertNotNull(updatedNewMovie)
        assertEquals(true, updatedNewMovie.isFavorite)
        assertEquals(180_000L, updatedNewMovie.watchedState?.position?.position?.inWholeMilliseconds)
        assertEquals(1, personDetailCalls, "Must not issue extra network calls to observe user state updates")
        assertEquals(null, afterMutations.lastFailure)
        assertFalse(afterMutations.isRevalidating)

        // Once a genuinely newer persisted structural snapshot commits to SQLite, it must take over cleanly.
        failPersonWrite = false
        now = 3_000L
        serverPerson = laterPersisted
        assertSuccess(fixture.repository.personDetails(refreshed.ref))
        testScheduler.advanceUntilIdle()

        val afterPersistedTakeover = emissions.last()
        assertEquals("Persisted new bio", afterPersistedTakeover.value?.overview)
        assertEquals("Persisted Actor", afterPersistedTakeover.value?.name)
        assertEquals(false, afterPersistedTakeover.value?.movies?.first()?.isFavorite)
        assertEquals(true, afterPersistedTakeover.value?.movies?.firstOrNull { it.ref.mediaId == addedMovie.ref.mediaId }?.isFavorite)
        assertEquals(null, afterPersistedTakeover.lastFailure)
        assertFalse(afterPersistedTakeover.isRevalidating)
        job.cancel()
    }

    @Test
    fun personDetailsFlowReportsSafeStorageFailureAndRecoversWhenSessionStorageCorrupted() = runTest {
        val initial = fullPersonDetail().copy(
            overview = "Cached bio",
            movies = fullPersonDetail().movies.map { it.copy(isFavorite = false) },
        )
        val refreshed = initial.copy(overview = "Fresh server bio")
        val recovered = initial.copy(overview = "Recovered bio")
        var serverPerson = initial
        var now = 1_000L
        val base = CountingMediaDatasource(personDetailResult = initial)
        val datasource = object : MediaDatasource by base {
            override suspend fun personDetails(
                session: DatasourceAuthSession,
                ref: PersonRef,
            ): DatasourceResult<PersonDetail> = DatasourceResult.Success(serverPerson)
        }
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            clock = { now },
            storageContext = UnconfinedTestDispatcher(testScheduler),
        )
        assertSuccess(fixture.repository.personDetails(initial.ref))

        now = 2_000L
        serverPerson = refreshed
        val emissions = mutableListOf<Resource<PersonDetail>>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observePersonDetails(initial.ref).collect { emissions += it }
        }
        testScheduler.advanceUntilIdle()

        assertTrue(emissions.any { it.origin == Resource.Origin.Server })
        assertEquals("Fresh server bio", emissions.last().value?.overview)

        // Corrupt emby.servers JSON and clear cache.
        fixture.settingsStore.writeString("emby.servers", "{")
        fixture.sqlCacheLifecycle.clearAll()
        testScheduler.advanceUntilIdle()

        assertTrue(job.isActive, "Collector job must stay alive so it can recover after storage repair")
        val afterCorruptSession = emissions.last()
        assertEquals(null, afterCorruptSession.value)
        assertEquals(Resource.Origin.None, afterCorruptSession.origin)
        assertFalse(afterCorruptSession.isRevalidating)
        val storageFailure = assertIs<DomainError.StorageFailure>(afterCorruptSession.lastFailure)
        assertFalse(storageFailure.message.contains("{"), "Error message must not leak raw config JSON")
        assertFalse((storageFailure.cause ?: "").contains("{"), "Error cause must not leak raw config JSON")

        // Repair session storage and write a new person detail; the same subscription must recover cleanly.
        writeStoredSession(fixture.settingsStore, fixture.tokenStore, userId = "user-1")
        now = 3_000L
        serverPerson = recovered
        assertSuccess(fixture.repository.personDetails(initial.ref))
        testScheduler.advanceUntilIdle()

        val afterRecovery = emissions.last()
        assertFalse(afterRecovery.isRevalidating)
        assertEquals(null, afterRecovery.lastFailure)
        assertEquals(Resource.Origin.Cache, afterRecovery.origin)
        assertEquals("Recovered bio", afterRecovery.value?.overview)
        job.cancel()
    }

    @Test
    fun personDetailsFlowDelayedSameTimestampStaleHitDoesNotRollbackOverlaidEmissionsAndAllowsLaterSameTimestampMutation() = runTest {
        val basePerson = fullPersonDetail()
        val movieRef = basePerson.movies.first().ref
        val initial = basePerson.copy(
            overview = "Stale bio",
            movies = basePerson.movies.map {
                it.copy(
                    isFavorite = false,
                    watchedState = WatchedState(
                        serverId = serverId,
                        userId = userId,
                        mediaId = it.ref.mediaId,
                        status = WatchStatus.Unwatched,
                    ),
                )
            },
        )
        val refreshed = initial.copy(overview = "Fresh bio")
        var serverPerson = initial
        var now = 1_000L
        val dispatcher = ControllableTestDispatcher()
        var armed = false
        var commitObserved = false
        var staleHitDeferred = false
        var mutationsInjected = false
        val refreshEntered = CompletableDeferred<Unit>()
        val refreshRelease = CompletableDeferred<Unit>()
        var injectSameTimestampMutations: (() -> Unit)? = null
        val recorder = SqlStatementRecorder(
            onExecute = { sql ->
                if (armed && sql.contains("INSERT OR REPLACE INTO CachedPersonDetail")) {
                    commitObserved = true
                }
            },
            onQuery = { sql ->
                if (armed && commitObserved && staleHitDeferred && !mutationsInjected && sql.contains("FROM CachedPersonDetail")) {
                    mutationsInjected = true
                    injectSameTimestampMutations?.invoke()
                }
            },
            afterQuery = { sql ->
                if (armed && commitObserved && !staleHitDeferred && sql.contains("FROM CachedMediaUserState") && sql.contains("PendingOperation")) {
                    staleHitDeferred = true
                    dispatcher.deferDispatches = true
                }
            },
        )
        val base = CountingMediaDatasource(personDetailResult = initial)
        val datasource = object : MediaDatasource by base {
            override suspend fun personDetails(
                session: DatasourceAuthSession,
                ref: PersonRef,
            ): DatasourceResult<PersonDetail> {
                if (armed && !refreshEntered.isCompleted) {
                    refreshEntered.complete(Unit)
                    refreshRelease.await()
                }
                return DatasourceResult.Success(serverPerson)
            }
        }
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            clock = { now },
            storageContext = dispatcher,
            statementRecorder = recorder,
        )
        assertSuccess(fixture.repository.personDetails(initial.ref))

        injectSameTimestampMutations = {
            kotlinx.coroutines.CoroutineScope(EmptyCoroutineContext).launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                fixture.pendingOperationStore.enqueue(
                    PendingOperationInput(
                        serverId = serverId.value,
                        userId = userId.value,
                        entityId = movieRef.mediaId.value,
                        kind = PendingOperationKind.SetFavorite,
                        payload = "true",
                    ),
                )
                val progressOp = fixture.pendingOperationStore.enqueueProgress(
                    PlaybackProgressReport(
                        serverId = serverId,
                        userId = userId,
                        mediaId = movieRef.mediaId,
                        position = 90.seconds,
                        duration = 1800.seconds,
                    ),
                    lastPlayedEpochMs = 2_000L,
                )
                fixture.pendingOperationStore.markInFlight(progressOp.id)
            }
        }

        armed = true
        now = 2_000L
        serverPerson = refreshed
        val emissions = mutableListOf<Resource<PersonDetail>>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observePersonDetails(initial.ref).collect { emissions += it }
        }
        refreshEntered.await()
        refreshRelease.complete(Unit)
        dispatcher.drainLifoKeepingOldest(1)

        assertTrue(staleHitDeferred, "Pre-mutation same-timestamp Hit must have been assembled and deferred")
        assertTrue(mutationsInjected, "Same-timestamp Pending/InFlight mutations must have been injected before readBack")
        assertEquals(1, emissions.count { it.origin == Resource.Origin.Server })
        assertEquals(true, emissions.last().value?.movies?.first()?.isFavorite)
        assertEquals(90_000L, emissions.last().value?.movies?.first()?.watchedState?.position?.position?.inWholeMilliseconds)

        // Release the delayed stale same-timestamp Hit (isFavorite=false, old progress).
        dispatcher.resumeAndDrain()
        testScheduler.advanceUntilIdle()

        val firstOverlaidIndex = emissions.indexOfFirst {
            it.value?.overview == "Fresh bio" &&
                it.value?.movies?.first()?.isFavorite == true &&
                it.value?.movies?.first()?.watchedState?.position?.position?.inWholeMilliseconds == 90_000L
        }
        assertTrue(firstOverlaidIndex >= 0, "Expected overlaid fresh emission to be observed")
        val sequenceAfterOverlay = emissions.subList(firstOverlaidIndex, emissions.size)
        sequenceAfterOverlay.forEachIndexed { offset, emission ->
            assertEquals("Fresh bio", emission.value?.overview, "Bio regressed at offset $offset")
            assertEquals(true, emission.value?.movies?.first()?.isFavorite, "Delayed same-timestamp Hit rolled back favorite at offset $offset")
            assertEquals(
                90_000L,
                emission.value?.movies?.first()?.watchedState?.position?.position?.inWholeMilliseconds,
                "Delayed same-timestamp Hit rolled back progress at offset $offset",
            )
            assertEquals(null, emission.lastFailure, "Unexpected failure at offset $offset")
        }

        // Legitimate subsequent same-timestamp mutation (un-favorite) must still take effect.
        armed = false
        fixture.pendingOperationStore.enqueue(
            PendingOperationInput(
                serverId = serverId.value,
                userId = userId.value,
                entityId = movieRef.mediaId.value,
                kind = PendingOperationKind.SetFavorite,
                payload = "false",
            ),
        )
        dispatcher.resumeAndDrain()
        testScheduler.advanceUntilIdle()

        val afterUnfavorite = emissions.last()
        assertEquals(false, afterUnfavorite.value?.movies?.first()?.isFavorite)
        assertEquals("Fresh bio", afterUnfavorite.value?.overview)
        assertEquals(90_000L, afterUnfavorite.value?.movies?.first()?.watchedState?.position?.position?.inWholeMilliseconds)
        job.cancel()
    }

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

        fixture.sqlCacheLifecycle.invalidateServer(serverId)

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
        // 本用例的前提就是「服务器什么都没有」，故显式清空库清单（CountingMediaDatasource 的默认
        // 单库是为成员同步按库枚举准备的，不适用于这里）。
        // P7.1：latest 随旧 suspend 读退役，空快照往返的守卫由 libraries/browse/genres 承担（4→3）。
        val datasource = CountingMediaDatasource(libraryItems = emptyList())
        val fixture = fixture(datasource = datasource, withSession = true)

        assertEquals(emptyList(), assertSuccess(fixture.repository.libraries(LibraryQuery(serverId))))
        assertEquals(emptyList(), assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId))))
        assertEquals(emptyList(), assertSuccess(fixture.repository.genres(GenreQuery(serverId, libraryId))))
        assertEquals(3, datasource.totalCacheableCalls)

        assertEquals(
            emptyList(),
            assertSuccess(fixture.repository.libraries(LibraryQuery(serverId, cachePolicy = CachePolicy.CacheOnly))),
        )
        assertEquals(
            emptyList(),
            assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId, cachePolicy = CachePolicy.CacheOnly))),
        )
        assertEquals(
            emptyList(),
            assertSuccess(
                fixture.repository.genres(GenreQuery(serverId, libraryId, cachePolicy = CachePolicy.CacheOnly)),
            ),
        )
        assertEquals(3, datasource.totalCacheableCalls)
    }

    @Test
    fun staleEmptyCacheOnlySnapshotsDoNotRefresh() = runTest {
        var now = 0L
        // 同 emptySnapshotsRoundTripWithoutNetwork：前提是空服务器，显式清空库清单。
        // P7.1：latest 退役（4→3 端点）。
        val datasource = CountingMediaDatasource(libraryItems = emptyList())
        val fixture = fixture(datasource = datasource, withSession = true, clock = { now }, cacheMaxAgeMs = 1L)

        assertEquals(emptyList(), assertSuccess(fixture.repository.libraries(LibraryQuery(serverId))))
        assertEquals(emptyList(), assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId))))
        assertEquals(emptyList(), assertSuccess(fixture.repository.genres(GenreQuery(serverId, libraryId))))
        assertEquals(3, datasource.totalCacheableCalls)

        now = 2L
        assertEquals(
            emptyList(),
            assertSuccess(fixture.repository.libraries(LibraryQuery(serverId, cachePolicy = CachePolicy.CacheOnly))),
        )
        assertEquals(
            emptyList(),
            assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId, cachePolicy = CachePolicy.CacheOnly))),
        )
        assertEquals(
            emptyList(),
            assertSuccess(
                fixture.repository.genres(GenreQuery(serverId, libraryId, cachePolicy = CachePolicy.CacheOnly)),
            ),
        )
        testScheduler.runCurrent()

        assertEquals(3, datasource.totalCacheableCalls)
    }

    @Test
    fun staleConsumersShareOneBackgroundRefreshPerCacheKey() = runTest {
        var now = 0L
        var calls = 0
        val refreshEntered = CompletableDeferred<Unit>()
        val refreshRelease = CompletableDeferred<Unit>()
        // 「后台刷新已落库」的同步点。P2d 前这里挂在 CachedContentRefreshed 事件上；事件退役后
        // 改为订阅同一份缓存——它正是取代该事件的通道，等它发出新值即等于等到提交完成。
        val refreshCommitted = CompletableDeferred<Unit>()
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
        )
        val query = LibraryQuery(serverId)

        assertEquals("Original", assertSuccess(fixture.repository.libraries(query)).single().name)
        assertEquals(1, calls)

        val watcher = realRefreshScope.launch {
            fixture.repository.observeLibraries(query.copy(cachePolicy = CachePolicy.CacheOnly))
                .collect { resource ->
                    if (resource.value?.singleOrNull()?.name == "Refreshed") refreshCommitted.complete(Unit)
                }
        }

        now = 2L
        base.libraryItems = listOf(library("library-1", "Refreshed"))
        assertEquals("Original", assertSuccess(fixture.repository.libraries(query)).single().name)
        refreshEntered.await()
        assertEquals("Original", assertSuccess(fixture.repository.libraries(query)).single().name)
        refreshRelease.complete(Unit)
        refreshCommitted.await()
        watcher.cancel()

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
        // P7.1 换载具：latest 随旧 suspend 读退役，被测机制（cachedLoad 陈旧命中 →
        // launchBackgroundRefresh 的 trace 传播）与端点无关，改经 genres 载具守住（同为
        // cachedLoad + 默认 maxAgeMs 的端点，陈旧窗口语义一致）。
        // BR.3c：以「第二次 datasource 调用完成」的 CompletableDeferred<String?> 作为真实采样信号，
        // 取代 delay + 跨线程共享可空变量：await 只等采样可见，采样值本身（含 null）照常参与断言。
        val calls = AtomicInteger()
        val refreshTrace = CompletableDeferred<String?>()
        val baseDatasource = CountingMediaDatasource(
            genreItems = listOf(genre("genre-1", "Drama")),
        )
        val datasource = object : MediaDatasource by baseDatasource {
            override suspend fun genres(
                session: DatasourceAuthSession,
                query: GenreQuery,
            ): DatasourceResult<List<Genre>> {
                // 仅第二次调用是陈旧命中后的后台刷新；在此完成采样，首个 miss 不参与采样。
                if (calls.incrementAndGet() == 2) {
                    refreshTrace.complete(currentTraceId())
                }
                return baseDatasource.genres(session, query)
            }
        }
        val logger = RecordingAppLogger()
        var now = 0L
        // 后台刷新走真实 Dispatchers.Default（与产品 refreshScope 同类的真实线程池语义）
        val refreshJob = SupervisorJob()
        val realRefreshScope = CoroutineScope(refreshJob + Dispatchers.Default)
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            logger = logger,
            clock = { now },
            cacheMaxAgeMs = 1000L,
            refreshScope = realRefreshScope,
        )
        val query = GenreQuery(serverId, libraryId)
        try {
            // 首次：未命中缓存 → 回源，写入缓存（同步完成，不触发后台刷新）
            assertSuccess(fixture.repository.genres(query))
            val missLog = logger.entries.firstOrNull { it.context?.extras?.get(LogContext.EXTRA_CACHE_RESULT) == LogContext.CACHE_RESULT_MISS }
            assertTrue(missLog != null, "未命中日志应存在: ${logger.entries.map { it.message }}")
            assertTrue(missLog.traceId != null, "未命中日志应有 traceId")

            // 令缓存陈旧：推进时钟超过 TTL
            now = 2000L

            // 再次请求：陈旧命中 → 立即返回（HIT_STALE 日志）+ 后台刷新异步进行
            assertSuccess(fixture.repository.genres(query))
            val staleLog = logger.entries.single { it.context?.extras?.get(LogContext.EXTRA_CACHE_RESULT) == LogContext.CACHE_RESULT_HIT_STALE }
            val staleTraceId = staleLog.traceId
            assertNotNull(staleTraceId, "陈旧命中日志应有 traceId")

            // 核心断言：后台刷新的 datasource 调用应携带陈旧节点的 traceId（withTraceId 传播成功）。
            // await 仅保证「采样已完成」；真实 null 会作为完成值返回并在这里失败，而不是被当成「尚未采样」。
            assertEquals(
                staleTraceId,
                refreshTrace.await(),
                "陈旧命中后台回源的 datasource 调用应继承父操作的 traceId，使其触发的 HTTP 日志并入该节点",
            )
            refreshJob.children.toList().forEach { it.join() }
            assertEquals(2, calls.get(), "仅首次 miss 与陈旧命中刷新可以调用 datasource")
        } finally {
            withContext(NonCancellable) {
                refreshJob.cancelAndJoin()
                fixture.driver.close()
            }
        }
    }

    @Test
    fun staleObserveRefreshCancelledByCollectorLogsCancelledInSameTrace() = runTest {
        // 页面订阅路径的刷新挂在页面 flow 的作用域里（`observeCachedResource` 的 channelFlow 内
        // `launch { inFlightCoordinator.execute(...) }`）。收集者一停，这个 launch 就被取消，而它原本只在
        // **拿到结果之后**才写 refresh.status ⇒ 该盒子在查看器里永远停在「陈旧缓存·刷新中」。
        // 真机 2026-09-24 日志：81 个陈旧命中有 31 个没有任何终态，全部是这一类。
        // 断言三点：① 取消也留一条 refresh.status=cancelled；② 它落在**陈旧命中那条日志的同一个 trace** 里
        // （否则在查看器里会另起一个节点，等于换个地方丢信息）；③ 同一 trace 内没有 success/failed。
        val person = PersonSearchItem(
            ref = PersonRef(serverId, PersonId("person-1"), "Favorite Actor"),
            name = "Favorite Actor",
            overview = "Plays the one who caches things.",
            images = emptyList(),
        )
        val base = CountingMediaDatasource(favoriteResults = listOf(SearchResult.Person(person)))
        val refreshEntered = CompletableDeferred<Unit>()
        val hangForever = CompletableDeferred<Unit>()
        var favoriteCalls = 0
        val datasource = object : MediaDatasource by base {
            override suspend fun favorites(
                session: DatasourceAuthSession,
                query: MediaQuery,
            ): DatasourceResult<PagedResult<SearchResult>> {
                favoriteCalls += 1
                if (favoriteCalls > 1) {
                    refreshEntered.complete(Unit)
                    hangForever.await()
                }
                return base.favorites(session, query)
            }
        }
        val logger = RecordingAppLogger()
        val fixture = fixture(datasource = datasource, withSession = true, logger = logger)
        val query = MediaQuery(serverId, favoritePeople = true)

        // 种缓存：首读未命中 → 回源 → 写 CachedPersonList + metadata。observeFavorites 的 maxAgeMs = 0，
        // 故此后每次命中都判陈旧，必定走「陈旧命中 + 后台刷新」。
        assertEquals(1, assertSuccess(fixture.repository.favoritesOnce(query)).size)
        logger.entries.clear()

        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observeFavorites(query).collect { }
        }
        testScheduler.runCurrent()
        assertTrue(refreshEntered.isCompleted, "陈旧命中后应已进入后台刷新并被 datasource 挂住")

        val staleLog = logger.entries.first {
            it.context?.extras?.get(LogContext.EXTRA_CACHE_RESULT) == LogContext.CACHE_RESULT_HIT_STALE
        }
        assertNotNull(staleLog.traceId, "陈旧命中日志应有 traceId")

        job.cancel()
        testScheduler.advanceUntilIdle()

        val terminal = logger.entries.filter { entry ->
            entry.context?.extras?.get(LogContext.EXTRA_REFRESH_STATUS) != null
        }
        assertEquals(
            1,
            terminal.size,
            "页面停止订阅导致的取消必须留下唯一一条终态日志: " +
                logger.entries.map { "${it.message} extras=${it.context?.extras}" },
        )
        assertEquals(LogContext.REFRESH_STATUS_CANCELLED, terminal.single().context?.extras?.get(LogContext.EXTRA_REFRESH_STATUS))
        assertEquals(staleLog.traceId, terminal.single().traceId, "终态必须落在陈旧命中那次的 trace 内")
        assertEquals(
            emptyList<String>(),
            logger.entries.filter {
                it.traceId == staleLog.traceId &&
                    it.context?.extras?.get(LogContext.EXTRA_REFRESH_STATUS) in
                    listOf(LogContext.REFRESH_STATUS_SUCCESS, LogContext.REFRESH_STATUS_FAILED)
            }.map { it.message },
            "取消的刷新不可能同时有成功/失败终态",
        )
    }

    @Test
    fun staleGenresObserveRefreshCancelledLogsCancelled() = runTest {
        // 同上的形状，载具换成 observeGenres——它有自己的 launch 与自己的 logBackgroundRefreshResult 调用点，
        // 是同一处遗漏的第二份拷贝，只修一处等于没修。
        val baseDatasource = CountingMediaDatasource(genreItems = listOf(genre("genre-1", "Drama")))
        val refreshEntered = CompletableDeferred<Unit>()
        val hangForever = CompletableDeferred<Unit>()
        var genreCalls = 0
        val datasource = object : MediaDatasource by baseDatasource {
            override suspend fun genres(
                session: DatasourceAuthSession,
                query: GenreQuery,
            ): DatasourceResult<List<Genre>> {
                genreCalls += 1
                if (genreCalls > 1) {
                    refreshEntered.complete(Unit)
                    hangForever.await()
                }
                return baseDatasource.genres(session, query)
            }
        }
        val logger = RecordingAppLogger()
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            logger = logger,
            cacheMaxAgeMs = 0L,
        )
        val query = GenreQuery(serverId, libraryId)

        assertSuccess(fixture.repository.genres(query))
        logger.entries.clear()

        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observeGenres(query).collect { }
        }
        testScheduler.runCurrent()
        assertTrue(refreshEntered.isCompleted, "陈旧命中后应已进入后台刷新并被 datasource 挂住")

        val staleLog = logger.entries.first {
            it.context?.extras?.get(LogContext.EXTRA_CACHE_RESULT) == LogContext.CACHE_RESULT_HIT_STALE
        }
        assertNotNull(staleLog.traceId, "陈旧命中日志应有 traceId")

        job.cancel()
        testScheduler.advanceUntilIdle()

        val terminal = logger.entries.filter { entry ->
            entry.context?.extras?.get(LogContext.EXTRA_REFRESH_STATUS) != null
        }
        assertEquals(
            1,
            terminal.size,
            "observeGenres 的取消同样必须留下终态: " +
                logger.entries.map { "${it.message} extras=${it.context?.extras}" },
        )
        assertEquals(LogContext.REFRESH_STATUS_CANCELLED, terminal.single().context?.extras?.get(LogContext.EXTRA_REFRESH_STATUS))
        assertEquals(
            staleLog.traceId,
            terminal.single().traceId,
            "终态必须落在陈旧命中那次的 trace 内；本次全部条目=" +
                logger.entries.map { "${it.tag}|${it.message}|trace=${it.traceId}|page=${it.pageScope}" },
        )
    }

    @Test
    fun staleObserveRefreshCancelledByImmediateUnsubscribeLogsCancelled() = runTest {
        // 收集者拿到陈旧首发就退订（`first()` 收到首发即取消上游）——等价于页面渲染出陈旧数据后立刻被销毁。
        // 断言取消照样留下终态。
        //
        // **覆盖边界（实测，勿当成「开跑前取消」）**：这条路径上陈旧值要经 flatMapLatest 两跳才到达收集者，
        // 刷新协程在收集者退订**之前**就已开跑（下面 `favoriteCalls == 2` 即此意）。「已登记但未派发」的最窄
        // 窗口不在订阅路径上——它由 [staleCachedLoadRefreshCancelledBeforeStartStillLogsCancelled] 覆盖，
        // 那条走的是 `cachedLoad` 的 `launchBackgroundRefresh`，且 `refreshScope` 由测试给定调度器，
        // 取消必然早于派发。
        //
        // （DB.3 更正：本行原先引用 `staleGenresRefreshCancelledBeforeStartStillLogsCancelled`，该测试名
        // **在仓库中不存在**；同时「observeGenres 只有一跳」也与实际覆盖路径不符——那条测试调的是
        // `repository.genres(query)`，即 `cachedLoad`，不是 `observeGenres`。原引用的测试名疑为 `.11`
        // 起草时的中间命名，`.11` 的 fix report 记的实际名称就是本条更正后的名字。）
        val person = PersonSearchItem(
            ref = PersonRef(serverId, PersonId("person-1"), "Favorite Actor"),
            name = "Favorite Actor",
            overview = "Plays the one who caches things.",
            images = emptyList(),
        )
        val base = CountingMediaDatasource(favoriteResults = listOf(SearchResult.Person(person)))
        val hangForever = CompletableDeferred<Unit>()
        var favoriteCalls = 0
        val datasource = object : MediaDatasource by base {
            override suspend fun favorites(
                session: DatasourceAuthSession,
                query: MediaQuery,
            ): DatasourceResult<PagedResult<SearchResult>> {
                favoriteCalls += 1
                if (favoriteCalls > 1) hangForever.await()
                return base.favorites(session, query)
            }
        }
        val logger = RecordingAppLogger()
        val fixture = fixture(datasource = datasource, withSession = true, logger = logger)
        val query = MediaQuery(serverId, favoritePeople = true)

        assertEquals(1, assertSuccess(fixture.repository.favoritesOnce(query)).size)
        logger.entries.clear()

        // 首发射即陈旧值；`first()` 拿到它就退订。
        val firstEmission = fixture.repository.observeFavorites(query).first()
        assertNotNull(firstEmission.value, "陈旧命中应首发陈旧值")
        assertTrue(firstEmission.isRevalidating, "陈旧命中首发应处于刷新中")
        assertEquals(
            2,
            favoriteCalls,
            "覆盖边界：退订发生在刷新已开跑之后（第二次 datasource 调用已进入并挂住）",
        )
        val staleLog = logger.entries.first {
            it.context?.extras?.get(LogContext.EXTRA_CACHE_RESULT) == LogContext.CACHE_RESULT_HIT_STALE
        }
        assertNotNull(staleLog.traceId, "陈旧命中日志应有 traceId")

        testScheduler.advanceUntilIdle()

        val terminal = logger.entries.filter { entry ->
            entry.context?.extras?.get(LogContext.EXTRA_REFRESH_STATUS) != null
        }
        assertEquals(
            1,
            terminal.size,
            "开跑前被取消的刷新同样必须留下终态: " +
                logger.entries.map { "${it.message} extras=${it.context?.extras}" },
        )
        assertEquals(LogContext.REFRESH_STATUS_CANCELLED, terminal.single().context?.extras?.get(LogContext.EXTRA_REFRESH_STATUS))
        assertEquals(
            staleLog.traceId,
            terminal.single().traceId,
            "终态必须落在陈旧命中那次的 trace 内；本次全部条目=" +
                logger.entries.map { "${it.tag}|${it.message}|trace=${it.traceId}|page=${it.pageScope}" },
        )
    }

    @Test
    fun staleCachedLoadBackgroundRefreshCancelledLogsCancelled() = runTest {
        // 另一条刷新路径：cachedLoad 的陈旧命中不走协调器，而是 `refreshScope.launch
        // { launchBackgroundRefresh }`。它有自己的 catch(CancellationException)，此前只重抛不记录。
        val baseDatasource = CountingMediaDatasource(genreItems = listOf(genre("genre-1", "Drama")))
        val refreshEntered = CompletableDeferred<Unit>()
        val hangForever = CompletableDeferred<Unit>()
        var genreCalls = 0
        val datasource = object : MediaDatasource by baseDatasource {
            override suspend fun genres(
                session: DatasourceAuthSession,
                query: GenreQuery,
            ): DatasourceResult<List<Genre>> {
                genreCalls += 1
                if (genreCalls > 1) {
                    refreshEntered.complete(Unit)
                    hangForever.await()
                }
                return baseDatasource.genres(session, query)
            }
        }
        val logger = RecordingAppLogger()
        var now = 0L
        // Unconfined：refreshScope.launch 就地跑到 datasource 挂起点，取消时序完全确定。
        val refreshScope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            logger = logger,
            clock = { now },
            cacheMaxAgeMs = 1000L,
            refreshScope = refreshScope,
        )
        val query = GenreQuery(serverId, libraryId)

        // 首读未命中 → 回源写缓存（await 完成，故种子的后台刷新已收尾）
        assertSuccess(fixture.repository.genres(query))
        logger.entries.clear()

        now = 2000L
        // 陈旧命中：立即返回旧值 + 独立协程回源刷新
        assertSuccess(fixture.repository.genres(query))
        assertTrue(refreshEntered.isCompleted, "陈旧命中后应已进入后台刷新并被 datasource 挂住")
        val staleLog = logger.entries.first {
            it.context?.extras?.get(LogContext.EXTRA_CACHE_RESULT) == LogContext.CACHE_RESULT_HIT_STALE
        }
        assertNotNull(staleLog.traceId, "陈旧命中日志应有 traceId")

        refreshScope.cancel()
        testScheduler.advanceUntilIdle()

        val terminal = logger.entries.filter { entry ->
            entry.context?.extras?.get(LogContext.EXTRA_REFRESH_STATUS) != null
        }
        assertEquals(
            1,
            terminal.size,
            "后台刷新被取消同样必须留下终态: " +
                logger.entries.map { "${it.message} extras=${it.context?.extras}" },
        )
        assertEquals(LogContext.REFRESH_STATUS_CANCELLED, terminal.single().context?.extras?.get(LogContext.EXTRA_REFRESH_STATUS))
        assertEquals(
            staleLog.traceId,
            terminal.single().traceId,
            "终态必须落在陈旧命中那次的 trace 内；本次全部条目=" +
                logger.entries.map { "${it.tag}|${it.message}|trace=${it.traceId}|page=${it.pageScope}" },
        )
    }

    @Test
    fun staleCachedLoadRefreshCancelledBeforeStartStillLogsCancelled() = runTest {
        // 「launch 已登记、但派发时作用域已经取消」的最窄窗口——ATOMIC 的必要性由本用例钉住：换成默认的
        // DEFAULT 时协程体根本不会被进入，这轮刷新在日志里一条痕迹都不留（真机 09-24 日志里有 1 例正是
        // 如此：陈旧命中之后连 producer 协调日志都没有）。
        //
        // 为什么这条路径能稳定复现、而页面订阅那两条不能：refreshScope 由测试自己给，用
        // StandardTestDispatcher 就能让 launch 的协程体停在队列里，取消必然发生在它开跑**之前**
        // （订阅路径做不到——陈旧值到达收集者时刷新协程早已被派发，见
        // [staleObserveRefreshCancelledByImmediateUnsubscribeLogsCancelled] 的覆盖边界说明）。
        val baseDatasource = CountingMediaDatasource(genreItems = listOf(genre("genre-1", "Drama")))
        val hangForever = CompletableDeferred<Unit>()
        var genreCalls = 0
        val datasource = object : MediaDatasource by baseDatasource {
            override suspend fun genres(
                session: DatasourceAuthSession,
                query: GenreQuery,
            ): DatasourceResult<List<Genre>> {
                genreCalls += 1
                if (genreCalls > 1) hangForever.await()
                return baseDatasource.genres(session, query)
            }
        }
        val logger = RecordingAppLogger()
        var now = 0L
        val refreshScope = CoroutineScope(StandardTestDispatcher(testScheduler))
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            logger = logger,
            clock = { now },
            cacheMaxAgeMs = 1000L,
            refreshScope = refreshScope,
        )
        val query = GenreQuery(serverId, libraryId)

        assertSuccess(fixture.repository.genres(query))
        logger.entries.clear()

        now = 2000L
        assertSuccess(fixture.repository.genres(query))
        val staleLog = logger.entries.first {
            it.context?.extras?.get(LogContext.EXTRA_CACHE_RESULT) == LogContext.CACHE_RESULT_HIT_STALE
        }
        assertNotNull(staleLog.traceId, "陈旧命中日志应有 traceId")
        assertEquals(1, genreCalls, "取消之前后台刷新的协程体必须尚未开跑，否则本用例没覆盖「开跑前取消」")

        refreshScope.cancel()
        testScheduler.advanceUntilIdle()

        val terminal = logger.entries.filter { entry ->
            entry.context?.extras?.get(LogContext.EXTRA_REFRESH_STATUS) != null
        }
        assertEquals(
            1,
            terminal.size,
            "开跑前被取消的刷新同样必须留下终态（DEFAULT 会跳过协程体，一条都不留）: " +
                logger.entries.map { "${it.message} extras=${it.context?.extras}" },
        )
        assertEquals(LogContext.REFRESH_STATUS_CANCELLED, terminal.single().context?.extras?.get(LogContext.EXTRA_REFRESH_STATUS))
        assertEquals(
            staleLog.traceId,
            terminal.single().traceId,
            "终态必须落在陈旧命中那次的 trace 内；本次全部条目=" +
                logger.entries.map { "${it.tag}|${it.message}|trace=${it.traceId}|page=${it.pageScope}" },
        )
    }

    @Test
    fun staleJoinedWaiterLogsItsOwnRefreshSuccess() = runTest {
        // 撤销「已并入」合成的依据：并入者（第二个收集者）等到的结果照常经 logBackgroundRefreshResult
        // 写进**它自己的 trace**，真机 09-20 日志 3/6、09-24 日志 2/4 的 joined 盒子带 success 即此。
        // 故查看器不需要为 joined 合成任何特殊标签——它自己的终态终会到达。
        val person = PersonSearchItem(
            ref = PersonRef(serverId, PersonId("person-1"), "Favorite Actor"),
            name = "Favorite Actor",
            overview = "Plays the one who caches things.",
            images = emptyList(),
        )
        val base = CountingMediaDatasource(favoriteResults = listOf(SearchResult.Person(person)))
        val refreshEntered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var favoriteCalls = 0
        val datasource = object : MediaDatasource by base {
            override suspend fun favorites(
                session: DatasourceAuthSession,
                query: MediaQuery,
            ): DatasourceResult<PagedResult<SearchResult>> {
                favoriteCalls += 1
                if (favoriteCalls > 1) {
                    refreshEntered.complete(Unit)
                    release.await()
                }
                return base.favorites(session, query)
            }
        }
        val logger = RecordingAppLogger()
        val fixture = fixture(datasource = datasource, withSession = true, logger = logger)
        val query = MediaQuery(serverId, favoritePeople = true)

        assertEquals(1, assertSuccess(fixture.repository.favoritesOnce(query)).size)
        logger.entries.clear()

        // 第一个收集者成为 producer（自己回源），第二个并入等待其结果。
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observeFavorites(query).collect { }
        }
        testScheduler.runCurrent()
        assertTrue(refreshEntered.isCompleted, "第一个收集者应已发起回源并被 datasource 挂住")
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observeFavorites(query).collect { }
        }
        testScheduler.runCurrent()
        assertEquals(2, favoriteCalls, "并入者不得自己再发一次回源")

        val staleTraces = logger.entries.filter {
            it.context?.extras?.get(LogContext.EXTRA_CACHE_RESULT) == LogContext.CACHE_RESULT_HIT_STALE
        }.map { it.traceId }.toSet()
        assertEquals(2, staleTraces.size, "两个收集者应各有一次陈旧命中，且 trace 互不相同: $staleTraces")

        release.complete(Unit)
        testScheduler.advanceUntilIdle()

        val successTraces = logger.entries.filter {
            it.context?.extras?.get(LogContext.EXTRA_REFRESH_STATUS) == LogContext.REFRESH_STATUS_SUCCESS
        }.map { it.traceId }.toSet()
        assertEquals(
            staleTraces,
            successTraces,
            "producer 与并入者两个盒子各自都要留下自己的 success 终态（撤销「已并入」的依据）",
        )
    }

    @Test
    fun staleObserveRefreshUnexpectedErrorLogsFailedTerminalInSameTrace() = runTest {
        // 刷新有三个出口（成功 / 失败 / 取消），此前只记录两个：代码没预料到的异常直接抛出，任何终态都不写。
        // 真机 2026-09-24 16:20 日志有 4 例——HTTP 200 已记录，却既没有 success/failed 也没有 cancelled；
        // 只读查询缓存库确认这 4 个身份的 CacheMetadata.last_refresh_epoch_ms 仍是上一次启动（12:01）写入的
        // 值，说明本次从未提交。断言三点：① 意外异常留下唯一一条 refresh.status=failed 终态，级别 Error
        // （与服务器报错 / 网络失败的 Warning 分得开）；② 它落在陈旧命中那次的 trace 内，否则在查看器里
        // 另起节点、盒子照样停在「刷新中」；③ 页面订阅最终收到 StorageFailure——**这条锁定现状**，本单只加
        // 日志，不改「异常如何到达页面」的语义（吞掉异常或改成 DomainResult 都会改变页面行为，不在本单范围）。
        val person = PersonSearchItem(
            ref = PersonRef(serverId, PersonId("person-1"), "Favorite Actor"),
            name = "Favorite Actor",
            overview = "Plays the one who caches things.",
            images = emptyList(),
        )
        val base = CountingMediaDatasource(favoriteResults = listOf(SearchResult.Person(person)))
        var favoriteCalls = 0
        val datasource = object : MediaDatasource by base {
            override suspend fun favorites(
                session: DatasourceAuthSession,
                query: MediaQuery,
            ): DatasourceResult<PagedResult<SearchResult>> {
                favoriteCalls += 1
                if (favoriteCalls > 1) throw IllegalStateException("simulated")
                return base.favorites(session, query)
            }
        }
        val logger = RecordingAppLogger()
        val fixture = fixture(datasource = datasource, withSession = true, logger = logger)
        val query = MediaQuery(serverId, favoritePeople = true)

        assertEquals(1, assertSuccess(fixture.repository.favoritesOnce(query)).size)
        logger.entries.clear()

        // 陈旧命中 → 后台刷新抛异常 → 上游把异常翻成 StorageFailure 资源后完成（collect 正常返回）。
        val emissions = mutableListOf<Resource<List<SearchResult>>>()
        fixture.repository.observeFavorites(query).collect { emissions += it }

        val staleLog = logger.entries.first {
            it.context?.extras?.get(LogContext.EXTRA_CACHE_RESULT) == LogContext.CACHE_RESULT_HIT_STALE
        }
        assertNotNull(staleLog.traceId, "陈旧命中日志应有 traceId")

        val terminal = logger.entries.filter { entry ->
            entry.traceId == staleLog.traceId &&
                entry.context?.extras?.get(LogContext.EXTRA_REFRESH_STATUS) != null
        }
        assertEquals(
            1,
            terminal.size,
            "意外异常必须留下唯一一条终态日志、且落在陈旧命中那次的 trace 内: " +
                logger.entries.map { "${it.level}|${it.message}|extras=${it.context?.extras}|trace=${it.traceId}" },
        )
        val entry = terminal.single()
        assertEquals(
            LogContext.REFRESH_STATUS_FAILED,
            entry.context?.extras?.get(LogContext.EXTRA_REFRESH_STATUS),
            "意外异常仍是终态（沿用 failed，查看器据此显示「陈旧缓存·刷新失败」）",
        )
        assertEquals(LogLevel.Error, entry.level, "代码没预料到的异常必须高于服务器报错 / 网络失败的 Warning")
        val recordedError = entry.context?.extras?.get(LogContext.EXTRA_REFRESH_ERROR)
        assertTrue(
            recordedError?.contains("IllegalStateException") == true,
            "refresh.error 必须写明异常类型，实际=$recordedError",
        )

        assertIs<DomainError.StorageFailure>(
            emissions.last().lastFailure,
            "锁定现状：观察路径把意外异常翻成 StorageFailure 交给页面（实测结果）",
        )
    }

    @Test
    fun staleGenresObserveRefreshUnexpectedErrorLogsFailedTerminal() = runTest {
        // 与上条同形，载具换成 observeGenres——它有自己的 launch、自己的 catch 和自己的终态日志调用点，
        // 是同一处遗漏的第二份拷贝，只修一处等于没修。
        val baseDatasource = CountingMediaDatasource(genreItems = listOf(genre("genre-1", "Drama")))
        var genreCalls = 0
        val datasource = object : MediaDatasource by baseDatasource {
            override suspend fun genres(
                session: DatasourceAuthSession,
                query: GenreQuery,
            ): DatasourceResult<List<Genre>> {
                genreCalls += 1
                if (genreCalls > 1) throw IllegalStateException("simulated")
                return baseDatasource.genres(session, query)
            }
        }
        val logger = RecordingAppLogger()
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            logger = logger,
            cacheMaxAgeMs = 0L,
        )
        val query = GenreQuery(serverId, libraryId)

        assertSuccess(fixture.repository.genres(query))
        logger.entries.clear()

        val emissions = mutableListOf<Resource<List<Genre>>>()
        fixture.repository.observeGenres(query).collect { emissions += it }

        val staleLog = logger.entries.first {
            it.context?.extras?.get(LogContext.EXTRA_CACHE_RESULT) == LogContext.CACHE_RESULT_HIT_STALE
        }
        assertNotNull(staleLog.traceId, "陈旧命中日志应有 traceId")

        val terminal = logger.entries.filter { entry ->
            entry.traceId == staleLog.traceId &&
                entry.context?.extras?.get(LogContext.EXTRA_REFRESH_STATUS) != null
        }
        assertEquals(
            1,
            terminal.size,
            "observeGenres 的意外异常同样必须留下唯一一条终态日志: " +
                logger.entries.map { "${it.level}|${it.message}|extras=${it.context?.extras}|trace=${it.traceId}" },
        )
        val entry = terminal.single()
        assertEquals(LogContext.REFRESH_STATUS_FAILED, entry.context?.extras?.get(LogContext.EXTRA_REFRESH_STATUS))
        assertEquals(LogLevel.Error, entry.level)
        val recordedError = entry.context?.extras?.get(LogContext.EXTRA_REFRESH_ERROR)
        assertTrue(
            recordedError?.contains("IllegalStateException") == true,
            "refresh.error 必须写明异常类型，实际=$recordedError",
        )

        assertIs<DomainError.StorageFailure>(emissions.last().lastFailure)
    }

    @Test
    fun staleCachedLoadBackgroundRefreshUnexpectedErrorLogsFailedTerminal() = runTest {
        // 第三条刷新路径：cachedLoad 的陈旧命中走 `refreshScope.launch { launchBackgroundRefresh }`，它有自己的
        // catch(CancellationException)，此前同样只重抛不记录。断言：① 父（陈旧命中）trace 内留下 failed 终态；
        // ② 处理器捕获到的**正是** datasource 抛出的那个异常实例——证明记录之后仍原样重抛（吞掉会伪造成功
        // 状态、并把异常从 refreshScope 的未捕获路径上抹掉，违反 AGENTS「错误处理原则」）。
        val baseDatasource = CountingMediaDatasource(genreItems = listOf(genre("genre-1", "Drama")))
        var genreCalls = 0
        var thrown: IllegalStateException? = null
        val datasource = object : MediaDatasource by baseDatasource {
            override suspend fun genres(
                session: DatasourceAuthSession,
                query: GenreQuery,
            ): DatasourceResult<List<Genre>> {
                genreCalls += 1
                if (genreCalls > 1) {
                    throw IllegalStateException("simulated").also { thrown = it }
                }
                return baseDatasource.genres(session, query)
            }
        }
        val logger = RecordingAppLogger()
        var now = 0L
        val uncaught = mutableListOf<Throwable>()
        // 生产 refreshScope 是 `SupervisorJob + Dispatchers.IO` 且无异常处理器，异常会走未捕获路径；
        // 这里把同一条路径显式接出来，既保持「异常不被吞」的形状，又能断言它就是同一个实例。
        val refreshScope = CoroutineScope(
            SupervisorJob() +
                UnconfinedTestDispatcher(testScheduler) +
                CoroutineExceptionHandler { _, error -> uncaught += error },
        )
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            logger = logger,
            clock = { now },
            cacheMaxAgeMs = 1000L,
            refreshScope = refreshScope,
        )
        val query = GenreQuery(serverId, libraryId)

        assertSuccess(fixture.repository.genres(query))
        logger.entries.clear()

        now = 2000L
        assertSuccess(fixture.repository.genres(query))
        testScheduler.advanceUntilIdle()

        val staleLog = logger.entries.first {
            it.context?.extras?.get(LogContext.EXTRA_CACHE_RESULT) == LogContext.CACHE_RESULT_HIT_STALE
        }
        assertNotNull(staleLog.traceId, "陈旧命中日志应有 traceId")

        val terminal = logger.entries.filter { entry ->
            entry.traceId == staleLog.traceId &&
                entry.context?.extras?.get(LogContext.EXTRA_REFRESH_STATUS) != null
        }
        assertEquals(
            1,
            terminal.size,
            "后台刷新的意外异常必须留下唯一一条终态日志、且落在父 trace 内: " +
                logger.entries.map { "${it.level}|${it.message}|extras=${it.context?.extras}|trace=${it.traceId}" },
        )
        assertEquals(
            LogContext.REFRESH_STATUS_FAILED,
            terminal.single().context?.extras?.get(LogContext.EXTRA_REFRESH_STATUS),
        )
        assertEquals(LogLevel.Error, terminal.single().level)

        assertEquals(
            1,
            uncaught.size,
            "异常必须原样重抛（吞掉会静默改变未捕获异常的可见性）: ${uncaught.map { it::class.simpleName }}",
        )
        val captured: Throwable? = uncaught.single()
        assertSame(thrown, captured, "处理器捕获到的必须就是 datasource 抛出的那个异常实例")
    }

    @Test
    fun staleRefreshLogsCommitPhaseBreadcrumbBeforeTerminal() = runTest {
        // 诊断埋点（单 `.12`）：真机 16:20 那 4 个盒子 HTTP 200 已记录、却没有终态、也没有落库，需要区分
        // 「停在提交前」与「已进提交、提交中出事」。这条面包屑记在 commitRefresh 调用 commitIfCurrent
        // **之前**，故它在 entries 中必须早于这次刷新的终态。
        val person = PersonSearchItem(
            ref = PersonRef(serverId, PersonId("person-1"), "Favorite Actor"),
            name = "Favorite Actor",
            overview = "Plays the one who caches things.",
            images = emptyList(),
        )
        val base = CountingMediaDatasource(favoriteResults = listOf(SearchResult.Person(person)))
        val logger = RecordingAppLogger()
        val fixture = fixture(datasource = base, withSession = true, logger = logger)
        val query = MediaQuery(serverId, favoritePeople = true)

        assertEquals(1, assertSuccess(fixture.repository.favoritesOnce(query)).size)
        logger.entries.clear()

        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observeFavorites(query).collect { }
        }
        testScheduler.advanceUntilIdle()

        val staleLog = logger.entries.first {
            it.context?.extras?.get(LogContext.EXTRA_CACHE_RESULT) == LogContext.CACHE_RESULT_HIT_STALE
        }
        assertNotNull(staleLog.traceId, "陈旧命中日志应有 traceId")

        val success = logger.entries.filter { entry ->
            entry.traceId == staleLog.traceId &&
                entry.context?.extras?.get(LogContext.EXTRA_REFRESH_STATUS) == LogContext.REFRESH_STATUS_SUCCESS
        }
        assertEquals(
            1,
            success.size,
            "前提：这次陈旧刷新应成功: " +
                logger.entries.map { "${it.level}|${it.message}|extras=${it.context?.extras}|trace=${it.traceId}" },
        )

        val breadcrumbs = commitPhaseBreadcrumbs(logger).filter { it.traceId == staleLog.traceId }
        assertEquals(
            1,
            breadcrumbs.size,
            "陈旧刷新应恰有一条提交阶段面包屑: " +
                logger.entries.map { "${it.level}|${it.message}|extras=${it.context?.extras}|trace=${it.traceId}" },
        )
        assertEquals(LogLevel.Verbose, breadcrumbs.single().level)
        assertTrue(
            breadcrumbs.single().message.contains(CachedContentKind.FavoritePeople.name),
            "面包屑要写明本次刷新的 kind，实际=${breadcrumbs.single().message}",
        )

        val breadcrumbIndex = logger.entries.indexOfFirst { it === breadcrumbs.single() }
        val terminalIndex = logger.entries.indexOfFirst { it === success.single() }
        assertTrue(
            breadcrumbIndex >= 0 && breadcrumbIndex < terminalIndex,
            "面包屑必须记在终态之前，否则分不出「停在提交前」与「提交中出事」" +
                "（breadcrumb=$breadcrumbIndex, terminal=$terminalIndex）",
        )
    }

    @Test
    fun missRefreshDoesNotLogCommitPhaseBreadcrumb() = runTest {
        // 反向护栏：面包屑只在陈旧刷新时记。无条件记会让每个回源盒子都多一行 Verbose——埋点的用途是定位
        // 陈旧刷新为什么没提交，DefaultMiss 的刷新没有这个问题。本用例同时钉住「回源确实发生且值到了页面」，
        // 防止它退化成空转（断言 0 条时，若路径根本没跑，用例会假绿）。
        val person = PersonSearchItem(
            ref = PersonRef(serverId, PersonId("person-1"), "Favorite Actor"),
            name = "Favorite Actor",
            overview = "Plays the one who caches things.",
            images = emptyList(),
        )
        val datasource = CountingMediaDatasource(favoriteResults = listOf(SearchResult.Person(person)))
        val logger = RecordingAppLogger()
        val fixture = fixture(datasource = datasource, withSession = true, logger = logger)
        val query = MediaQuery(serverId, favoritePeople = true)

        logger.entries.clear()
        // 空缓存首次订阅：DefaultMiss 回源 → 写缓存 → 重读 → 发射非刷新中的资源。
        val emission = fixture.repository.observeFavorites(query).first { !it.isRevalidating }

        assertEquals(1, datasource.favoritesCalls, "首次订阅应恰好回源一次（DefaultMiss）")
        assertEquals(1, emission.value?.size, "回源结果应经缓存读回页面——防止本用例空转")

        assertEquals(
            0,
            commitPhaseBreadcrumbs(logger).size,
            "非陈旧（DefaultMiss）刷新不得记提交阶段面包屑: " + logger.entries.map { it.message },
        )
    }

    @Test
    fun staleRefreshCommitBreadcrumbCarriesCacheClassification() = runTest {
        // `.12` 转正（DB.3）：这条记录不再只是「有/无」的分段面包屑，它同时带 cache.identity / kind /
        // intent 三个**分类**字段，使「哪个缓存对象的哪一次刷新进了提交」无需另开计数器就能定位。
        //
        // 三个字段的取值必须与 commit rejected 那条同一口径：identity 用同一个 CacheIdentity(...).stableLogId()
        // 算法（server / user / kind / cacheKey 四段），不新增请求 ID 或全局关联表。
        val person = PersonSearchItem(
            ref = PersonRef(serverId, PersonId("person-1"), "Favorite Actor"),
            name = "Favorite Actor",
            overview = "Plays the one who caches things.",
            images = emptyList(),
        )
        val datasource = CountingMediaDatasource(favoriteResults = listOf(SearchResult.Person(person)))
        val logger = RecordingAppLogger()
        val fixture = fixture(datasource = datasource, withSession = true, logger = logger)
        val query = MediaQuery(serverId, favoritePeople = true)

        assertEquals(1, assertSuccess(fixture.repository.favoritesOnce(query)).size)
        logger.entries.clear()
        val callsBeforeRefresh = datasource.favoritesCalls

        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observeFavorites(query).collect { }
        }
        testScheduler.advanceUntilIdle()

        val staleLog = logger.entries.first {
            it.context?.extras?.get(LogContext.EXTRA_CACHE_RESULT) == LogContext.CACHE_RESULT_HIT_STALE
        }
        assertEquals(
            1,
            datasource.favoritesCalls - callsBeforeRefresh,
            "订阅之后应恰好发生一次陈旧刷新（防止用例空转；上一条 favoritesOnce 是种子调用，不计在内）",
        )

        val breadcrumbs = commitPhaseBreadcrumbs(logger)
        assertEquals(
            1,
            breadcrumbs.size,
            "陈旧刷新应恰有一条提交阶段记录: " +
                logger.entries.map { "${it.level}|${it.message}|extras=${it.context?.extras}|trace=${it.traceId}" },
        )
        val extras = assertNotNull(breadcrumbs.single().context?.extras, "提交阶段记录必须带 extras")

        // kind / intent：与本次刷新的实际类型一致（演员收藏走的是 FavoritePeople 分支）。
        assertEquals(CachedContentKind.FavoritePeople.name, extras[LogContext.EXTRA_CACHE_KIND])
        assertEquals(CacheRefreshIntent.StaleRevalidate.name, extras[LogContext.EXTRA_CACHE_INTENT])

        // identity：必须与该缓存对象在别处（commit rejected 用的那套）算出的值逐字相同。
        // cacheKey 从**库里的真实行**取（而不是在测试里重算一份构造规则）：重算会把「测试与生产用了
        // 同一个函数」当成前提，而库里的 key 是生产自己写下的那一份，比对才是有意义的。
        val storedCacheKey = assertNotNull(
            fixture.driver.singleString(
                "SELECT cache_key FROM CacheMetadata WHERE server_id = '${serverId.value}' " +
                    "AND user_id = '${userId.value}'",
            ),
            "陈旧刷新成功之后必须留下一条缓存元数据",
        )
        val expectedIdentity = CacheIdentity(
            serverId = serverId.value,
            userId = userId.value,
            kind = CachedContentKind.FavoritePeople.name,
            cacheKey = storedCacheKey,
        ).stableLogId()
        assertEquals(
            expectedIdentity,
            extras[LogContext.EXTRA_CACHE_IDENTITY],
            "cache.identity 必须与 commit rejected 同算法同取值；identity **只标识缓存对象**，" +
                "不标识单次刷新（同一对象可被多次刷新）",
        )

        // 上下文：这条记录与本次终态落在同一个 trace 内（再现「停在提交前 / 已进提交」的分段能力）。
        val terminal = logger.entries.filter { entry ->
            entry.context?.extras?.get(LogContext.EXTRA_REFRESH_STATUS) == LogContext.REFRESH_STATUS_SUCCESS
        }
        assertEquals(1, terminal.size, "前提：这次陈旧刷新应成功")
        assertEquals(staleLog.traceId, breadcrumbs.single().traceId, "提交阶段记录必须与陈旧命中同 trace")
        assertEquals(staleLog.traceId, terminal.single().traceId, "终态必须与陈旧命中同 trace")
    }

    @Test
    fun commitBreadcrumbKeepsTerminalLogsFreeOfCacheClassification() = runTest {
        // 配对语义的护栏（工单 §3.4）：终态日志**不因本单**获得 cache.identity。
        // 为什么不能靠 identity 配对：CacheIdentity 表示逻辑缓存对象，同一对象可被多次刷新；
        // traceId 表示业务操作（嵌套操作可复用）；requestId 表示 HTTP 逻辑请求。三者都不是
        // 「单次刷新编号」。本用例把「没有唯一配对键」这一事实钉住——若将来有人为了自动配对
        // 而给终态补上 identity，它会红，从而必须重新论证「同 identity 的多次刷新如何区分」。
        val person = PersonSearchItem(
            ref = PersonRef(serverId, PersonId("person-1"), "Favorite Actor"),
            name = "Favorite Actor",
            overview = "Plays the one who caches things.",
            images = emptyList(),
        )
        val datasource = CountingMediaDatasource(favoriteResults = listOf(SearchResult.Person(person)))
        val logger = RecordingAppLogger()
        val fixture = fixture(datasource = datasource, withSession = true, logger = logger)
        val query = MediaQuery(serverId, favoritePeople = true)

        assertEquals(1, assertSuccess(fixture.repository.favoritesOnce(query)).size)
        logger.entries.clear()

        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observeFavorites(query).collect { }
        }
        testScheduler.advanceUntilIdle()

        val terminal = logger.entries.filter { entry ->
            entry.context?.extras?.get(LogContext.EXTRA_REFRESH_STATUS) != null
        }
        assertEquals(
            1,
            terminal.size,
            "本次应恰有一条刷新终态（防止用例空转）: " + logger.entries.map { it.message },
        )
        val terminalExtras = assertNotNull(terminal.single().context?.extras)
        assertNull(
            terminalExtras[LogContext.EXTRA_CACHE_IDENTITY],
            "刷新终态不得带 cache.identity：本单不为配对而修改终态，identity 也无法唯一标识一次刷新",
        )
        assertNull(terminalExtras[LogContext.EXTRA_CACHE_KIND], "刷新终态不得带 cache.kind")
        assertNull(terminalExtras[LogContext.EXTRA_CACHE_INTENT], "刷新终态不得带 cache.intent")
    }

    @Test
    fun forceRefreshDoesNotLogCommitPhaseBreadcrumb() = runTest {
        // 与 missRefreshDoesNotLogCommitPhaseBreadcrumb 成对的另一条反向护栏：显式 ForceRefresh 同样不记。
        // 三个 intent 里只有 StaleRevalidate 记——本用例与 DefaultMiss 那条合起来穷尽另两个取值。
        val person = PersonSearchItem(
            ref = PersonRef(serverId, PersonId("person-1"), "Favorite Actor"),
            name = "Favorite Actor",
            overview = "Plays the one who caches things.",
            images = emptyList(),
        )
        val datasource = CountingMediaDatasource(favoriteResults = listOf(SearchResult.Person(person)))
        val logger = RecordingAppLogger()
        val fixture = fixture(datasource = datasource, withSession = true, logger = logger)
        val query = MediaQuery(serverId, favoritePeople = true, cachePolicy = CachePolicy.ForceRefresh)

        logger.entries.clear()
        val emission = fixture.repository.observeFavorites(query).first { !it.isRevalidating }

        assertEquals(1, datasource.favoritesCalls, "ForceRefresh 应恰好回源一次")
        assertEquals(1, emission.value?.size, "回源结果应经缓存读回页面——防止本用例空转")
        assertEquals(
            0,
            commitPhaseBreadcrumbs(logger).size,
            "ForceRefresh 不得记提交阶段记录: " + logger.entries.map { "${it.message}|${it.context?.extras}" },
        )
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
                    isFavorite = true,
                ),
            ),
        )
        val fixture = fixture(datasource = datasource, withSession = true)

        assertEquals(1, assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId))).size)
        assertEquals(1, datasource.browseCalls)
        fixture.cache.cachedMediaItemQueries.deleteAll()

        val error = assertFailure(
            fixture.repository.browseOnce(MediaQuery(serverId, cachePolicy = CachePolicy.CacheOnly)),
        )

        assertIs<DomainError.NotFound>(error)
        assertEquals(1, datasource.browseCalls)
    }

    /**
     * P7.2 主判据（ADR-0070 §6 判据 4 / §2.1）：快照点名 3 条而 CachedMediaItem 只剩 2 行时，
     * 读路径必须判 **Corrupt**（经 Default 策略的 MISS 日志 corruptReason 分辨——CacheOnly 把
     * Corrupt 折叠成不带原因的 NotFound，无法区分），**不得**返回 2 条的短列表；用户表现 =
     * 该列表回源一次重建。
     *
     * 与既有 [corruptQuerySnapshotFailsWithoutPartialSuccessOrNetwork] 的差别：那条删**全部**
     * 行且用 CacheOnly——「Miss / Corrupt / 短列表」三种实现对它都可能过（若实现是「有多少返回
     * 多少」，删全部时 rows 仍在、refs 仍在、items 为空……它断言的 NotFound 恰好也能由
     * 「Hit(empty) 被折叠」之外的多条路径给出），且 CacheOnly 折叠了 Corrupt 原因。
     * 本条**只删中间一条** + Default 策略，逐字钉住「不返回 N−1 条」与「判的是 Corrupt」。
     */
    @Test
    fun partiallyMissingSnapshotRowsAreCorruptNotAShorterList() = runTest {
        val items = listOf(
            MediaItem(MediaRef(serverId, MediaId("media-1")), "Movie 1", MediaType.Movie, libraryId),
            MediaItem(MediaRef(serverId, MediaId("media-2")), "Movie 2", MediaType.Movie, libraryId),
            MediaItem(MediaRef(serverId, MediaId("media-3")), "Movie 3", MediaType.Movie, libraryId),
        )
        val datasource = CountingMediaDatasource(browseItems = items)
        val logger = RecordingAppLogger()
        val fixture = fixture(datasource = datasource, withSession = true, logger = logger)

        assertEquals(3, assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId))).size)
        assertEquals(1, datasource.browseCalls)
        // 只删中间一条：快照仍点名 3 条，CachedMediaItem 只剩 2 行。
        fixture.cache.cachedMediaItemQueries.deleteByMediaId(serverId.value, userId.value, "media-2")
        // 首次加载的 DefaultMiss 也记了一条 MISS 日志，清空后只统计被测这次读。
        logger.entries.clear()

        // Default 首发不得是 2 条的短列表：Corrupt ⇒ 回源，首发 value=null 且 isRevalidating。
        val firstEmission = fixture.repository.observeBrowse(MediaQuery(serverId)).first()
        assertEquals(null, firstEmission.value, "快照缺行时不得返回变短的列表（应判 Corrupt 并回源）")
        assertTrue(firstEmission.isRevalidating, "Corrupt 在 Default 下应触发 DefaultMiss 回源")

        // 判的是 Corrupt 而非 Miss：MISS 日志的 message 须带 corruptReason 原文
        // （logCacheResult 把 reason 拼进「缓存快照损坏，丢弃并回源联网（…）」，:1223/:1225）。
        val corruptMissLogs = logger.entries.filter {
            it.context?.extras?.get(LogContext.EXTRA_CACHE_RESULT) == LogContext.CACHE_RESULT_MISS
        }
        assertEquals(1, corruptMissLogs.size, "应恰有一条 MISS 日志（Default 单发回源），实际 ${corruptMissLogs.size}")
        assertTrue(
            corruptMissLogs.single().message.contains("Query snapshot references 3 items but only 2 rows exist."),
            "MISS 日志应携带 Corrupt 原文，实际 message=${corruptMissLogs.single().message}",
        )

        // 终态：回源重建快照，3 条回来（ADR-0070 §2.1「用户表现为回源一次」）。
        val terminal = fixture.repository.observeBrowse(MediaQuery(serverId)).first { !it.isRevalidating }
        assertEquals(3, terminal.value?.size)
        assertEquals(2, datasource.browseCalls)
    }

    /** P7.2 护栏 a：CacheOnly 下部分缺行同样是显式 NotFound，不返回 2 条、零网络。 */
    @Test
    fun partiallyMissingSnapshotRowsUnderCacheOnlyIsNotFoundWithoutNetwork() = runTest {
        val items = listOf(
            MediaItem(MediaRef(serverId, MediaId("media-1")), "Movie 1", MediaType.Movie, libraryId),
            MediaItem(MediaRef(serverId, MediaId("media-2")), "Movie 2", MediaType.Movie, libraryId),
            MediaItem(MediaRef(serverId, MediaId("media-3")), "Movie 3", MediaType.Movie, libraryId),
        )
        val datasource = CountingMediaDatasource(browseItems = items)
        val fixture = fixture(datasource = datasource, withSession = true)

        assertEquals(3, assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId))).size)
        assertEquals(1, datasource.browseCalls)
        fixture.cache.cachedMediaItemQueries.deleteByMediaId(serverId.value, userId.value, "media-2")

        val error = assertFailure(
            fixture.repository.browseOnce(MediaQuery(serverId, cachePolicy = CachePolicy.CacheOnly)),
        )

        assertIs<DomainError.NotFound>(error)
        assertEquals(1, datasource.browseCalls, "CacheOnly 零网络，也不得把 2 条当成功")
    }

    /**
     * P7.2 护栏 b：已存活的 SQL 订阅（observeCachedItems :1417-1425 与一次性读共用
     * readCachedItems）在行消失后的重发射同样走 Corrupt⇒折叠，**没有任何一发先放出 2 条**。
     */
    @Test
    fun liveSnapshotSubscriptionGoesCorruptWhenARowDisappears() = runTest {
        val items = listOf(
            MediaItem(MediaRef(serverId, MediaId("media-1")), "Movie 1", MediaType.Movie, libraryId),
            MediaItem(MediaRef(serverId, MediaId("media-2")), "Movie 2", MediaType.Movie, libraryId),
            MediaItem(MediaRef(serverId, MediaId("media-3")), "Movie 3", MediaType.Movie, libraryId),
        )
        val datasource = CountingMediaDatasource(browseItems = items)
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            storageContext = StandardTestDispatcher(testScheduler),
        )
        assertEquals(3, assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId))).size)

        val emissions = mutableListOf<Resource<List<MediaItem>>>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observeBrowse(MediaQuery(serverId, cachePolicy = CachePolicy.CacheOnly))
                .collect { emissions += it }
        }
        testScheduler.runCurrent()
        assertEquals(3, emissions.last().value?.size)

        fixture.cache.cachedMediaItemQueries.deleteByMediaId(serverId.value, userId.value, "media-2")
        testScheduler.runCurrent()

        assertEquals(null, emissions.last().value, "行消失后的重发射不得是 2 条的短列表")
        // P7.2（照实登记，工单预判 NotFound）：订阅路径 Corrupt + Idle 的映射是
        // Validation(reason)（toCachedResource :2204-2209 的 Corrupt 分支）——比 NotFound
        // 更强：失败对象直接携带「Query snapshot references …」原文，不折叠。
        val lastFailure = emissions.last().lastFailure
        assertIs<DomainError.Validation>(lastFailure)
        assertTrue(
            lastFailure.message.contains("Query snapshot references 3 items but only 2 rows exist."),
            "重发射失败应携带 Corrupt 原文，实际 message=${lastFailure.message}",
        )
        assertTrue(
            emissions.none { it.value?.size == 2 },
            "任何一发都不得出现 size==2 的部分列表，实际 sizes=${emissions.map { it.value?.size }}",
        )
        job.cancel()
    }

    @Test
    fun staleRefreshTraceSamplingWaitsForRealCallbackInsteadOfVirtualDelay() = runTest {
        val calls = AtomicInteger()
        val refreshEntered = CompletableDeferred<Unit>()
        val releaseRefresh = CompletableDeferred<Unit>()
        val refreshTrace = CompletableDeferred<String?>()
        val baseDatasource = CountingMediaDatasource(genreItems = listOf(genre("genre-1", "Drama")))
        val datasource = object : MediaDatasource by baseDatasource {
            override suspend fun genres(
                session: DatasourceAuthSession,
                query: GenreQuery,
            ): DatasourceResult<List<Genre>> {
                if (calls.incrementAndGet() == 2) {
                    refreshEntered.complete(Unit)
                    releaseRefresh.await()
                    refreshTrace.complete(currentTraceId())
                }
                return baseDatasource.genres(session, query)
            }
        }
        val logger = RecordingAppLogger()
        var now = 0L
        val refreshJob = SupervisorJob()
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            logger = logger,
            clock = { now },
            cacheMaxAgeMs = 1000L,
            refreshScope = CoroutineScope(refreshJob + Dispatchers.Default),
        )
        try {
            val query = GenreQuery(serverId, libraryId)
            assertSuccess(fixture.repository.genres(query))
            now = 2000L
            assertSuccess(fixture.repository.genres(query))
            refreshEntered.await()
            val parentTrace = logger.entries.single {
                it.context?.extras?.get(LogContext.EXTRA_CACHE_RESULT) == LogContext.CACHE_RESULT_HIT_STALE
            }.traceId
            assertNotNull(parentTrace)

            // Diagnostic control: advancing runTest time cannot complete a gated real callback.
            kotlinx.coroutines.delay(500)
            assertFalse(refreshTrace.isCompleted, "Virtual delay is not a real refresh completion signal")
            releaseRefresh.complete(Unit)
            assertEquals(parentTrace, refreshTrace.await(), "Trace must survive real-dispatcher suspension")
            refreshJob.children.toList().forEach { it.join() }
            assertEquals(2, calls.get(), "Only the initial miss and stale refresh may call the datasource")
        } finally {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                refreshJob.cancelAndJoin()
                fixture.driver.close()
            }
        }
    }

    @Test
    fun staleHitBackgroundRefreshInheritsParentTrace() = runTest {
        // P7.1 换载具：同 staleHitBackgroundRefreshInheritsParentTraceId，latest → genres。
        // BR.3c：与 staleHitBackgroundRefreshInheritsParentTraceId 相同的采样同步修正——以第二次
        // datasource 调用完成的 CompletableDeferred<String?> 作真实采样信号，取代 delay + 共享可空变量。
        val calls = AtomicInteger()
        val refreshTrace = CompletableDeferred<String?>()
        val baseDatasource = CountingMediaDatasource(
            genreItems = listOf(genre("genre-1", "Drama")),
        )
        val datasource = object : MediaDatasource by baseDatasource {
            override suspend fun genres(
                session: DatasourceAuthSession,
                query: GenreQuery,
            ): DatasourceResult<List<Genre>> {
                // 仅第二次调用是陈旧命中后的后台刷新；在此完成采样，首个 miss 不参与采样。
                if (calls.incrementAndGet() == 2) {
                    refreshTrace.complete(currentTraceId())
                }
                return baseDatasource.genres(session, query)
            }
        }
        val logger = RecordingAppLogger()
        var currentTime = 0L
        // 后台刷新走真实 Dispatchers.Default（与产品 refreshScope 同类的真实线程池语义）
        val refreshJob = SupervisorJob()
        val realRefreshScope = CoroutineScope(refreshJob + Dispatchers.Default)
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            logger = logger,
            clock = { currentTime },
            cacheMaxAgeMs = 1000L,
            refreshScope = realRefreshScope,
        )
        val query = GenreQuery(serverId, libraryId)
        try {
            // 首次加载：miss（同步完成，不触发后台刷新）
            assertSuccess(fixture.repository.genres(query))
            val missLog = logger.entries.first { it.context?.extras?.get(LogContext.EXTRA_CACHE_RESULT) == LogContext.CACHE_RESULT_MISS }
            assertNotNull(missLog.traceId, "未命中日志应有 traceId")

            // 推进时间到缓存过期
            currentTime = 2000L

            // 第二次加载：hit_stale，触发后台刷新
            assertSuccess(fixture.repository.genres(query))
            val staleLog = logger.entries.single { it.context?.extras?.get(LogContext.EXTRA_CACHE_RESULT) == LogContext.CACHE_RESULT_HIT_STALE }
            val parentTraceId = staleLog.traceId
            assertNotNull(parentTraceId, "staleLog 应捕获到父操作 traceId")

            // 验证：后台刷新中 datasource 看到的 traceId 等于父操作的 traceId。
            // await 仅保证「采样已完成」；真实 null 会作为完成值返回并在这里失败，而不是被当成「尚未采样」。
            assertEquals(parentTraceId, refreshTrace.await(), "后台刷新应继承父操作的 traceId")
            refreshJob.children.toList().forEach { it.join() }
            assertEquals(2, calls.get(), "仅首次 miss 与陈旧命中刷新可以调用 datasource")
        } finally {
            withContext(NonCancellable) {
                refreshJob.cancelAndJoin()
                fixture.driver.close()
            }
        }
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
        isFavorite = true,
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
        // 队列 store 自己的存储上下文（ADR-0051 v1.2），与仓储的 storageContext 分开传：
        // 本仓储的入队路径（setFavorite）先经仓储的 withStorageErrorMapping，再进 store 的存储块。
        // 默认 EmptyCoroutineContext 与「本参数不存在」等价；生产值 Dispatchers.IO 见 DataModule。
        pendingOperationStorageContext: CoroutineContext = EmptyCoroutineContext,
        dataChangeBus: DataChangeBus = RealDataChangeBus(),
        statementRecorder: SqlStatementRecorder? = null,
        driverFactory: () -> JdbcSqliteDriver = { JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY) },
        // CT.1（ADR-0075）提交分段测量的单调时间源。默认用生产实现；用例传可控时间源，
        // 从而在不 sleep、不看真实耗时的前提下核对每个阶段键的纳秒区间。
        monotonicClock: () -> Long = ::currentMonotonicNanos,
        // CT.1：协调器可由用例持有，才能在飞请求期间作废 generation（生产由 DataModule 接线）。
        inFlightCoordinator: CacheInFlightCoordinator = CacheInFlightCoordinator(),
        initializedDriver: SqlDriver? = null,
    ): Fixture {
        val driver = initializedDriver ?: driverFactory().also { YanamixCache.Schema.create(it) }
        // 缓存与共享根清理组件共用同一个（被记录器包装后的）driver：绕过包装器会让 GC SQL
        // 在记录器与断言之外执行。无记录器时直接用 driver，沿用原有约定，不是 GC 降级。
        val cacheDriver = statementRecorder?.wrap(driver) ?: driver
        val cache = YanamixCache(cacheDriver)
        val sharedScopeMediaGc = SharedScopeMediaGc(cacheDriver)
        val sqlCacheLifecycle = SqlCacheLifecycle(cache, inFlightCoordinator = inFlightCoordinator)
        val pendingOperationStore = PendingOperationStore(
            cache,
            clock,
            logger,
            storageContext = pendingOperationStorageContext,
        )
        if (withSession) writeStoredSession(settingsStore, tokenStore)
        return Fixture(
            repository = CachingMediaRepository(
                datasource = datasource,
                sqlCacheLifecycle = sqlCacheLifecycle,
                sharedScopeMediaGc = sharedScopeMediaGc,
                settingsStore = settingsStore,
                tokenStore = tokenStore,
                refreshScope = refreshScope,
                dataChangeBus = dataChangeBus,
                clock = clock,
                cacheMaxAgeMs = cacheMaxAgeMs,
                logger = logger,
                pendingOperationStore = pendingOperationStore,
                storageContext = storageContext,
                monotonicClock = monotonicClock,
                inFlightCoordinator = inFlightCoordinator,
            ),
            cache = cache,
            sqlCacheLifecycle = sqlCacheLifecycle,
            sharedScopeMediaGc = sharedScopeMediaGc,
            driver = driver,
            datasource = datasource,
            pendingOperationStore = pendingOperationStore,
            settingsStore = settingsStore,
            tokenStore = tokenStore,
            dataChangeBus = dataChangeBus,
            inFlightCoordinator = inFlightCoordinator,
        )
    }

    private suspend fun writeStoredSession(
        settingsStore: SettingsStore,
        tokenStore: TokenStore,
        userId: String = "user-1",
        sessionId: String = "session-1",
        token: String = "token-1",
    ) {
        settingsStore.writeString(
            "emby.servers",
            """
            {"servers":[{"id":"${serverId.value}","name":"Demo","baseUrl":"https://example.test","type":"Emby","session":{"sessionId":"$sessionId","userId":"$userId","userName":"Demo"}}]}
            """.trimIndent(),
        )
        tokenStore.write(RealServerRepository.tokenKey(serverId), token)
    }

    private fun <T> assertSuccess(result: DomainResult<T>): T = assertIs<DomainResult.Success<T>>(result).value

    /**
     * T4：等业务锁被取消 —— 已开始的阶段保留中断耗时，后续阶段不存在，原 CancellationException 照常传播。
     *
     * 构造：一条归属写入被测试侧 SQL 门卡在事务里，因而**确实持有** `cacheWriteMutex`；被测的 browse
     * 提交于是停在等锁那一步。取消只可能落在锁上——`browse` 返回之后到 `withLock` 之间不再有别的挂起点。
     *
     * 「协调器入口等待中取消」是**另一条**形状，CT.1 曾据「登记参与者时取过 state.mutex」推断它
     * 结构性不可达，该推断已被 CT.1a 撤回（登记与提交是两次取锁，中间可被同 identity 的另一个生产者
     * 插入）。它现在由
     * [cancellationWhileWaitingForCoordinatorStateLockKeepsCoordinatorEntryPartial] 确定性地覆盖。
     */
    @Test
    fun cancellationWhileWaitingForBusinessLockKeepsPartialPhaseAndSkipsWrite() = runTest {
        val step = 1_000_000L
        val item = mediaItem("timing-cancel", "Timing Cancel")
        val executor = Executors.newFixedThreadPool(2) { runnable -> Thread(runnable, "ct1-lock") }
        val mutationSqlEntered = CompletableDeferred<Unit>()
        val mutationSqlGate = CompletableDeferred<Unit>()
        val recorder = SqlStatementRecorder(onExecute = { sql ->
            if (sql.contains("ItemLibraryAttribution")) {
                mutationSqlEntered.complete(Unit)
                // 测试线程持锁期间在这里阻塞：只有它挡住了被测提交。
                runBlocking { mutationSqlGate.await() }
            }
        })
        val browseReturned = CompletableDeferred<Unit>()
        val base = CountingMediaDatasource()
        val datasource = object : MediaDatasource by base {
            override suspend fun libraries(
                session: DatasourceAuthSession,
                query: LibraryQuery,
            ): DatasourceResult<List<LibrarySummary>> {
                val result = base.libraries(session, query)
                browseReturned.complete(Unit)
                return result
            }
        }
        val logger = RecordingAppLogger()
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            logger = logger,
            storageContext = executor.asCoroutineDispatcher(),
            statementRecorder = recorder,
            monotonicClock = StepNanoClock(step),
        )

        // 先占住 cacheWriteMutex。
        val holder = backgroundScope.launch {
            fixture.repository.cacheItemLibraryAttribution(serverId, mapOf(item.ref.mediaId to libraryId))
        }
        mutationSqlEntered.await()

        val thrown = AtomicReference<Throwable?>()
        val attempt = launch {
            try {
                fixture.repository.libraries(LibraryQuery(serverId, cachePolicy = CachePolicy.ForceRefresh))
            } catch (error: Throwable) {
                thrown.set(error)
                throw error
            }
        }
        browseReturned.await()
        // 此刻被测协程已推进到等锁：等它真正挂起在 Mutex.lock() 上再取消，然后等它跑完,
        // 这样取消落在「等锁」而不是别处，也不依赖虚拟时间的推进时机。
        testScheduler.runCurrent()
        attempt.cancel()
        attempt.join()

        val extras = commitTimingExtras(
            commitTimingSummaries(logger).singleOrNull()
                ?: error("没有汇总记录；thrown=${thrown.get()}；日志=" + logger.entries.map { it.message }),
        )
        assertEquals(
            LogContext.CACHE_TIMING_OUTCOME_CANCELLED,
            extras[LogContext.CACHE_TIMING_OUTCOME],
            "取消必须被观察为取消，而不是被吞成别的结果；thrown=${thrown.get()}",
        )
        val cancellation = assertIs<CancellationException>(thrown.get())
        assertTrue(attempt.isCancelled)
        assertNotNull(cancellation, "原 CancellationException 必须原样传播")
        assertEquals(
            "JobCancellationException",
            extras[LogContext.CACHE_TIMING_ERROR_KIND],
            "取消必须与失败区分开: $extras",
        )
        assertTrue(extras.hasTiming("coordinator_enter_ns"), "拒绝/取消不代表没进过协调器: $extras")
        assertTrue(extras.hasTiming("session_check_ns"))
        // open → wait_start → call_end（等锁取消，从未进入锁内）→ close：4 次取时 = 3 个步长。
        // 多出来的两次取时是 CT.4 的锁尝试记录（`cache.write_lock.*`），它不移动 CT.1 的起止，
        // 只是步进时钟把观测自身的取时也算进了这一段。
        assertEquals(
            3 * step,
            extras.timingNs("business_lock_wait_ns"),
            "已开始但被取消的阶段必须保留截至退出的耗时: $extras",
        )
        assertTrue(
            extras[LogContext.CACHE_TIMING_INTERRUPTED]?.contains("business_lock_wait_ns") == true,
            "被打断的阶段必须列进 interrupted: $extras",
        )
        assertFalse(extras.hasTiming("write_ns"), "没拿到锁就不得有 write 阶段: $extras")
        assertFalse(extras.hasTiming("tx_enter_ns"))
        assertTimingLayerIdentities(extras)

        mutationSqlGate.complete(Unit)
        holder.join()
        executor.shutdownNow()
    }

    /**
     * 单 `.12` 的提交阶段诊断面包屑。按消息前缀筛而不是按 extras：它刻意不写任何 extras（诊断埋点，
     * 查明原因后即由后续单决定去留），没有可筛的键。前缀错了会被 [staleRefreshLogsCommitPhaseBreadcrumbBeforeTerminal]
     * 的「恰好一条」断言抓住，本函数不会静默变成永远返回空列表。
     */
    private fun commitPhaseBreadcrumbs(logger: RecordingAppLogger): List<RecordingAppLogger.Entry> =
        logger.entries.filter { it.message.startsWith("后台刷新已取得服务器数据，进入缓存提交") }

    /**
     * T7：嵌套 membership —— 第二层只记外层事务，内层条目写入的第三、四层归入外层事务体，
     * 详情写入与对账这类未细分部分落在 body_other；事务个数不变。
     */
    @Test
    fun membershipCommitKeepsSecondLayerOnTheOuterTransactionOnly() = runTest {
        val item = mediaItem("timing-membership", "Timing Membership")
        val recorder = SqlStatementRecorder()
        val logger = RecordingAppLogger()
        val clock = StepNanoClock()
        val fixture = fixture(
            datasource = CountingMediaDatasource(
                browseItems = listOf(item),
                watchHistoryItems = listOf(item),
                favoriteResults = emptyList(),
            ),
            withSession = true,
            logger = logger,
            statementRecorder = recorder,
            monotonicClock = clock,
        )

        assertSuccess(fixture.repository.synchronizeLibraryMembership(serverId))

        val extras = commitTimingExtras(commitTimingSummaries(logger).single())
        assertEquals(CommitWritePath.Membership.logValue, extras[LogContext.CACHE_TIMING_PATH])
        assertEquals(LogContext.CACHE_TIMING_COVERAGE_MEMBERSHIP_BODY, extras[LogContext.CACHE_TIMING_COVERAGE])
        assertEquals("1", extras[LogContext.CACHE_TIMING_ITEMS_WRITE_CALLS])
        // 内层条目写入的第三/四层确实在：否则「嵌套」只剩一层，用例会退化成假绿。
        assertTrue(extras.hasTiming("body_rows_ns"), "内层条目写入的第三层必须在: $extras")
        assertTrue(extras.hasTiming("gc_scope_total_ns"), "内层的作用域 GC 也必须在: $extras")
        assertTrue(
            requireNotNull(extras.timingNs("body_other_ns")) > 0,
            "详情写入与对账属于未细分部分，必须落在非零的 body_other: $extras",
        )
        assertTimingLayerIdentities(extras)

        // 事务个数不变：SQLDelight 的嵌套事务不产生物理语句（只有最外层 newTransaction 会
        // beginTransaction），故「内层条目写入」不得在语句层面多出第二条事务边界。
        assertTrue(
            recorder.statements.none { it.sql.contains("SAVEPOINT") },
            "不得为了让内层看起来独立而引入 SAVEPOINT",
        )
    }

    /**
     * T8：不同尝试不串线 —— 连续两次提交各自一条记录、互不继承；材料器旁路**不产生**记录，
     * 也不把它的写入计进任何一次尝试。
     */
    @Test
    fun separateAttemptsDoNotShareTimingStateAndMaterializerBypassProducesNone() = runTest {
        val detail = fullDetail()
        val episodeRef = MediaRef(serverId, detail.episodes.first().id)
        val browseItem = mediaItem("timing-attempt", "Timing Attempt")
        val datasource = CountingMediaDatasource(
            browseItems = listOf(browseItem),
            detailResult = detail,
        )
        val logger = RecordingAppLogger()
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            logger = logger,
            monotonicClock = StepNanoClock(),
        )

        assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId)))
        val first = commitTimingExtras(commitTimingSummaries(logger).single())

        // 候选旁路：PendingOperationStore 的 episodeSummaryMaterializer 会走 writeCachedItems，
        // 但它不属于任何 commitRefresh，故一条耗时记录都不该产生。
        assertSuccess(fixture.repository.details(detail.ref))
        logger.entries.clear()
        assertSuccess(fixture.repository.setFavorite(episodeRef, favorite = true))
        assertEquals(
            emptyList(),
            commitTimingSummaries(logger),
            "材料器旁路不得伪造提交尝试记录: " + logger.entries.map { it.message },
        )

        // 第二次真实提交：记录独立，规模字段不继承上一条（上一条 items_size=1）。
        logger.entries.clear()
        datasource.browseItems = listOf(browseItem, mediaItem("timing-attempt-2", "Timing Attempt Two"))
        assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId, cachePolicy = CachePolicy.ForceRefresh)))
        val second = commitTimingExtras(commitTimingSummaries(logger).single())
        assertEquals("2", second[LogContext.CACHE_TIMING_ITEMS_SIZE], "规模字段按本次尝试独立记录")
        assertEquals("1", second[LogContext.CACHE_TIMING_ITEMS_WRITE_CALLS], "旁路上的那次写入不得计入本尝试")
        assertEquals("1", second[LogContext.CACHE_TIMING_PREVIOUS_MEDIA_IDS_SIZE], "上一次快照只有 1 条")
        assertEquals("1", first[LogContext.CACHE_TIMING_ITEMS_SIZE])
        assertEquals(1L, fixture.driver.singleLong("SELECT COUNT(*) FROM CachedMediaDetail WHERE media_id = 'series-1'"))
    }

    /**
     * CT.1：以**生产桌面驱动**承载仓储，并经其既有 `connect` 接缝注入测试侧 JDBC 代理。
     *
     * 为什么不能只用默认 `fixture`：默认创建 `JdbcSqliteDriver`，而工单要求 BEGIN / COMMIT 失败
     * 必须发生在**真实的** `BEGIN IMMEDIATE TRANSACTION` / `END TRANSACTION` 语句上，而不是某个测试
     * 替身的行为里。代理只拦 `prepareStatement`，其余调用原样转发给真连接；生产代码一行不改。
     */
    private class Ct1SerializedDriver(private val failureFor: (String) -> Throwable? = { null }) {
        private val database = createTempDirectory("ct1-serialized").resolve("cache.db").toFile()
        private val connections = java.util.concurrent.CopyOnWriteArrayList<Connection>()

        /** JDBC 侧看到的语句序列（驱动自身的事务语句走 `prepareStatement`，不过这层就看不到）。 */
        val statements = java.util.concurrent.CopyOnWriteArrayList<String>()

        /** 驱动自己的日志（BEGIN/COMMIT 失败记录）与仓储日志分开，避免互相干扰断言。 */
        val driverLogger = RecordingAppLogger()

        val driver: SerializedWriteSqliteDriver = SerializedWriteSqliteDriver(
            databaseFile = database,
            logger = driverLogger,
            connect = { url, properties ->
                val real = DriverManager.getConnection(url, properties)
                connections += real
                proxied(real)
            },
        )

        private fun proxied(real: Connection): Connection = Proxy.newProxyInstance(
            Connection::class.java.classLoader,
            arrayOf(Connection::class.java),
        ) { _, method, args ->
            if (method.name == "prepareStatement" || method.name == "prepareCall") {
                (args?.firstOrNull() as? String)?.let { sql ->
                    statements += sql
                    failureFor(sql)?.let { throw it }
                }
            }
            try {
                method.invoke(real, *(args ?: emptyArray()))
            } catch (error: InvocationTargetException) {
                throw error.targetException
            }
        } as Connection

        fun close() {
            driver.close()
        }
    }

    private class Ct1SerializedFixture(
        val repository: CachingMediaRepository,
        val cache: YanamixCache,
        val settingsStore: SettingsStore,
        val tokenStore: TokenStore,
        val driver: SerializedWriteSqliteDriver,
    )

    private suspend fun TestScope.ct1SerializedFixture(
        harness: Ct1SerializedDriver,
        datasource: MediaDatasource,
        logger: AppLogger?,
        monotonicClock: () -> Long,
    ): Ct1SerializedFixture {
        YanamixCache.Schema.create(harness.driver)
        val cache = YanamixCache(harness.driver)
        val settingsStore = MemorySettingsStore()
        val tokenStore = MemoryTokenStore()
        writeStoredSession(settingsStore, tokenStore)
        val repository = CachingMediaRepository(
            datasource = datasource,
            sqlCacheLifecycle = SqlCacheLifecycle(cache),
            // CT.5d：与 YanamixCache 共用 harness.driver。Ct1SerializedDriver 本身不改。
            sharedScopeMediaGc = SharedScopeMediaGc(harness.driver),
            settingsStore = settingsStore,
            tokenStore = tokenStore,
            refreshScope = backgroundScope,
            dataChangeBus = RealDataChangeBus(),
            clock = { 1_000L },
            cacheMaxAgeMs = 12 * 60 * 60 * 1000L,
            logger = logger,
            pendingOperationStore = null,
            storageContext = EmptyCoroutineContext,
            monotonicClock = monotonicClock,
        )
        return Ct1SerializedFixture(repository, cache, settingsStore, tokenStore, harness.driver)
    }

    /**
     * T5：事务进入（`BEGIN IMMEDIATE TRANSACTION`）失败 —— `tx_enter` 有耗时并标 interrupted，
     * `tx_body` 与 `tx_exit` **不存在**（不是 0），原异常不变，仍是一条失败汇总。
     */
    @Test
    fun transactionEnterFailureKeepsTxEnterAndDropsBodyAndExit() = runTest {
        val step = 1_000_000L
        val harness = Ct1SerializedDriver { sql ->
            if (sql == "BEGIN IMMEDIATE TRANSACTION") SQLException("ct1 begin failure") else null
        }
        val logger = RecordingAppLogger()
        val fixture = ct1SerializedFixture(
            harness = harness,
            datasource = CountingMediaDatasource(),
            logger = logger,
            monotonicClock = StepNanoClock(step),
        )
        try {
            val error = assertFailure(fixture.repository.libraries(LibraryQuery(serverId)))
            val failure = assertIs<DomainError.StorageFailure>(error)
            assertEquals("ct1 begin failure", failure.cause, "原异常必须原样保留")

            val summaries = commitTimingSummaries(logger)
            assertEquals(1, summaries.size, "失败尝试仍恰好一条汇总")
            val extras = commitTimingExtras(summaries.single())
            assertEquals(LogContext.CACHE_TIMING_OUTCOME_FAILED, extras[LogContext.CACHE_TIMING_OUTCOME])
            assertEquals("SQLException", extras[LogContext.CACHE_TIMING_ERROR_KIND])
            assertTrue(extras.hasTiming("tx_enter_ns"), "BEGIN 失败仍测到了进入事务那一段: $extras")
            assertEquals(step, extras.timingNs("tx_enter_ns"))
            assertTrue(
                extras[LogContext.CACHE_TIMING_INTERRUPTED]?.contains("tx_enter_ns") == true,
                "进入失败属于「已进入但被打断」: $extras",
            )
            assertFalse(extras.hasTiming("tx_body_ns"), "lambda 从未执行，不得补 0: $extras")
            assertFalse(extras.hasTiming("tx_exit_ns"), "lambda 从未执行，不得补 0: $extras")
            assertTimingLayerIdentities(extras)
        } finally {
            harness.close()
        }
    }

    /**
     * T6：`COMMIT`（`END TRANSACTION`）失败 —— `tx_body` 与 `tx_exit` 都有值，`tx_exit` 覆盖回滚与
     * 连接清理；失败**不表示**数据没提交，故只断言阶段与异常，不对「必然未提交」下结论。
     */
    @Test
    fun commitFailureKeepsBodyAndExitPhases() = runTest {
        val step = 1_000_000L
        val harness = Ct1SerializedDriver { sql ->
            if (sql == "END TRANSACTION") SQLException("ct1 commit failure") else null
        }
        val logger = RecordingAppLogger()
        val fixture = ct1SerializedFixture(
            harness = harness,
            datasource = CountingMediaDatasource(),
            logger = logger,
            monotonicClock = StepNanoClock(step),
        )
        try {
            val error = assertFailure(fixture.repository.libraries(LibraryQuery(serverId)))
            val failure = assertIs<DomainError.StorageFailure>(error)
            assertEquals("ct1 commit failure", failure.cause, "原异常必须原样保留")

            val extras = commitTimingExtras(commitTimingSummaries(logger).single())
            assertEquals(LogContext.CACHE_TIMING_OUTCOME_FAILED, extras[LogContext.CACHE_TIMING_OUTCOME])
            assertEquals(step, extras.timingNs("tx_enter_ns"))
            assertEquals(step, extras.timingNs("tx_body_ns"), "事务体已跑完，必须留值")
            assertEquals(step, extras.timingNs("tx_exit_ns"), "提交失败的处理仍属于 tx_exit，不能省略")
            assertTrue(
                extras[LogContext.CACHE_TIMING_INTERRUPTED]?.contains("tx_exit_ns") == true,
                "提交失败必须把 tx_exit 标成被打断: $extras",
            )
            assertTimingLayerIdentities(extras)
        } finally {
            harness.close()
        }
    }

    /**
     * T6：事务体抛异常（随后回滚与清理）—— `tx_body` 与 `tx_exit` 都有值，业务异常照常返回。
     *
     * 注入点在测试侧的语句钩子里（对指定表建 ABORT 触发器），属测试侧故障注入，不改生产代码。
     */
    @Test
    fun transactionBodyFailureKeepsPartialBodyAndExitPhases() = runTest {
        val step = 1_000_000L
        val logger = RecordingAppLogger()
        val fixture = fixture(
            datasource = CountingMediaDatasource(libraryItems = listOf(library("library-1", "User One"))),
            withSession = true,
            logger = logger,
            monotonicClock = StepNanoClock(step),
        )
        fixture.driver.execute(
            null,
            "CREATE TRIGGER ct1_body_abort BEFORE INSERT ON CachedLibrary " +
                "BEGIN SELECT RAISE(ABORT, 'ct1 body failure'); END;",
            0,
            null,
        )

        val error = assertFailure(fixture.repository.libraries(LibraryQuery(serverId)))
        assertTrue(
            error.toString().contains("ct1 body failure"),
            "原业务异常必须保留: $error",
        )

        val extras = commitTimingExtras(commitTimingSummaries(logger).single())
        assertEquals(LogContext.CACHE_TIMING_OUTCOME_FAILED, extras[LogContext.CACHE_TIMING_OUTCOME])
        assertEquals(step, extras.timingNs("tx_enter_ns"))
        assertEquals(step, extras.timingNs("tx_body_ns"), "事务体已进入，异常退出仍要留耗时")
        assertEquals(step, extras.timingNs("tx_exit_ns"), "回滚与清理属于 tx_exit，不能省略")
        assertTrue(extras[LogContext.CACHE_TIMING_INTERRUPTED]?.contains("tx_body_ns") == true)
        assertTimingLayerIdentities(extras)
    }

    /**
     * T6：提交之后的 SQLDelight 通知抛异常 —— 数据**已经提交**，但业务路径仍抛异常。
     *
     * 这正是「调用级 outcome 不等于物理提交结果」的实证：记录里是 `failed`，库里却查得到那一行。
     */
    @Test
    fun listenerFailureAfterCommitIsRecordedAsFailedWhileDataIsCommitted() = runTest {
        val step = 1_000_000L
        val logger = RecordingAppLogger()
        val fixture = fixture(
            datasource = CountingMediaDatasource(libraryItems = listOf(library("library-1", "User One"))),
            withSession = true,
            logger = logger,
            monotonicClock = StepNanoClock(step),
        )
        fixture.driver.addListener("CachedLibrary") {
            throw IllegalStateException("ct1 listener failure")
        }

        val error = assertFailure(fixture.repository.libraries(LibraryQuery(serverId)))
        assertTrue(error.toString().contains("ct1 listener failure"), "原异常必须保留: $error")

        // 提交已完成：数据确实落库。故 failed **不**表示数据没提交，本单不做该推断。
        assertEquals(
            1L,
            fixture.driver.singleLong("SELECT COUNT(*) FROM CachedLibrary WHERE cache_key LIKE 'libraries:%'"),
            "通知发生在提交之后，数据应已落库",
        )
        val extras = commitTimingExtras(commitTimingSummaries(logger).single())
        assertEquals(LogContext.CACHE_TIMING_OUTCOME_FAILED, extras[LogContext.CACHE_TIMING_OUTCOME])
        assertEquals(step, extras.timingNs("tx_body_ns"))
        assertEquals(step, extras.timingNs("tx_exit_ns"), "通知与 afterCommit 都在 tx_exit 之内")
        assertTrue(extras[LogContext.CACHE_TIMING_INTERRUPTED]?.contains("tx_exit_ns") == true)
        assertTimingLayerIdentities(extras)
    }

    /** T11：时间源/记录校验自身出错时，业务返回与落库都不变，且不输出看似正常的样本。 */
    @Test
    fun clockFailureDoesNotChangeBusinessResultAndIsFlagged() = runTest {
        val item = mediaItem("timing-clockfail", "Timing Clock Failure")
        val logger = RecordingAppLogger()
        val fixture = fixture(
            datasource = CountingMediaDatasource(browseItems = listOf(item)),
            withSession = true,
            logger = logger,
            // 每次取时都抛：测量全程失效，但仓储不得因此改变结果或抛异常。
            monotonicClock = { throw IllegalStateException("ct1 clock down") },
        )

        val browsed = assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId)))

        assertEquals(listOf(item.ref), browsed.map { it.ref }, "测量失败不得改变业务结果")
        assertEquals(
            1L,
            fixture.driver.singleLong(
                "SELECT COUNT(*) FROM CachedMediaItemContribution WHERE media_id = 'timing-clockfail'",
            ),
            "测量失败不得改变落库",
        )
        val extras = commitTimingExtras(commitTimingSummaries(logger).single())
        assertEquals("true", extras[LogContext.CACHE_TIMING_MEASUREMENT_INVALID])
        assertEquals("clock_error:IllegalStateException", extras[LogContext.CACHE_TIMING_INVALID_REASON])
        assertFalse(extras.keys.any { it.endsWith("_ns") }, "无效测量不得输出看似正常的耗时数据: $extras")
    }

    /** T11：汇总 logger 自己抛异常 —— 不递归、不重试、不覆盖业务结果或原异常。 */
    @Test
    fun failingSummaryLoggerDoesNotChangeBusinessResultOrOriginalException() = runTest {
        val item = mediaItem("timing-logfail", "Timing Log Failure")
        val logger = RecordingAppLogger { message ->
            if (message.startsWith("缓存提交阶段耗时")) throw IllegalStateException("ct1 logger down")
        }
        val datasource = CountingMediaDatasource(browseItems = listOf(item))
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            logger = logger,
            monotonicClock = StepNanoClock(),
        )

        // 成功路径：业务返回与落库都不变。
        val browsed = assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId)))
        assertEquals(listOf(item.ref), browsed.map { it.ref })
        assertEquals(
            1L,
            fixture.driver.singleLong(
                "SELECT COUNT(*) FROM CachedMediaItemContribution WHERE media_id = 'timing-logfail'",
            ),
        )
        // 汇总只**尝试**发一条：注入的失败不得引发递归重试。
        assertEquals(1, logger.entries.count { it.message.startsWith("缓存提交阶段耗时") })

        // 失败路径：原业务错误必须原样保留，不得被汇总日志的失败顶替。
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val base = CountingMediaDatasource()
        val blocking = object : MediaDatasource by base {
            override suspend fun libraries(
                session: DatasourceAuthSession,
                query: LibraryQuery,
            ): DatasourceResult<List<LibrarySummary>> {
                entered.complete(Unit)
                release.await()
                return DatasourceResult.Success(listOf(library("library-1", "User One")))
            }
        }
        val failingLogger = RecordingAppLogger { message ->
            if (message.startsWith("缓存提交阶段耗时")) throw IllegalStateException("ct1 logger down")
        }
        val failingFixture = fixture(
            datasource = blocking,
            withSession = true,
            logger = failingLogger,
            monotonicClock = StepNanoClock(),
        )
        val request = async { failingFixture.repository.libraries(LibraryQuery(serverId)) }
        entered.await()
        writeStoredSession(failingFixture.settingsStore, failingFixture.tokenStore, userId = "user-2")
        release.complete(Unit)

        val error = assertFailure(request.await())
        assertIs<DomainError.ExternalFailure>(error)
        assertEquals(
            "Cache refresh result was superseded before commit.",
            error.message,
            "原业务错误不得被日志基础设施的失败顶替",
        )
    }

    // ------------------------------------------------------------------
    // CT.1（ADR-0075）：一次提交尝试的分段耗时记录。
    //
    // 组件层算术在 CacheCommitTimingTest（commonTest，手动时钟逐键核对）；这里钉的是**生产接线**：
    // 真实仓储跑出来的 extras 里，哪些键在、哪些键不在、各层恒等式是否成立，以及拒绝/取消/失败
    // 三类路径与旁路调用不会互相串线。
    //
    // 时间源用 StepNanoClock：每次取时前进固定步长，因此「开关各取时一次」的叶子阶段**恰好等于
    // 一个步长**。这不是近似——它逐键钉住区间落在哪里，边界写错（少取一次/多取一次）立刻不等。
    // ------------------------------------------------------------------

    /** 步进单调时钟：每次取时前进 [stepNs]。取时次数与阶段边界一一对应，故断言与机器快慢无关。 */
    private class StepNanoClock(
        val stepNs: Long = 1_000_000L,
        // 起点。默认 0 沿用既有用例；CT.4.1 的坐标用例刻意传一个**非 0、也非步长整数倍**的起点，
        // 这样「每条记录各自归零」或「拿差值当坐标」的实现会在原值断言上立刻暴露。
        val startNs: Long = 0L,
        // 每次取时后的额外动作，参数是累计取时次数。并发用例用它把「第二次尝试已经取到 wait_start」
        // 变成可等待的**正向到达证据**（第几次读数是哪条协程的边界由门闩保证），从而不必靠 sleep
        // 或固定毫秒阈值证明并发。
        private val onRead: (Int) -> Unit = {},
    ) : () -> Long {
        private val sequence = AtomicInteger()
        val reads: Int get() = sequence.get()

        override fun invoke(): Long {
            // 回调会放行另一个线程。先取得本次序号，不能在回调后读到对方推进的时间。
            val index = sequence.incrementAndGet()
            onRead(index)
            return startNs + index * stepNs
        }
    }

    /**
     * 只让**第 [failOnRead] 次**取时抛异常的单调时钟（其余读数按 [StepNanoClock] 步进）。
     *
     * CT.4.1 的单端点失败用例用它：四个边界各取时一次，故第 k 次读数就是第 k 个边界——一次只坏一个
     * 端点，从而能断言「只省略失败端点及依赖它的区间，其余端点与区间照常输出」。
     */
    private class FailingReadNanoClock(
        private val failOnRead: Int,
        private val stepNs: Long = 1_000_000L,
        private val startNs: Long = 0L,
    ) : () -> Long {
        private val delegate = StepNanoClock(stepNs = stepNs, startNs = startNs)

        override fun invoke(): Long {
            val value = delegate()
            if (delegate.reads == failOnRead) throw IllegalStateException("clock exploded on read $failOnRead")
            return value
        }
    }

    private fun commitTimingSummaries(
        logger: RecordingAppLogger,
    ): List<RecordingAppLogger.Entry> =
        logger.entries.filter { it.message.startsWith("缓存提交阶段耗时") }

    private fun commitTimingExtras(entry: RecordingAppLogger.Entry): Map<String, String> =
        requireNotNull(entry.context?.extras) { "汇总记录必须带 extras" }

    private fun Map<String, String>.timingNs(suffix: String): Long? =
        this[LogContext.CACHE_TIMING_PREFIX + suffix]?.toLong()

    private fun Map<String, String>.hasTiming(suffix: String): Boolean =
        containsKey(LogContext.CACHE_TIMING_PREFIX + suffix)

    /** SQL 文本比较前的规范化：去首尾空白并把所有连续空白压成一个空格（换行/缩进不参与比较）。 */
    private fun normalizeSql(sql: String): String = sql.trim().replace(Regex("\\s+"), " ")

    /**
     * 是否为「未引用图片 GC」（`deleteUnreferencedImages`）。
     *
     * 提交体里还有一条**按来源键删图片**的语句（`deleteBySourceKey`），它与 GC 一样以
     * `DELETE FROM CachedMediaImage` 开头；两者只能靠「是否引用 CachedMediaItem」区分——
     * 未引用 GC 的 owner 集合取自 CachedMediaItem，按来源键删除的不引用。
     */
    private fun isUnreferencedImageGcSql(sql: String): Boolean =
        sql.startsWith("DELETE FROM CachedMediaImage WHERE server_id = ? AND user_id = ?") &&
            sql.contains("CachedMediaItem")

    /** 逐层恒等式：父项 = 该层直接子项之和 + 该层余项。任一层不成立即抛。 */
    private fun assertTimingLayerIdentities(extras: Map<String, String>) {
        fun require(suffix: String): Long =
            requireNotNull(extras.timingNs(suffix)) { "缺少阶段键 $suffix: $extras" }

        assertEquals(
            require("total_ns"),
            listOf("coordinator_enter_ns", "session_check_ns", "business_lock_wait_ns", "write_ns")
                .mapNotNull { extras.timingNs(it) }.sum() + require("unaccounted_ns"),
            "第一层恒等式不成立: $extras",
        )
        if (extras.hasTiming("write_ns")) {
            assertEquals(
                require("write_ns"),
                listOf("tx_enter_ns", "tx_body_ns", "tx_exit_ns").mapNotNull { extras.timingNs(it) }.sum() +
                    require("write_other_ns"),
                "第二层恒等式不成立: $extras",
            )
        }
        if (extras.hasTiming("tx_body_ns")) {
            assertEquals(
                require("tx_body_ns"),
                listOf(
                    "body_rows_ns", "body_reproject_ns", "body_retire_versions_ns",
                    "gc_scope_total_ns", "gc_commits_ns", "body_metadata_ns",
                ).mapNotNull { extras.timingNs(it) }.sum() + require("body_other_ns"),
                "第三层恒等式不成立: $extras",
            )
        }
        if (extras.hasTiming("gc_scope_total_ns")) {
            assertEquals(
                require("gc_scope_total_ns"),
                listOf(
                    "gc_contribution_ns", "gc_media_item_ns", "gc_user_state_ns", "gc_image_ns",
                ).mapNotNull { extras.timingNs(it) }.sum() + require("gc_scope_other_ns"),
                "第四层恒等式不成立: $extras",
            )
        }
        assertFalse(
            extras.containsKey(LogContext.CACHE_TIMING_MEASUREMENT_INVALID),
            "层级算术出现负余项等缺陷时必须标 invalid，本次记录却是正常样本: $extras",
        )
    }

    @Test
    fun successfulItemsCommitEmitsExactlyOneTimingSummary() = runTest {
        val item = mediaItem("timing-browse", "Timing Browse")
        val logger = RecordingAppLogger()
        val fixture = fixture(
            datasource = CountingMediaDatasource(browseItems = listOf(item)),
            withSession = true,
            logger = logger,
            monotonicClock = StepNanoClock(),
        )

        val browsed = assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId)))

        // 计时不得改变数据结果：返回值与落库都保持原样。
        assertEquals(listOf(item.ref), browsed.map { it.ref })
        assertEquals(
            1L,
            fixture.driver.singleLong(
                "SELECT COUNT(*) FROM CachedMediaItemContribution WHERE media_id = 'timing-browse'",
            ),
        )

        val summaries = commitTimingSummaries(logger)
        assertEquals(
            1,
            summaries.size,
            "一次提交尝试恰好一条汇总: " +
                logger.entries.map { "${it.level}|${it.message}" },
        )
        val entry = summaries.single()
        assertEquals(LogLevel.Verbose, entry.level, "汇总走 Verbose，避免给正常路径加噪声")
        assertEquals("CachingMediaRepository", entry.tag)
        val extras = commitTimingExtras(entry)
        assertEquals(LogContext.CACHE_TIMING_OUTCOME_COMPLETED, extras[LogContext.CACHE_TIMING_OUTCOME])
        assertEquals(CommitWritePath.Items.logValue, extras[LogContext.CACHE_TIMING_PATH])
        assertEquals(CachedContentKind.Browse.name, extras[LogContext.EXTRA_CACHE_KIND])
        assertEquals(CacheRefreshIntent.DefaultMiss.name, extras[LogContext.EXTRA_CACHE_INTENT])
        assertEquals(LogContext.CACHE_TIMING_COVERAGE_ITEMS_BODY, extras[LogContext.CACHE_TIMING_COVERAGE])
        assertEquals(CacheCommitTiming.VERSION, extras[LogContext.CACHE_TIMING_VERSION])
        assertEquals("1", extras[LogContext.CACHE_TIMING_ITEMS_SIZE], "items.size 是输入条目数，不是受影响行数")
        assertEquals("1", extras[LogContext.CACHE_TIMING_ITEMS_WRITE_CALLS])
        assertNotNull(extras[LogContext.EXTRA_CACHE_IDENTITY])
        assertTimingLayerIdentities(extras)

        // 汇总沿用既有分类键，但**不复用**会驱动查看器状态的那三个键。
        assertFalse(
            extras.containsKey(LogContext.EXTRA_REFRESH_STATUS) ||
                extras.containsKey(LogContext.EXTRA_CACHE_RESULT) ||
                extras.containsKey(LogContext.EXTRA_CACHE_COMMIT),
            "耗时记录不得写刷新终态 / 缓存标签 / 提交拒绝键: $extras",
        )
        // DefaultMiss 不记 `.12` 面包屑，既有约定不变。
        assertEquals(emptyList(), commitPhaseBreadcrumbs(logger))
    }

    /**
     * 逐键核对阶段区间：叶子阶段恰为一个步长，复合阶段恰为其取时次数决定的步长数。
     *
     * 这条同时钉住几件事：`tx_enter` 的终点在**事务 lambda 开始**而不是体尾（否则会远大于一步长）；
     * `tx_exit` 的起点在 lambda 退出而不是 `transaction` 返回之后（否则会退化成 0）；
     * 作用域 GC 的四个子项与包装自身不重叠（否则 `gc_scope_total` 的步长数会变）。
     *
     * `business_lock_wait_ns` 单列：CT.4（`cache.write_lock.*`）的两次边界观测
     * （`wait_start` / `body_enter`）落在这一段**之内**，故它是 4 次取时 = 3 个步长。CT.4
     * **没有移动** CT.1 的任何计时起止，区间含义未变；步进时钟把观测自身的取时也计入步长，
     * 故这里按 4 次取时核对——多取或少取一次同样立即不等。
     */
    @Test
    fun everyTimingKeyMatchesTheStepClockExactly() = runTest {
        val step = 1_000_000L
        val item = mediaItem("timing-step", "Timing Step")
        val logger = RecordingAppLogger()
        val fixture = fixture(
            datasource = CountingMediaDatasource(browseItems = listOf(item)),
            withSession = true,
            logger = logger,
            monotonicClock = StepNanoClock(step),
        )

        assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId)))
        val extras = commitTimingExtras(commitTimingSummaries(logger).single())

        // 开关各取时一次 ⇒ 恰好一个步长。
        listOf(
            "coordinator_enter_ns", "session_check_ns",
            "tx_enter_ns", "tx_exit_ns",
            "body_rows_ns", "body_reproject_ns", "body_retire_versions_ns",
            "gc_commits_ns", "body_metadata_ns",
            "gc_contribution_ns", "gc_media_item_ns", "gc_user_state_ns", "gc_image_ns",
        ).forEach { suffix ->
            assertEquals(step, extras.timingNs(suffix), "$suffix 应恰为一个步长: $extras")
        }
        // open → wait_start → body_enter → close：4 次取时。
        assertEquals(
            3 * step,
            extras.timingNs("business_lock_wait_ns"),
            "业务锁等待的取时次数变了（CT.4 的两次边界观测应在这一段内）: $extras",
        )

        // 作用域 GC：包装自身两次取时 + 四个子项各两次 = 10 次取时 = 9 个步长；
        // 余项 = 9 − 4 = 5 个步长（包装自身的取时与四次子项之间的间隙）。
        assertEquals(9 * step, extras.timingNs("gc_scope_total_ns"), "作用域 GC 被重复计时或漏计: $extras")
        assertEquals(5 * step, extras.timingNs("gc_scope_other_ns"), "作用域 GC 余项结构变化: $extras")

        assertTimingLayerIdentities(extras)

        // 同父项可加、跨层不可加：把父项与子项一起求和必然大于 total。
        val allScoped = extras.filterKeys { it.startsWith(LogContext.CACHE_TIMING_PREFIX) && it.endsWith("_ns") }
            .values.sumOf { it.toLong() }
        assertTrue(
            allScoped > requireNotNull(extras.timingNs("total_ns")),
            "跨层相加必须重复计数: all=$allScoped extras=$extras",
        )
        assertTrue(requireNotNull(extras.timingNs("unaccounted_ns")) >= 0)
        assertTrue(requireNotNull(extras.timingNs("body_other_ns")) >= 0)
    }

    /**
     * CT.5d：仓储真的走共享保护根 —— 从 `CREATE TEMP` 到 `DROP` 的区间依次是「数据库填根 →
     * 三条针对 TEMP 的 DELETE」；随后才是保留在仓储层的原图片 GC 与全局 commit GC。
     * 冷夹具没有任何详情缓存，故详情保护根为空（区间里没有逐条 `FILL_DETAIL_ROOT`）。
     */
    @Test
    fun repositoryUsesSharedRootsBeforeImagesAndCommitGc() = runTest {
        val step = 1_000_000L
        val logger = RecordingAppLogger()
        val recorder = SqlStatementRecorder()
        val fixture = fixture(
            datasource = CountingMediaDatasource(browseItems = listOf(mediaItem("ct5d-item", "CT5d"))),
            withSession = true,
            statementRecorder = recorder,
            logger = logger,
            monotonicClock = StepNanoClock(step),
        )

        assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId)))

        val sqls = recorder.statements.map { normalizeSql(it.sql) }
        val createIndex = sqls.indexOfFirst { it == SHARED_GC_CREATE_ROOTS }
        assertTrue(
            createIndex >= 0,
            "共享保护根必须建 TEMP 根表；相关语句：${sqls.filter { it.contains("YanamixScopeGcRoots") }}",
        )
        assertEquals(1, sqls.count { it == SHARED_GC_CREATE_ROOTS }, "TEMP 建表应恰好一次: $sqls")
        val dropIndex = sqls.indexOfFirst { it == SHARED_GC_DROP_ROOTS }
        assertTrue(dropIndex > createIndex, "TEMP 根表必须在本次清理内销毁")
        assertEquals(1, sqls.count { it == SHARED_GC_DROP_ROOTS }, "DROP 应恰好一次: $sqls")

        assertEquals(
            listOf(
                SHARED_GC_CREATE_ROOTS,
                SHARED_GC_FILL_DATABASE_ROOTS,
                SHARED_GC_DELETE_CONTRIBUTIONS,
                SHARED_GC_DELETE_ITEMS,
                SHARED_GC_DELETE_USER_STATE,
                SHARED_GC_DROP_ROOTS,
            ),
            sqls.subList(createIndex, dropIndex + 1),
            "新 GC 区间应依次为「建表 → 数据库填根 → 三条 TEMP DELETE → 销毁」: $sqls",
        )
        assertEquals(
            0,
            sqls.subList(createIndex, dropIndex + 1).count { it.contains("CachedMediaLibraryMembership AS member") },
            "旧完整 protected 谓词不得出现在该 GC 区间",
        )

        val afterDrop = sqls.subList(dropIndex + 1, sqls.size)
        val imageIndex = afterDrop.indexOfFirst { isUnreferencedImageGcSql(it) }
        assertEquals(0, imageIndex, "DROP 之后第一条应是原图片 GC（图片 GC 留在仓储层）: $afterDrop")
        val commitsIndex = afterDrop.indexOfFirst { it == SHARED_GC_COMMITS }
        assertTrue(
            commitsIndex > imageIndex,
            "全局 commit GC 必须在图片 GC 之后（冷夹具里 retire 不会产生更早的同名语句）: $afterDrop",
        )

        val extras = commitTimingExtras(commitTimingSummaries(logger).single())
        assertEquals(CacheCommitTiming.VERSION, extras[LogContext.CACHE_TIMING_VERSION], "版本必须是 ct1a")
        assertEquals(step, extras.timingNs("gc_contribution_ns"))
        assertEquals(step, extras.timingNs("gc_media_item_ns"))
        assertEquals(step, extras.timingNs("gc_user_state_ns"))
        assertEquals(step, extras.timingNs("gc_image_ns"))
        assertEquals(9 * step, extras.timingNs("gc_scope_total_ns"), "TEMP 准备/销毁不得新增取时: $extras")
        assertEquals(5 * step, extras.timingNs("gc_scope_other_ns"), "TEMP 开销应落进余项: $extras")
        assertTimingLayerIdentities(extras)
    }

    /**
     * CT.5d：共享根建表失败必须走真实失败语义 —— `browseOnce` 返回 `StorageFailure`（原消息保留，
     * 不伪装成功），本次写入回滚（条目数 0），且其后的图片 GC 与全局 commit GC 不再执行。
     * 故障关闭后同一 harness 可再次成功提交，证明事务与连接没有卡住。
     */
    @Test
    fun repositoryRollsBackWhenSharedRootBuildFailsAndCanRetry() = runTest {
        var failRoots = true
        val harness = Ct1SerializedDriver { sql ->
            if (failRoots && sql == SHARED_GC_CREATE_ROOTS) SQLException("ct5d roots failure") else null
        }
        val fixture = ct1SerializedFixture(
            harness = harness,
            datasource = CountingMediaDatasource(browseItems = listOf(mediaItem("ct5d-item", "CT5d"))),
            logger = null,
            monotonicClock = StepNanoClock(),
        )
        try {
            val failure = assertIs<DomainError.StorageFailure>(
                assertFailure(fixture.repository.browseOnce(MediaQuery(serverId))),
            )
            assertEquals("ct5d roots failure", failure.cause, "原异常消息必须原样保留")

            assertEquals(
                0L,
                fixture.cache.cachedMediaItemQueries.countAll().executeAsOne(),
                "本次写入必须随事务回滚",
            )
            val failedAttempt = harness.statements.map { normalizeSql(it) }
            assertTrue(
                failedAttempt.none { isUnreferencedImageGcSql(it) },
                "共享根建表失败后，图片 GC 不得继续执行: $failedAttempt",
            )
            // 冷夹具里 retireOlderQueryVersions 无退休键直接返回，故这里为 0 才说明 GC 区段之后
            // 那条全局 commit GC 确实没有继续执行。
            assertEquals(
                0,
                failedAttempt.count { it == SHARED_GC_COMMITS },
                "共享根建表失败后，全局 commit GC 不得继续执行: $failedAttempt",
            )

            harness.statements.clear()
            failRoots = false
            assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId)))
            val retried = harness.statements.map { normalizeSql(it) }
            assertTrue(retried.contains(SHARED_GC_CREATE_ROOTS), "恢复后应重新建 TEMP 根表: $retried")
            assertTrue(retried.contains(SHARED_GC_DROP_ROOTS), "恢复后应销毁 TEMP 根表: $retried")
            assertEquals(
                1,
                retried.count { it == SHARED_GC_COMMITS },
                "成功的重试应完整走完包括全局 commit GC 在内的路径: $retried",
            )
            assertEquals(
                1L,
                fixture.cache.cachedMediaItemQueries.countAll().executeAsOne(),
                "恢复后条目应正常提交",
            )
        } finally {
            harness.close()
        }
    }

    /** T3：会话身份拒绝 —— 回调进了，但业务锁等待与写入都不该存在。 */
    @Test
    fun sessionRejectionRecordsCoordinatorAndSessionCheckOnly() = runTest {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val base = CountingMediaDatasource()
        val datasource = object : MediaDatasource by base {
            override suspend fun libraries(
                session: DatasourceAuthSession,
                query: LibraryQuery,
            ): DatasourceResult<List<LibrarySummary>> {
                entered.complete(Unit)
                release.await()
                return DatasourceResult.Success(listOf(library("library-1", "User One")))
            }
        }
        val logger = RecordingAppLogger()
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            logger = logger,
            monotonicClock = StepNanoClock(),
        )

        val request = async { fixture.repository.libraries(LibraryQuery(serverId)) }
        entered.await()
        writeStoredSession(fixture.settingsStore, fixture.tokenStore, userId = "user-2")
        release.complete(Unit)
        assertIs<DomainError.ExternalFailure>(assertFailure(request.await()))

        val extras = commitTimingExtras(commitTimingSummaries(logger).single())
        assertEquals(LogContext.CACHE_TIMING_OUTCOME_REJECTED_SESSION, extras[LogContext.CACHE_TIMING_OUTCOME])
        assertEquals(CommitWritePath.Libraries.logValue, extras[LogContext.CACHE_TIMING_PATH], "路径由调用方显式提供")
        assertTrue(extras.hasTiming("coordinator_enter_ns"), "进入过协调器入口: $extras")
        assertTrue(extras.hasTiming("session_check_ns"), "回调内的会话检查进入过: $extras")
        assertFalse(extras.hasTiming("business_lock_wait_ns"), "拒绝发生在拿锁之前，不得写 0: $extras")
        assertFalse(extras.hasTiming("write_ns"), "拒绝发生在 write 之前，不得写 0: $extras")
        assertFalse(extras.hasTiming("tx_enter_ns"))
        assertEquals(LogContext.CACHE_TIMING_COVERAGE_NONE, extras[LogContext.CACHE_TIMING_COVERAGE])
        assertTimingLayerIdentities(extras)

        // 既有拒绝记录原样保留，两条记录各司其职。
        val rejection = logger.entries.single {
            it.context?.extras?.get(LogContext.EXTRA_CACHE_COMMIT_REJECTION) == "session_changed"
        }
        assertFalse(
            rejection.context?.extras?.containsKey(LogContext.CACHE_TIMING_TOTAL_NS) ?: true,
            "既有拒绝记录不得被耗时字段污染",
        )
    }

    /** T3：协调器 generation 拒绝 —— 回调从未执行，只有 coordinator_enter。 */
    @Test
    fun generationRejectionRecordsCoordinatorEntryWithoutCallbackPhases() = runTest {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val base = CountingMediaDatasource()
        val datasource = object : MediaDatasource by base {
            override suspend fun libraries(
                session: DatasourceAuthSession,
                query: LibraryQuery,
            ): DatasourceResult<List<LibrarySummary>> {
                entered.complete(Unit)
                release.await()
                return DatasourceResult.Success(listOf(library("library-1", "User One")))
            }
        }
        val logger = RecordingAppLogger()
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            logger = logger,
            monotonicClock = StepNanoClock(),
        )

        val request = async { fixture.repository.libraries(LibraryQuery(serverId)) }
        entered.await()
        // 在飞请求被作废：协调器 generation 前进，提交时的校验必然失败。
        fixture.inFlightCoordinator.invalidateServer(serverId.value)
        release.complete(Unit)
        assertIs<DomainError.ExternalFailure>(assertFailure(request.await()))

        val extras = commitTimingExtras(commitTimingSummaries(logger).single())
        assertEquals(LogContext.CACHE_TIMING_OUTCOME_REJECTED_GENERATION, extras[LogContext.CACHE_TIMING_OUTCOME])
        assertTrue(extras.hasTiming("coordinator_enter_ns"))
        assertFalse(extras.hasTiming("session_check_ns"), "回调未执行，不得写会话检查: $extras")
        assertFalse(extras.hasTiming("business_lock_wait_ns"))
        assertFalse(extras.hasTiming("write_ns"))
        assertTimingLayerIdentities(extras)
    }

    /** T12：覆盖范围随路径变化，未插桩的第三层**不写键**（不是补 0）。 */
    @Test
    fun timingCoverageIsStatedPerWritePath() = runTest {
        val logger = RecordingAppLogger()
        val fixture = fixture(
            datasource = CountingMediaDatasource(
                browseItems = listOf(mediaItem("timing-cov", "Timing Coverage")),
                genreItems = listOf(
                    Genre(GenreId("genre-1"), serverId, libraryId, "Action", emptyList()),
                ),
            ),
            withSession = true,
            logger = logger,
            monotonicClock = StepNanoClock(),
        )

        assertSuccess(fixture.repository.libraries(LibraryQuery(serverId)))
        val libraries = commitTimingExtras(
            logger.let { commitTimingSummaries(it).last() },
        )
        assertEquals(CommitWritePath.Libraries.logValue, libraries[LogContext.CACHE_TIMING_PATH])
        assertEquals(LogContext.CACHE_TIMING_COVERAGE_TX_ONLY, libraries[LogContext.CACHE_TIMING_COVERAGE])
        assertTrue(libraries.hasTiming("tx_body_ns"), "第二层必须有值: $libraries")
        assertFalse(libraries.hasTiming("body_rows_ns"), "libraries 路径不插桩第三层，不得补 0: $libraries")
        assertEquals(
            libraries.timingNs("tx_body_ns"),
            libraries.timingNs("body_other_ns"),
            "未插桩第三层时整个事务体都是余项——coverage 已写明该层未细分: $libraries",
        )
        assertFalse(libraries.hasTiming("gc_scope_total_ns"), "未插桩不等于该路径没有 GC")
        assertEquals("1", libraries[LogContext.CACHE_TIMING_LIBRARIES_SIZE])
        assertTimingLayerIdentities(libraries)

        assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId)))
        val items = commitTimingExtras(commitTimingSummaries(logger).last())
        assertEquals(CommitWritePath.Items.logValue, items[LogContext.CACHE_TIMING_PATH])
        assertEquals(LogContext.CACHE_TIMING_COVERAGE_ITEMS_BODY, items[LogContext.CACHE_TIMING_COVERAGE])
        assertTrue(items.hasTiming("body_rows_ns"))
        assertTrue(items.hasTiming("gc_scope_total_ns"))
        assertTimingLayerIdentities(items)
    }

    /**
     * 汇总记录必须与既有 `.12` 面包屑、刷新终态共存且互不改变：三条各自恰好一条，顺序仍是
     * 面包屑 → （提交）→ 终态。耗时记录夹在中间，既不冒充终态也不吃掉面包屑。
     */
    @Test
    fun timingSummaryCoexistsWithCommitBreadcrumbAndRefreshTerminal() = runTest {
        val item = mediaItem("timing-stale", "Timing Stale")
        val datasource = CountingMediaDatasource(browseItems = listOf(item))
        val logger = RecordingAppLogger()
        // 先处于新鲜窗口内写一次，再把时钟推过 TTL，使第二次读命中陈旧缓存并触发后台刷新。
        var now = 1_000L
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            logger = logger,
            clock = { now },
            monotonicClock = StepNanoClock(),
        )

        assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId)))
        logger.entries.clear()
        now += 12 * 60 * 60 * 1000L + 1L

        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observeBrowse(MediaQuery(serverId)).collect { }
        }
        testScheduler.advanceUntilIdle()

        val stale = logger.entries.first {
            it.context?.extras?.get(LogContext.EXTRA_CACHE_RESULT) == LogContext.CACHE_RESULT_HIT_STALE
        }
        val sameTrace = logger.entries.filter { it.traceId == stale.traceId }
        val breadcrumbs = commitPhaseBreadcrumbs(logger).filter { it.traceId == stale.traceId }
        val terminals = sameTrace.filter {
            it.context?.extras?.get(LogContext.EXTRA_REFRESH_STATUS) == LogContext.REFRESH_STATUS_SUCCESS
        }
        val summaries = commitTimingSummaries(logger).filter { it.traceId == stale.traceId }

        assertEquals(1, breadcrumbs.size, "`.12` 面包屑仍恰好一条")
        assertEquals(1, terminals.size, "刷新终态仍恰好一条")
        assertEquals(1, summaries.size, "耗时记录恰好一条")
        assertTrue(
            sameTrace.indexOf(breadcrumbs.single()) < sameTrace.indexOf(summaries.single()) &&
                sameTrace.indexOf(summaries.single()) < sameTrace.indexOf(terminals.single()),
            "顺序必须是 面包屑 → 提交汇总 → 终态",
        )
        // 耗时记录不带刷新终态键，故不会把「陈旧·刷新中」提前改成成功/失败。
        // 缓存标签本身由日志查看器在**节点层**合成（见 T10 的分组用例），这里只钉住
        // 耗时记录没有往 extras 里塞会驱动标签的键。
        val extras = commitTimingExtras(summaries.single())
        assertFalse(extras.containsKey(LogContext.EXTRA_REFRESH_STATUS))
        assertFalse(extras.containsKey(LogContext.EXTRA_CACHE_RESULT))
    }

    /** T9：规模字段取已有内存值；GC 删除行数这一维度不可得，故不存在对应键。 */
    @Test
    fun timingRecordsOnlyAvailableSizesAndNoGcAffectedRows() = runTest {
        val first = listOf(mediaItem("timing-size-1", "One"), mediaItem("timing-size-2", "Two"))
        val datasource = CountingMediaDatasource(browseItems = first)
        val logger = RecordingAppLogger()
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            logger = logger,
            monotonicClock = StepNanoClock(),
        )

        assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId)))
        val coldStart = commitTimingExtras(commitTimingSummaries(logger).single())

        assertEquals("2", coldStart[LogContext.CACHE_TIMING_ITEMS_SIZE], "items.size 是输入条目数，不是受影响行数")
        assertEquals("0", coldStart[LogContext.CACHE_TIMING_PREVIOUS_MEDIA_IDS_SIZE], "首次写入时该来源尚无既有条目")
        assertEquals("0", coldStart[LogContext.CACHE_TIMING_RETIRED_MEDIA_IDS_SIZE])
        assertEquals("0", coldStart[LogContext.CACHE_TIMING_DETAIL_PROTECTED_MEDIA_IDS_SIZE])
        assertEquals("0", coldStart[LogContext.CACHE_TIMING_LOCALLY_OWNED_MEDIA_IDS_SIZE])

        // 第二次快照少一条：previous/retired 才是真测出来的规模，不是常量 0。
        datasource.browseItems = listOf(first.first())
        assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId, cachePolicy = CachePolicy.ForceRefresh)))
        val second = commitTimingExtras(commitTimingSummaries(logger).last())
        assertEquals("1", second[LogContext.CACHE_TIMING_ITEMS_SIZE])
        assertEquals("2", second[LogContext.CACHE_TIMING_PREVIOUS_MEDIA_IDS_SIZE])
        assertEquals("1", second[LogContext.CACHE_TIMING_RETIRED_MEDIA_IDS_SIZE])

        val gcKeys = second.keys.filter {
            it.contains("affected") || it.contains("deleted") || it.matches(Regex(".*gc_[a-z_]*rows.*"))
        }
        assertEquals(emptyList(), gcKeys, "GC 删除行数经生成 API 不可得，不得伪造: $second")
    }

    // ------------------------------------------------------------------
    // CT.1a（ADR-0075 修订）：「协调器入口等待中取消」**可达**，CT.1 的「结构性不可达」结论已撤回。
    //
    // 登记参与者时取过 state.mutex，不代表提交时它仍空闲：同一 identity 的另一个生产者会在**回调内部**
    // 持锁——`commitIfCurrent` 的回调由 `CacheInFlightCoordinator.execute` 在 `state.mutex.withLock`
    // 内调用。下面两条用例用同一 identity 的两个生产者把这个等待形状**确定性地**构造出来：
    // A 停在回源，B 替代 A 并在回调内停住（因此确实持锁），再放行 A 的回源让 A 停在取锁处。
    // ------------------------------------------------------------------

    /**
     * A5：**协调器入口等待中取消** —— 入口阶段保留截至退出的耗时并标 interrupted，
     * 回调内的阶段一个都不存在；取消按原调用契约传播，不被改成存储失败。
     *
     * 到达证据全部来自测试替身的明确信号，不用启动顺序、不用任意 WAITING、不用固定 sleep：
     * `firstNetworkEntered` 证明 A 已停在回源；`sessionReadEntered` 在**回调内**命中（回调在
     * `state.mutex` 内执行 ⇒ 该锁被 B 持有）；放行 A 后 `gatedSessionReads` 仍为 1，证明 A 没有
     * 越过锁（越过就会命中同一道门）。
     *
     * 放行 B 之前**不等待 A 的整个 execute 退出**：A 的协调器清理也可能需要同一把锁。
     */
    @Test
    fun cancellationWhileWaitingForCoordinatorStateLockKeepsCoordinatorEntryPartial() = runTest {
        val step = 1_000_000L
        val gate = CoordinatorStateLockGate(libraryItems = listOf(library("library-1", "User One")))
        val logger = RecordingAppLogger()
        val fixture = fixture(
            datasource = gate.datasource,
            withSession = true,
            settingsStore = gate.settingsStore,
            logger = logger,
            monotonicClock = StepNanoClock(step),
        )

        val thrown = AtomicReference<Throwable?>()
        val taskA = launch {
            try {
                fixture.repository.libraries(LibraryQuery(serverId))
            } catch (error: Throwable) {
                thrown.set(error)
                throw error
            }
        }
        gate.firstNetworkEntered.await()
        val requestB = async {
            fixture.repository.libraries(LibraryQuery(serverId, cachePolicy = CachePolicy.ForceRefresh))
        }
        try {
            gate.sessionReadEntered.await()
            assertEquals(1, gate.gatedSessionReads, "被挡住的必须是 B 提交回调里的会话读取")

            gate.releaseFirstNetwork()
            testScheduler.runCurrent()
            assertTrue(taskA.isActive, "A 应停在协调器 state.mutex 的取锁处，而不是已完成")
            assertEquals(1, gate.gatedSessionReads, "A 不得越过锁进入提交回调（否则会命中同一道门）")

            taskA.cancel()
            testScheduler.runCurrent()

            val extras = commitTimingExtras(
                commitTimingSummaries(logger, CacheRefreshIntent.DefaultMiss).single(),
            )
            assertEquals(
                LogContext.CACHE_TIMING_OUTCOME_CANCELLED,
                extras[LogContext.CACHE_TIMING_OUTCOME],
                "取消必须被观察为取消（抛出=${thrown.get()}）",
            )
            assertEquals("JobCancellationException", extras[LogContext.CACHE_TIMING_ERROR_KIND])
            assertTrue(extras.hasTiming("coordinator_enter_ns"), "A 停在入口，必须记下这一段: $extras")
            assertEquals(
                step,
                extras.timingNs("coordinator_enter_ns"),
                "入口开/关各取时一次：等锁期间被取消也要保留截至退出的耗时: $extras",
            )
            assertTrue(
                extras[LogContext.CACHE_TIMING_INTERRUPTED]?.contains("coordinator_enter_ns") == true,
                "被打断的入口阶段必须列进 interrupted: $extras",
            )
            assertFalse(extras.hasTiming("session_check_ns"), "停在取锁处 ⇒ 回调从未执行: $extras")
            assertFalse(extras.hasTiming("business_lock_wait_ns"))
            assertFalse(extras.hasTiming("write_ns"))
            assertEquals(LogContext.CACHE_TIMING_COVERAGE_NONE, extras[LogContext.CACHE_TIMING_COVERAGE])
            // 协调器收尾在 NonCancellable 内等同一把锁（工作记录 c521d49c 第 4 项）：B 放锁前 A 不会退出，
            // 此前可被取消打断的收尾会跳过参与计数归还。取消的传播在 A 退出后核对。
            assertFalse(taskA.isCompleted, "A 的协调器收尾须等 B 放锁，不得跳过")
        } finally {
            gate.releaseAll()
        }

        assertSuccess(requestB.await())
        taskA.join()
        assertIs<CancellationException>(thrown.get(), "取消按原调用契约传播，不得被改成存储失败")
        val extrasB = commitTimingExtras(
            commitTimingSummaries(logger, CacheRefreshIntent.ForceRefresh).single(),
        )
        assertEquals(
            LogContext.CACHE_TIMING_OUTCOME_COMPLETED,
            extrasB[LogContext.CACHE_TIMING_OUTCOME],
            "B 正常完成: $extrasB",
        )
        assertEquals(
            1L,
            fixture.driver.singleLong("SELECT COUNT(*) FROM CachedLibrary WHERE cache_key LIKE 'libraries:%'"),
            "被替代者取消后，替代者的提交照常落库",
        )
    }

    /**
     * A6：**等待期间推进的单调时间落在 `coordinator_enter` 内**，随后 A 的 generation 校验拒绝。
     *
     * 用独立 fixture、独立门闩（不复用取消用例的状态）。B 持锁期间推进可控单调时间 [waitNanos]：
     * 若 A 真的等在 `state.mutex` 上，这段推进必须原样出现在 A 的 `coordinator_enter_ns` 里；
     * 若 A 没有等待（例如它根本没走到取锁处），该值只会是 0。
     *
     * 本用例证明的是**可达的等待形状**，不证明真机实际发生过同样的等待。
     */
    @Test
    fun generationRejectionAfterWaitingForCoordinatorStateLockCountsTheWaitInCoordinatorEntry() = runTest {
        val waitNanos = 7_000_000L
        val clock = MutableNanoClock()
        val gate = CoordinatorStateLockGate(libraryItems = listOf(library("library-1", "User One")))
        val logger = RecordingAppLogger()
        val fixture = fixture(
            datasource = gate.datasource,
            withSession = true,
            settingsStore = gate.settingsStore,
            logger = logger,
            monotonicClock = clock,
        )

        val requestA = async { fixture.repository.libraries(LibraryQuery(serverId)) }
        gate.firstNetworkEntered.await()
        val requestB = async {
            fixture.repository.libraries(LibraryQuery(serverId, cachePolicy = CachePolicy.ForceRefresh))
        }
        try {
            gate.sessionReadEntered.await()
            gate.releaseFirstNetwork()
            testScheduler.runCurrent()
            assertFalse(requestA.isCompleted, "A 应停在 state.mutex 的取锁处")
            assertEquals(1, gate.gatedSessionReads, "A 不得越过锁进入提交回调")

            // B 仍持锁：这段推进只可能落在 A 的 coordinator_enter 内。
            clock.advance(waitNanos)

            gate.releaseAll()
            testScheduler.advanceUntilIdle()

            val error = assertFailure(requestA.await())
            assertIs<DomainError.ExternalFailure>(error)
            assertEquals("Cache refresh result was superseded before commit.", error.message)

            val extras = commitTimingExtras(
                commitTimingSummaries(logger, CacheRefreshIntent.DefaultMiss).single(),
            )
            assertEquals(LogContext.CACHE_TIMING_OUTCOME_REJECTED_GENERATION, extras[LogContext.CACHE_TIMING_OUTCOME])
            assertEquals(
                waitNanos,
                extras.timingNs("coordinator_enter_ns"),
                "B 持锁期间的等待必须计入 A 的入口阶段: $extras",
            )
            assertFalse(extras.hasTiming("session_check_ns"), "generation 校验在回调之前，回调不得执行")
            assertFalse(extras.hasTiming("business_lock_wait_ns"))
            assertFalse(extras.hasTiming("write_ns"))
            assertSuccess(requestB.await())
        } finally {
            gate.releaseAll()
        }
    }

    /**
     * 协调器 `state.mutex` 等待形状的测试台（CT.1a §5）：同一 identity 的两个生产者 + 两道门。
     *
     * - 第一次回源停住：A（`DefaultMiss`）成为生产者后停在这里；
     * - 第二次回源返回**之前**武装会话读取门，于是 B 提交回调内的会话读取被挡住。回调在
     *   `commitIfCurrent` 的 `state.mutex.withLock` 内执行，因此「门被命中」本身就是
     *   「该 identity 的 `state.mutex` 正被 B 持有」的证据，不依赖任何时序假设；
     * - 回源返回到提交回调之间没有别的会话读取（`refreshLibraries` 只再取一次业务时钟），
     *   所以被挡住的那次读取一定发生在回调内。
     *
     * 门闩都在 [releaseAll] 里放行，用例在 `finally` 调用它。
     */
    private class CoordinatorStateLockGate(libraryItems: List<LibrarySummary>) {
        private val base = CountingMediaDatasource(libraryItems = libraryItems)
        private val networkGate = CompletableDeferred<Unit>()
        private var networkCalls = 0

        val settingsStore = GatedSessionSettingsStore()
        val firstNetworkEntered = CompletableDeferred<Unit>()
        val sessionReadEntered: CompletableDeferred<Unit> get() = settingsStore.entered
        val gatedSessionReads: Int get() = settingsStore.gatedReads

        val datasource: MediaDatasource = object : MediaDatasource by base {
            override suspend fun libraries(
                session: DatasourceAuthSession,
                query: LibraryQuery,
            ): DatasourceResult<List<LibrarySummary>> {
                if (networkCalls++ == 0) {
                    firstNetworkEntered.complete(Unit)
                    networkGate.await()
                } else {
                    settingsStore.arm()
                }
                return base.libraries(session, query)
            }
        }

        fun releaseFirstNetwork() {
            networkGate.complete(Unit)
        }

        fun releaseAll() {
            networkGate.complete(Unit)
            settingsStore.releaseGate()
        }
    }

    /**
     * 会话读取门：武装后，下一次 `emby.servers` 读取停住并报告到达（[entered]），并计入 [gatedReads]。
     *
     * 只在测试显式武装之后生效，且只拦 `emby.servers`：用例需要先让两个生产者各自完成「请求入口」的
     * 会话读取，再只挡住提交回调里的那一次。
     */
    private class GatedSessionSettingsStore : MemorySettingsStore() {
        private val gate = CompletableDeferred<Unit>()
        private var armed = false

        val entered = CompletableDeferred<Unit>()
        var gatedReads = 0
            private set

        fun arm() {
            armed = true
        }

        fun releaseGate() {
            gate.complete(Unit)
        }

        override suspend fun readString(key: String): String? {
            if (armed && key == "emby.servers") {
                gatedReads += 1
                entered.complete(Unit)
                gate.await()
            }
            return super.readString(key)
        }
    }

    /** 手动推进的单调时钟：读数即当前值，只有测试显式 [advance] 才前进。 */
    private class MutableNanoClock : () -> Long {
        private var now = 0L

        fun advance(nanos: Long) {
            now += nanos
        }

        override fun invoke(): Long = now
    }

    // ------------------------------------------------------------------
    // CT.1b（ADR-0075）：一次 `execute` 调用 = 一次协调器参与的**外围**耗时记录。
    //
    // 与 CT.1 的 `cache.timing.*` 是两条独立记录：CT.1 量 `commitRefresh` 内部（一次提交尝试），
    // CT.1b 量它在协调器里被调用前后那两段（一次参与）。两者起止不同，**不能相减**，本组用例也不配对。
    // 新记录改用 `cache.participation.*`，且不写任何驱动查看器状态的键。
    // ------------------------------------------------------------------

    private fun participationSummaries(logger: RecordingAppLogger): List<RecordingAppLogger.Entry> =
        logger.entries.filter { it.message.startsWith("缓存协调器参与耗时") }

    private fun participationExtras(entry: RecordingAppLogger.Entry): Map<String, String> =
        requireNotNull(entry.context?.extras) { "参与汇总必须带 extras" }

    private fun Map<String, String>.participationNs(suffix: String): Long? =
        this["cache.participation.$suffix"]?.toLong()

    private fun Map<String, String>.hasParticipation(suffix: String): Boolean =
        containsKey("cache.participation.$suffix")

    /** 参与记录与 CT.1 记录是两套键；任一方混进另一方的键、或写进查看器状态键，都是污染。 */
    private fun assertParticipationKeysAreIndependent(extras: Map<String, String>) {
        assertFalse(
            extras.keys.any { it.startsWith(LogContext.CACHE_TIMING_PREFIX) },
            "参与记录不得携带 CT.1 的阶段键: $extras",
        )
        assertFalse(
            extras.containsKey(LogContext.EXTRA_REFRESH_STATUS) ||
                extras.containsKey(LogContext.EXTRA_CACHE_RESULT) ||
                extras.containsKey(LogContext.EXTRA_CACHE_COMMIT) ||
                extras.containsKey(LogContext.EXTRA_CACHE_COMMIT_REJECTION),
            "参与记录不得写会驱动查看器状态的键: $extras",
        )
        assertFalse(
            extras.keys.any { it.startsWith("http.") || it == "request.kind" },
            "参与记录不得伪造请求身份: $extras",
        )
    }

    /** 两层和式：只在结构完整（两端端点都在）时要求成立。 */
    private fun assertParticipationLayerIdentities(extras: Map<String, String>) {
        val total = extras.participationNs("total_ns")
        val before = extras.participationNs("before_produce_ns")
        val produce = extras.participationNs("produce_ns")
        val after = extras.participationNs("after_produce_ns")
        if (total != null && before != null && produce != null && after != null) {
            assertEquals(total, before + produce + after, "第一层恒等式不成立: $extras")
        }
        val preCommit = extras.participationNs("pre_commit_ns")
        val commit = extras.participationNs("commit_ns")
        val postCommit = extras.participationNs("post_commit_ns")
        if (produce != null && preCommit != null && commit != null && postCommit != null) {
            assertEquals(produce, preCommit + commit + postCommit, "第二层恒等式不成立: $extras")
        }
    }

    /**
     * P12：四个被覆盖的调用点各走一次真实生产路径，每次调用**恰好一条**参与记录，site 正确。
     *
     * `load` 同时服务前台 suspend 入口（`libraries()` / `genres()`）与后台陈旧刷新
     * （`cachedLoad` 的 `launchBackgroundRefresh`）——记录在**实际调用时**创建，两条路径共用同一站点。
     */
    @Test
    fun everyCoveredSiteEmitsExactlyOneParticipationRecord() = runTest {
        val item = mediaItem("cp-sites", "CP sites")
        val logger = RecordingAppLogger()
        val fixture = fixture(
            datasource = CountingMediaDatasource(
                browseItems = listOf(item),
                genreItems = listOf(Genre(GenreId("genre-1"), serverId, libraryId, "Action", emptyList())),
                watchHistoryItems = listOf(item),
                activityServerDate = Instant.parse("2026-08-30T07:30:51Z"),
            ),
            withSession = true,
            logger = logger,
            monotonicClock = StepNanoClock(),
        )

        assertSuccess(fixture.repository.libraries(LibraryQuery(serverId)))
        val load = participationExtras(participationSummaries(logger).single())
        assertEquals("load", load["cache.participation.site"])
        assertEquals("Libraries", load["cache.kind"])
        assertParticipationKeysAreIndependent(load)
        assertParticipationLayerIdentities(load)

        logger.entries.clear()
        assertSuccess(fixture.repository.genres(GenreQuery(serverId, libraryId)))
        assertEquals(
            "load",
            participationExtras(participationSummaries(logger).single())["cache.participation.site"],
            "genres() 与 libraries() 共用 cachedLoad，故是同一个站点",
        )

        // resource_observe：页面订阅路径（observeBrowse）。
        logger.entries.clear()
        assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId)))
        val observe = participationExtras(participationSummaries(logger).single())
        assertEquals("resource_observe", observe["cache.participation.site"])
        assertEquals("Browse", observe["cache.kind"])

        // genres_observe：observeGenres 有自己的 produce 包裹（不是 observeCachedResource）。
        // 换一个 libraryId：上面那次 genres() 已经写过同一 libraryId 的快照，命中新鲜窗口就不会再发刷新。
        logger.entries.clear()
        val observeGenresLibraryId = LibraryId("library-observe")
        val genreJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observeGenres(GenreQuery(serverId, observeGenresLibraryId)).collect { }
        }
        testScheduler.advanceUntilIdle()
        val genresObserve = participationExtras(participationSummaries(logger).single())
        assertEquals("genres_observe", genresObserve["cache.participation.site"])
        assertEquals("Genres", genresObserve["cache.kind"])
        genreJob.cancel()
        genreJob.join()

        // membership：成员投影同步走 commitMembershipRefresh。
        logger.entries.clear()
        assertSuccess(fixture.repository.synchronizeLibraryMembership(serverId))
        val membership = participationExtras(participationSummaries(logger).single())
        assertEquals("membership", membership["cache.participation.site"])
        assertEquals("Browse", membership["cache.kind"])
        assertEquals("true", membership["cache.participation.commit_entered"])
    }

    /** P1（仓储集成）：真实成功提交上，两层和式与 CT.1 的阶段恒等式同时成立，两条记录互不引用。 */
    @Test
    fun successfulCommitHoldsBothLayerIdentitiesNextToCommitTiming() = runTest {
        val item = mediaItem("cp-identity", "CP identity")
        val logger = RecordingAppLogger()
        val fixture = fixture(
            datasource = CountingMediaDatasource(browseItems = listOf(item)),
            withSession = true,
            logger = logger,
            monotonicClock = StepNanoClock(1_000_000L),
        )

        assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId)))

        val participation = participationExtras(participationSummaries(logger).single())
        assertEquals("returned", participation["cache.participation.outcome"])
        assertEquals("success", participation["cache.participation.result"])
        assertEquals("true", participation["cache.participation.produced"])
        assertEquals("1", participation["cache.participation.produce_calls"])
        assertEquals("true", participation["cache.participation.commit_entered"])
        assertEquals("1", participation["cache.participation.commit_calls"])
        assertFalse(participation.hasParticipation("measurement_invalid"), "$participation")
        assertFalse(participation.hasParticipation("interrupted"), "$participation")
        assertFalse(participation.hasParticipation("missing_boundaries"), "$participation")
        // 步进时钟下的真实值：两层和式必须精确成立（相邻区间共用同一个边界读数）。
        assertParticipationLayerIdentities(participation)
        assertTrue(requireNotNull(participation.participationNs("total_ns")) > 0L, "$participation")
        assertEquals(
            participation.participationNs("total_ns"),
            participation.participationNs("before_produce_ns")!!
                + participation.participationNs("produce_ns")!!
                + participation.participationNs("after_produce_ns")!!,
        )
        assertEquals(
            participation.participationNs("produce_ns"),
            participation.participationNs("pre_commit_ns")!!
                + participation.participationNs("commit_ns")!!
                + participation.participationNs("post_commit_ns")!!,
        )

        // CT.1 记录仍在，且两条记录各持自己的键空间。
        val commit = commitTimingExtras(commitTimingSummaries(logger).single())
        assertTimingLayerIdentities(commit)
        assertFalse(commit.keys.any { it.startsWith("cache.participation.") }, "$commit")
        assertFalse(participation.keys.any { it.startsWith(LogContext.CACHE_TIMING_PREFIX) })
    }

    /** P2：回源失败、从未提交 —— 第一层在、第二层三个键全部不输出，原返回结果不变。 */
    @Test
    fun failedUpstreamRefreshKeepsTheFirstLayerOnly() = runTest {
        val failure = DatasourceError.ResponseFailure("upstream exploded")
        val datasource = object : MediaDatasource by CountingMediaDatasource() {
            override suspend fun libraries(
                session: DatasourceAuthSession,
                query: LibraryQuery,
            ): DatasourceResult<List<LibrarySummary>> = DatasourceResult.Failure(failure)
        }
        val logger = RecordingAppLogger()
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            logger = logger,
            monotonicClock = StepNanoClock(),
        )

        val error = assertFailure(fixture.repository.libraries(LibraryQuery(serverId)))
        assertEquals(failure.message, error.message, "原返回结果与原有业务行为不变")

        val extras = participationExtras(participationSummaries(logger).single())
        assertEquals("true", extras["cache.participation.produced"])
        assertEquals("1", extras["cache.participation.produce_calls"])
        assertEquals("false", extras["cache.participation.commit_entered"])
        assertEquals("0", extras["cache.participation.commit_calls"])
        assertEquals("returned", extras["cache.participation.outcome"])
        assertEquals("failure", extras["cache.participation.result"])
        assertFalse(extras.hasParticipation("interrupted"), "DomainResult.Failure 是正常返回，不是中断: $extras")
        assertTrue(extras.hasParticipation("before_produce_ns"), "$extras")
        assertTrue(extras.hasParticipation("produce_ns"), "$extras")
        assertTrue(extras.hasParticipation("after_produce_ns"), "$extras")
        listOf("pre_commit_ns", "commit_ns", "post_commit_ns").forEach { suffix ->
            assertFalse(extras.hasParticipation(suffix), "未进入提交时第二层不得输出 $suffix: $extras")
        }
        assertParticipationLayerIdentities(extras)
        // 未进入 `commitRefresh` ⇒ 也不该有 CT.1 记录（那条只在那里发）。
        assertEquals(emptyList(), commitTimingSummaries(logger))
        assertParticipationKeysAreIndependent(extras)
    }

    /**
     * P3：后到者并入生产者 —— 它自己那条记录 `produced=false`、只有 total，且 total 覆盖它等待的那一段。
     *
     * 「已并入」的到达证据来自协调器 observer 的既有 joined 事件（不改生产 observer）。
     */
    @Test
    fun joinedCallerRecordsOnlyItsOwnTotalAndCoversItsWait() = runTest {
        val waitNanos = 7_000_000L
        val clock = MutableNanoClock()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var networkCalls = 0
        val base = CountingMediaDatasource(libraryItems = listOf(library("library-1", "One")))
        val datasource = object : MediaDatasource by base {
            override suspend fun libraries(
                session: DatasourceAuthSession,
                query: LibraryQuery,
            ): DatasourceResult<List<LibrarySummary>> {
                if (networkCalls++ == 0) {
                    entered.complete(Unit)
                    release.await()
                }
                return base.libraries(session, query)
            }
        }
        val joined = CompletableDeferred<Unit>()
        val coordinator = CacheInFlightCoordinator { event ->
            if (event.coordination == LogContext.CACHE_COORDINATION_JOINED) joined.complete(Unit)
        }
        val logger = RecordingAppLogger()
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            logger = logger,
            monotonicClock = clock,
            inFlightCoordinator = coordinator,
        )

        val producer = async { fixture.repository.libraries(LibraryQuery(serverId)) }
        entered.await()
        val joiner = async { fixture.repository.libraries(LibraryQuery(serverId)) }
        joined.await()
        clock.advance(waitNanos)
        release.complete(Unit)
        testScheduler.advanceUntilIdle()

        assertSuccess(producer.await())
        assertSuccess(joiner.await())

        val records = participationSummaries(logger).map { participationExtras(it) }
        assertEquals(2, records.size, "两次调用各持一条记录，不得合并成 identity 级记录")
        val producerRecord = records.single { it["cache.participation.produced"] == "true" }
        val joinerRecord = records.single { it["cache.participation.produced"] == "false" }
        assertEquals("0", joinerRecord["cache.participation.produce_calls"])
        assertEquals(
            waitNanos,
            joinerRecord.participationNs("total_ns"),
            "并入者的 total 必须覆盖它等待的那一段: $joinerRecord",
        )
        listOf(
            "before_produce_ns", "produce_ns", "after_produce_ns",
            "pre_commit_ns", "commit_ns", "post_commit_ns",
        ).forEach { suffix ->
            assertFalse(joinerRecord.hasParticipation(suffix), "未进入 produce 不得补 $suffix: $joinerRecord")
        }
        assertFalse(joinerRecord.hasParticipation("commit_entered"), "$joinerRecord")
        assertEquals("returned", joinerRecord["cache.participation.outcome"])
        assertEquals("success", joinerRecord["cache.participation.result"])
        assertEquals("1", producerRecord["cache.participation.commit_calls"])
    }

    /**
     * P4（形状一）：**搭车等待**中被取消 —— 从未进入 produce，只有 total，`produced=false`。
     *
     * 这条同时钉住「`produced=false` 不等于 joined」：并入者拿到别人的结果时也是 produced=false，
     * 但两者的区别在 outcome（returned vs cancelled）与 result（有 vs 无），记录本身不叫 joined。
     */
    @Test
    fun cancellationWhileJoinedLeavesOnlyTheTotal() = runTest {
        val waitNanos = 4_000_000L
        val clock = MutableNanoClock()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var networkCalls = 0
        val base = CountingMediaDatasource(libraryItems = listOf(library("library-1", "One")))
        val datasource = object : MediaDatasource by base {
            override suspend fun libraries(
                session: DatasourceAuthSession,
                query: LibraryQuery,
            ): DatasourceResult<List<LibrarySummary>> {
                if (networkCalls++ == 0) {
                    entered.complete(Unit)
                    release.await()
                }
                return base.libraries(session, query)
            }
        }
        val joined = CompletableDeferred<Unit>()
        val coordinator = CacheInFlightCoordinator { event ->
            if (event.coordination == LogContext.CACHE_COORDINATION_JOINED) joined.complete(Unit)
        }
        val logger = RecordingAppLogger()
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            logger = logger,
            monotonicClock = clock,
            inFlightCoordinator = coordinator,
        )

        val producer = async { fixture.repository.libraries(LibraryQuery(serverId)) }
        entered.await()
        val thrown = AtomicReference<Throwable?>()
        val joiner = launch {
            try {
                fixture.repository.libraries(LibraryQuery(serverId))
            } catch (error: Throwable) {
                thrown.set(error)
                throw error
            }
        }
        joined.await()
        clock.advance(waitNanos)
        joiner.cancel()
        testScheduler.runCurrent()

        val extras = participationExtras(participationSummaries(logger).single())
        assertEquals("false", extras["cache.participation.produced"])
        assertEquals("0", extras["cache.participation.produce_calls"])
        assertFalse(extras.hasParticipation("commit_entered"), "$extras")
        assertEquals("cancelled", extras["cache.participation.outcome"])
        assertFalse(extras.hasParticipation("result"), "异常出口没有 result: $extras")
        assertEquals(
            waitNanos,
            extras.participationNs("total_ns"),
            "未进入 produce 时只有 total，且它覆盖这次搭车等待: $extras",
        )
        listOf(
            "before_produce_ns", "produce_ns", "after_produce_ns",
            "pre_commit_ns", "commit_ns", "post_commit_ns",
        ).forEach { suffix ->
            assertFalse(extras.hasParticipation(suffix), "未进入 produce 不得补 $suffix: $extras")
        }
        assertIs<CancellationException>(thrown.get(), "取消按原调用契约传播，包装层不得替换它")

        release.complete(Unit)
        testScheduler.advanceUntilIdle()
        assertSuccess(producer.await())
        joiner.join()
    }

    /**
     * P4（形状二）：进入 produce 之后、**提交临界区取锁处**被取消 —— 记录里三层都在，
     * `commit_ns` 覆盖被挡住的那一段并标 interrupted；取消仍按原契约传播。
     *
     * 到达证据同 CT.1a 的 A5：B 在提交回调内被会话门挡住 ⇒ 该 identity 的 `state.mutex` 被 B 持有；
     * 放行 A 的回源后门计数不变 ⇒ A 停在 `commitIfCurrent` 的取锁处。
     */
    @Test
    fun cancellationWhileWaitingForCoordinatorStateLockStaysInsideTheCommitInterval() = runTest {
        val gate = CoordinatorStateLockGate(libraryItems = listOf(library("library-1", "User One")))
        val logger = RecordingAppLogger()
        val fixture = fixture(
            datasource = gate.datasource,
            withSession = true,
            settingsStore = gate.settingsStore,
            logger = logger,
            monotonicClock = MutableNanoClock(),
        )

        val thrown = AtomicReference<Throwable?>()
        val taskA = launch {
            try {
                fixture.repository.libraries(LibraryQuery(serverId))
            } catch (error: Throwable) {
                thrown.set(error)
                throw error
            }
        }
        gate.firstNetworkEntered.await()
        val requestB = async {
            fixture.repository.libraries(LibraryQuery(serverId, cachePolicy = CachePolicy.ForceRefresh))
        }
        try {
            gate.sessionReadEntered.await()
            gate.releaseFirstNetwork()
            testScheduler.runCurrent()
            assertTrue(taskA.isActive, "A 应停在协调器 state.mutex 的取锁处")
            assertEquals(1, gate.gatedSessionReads, "A 不得越过锁进入提交回调")

            taskA.cancel()
            testScheduler.runCurrent()

            // 与 CT.1 的记录各说各的：那边把这段等待记在 coordinator_enter。CT.1 记录在取锁抛出时即落定。
            val commit = commitTimingExtras(
                commitTimingSummaries(logger, CacheRefreshIntent.DefaultMiss).single(),
            )
            assertEquals(LogContext.CACHE_TIMING_OUTCOME_CANCELLED, commit[LogContext.CACHE_TIMING_OUTCOME])
            assertTrue(commit.timingNs("coordinator_enter_ns") != null, "$commit")
            // 协调器收尾在 NonCancellable 内等同一把锁（工作记录 c521d49c 第 4 项）：B 放锁前 A 不会退出 execute，
            // 参与记录（execute 返回或抛出之后才发）在 A 退出后核对。
            assertFalse(taskA.isCompleted, "A 的协调器收尾须等 B 放锁，不得跳过")
        } finally {
            gate.releaseAll()
        }

        assertSuccess(requestB.await())
        taskA.join()
        val extras = participationExtras(
            participationSummaries(logger).single {
                it.context?.extras?.get(LogContext.EXTRA_CACHE_INTENT) == CacheRefreshIntent.DefaultMiss.name
            },
        )
        assertEquals("true", extras["cache.participation.produced"], "A 是生产者，确实进过 produce")
        assertEquals("1", extras["cache.participation.produce_calls"])
        assertEquals("true", extras["cache.participation.commit_entered"])
        assertEquals("1", extras["cache.participation.commit_calls"])
        assertEquals("cancelled", extras["cache.participation.outcome"])
        assertTrue(extras.hasParticipation("before_produce_ns"), "$extras")
        assertTrue(extras.hasParticipation("produce_ns"), "$extras")
        assertTrue(extras.hasParticipation("commit_ns"), "$extras")
        assertTrue(extras.hasParticipation("post_commit_ns"), "$extras")
        assertFalse(extras.hasParticipation("session_check_ns"), "停在取锁处 ⇒ 回调从未执行")
        assertTrue(
            extras["cache.participation.interrupted"]!!.contains("commit_ns"),
            "被挡住的提交段必须列进 interrupted: $extras",
        )
        assertIs<CancellationException>(thrown.get(), "取消按原调用契约传播")
    }

    /**
     * P5：先搭车等待、后转为生产者 —— 初始等待计入 `before_produce`，t0 不因成为生产者而重置，
     * 也不把最初的 joined 事件固化成最终角色。
     */
    @Test
    fun waiterThatLaterBecomesProducerKeepsItsInitialWaitInBeforeProduce() = runTest {
        val waitNanos = 5_000_000L
        val clock = MutableNanoClock()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var networkCalls = 0
        val base = CountingMediaDatasource(libraryItems = listOf(library("library-1", "One")))
        val datasource = object : MediaDatasource by base {
            override suspend fun libraries(
                session: DatasourceAuthSession,
                query: LibraryQuery,
            ): DatasourceResult<List<LibrarySummary>> {
                if (networkCalls++ == 0) {
                    entered.complete(Unit)
                    release.await()
                }
                return base.libraries(session, query)
            }
        }
        val joined = CompletableDeferred<Unit>()
        val coordinator = CacheInFlightCoordinator { event ->
            if (event.coordination == LogContext.CACHE_COORDINATION_JOINED) joined.complete(Unit)
        }
        val logger = RecordingAppLogger()
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            logger = logger,
            monotonicClock = clock,
            inFlightCoordinator = coordinator,
        )

        val taskA = launch {
            try {
                fixture.repository.libraries(LibraryQuery(serverId))
            } catch (_: CancellationException) {
                // 被取代者的取消由下面的断言覆盖，这里只保证它不把测试判失败。
            }
        }
        entered.await()
        val taskB = async { fixture.repository.libraries(LibraryQuery(serverId)) }
        joined.await()

        // B 已经确定为并入者；随后原生产者被取消，B 保持活跃并重新竞争成为生产者。
        clock.advance(waitNanos)
        taskA.cancel()
        release.complete(Unit)
        testScheduler.advanceUntilIdle()

        assertSuccess(taskB.await())
        taskA.join()

        val records = participationSummaries(logger).map { participationExtras(it) }
        assertEquals(2, records.size, "两次调用各持一条记录: $records")
        // A 也进过 produce（它是原生产者），所以不能按 produced 区分两条记录——按出口形态区分。
        val cancelledRecord = records.single { it["cache.participation.outcome"] == "cancelled" }
        val producerRecord = records.single { it["cache.participation.outcome"] == "returned" }
        assertEquals("1", cancelledRecord["cache.participation.produce_calls"], "$cancelledRecord")
        assertEquals("true", producerRecord["cache.participation.produced"])
        assertEquals("1", producerRecord["cache.participation.produce_calls"], "只应进入 produce 一次")
        assertEquals("true", producerRecord["cache.participation.commit_entered"])
        assertEquals(
            waitNanos,
            producerRecord.participationNs("before_produce_ns"),
            "成为生产者之前的搭车等待必须计入 before_produce，t0 不得重置: $producerRecord",
        )
        assertParticipationLayerIdentities(producerRecord)
    }

    /**
     * P6：协调器**连带等待**形状的确定性演示 —— 某个 identity 的慢提交既挡住其他 identity 的登记，
     * 又挡住先前生产者的退出清理。
     *
     * 构造（每一步都有正向到达证据，不靠 sleep、不看 Job 状态猜测）：
     * 1. X（`libraries`，identity A）成为生产者，停在回源门闩 `xNetworkGate`；
     * 2. Y（`genres`，identity B）回源返回**前**武装单发会话门并返回，于是它在提交回调内的会话读取被挡住；
     *    回调由 `execute` 在 B 的 `state.mutex.withLock` 内调用 ⇒ 门被命中即证明 **B 的 state.mutex 正被 Y 持有**；
     *    该阻塞点位于取得 `cacheWriteMutex` **之前**，故不会连带挡住 X 的写入；
     * 3. 启动 Y2（同 B identity）：它先取到 `registryMutex`，再等在 B 的 `state.mutex` 上；
     * 4. 放行 X：X 完成提交并退出 produce，但 `execute` 的 `finally` 需要 `registryMutex` 才能移除 state
     *    ⇒ X 停在退出清理。X 已提交的正向信号是它的 CT.1 汇总（本用例等待它出现，再排空可运行任务）；
     *    此后 X 的剩余路径只有「A 的 state.mutex（空闲）→ registryMutex」，没有别的挂起点；
     * 5. 启动 Z（`genres`，identity C）：它的登记同样需要 `registryMutex` ⇒ 停在登记；
     * 6. 上述等待都建立后推进可控时钟 Δ，再放行 Y；
     * 7. 放行全部门闩，收齐所有调用。
     *
     * 断言只证明**这是可达的等待形状**，不证明真机实际发生过，也不解释真机长尾。
     */
    @Test
    fun collateralRegistryWaitsLandInAfterProduceAndBeforeProduce() = runTest {
        val delta = 9_000_000L
        val clock = MutableNanoClock()
        val otherLibraryId = LibraryId("library-2")
        val base = CountingMediaDatasource(
            libraryItems = listOf(library("library-1", "One")),
            genreItems = listOf(Genre(GenreId("genre-1"), serverId, libraryId, "Action", emptyList())),
        )
        val xNetworkEntered = CompletableDeferred<Unit>()
        val xNetworkGate = CompletableDeferred<Unit>()
        val sessionGate = SingleShotSessionGateStore()
        var libraryCalls = 0
        var genreCalls = 0
        val datasource = object : MediaDatasource by base {
            override suspend fun libraries(
                session: DatasourceAuthSession,
                query: LibraryQuery,
            ): DatasourceResult<List<LibrarySummary>> {
                if (libraryCalls++ == 0) {
                    xNetworkEntered.complete(Unit)
                    xNetworkGate.await()
                }
                return base.libraries(session, query)
            }

            override suspend fun genres(
                session: DatasourceAuthSession,
                query: GenreQuery,
            ): DatasourceResult<List<Genre>> {
                // 只有第一个 genres 调用（Y）武装会话门：Y 的提交回调会被挡住。
                if (genreCalls++ == 0) sessionGate.armNextRead()
                return base.genres(session, query)
            }
        }
        val logger = RecordingAppLogger()
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            settingsStore = sessionGate,
            logger = logger,
            monotonicClock = clock,
        )

        val taskX = async { fixture.repository.libraries(LibraryQuery(serverId)) }
        xNetworkEntered.await()
        val taskY = async { fixture.repository.genres(GenreQuery(serverId, libraryId)) }
        try {
            sessionGate.entered.await()
            assertEquals(1, sessionGate.gatedReads, "被挡住的必须是 Y 提交回调里的会话读取")

            // Y2：同 identity，先在 registryMutex 内登记，再等 B 的 state.mutex。
            val taskY2 = async { fixture.repository.genres(GenreQuery(serverId, libraryId)) }
            testScheduler.runCurrent()

            // X：完成提交并退出 produce，然后停在退出清理所需的 registryMutex 上。
            xNetworkGate.complete(Unit)
            testScheduler.runCurrent()
            assertFalse(taskX.isCompleted, "X 应停在协调器退出清理的 registryMutex 上")
            assertTrue(commitTimingSummaries(logger).any { it.context?.extras?.get(LogContext.EXTRA_CACHE_KIND) == "Libraries" },
                "X 的 CT.1 汇总必须已经出现（证明它的提交已结束）")
            assertEquals(1, sessionGate.gatedReads, "X 的会话读取不得再被会话门挡住")

            // Z：不同 identity，登记受阻于 Y2 持有的 registryMutex。
            val taskZ = async { fixture.repository.genres(GenreQuery(serverId, otherLibraryId)) }
            testScheduler.runCurrent()
            assertFalse(taskZ.isCompleted, "Z 的登记应停在 registryMutex 上")

            // 等待已建立：推进 Δ，再放行 Y。
            clock.advance(delta)
            sessionGate.release()
            testScheduler.advanceUntilIdle()

            assertSuccess(taskX.await())
            assertSuccess(taskY.await())
            assertSuccess(taskY2.await())
            assertSuccess(taskZ.await())

            val records = participationSummaries(logger).map { participationExtras(it) }
            assertEquals(4, records.size, "四次 execute 各一条记录: $records")
            val xRecord = records.single { it[LogContext.EXTRA_CACHE_KIND] == "Libraries" }
            val genreRecords = records.filter { it[LogContext.EXTRA_CACHE_KIND] == "Genres" }
            assertEquals(3, genreRecords.size)
            // Y 是唯一在提交段里被挡住的那条（c1 在推进 Δ 之前读、c2 在之后读）。
            val yRecord = genreRecords.single { it.participationNs("commit_ns") == delta }
            val yIdentity = yRecord[LogContext.EXTRA_CACHE_IDENTITY]
            // Y2 与 Y 同 identity；Z 是另一个 identity。Y2 最终是并入 Y 还是自己成为生产者，
            // 取决于 state.mutex 的 FIFO 再取顺序（既有协调器行为），本用例不钉它。
            val y2Record = genreRecords.single { it !== yRecord && it[LogContext.EXTRA_CACHE_IDENTITY] == yIdentity }
            val zRecord = genreRecords.single { it[LogContext.EXTRA_CACHE_IDENTITY] != yIdentity }

            assertEquals(
                delta,
                xRecord.participationNs("after_produce_ns"),
                "X 的退出清理等待必须落在 after_produce: $xRecord",
            )
            assertEquals(0L, xRecord.participationNs("produce_ns"), "X 的 produce 在推进 Δ 之前就已结束: $xRecord")
            assertEquals("true", xRecord["cache.participation.commit_entered"])
            assertEquals(
                delta,
                zRecord.participationNs("before_produce_ns"),
                "Z 的登记等待必须落在 before_produce: $zRecord",
            )
            assertEquals(0L, yRecord.participationNs("before_produce_ns"), "Y 的等待在提交段里: $yRecord")
            assertTrue(y2Record.participationNs("total_ns") != null, "$y2Record")
            val xCommit = commitTimingExtras(
                commitTimingSummaries(logger).single { it.context?.extras?.get(LogContext.EXTRA_CACHE_KIND) == "Libraries" },
            )
            assertEquals(
                0L,
                xCommit.timingNs("total_ns"),
                "CT.1 的 total 只覆盖 commitRefresh 内部，不含退出清理的等待: $xCommit",
            )
            assertParticipationLayerIdentities(xRecord)
            assertParticipationLayerIdentities(yRecord)
            assertParticipationLayerIdentities(zRecord)
            assertParticipationLayerIdentities(y2Record)
        } finally {
            xNetworkGate.complete(Unit)
            sessionGate.release()
        }
    }

    /**
     * 单发会话门：武装后**只**挡住下一次 `emby.servers` 读取，此后读取照常通过。
     *
     * 为什么必须单发：P6 要让 Y 的提交回调被挡住，同时让随后 X 的提交回调、Y2/Z 的请求入口照常读到会话。
     * 多发门会把所有人都挡在会话读取上——那构造的就不是「registryMutex 连带等待」，而是会话门本身。
     */
    private class SingleShotSessionGateStore : MemorySettingsStore() {
        private val gate = CompletableDeferred<Unit>()
        private var armed = false

        val entered = CompletableDeferred<Unit>()
        var gatedReads = 0
            private set

        fun armNextRead() {
            armed = true
        }

        fun release() {
            gate.complete(Unit)
        }

        override suspend fun readString(key: String): String? {
            if (armed && key == "emby.servers") {
                armed = false
                gatedReads += 1
                entered.complete(Unit)
                gate.await()
            }
            return super.readString(key)
        }
    }

    /**
     * P7：提交阶段抛非取消异常 —— 区间两端可得时 produce/commit 都标 interrupted，
     * c2/t2 照常记录、`post_commit` 可得（测得值可为 0），outcome 是 execute 的实际出口。
     *
     * 门在回源返回**之前**武装，因此被挡住的必是提交回调里那次会话读取（回源返回到提交回调之间
     * 没有别的会话读取）；这里让它在武装后**抛异常**而不是等待。
     */
    @Test
    fun commitFailureKeepsProduceAndCommitInterrupted() = runTest {
        val store = ThrowingSessionGateStore()
        val base = CountingMediaDatasource(libraryItems = listOf(library("library-1", "One")))
        val datasource = object : MediaDatasource by base {
            override suspend fun libraries(
                session: DatasourceAuthSession,
                query: LibraryQuery,
            ): DatasourceResult<List<LibrarySummary>> {
                store.armNextRead()
                return base.libraries(session, query)
            }
        }
        val logger = RecordingAppLogger()
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            settingsStore = store,
            logger = logger,
            monotonicClock = MutableNanoClock(),
        )

        val error = assertFailure(fixture.repository.libraries(LibraryQuery(serverId)))
        val storageFailure = assertIs<DomainError.StorageFailure>(error, "既有 withStorageErrorMapping 映射不变")
        assertTrue(
            storageFailure.cause?.contains("session read exploded") == true,
            "原异常原因必须保留可查: ${storageFailure.cause}",
        )

        val extras = participationExtras(participationSummaries(logger).single())
        assertEquals("failed", extras["cache.participation.outcome"])
        assertEquals("IllegalStateException", extras["cache.participation.error_kind"])
        assertFalse(extras.hasParticipation("result"), "异常出口没有 result: $extras")
        assertEquals("true", extras["cache.participation.produced"])
        assertEquals("true", extras["cache.participation.commit_entered"])
        assertTrue(extras.hasParticipation("commit_ns"), "c1/c2 都可读 ⇒ commit 段照常记录: $extras")
        assertTrue(extras.hasParticipation("post_commit_ns"), "post_commit 端点可得，测得值可以为 0: $extras")
        assertTrue(extras.hasParticipation("after_produce_ns"), "$extras")
        assertEquals("produce_ns,commit_ns", extras["cache.participation.interrupted"])
        assertParticipationLayerIdentities(extras)
    }

    /** P7：提交期间取消 —— outcome=cancelled、commit 标 interrupted、取消原样传播。 */
    @Test
    fun cancellationInsideCommitMarksCommitInterrupted() = runTest {
        val waitNanos = 3_000_000L
        val clock = MutableNanoClock()
        val store = GatedSessionSettingsStore()
        val base = CountingMediaDatasource(libraryItems = listOf(library("library-1", "One")))
        val datasource = object : MediaDatasource by base {
            override suspend fun libraries(
                session: DatasourceAuthSession,
                query: LibraryQuery,
            ): DatasourceResult<List<LibrarySummary>> {
                store.arm()
                return base.libraries(session, query)
            }
        }
        val logger = RecordingAppLogger()
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            settingsStore = store,
            logger = logger,
            monotonicClock = clock,
        )

        val thrown = AtomicReference<Throwable?>()
        val task = launch {
            try {
                fixture.repository.libraries(LibraryQuery(serverId))
            } catch (error: Throwable) {
                thrown.set(error)
                throw error
            }
        }
        try {
            store.entered.await()
            clock.advance(waitNanos)
            task.cancel()
            testScheduler.runCurrent()

            val extras = participationExtras(participationSummaries(logger).single())
            assertEquals("cancelled", extras["cache.participation.outcome"])
            assertEquals("true", extras["cache.participation.commit_entered"])
            assertEquals(
                waitNanos,
                extras.participationNs("commit_ns"),
                "被取消的那一段必须留在 commit 里: $extras",
            )
            // 提交在 produce 之内：取消同时打断两者，两段都该列进 interrupted。
            assertEquals("produce_ns,commit_ns", extras["cache.participation.interrupted"])
            assertTrue(extras.hasParticipation("post_commit_ns"), "$extras")
            assertIs<CancellationException>(thrown.get(), "取消按原调用契约传播")
        } finally {
            store.releaseGate()
        }
        task.join()
    }

    /**
     * P7：会话 / generation 拒绝 —— 进过 `commitRefresh` 并正常返回，**不标** commit interrupted，
     * 也不把 returned/failure 读成物理提交失败。
     */
    @Test
    fun rejectionPathsRecordCommitEntryWithoutInterruption() = runTest {
        // (a) 会话身份在飞行中变化：回调进过、会话检查拒绝、正常返回 false。
        val sessionEntered = CompletableDeferred<Unit>()
        val sessionRelease = CompletableDeferred<Unit>()
        val sessionBase = CountingMediaDatasource(libraryItems = listOf(library("library-1", "One")))
        val sessionDatasource = object : MediaDatasource by sessionBase {
            override suspend fun libraries(
                session: DatasourceAuthSession,
                query: LibraryQuery,
            ): DatasourceResult<List<LibrarySummary>> {
                sessionEntered.complete(Unit)
                sessionRelease.await()
                return sessionBase.libraries(session, query)
            }
        }
        val sessionLogger = RecordingAppLogger()
        val sessionFixture = fixture(
            datasource = sessionDatasource,
            withSession = true,
            logger = sessionLogger,
            monotonicClock = MutableNanoClock(),
        )
        val sessionRequest = async { sessionFixture.repository.libraries(LibraryQuery(serverId)) }
        sessionEntered.await()
        writeStoredSession(sessionFixture.settingsStore, sessionFixture.tokenStore, userId = "user-2")
        sessionRelease.complete(Unit)
        assertIs<DomainError.ExternalFailure>(assertFailure(sessionRequest.await()))

        val sessionExtras = participationExtras(participationSummaries(sessionLogger).single())
        assertEquals("returned", sessionExtras["cache.participation.outcome"])
        assertEquals("failure", sessionExtras["cache.participation.result"])
        assertEquals("true", sessionExtras["cache.participation.commit_entered"])
        assertEquals("1", sessionExtras["cache.participation.commit_calls"])
        assertFalse(sessionExtras.hasParticipation("interrupted"), "正常返回的拒绝不是中断: $sessionExtras")
        assertFalse(sessionExtras.hasParticipation("measurement_invalid"), "$sessionExtras")
        assertTrue(sessionExtras.hasParticipation("commit_ns"))
        assertParticipationLayerIdentities(sessionExtras)

        // (b) generation 拒绝：`commitIfCurrent` 直接返回 false，回调**没有**执行，但仍进过 commitRefresh。
        val generationEntered = CompletableDeferred<Unit>()
        val generationRelease = CompletableDeferred<Unit>()
        val generationBase = CountingMediaDatasource(libraryItems = listOf(library("library-1", "One")))
        val generationDatasource = object : MediaDatasource by generationBase {
            override suspend fun libraries(
                session: DatasourceAuthSession,
                query: LibraryQuery,
            ): DatasourceResult<List<LibrarySummary>> {
                generationEntered.complete(Unit)
                generationRelease.await()
                return generationBase.libraries(session, query)
            }
        }
        val generationLogger = RecordingAppLogger()
        val generationFixture = fixture(
            datasource = generationDatasource,
            withSession = true,
            logger = generationLogger,
            monotonicClock = MutableNanoClock(),
        )
        val generationRequest = async { generationFixture.repository.libraries(LibraryQuery(serverId)) }
        generationEntered.await()
        generationFixture.inFlightCoordinator.invalidateServer(serverId.value)
        generationRelease.complete(Unit)
        assertIs<DomainError.ExternalFailure>(assertFailure(generationRequest.await()))

        val generationExtras = participationExtras(participationSummaries(generationLogger).single())
        assertEquals("returned", generationExtras["cache.participation.outcome"])
        assertEquals("failure", generationExtras["cache.participation.result"])
        assertEquals("true", generationExtras["cache.participation.commit_entered"])
        assertFalse(generationExtras.hasParticipation("interrupted"), "$generationExtras")
        assertTrue(generationExtras.hasParticipation("pre_commit_ns"), "回调没进不等于没进 commitRefresh: $generationExtras")
        assertParticipationLayerIdentities(generationExtras)
        // CT.1 的 outcome 仍是它自己的语义（generation 拒绝），两条记录各司其职。
        assertEquals(
            LogContext.CACHE_TIMING_OUTCOME_REJECTED_GENERATION,
            commitTimingExtras(commitTimingSummaries(generationLogger).single())[LogContext.CACHE_TIMING_OUTCOME],
        )
    }

    /** P9：同仓库重叠的两次 execute 各持独立记录，内容可区分、不串线。 */
    @Test
    fun overlappingCallsKeepSeparateParticipationRecords() = runTest {
        val clock = MutableNanoClock()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var libraryCalls = 0
        val base = CountingMediaDatasource(
            libraryItems = listOf(library("library-1", "One")),
            genreItems = listOf(Genre(GenreId("genre-1"), serverId, libraryId, "Action", emptyList())),
        )
        val datasource = object : MediaDatasource by base {
            override suspend fun libraries(
                session: DatasourceAuthSession,
                query: LibraryQuery,
            ): DatasourceResult<List<LibrarySummary>> {
                if (libraryCalls++ == 0) {
                    entered.complete(Unit)
                    release.await()
                }
                return base.libraries(session, query)
            }
        }
        val logger = RecordingAppLogger()
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            logger = logger,
            monotonicClock = clock,
        )

        val blocked = async { fixture.repository.libraries(LibraryQuery(serverId)) }
        entered.await()
        // 同一仓库、重叠的另一条 execute：它在被挡住的那条仍停在回源时跑完。
        assertSuccess(fixture.repository.genres(GenreQuery(serverId, libraryId)))
        clock.advance(4_000_000L)
        release.complete(Unit)
        testScheduler.advanceUntilIdle()
        assertSuccess(blocked.await())

        val records = participationSummaries(logger).map { participationExtras(it) }
        assertEquals(2, records.size)
        val libraryRecord = records.single { it[LogContext.EXTRA_CACHE_KIND] == "Libraries" }
        val genreRecord = records.single { it[LogContext.EXTRA_CACHE_KIND] == "Genres" }
        assertTrue(
            libraryRecord[LogContext.EXTRA_CACHE_IDENTITY] != genreRecord[LogContext.EXTRA_CACHE_IDENTITY],
            "两条记录必须各自绑定自己的 identity",
        )
        assertEquals(
            0L,
            genreRecord.participationNs("total_ns"),
            "后完成的那条不得吸收另一条的等待: $genreRecord",
        )
        assertEquals(4_000_000L, libraryRecord.participationNs("total_ns"), "$libraryRecord")
        assertParticipationLayerIdentities(libraryRecord)
        assertParticipationLayerIdentities(genreRecord)
    }

    /** P9：两个仓库实例共用同一个协调器，也不共用记录。 */
    @Test
    fun twoRepositoriesSharingOneCoordinatorDoNotShareRecords() = runTest {
        val clock = MutableNanoClock()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var libraryCalls = 0
        val baseA = CountingMediaDatasource(libraryItems = listOf(library("library-1", "One")))
        val datasourceA = object : MediaDatasource by baseA {
            override suspend fun libraries(
                session: DatasourceAuthSession,
                query: LibraryQuery,
            ): DatasourceResult<List<LibrarySummary>> {
                if (libraryCalls++ == 0) {
                    entered.complete(Unit)
                    release.await()
                }
                return baseA.libraries(session, query)
            }
        }
        val sharedCoordinator = CacheInFlightCoordinator()
        val logger = RecordingAppLogger()
        val first = fixture(
            datasource = datasourceA,
            withSession = true,
            logger = logger,
            monotonicClock = clock,
            inFlightCoordinator = sharedCoordinator,
        )
        val second = fixture(
            datasource = CountingMediaDatasource(
                genreItems = listOf(Genre(GenreId("genre-1"), serverId, libraryId, "Action", emptyList())),
            ),
            withSession = true,
            logger = logger,
            monotonicClock = clock,
            inFlightCoordinator = sharedCoordinator,
        )

        val blocked = async { first.repository.libraries(LibraryQuery(serverId)) }
        entered.await()
        // 另一个仓库实例（另一个 SqlDriver）在同一个协调器上跑完自己的一条参与。
        assertSuccess(second.repository.genres(GenreQuery(serverId, libraryId)))
        clock.advance(6_000_000L)
        release.complete(Unit)
        testScheduler.advanceUntilIdle()
        assertSuccess(blocked.await())

        val records = participationSummaries(logger).map { participationExtras(it) }
        assertEquals(2, records.size, "两个仓库实例各一条记录，不因共用协调器而合并: $records")
        assertEquals(
            0L,
            records.single { it[LogContext.EXTRA_CACHE_KIND] == "Genres" }.participationNs("total_ns"),
            "第二个仓库实例的记录不得吸收第一个实例的等待: $records",
        )
        assertEquals(
            6_000_000L,
            records.single { it[LogContext.EXTRA_CACHE_KIND] == "Libraries" }.participationNs("total_ns"),
            "$records",
        )
    }

    /**
     * P9：不经 `execute` 的路径不产生参与记录，也不污染正在进行的另一条参与。
     *
     * `details()` 走 `refreshDetail` → `writeCachedDetail`（自己的 `cache.transaction`，不经协调器）；
     * 材料器旁路（`materializeEpisodeSummaryFromCachedSeries`）同样不经 `execute`。两者都不该留下记录。
     */
    @Test
    fun pathsOutsideExecuteLeaveNoParticipationRecordAndDoNotPolluteInFlightOnes() = runTest {
        val item = mediaItem("cp-bypass", "CP bypass")
        val detail = MediaDetail(
            ref = item.ref,
            title = item.title,
            type = MediaType.Movie,
            libraryId = libraryId,
        )
        val clock = MutableNanoClock()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var libraryCalls = 0
        val base = CountingMediaDatasource(
            libraryItems = listOf(library("library-1", "One")),
            detailResult = detail,
        )
        val datasource = object : MediaDatasource by base {
            override suspend fun libraries(
                session: DatasourceAuthSession,
                query: LibraryQuery,
            ): DatasourceResult<List<LibrarySummary>> {
                if (libraryCalls++ == 0) {
                    entered.complete(Unit)
                    release.await()
                }
                return base.libraries(session, query)
            }
        }
        val logger = RecordingAppLogger()
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            logger = logger,
            monotonicClock = clock,
        )

        // 先单独走一次详情写入：它不经 execute，因此一条参与记录都不该有。
        assertSuccess(fixture.repository.details(item.ref))
        assertEquals(
            emptyList(),
            participationSummaries(logger).map { it.message },
            "详情写入不经 execute，不得产生参与记录",
        )

        // 再做一次进行中的参与：详情写入不得把它的边界弄乱。
        val blocked = async { fixture.repository.libraries(LibraryQuery(serverId)) }
        entered.await()
        assertSuccess(fixture.repository.details(item.ref))
        clock.advance(2_000_000L)
        release.complete(Unit)
        testScheduler.advanceUntilIdle()
        assertSuccess(blocked.await())

        val records = participationSummaries(logger).map { participationExtras(it) }
        assertEquals(1, records.size, "只有那次 execute 产生记录: $records")
        val extras = records.single()
        assertEquals("load", extras["cache.participation.site"])
        assertEquals("1", extras["cache.participation.produce_calls"])
        assertEquals("1", extras["cache.participation.commit_calls"])
        assertEquals(2_000_000L, extras.participationNs("total_ns"), "$extras")
        assertParticipationLayerIdentities(extras)
    }

    /** P11：参与时钟抛普通异常 —— 业务结果与落库不变，记录标 invalid 而不是输出看似正常的耗时。 */
    @Test
    fun participationClockFailureDoesNotChangeBusinessResult() = runTest {
        val item = mediaItem("cp-clock", "CP clock")
        val logger = RecordingAppLogger()
        val fixture = fixture(
            datasource = CountingMediaDatasource(browseItems = listOf(item)),
            withSession = true,
            logger = logger,
            monotonicClock = FailingNanoClock(IllegalStateException("clock exploded")),
        )

        val browsed = assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId)))

        assertEquals(listOf(item.ref), browsed.map { it.ref }, "观测故障不得改变业务返回值")
        assertEquals(
            1L,
            fixture.driver.singleLong("SELECT COUNT(*) FROM CachedMediaItemContribution WHERE media_id = 'cp-clock'"),
            "观测故障不得改变落库结果",
        )
        val extras = participationExtras(participationSummaries(logger).single())
        assertEquals("true", extras["cache.participation.measurement_invalid"])
        assertTrue(
            extras["cache.participation.invalid_reason"]!!.startsWith("clock_error:"),
            "$extras",
        )
        assertEquals("t0,t1,c1,c2,t2,t3", extras["cache.participation.missing_boundaries"], "$extras")
        assertFalse(extras.hasParticipation("total_ns"), "读不出 t0/t3 时不得伪造 total: $extras")
        assertEquals("returned", extras["cache.participation.outcome"])
        assertEquals("success", extras["cache.participation.result"])
        // 业务失败路径叠加：同样是失败语义，不被观测故障改写。
        logger.entries.clear()
        val failingDatasource = object : MediaDatasource by CountingMediaDatasource() {
            override suspend fun libraries(
                session: DatasourceAuthSession,
                query: LibraryQuery,
            ): DatasourceResult<List<LibrarySummary>> =
                DatasourceResult.Failure(DatasourceError.ResponseFailure("upstream exploded"))
        }
        val failingFixture = fixture(
            datasource = failingDatasource,
            withSession = true,
            logger = logger,
            monotonicClock = FailingNanoClock(IllegalStateException("clock exploded")),
        )
        assertFailure(failingFixture.repository.libraries(LibraryQuery(serverId)))
        assertEquals(
            "failure",
            participationExtras(participationSummaries(logger).single())["cache.participation.result"],
            "业务失败照旧被记录为 returned/failure",
        )
    }

    /** P11：参与时钟抛 `CancellationException` —— 属于观测故障，不得把业务伪装成取消。 */
    @Test
    fun participationClockCancellationIsNotBusinessCancellation() = runTest {
        val item = mediaItem("cp-clock-cancel", "CP clock cancel")
        val logger = RecordingAppLogger()
        val fixture = fixture(
            datasource = CountingMediaDatasource(browseItems = listOf(item)),
            withSession = true,
            logger = logger,
            monotonicClock = FailingNanoClock(CancellationException("clock cancelled")),
        )

        val browsed = assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId)))

        assertEquals(listOf(item.ref), browsed.map { it.ref })
        val extras = participationExtras(participationSummaries(logger).single())
        assertEquals("returned", extras["cache.participation.outcome"], "时钟抛的取消不是业务取消: $extras")
        assertEquals("success", extras["cache.participation.result"])
        assertEquals("true", extras["cache.participation.measurement_invalid"])
    }

    /** P11：参与汇总 logger 抛异常 —— 不递归重试、不覆盖业务结果，既有汇总路径不受影响。 */
    @Test
    fun participationSummaryLoggerFailureDoesNotChangeBusinessResult() = runTest {
        val item = mediaItem("cp-logger", "CP logger")
        var participationAttempts = 0
        val logger = RecordingAppLogger { message ->
            if (message.startsWith("缓存协调器参与耗时")) {
                participationAttempts += 1
                throw IllegalStateException("participation logger exploded")
            }
        }
        val fixture = fixture(
            datasource = CountingMediaDatasource(browseItems = listOf(item)),
            withSession = true,
            logger = logger,
            monotonicClock = StepNanoClock(),
        )

        val browsed = assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId)))
        assertEquals(listOf(item.ref), browsed.map { it.ref }, "logger 抛异常不得覆盖业务结果")
        assertEquals(1, participationAttempts, "不递归重试、不补发")
        assertEquals(
            1L,
            fixture.driver.singleLong("SELECT COUNT(*) FROM CachedMediaItemContribution WHERE media_id = 'cp-logger'"),
        )
        // 既有 CT.1 汇总不受参与汇总的故障影响（只让新增那条抛，不扩大既有 logger 的隔离范围）。
        assertEquals(1, commitTimingSummaries(logger).size)

        // 业务失败叠加：仍然返回带原始错误的 Failure。
        logger.entries.clear()
        val failing = object : MediaDatasource by CountingMediaDatasource() {
            override suspend fun libraries(
                session: DatasourceAuthSession,
                query: LibraryQuery,
            ): DatasourceResult<List<LibrarySummary>> =
                DatasourceResult.Failure(DatasourceError.ResponseFailure("upstream exploded"))
        }
        val failingFixture = fixture(
            datasource = failing,
            withSession = true,
            logger = logger,
            monotonicClock = StepNanoClock(),
        )
        assertEquals("upstream exploded", assertFailure(failingFixture.repository.libraries(LibraryQuery(serverId))).message)
    }

    /** P11：logger 缺席 —— 允许看不到参与汇总，业务照常。 */
    @Test
    fun missingLoggerProducesNoParticipationSummary() = runTest {
        val item = mediaItem("cp-nologger", "CP nologger")
        val fixture = fixture(
            datasource = CountingMediaDatasource(browseItems = listOf(item)),
            withSession = true,
            logger = null,
            monotonicClock = StepNanoClock(),
        )

        val browsed = assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId)))

        assertEquals(listOf(item.ref), browsed.map { it.ref })
        assertEquals(
            1L,
            fixture.driver.singleLong("SELECT COUNT(*) FROM CachedMediaItemContribution WHERE media_id = 'cp-nologger'"),
        )
    }

    // ------------------------------------------------------------------
    // CT.1b.1 §4：**观测故障叠加真实业务取消**。
    //
    // 之前只有「时钟抛 CancellationException」的形状，那不能代替「业务协程真的被取消」。
    // 下面三条都先用门闩证明业务已经停在挂起点，再取消它。
    // ------------------------------------------------------------------

    /**
     * A5：业务真实取消 + 参与时钟抛普通异常。
     *
     * 到达证据：并入者拿到协调器的 joined 事件后才取消，故取消必然落在挂起的并入等待上。
     * 时钟故障的**影响范围**：`monotonicClock` 是仓储与 CT.1 共用的注入点，因此这条用例里 CT.1 的记录
     * 同样会失败（它的处理与本次一致：标 invalid、不影响业务）；下面断言的是**本参与对象自己**的
     * `clock_reads`，不是共享时钟的全局读取次数。
     */
    @Test
    fun cancelledBusinessKeepsItsPropagationWhileTheParticipationClockFails() = runTest {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var networkCalls = 0
        val base = CountingMediaDatasource(libraryItems = listOf(library("library-1", "One")))
        val datasource = object : MediaDatasource by base {
            override suspend fun libraries(
                session: DatasourceAuthSession,
                query: LibraryQuery,
            ): DatasourceResult<List<LibrarySummary>> {
                if (networkCalls++ == 0) {
                    entered.complete(Unit)
                    release.await()
                }
                return base.libraries(session, query)
            }
        }
        val joined = CompletableDeferred<Unit>()
        val coordinator = CacheInFlightCoordinator { event ->
            if (event.coordination == LogContext.CACHE_COORDINATION_JOINED) joined.complete(Unit)
        }
        val logger = RecordingAppLogger()
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            logger = logger,
            monotonicClock = FailingNanoClock(IllegalStateException("participation clock exploded")),
            inFlightCoordinator = coordinator,
        )

        val producer = async { fixture.repository.libraries(LibraryQuery(serverId)) }
        entered.await()
        val thrown = AtomicReference<Throwable?>()
        val joiner = launch {
            try {
                fixture.repository.libraries(LibraryQuery(serverId))
            } catch (error: Throwable) {
                thrown.set(error)
                throw error
            }
        }
        joined.await()

        try {
            joiner.cancel()
            testScheduler.runCurrent()

            val extras = participationExtras(participationSummaries(logger).single())
            assertEquals("cancelled", extras["cache.participation.outcome"], "业务取消的出口形态不变")
            assertEquals("false", extras["cache.participation.produced"])
            assertEquals("true", extras["cache.participation.measurement_invalid"])
            assertTrue(
                extras["cache.participation.invalid_reason"]!!.startsWith("clock_error:"),
                "时钟故障照旧尽可能出 invalid 记录: $extras",
            )
            assertEquals(
                "2",
                extras["cache.participation.clock_reads"],
                "本参与对象只尝试 t0/t3 各一次，不因失败重试: $extras",
            )
            assertFalse(extras.hasParticipation("total_ns"), "读不出 t0/t3 时不得伪造 total: $extras")
            assertIs<CancellationException>(
                thrown.get(),
                "取消按原契约传播，不被 clock_error 替换成观测故障",
            )
        } finally {
            release.complete(Unit)
        }

        testScheduler.advanceUntilIdle()
        assertSuccess(producer.await())
        joiner.join()
        assertEquals(1, networkCalls, "并入者不产生额外回源：业务只执行一次")
        assertEquals(
            1L,
            fixture.driver.singleLong("SELECT COUNT(*) FROM CachedLibrary WHERE cache_key LIKE 'libraries:%'"),
            "只写入一次",
        )
    }

    /**
     * A6：业务真实取消 + **仅新增参与汇总**的 logger 抛异常。
     *
     * 构造：陈旧命中触发 StaleRevalidate 后台刷新，回源返回**之前**武装会话门，于是刷新停在提交回调里
     * （确定到达挂起点，且此刻 `.12` 面包屑已写出）；随后取消收集协程 ⇒ 刷新协程被取消。
     * 注入只针对参与汇总那条 message：`.12`、CT.1 汇总与协调器 Debug 日志都不受影响。
     */
    @Test
    fun cancelledRefreshSurvivesAParticipationSummaryLoggerFailure() = runTest {
        val item = mediaItem("ct1b1-logger", "CT1B1 logger")
        var now = 1_000L
        var participationAttempts = 0
        val logger = RecordingAppLogger { message ->
            if (message.startsWith("缓存协调器参与耗时")) {
                participationAttempts += 1
                throw IllegalStateException("participation summary logger exploded")
            }
        }
        val sessionGate = GatedSessionSettingsStore()
        var browseCalls = 0
        val base = CountingMediaDatasource(browseItems = listOf(item))
        val datasource = object : MediaDatasource by base {
            override suspend fun browse(
                session: DatasourceAuthSession,
                query: MediaQuery,
            ): DatasourceResult<PagedResult<MediaItem>> {
                // 第二次 browse 就是陈旧刷新的那一次：回源返回前武装会话门。
                if (browseCalls++ >= 1) sessionGate.arm()
                return base.browse(session, query)
            }
        }
        // 与 DataModule 的装配同形：协调器观察者用同一个 logger、自己的 tag 写 Debug 日志。
        val coordinator = CacheInFlightCoordinator { event ->
            logger.log(
                LogLevel.Debug,
                tag = "CacheInFlightCoordinator",
                message = "缓存请求协调: ${event.coordination}",
                context = LogContext(domain = LogDomain.Library),
            )
        }
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            settingsStore = sessionGate,
            logger = logger,
            clock = { now },
            monotonicClock = StepNanoClock(),
            inFlightCoordinator = coordinator,
        )

        assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId)))
        logger.entries.clear()
        // 上面那次 DefaultMiss 刷新也发过一条参与汇总（同样命中注入、也已被吞掉），这里重新计数。
        participationAttempts = 0
        now += 12 * 60 * 60 * 1000L + 1L

        val emissions = mutableListOf<Resource<List<MediaItem>>>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observeBrowse(MediaQuery(serverId)).collect { emissions += it }
        }
        try {
            sessionGate.entered.await()
            assertEquals(1, sessionGate.gatedReads, "被挡住的必须是陈旧刷新提交回调里的会话读取")
            assertEquals(listOf(item.ref), emissions.last().value?.map { it.ref }, "陈旧数据已先返回")

            job.cancel()
            testScheduler.runCurrent()

            val breadcrumbs = commitPhaseBreadcrumbs(logger)
            assertEquals(1, breadcrumbs.size, "`.12` 面包屑不受参与汇总故障影响")
            val commitSummary = commitTimingExtras(commitTimingSummaries(logger).single())
            assertEquals(
                LogContext.CACHE_TIMING_OUTCOME_CANCELLED,
                commitSummary[LogContext.CACHE_TIMING_OUTCOME],
                "CT.1 汇总照常发出且如实记为取消",
            )
            assertTrue(
                logger.entries.any { it.tag == "CacheInFlightCoordinator" },
                "协调器 Debug 日志不受该注入影响",
            )
            assertEquals(1, participationAttempts, "新参与汇总只尝试一次，不补发、不递归")
            assertTrue(emissions.last().value != null, "取消前已把陈旧内容交给页面")
        } finally {
            sessionGate.releaseGate()
        }
        job.join()
    }

    /**
     * A7：业务真实取消 + logger 缺席。
     *
     * 取消语义不变、业务只执行一次、结果照常落库；没有 logger 时不要求产生任何汇总，
     * 也不新增别的日志器作兜底。
     */
    @Test
    fun cancelledBusinessKeepsItsSemanticsWithoutAnyLogger() = runTest {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var networkCalls = 0
        val base = CountingMediaDatasource(libraryItems = listOf(library("library-1", "One")))
        val datasource = object : MediaDatasource by base {
            override suspend fun libraries(
                session: DatasourceAuthSession,
                query: LibraryQuery,
            ): DatasourceResult<List<LibrarySummary>> {
                if (networkCalls++ == 0) {
                    entered.complete(Unit)
                    release.await()
                }
                return base.libraries(session, query)
            }
        }
        val joined = CompletableDeferred<Unit>()
        val coordinator = CacheInFlightCoordinator { event ->
            if (event.coordination == LogContext.CACHE_COORDINATION_JOINED) joined.complete(Unit)
        }
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            logger = null,
            monotonicClock = StepNanoClock(),
            inFlightCoordinator = coordinator,
        )

        val producer = async { fixture.repository.libraries(LibraryQuery(serverId)) }
        entered.await()
        val thrown = AtomicReference<Throwable?>()
        val joiner = launch {
            try {
                fixture.repository.libraries(LibraryQuery(serverId))
            } catch (error: Throwable) {
                thrown.set(error)
                throw error
            }
        }
        joined.await()

        try {
            joiner.cancel()
            testScheduler.runCurrent()
            assertIs<CancellationException>(thrown.get(), "没有 logger 也照样按原契约传播取消")
        } finally {
            release.complete(Unit)
        }

        testScheduler.advanceUntilIdle()
        assertSuccess(producer.await())
        joiner.join()
        assertEquals(1, networkCalls, "业务只执行一次")
        assertEquals(
            1L,
            fixture.driver.singleLong("SELECT COUNT(*) FROM CachedLibrary WHERE cache_key LIKE 'libraries:%'"),
        )
    }

    /**
     * P12：membership 的回源网络发生在 `execute` **内部**（produce 的 pre_commit 区间），
     * 该段时间计入单条参与记录的 `total_ns` / `produce_ns` / `pre_commit_ns`，而不污染 `before_produce_ns` 与 `commit_ns`。
     */
    @Test
    fun membershipNetworkTimeIsRecordedInsideSingleParticipationPreCommit() = runTest {
        val networkNanos = 8_000_000L
        val clock = MutableNanoClock()
        val base = CountingMediaDatasource(
            watchHistoryItems = listOf(mediaItem("cp-member", "CP member")),
            activityServerDate = Instant.parse("2026-08-30T07:30:51Z"),
        )
        val datasource = object : MediaDatasource by base {
            override suspend fun watchHistory(
                session: DatasourceAuthSession,
                query: MediaQuery,
            ): DatasourceResult<PagedResult<MediaItem>> {
                clock.advance(networkNanos)
                return base.watchHistory(session, query)
            }
        }
        val logger = RecordingAppLogger()
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            logger = logger,
            monotonicClock = clock,
        )

        assertSuccess(fixture.repository.synchronizeLibraryMembership(serverId))

        val extras = participationExtras(participationSummaries(logger).single())
        assertEquals("membership", extras["cache.participation.site"])
        assertEquals("true", extras["cache.participation.commit_entered"])
        assertEquals(
            networkNanos,
            extras.participationNs("total_ns"),
            "网络推进发生在 execute 内部（produce/pre_commit），必须完整计入 total_ns: $extras",
        )
        assertEquals(networkNanos, extras.participationNs("produce_ns"), "$extras")
        assertEquals(networkNanos, extras.participationNs("pre_commit_ns"), "$extras")
        assertEquals(0L, extras.participationNs("before_produce_ns"), "$extras")
        assertEquals(0L, extras.participationNs("commit_ns"), "$extras")
    }

    /**
     * P12：参与汇总发出位置 —— t3 之后、原调用点终态日志之前；`.12`、CT.1 汇总与其他既有日志的相对顺序不变。
     */
    @Test
    fun participationSummaryLandsBetweenCommitRecordsAndTheExistingTerminal() = runTest {
        val item = mediaItem("cp-order", "CP order")
        val logger = RecordingAppLogger()
        var now = 1_000L
        val fixture = fixture(
            datasource = CountingMediaDatasource(browseItems = listOf(item)),
            withSession = true,
            logger = logger,
            clock = { now },
            monotonicClock = StepNanoClock(),
        )

        assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId)))
        logger.entries.clear()
        now += 12 * 60 * 60 * 1000L + 1L

        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.repository.observeBrowse(MediaQuery(serverId)).collect { }
        }
        testScheduler.advanceUntilIdle()

        val stale = logger.entries.first {
            it.context?.extras?.get(LogContext.EXTRA_CACHE_RESULT) == LogContext.CACHE_RESULT_HIT_STALE
        }
        val sameTrace = logger.entries.filter { it.traceId == stale.traceId }
        val breadcrumbs = commitPhaseBreadcrumbs(logger).filter { it.traceId == stale.traceId }
        val commitSummaries = commitTimingSummaries(logger).filter { it.traceId == stale.traceId }
        val participation = participationSummaries(logger).filter { it.traceId == stale.traceId }
        val terminals = sameTrace.filter {
            it.context?.extras?.get(LogContext.EXTRA_REFRESH_STATUS) == LogContext.REFRESH_STATUS_SUCCESS
        }

        assertEquals(1, breadcrumbs.size, "`.12` 面包屑仍恰好一条")
        assertEquals(1, commitSummaries.size, "CT.1 汇总仍恰好一条")
        assertEquals(1, participation.size, "参与汇总恰好一条")
        assertEquals(1, terminals.size, "刷新终态仍恰好一条")
        val order = listOf(
            sameTrace.indexOf(breadcrumbs.single()),
            sameTrace.indexOf(commitSummaries.single()),
            sameTrace.indexOf(participation.single()),
            sameTrace.indexOf(terminals.single()),
        )
        assertEquals(order.sorted(), order, "顺序必须是 面包屑 → CT.1 汇总 → 参与汇总 → 终态: $order")
        assertParticipationKeysAreIndependent(participationExtras(participation.single()))
    }

    // ------------------------------------------------------------------
    // CT.4（ADR-0075）：一次**实际尝试获取 cacheWriteMutex** = 一条 `cache.write_lock.*` 记录。
    //
    // 与 `cache.timing.*`（一次 `commitRefresh`）和 `cache.participation.*`（一次 `execute`）都不是
    // 同一把尺子：本组用例只按本命名空间断言，不把三条记录相减或配对。全部走真实生产路径
    // （真仓储、真 Mutex、真 SQL、真协调器），并发形状由门闩与**正向到达证据**确定，不用 sleep、
    // 不用固定毫秒阈值，也不把只调用新 helper 的孤立单测冒充接入覆盖。
    // ------------------------------------------------------------------

    /** 只按命名空间筛选：不靠文案，避免改文案把用例变成永远为空。 */
    private fun writeLockRecords(logger: RecordingAppLogger): List<RecordingAppLogger.Entry> =
        logger.entries.filter { it.context?.extras?.containsKey(LogContext.CACHE_WRITE_LOCK_VERSION) == true }

    private fun writeLockExtras(entry: RecordingAppLogger.Entry): Map<String, String> =
        requireNotNull(entry.context?.extras) { "写锁记录必须带 extras" }

    private fun Map<String, String>.writeLockNs(suffix: String): Long? =
        this[LogContext.CACHE_WRITE_LOCK_PREFIX + suffix]?.toLong()

    private fun Map<String, String>.hasWriteLock(suffix: String): Boolean =
        containsKey(LogContext.CACHE_WRITE_LOCK_PREFIX + suffix)

    private fun Map<String, String>.writeLockOperation(): String? =
        this[LogContext.CACHE_WRITE_LOCK_OPERATION]

    /** 写锁记录不得混进另两个命名空间的键，也不得写驱动查看器状态的键或伪造请求身份。 */
    private fun assertWriteLockKeysAreIndependent(extras: Map<String, String>) {
        assertFalse(
            extras.keys.any {
                it.startsWith(LogContext.CACHE_TIMING_PREFIX) || it.startsWith(LogContext.CACHE_PARTICIPATION_PREFIX)
            },
            "写锁记录不得携带 CT.1 / CT.1b 的键: $extras",
        )
        assertFalse(
            extras.containsKey(LogContext.EXTRA_REFRESH_STATUS) ||
                extras.containsKey(LogContext.EXTRA_CACHE_RESULT) ||
                extras.containsKey(LogContext.EXTRA_CACHE_COMMIT) ||
                extras.containsKey(LogContext.EXTRA_CACHE_COMMIT_REJECTION),
            "写锁记录不得写会驱动查看器状态的键: $extras",
        )
        assertFalse(
            extras.keys.any { it.startsWith("http.") || it == "request.kind" },
            "写锁记录不得伪造请求身份: $extras",
        )
    }

    /** 三个子项都在时总项必须等于它们之和（相邻区间复用同一个边界读数，整数相减无舍入）。 */
    private fun assertWriteLockLayerIdentity(extras: Map<String, String>) {
        val total = extras.writeLockNs("total_ns")
        val wait = extras.writeLockNs("wait_ns")
        val body = extras.writeLockNs("body_ns")
        val tail = extras.writeLockNs("call_tail_ns")
        if (total != null && wait != null && body != null && tail != null) {
            assertEquals(total, wait + body + tail, "总项恒等式不成立: $extras")
        }
    }

    /** 边界坐标的取值（那次取时的原值）；缺席时为 null。 */
    private fun Map<String, String>.writeLockBoundaryNs(boundary: CacheWriteLockBoundary): Long? =
        this[boundary.logKey]?.toLong()

    /** 区间 →（起点坐标, 终点坐标）。区间是同一份读数的差值，故必须能用这两个坐标复算。 */
    private val writeLockIntervalEndpoints =
        mapOf(
            "total_ns" to (CacheWriteLockBoundary.WaitStart to CacheWriteLockBoundary.LockCallEnd),
            "wait_ns" to (CacheWriteLockBoundary.WaitStart to CacheWriteLockBoundary.BodyEnter),
            "body_ns" to (CacheWriteLockBoundary.BodyEnter to CacheWriteLockBoundary.BodyExit),
            "call_tail_ns" to (CacheWriteLockBoundary.BodyExit to CacheWriteLockBoundary.LockCallEnd),
        )

    /**
     * CT.4.1：**坐标与区间必须同源**——到达且读数成功的端点必须输出坐标，每个区间当且仅当它的两个
     * 端点在场时输出，且值恰好等于两个坐标之差。
     *
     * 这一条不是「再算一遍差值」：它以**坐标**为准（`end − start`），因此拿差值当坐标、或逐条归零
     * 的假坐标会在这里对不上。
     *
     * [absentBoundaries] 是本次尝试**确实没到达或读数失败**的端点（等锁取消时的 `body_enter` /
     * `body_exit`、单端点时钟故障的那一处）。其余端点一个都不许缺，也不许补 0。
     */
    private fun assertWriteLockEndpointsAndIntervals(
        extras: Map<String, String>,
        absentBoundaries: Set<CacheWriteLockBoundary> = emptySet(),
    ) {
        CacheWriteLockBoundary.canonicalOrder.forEach { boundary ->
            if (boundary in absentBoundaries) {
                assertNull(extras.writeLockBoundaryNs(boundary), "缺席的端点不得补 0 或沿用旧值: $extras")
            } else {
                assertNotNull(
                    extras.writeLockBoundaryNs(boundary),
                    "到达且读数成功的端点必须输出坐标（${boundary.logKey}）: $extras",
                )
            }
        }
        writeLockIntervalEndpoints.forEach { (suffix, endpoints) ->
            val (from, to) = endpoints
            val start = extras.writeLockBoundaryNs(from)
            val end = extras.writeLockBoundaryNs(to)
            val value = extras.writeLockNs(suffix)
            if (start == null || end == null) {
                assertNull(value, "端点缺席时不得输出区间 $suffix（不得补 0）: $extras")
            } else {
                assertEquals(end - start, value, "区间 $suffix 必须等于两个端点坐标之差: $extras")
            }
        }
    }

    /** 正常进入锁内并正常退出的记录共有的形状（含四个边界坐标）。 */
    private fun assertEnteredAndReturned(extras: Map<String, String>) {
        assertEquals("true", extras[LogContext.CACHE_WRITE_LOCK_ENTERED], "$extras")
        assertEquals(
            LogContext.CACHE_WRITE_LOCK_OUTCOME_RETURNED,
            extras[LogContext.CACHE_WRITE_LOCK_OUTCOME],
            "$extras",
        )
        assertTrue(extras.hasWriteLock("wait_ns"), "$extras")
        assertTrue(extras.hasWriteLock("body_ns"), "$extras")
        assertTrue(extras.hasWriteLock("call_tail_ns"), "$extras")
        assertFalse(extras.containsKey(LogContext.CACHE_WRITE_LOCK_MEASUREMENT_INVALID), "$extras")
        assertFalse(extras.containsKey(LogContext.CACHE_WRITE_LOCK_MISSING_BOUNDARIES), "$extras")
        assertFalse(extras.containsKey(LogContext.CACHE_WRITE_LOCK_INTERRUPTED), "$extras")
        assertWriteLockKeysAreIndependent(extras)
        assertWriteLockLayerIdentity(extras)
        assertWriteLockEndpointsAndIntervals(extras)
    }

    /**
     * 「原异常没有被替换」的判据：**类型与消息必须是业务异常本身，且异常链里能找回业务异常对象本体**。
     *
     * 这里不用 `assertSame`：kotlinx.coroutines 的栈恢复（`_COROUTINE._BOUNDARY`）会在异常跨
     * `withContext` 等协程边界时生成一个**副本**（副本的 cause 指回原对象），那是协程机制的行为，
     * 与观测无关，也不是「被观测替换」。走一遍 cause 链可把「观测/logger 抛的异常顶替了业务异常」
     * 与「协程机制复制了同一个业务异常」严格区分开：前者根本找不到业务异常本体。
     */
    private fun assertBusinessExceptionSurvived(expected: Throwable, actual: Throwable?) {
        val business = assertNotNull(actual, "业务异常必须照常抛出")
        assertEquals(expected::class, business::class, "抛出的必须是业务异常的类型，而不是观测的: $business")
        assertEquals(expected.message, business.message, "抛出的必须是业务异常的消息: $business")
        assertTrue(
            generateSequence(business) { it.cause }.any { it === expected },
            "异常链里必须能找回被注入的业务异常本体（观测不得替换或包装它）: $business",
        )
    }

    /** 归属写入的落库校验（判据不是「有没有日志」，而是「业务有没有照常发生」）。 */
    private fun assertAttributionStored(fixture: Fixture, mediaId: MediaId) {
        assertEquals(
            libraryId.value,
            fixture.cache.itemLibraryAttributionQueries
                .selectByServerAndItem(serverId.value, userId.value, mediaId.value)
                .executeAsOne(),
        )
    }

    /**
     * §6.1 无竞争正常返回：恰好一条，四个边界各取时一次，故每段正好一个步长。
     *
     * 时间源用步进时钟：取时次数与边界一一对应，因此断言与机器快慢无关；边界少取/多取一次立刻不等。
     *
     * CT.4.1：起点刻意是**非 0、也不是步长整数倍**的值，并逐条核对四个**坐标**的精确值——只对差值
     * 的断言挡不住「每条记录各自归零」的实现（差值全对、时间轴位置全错）。
     */
    @Test
    fun uncontendedWriteLockAttemptEmitsOneRecordWithExactBoundaries() = runTest {
        val step = 1_000_000L
        val origin = 4_000_000_007L
        val item = mediaItem("cwl-single", "CWL single")
        val logger = RecordingAppLogger()
        val fixture = fixture(
            withSession = true,
            logger = logger,
            monotonicClock = StepNanoClock(stepNs = step, startNs = origin),
        )

        fixture.repository.cacheItemLibraryAttribution(serverId, mapOf(item.ref.mediaId to libraryId))

        val extras = writeLockExtras(writeLockRecords(logger).single())
        assertEquals(CacheWriteLockAttempt.VERSION, extras[LogContext.CACHE_WRITE_LOCK_VERSION])
        assertEquals(LogContext.CACHE_WRITE_LOCK_OP_ITEM_LIBRARY_ATTRIBUTION, extras.writeLockOperation())
        assertTrue(requireNotNull(extras[LogContext.CACHE_WRITE_LOCK_LOCK_ID]).isNotBlank(), "锁实例标识不得为空")
        assertTrue(requireNotNull(extras[LogContext.CACHE_WRITE_LOCK_ATTEMPT_ID]).isNotBlank(), "尝试标识不得为空")
        assertFalse(
            extras.containsKey(LogContext.CACHE_WRITE_LOCK_PATH),
            "只有 commit_refresh 附带既有 path 分类: $extras",
        )
        assertEnteredAndReturned(extras)
        // wait_start → body_enter → body_exit → lock_call_end，每个边界恰好一次取时。
        assertEquals(1_000_000L, extras.writeLockNs("wait_ns"), "$extras")
        assertEquals(1_000_000L, extras.writeLockNs("body_ns"), "$extras")
        assertEquals(1_000_000L, extras.writeLockNs("call_tail_ns"), "$extras")
        assertEquals(3_000_000L, extras.writeLockNs("total_ns"), "$extras")
        assertEquals("4", extras[LogContext.CACHE_WRITE_LOCK_CLOCK_READS], "$extras")
        // CT.4.1：四个坐标是**那次取时的原值**，不是差值、也没有被归零。
        assertEquals(origin + step, extras.writeLockBoundaryNs(CacheWriteLockBoundary.WaitStart), "$extras")
        assertEquals(origin + 2 * step, extras.writeLockBoundaryNs(CacheWriteLockBoundary.BodyEnter), "$extras")
        assertEquals(origin + 3 * step, extras.writeLockBoundaryNs(CacheWriteLockBoundary.BodyExit), "$extras")
        assertEquals(
            origin + 4 * step,
            extras.writeLockBoundaryNs(CacheWriteLockBoundary.LockCallEnd),
            "$extras",
        )
        assertAttributionStored(fixture, item.ref.mediaId)
    }

    /**
     * §6.2 同锁两次调用竞争：第二次的 `wait_start` 落在第一次的**锁内区间**里，两次的分类与尝试标识都不串线。
     *
     * 到达证据：第一次尝试停在锁内的 SQL 门闩（`holderSqlEntered`）；第二次尝试的 `wait_start` 由步进时钟的
     * 第 3 次读数标记（前两次是第一次尝试的 `wait_start` / `body_enter`，故第 3 次只可能是它）——
     * 门闩只在拿到这条证据之后才放行，因此「谁先谁后」不依赖 sleep，也不依赖日志顺序。
     *
     * CT.4.1：认人只看**时间轴坐标**（先开始等待的那条是持有者），重叠关系也全部由两条记录自己发出的
     * 坐标核对——不用「哪条 wait 更短」，不用日志输出顺序。
     */
    @Test
    fun contendedWriteLockAttemptsKeepSeparateIdentitiesAndWaitInsideTheHoldersBody() = runTest {
        val step = 1_000_000L
        val origin = 9_000_000_011L
        val holderItem = mediaItem("cwl-holder", "CWL holder")
        val waiterItem = mediaItem("cwl-waiter", "CWL waiter")
        val executor = Executors.newFixedThreadPool(2) { runnable -> Thread(runnable, "ct4-contended") }
        val holderSqlEntered = CompletableDeferred<Unit>()
        val holderSqlGate = CompletableDeferred<Unit>()
        val gateConsumed = AtomicBoolean(false)
        val recorder = SqlStatementRecorder(onExecute = { sql ->
            if (!gateConsumed.get() && sql.contains("ItemLibraryAttribution")) {
                gateConsumed.set(true)
                holderSqlEntered.complete(Unit)
                // 第一次尝试持锁期间停在这里：只有它挡住了第二次尝试。
                runBlocking { holderSqlGate.await() }
            }
        })
        val secondWaitStarted = CompletableDeferred<Unit>()
        val clock = StepNanoClock(step, origin) { reads -> if (reads == 3) secondWaitStarted.complete(Unit) }
        val logger = RecordingAppLogger()
        val fixture = fixture(
            withSession = true,
            logger = logger,
            storageContext = executor.asCoroutineDispatcher(),
            statementRecorder = recorder,
            monotonicClock = clock,
        )

        val holder = backgroundScope.launch {
            fixture.repository.cacheItemLibraryAttribution(serverId, mapOf(holderItem.ref.mediaId to libraryId))
        }
        holderSqlEntered.await()
        val waiter = backgroundScope.launch {
            fixture.repository.cacheItemLibraryAttribution(serverId, mapOf(waiterItem.ref.mediaId to libraryId))
        }
        secondWaitStarted.await()
        holderSqlGate.complete(Unit)
        holder.join()
        waiter.join()
        executor.shutdownNow()

        val records = writeLockRecords(logger).map(::writeLockExtras)
        assertEquals(2, records.size, "两次尝试各一条记录: $records")
        records.forEach { assertEnteredAndReturned(it) }
        assertEquals(
            1,
            records.map { it.getValue(LogContext.CACHE_WRITE_LOCK_LOCK_ID) }.distinct().size,
            "同一仓储实例只有一把锁: $records",
        )
        assertEquals(
            2,
            records.map { it.getValue(LogContext.CACHE_WRITE_LOCK_ATTEMPT_ID) }.distinct().size,
            "两次尝试的标识必须不同（不串线）: $records",
        )
        records.forEach {
            assertEquals(
                LogContext.CACHE_WRITE_LOCK_OP_ITEM_LIBRARY_ATTRIBUTION,
                it.writeLockOperation(),
                "两次调用同一分类，且不得被对方的记录顶替: $records",
            )
        }
        // 认人只看时间轴：先开始等待的那条是**持有者**（A），另一条是等待者（B）。
        // 不按日志顺序、也不按「哪条 wait 更短」——后者仍是差值，不给出两条记录之间的位置关系。
        val holderExtras = requireNotNull(
            records.minByOrNull { requireNotNull(it.writeLockBoundaryNs(CacheWriteLockBoundary.WaitStart)) },
        ) { "两条记录都必须带 wait_start 坐标: $records" }
        val waiterExtras = records.single { it !== holderExtras }
        val holderWaitStart = requireNotNull(holderExtras.writeLockBoundaryNs(CacheWriteLockBoundary.WaitStart))
        val holderEnter = requireNotNull(holderExtras.writeLockBoundaryNs(CacheWriteLockBoundary.BodyEnter))
        val holderExit = requireNotNull(holderExtras.writeLockBoundaryNs(CacheWriteLockBoundary.BodyExit))
        val waiterWaitStart = requireNotNull(waiterExtras.writeLockBoundaryNs(CacheWriteLockBoundary.WaitStart))
        val waiterEnter = requireNotNull(waiterExtras.writeLockBoundaryNs(CacheWriteLockBoundary.BodyEnter))
        // 读数的先后由门闩固定（见上面到达证据），故前四个读数必定落在 A 的 wait_start → A 的 body_exit。
        assertEquals(origin + step, holderWaitStart, "A 的 wait_start 是第 1 次读数: $records")
        assertEquals(origin + 2 * step, holderEnter, "A 的 body_enter 是第 2 次读数: $records")
        assertEquals(origin + 3 * step, waiterWaitStart, "B 的 wait_start 是第 3 次读数（门闩的放行条件）: $records")
        assertEquals(origin + 4 * step, holderExit, "A 的 body_exit 是第 4 次读数: $records")
        assertEquals(
            2 * step,
            holderExtras.writeLockNs("body_ns"),
            "第二次尝试的 wait_start 必须落在第一次的锁内区间里: $holderExtras",
        )
        // 共同时间轴上的重叠关系（这两条断言就是「坐标」相对「差值」多出来的信息）：
        // B 的等待起点落在 A 的锁内工作区间内（不早于 A 的 body_enter、不晚于 A 的 body_exit），
        // 且同一时刻只有一条记录在锁内：A.body_exit ≤ B.body_enter。
        assertTrue(
            waiterWaitStart >= holderEnter,
            "B 的 wait_start 不得早于 A 的 body_enter（同一把锁不可能同时被两条记录持有）: $records",
        )
        assertTrue(
            waiterWaitStart <= holderExit,
            "B 的 wait_start 不得晚于 A 的 body_exit（B 是在 A 持锁期间开始等的）: $records",
        )
        assertTrue(
            holderExit <= waiterEnter,
            "A.body_exit ≤ B.body_enter：A 退出锁内之前 B 不得进入: $records",
        )
        assertTrue(
            requireNotNull(waiterExtras.writeLockNs("wait_ns")) >= 2 * step,
            "等待者的获取锁前区间必须跨过持有者的锁内退出: $waiterExtras",
        )
        // 刻意**不**断言 A.lock_call_end ≤ B.body_enter：A 退出锁内之后先解锁，B 可能先恢复并进入锁内，
        // 而 A 的 lock_call_end 读数晚于它自己的续体恢复——两者的先后由调度决定，不是契约。
        assertAttributionStored(fixture, holderItem.ref.mediaId)
        assertAttributionStored(fixture, waiterItem.ref.mediaId)
    }

    /**
     * §6.3 等锁期间取消：`entered=false`、三个子区间都不写（不伪造持有），原取消继续传播。
     *
     * 构造同 CT.1 的等锁取消用例：一条归属写入被测试侧 SQL 门卡在事务里，因而**确实持有** `cacheWriteMutex`；
     * 被测的 `libraries` 提交于是停在等锁那一步，取消只可能落在锁上。
     */
    @Test
    fun cancellationWhileWaitingForTheWriteLockKeepsEnteredFalseAndPropagates() = runTest {
        val holderItem = mediaItem("cwl-cancel-holder", "CWL cancel holder")
        val executor = Executors.newFixedThreadPool(2) { runnable -> Thread(runnable, "ct4-cancel-wait") }
        val holderSqlEntered = CompletableDeferred<Unit>()
        val holderSqlGate = CompletableDeferred<Unit>()
        val gateConsumed = AtomicBoolean(false)
        val recorder = SqlStatementRecorder(onExecute = { sql ->
            if (!gateConsumed.get() && sql.contains("ItemLibraryAttribution")) {
                gateConsumed.set(true)
                holderSqlEntered.complete(Unit)
                runBlocking { holderSqlGate.await() }
            }
        })
        val refreshPassedDatasource = CompletableDeferred<Unit>()
        val base = CountingMediaDatasource()
        val datasource = object : MediaDatasource by base {
            override suspend fun libraries(
                session: DatasourceAuthSession,
                query: LibraryQuery,
            ): DatasourceResult<List<LibrarySummary>> {
                val result = base.libraries(session, query)
                refreshPassedDatasource.complete(Unit)
                return result
            }
        }
        val logger = RecordingAppLogger()
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            logger = logger,
            storageContext = executor.asCoroutineDispatcher(),
            statementRecorder = recorder,
            monotonicClock = StepNanoClock(),
        )

        val holder = backgroundScope.launch {
            fixture.repository.cacheItemLibraryAttribution(serverId, mapOf(holderItem.ref.mediaId to libraryId))
        }
        holderSqlEntered.await()
        val thrown = AtomicReference<Throwable?>()
        val attempt = launch {
            try {
                fixture.repository.libraries(LibraryQuery(serverId, cachePolicy = CachePolicy.ForceRefresh))
            } catch (error: Throwable) {
                thrown.set(error)
                throw error
            }
        }
        refreshPassedDatasource.await()
        // 此刻被测协程已推进到等锁：先让它真正挂起在 Mutex.lock() 上，再取消。
        testScheduler.runCurrent()
        attempt.cancel()
        attempt.join()
        // 放行持有者并等它跑完：它的记录在解锁之后才发，故必须收齐两条再核对分类是否串线。
        holderSqlGate.complete(Unit)
        holder.join()
        executor.shutdownNow()

        val records = writeLockRecords(logger).map(::writeLockExtras)
        assertEquals(2, records.size, "持有者与等待者各一条: $records")
        val cancelled = records.single {
            it.writeLockOperation() == LogContext.CACHE_WRITE_LOCK_OP_COMMIT_REFRESH
        }
        assertEquals(
            CommitWritePath.Libraries.logValue,
            cancelled[LogContext.CACHE_WRITE_LOCK_PATH],
            "commit_refresh 附带既有写入路径分类: $cancelled",
        )
        assertEquals("false", cancelled[LogContext.CACHE_WRITE_LOCK_ENTERED], "$cancelled")
        assertEquals(
            LogContext.CACHE_WRITE_LOCK_OUTCOME_CANCELLED,
            cancelled[LogContext.CACHE_WRITE_LOCK_OUTCOME],
            "取消必须被观察为取消: $cancelled",
        )
        assertEquals("JobCancellationException", cancelled[LogContext.CACHE_WRITE_LOCK_ERROR_KIND], "$cancelled")
        assertFalse(cancelled.hasWriteLock("wait_ns"), "没进过锁就不得伪造获取锁前区间: $cancelled")
        assertFalse(cancelled.hasWriteLock("body_ns"), "等锁取消时不得伪造锁内工作区间: $cancelled")
        assertFalse(cancelled.hasWriteLock("call_tail_ns"), "$cancelled")
        assertNotNull(
            cancelled.writeLockNs("total_ns"),
            "未进入锁内时总项仍可得（等待到取消的时长），且不是 0 以外的伪造: $cancelled",
        )
        // CT.4.1：等锁取消时到达的是 wait_start 与 lock_call_end，两者照常输出坐标；body_enter/body_exit
        // 从未到达，故**不输出锁内坐标**（不是 0），依赖它们的读数的区间也一并缺席。
        assertWriteLockEndpointsAndIntervals(
            cancelled,
            absentBoundaries = setOf(CacheWriteLockBoundary.BodyEnter, CacheWriteLockBoundary.BodyExit),
        )
        assertFalse(cancelled.containsKey(LogContext.CACHE_WRITE_LOCK_MEASUREMENT_INVALID), "$cancelled")
        assertFalse(
            cancelled.containsKey(LogContext.CACHE_WRITE_LOCK_MISSING_BOUNDARIES),
            "从未到达的边界不是读数缺失: $cancelled",
        )
        assertFalse(
            cancelled.containsKey(LogContext.CACHE_WRITE_LOCK_INTERRUPTED),
            "没有 body_enter 就不得虚构中断区间: $cancelled",
        )
        assertWriteLockKeysAreIndependent(cancelled)
        val holderExtras = records.single {
            it.writeLockOperation() == LogContext.CACHE_WRITE_LOCK_OP_ITEM_LIBRARY_ATTRIBUTION
        }
        assertEnteredAndReturned(holderExtras)
        assertNotEquals(
            holderExtras[LogContext.CACHE_WRITE_LOCK_ATTEMPT_ID],
            cancelled[LogContext.CACHE_WRITE_LOCK_ATTEMPT_ID],
            "两次尝试的标识不得相同",
        )
        assertIs<CancellationException>(thrown.get(), "原取消必须原样传播")
        assertTrue(attempt.isCancelled)
    }

    /**
     * §6.4 锁内业务异常：记录退出情况、原异常不被替换，随后的调用仍可取得同一把锁。
     *
     * 注入点是写语句钩子抛异常（事务因此回滚），故它确实是「锁内业务块抛出」而非观测自身抛出。
     */
    @Test
    fun failureInsideTheWriteLockIsRecordedAndTheLockStaysUsable() = runTest {
        val item = mediaItem("cwl-body-failure", "CWL body failure")
        val laterItem = mediaItem("cwl-after-failure", "CWL after failure")
        val injected = IllegalStateException("attribution insert exploded")
        val armed = AtomicBoolean(true)
        val recorder = SqlStatementRecorder(onExecute = { sql ->
            if (armed.getAndSet(false) && sql.contains("ItemLibraryAttribution")) throw injected
        })
        val logger = RecordingAppLogger()
        val fixture = fixture(
            withSession = true,
            logger = logger,
            statementRecorder = recorder,
            monotonicClock = StepNanoClock(),
        )

        val thrown = try {
            fixture.repository.cacheItemLibraryAttribution(serverId, mapOf(item.ref.mediaId to libraryId))
            null
        } catch (error: Throwable) {
            error
        }
        assertBusinessExceptionSurvived(injected, thrown)

        val extras = writeLockExtras(writeLockRecords(logger).single())
        assertEquals("true", extras[LogContext.CACHE_WRITE_LOCK_ENTERED], "$extras")
        assertEquals(
            LogContext.CACHE_WRITE_LOCK_OUTCOME_FAILED,
            extras[LogContext.CACHE_WRITE_LOCK_OUTCOME],
            "$extras",
        )
        assertEquals("IllegalStateException", extras[LogContext.CACHE_WRITE_LOCK_ERROR_KIND], "$extras")
        assertNotNull(
            extras.writeLockNs("body_ns"),
            "异常退出时仍要留下截至退出的锁内区间: $extras",
        )
        assertEquals("body_ns", extras[LogContext.CACHE_WRITE_LOCK_INTERRUPTED], "$extras")
        assertFalse(extras.containsKey(LogContext.CACHE_WRITE_LOCK_MEASUREMENT_INVALID), "$extras")
        assertWriteLockLayerIdentity(extras)

        // 观测没有改变解锁结果：随后一次调用仍能取得同一把锁并正常写入。
        logger.entries.clear()
        fixture.repository.cacheItemLibraryAttribution(serverId, mapOf(laterItem.ref.mediaId to libraryId))
        assertEnteredAndReturned(writeLockExtras(writeLockRecords(logger).single()))
        assertAttributionStored(fixture, laterItem.ref.mediaId)
    }

    /**
     * §6.4 锁内取消：记录 `cancelled` + `body_ns` 中断，原取消传播，锁随后仍可用。
     *
     * 取消是**真实的任务取消**：详情写入的锁内会话校验在读 `emby.servers` 时被门挡住，取消落在那次挂起上
     * （回源已在锁外完成，故取消不落在网络或登记处）。
     */
    @Test
    fun cancellationInsideTheWriteLockIsRecordedWithoutReplacingIt() = runTest {
        val detail = fullDetail()
        val settingsStore = GatedSessionSettingsStore()
        val base = CountingMediaDatasource(detailResult = detail)
        val datasource = object : MediaDatasource by base {
            override suspend fun details(
                session: DatasourceAuthSession,
                ref: MediaRef,
            ): DatasourceResult<MediaDetail> {
                // 回源已返回、正要进锁写缓存：把**锁内**那次会话读取挡住。
                settingsStore.arm()
                return base.details(session, ref)
            }
        }
        val logger = RecordingAppLogger()
        val fixture = fixture(
            datasource = datasource,
            withSession = true,
            settingsStore = settingsStore,
            logger = logger,
            monotonicClock = MutableNanoClock(),
        )

        val thrown = AtomicReference<Throwable?>()
        val task = launch {
            try {
                fixture.repository.details(detail.ref)
            } catch (error: Throwable) {
                thrown.set(error)
                throw error
            }
        }
        try {
            settingsStore.entered.await()
            task.cancel()
            testScheduler.runCurrent()

            val extras = writeLockExtras(writeLockRecords(logger).single())
            assertEquals(LogContext.CACHE_WRITE_LOCK_OP_MEDIA_DETAIL, extras.writeLockOperation())
            assertEquals("true", extras[LogContext.CACHE_WRITE_LOCK_ENTERED], "$extras")
            assertEquals(
                LogContext.CACHE_WRITE_LOCK_OUTCOME_CANCELLED,
                extras[LogContext.CACHE_WRITE_LOCK_OUTCOME],
                "$extras",
            )
            assertEquals("JobCancellationException", extras[LogContext.CACHE_WRITE_LOCK_ERROR_KIND], "$extras")
            assertEquals("body_ns", extras[LogContext.CACHE_WRITE_LOCK_INTERRUPTED], "$extras")
            assertFalse(extras.containsKey(LogContext.CACHE_WRITE_LOCK_MEASUREMENT_INVALID), "$extras")
            assertIs<CancellationException>(thrown.get(), "取消按原调用契约传播")
        } finally {
            settingsStore.releaseGate()
        }
        task.join()

        // 观测没有改变解锁结果：随后一次调用仍能取得同一把锁并写进缓存。
        logger.entries.clear()
        assertSuccess(fixture.repository.details(detail.ref))
        assertEnteredAndReturned(writeLockExtras(writeLockRecords(logger).single()))
    }

    /** §6.5 时钟全故障：不改业务结果，也不生成看似有效的耗时。 */
    @Test
    fun writeLockClockFailureKeepsBusinessAndEmitsNoFabricatedDurations() = runTest {
        val item = mediaItem("cwl-clock-down", "CWL clock down")
        val logger = RecordingAppLogger()
        val fixture = fixture(
            withSession = true,
            logger = logger,
            monotonicClock = FailingNanoClock(IllegalStateException("clock exploded")),
        )

        fixture.repository.cacheItemLibraryAttribution(serverId, mapOf(item.ref.mediaId to libraryId))

        val extras = writeLockExtras(writeLockRecords(logger).single())
        assertEquals(
            "true",
            extras[LogContext.CACHE_WRITE_LOCK_ENTERED],
            "读数失败不得把「已进入」抹成「未进入」: $extras",
        )
        assertEquals(
            LogContext.CACHE_WRITE_LOCK_OUTCOME_RETURNED,
            extras[LogContext.CACHE_WRITE_LOCK_OUTCOME],
            "$extras",
        )
        assertEquals("true", extras[LogContext.CACHE_WRITE_LOCK_MEASUREMENT_INVALID], "$extras")
        assertEquals("clock_error:IllegalStateException", extras[LogContext.CACHE_WRITE_LOCK_INVALID_REASON], "$extras")
        assertEquals(
            "wait_start,body_enter,body_exit,lock_call_end",
            extras[LogContext.CACHE_WRITE_LOCK_MISSING_BOUNDARIES],
            "已到达而读数缺失的边界要按稳定顺序逐个列出: $extras",
        )
        assertFalse(extras.hasWriteLock("total_ns"), "无可信时间时不得补 0 或伪造总项: $extras")
        assertFalse(extras.hasWriteLock("wait_ns"), "$extras")
        assertFalse(extras.hasWriteLock("body_ns"), "$extras")
        assertFalse(extras.hasWriteLock("call_tail_ns"), "$extras")
        // CT.4.1：四个**坐标**同样一个都不许输出——读数失败不是「坐标等于 0」。
        assertWriteLockEndpointsAndIntervals(
            extras,
            absentBoundaries = CacheWriteLockBoundary.canonicalOrder.toSet(),
        )
        assertEquals("4", extras[LogContext.CACHE_WRITE_LOCK_CLOCK_READS], "每个边界只尝试取时一次，失败不重试: $extras")
        assertFalse(extras.containsKey(LogContext.CACHE_WRITE_LOCK_INTERRUPTED), "$extras")
        assertWriteLockKeysAreIndependent(extras)
        // 业务结果不变。
        assertAttributionStored(fixture, item.ref.mediaId)
    }

    /**
     * CT.4.1 §5.5 单端点取时失败：**只**省略失败的那个端点与依赖它的区间，其余端点与区间照常输出，
     * 诊断如实（`clock_error` + `missing_boundaries`），业务不受影响。
     *
     * 四个边界各取时一次，故步进时钟的第 k 次读数就是第 k 个边界（同 §6.1 的对应关系）；一次只坏
     * 一个端点，用来钉住「不补 0、不沿用旧值、不把整条记录抹成不可用」。
     */
    private suspend fun TestScope.assertSingleBoundaryClockFailure(
        failOnRead: Int,
        failed: CacheWriteLockBoundary,
    ) {
        val item = mediaItem("cwl-clock-$failOnRead", "CWL clock $failOnRead")
        val logger = RecordingAppLogger()
        val fixture = fixture(
            withSession = true,
            logger = logger,
            monotonicClock = FailingReadNanoClock(failOnRead = failOnRead),
        )

        fixture.repository.cacheItemLibraryAttribution(serverId, mapOf(item.ref.mediaId to libraryId))

        val extras = writeLockExtras(writeLockRecords(logger).single())
        assertEquals("true", extras[LogContext.CACHE_WRITE_LOCK_ENTERED], "事实不随读数成败改变: $extras")
        assertEquals(
            LogContext.CACHE_WRITE_LOCK_OUTCOME_RETURNED,
            extras[LogContext.CACHE_WRITE_LOCK_OUTCOME],
            "$extras",
        )
        assertEquals("true", extras[LogContext.CACHE_WRITE_LOCK_MEASUREMENT_INVALID], "$extras")
        assertEquals("clock_error:IllegalStateException", extras[LogContext.CACHE_WRITE_LOCK_INVALID_REASON], "$extras")
        assertEquals(failed.label, extras[LogContext.CACHE_WRITE_LOCK_MISSING_BOUNDARIES], "$extras")
        assertEquals("4", extras[LogContext.CACHE_WRITE_LOCK_CLOCK_READS], "失败也不重试: $extras")
        assertFalse(extras.containsKey(LogContext.CACHE_WRITE_LOCK_INTERRUPTED), "$extras")
        assertWriteLockKeysAreIndependent(extras)
        assertWriteLockEndpointsAndIntervals(extras, absentBoundaries = setOf(failed))
        assertWriteLockLayerIdentity(extras)
        // 业务结果不变：观测坏了一个端点不影响落库。
        assertAttributionStored(fixture, item.ref.mediaId)
    }

    /** 第 1 次读数（`wait_start`）失败：锁内三个端点都在，`total_ns` 与 `wait_ns` 因缺端点而不输出。 */
    @Test
    fun writeLockWaitStartClockFailureKeepsTheOtherThreeEndpoints() = runTest {
        assertSingleBoundaryClockFailure(failOnRead = 1, failed = CacheWriteLockBoundary.WaitStart)
    }

    /** 第 2 次读数（`body_enter`）失败：`body_ns` / `wait_ns` 缺席，`call_tail_ns` 与 `total_ns` 照常。 */
    @Test
    fun writeLockBodyEnterClockFailureKeepsTheOtherThreeEndpoints() = runTest {
        assertSingleBoundaryClockFailure(failOnRead = 2, failed = CacheWriteLockBoundary.BodyEnter)
    }

    /** 第 3 次读数（`body_exit`）失败：`body_ns` / `call_tail_ns` 缺席，`total_ns` 与 `wait_ns` 照常。 */
    @Test
    fun writeLockBodyExitClockFailureKeepsTheOtherThreeEndpoints() = runTest {
        assertSingleBoundaryClockFailure(failOnRead = 3, failed = CacheWriteLockBoundary.BodyExit)
    }

    /** 第 4 次读数（`lock_call_end`）失败：`total_ns` / `call_tail_ns` 缺席，锁内两个端点与 `wait_ns` 照常。 */
    @Test
    fun writeLockLockCallEndClockFailureKeepsTheOtherThreeEndpoints() = runTest {
        assertSingleBoundaryClockFailure(failOnRead = 4, failed = CacheWriteLockBoundary.LockCallEnd)
    }

    /** §6.5 logger 故障：不改返回值与落库、不覆盖真实业务异常、不改变解锁结果。 */
    @Test
    fun writeLockLoggerFailureDoesNotReplaceResultExceptionOrUnlock() = runTest {
        // 计数是为了让本用例不会悄悄变成空转：它只有真的被写锁记录调用过，才证明 logger 故障不影响业务。
        val logged = AtomicInteger(0)
        fun throwingLogger(): RecordingAppLogger = RecordingAppLogger(onLog = { message ->
            if (message.startsWith("缓存业务写锁")) {
                logged.incrementAndGet()
                throw IllegalStateException("logger exploded")
            }
        })

        // (a) 业务成功：写入照常发生。
        val okItem = mediaItem("cwl-logger-down", "CWL logger down")
        val okFixture = fixture(withSession = true, logger = throwingLogger(), monotonicClock = StepNanoClock())
        okFixture.repository.cacheItemLibraryAttribution(serverId, mapOf(okItem.ref.mediaId to libraryId))
        assertAttributionStored(okFixture, okItem.ref.mediaId)

        // (b) 业务抛异常 + logger 抛异常：抛出的仍是业务异常本身。
        val failingItem = mediaItem("cwl-logger-and-failure", "CWL logger and failure")
        val injected = IllegalStateException("attribution insert exploded")
        val armed = AtomicBoolean(true)
        val recorder = SqlStatementRecorder(onExecute = { sql ->
            if (armed.getAndSet(false) && sql.contains("ItemLibraryAttribution")) throw injected
        })
        val failingFixture = fixture(
            withSession = true,
            logger = throwingLogger(),
            statementRecorder = recorder,
            monotonicClock = StepNanoClock(),
        )
        val thrown = try {
            failingFixture.repository.cacheItemLibraryAttribution(serverId, mapOf(failingItem.ref.mediaId to libraryId))
            null
        } catch (error: Throwable) {
            error
        }
        assertBusinessExceptionSurvived(injected, thrown)

        // (c) 解锁结果不变：两个装置随后都还能取到同一把锁并写入。
        failingFixture.repository.cacheItemLibraryAttribution(serverId, mapOf(failingItem.ref.mediaId to libraryId))
        assertAttributionStored(failingFixture, failingItem.ref.mediaId)
        val laterItem = mediaItem("cwl-logger-down-later", "CWL logger down later")
        okFixture.repository.cacheItemLibraryAttribution(serverId, mapOf(laterItem.ref.mediaId to libraryId))
        assertAttributionStored(okFixture, laterItem.ref.mediaId)

        assertTrue(
            logged.get() >= 3,
            "写锁记录必须真的经过这个抛异常的 logger，否则本用例是空转: ${logged.get()}",
        )
    }

    /** §6.6 多仓储实例：记录可区分，不误合成同一把锁。 */
    @Test
    fun twoRepositoriesReportDistinctWriteLocks() = runTest {
        val logger = RecordingAppLogger()
        val first = fixture(withSession = true, logger = logger, monotonicClock = StepNanoClock())
        val second = fixture(withSession = true, logger = logger, monotonicClock = StepNanoClock())
        val firstItem = mediaItem("cwl-first-repo", "CWL first repo")
        val secondItem = mediaItem("cwl-second-repo", "CWL second repo")

        first.repository.cacheItemLibraryAttribution(serverId, mapOf(firstItem.ref.mediaId to libraryId))
        second.repository.cacheItemLibraryAttribution(serverId, mapOf(secondItem.ref.mediaId to libraryId))

        val records = writeLockRecords(logger).map(::writeLockExtras)
        assertEquals(2, records.size, "$records")
        records.forEach { assertEnteredAndReturned(it) }
        assertEquals(
            2,
            records.map { it.getValue(LogContext.CACHE_WRITE_LOCK_LOCK_ID) }.distinct().size,
            "不同仓储实例的锁标识必须不同: $records",
        )
        assertEquals(
            2,
            records.map { it.getValue(LogContext.CACHE_WRITE_LOCK_ATTEMPT_ID) }.distinct().size,
            "$records",
        )
    }

    /** §6.7 四个生产调用点各接入一次：分类正确、每次恰好一条，且都走真实路径。 */
    @Test
    fun everyInstrumentedWriteLockSiteEmitsItsOwnOperationClass() = runTest {
        val item = mediaItem("cwl-sites", "CWL sites")
        val detail = fullDetail()
        val person = fullPersonDetail()
        val logger = RecordingAppLogger()
        val fixture = fixture(
            datasource = CountingMediaDatasource(
                browseItems = listOf(item),
                detailResult = detail,
                personDetailResult = person,
            ),
            withSession = true,
            logger = logger,
            monotonicClock = StepNanoClock(),
        )

        // 1) item_library_attribution（归属写入）
        fixture.repository.cacheItemLibraryAttribution(serverId, mapOf(item.ref.mediaId to libraryId))
        var extras = writeLockExtras(writeLockRecords(logger).single())
        assertEquals(LogContext.CACHE_WRITE_LOCK_OP_ITEM_LIBRARY_ATTRIBUTION, extras.writeLockOperation(), "$extras")
        assertEnteredAndReturned(extras)

        // 2) commit_refresh（提交写入，附带既有 path 分类）
        logger.entries.clear()
        assertSuccess(fixture.repository.libraries(LibraryQuery(serverId)))
        extras = writeLockExtras(writeLockRecords(logger).single())
        assertEquals(LogContext.CACHE_WRITE_LOCK_OP_COMMIT_REFRESH, extras.writeLockOperation(), "$extras")
        assertEquals(CommitWritePath.Libraries.logValue, extras[LogContext.CACHE_WRITE_LOCK_PATH], "$extras")
        assertEnteredAndReturned(extras)

        // 3) media_detail（详情写入）
        logger.entries.clear()
        assertSuccess(fixture.repository.details(detail.ref))
        extras = writeLockExtras(writeLockRecords(logger).single())
        assertEquals(LogContext.CACHE_WRITE_LOCK_OP_MEDIA_DETAIL, extras.writeLockOperation(), "$extras")
        assertFalse(extras.containsKey(LogContext.CACHE_WRITE_LOCK_PATH), "$extras")
        assertEnteredAndReturned(extras)

        // 4) person_detail（人物详情写入）
        logger.entries.clear()
        assertSuccess(fixture.repository.personDetails(person.ref))
        extras = writeLockExtras(writeLockRecords(logger).single())
        assertEquals(LogContext.CACHE_WRITE_LOCK_OP_PERSON_DETAIL, extras.writeLockOperation(), "$extras")
        assertFalse(extras.containsKey(LogContext.CACHE_WRITE_LOCK_PATH), "$extras")
        assertEnteredAndReturned(extras)
    }

    /**
     * §6.8 未走到取锁的分支不伪造锁尝试；锁内会话拒绝仍是一次真实尝试（且拒绝语义不变）。
     */
    @Test
    fun sessionRejectionInsideTheLockIsARecordedAttemptWhileEarlierReturnsAreNot() = runTest {
        // (a) 没有会话：cacheItemLibraryAttribution 在取锁前就返回。
        val noSessionLogger = RecordingAppLogger()
        val noSessionItem = mediaItem("cwl-no-session", "CWL no session")
        val noSessionFixture = fixture(logger = noSessionLogger, monotonicClock = StepNanoClock())
        noSessionFixture.repository.cacheItemLibraryAttribution(
            serverId,
            mapOf(noSessionItem.ref.mediaId to libraryId),
        )
        assertTrue(
            writeLockRecords(noSessionLogger).isEmpty(),
            "没走到取锁就不得伪造锁尝试: ${noSessionLogger.entries.map { it.message }}",
        )

        // (b) generation 拒绝：进了 commitRefresh，但协调器回调从未执行，故也没有锁尝试。
        val generationEntered = CompletableDeferred<Unit>()
        val generationRelease = CompletableDeferred<Unit>()
        val generationBase = CountingMediaDatasource(libraryItems = listOf(library("library-1", "One")))
        val generationDatasource = object : MediaDatasource by generationBase {
            override suspend fun libraries(
                session: DatasourceAuthSession,
                query: LibraryQuery,
            ): DatasourceResult<List<LibrarySummary>> {
                generationEntered.complete(Unit)
                generationRelease.await()
                return generationBase.libraries(session, query)
            }
        }
        val generationLogger = RecordingAppLogger()
        val generationFixture = fixture(
            datasource = generationDatasource,
            withSession = true,
            logger = generationLogger,
            monotonicClock = StepNanoClock(),
        )
        val generationRequest = async {
            generationFixture.repository.libraries(LibraryQuery(serverId))
        }
        generationEntered.await()
        generationFixture.inFlightCoordinator.invalidateServer(serverId.value)
        generationRelease.complete(Unit)
        assertIs<DomainError.ExternalFailure>(assertFailure(generationRequest.await()))
        assertTrue(
            writeLockRecords(generationLogger).isEmpty(),
            "回调没执行就没有锁尝试: ${generationLogger.entries.map { it.message }}",
        )

        // (c) 锁内会话身份变化：详情写入被拒绝，但锁作用域是**正常返回**的一次真实尝试。
        val detailSettings = MemorySettingsStore()
        val detailTokens = MemoryTokenStore()
        val detailBase = CountingMediaDatasource(detailResult = fullDetail())
        val detailDatasource = object : MediaDatasource by detailBase {
            override suspend fun details(
                session: DatasourceAuthSession,
                ref: MediaRef,
            ): DatasourceResult<MediaDetail> {
                // 回源期间会话被换掉：锁内的身份校验必须拒绝这次写入。
                writeStoredSession(detailSettings, detailTokens, userId = "user-2")
                return detailBase.details(session, ref)
            }
        }
        val detailLogger = RecordingAppLogger()
        val detailFixture = fixture(
            datasource = detailDatasource,
            withSession = true,
            settingsStore = detailSettings,
            tokenStore = detailTokens,
            logger = detailLogger,
            monotonicClock = StepNanoClock(),
        )
        val detailError = assertFailure(detailFixture.repository.details(fullDetail().ref))
        assertIs<DomainError.ExternalFailure>(detailError, "拒绝语义不变")
        val extras = writeLockExtras(writeLockRecords(detailLogger).single())
        assertEquals(LogContext.CACHE_WRITE_LOCK_OP_MEDIA_DETAIL, extras.writeLockOperation(), "$extras")
        assertEquals("true", extras[LogContext.CACHE_WRITE_LOCK_ENTERED], "$extras")
        assertEquals(
            LogContext.CACHE_WRITE_LOCK_OUTCOME_RETURNED,
            extras[LogContext.CACHE_WRITE_LOCK_OUTCOME],
            "锁作用域正常返回，不冒充业务成功/失败: $extras",
        )
        assertFalse(extras.containsKey(LogContext.CACHE_WRITE_LOCK_INTERRUPTED), "$extras")

        // (d) 详情缓存写失败仍返回详情（原语义），记录如实标 failed。
        val failingDetail = fullDetail()
        val injected = IllegalStateException("detail insert exploded")
        val armed = AtomicBoolean(true)
        val recorder = SqlStatementRecorder(onExecute = { sql ->
            if (armed.getAndSet(false) && sql.contains("CachedMediaDetail")) throw injected
        })
        val failingLogger = RecordingAppLogger()
        val failingFixture = fixture(
            datasource = CountingMediaDatasource(detailResult = failingDetail),
            withSession = true,
            logger = failingLogger,
            statementRecorder = recorder,
            monotonicClock = StepNanoClock(),
        )
        assertEquals(
            failingDetail,
            assertSuccess(failingFixture.repository.details(failingDetail.ref)),
            "缓存写失败不改变详情返回",
        )
        val failingExtras = writeLockExtras(writeLockRecords(failingLogger).single())
        assertEquals(LogContext.CACHE_WRITE_LOCK_OP_MEDIA_DETAIL, failingExtras.writeLockOperation(), "$failingExtras")
        assertEquals("true", failingExtras[LogContext.CACHE_WRITE_LOCK_ENTERED], "$failingExtras")
        assertEquals(
            LogContext.CACHE_WRITE_LOCK_OUTCOME_FAILED,
            failingExtras[LogContext.CACHE_WRITE_LOCK_OUTCOME],
            "$failingExtras",
        )
        assertEquals("IllegalStateException", failingExtras[LogContext.CACHE_WRITE_LOCK_ERROR_KIND], "$failingExtras")
        assertEquals("body_ns", failingExtras[LogContext.CACHE_WRITE_LOCK_INTERRUPTED], "$failingExtras")
    }

    /**
     * §6.9 发送位置：记录在**业务锁外**发出；`commit_refresh` 还在**协调器回调之外**发出。
     *
     * 装置：门控 logger 在发送这条记录时停住，期间跑两个探针——
     * - 探针 1 是一次归属写入：它需要 `cacheWriteMutex`，发送时该锁必须已释放；
     * - 探针 2 是 `invalidateServer`：它需要该 identity 的 `state.mutex`，而协调器回调正是在那把锁里跑，
     *   故它能完成即证明发送不在回调内（也不在协调器临界区里做日志 IO）。
     *
     * 两个探针都必须在门闩仍未放行时完成，且 `loggingGate` 未被提前完成——这条断言就是本用例的判据。
     */
    @Test
    fun writeLockRecordIsEmittedAfterUnlockAndOutsideTheCoordinatorCallback() = runTest {
        val executor = Executors.newFixedThreadPool(3) { runnable -> Thread(runnable, "ct4-emit") }
        val loggingEntered = CompletableDeferred<Unit>()
        val loggingGate = CompletableDeferred<Unit>()
        // 门只吃**第一条**写锁记录（提交尝试那条）：探针自己也会产生一条记录，若也把它挡住，
        // 「探针能否完成」就不再是在问「发送时锁是否已释放」。
        val gateConsumed = AtomicBoolean(false)
        val logger = RecordingAppLogger(onLog = { message ->
            if (message.startsWith("缓存业务写锁") && gateConsumed.compareAndSet(false, true)) {
                loggingEntered.complete(Unit)
                runBlocking { loggingGate.await() }
            }
        })
        val refreshedItem = mediaItem("cwl-emit", "CWL emit")
        val probeItem = mediaItem("cwl-emit-probe", "CWL emit probe")
        val fixture = fixture(
            datasource = CountingMediaDatasource(browseItems = listOf(refreshedItem)),
            withSession = true,
            logger = logger,
            storageContext = executor.asCoroutineDispatcher(),
            monotonicClock = StepNanoClock(),
        )

        val refresh = backgroundScope.launch {
            fixture.repository.libraries(LibraryQuery(serverId, cachePolicy = CachePolicy.ForceRefresh))
        }
        loggingEntered.await()
        assertTrue(gateConsumed.get(), "门必须是被写锁记录本身触发的，否则本用例是空转")

        val attributionDone = CompletableDeferred<Unit>()
        backgroundScope.launch {
            fixture.repository.cacheItemLibraryAttribution(serverId, mapOf(probeItem.ref.mediaId to libraryId))
            attributionDone.complete(Unit)
        }
        attributionDone.await()
        assertFalse(
            loggingGate.isCompleted,
            "日志发送必须发生在业务锁之外：发送期间第二次写入已经取到同一把锁",
        )

        val invalidated = CompletableDeferred<Unit>()
        backgroundScope.launch {
            fixture.inFlightCoordinator.invalidateServer(serverId.value)
            invalidated.complete(Unit)
        }
        invalidated.await()
        assertFalse(
            loggingGate.isCompleted,
            "commit_refresh 的发送必须发生在协调器回调之外：发送期间该 identity 的 state.mutex 取得到",
        )

        loggingGate.complete(Unit)
        refresh.join()
        executor.shutdownNow()

        // 门控不丢记录：提交尝试与探针各一条。
        assertEquals(2, writeLockRecords(logger).size, "记录条数不对: ${writeLockRecords(logger).map { it.message }}")
    }

    /**
     * 恒抛异常的单调时钟：用于观测故障隔离用例。
     */
    private class FailingNanoClock(private val failure: Throwable) : () -> Long {
        override fun invoke(): Long = throw failure
    }

    /**
     * 武装后下一次 `emby.servers` 读取**抛异常**（而不是等待），并记录到达次数。
     *
     * 与 `GatedSessionSettingsStore` 的分工：那个用来「挡住并取消」，这个用来构造「提交阶段抛非取消异常」。
     */
    private class ThrowingSessionGateStore : MemorySettingsStore() {
        private var armed = false

        fun armNextRead() {
            armed = true
        }

        override suspend fun readString(key: String): String? {
            if (armed && key == "emby.servers") {
                armed = false
                throw IllegalStateException("session read exploded")
            }
            return super.readString(key)
        }
    }

    private fun commitTimingSummaries(
        logger: RecordingAppLogger,
        intent: CacheRefreshIntent,
    ): List<RecordingAppLogger.Entry> =
        commitTimingSummaries(logger).filter {
            it.context?.extras?.get(LogContext.EXTRA_CACHE_INTENT) == intent.name
        }

    private fun assertFailure(result: DomainResult<*>): DomainError = assertIs<DomainResult.Failure>(result).error

    private fun SqlDriver.singleLong(sql: String): Long? = executeQuery(
        identifier = null,
        sql = sql,
        mapper = { cursor ->
            cursor.next().value
            QueryResult.Value(cursor.getLong(0))
        },
        parameters = 0,
        binders = null,
    ).value

    private fun SqlDriver.singleString(sql: String): String? = executeQuery(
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
        val sqlCacheLifecycle: SqlCacheLifecycle,
        // 与 cache 共用同一个（可能被 statementRecorder 包装过的）driver 构造（CT.5d）。
        val sharedScopeMediaGc: SharedScopeMediaGc,
        // 直接持有 driver：损坏快照测试需要绕过 SQLDelight 类型化 API 写入非法枚举值。
        val driver: SqlDriver,
        val datasource: MediaDatasource,
        val pendingOperationStore: PendingOperationStore,
        val settingsStore: SettingsStore,
        val tokenStore: TokenStore,
        val dataChangeBus: DataChangeBus,
        val inFlightCoordinator: CacheInFlightCoordinator,
    )

    private fun Fixture.userDataUseCase(): RealMediaUserDataUseCase = RealMediaUserDataUseCase(
        settingsStore = settingsStore,
        tokenStore = tokenStore,
        dataChangeBus = dataChangeBus,
        pendingOperationStore = pendingOperationStore,
    )

    private fun Fixture.cloneLocalMaterial(seedId: String, totalMembers: Int) {
        cache.transaction {
            driver.execute(null, "CREATE TEMP TABLE p5h_local_material_ids(media_id TEXT PRIMARY KEY)", 0, null)
            driver.execute(null, """
                WITH RECURSIVE ids(n) AS (
                    SELECT 1 UNION ALL SELECT n + 1 FROM ids WHERE n + 1 < ?
                )
                INSERT INTO p5h_local_material_ids SELECT 'limit-local-' || n FROM ids
            """.trimIndent(), 1) { bindLong(0, totalMembers.toLong()) }
            for ((table, idColumn) in listOf(
                "CachedMediaItem" to "media_id",
                "CachedMediaItemContribution" to "media_id",
                "CachedMediaUserState" to "media_id",
                "CachedMediaImage" to "owner_id",
                "CachedMediaLibraryMembership" to "media_id",
            )) {
                // Test-only schema inspection copies all columns from a valid production seed;
                // there is no application schema repair, synthetic summary or dangling member.
                val columns = driver.executeQuery(null, "PRAGMA table_info($table)", { cursor ->
                    QueryResult.Value(buildList {
                        while (cursor.next().value) add(requireNotNull(cursor.getString(1)))
                    })
                }, 0, null).value
                val values = columns.joinToString(", ") { if (it == idColumn) "ids.media_id" else "seed.$it" }
                driver.execute(null, """
                    INSERT INTO $table (${columns.joinToString(", ")})
                    SELECT $values FROM $table AS seed CROSS JOIN p5h_local_material_ids AS ids
                    WHERE seed.server_id = ? AND seed.user_id = ? AND seed.$idColumn = ?
                """.trimIndent(), 3) {
                    bindString(0, serverId.value)
                    bindString(1, userId.value)
                    bindString(2, seedId)
                }
            }
            driver.execute(null, "DROP TABLE p5h_local_material_ids", 0, null)
        }
    }

    private fun Fixture.copyMaterialToScope(mediaId: String, targetServer: String, targetUser: String) {
        for ((table, idColumn) in listOf("CachedMediaItem" to "media_id", "CachedMediaItemContribution" to "media_id",
            "CachedMediaUserState" to "media_id", "CachedMediaImage" to "owner_id")) {
            val columns = driver.executeQuery(null, "PRAGMA table_info($table)", { cursor ->
                QueryResult.Value(buildList { while (cursor.next().value) add(requireNotNull(cursor.getString(1))) })
            }, 0, null).value
            val values = columns.joinToString(", ") { if (it in setOf("server_id", "user_id")) "?" else it }
            driver.execute(null, """
                INSERT INTO $table (${columns.joinToString(", ")}) SELECT $values FROM $table
                WHERE server_id = ? AND user_id = ? AND $idColumn = ?
            """.trimIndent(), 5) {
                bindString(0, targetServer)
                bindString(1, targetUser)
                bindString(2, serverId.value)
                bindString(3, userId.value)
                bindString(4, mediaId)
            }
        }
        cache.cachedMediaLibraryMembershipQueries.insertOrReplaceLocal(targetServer, targetUser, mediaId)
    }

    private suspend fun Fixture.writeLocalTestIntent(ref: MediaRef, watched: Boolean, value: Boolean): DomainResult<Unit> =
        if (watched) {
            if (value) userDataUseCase().markWatched(ref) else userDataUseCase().markUnwatched(ref)
        } else {
            repository.setFavorite(ref, value)
        }

    private suspend fun TestScope.verifyLocalWriteRollback(watched: Boolean, failingTable: String) {
        val item = mediaItem("atomic-local", "Atomic local").copy(isFavorite = false,
            watchedState = WatchedState(serverId, userId, MediaId("atomic-local"), WatchStatus.InProgress,
                PlaybackPosition(30.seconds, 60.seconds)))
        val bus = RecordingDataChangeBus()
        val fixture = fixture(datasource = CountingMediaDatasource(browseItems = listOf(item)), withSession = true,
            dataChangeBus = bus,
            driverFactory = { JdbcSqliteDriver("jdbc:sqlite:${createTempDirectory("p5h-atomicity").resolve("cache.db")}") })
        var enqueueSignals = 0
        var stateSignals = 0
        val enqueueJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.pendingOperationStore.enqueueEvents.collect { enqueueSignals++ }
        }
        val stateJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.pendingOperationStore.stateChanges.collect { stateSignals++ }
        }
        try {
            assertSuccess(fixture.repository.browseOnce(MediaQuery(serverId)))
            fixture.repository.cacheItemLibraryAttribution(serverId, mapOf(item.ref.mediaId to libraryId))
            bus.recorded.clear()
            fixture.driver.execute(null,
                "CREATE TRIGGER p5h_write_abort BEFORE INSERT ON $failingTable BEGIN SELECT RAISE(ABORT, 'p5h write failure'); END;",
                0, null)

            val error = assertFailure(fixture.writeLocalTestIntent(item.ref, watched, value = true))

            if (watched) assertIs<DomainError.ExternalFailure>(error) else assertIs<DomainError.StorageFailure>(error)
            testScheduler.runCurrent()
            assertEquals(emptyList(), fixture.pendingOperationStore.pendingOperations())
            assertEquals(emptyList(), MediaMembershipStore(fixture.cache).allMediaIds(serverId, userId))
            assertEquals(emptyList(), bus.recorded.toList())
            assertEquals(0, enqueueSignals)
            assertEquals(0, stateSignals)
            val summary = assertSuccess(fixture.repository.cachedSummary(item.ref))
            assertFalse(summary.isFavorite)
            assertEquals(item.watchedState, summary.watchedState)
        } finally {
            enqueueJob.cancel()
            stateJob.cancel()
            fixture.driver.close()
        }
    }

    private data class RecordedSqlStatement(
        val sql: String,
        val parameters: Int,
        val isQuery: Boolean,
        val threadName: String = Thread.currentThread().name,
    )

    private class SqlStatementRecorder(
        // 写语句钩子：让测试能在**提交事务内部**制造一次真实写失败（ADR-0069 §3.2 要求
        // 「查询成功但落库失败」也不得推进水位）。此前该场景靠「条目 libraryId 为空使
        // groupByLibrary 在事务里抛异常」间接构造，而 §4.6 改为按库枚举后归属来自查询参数，
        // 空 libraryId 不再是失败源，故改用这个直接、与被测语义无关的注入点。
        //
        // 顺序刻意把 onQuery 放在最后：既有调用点用尾随 lambda 写成 `SqlStatementRecorder { sql -> ... }`，
        // 而 Kotlin 的尾随 lambda 绑定的是**最后一个**参数。把 onExecute 放前面，这些调用点的含义不变。
        private val onExecute: (String) -> Unit = {},
        private val afterQuery: (String) -> Unit = {},
        private val onQuery: (String) -> Unit = {},
    ) {
        val statements = java.util.concurrent.CopyOnWriteArrayList<RecordedSqlStatement>()

        fun reset() {
            statements.clear()
        }

        fun wrap(delegate: SqlDriver): SqlDriver = object : SqlDriver by delegate {
            override fun execute(
                identifier: Int?,
                sql: String,
                parameters: Int,
                binders: (SqlPreparedStatement.() -> Unit)?,
            ): QueryResult<Long> {
                statements += RecordedSqlStatement(sql, parameters, isQuery = false)
                onExecute(sql)
                return delegate.execute(identifier, sql, parameters, binders)
            }

            override fun <R> executeQuery(
                identifier: Int?,
                sql: String,
                mapper: (SqlCursor) -> QueryResult<R>,
                parameters: Int,
                binders: (SqlPreparedStatement.() -> Unit)?,
            ): QueryResult<R> {
                statements += RecordedSqlStatement(sql, parameters, isQuery = true)
                onQuery(sql)
                val result = delegate.executeQuery(identifier, sql, mapper, parameters, binders)
                afterQuery(sql)
                return result
            }
        }
    }

    private class ControllableTestDispatcher : CoroutineDispatcher() {
        var deferDispatches = false
        private val pending = ArrayDeque<Runnable>()

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            if (deferDispatches) {
                pending.addLast(block)
            } else {
                block.run()
            }
        }

        fun drainLifo() {
            while (pending.isNotEmpty()) {
                pending.removeLast().run()
            }
        }

        fun drainLifoKeepingOldest(keepCount: Int = 1) {
            while (pending.size > keepCount) {
                pending.removeLast().run()
            }
        }

        fun resumeAndDrain() {
            deferDispatches = false
            while (pending.isNotEmpty()) {
                pending.removeFirst().run()
            }
        }
    }

    @Test
    fun personDetailPayloadWorksContainStructureOnlyAndReadCurrentUserState() = runTest {
        val datasource = CountingMediaDatasource(personDetailResult = fullPersonDetail())
        val fixture = fixture(datasource = datasource, withSession = true)
        val ref = PersonRef(serverId, PersonId("person-1"), "Cached Actor")
        assertSuccess(fixture.repository.personDetails(ref))

        val stored = fixture.cache.cachedPersonDetailQueries
            .selectById(serverId.value, userId.value, ref.personId.value)
            .executeAsOne()
        val root = Json.parseToJsonElement(stored.payload).jsonObject
        val movie = root.getValue("mv").jsonArray.single().jsonObject
        assertFalse("ws" in movie)
        assertFalse("fav" in movie)
        assertEquals(2L, stored.payload_version)

        assertSuccess(
            fixture.repository.setFavorite(MediaRef(serverId, MediaId("movie-1")), favorite = false),
        )
        val cached = assertSuccess(fixture.repository.cachedPersonDetail(ref))
        assertEquals(false, cached.movies.single().isFavorite)
    }

    /** 记录总线事件，用于验证后台刷新的回传（ADR-0041 Amendment / ADR-0052 Decision 5）。 */
    private class RecordingDataChangeBus(
        // 事件发出时的额外动作。取消时机 (c) 的用例用它取消调用方：`emit` 现在位于存储块内、
        // 提交之后（ADR-0051 v1.2），因此这里正好是「已提交、还没返回给调用方」那一刻。
        private val onEmit: (DataChangeEvent) -> Unit = {},
    ) : DataChangeBus {
        private val delegate = RealDataChangeBus()

        // 后台刷新协程在真实 Dispatchers.Default 上追加事件，测试体同时读取：用 COW 避免并发修改异常。
        val recorded = java.util.concurrent.CopyOnWriteArrayList<DataChangeEvent>()

        override val events: SharedFlow<DataChangeEvent> get() = delegate.events

        override fun emit(event: DataChangeEvent) {
            recorded += event
            onEmit(event)
            delegate.emit(event)
        }
    }

    private class CountingMediaDatasource(
        // metadata 轴按库枚举（ADR-0069 §4.6）后，成员同步先取库清单再逐库查询。默认给一个与
        // `libraryId` 同一身份的库，使既有单库用例的枚举仍然只有 1 次 browse，行为与改造前一致。
        var libraryItems: List<LibrarySummary> = listOf(
            LibrarySummary(
                id = libraryId,
                serverId = serverId,
                name = "Library",
                supportedTypes = setOf(MediaType.Movie),
                images = emptyList(),
            ),
        ),
        var latestItems: List<MediaItem> = emptyList(),
        var browseItems: List<MediaItem> = emptyList(),
        var genreItems: List<Genre> = emptyList(),
        var genreFailure: DatasourceError? = null,
        var watchHistoryItems: List<MediaItem> = emptyList(),
        var favoriteResults: List<SearchResult> = emptyList(),
        // 详情缓存（ADR-0056）：非空时 details() 返回它，供「回源一次 → 之后零网络读回」的用例使用。
        // 为 null 时保持原行为（unsupported），既有用例只数 detailsCalls、不关心返回值。
        var detailResult: MediaDetail? = null,
        // 人物详情缓存（ADR-0059）：同 [detailResult]，非空时 personDetails() 返回它。
        var personDetailResult: PersonDetail? = null,
        var favoriteFailure: DatasourceError? = null,
        var playbackReporterInstance: DatasourcePlaybackReporter? = null,
        var browseServerDate: Instant? = null,
        var activityServerDate: Instant? = Instant.parse("2026-08-30T07:30:51Z"),
        var browseTotalRecordCount: Int? = null,
        var browseFailure: DatasourceError? = null,
        var browseFailureServerDate: Instant? = null,
        val browseQueryHandler: ((MediaQuery) -> DatasourceResult<PagedResult<MediaItem>>)? = null,
        // P7.1（ADR-0070 §6 判据 1）：latest 退役后，需要「第二份快照来源」的用例改经 genreId
        // 维度分裂 browse 快照键——替身对 genreId 不做语义过滤，它只用于产生与主查询不同的
        // cacheKey，与当年 latest:v11 前缀充当第二快照键的方式同构；条目经本表派发，主查询
        // （genreId = null）行为不变。
        var secondaryBrowseItems: List<MediaItem> = emptyList(),
        val secondaryBrowseGenreId: GenreId = secondarySnapshotGenreId,
    ) : MediaDatasource {
        override val identity = DatasourceIdentity(DatasourceId("test"), DatasourceKind.MediaServer, "Test")
        override val capabilities = DatasourceCapabilities()

        var libraryCalls = 0
            private set
        var latestCalls = 0
            private set
        var browseCalls = 0
            private set
        val browseQueries = mutableListOf<MediaQuery>()
        var genreCalls = 0
            private set
        var watchHistoryCalls = 0
            private set
        val watchHistoryQueries = mutableListOf<MediaQuery>()
        // 成员同步两次取数（watchHistory = 获取继续观看、favorites = 获取收藏列表）被调用时的协程
        // traceId：用于断言它们复用了成员同步的 trace，而非在查看器里另开一个孤立节点。
        var watchHistoryTraceId: String? = null
            private set
        var favoritesTraceId: String? = null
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
        val favoriteQueries = mutableListOf<MediaQuery>()
        var favoriteCalls = 0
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

        // ADR-0069 §4.6 否决的 R3 就是「逐条走祖先链解析」，现场代价约 2200 次请求。
        // 数它是为了让「按库枚举无意退化成逐条解析」这件事在测试里可判定，而不是靠读代码相信。
        var resolveLibraryCalls = 0
            private set

        override suspend fun resolveLibraryId(
            session: DatasourceAuthSession,
            ref: MediaRef,
        ): DatasourceResult<LibraryId?> {
            resolveLibraryCalls += 1
            return DatasourceResult.Success(null)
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
            browseQueries += query
            browseQueryHandler?.let { return it(query) }
            // P7.1 第二快照来源：genreId 命中分裂维度时派发 secondaryBrowseItems（见构造器注释）。
            if (query.genreId == secondaryBrowseGenreId) {
                return DatasourceResult.Success(PagedResult(secondaryBrowseItems), serverDate = browseServerDate)
            }
            // 替身必须遵守生产会遵守的查询语义：`ParentId=<libraryId>` 是服务端的库限定，
            // 忽略它会让按库限定查询（如库详情页）在测试里退化成「每个库都返回全部条目」。
            val scoped = query.libraryId?.let { requested -> browseItems.filter { it.libraryId == requested } }
                ?: browseItems
            val filteredItems = scoped.filterByMediaTypes(query.mediaTypes)
            return browseFailure?.let { DatasourceResult.Failure(it, serverDate = browseFailureServerDate) }
                ?: DatasourceResult.Success(
                    PagedResult(
                        filteredItems,
                        totalRecordCount = if (query.mediaTypes.isEmpty()) browseTotalRecordCount else filteredItems.size,
                    ),
                    serverDate = browseServerDate,
                )
        }

        override suspend fun watchHistory(
            session: DatasourceAuthSession,
            query: MediaQuery,
        ): DatasourceResult<PagedResult<MediaItem>> {
            watchHistoryCalls += 1
            watchHistoryQueries += query
            watchHistoryTraceId = currentTraceId()
            val filteredItems = watchHistoryItems.filterByMediaTypes(query.mediaTypes)
            return DatasourceResult.Success(PagedResult(filteredItems, totalRecordCount = filteredItems.size), serverDate = activityServerDate)
        }

        override suspend fun genres(
            session: DatasourceAuthSession,
            query: GenreQuery,
        ): DatasourceResult<List<Genre>> {
            genreCalls += 1
            return genreFailure?.let { DatasourceResult.Failure(it) }
                ?: DatasourceResult.Success(genreItems)
        }

        override suspend fun favorites(
            session: DatasourceAuthSession,
            query: MediaQuery,
        ): DatasourceResult<PagedResult<SearchResult>> {
            favoritesCalls += 1
            favoriteQueries += query
            favoritesTraceId = currentTraceId()
            val filteredResults = if (query.mediaTypes.isEmpty()) favoriteResults else favoriteResults.filter { result ->
                result is SearchResult.Media && result.item.type in query.mediaTypes
            }
            return DatasourceResult.Success(PagedResult(filteredResults, totalRecordCount = filteredResults.size), serverDate = activityServerDate)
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
        ): DatasourceResult<Unit> {
            favoriteCalls += 1
            return favoriteFailure?.let { DatasourceResult.Failure(it) } ?: DatasourceResult.Success(Unit)
        }

        override suspend fun playback(
            session: DatasourceAuthSession,
            request: DatasourcePlaybackRequest,
        ): DatasourceResult<DatasourcePlayback> = unsupported()

        override fun playbackReporter(session: DatasourceAuthSession): DatasourcePlaybackReporter? = playbackReporterInstance

        private fun unsupported(): DatasourceResult.Failure =
            DatasourceResult.Failure(DatasourceError.Unsupported("not needed"))

        private fun List<MediaItem>.filterByMediaTypes(mediaTypes: Set<MediaType>): List<MediaItem> =
            if (mediaTypes.isEmpty()) this else filter { it.type in mediaTypes }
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
    private class RecordingAppLogger(
        // 每次写入日志时的额外动作，参数是本次日志的 message。入队留证日志是存储块内**提交之后**的
        // 第一个同步动作，取消时机 (c) 的用例借它把取消落在「已提交、还没返回给调用方」那一刻：由数据
        // 变更总线触发取消会让用例看不见「回调是否真的在块内」——那是它要断言的同一件事。
        // CT.1 的观测故障隔离用例按 message 只让汇总那一条抛异常，因此需要把 message 传出来。
        private val onLog: (String) -> Unit = {},
    ) : AppLogger {
        data class Entry(
            val level: LogLevel,
            val tag: String,
            val message: String,
            val traceId: String?,
            val context: LogContext?,
            // 末尾带默认值：既有构造调用点不需要跟着改。pageScope 与 traceId 一样不在 AppLogger.log()
            // 签名里（生产由 StorageBackedLogger 在 log() 同步段捕获），替身必须自己捕获才能断言来源。
            val pageScope: String? = null,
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
            entries += Entry(level, tag, message, currentTraceId(), context, currentPageScope())
            onLog(message)
        }
    }

    private class ControlledNetworkMonitor(online: Boolean) : NetworkMonitor {
        private val mutableState = MutableStateFlow(NetworkState(isOnline = online))
        override val state: StateFlow<NetworkState> = mutableState.asStateFlow()

        fun setOnline(online: Boolean) {
            mutableState.value = NetworkState(isOnline = online)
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

        // P7.1 换载具用的「第二快照」分裂维度（见 CountingMediaDatasource.secondaryBrowseGenreId）。
        val secondarySnapshotGenreId = GenreId("secondary-snapshot")

        // 会话里的用户 id（fixture(withSession = true) 写入的就是这一个）。此前各处内联 UserId("user-1")，
        // 而 ADR-0056 的用例要按 (server, user, media) 主键直接改缓存行，需要一个具名引用。
        val userId = UserId("user-1")

        // CT.5d：共享保护根组件的 SQL（组件 companion 内是 private，测试侧留一份逐字原文，
        // 一律先经 normalizeSql 压缩空白后比较）。
        const val SHARED_GC_CREATE_ROOTS =
            "CREATE TEMP TABLE YanamixScopeGcRoots (media_id TEXT NOT NULL PRIMARY KEY) WITHOUT ROWID"
        const val SHARED_GC_DROP_ROOTS = "DROP TABLE temp.YanamixScopeGcRoots"
        const val SHARED_GC_FILL_DATABASE_ROOTS =
            "INSERT INTO temp.YanamixScopeGcRoots(media_id) SELECT media_id FROM CachedQueryResult " +
                "WHERE server_id = ? AND user_id = ? UNION SELECT media_id FROM CachedMediaLibraryMembership " +
                "WHERE server_id = ? AND user_id = ? UNION SELECT entity_id FROM PendingOperation " +
                "WHERE server_id = ? AND user_id = ? AND state IN ('Pending', 'InFlight') " +
                "UNION SELECT ref_media_id FROM CachedMediaDetailRef " +
                "WHERE server_id = ? AND user_id = ? AND payload_version = ?"
        const val SHARED_GC_DELETE_CONTRIBUTIONS =
            "DELETE FROM CachedMediaItemContribution WHERE server_id = ? AND user_id = ? AND media_id NOT IN " +
                "(SELECT media_id FROM temp.YanamixScopeGcRoots)"
        const val SHARED_GC_DELETE_ITEMS =
            "DELETE FROM CachedMediaItem WHERE server_id = ? AND user_id = ? AND media_id NOT IN " +
                "(SELECT media_id FROM temp.YanamixScopeGcRoots)"
        const val SHARED_GC_DELETE_USER_STATE =
            "DELETE FROM CachedMediaUserState WHERE server_id = ? AND user_id = ? AND media_id NOT IN " +
                "(SELECT media_id FROM temp.YanamixScopeGcRoots)"
        const val SHARED_GC_COMMITS =
            "DELETE FROM CachedMediaContributionCommit WHERE commit_id NOT IN " +
                "(SELECT DISTINCT commit_id FROM CachedMediaItemContribution)"
    }
}

/**
 * P7.1（ADR-0070 §6 判据 1）测试迁移助手：把一次性 `observeBrowse` 读折叠回旧 suspend `browse`
 * 的 `DomainResult` 语义，使既有断言无需改写即可迁到 Flow 读。两条路径**不是**一对一
 * （`observeCachedResource` 的发射序列 vs `cachedLoad` 的返回），按下表取值（实核
 * `CachingMediaRepository.kt` 的 `cachedLoad` :1123 与 `observeCachedResource` :578）：
 *
 * | 场景 | suspend `browse` | `observeBrowse` 发射 | 本助手 |
 * |---|---|---|---|
 * | CacheOnly + Hit | `Success(值)` | 第 1 发 `value=值, isRevalidating=false` | 第 1 发 |
 * | CacheOnly + Miss/Corrupt | `cacheOnlyMiss()` 失败（NotFound；Corrupt 折叠成同款） | 第 1 发 `value=null, lastFailure=NotFound` | 第 1 发 |
 * | Default + 新鲜 Hit | `Success(值)`，零网络 | 第 1 发 `value=值` | 第 1 发 |
 * | Default + 陈旧 Hit | **立即** `Success(旧值)` + 后台刷新 | 第 1 发 `value=旧值, isRevalidating=true` | **第 1 发**（不等刷新——等了就变成「等刷新」语义） |
 * | Default + Miss/Corrupt | 等待刷新，返回 `refresh` 的结果 | 首发后终态（成功为重读缓存值；失败带 `lastFailure`） | 首个 `!isRevalidating` 发射 |
 * | ForceRefresh | 跳过缓存读，返回 `refresh` 结果 | 首发可能带陈旧值且 `isRevalidating=true` | **必须**等 `!isRevalidating`，且终态带 `lastFailure` 时 Failure 优先（suspend 直接返回 refresh 结果） |
 *
 * 已知非同构点（测试断言若撞上，按 C 类登记差额，不得硬套）：
 * (a) Default/ForceRefresh 成功时 suspend 返回 `refresh` 的响应条目，Flow 返回**重读缓存**的投影；
 * (b) Flow 路径的语句数与 suspend 不同（SQL 订阅的初始读 + 刷新后的 `readCached` 重读），
 *     语句计数断言须按新路径重定并登记差额来源。
 */
internal suspend fun <T> Flow<Resource<List<T>>>.readOnce(policy: CachePolicy): DomainResult<List<T>> {
    val resource = if (policy == CachePolicy.ForceRefresh) {
        first { !it.isRevalidating }
    } else {
        first { it.value != null || !it.isRevalidating }
    }
    return if (resource.value != null && (policy != CachePolicy.ForceRefresh || resource.lastFailure == null)) {
        DomainResult.Success(resource.value!!)
    } else {
        DomainResult.Failure(resource.lastFailure!!)
    }
}

/** [readOnce] 的便捷形态：按查询自身的 [MediaQuery.cachePolicy] 折叠，`repository.browse(q)` 的逐字替代。 */
internal suspend fun MediaRepository.browseOnce(query: MediaQuery): DomainResult<List<MediaItem>> =
    observeBrowse(query).readOnce(query.cachePolicy)

/** P7.1b：`repository.watchHistory(q)` 的逐字替代（语义表见 [readOnce]）。 */
internal suspend fun MediaRepository.watchHistoryOnce(query: MediaQuery): DomainResult<List<MediaItem>> =
    observeWatchHistory(query).readOnce(query.cachePolicy)

/** P7.1b：`repository.favorites(q)` 的逐字替代（语义表见 [readOnce]）。 */
internal suspend fun MediaRepository.favoritesOnce(query: MediaQuery): DomainResult<List<SearchResult>> =
    observeFavorites(query).readOnce(query.cachePolicy)
