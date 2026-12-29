package me.paxton.yanamix.data.media

import me.paxton.yanamix.data.cache.CachedImageOwnerKind
import me.paxton.yanamix.data.cache.ItemCacheSource
import me.paxton.yanamix.data.cache.executeInBatches
import me.paxton.yanamix.data.cache.observeInBatches
import me.paxton.yanamix.data.cache.readEffectiveUserStates
import me.paxton.yanamix.data.cache.selectInBatches
import me.paxton.yanamix.data.cache.readMediaSummaries
import me.paxton.yanamix.data.cache.readMediaSummary
import me.paxton.yanamix.data.cache.toCachedMediaSummary
import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToList
import app.cash.sqldelight.coroutines.mapToOneOrNull
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlinx.serialization.SerializationException
import me.paxton.yanamix.data.cache.CacheRead
import me.paxton.yanamix.data.cache.CachedMediaDetailPayload
import me.paxton.yanamix.data.cache.CachedMediaAggregateVersion
import me.paxton.yanamix.data.cache.CachedMediaItemContribution
import me.paxton.yanamix.data.cache.CachedMediaItem
import me.paxton.yanamix.data.cache.cachedQueryResult.SelectReactiveSnapshotByKey as CachedMediaListSnapshotRow
import me.paxton.yanamix.data.cache.CachedPersonList
import me.paxton.yanamix.data.cache.CachedPersonDetailPayload
import me.paxton.yanamix.data.cache.CachedPersonListPayload
import me.paxton.yanamix.data.cache.CacheScope
import me.paxton.yanamix.data.cache.MediaMembershipStore
import me.paxton.yanamix.data.cache.MembershipSyncWatermark
import me.paxton.yanamix.data.cache.MediaSyncWatermark
import me.paxton.yanamix.data.cache.SqlCacheLifecycle
import me.paxton.yanamix.data.cache.currentEpochMs
import me.paxton.yanamix.data.cache.cachedMediaJson
import me.paxton.yanamix.data.cache.decodeCachedStringList
import me.paxton.yanamix.data.cache.encodeCachedStringList
import me.paxton.yanamix.data.cache.toDomain
import me.paxton.yanamix.data.cache.selectEffectiveUserStates
import me.paxton.yanamix.data.cache.toPayload
import me.paxton.yanamix.data.cache.toPersonListPayload
import me.paxton.yanamix.data.server.RealServerRepository
import me.paxton.yanamix.data.mapStorageErrors
import me.paxton.yanamix.data.toDomainError
import me.paxton.yanamix.data.sync.PendingOperationInput
import me.paxton.yanamix.data.sync.PendingOperationKind
import me.paxton.yanamix.data.sync.PendingOperationStore
import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.datasource.api.DatasourceServerInfo
import me.paxton.yanamix.datasource.api.DatasourceAuthState
import me.paxton.yanamix.datasource.api.DatasourceError
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.api.DatasourceUser
import me.paxton.yanamix.datasource.api.MediaDatasource
import me.paxton.yanamix.datasource.api.PagedResult
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.media.Genre
import me.paxton.yanamix.domain.media.GenreId
import me.paxton.yanamix.domain.media.GenreQuery
import me.paxton.yanamix.domain.media.CachePolicy
import me.paxton.yanamix.domain.media.ExternalIdSource
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.LibraryQuery
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.media.MediaCollectionCounts
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaImage
import me.paxton.yanamix.domain.media.MediaImageKind
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.media.MediaSortField
import me.paxton.yanamix.domain.media.SortDirection
import me.paxton.yanamix.domain.media.PageRequest
import me.paxton.yanamix.domain.media.PersonDetail
import me.paxton.yanamix.domain.media.PersonSearchItem
import me.paxton.yanamix.domain.media.SearchQuery
import me.paxton.yanamix.domain.media.SearchFilterOptions
import me.paxton.yanamix.domain.media.SearchFilterOptionsQuery
import me.paxton.yanamix.domain.media.SearchResult
import me.paxton.yanamix.domain.media.SearchSuggestion
import me.paxton.yanamix.domain.media.SearchSuggestionQuery
import me.paxton.yanamix.domain.repository.CachedContentKind
import me.paxton.yanamix.domain.repository.CachedMediaSummarySource
import me.paxton.yanamix.domain.repository.DataChangeBus
import me.paxton.yanamix.domain.repository.DataChangeEvent
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.domain.repository.Resource
import me.paxton.yanamix.domain.playback.WatchedState
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogDomain
import me.paxton.yanamix.platform.api.logging.LogEntry
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.logging.currentPageScope
import me.paxton.yanamix.platform.api.logging.currentTraceId
import me.paxton.yanamix.platform.api.logging.pageScopeContextElement
import me.paxton.yanamix.platform.api.logging.withNewTrace
import me.paxton.yanamix.platform.api.logging.withPageScope
import me.paxton.yanamix.platform.api.logging.traceIdContextElement
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore

private fun String?.nonBlankOr(existing: String?): String? =
    takeUnless { it.isNullOrBlank() } ?: existing

private data class CachedUserStateInput(
    val mediaId: String,
    val watchedState: WatchedState?,
    val isFavorite: Boolean,
    val unplayedItemCount: Int? = null,
    val replaceUnplayedItemCount: Boolean = false,
)

class CachingMediaRepository internal constructor(
    private val datasource: MediaDatasource,
    private val sqlCacheLifecycle: SqlCacheLifecycle,
    /**
     * 共享保护根三表清理（CT.5d）。必填、不可空：未注入时不允许静默回退到旧 GC。
     *
     * 必须与 [sqlCacheLifecycle] 的 [YanamixCache] **由同一个 SqlDriver 构造**——组件在已有事务内
     * 执行 `CREATE TEMP`，其事务前置检查看的正是那条连接。
     */
    private val sharedScopeMediaGc: SharedScopeMediaGc,
    private val settingsStore: SettingsStore,
    private val tokenStore: TokenStore,
    // Borrow the owner's scope. A permanent child here would prevent callers waiting for
    // the refresh jobs from ever reaching an idle state. DataResources owns it in production.
    private val refreshScope: CoroutineScope,
    private val dataChangeBus: DataChangeBus,
    private val clock: () -> Long = { currentEpochMs() },
    private val cacheMaxAgeMs: Long = 12 * 60 * 60 * 1000L,
    private val logger: AppLogger? = null,
    private val inFlightCoordinator: CacheInFlightCoordinator = CacheInFlightCoordinator(),
    private val pendingOperationStore: PendingOperationStore? = null,
    /**
     * 本仓储全部读写所在的调度器。**必须离开调用方线程**：SQLDelight 查询与 DTO→domain 映射是阻塞调用，
     * 而所有页面 Holder 的作用域都派生自 `App.kt` 的 `rememberCoroutineScope()`（Compose 主线程调度器），
     * 此前这里没有任何 `withContext`，于是缓存读（分区浏览是整库、无 `limit`）直接跑在 UI 线程上，
     * 落在页面推入动画那几帧内。见 `docs/fix-reports/stage-8-page-entry-loading-state-investigation.md` §六。
     *
     * 做成可注入而非硬编码 `Dispatchers.IO`：既有测试依赖 `runTest` 的虚拟时间与 ThreadContextElement
     * trace 断言，硬编码会让二者失效。类型取 [CoroutineContext] 而非 `CoroutineDispatcher`，
     * 使测试可传 [EmptyCoroutineContext] 停留在调用方调度器上——那与「本参数不存在」严格等价。
     */
    private val storageContext: CoroutineContext = Dispatchers.IO,
    /**
     * 提交尝试分段测量的**单调时间源**（CT.1，ADR-0075），单位纳秒。
     *
     * 与 [clock] 严格分开：`clock` 是业务时间戳（epoch 毫秒，写进 `cached_at_epoch_ms` 一类列），
     * 本参数只用来求差值。复用 epoch clock 会把「墙钟被校准/回拨」引入测量，也会让测量被业务时钟
     * 的替身牵着走。做成可注入是为了让测试能用**可控**时间源造出确定的阶段时长，而不靠 sleep。
     */
    private val monotonicClock: () -> Long = ::currentMonotonicNanos,
) : MediaRepository, CachedMediaSummarySource {
    private val cache = sqlCacheLifecycle.sqlCache
    // A YanamixCache instance owns one SqlDriver. Different cache identities may fetch in parallel,
    // but SQLite/JDBC rejects overlapping transactions on that shared driver. This mutex protects
    // only cache writes; datasource/network work remains concurrent.
    private val cacheWriteMutex = Mutex()
    /**
     * [cacheWriteMutex] 的观测标识（CT.4，ADR-0075）：**每个仓储实例各有一个**，使不同实例的记录
     * 不会被误并成同一把锁。取值与业务无关，不标识请求、操作或用户，也不参与任何业务判断。
     */
    private val cacheWriteLockId: String = newCacheWriteLockId()
    private val membershipStateMutex = Mutex()
    // Separate typed registries are part of reader identity; no cross-reader payload cast/replay.
    private val libraryReads = SharedCacheReadSource<CacheReadIdentity, List<LibrarySummary>>()
    private val browseReads = SharedCacheReadSource<CacheReadIdentity, List<MediaItem>>()
    private val watchHistoryReads = SharedCacheReadSource<CacheReadIdentity, List<MediaItem>>()
    private val favoriteReads = SharedCacheReadSource<CacheReadIdentity, List<MediaItem>>()
    private val favoritePeopleReads = SharedCacheReadSource<CacheReadIdentity, List<PersonSearchItem>>()
    @Volatile
    private var initializedMembershipScopes: MembershipScopes? = null

    // Keep detail/membership payload decoding on the single cache codec instance.
    private val json = cachedMediaJson

    init {
        // P5p.5b（ADR-0069 §4.5 v1.34）：注册集摘要派生钩子——条目写入路径（writeCachedItems）
        // 在本仓储，PendingOperationStore 无法自达；注册后其 enqueue 的准入在 Miss 时可从
        // 已缓存剧集详情派生集摘要（同一事务）。替身/未注入 store 时保持 P5p.1 行为。
        pendingOperationStore?.episodeSummaryMaterializer = ::materializeEpisodeSummaryFromCachedSeries
    }

    private data class MembershipScopes(val generation: Any, val scopes: Set<CacheScope>)
    override suspend fun libraries(query: LibraryQuery): DomainResult<List<LibrarySummary>> = withStorageErrorMapping {
        cachedLoad(
            operation = "获取媒体库列表",
            kind = CachedContentKind.Libraries,
            serverId = query.serverId,
            cachePolicy = query.cachePolicy,
            cacheKey = { scope -> query.librariesCacheKey(scope) },
            readCached = { scope, key -> readCachedLibraries(scope, key) },
            refresh = { context -> refreshLibraries(query, context) },
        )
    }

    override suspend fun collectionCounts(serverId: ServerId): DomainResult<MediaCollectionCounts> = withStorageErrorMapping {
        val session = readSession(serverId) ?: return@withStorageErrorMapping unauthorized(serverId)
        when (val result = datasource.collectionCounts(session)) {
            is DatasourceResult.Success -> DomainResult.Success(result.value)
            is DatasourceResult.Failure -> DomainResult.Failure(result.error.toDomainError())
        }
    }

    override suspend fun lastPlayedDate(serverId: ServerId): DomainResult<kotlin.time.Instant?> = withStorageErrorMapping {
        val session = readSession(serverId) ?: return@withStorageErrorMapping unauthorized(serverId)
        when (val result = datasource.lastPlayedDate(session)) {
            is DatasourceResult.Success -> DomainResult.Success(result.value)
            is DatasourceResult.Failure -> DomainResult.Failure(result.error.toDomainError())
        }
    }

    /**
     * 继续观看（ADR-0052）。**缓存 + 永远重新校验**：`maxAgeMs = 0` 使命中即返回本地快照、
     * 同时无条件启动后台刷新。服务器真值经 [observeWatchHistory] 的 SQL 订阅在落库时自行送回 UI
     * （P2d 前这里依赖一条 `CachedContentRefreshed` 事件，已随响应式读边界删除）。
     *
     * 为什么不用 12h TTL：现有 SWR 在**新鲜命中时根本不刷新**，那会让「已在别处看过」的进度
     * 最长 12 小时不更正——正是 ADR-0041 当初把本端点列为实时端点所要避免的。
     * TTL=0 把陈旧窗口压到一次网络往返，且**不引入任何可调时间常数**。
     */
    /**
     * 继续观看（ADR-0052）。**缓存 + 永远重新校验**：`maxAgeMs = 0` 使命中即返回本地快照、
     * 同时无条件启动后台刷新。服务器真值经 [observeWatchHistory] 的 SQL 订阅在落库时自行送回 UI
     * （P2d 前这里依赖一条 `CachedContentRefreshed` 事件，已随响应式读边界删除）。
     *
     * 为什么不用 12h TTL：现有 SWR 在**新鲜命中时根本不刷新**，那会让「已在别处看过」的进度
     * 最长 12 小时不更正——正是 ADR-0041 当初把本端点列为实时端点所要避免的。
     * TTL=0 把陈旧窗口压到一次网络往返，且**不引入任何可调时间常数**。
     *
     * P7.1b（ADR-0070 §6 判据 1）：suspend watchHistory 已从接口删除；其缓存读语义
     * （cachedLoad 编排）由本类各 observe 路径的 refreshWatchHistory 承担，无独立实现残留。
     */
    override fun observeLibraries(query: LibraryQuery): Flow<Resource<List<LibrarySummary>>> = observeCachedResource(
        operation = "获取媒体库列表",
        sharedReads = libraryReads,
        kind = CachedContentKind.Libraries,
        serverId = query.serverId,
        cachePolicy = query.cachePolicy,
        cacheKey = { scope -> query.librariesCacheKey(scope) },
        observeCached = { scope, key -> observeCachedLibraries(scope, key) },
        readCached = { scope, key -> readCachedLibraries(scope, key) },
        refresh = { context -> refreshLibraries(query, context) },
    )

    override fun observeWatchHistory(query: MediaQuery): Flow<Resource<List<MediaItem>>> = observeCachedResource(
        operation = "获取继续观看",
        sharedReads = watchHistoryReads,
        kind = CachedContentKind.WatchHistory,
        serverId = query.serverId,
        cachePolicy = query.cachePolicy,
        cacheKey = { scope -> query.watchHistoryCacheKey(scope) },
        observeCached = { scope, key -> if (isMembershipProjectionInitialized(scope)) observeDerivedItems(scope, query, key, DerivedListKind.WatchHistory) else observeCachedItems(scope, key) },
        readCached = { scope, key -> if (isMembershipProjectionInitialized(scope)) readDerivedItems(scope, query, key, DerivedListKind.WatchHistory) else readCachedItems(scope, key) },
        refresh = { context -> refreshWatchHistory(query, context) },
        maxAgeMs = 0L,
        resubscribeOnMembershipReady = true,
    )

    override suspend fun genres(query: GenreQuery): DomainResult<List<Genre>> = withStorageErrorMapping {
        cachedLoad(
            operation = "获取题材列表",
            kind = CachedContentKind.Genres,
            serverId = query.serverId,
            cachePolicy = query.cachePolicy,
            cacheKey = { scope -> query.genresCacheKey(scope) },
            readCached = { scope, key -> readCachedGenres(scope, query, key) },
            refresh = { context -> refreshGenres(query, context) },
        )
    }

    override fun observeBrowse(query: MediaQuery): Flow<Resource<List<MediaItem>>> = observeCachedResource(
        operation = "浏览媒体内容",
        sharedReads = browseReads,
        kind = CachedContentKind.Browse,
        serverId = query.serverId,
        cachePolicy = query.cachePolicy,
        cacheKey = { scope -> query.browseCacheKey(scope) },
        // P5o.2（ADR-0069 §4.8.2）：Browse 退回快照读，不再依赖投影就绪，也就无需就绪重选。
        observeCached = { scope, key -> observeCachedItems(scope, key) },
        readCached = { scope, key -> readCachedItems(scope, key) },
        refresh = { context -> refreshBrowse(query, context) },
    )

    override fun observeGenres(query: GenreQuery): Flow<Resource<List<Genre>>> = channelFlow {
        withNewTrace {
            val session = readSession(query.serverId)
            if (session == null) {
                send(
                    Resource(
                        value = null,
                        origin = Resource.Origin.None,
                        lastLoadedAt = null,
                        isRevalidating = false,
                        lastFailure = DomainError.Unauthorized(
                            "No active Emby session for server: ${query.serverId.value}",
                        ),
                    ),
                )
                return@withNewTrace
            }
            val snapshot = SessionSnapshot(
                session = session,
                scope = CacheScope(query.serverId, session.user.id),
                fingerprint = session.fingerprint(),
            )
            val cacheKey = query.genresCacheKey(snapshot.scope)
            val identity = CacheIdentity(
                serverId = query.serverId.value,
                userId = snapshot.scope.userId.value,
                kind = CachedContentKind.Genres.name,
                cacheKey = cacheKey,
            )
            val snapshots = cache.cachedGenreQueries.selectSnapshotByLibrary(
                libraryId = query.libraryId.value,
                cacheKey = cacheKey,
                serverId = snapshot.scope.serverId.value,
                userId = snapshot.scope.userId.value,
                mapper = ::CachedGenreSnapshotRow,
            ).asFlow()
                .mapToList(storageContext)
                .map { rows -> readCachedGenres(rows, query) }
                .shareIn(this@channelFlow, SharingStarted.Eagerly, replay = 1)
            val initialRead = snapshots.first()
            val intent = when {
                query.cachePolicy == CachePolicy.CacheOnly -> null
                query.cachePolicy == CachePolicy.ForceRefresh -> CacheRefreshIntent.ForceRefresh
                initialRead is CacheRead.Hit && !isStale(
                    initialRead.lastLoadedAtEpochMs,
                    cacheMaxAgeMs,
                ) -> null
                initialRead is CacheRead.Hit -> CacheRefreshIntent.StaleRevalidate
                else -> CacheRefreshIntent.DefaultMiss
            }
            when {
                query.cachePolicy == CachePolicy.ForceRefresh ->
                    logCacheResult("获取题材列表", query.serverId, LogContext.CACHE_RESULT_MISS, forceRefresh = true)
                initialRead is CacheRead.Hit -> logCacheResult(
                    operation = "获取题材列表",
                    serverId = query.serverId,
                    cacheResult = if (intent == CacheRefreshIntent.StaleRevalidate) {
                        LogContext.CACHE_RESULT_HIT_STALE
                    } else {
                        LogContext.CACHE_RESULT_HIT_FRESH
                    },
                )
                query.cachePolicy != CachePolicy.CacheOnly && initialRead is CacheRead.Corrupt ->
                    logCacheResult(
                        "获取题材列表",
                        query.serverId,
                        LogContext.CACHE_RESULT_MISS,
                        corruptReason = initialRead.reason,
                    )
                query.cachePolicy != CachePolicy.CacheOnly ->
                    logCacheResult("获取题材列表", query.serverId, LogContext.CACHE_RESULT_MISS)
            }
            val revalidation = MutableStateFlow<GenreRevalidation>(when {
                query.cachePolicy == CachePolicy.CacheOnly && initialRead !is CacheRead.Hit ->
                    GenreRevalidation.CacheOnlyMiss
                intent != null -> GenreRevalidation.Running
                else -> GenreRevalidation.Idle
            })
            val currentSnapshot = MutableStateFlow(initialRead)

            launch(start = CoroutineStart.UNDISPATCHED) {
                snapshots.collect { read ->
                    currentSnapshot.value = read
                }
            }

            launch(start = CoroutineStart.UNDISPATCHED) {
                combine(currentSnapshot, revalidation) { read, state ->
                    read.toGenreResource(state)
                }.distinctUntilChanged().collect { send(it) }
            }

            // trace 显式传播：`launch` 的接收者是**这个 channelFlow 的 ProducerScope**，而 withNewTrace 的
            // ThreadContextElement 只加在它自己的 withContext 作用域上，不在 ProducerScope 的上下文里
            // （与 launchBackgroundRefresh 面对的情形同类）。实测：不显式传播时终态日志写出的 traceId 为
            // null——它会另起一个顶层节点，「刷新被取消/成功」就落不回陈旧命中的那个盒子。取当前值再注入，
            // 值不变时与既有上下文链等价。
            val refreshTraceContext = traceIdContextElement(currentTraceId())
            // ATOMIC（与 observeCachedResource 同）：页面停止订阅时这个 launch 往往**已被取消但尚未开跑**，
            // 默认的 DEFAULT 会直接跳过协程体，于是「刷新被取消」这件事一条日志都不留，查看器里永远停在
            // 「刷新中」。ATOMIC 保证协程体一定被进入，体内第一个挂起点照常响应取消。
            if (intent != null) launch(refreshTraceContext, start = CoroutineStart.ATOMIC) {
                val result = try {
                    measuredExecute(CacheParticipationSite.GenresObserve, identity, intent) { commitIfCurrent, participation ->
                        refreshGenres(
                            query,
                            CacheRefreshContext(
                                snapshot = snapshot,
                                cacheKey = cacheKey,
                                commitIfCurrent = commitIfCurrent,
                                kind = CachedContentKind.Genres,
                                intent = intent,
                                participationTiming = participation,
                            ),
                        )
                    }
                } catch (error: CancellationException) {
                    // 只包协调器调用：拿到结果之后的取消已经有 success/failed 终态了，不该再记一条 cancelled。
                    if (intent == CacheRefreshIntent.StaleRevalidate) {
                        logBackgroundRefreshCancelled("获取题材列表")
                    }
                    throw error
                } catch (error: Throwable) {
                    // 刷新有三个出口（成功 / 失败 / 取消），只记两个时，代码没预料到的异常会让盒子永远停在
                    // 「陈旧缓存·刷新中」。真机 2026-09-24 16:20 日志有 4 例：HTTP 200 已记录，却既没有
                    // success/failed 也没有 cancelled；只读查询缓存库确认这 4 个身份的
                    // CacheMetadata.last_refresh_epoch_ms 仍是上一次启动（12:01）写入的值，说明本次从未提交。
                    // 记录后**原样重抛**：吞掉会改变页面行为（下游把异常翻成 StorageFailure 等语义不在本单范围）。
                    if (intent == CacheRefreshIntent.StaleRevalidate) {
                        logBackgroundRefreshCrashed("获取题材列表", error)
                    }
                    throw error
                }
                if (intent == CacheRefreshIntent.StaleRevalidate) {
                    logBackgroundRefreshResult("获取题材列表", result)
                }
                when (result) {
                    is DomainResult.Success -> {
                        val reread = readCachedGenres(snapshot.scope, query, cacheKey)
                        logPostRefreshReadNotHit("获取题材列表", reread)
                        currentSnapshot.value = reread
                        revalidation.value = when (reread) {
                            is CacheRead.Hit -> GenreRevalidation.Idle
                            CacheRead.Miss -> GenreRevalidation.Failed(
                                DomainError.NotFound("Cache refresh completed but the genre snapshot was not found."),
                            )
                            is CacheRead.Corrupt -> GenreRevalidation.Failed(
                                DomainError.Validation("Cache refresh completed but the genre snapshot could not be read back."),
                            )
                        }
                    }
                    is DomainResult.Failure -> {
                        revalidation.value = GenreRevalidation.Failed(result.error)
                    }
                }
            }
        }
    }.catch { error ->
        if (error is CancellationException) throw error
        emit(
            Resource(
                value = null,
                origin = Resource.Origin.None,
                lastLoadedAt = null,
                isRevalidating = false,
                lastFailure = DomainError.StorageFailure(
                    "Media repository storage failure.",
                    error.message,
                ),
            ),
        )
    }.flowOn(storageContext)

    private fun <T> observeRealtimeResource(
        serverId: ServerId,
        observeCached: (CacheScope) -> Flow<CacheRead<T>>,
        refresh: suspend (DatasourceAuthSession, CacheScope) -> RealtimeRefresh<T>,
    ): Flow<Resource<T>> {
        val resources = channelFlow {
        withNewTrace {
            val session = readSession(serverId)
            if (session == null) {
                send(
                    Resource(
                        value = null,
                        origin = Resource.Origin.None,
                        lastLoadedAt = null,
                        isRevalidating = false,
                        lastFailure = DomainError.Unauthorized(
                            "No active Emby session for server: ${serverId.value}",
                        ),
                    ),
                )
                return@withNewTrace
            }
            val scope = CacheScope(serverId, session.user.id)
            val snapshots = observeCached(scope)
                .shareIn(this@channelFlow, SharingStarted.Eagerly, replay = 1)
            val currentSnapshot = MutableStateFlow(snapshots.first())
            val revalidation = MutableStateFlow<RealtimeRevalidation<T>>(RealtimeRevalidation.Running)

            launch(start = CoroutineStart.UNDISPATCHED) {
                snapshots.collect { read -> currentSnapshot.value = read }
            }
            launch(start = CoroutineStart.UNDISPATCHED) {
                combine(currentSnapshot, revalidation) { read, state ->
                    read.toRealtimeResource(state)
                }.distinctUntilChanged().collect { send(it) }
            }

            val refreshed = refresh(session, scope)
            when (val result = refreshed.result) {
                is DomainResult.Success -> {
                    revalidation.value = RealtimeRevalidation.Succeeded(
                        value = result.value,
                        loadedAt = Instant.fromEpochMilliseconds(clock()),
                    )
                    // Give the server-origin terminal state its own observable turn before the committed
                    // SQL snapshot takes over. This is scheduling, not a time threshold.
                    yield()
                    if (refreshed.cacheCommitted) {
                        val committed = currentSnapshot.value.takeIf { read ->
                            read is CacheRead.Hit && read.value == result.value
                        } ?: snapshots.first { read ->
                            read is CacheRead.Hit && read.value == result.value
                        }
                        currentSnapshot.value = committed
                        revalidation.value = RealtimeRevalidation.Idle
                    } else {
                        val snapshotAtSuccess = currentSnapshot.value
                        val cachedAtSuccess = (snapshotAtSuccess as? CacheRead.Hit)?.lastLoadedAtEpochMs
                        launch {
                            val next = snapshots.first { read ->
                                read is CacheRead.Hit && read.lastLoadedAtEpochMs != cachedAtSuccess
                            }
                            currentSnapshot.value = next
                            revalidation.value = RealtimeRevalidation.Idle
                        }
                    }
                }
                is DomainResult.Failure -> {
                    revalidation.value = RealtimeRevalidation.Failed(result.error)
                }
            }
        }
        }
        return resources.retainResourceOnFailure().flowOn(storageContext)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun <T> observeCachedResource(
        operation: String,
        sharedReads: SharedCacheReadSource<CacheReadIdentity, T>,
        kind: CachedContentKind,
        serverId: ServerId,
        cachePolicy: CachePolicy,
        cacheKey: (CacheScope) -> String,
        observeCached: suspend (CacheScope, String) -> Flow<CacheRead<T>>,
        readCached: suspend (CacheScope, String) -> CacheRead<T>,
        refresh: suspend (CacheRefreshContext) -> DomainResult<T>,
        maxAgeMs: Long = cacheMaxAgeMs,
        /**
         * ADR-0069 §4.7：本条读路径的 [observeCached] 是否依赖成员投影就绪状态。
         *
         * P5o.2 后只剩两条 membership 读路径（媒体收藏 / 继续观看）的 lambda 内部有
         * `if (isMembershipProjectionInitialized(scope)) ... else ...` 分支，需要在投影就绪后
         * 重选 SQL 上游。与就绪无关的路径（媒体库列表、演员收藏）保持 false，否则会白重订一次。
         * 做成显式参数而不是无条件开启，是为了让「哪条路依赖就绪」在签名上可见，不靠调用点自觉。
         */
        resubscribeOnMembershipReady: Boolean = false,
    ): Flow<Resource<T>> {
        val resources = channelFlow {
            withNewTrace {
                val session = readSession(serverId)
                if (session == null) {
                    send(
                        Resource(
                            value = null,
                            origin = Resource.Origin.None,
                            lastLoadedAt = null,
                            isRevalidating = false,
                            lastFailure = DomainError.Unauthorized(
                                "No active Emby session for server: ${serverId.value}",
                            ),
                        ),
                    )
                    return@withNewTrace
                }
                val snapshot = SessionSnapshot(
                    session = session,
                    scope = CacheScope(serverId, session.user.id),
                    fingerprint = session.fingerprint(),
                )
                val key = cacheKey(snapshot.scope)
                val identity = CacheIdentity(
                    serverId = serverId.value,
                    userId = snapshot.scope.userId.value,
                    kind = kind.name,
                    cacheKey = key,
                )
                // ADR-0069 §4.2: a live page must reselect its SQL source after its scope is cleared.
                // Pause while DELETE runs, then recompute the ordinary policy from persisted state.
                // CacheOnly still reports a real miss without launching any network work.
                sqlCacheLifecycle.observeReadGeneration(snapshot.scope).flatMapLatest { generation ->
                    if (generation.isClearing) return@flatMapLatest emptyFlow()
                    channelFlow {
                        // ADR-0069 §4.7：让**已存活**的订阅在投影就绪后重选 SQL 上游。这一层刻意
                        // 套在 observeCached 求值之外、而在 intent / revalidation / 下面那个
                        // launch { inFlightCoordinator.execute(...) } 之内层——就绪翻转只做
                        // 「内层 SQL 订阅退订 → 按新分支重订 → 发射一次」，不取消在飞的刷新、
                        // 不重算 intent、不发任何网络请求。若改为并入 observeReadGeneration，
                        // 外层 flatMapLatest 会连带取消刷新协程并重算 intent，而收藏/继续观看的
                        // maxAgeMs = 0 恒判陈旧 ⇒ 每次就绪翻转都多发一次请求。
                        //
                        // 就绪信号只是**重选触发器**，不是判据：分支仍由 observeCached 内部的
                        // isMembershipProjectionInitialized 读持久化状态决定。因此进程重启后
                        // 首次同步成功时会有一次「本已就绪仍重订一次」的冗余重选，代价是一次
                        // SQL 读、零网络；换取构造期不读 SQL（备忘录仍按需惰性加载）。
                        val sources = sharedReads.observe(CacheReadIdentity(identity, snapshot.fingerprint, generation)) {
                            if (resubscribeOnMembershipReady) {
                                sqlCacheLifecycle.observeMembershipReady(snapshot.scope)
                                    .flatMapLatest { observeCached(snapshot.scope, key) }
                            } else {
                                observeCached(snapshot.scope, key)
                            }
                        }
                        val snapshots = sources.shareIn(this, SharingStarted.Eagerly, replay = 1)
                        val initialRead = snapshots.first()
                        val intent = when {
                            cachePolicy == CachePolicy.CacheOnly -> null
                            cachePolicy == CachePolicy.ForceRefresh -> CacheRefreshIntent.ForceRefresh
                            initialRead is CacheRead.Hit && !isStale(initialRead.lastLoadedAtEpochMs, maxAgeMs) -> null
                            initialRead is CacheRead.Hit -> CacheRefreshIntent.StaleRevalidate
                            else -> CacheRefreshIntent.DefaultMiss
                        }
                        when {
                            cachePolicy == CachePolicy.ForceRefresh ->
                                logCacheResult(operation, serverId, LogContext.CACHE_RESULT_MISS, forceRefresh = true)
                            initialRead is CacheRead.Hit -> logCacheResult(
                                operation = operation,
                                serverId = serverId,
                                cacheResult = if (intent == CacheRefreshIntent.StaleRevalidate) {
                                    LogContext.CACHE_RESULT_HIT_STALE
                                } else {
                                    LogContext.CACHE_RESULT_HIT_FRESH
                                },
                            )
                            cachePolicy != CachePolicy.CacheOnly && initialRead is CacheRead.Corrupt ->
                                logCacheResult(operation, serverId, LogContext.CACHE_RESULT_MISS, corruptReason = initialRead.reason)
                            cachePolicy != CachePolicy.CacheOnly ->
                                logCacheResult(operation, serverId, LogContext.CACHE_RESULT_MISS)
                        }
                        val revalidation = MutableStateFlow<CacheRevalidation>(when {
                            cachePolicy == CachePolicy.CacheOnly && initialRead !is CacheRead.Hit ->
                                CacheRevalidation.CacheOnlyMiss
                            intent != null -> CacheRevalidation.Running
                            else -> CacheRevalidation.Idle
                        })
                        val currentSnapshot = MutableStateFlow(initialRead)

                        launch(start = CoroutineStart.UNDISPATCHED) {
                            snapshots.collect { read -> currentSnapshot.value = read }
                        }
                        launch(start = CoroutineStart.UNDISPATCHED) {
                            combine(currentSnapshot, revalidation) { read, state ->
                                // SQL listeners can run before flatMapLatest processes the clear.
                                // Never turn an obsolete generation's Miss + Idle into a Resource.
                                if (sqlCacheLifecycle.isCurrentReadGeneration(snapshot.scope, generation)) {
                                    read.toCachedResource(state)
                                } else {
                                    null
                                }
                            }.filterNotNull().distinctUntilChanged().collect { send(it) }
                        }

                        // trace 显式传播：同 observeGenres——不要依赖上下文链上恰好带着 trace 元素，
                        // 终态日志必须与写它的那次陈旧命中同 trace，否则落不回同一个盒子。
                        val refreshTraceContext = traceIdContextElement(currentTraceId())
                        // ATOMIC（同 observeGenres）：页面停止订阅时这个 launch 往往**已被取消但尚未开跑**，
                        // 默认的 DEFAULT 会直接跳过协程体，于是「刷新被取消」这件事一条日志都不留，查看器里
                        // 永远停在「刷新中」（真机 2026-09-24：81 个陈旧命中有 31 个没有任何终态）。ATOMIC 保证
                        // 协程体一定被进入，体内第一个挂起点照常响应取消，派发顺序不变。
                        if (intent != null) launch(refreshTraceContext, start = CoroutineStart.ATOMIC) {
                            val result = try {
                                measuredExecute(CacheParticipationSite.ResourceObserve, identity, intent) { commitIfCurrent, participation ->
                                    refresh(
                                        CacheRefreshContext(
                                            snapshot = snapshot,
                                            cacheKey = key,
                                            commitIfCurrent = commitIfCurrent,
                                            kind = kind,
                                            intent = intent,
                                            participationTiming = participation,
                                        ),
                                    )
                                }
                            } catch (error: CancellationException) {
                                // 只包协调器调用：拿到结果之后的取消已经有 success/failed 终态了。
                                if (intent == CacheRefreshIntent.StaleRevalidate) {
                                    logBackgroundRefreshCancelled(operation)
                                }
                                throw error
                            } catch (error: Throwable) {
                                // 与 observeGenres 那份拷贝同因：刷新有三个出口，只记两个时，代码没预料到的
                                // 异常会让盒子永远停在「陈旧缓存·刷新中」（真机 2026-09-24 16:20 有 4 例，
                                // 查库确认它们从未提交）。记录后**原样重抛**，不改调用方的异常语义。
                                if (intent == CacheRefreshIntent.StaleRevalidate) {
                                    logBackgroundRefreshCrashed(operation, error)
                                }
                                throw error
                            }
                            if (intent == CacheRefreshIntent.StaleRevalidate) {
                                logBackgroundRefreshResult(operation, result)
                            }
                            when (result) {
                                is DomainResult.Success -> {
                                    val reread = readCached(snapshot.scope, key)
                                    logPostRefreshReadNotHit(operation, reread)
                                    currentSnapshot.value = reread
                                    revalidation.value = when (reread) {
                                        is CacheRead.Hit -> CacheRevalidation.Idle
                                        CacheRead.Miss -> CacheRevalidation.Failed(
                                            DomainError.NotFound("Cache refresh completed but the cached snapshot was not found."),
                                        )
                                        is CacheRead.Corrupt -> CacheRevalidation.Failed(
                                            DomainError.Validation("Cache refresh completed but the cached snapshot could not be read back."),
                                        )
                                    }
                                }
                                is DomainResult.Failure -> revalidation.value = CacheRevalidation.Failed(result.error)
                            }
                        }
                    }
                }.collect { send(it) }
            }
        }
        return resources.retainResourceOnFailure().flowOn(storageContext)
    }

    // 标签列表：当前不缓存（与 search 同理，库浏览页签按需拉取；后续若需可对齐 genres 缓存）。
    override suspend fun tags(query: me.paxton.yanamix.domain.media.TagQuery): DomainResult<List<me.paxton.yanamix.domain.media.Tag>> =
        withStorageErrorMapping {
            val session = readSession(query.serverId) ?: return@withStorageErrorMapping unauthorized(query.serverId)
            when (val result = datasource.tags(session, query)) {
                is DatasourceResult.Success -> DomainResult.Success(result.value)
                is DatasourceResult.Failure -> DomainResult.Failure(result.error.toDomainError())
            }
        }

    override suspend fun search(query: SearchQuery): DomainResult<List<MediaItem>> = withStorageErrorMapping {
        val session = readSession(query.serverId) ?: return@withStorageErrorMapping unauthorized(query.serverId)
        when (val result = datasource.search(session, query)) {
            is DatasourceResult.Success -> DomainResult.Success(result.value.items)
            is DatasourceResult.Failure -> DomainResult.Failure(result.error.toDomainError())
        }
    }

    // 详情页判同强键路径（ADR-0042）：直接透传当前 datasource，不缓存——判同是一次性的跨服务器探测，
    // 结果依赖源条目的外部 id 组合，缓存收益低且易与收藏/搜索一样产生一致性问题，故与 search 一样不缓存。
    override suspend fun findByExternalIds(
        serverId: ServerId,
        externalIds: Map<ExternalIdSource, String>,
        mediaTypes: Set<MediaType>,
    ): DomainResult<List<MediaItem>> = withStorageErrorMapping {
        val session = readSession(serverId) ?: return@withStorageErrorMapping unauthorized(serverId)
        when (val result = datasource.findByExternalIds(session, externalIds, mediaTypes)) {
            is DatasourceResult.Success -> DomainResult.Success(result.value.items)
            is DatasourceResult.Failure -> DomainResult.Failure(result.error.toDomainError())
        }
    }

    override suspend fun searchResults(query: SearchQuery): DomainResult<List<SearchResult>> = withStorageErrorMapping {
        val session = readSession(query.serverId) ?: return@withStorageErrorMapping unauthorized(query.serverId)
        when (val result = datasource.searchResults(session, query)) {
            is DatasourceResult.Success -> DomainResult.Success(result.value.items)
            is DatasourceResult.Failure -> DomainResult.Failure(result.error.toDomainError())
        }
    }

    /**
     * 收藏列表（ADR-0054 媒体路径 / ADR-0059 演员路径）。两条路径都走**缓存 + 永远重新校验**
     * （`maxAgeMs = 0`，与 [watchHistory] 同口径）：命中即返回本地快照、同时无条件后台刷新。
     * 服务器真值经 [observeFavorites] 的 SQL 订阅在落库时自行送回收藏页 / 聚合收藏页。
     *
     * 两条路径**存在不同的表、因此是两个不同的缓存身份**：媒体路径落
     * `CachedMediaItem` + `CachedQueryResult`（kind `Favorites`），演员路径落 `CachedPersonList`
     * 整份 blob（kind `FavoritePeople`）。键沿用同一个 `favoritesCacheKey`——它本就把
     * `favoritePeople` 编进了键，故两者天然是不同快照。
     *
     * 媒体路径内部按 [MediaItem] 缓存、对外再包回 [SearchResult.Media]：datasource 映射
     * （`EmbyDatasource.favorites`）本就是 `toMediaItem(...).map { SearchResult.Media(it) }`，
     * 故包装是无损的。演员路径同理按 [PersonSearchItem] 缓存、对外包回 [SearchResult.Person]。
     */
    /**
     * 演员收藏（ADR-0059）。与媒体路径同为「缓存 + 永远重新校验」。
     *
     * **此前这里有一句 `if (cachePolicy == CacheOnly) return cacheOnlyMiss()`，本轮删除。**
     * 它当初存在的理由是「一个不缓存的端点唯一诚实的答复就是显式 NotFound」——现在这条路有缓存了，
     * 那个理由随之消失。留着它会让 `CacheOnly` 在**有缓存**的情况下也返回 NotFound，
     * 即把「零网络保证」变成「零结果」，那才是新的雷。零网络现在由 [cachedLoad] 本身保证。
     *
     * P7.1b（ADR-0070 §6 判据 1）：suspend favorites 已从接口删除，本私有路径随其唯一
     * 调用点一并删除；演员收藏的 observe 读（observeFavorites 的 favoritePeople 分支）
     * 走 readCachedPersonList / refreshFavoritePeople，语义不变。
     */
    override suspend fun searchSuggestions(query: SearchSuggestionQuery): DomainResult<List<SearchSuggestion>> = withStorageErrorMapping {
        val session = readSession(query.serverId) ?: return@withStorageErrorMapping unauthorized(query.serverId)
        when (val result = datasource.searchSuggestions(session, query)) {
            is DatasourceResult.Success -> DomainResult.Success(result.value)
            is DatasourceResult.Failure -> DomainResult.Failure(result.error.toDomainError())
        }
    }

    override suspend fun searchFilterOptions(query: SearchFilterOptionsQuery): DomainResult<SearchFilterOptions> = withStorageErrorMapping {
        val session = readSession(query.serverId) ?: return@withStorageErrorMapping unauthorized(query.serverId)
        when (val result = datasource.searchFilterOptions(session, query)) {
            is DatasourceResult.Success -> DomainResult.Success(result.value)
            is DatasourceResult.Failure -> DomainResult.Failure(result.error.toDomainError())
        }
    }

    /**
     * 详情仍是**每次进入都回源**的端点（ADR-0056 沿用 ADR-0041 的实时语义，不设新鲜窗口、不做 SWR）。
     * 本轮新增的只是「成功后把整份详情写进缓存」这一步，供下次进入时 [cachedDetail] 垫首屏。
     *
     * 写失败不影响本次返回：详情已经拿到了，缓存写不进去只是下次少一次首屏加速。
     * 但**不静默吞掉**——记一条 Warning，否则「缓存一直没生效」将无从排查（AGENTS.md 错误处理原则）。
     */
    override suspend fun details(ref: MediaRef): DomainResult<MediaDetail> = withStorageErrorMapping {
        val session = readSession(ref.serverId) ?: return@withStorageErrorMapping unauthorized(ref.serverId)
        refreshDetail(session, CacheScope(ref.serverId, session.user.id), ref).result
    }

    override fun observeDetails(ref: MediaRef): Flow<Resource<MediaDetail>> = observeRealtimeResource(
        serverId = ref.serverId,
        observeCached = { scope -> observeCachedDetail(scope, ref) },
        refresh = { session, scope -> refreshDetail(session, scope, ref) },
    )

    private suspend fun refreshDetail(
        session: DatasourceAuthSession,
        scope: CacheScope,
        ref: MediaRef,
    ): RealtimeRefresh<MediaDetail> =
        when (val result = datasource.details(session, ref)) {
            is DatasourceResult.Success -> {
                val responseReceivedAtEpochMs = clock()
                when (writeCachedDetail(scope, session.fingerprint(), ref, result.value, responseReceivedAtEpochMs)) {
                    CacheWriteOutcome.Committed -> RealtimeRefresh(DomainResult.Success(result.value), cacheCommitted = true)
                    CacheWriteOutcome.Failed -> RealtimeRefresh(DomainResult.Success(result.value), cacheCommitted = false)
                    CacheWriteOutcome.Rejected -> RealtimeRefresh(
                        DomainResult.Failure(
                            DomainError.ExternalFailure("Detail result was superseded before cache commit."),
                        ),
                        cacheCommitted = false,
                    )
                }
            }
            is DatasourceResult.Failure -> RealtimeRefresh(
                DomainResult.Failure(result.error.toDomainError()),
                cacheCommitted = false,
            )
        }

    /**
     * 条目级完整详情缓存读（ADR-0056）。零网络、按主键直取，与 [cachedSummary] 同构。
     *
     * 三种「本地没有可信内容」一律返回 `NotFound`，差别只在日志：
     * - 行不存在（这个条目没被打开过）
     * - `payload_version` 与当前 [CachedMediaDetailPayload.VERSION] 不等（结构已经不认了）
     * - 反序列化失败（行确实坏了）
     */
    override suspend fun cachedDetail(ref: MediaRef): DomainResult<MediaDetail> = withStorageErrorMapping {
        withNewTrace {
            val scope = readCacheScope(ref.serverId)
                ?: return@withNewTrace unauthorized<MediaDetail>(ref.serverId)
            when (val read = readCachedDetail(scope, ref)) {
                is CacheRead.Hit -> {
                    logCacheResult(
                        operation = cachedDetailOperation,
                        serverId = ref.serverId,
                        cacheResult = LogContext.CACHE_RESULT_HIT_FRESH,
                    )
                    DomainResult.Success(read.value)
                }
                is CacheRead.Corrupt -> {
                    logCacheResult(
                        operation = cachedDetailOperation,
                        serverId = ref.serverId,
                        cacheResult = LogContext.CACHE_RESULT_MISS,
                        corruptReason = read.reason,
                    )
                    cacheOnlyMiss()
                }
                CacheRead.Miss -> {
                    logCacheResult(
                        operation = cachedDetailOperation,
                        serverId = ref.serverId,
                        cacheResult = LogContext.CACHE_RESULT_MISS,
                    )
                    cacheOnlyMiss()
                }
            }
        }
    }

    /**
     * 条目级零网络缓存读（ADR-0053）。详情页首屏用它先画本地已有内容，随后 [details] 的服务器
     * 真值到达后原子替换。
     *
     * 与列表端点的三点不同：
     * - **不经查询快照键**：按 `(serverId, userId, mediaId)` 主键直取，故命中率来自「用户已浏览过的
     *   内容」而不是「这个查询是否缓存过」。
     * - **不回源、不后台刷新**：刷新由调用方自己的 [details] 承担，此处不需要第二条网络路径。
     * - **行损坏即 NotFound**：不返回部分字段（`.trellis/spec/backend/network-retry-cache-governance.md`
     *   §4 的 CacheOnly 行）。
     */
    override suspend fun cachedSummary(ref: MediaRef): DomainResult<MediaItem> = withStorageErrorMapping {
        withNewTrace {
            val scope = readCacheScope(ref.serverId)
                ?: return@withNewTrace unauthorized<MediaItem>(ref.serverId)
            when (val read = readCachedMediaSummary(scope, ref)) {
                is CacheRead.Hit -> {
                    logCacheResult(
                        operation = cachedSummaryOperation,
                        serverId = ref.serverId,
                        cacheResult = LogContext.CACHE_RESULT_HIT_FRESH,
                    )
                    DomainResult.Success(read.value)
                }
                // 未命中与损坏对调用方是同一个显式失败（零网络）；差别只在日志能说清是哪一种。
                is CacheRead.Corrupt -> {
                    logCacheResult(
                        operation = cachedSummaryOperation,
                        serverId = ref.serverId,
                        cacheResult = LogContext.CACHE_RESULT_MISS,
                        corruptReason = read.reason,
                    )
                    cacheOnlyMiss()
                }
                CacheRead.Miss -> {
                    logCacheResult(
                        operation = cachedSummaryOperation,
                        serverId = ref.serverId,
                        cacheResult = LogContext.CACHE_RESULT_MISS,
                    )
                    cacheOnlyMiss()
                }
            }
        }
    }

    /**
     * 人物详情仍是**每次进入都回源**的端点（ADR-0059 §3 沿用 ADR-0056 §4 / ADR-0041 的实时语义，
     * 不接 [cachedLoad]、不设新鲜窗口、不做 SWR）。
     * 本轮新增的只是「成功后把整份人物详情写进缓存」这一步，供下次进入时 [cachedPersonDetail] 垫首屏。
     *
     * 写失败不影响本次返回：详情已经拿到了，缓存写不进去只是下次少一次首屏加速。
     * 但**不静默吞掉**——记一条 Warning（AGENTS.md 错误处理原则）。
     */
    override suspend fun personDetails(ref: PersonRef): DomainResult<PersonDetail> = withStorageErrorMapping {
        val session = readSession(ref.serverId) ?: return@withStorageErrorMapping unauthorized(ref.serverId)
        refreshPersonDetail(session, CacheScope(ref.serverId, session.user.id), ref).result
    }

    override fun observePersonDetails(ref: PersonRef): Flow<Resource<PersonDetail>> = observeRealtimeResource(
        serverId = ref.serverId,
        observeCached = { scope -> observeCachedPersonDetail(scope, ref) },
        refresh = { session, scope -> refreshPersonDetail(session, scope, ref) },
    )

    private suspend fun refreshPersonDetail(
        session: DatasourceAuthSession,
        scope: CacheScope,
        ref: PersonRef,
    ): RealtimeRefresh<PersonDetail> =
        when (val result = datasource.personDetails(session, ref)) {
            is DatasourceResult.Success -> {
                val responseReceivedAtEpochMs = clock()
                when (writeCachedPersonDetail(scope, session.fingerprint(), ref, result.value, responseReceivedAtEpochMs)) {
                    CacheWriteOutcome.Committed -> RealtimeRefresh(DomainResult.Success(result.value), cacheCommitted = true)
                    CacheWriteOutcome.Failed -> RealtimeRefresh(DomainResult.Success(result.value), cacheCommitted = false)
                    CacheWriteOutcome.Rejected -> RealtimeRefresh(
                        DomainResult.Failure(
                            DomainError.ExternalFailure("Person detail result was superseded before cache commit."),
                        ),
                        cacheCommitted = false,
                    )
                }
            }
            is DatasourceResult.Failure -> RealtimeRefresh(
                DomainResult.Failure(result.error.toDomainError()),
                cacheCommitted = false,
            )
        }

    /**
     * 人物级完整详情缓存读（ADR-0059）。零网络、按主键直取，与 [cachedDetail] 同构。
     *
     * 三种「本地没有可信内容」一律返回 `NotFound`，差别只在日志：行不存在（这个人物没被打开过）、
     * `payload_version` 与当前 [CachedPersonDetailPayload.VERSION] 不等、反序列化失败。
     */
    override suspend fun cachedPersonDetail(ref: PersonRef): DomainResult<PersonDetail> = withStorageErrorMapping {
        withNewTrace {
            val scope = readCacheScope(ref.serverId)
                ?: return@withNewTrace unauthorized<PersonDetail>(ref.serverId)
            when (val read = readCachedPersonDetail(scope, ref)) {
                is CacheRead.Hit -> {
                    logCacheResult(
                        operation = cachedPersonDetailOperation,
                        serverId = ref.serverId,
                        cacheResult = LogContext.CACHE_RESULT_HIT_FRESH,
                    )
                    DomainResult.Success(read.value)
                }
                is CacheRead.Corrupt -> {
                    logCacheResult(
                        operation = cachedPersonDetailOperation,
                        serverId = ref.serverId,
                        cacheResult = LogContext.CACHE_RESULT_MISS,
                        corruptReason = read.reason,
                    )
                    cacheOnlyMiss()
                }
                CacheRead.Miss -> {
                    logCacheResult(
                        operation = cachedPersonDetailOperation,
                        serverId = ref.serverId,
                        cacheResult = LogContext.CACHE_RESULT_MISS,
                    )
                    cacheOnlyMiss()
                }
            }
        }
    }

    override suspend fun setFavorite(ref: MediaRef, favorite: Boolean): DomainResult<Unit> = withStorageErrorMapping {
        // 写入口与同文件全部读路径同一口径：自建 trace（有则复用、无则新建），使本地的入队留证日志
        // （`PendingOperationStore.logEnqueued`）与来源变更广播落在同一个操作节点。此前漏包，该日志在
        // 查看器里是没有父节点的素行——真机实测两处写入口（本处与 `RealMediaUserDataUseCase.writeWatchState`）
        // 贡献了剩余 10 条素行中的 3 条。嵌套顺序沿用 `cachedDetail` / `cachedSummary` 的既有写法：
        // 错误映射在外、trace 在内。
        withNewTrace {
            val session = readSession(ref.serverId) ?: return@withNewTrace unauthorized(ref.serverId)
            val store = pendingOperationStore
                ?: return@withNewTrace DomainResult.Failure(
                    DomainError.StorageFailure("Pending operation store is not configured."),
                )
            store.enqueue(
                PendingOperationInput(
                    serverId = session.serverId.value,
                    userId = session.user.id.value,
                    entityId = ref.mediaId.value,
                    kind = PendingOperationKind.SetFavorite,
                    payload = favorite.toString(),
                ),
            ) {
                // 回调在存储块内、事务提交之后执行（ADR-0051 v1.2 §3.2 手段 1）：调用方此刻被取消
                // 也丢不掉这条通知，而它拿不到返回值、不会用旧结果覆盖新状态。
                dataChangeBus.emit(DataChangeEvent.FavoriteChanged(ref, favorite))
            }
            DomainResult.Success(Unit)
        }
    }

    // 条目归属缓存（ADR-0035）：itemId -> 顶层库 libraryId。
    // 主要来源——进库详情页 browse 整库 Series 的副产品批量写入（key 为 seriesId）。做去重写入：内容未变则不重复落库。
    override suspend fun cacheItemLibraryAttribution(
        serverId: ServerId,
        entries: Map<MediaId, LibraryId>,
    ) {
        if (entries.isEmpty()) return
        // 本方法是本类唯一没有走 withStorageErrorMapping 的对外入口（它没有错误映射语义，
        // 异常照旧向上抛），因此要自己切到 storageContext：调用方是 LibraryBrowserStateHolder
        // 在收集回调里发起的，即 Compose 主线程。顺序与本类其它入口一致：先切线程，再取写锁。
        //
        // 顺序核对结论：归属写入是对同一个 (server,user,item) → library 映射的**去重写入**，
        // 它与其它缓存写入的先后没有业务含义；同一调用方的连续调用在同一个协程里按顺序执行，
        // 故先切线程不改变可观察结果。
        withContext(storageContext) {
            // 归因写入是成功 browse/resolve 后的可选缓存副作用。若调用期间 session 已被清除，
            // 必须跳过而不能写入无用户作用域的行，业务数据结果本身仍保持成功。
            val session = readSession(serverId) ?: return@withContext
            val scope = CacheScope(serverId, session.user.id)
            val now = clock()
            // CT.4：锁尝试的分类是固定常量；记录在进入取锁动作之前建好，日志在解锁之后才发。
            val writeLock = beginCacheWriteLockAttempt(CacheWriteLockOperation.ItemLibraryAttribution)
            try {
                runObservedCacheWriteLock(writeLock) {
                    cache.transaction {
                        entries.forEach { (itemId, libraryId) ->
                            val existing = cache.itemLibraryAttributionQueries
                                .selectByServerAndItem(scope.serverId.value, scope.userId.value, itemId.value)
                                .executeAsOneOrNull()
                            // 去重：已存在且归属未变，则跳过写入，避免无意义落库与缓存清理压力。
                            if (existing == libraryId.value) return@forEach
                            cache.itemLibraryAttributionQueries.insertOrReplace(
                                server_id = scope.serverId.value,
                                user_id = scope.userId.value,
                                item_id = itemId.value,
                                library_id = libraryId.value,
                                cached_at_epoch_ms = now,
                            )
                        }
                    }
                }
            } finally {
                emitCacheWriteLockAttempt(writeLock)
            }
        }
    }

    // 解析条目所属顶层库（ADR-0035）：先查本地归属缓存，未命中再走数据源祖先链兜底，兜底结果写回缓存。
    // 无法解析时返回 Success(null)，由上层保留该条目（不误伤）。
    override suspend fun resolveItemLibraryId(ref: MediaRef): DomainResult<LibraryId?> = withStorageErrorMapping {
        val session = readSession(ref.serverId)
            ?: return@withStorageErrorMapping unauthorized(ref.serverId)
        val scope = CacheScope(ref.serverId, session.user.id)
        val cached = cache.itemLibraryAttributionQueries
            .selectByServerAndItem(scope.serverId.value, scope.userId.value, ref.mediaId.value)
            .executeAsOneOrNull()
        if (cached != null) {
            return@withStorageErrorMapping DomainResult.Success(LibraryId(cached))
        }
        when (val result = datasource.resolveLibraryId(session, ref)) {
            is DatasourceResult.Success -> {
                val libraryId = result.value
                if (libraryId != null) {
                    // 兜底解析成功即写回缓存，后续该条目稳态零请求。
                    cacheItemLibraryAttribution(ref.serverId, mapOf(ref.mediaId to libraryId))
                }
                DomainResult.Success(libraryId)
            }
            is DatasourceResult.Failure -> DomainResult.Failure(result.error.toDomainError())
        }
    }

    // 走缓存方法的统一编排：开一个 trace（「有则复用、无则新建」，故未命中回源时缓存日志与其触发的
    // HTTP 日志聚到同一操作节点），按缓存策略走命中/陈旧命中/未命中三条路径，并各记一条缓存结果日志
    // （extras[EXTRA_CACHE_RESULT]），供日志查看器折叠态渲染缓存标签、区分「走缓存」与「回源联网」。
    // 命中/陈旧命中直接返回缓存数据、不调 datasource；未命中调 refresh（其内部走 datasource → HTTP）。
    // 陈旧命中触发的后台刷新通过 withTraceId 显式传播父 traceId 进 refreshScope 协程，使后台回源的
    // datasource → HTTP 日志并入本操作节点（延迟追加），而非另起独立节点——见 Q&A 方案 A 决策。
    // ForceRefresh 视为一次显式回源，记为 miss。
    private suspend fun <T> cachedLoad(
        operation: String,
        kind: CachedContentKind,
        serverId: ServerId,
        cachePolicy: CachePolicy,
        cacheKey: (CacheScope) -> String,
        readCached: suspend (CacheScope, String) -> CacheRead<T>,
        refresh: suspend (CacheRefreshContext) -> DomainResult<T>,
        /**
         * 该端点的新鲜窗口。缺省沿用类级 [cacheMaxAgeMs]（12h）。
         * 观看历史传 **0**：见 ADR-0052 §4——它不是阈值，而是「不设新鲜窗口」，
         * 使 [isStale] 恒为真 ⇒ 立刻返回缓存 + **无条件**后台刷新，即「先显示本地已有内容，
         * 刷新完成后更新页面」。后半句由对应的 `observe*` SQL 订阅在落库时完成。
         */
        maxAgeMs: Long = cacheMaxAgeMs,
    ): DomainResult<T> = withNewTrace {
        val session = readSession(serverId) ?: return@withNewTrace unauthorized(serverId)
        val snapshot = SessionSnapshot(
            session = session,
            scope = CacheScope(serverId, session.user.id),
            fingerprint = session.fingerprint(),
        )
        val key = cacheKey(snapshot.scope)
        val identity = CacheIdentity(
            serverId = serverId.value,
            userId = snapshot.scope.userId.value,
            kind = kind.name,
            cacheKey = key,
        )
        suspend fun coordinatedRefresh(intent: CacheRefreshIntent): DomainResult<T> =
            measuredExecute(CacheParticipationSite.Load, identity, intent) { commitIfCurrent, participation ->
                refresh(
                    CacheRefreshContext(
                        snapshot = snapshot,
                        cacheKey = key,
                        commitIfCurrent = commitIfCurrent,
                        kind = kind,
                        intent = intent,
                        participationTiming = participation,
                    ),
                )
            }
        if (cachePolicy == CachePolicy.ForceRefresh) {
            logCacheResult(operation, serverId, LogContext.CACHE_RESULT_MISS, forceRefresh = true)
            return@withNewTrace coordinatedRefresh(CacheRefreshIntent.ForceRefresh)
        }
        when (val read = readCached(snapshot.scope, key)) {
            is CacheRead.Hit -> {
                val stale = cachePolicy != CachePolicy.CacheOnly &&
                    isStale(read.lastLoadedAtEpochMs, maxAgeMs)
                if (stale) {
                    launchBackgroundRefresh(operation, serverId) {
                        coordinatedRefresh(CacheRefreshIntent.StaleRevalidate)
                    }
                }
                logCacheResult(
                    operation = operation,
                    serverId = serverId,
                    cacheResult = if (stale) LogContext.CACHE_RESULT_HIT_STALE else LogContext.CACHE_RESULT_HIT_FRESH,
                )
                DomainResult.Success(read.value)
            }
            // 损坏与未命中对 CacheOnly 是同一个显式失败（零网络，见 spec §4 矩阵）；
            // 对 Default 都走回源重建快照。差别只在日志能说清是哪一种。
            is CacheRead.Corrupt -> {
                if (cachePolicy == CachePolicy.CacheOnly) {
                    cacheOnlyMiss()
                } else {
                    logCacheResult(operation, serverId, LogContext.CACHE_RESULT_MISS, corruptReason = read.reason)
                    coordinatedRefresh(CacheRefreshIntent.DefaultMiss)
                }
            }
            CacheRead.Miss -> {
                if (cachePolicy == CachePolicy.CacheOnly) {
                    cacheOnlyMiss()
                } else {
                    logCacheResult(operation, serverId, LogContext.CACHE_RESULT_MISS)
                    coordinatedRefresh(CacheRefreshIntent.DefaultMiss)
                }
            }
        }
    }

    // 记一条缓存结果日志：level=Debug（缓存命中高频，避免刷屏 Info；与数据源业务日志同级）；
    // operation 与下游 datasource 的业务操作同名，使未命中回源时二者在同一操作节点内标题自洽；
    // 服务器名沿用会话记录写入 extras，与 EmbyDatasource.embyLogContext 一致，折叠态一并展示。
    private suspend fun logCacheResult(
        operation: String,
        serverId: ServerId,
        cacheResult: String,
        forceRefresh: Boolean = false,
        // 非空表示这次「未命中」其实是「快照损坏、按未命中处理」。只进日志，不改控制流。
        corruptReason: String? = null,
    ) {
        val appLogger = logger ?: return
        val serverName = readSession(serverId)?.serverInfo?.serverName?.takeIf { it.isNotBlank() }
        val message = when (cacheResult) {
            LogContext.CACHE_RESULT_HIT_FRESH -> "$operation：命中缓存（数据新鲜，未发起网络请求）"
            LogContext.CACHE_RESULT_HIT_STALE -> "$operation：命中陈旧缓存（数据已过期，后台刷新中）"
            else -> when {
                forceRefresh -> "$operation：强制刷新，回源联网"
                corruptReason != null -> "$operation：缓存快照损坏，丢弃并回源联网（$corruptReason）"
                else -> "$operation：未命中缓存，回源联网"
            }
        }
        appLogger.log(
            LogLevel.Debug,
            tag = cacheLogTag,
            message = message,
            // domain 为 Library：本仓库缓存的全是媒体库内容读取（见 ADR-0048 词表）。发出方类名不再进
            // context，它已在 LogEntry.tag（cacheLogTag）里。日志查看器按 EXTRA_CACHE_RESULT 存在
            // 派生出「缓存」层标签，故此处无需另标层次。
            context = LogContext(
                domain = LogDomain.Library,
                operation = operation,
                extras = buildMap {
                    put(LogContext.EXTRA_CACHE_RESULT, cacheResult)
                    serverName?.let { put(LogContext.EXTRA_SERVER_NAME, it) }
                },
            ),
        )
    }

    // 后台刷新：陈旧命中立即返回旧数据，同时启动独立协程回源刷新。刷新成功则更新缓存（下次请求新鲜命中），
    // 失败则记 Warning 日志但不影响已返回的陈旧数据。
    //
    // **trace 传播**（见 grilling Q2-C / Q4-B）：捕获父操作 traceId 并通过 withTraceId 传播进后台协程，
    // 使回源触发的 datasource → HTTP 日志并入同一操作节点（延迟追加，时间戳晚于操作返回时刻）。机制依赖 JVM
    // ThreadLocal.asContextElement()，当前支持 Android + Desktop；未来扩展 iOS/native 需引入 TraceIdElement 并调整
    // propagateTraceId（见 Q9-推荐）。parentTraceId 为 null 时后台刷新照常执行，日志自成独立节点（向后兼容无 trace 场景）。
    //
    // **刷新成功后记日志**：成功时记一条 Debug 级"后台刷新成功"日志，携带 extras["refresh.status"] = "success"，
    // 供 UI 层识别并将该操作节点的陈旧标签从"刷新中"更新为"已刷新"（或移除标签）。
    private fun launchBackgroundRefresh(
        operation: String,
        serverId: ServerId,
        refresh: suspend () -> DomainResult<*>,
    ) {
        // 同时捕获 traceId 与页面归属：refreshScope 是独立作用域、不继承发起协程的上下文，两者都需显式
        // 传播。页面归属传播后，后台回源的日志仍记在「发起这次加载的页面」名下，而非无页面（ADR-0048
        // 决策 15）——这正是「发起页」语义的要求：用户可能早已离开该页，但这轮请求确实是它发起的。
        val traceContext = traceIdContextElement(currentTraceId())
        val pageContext = pageScopeContextElement(currentPageScope())
        // ATOMIC：作用域在协程开跑前就被取消时（页面已离开、刷新器被停），DEFAULT 会直接跳过协程体，
        // 「刷新被取消」不留痕迹。ATOMIC 保证协程体被进入，体内第一个挂起点照常响应取消。
        refreshScope.launch(traceContext + pageContext, start = CoroutineStart.ATOMIC) {
            try {
                val result = refresh()
                logBackgroundRefreshResult(operation, result)
            } catch (error: CancellationException) {
                // 取消不留终态会让查看器永远停在「陈旧缓存·刷新中」。本函数只有陈旧命中一个调用点，
                // 故不需要再判 intent。
                logBackgroundRefreshCancelled(operation)
                throw error
            } catch (error: Throwable) {
                // 三个出口的最后一个是「代码没预料到的异常」：不记就与「仍在刷新」不可区分（真机
                // 2026-09-24 16:20 的 4 例即此，查库确认它们从未提交）。本函数只有陈旧命中一个调用点，
                // 故不需要再判 intent（同上面的 cancelled）。记录后**原样重抛**——这个异常落在
                // refreshScope（SupervisorJob + Dispatchers.IO，无异常处理器），吞掉它会静默改变
                // 未捕获异常的可见性。
                logBackgroundRefreshCrashed(operation, error)
                throw error
            }
        }
    }

    override fun observeFavorites(query: MediaQuery): Flow<Resource<List<SearchResult>>> {
        if (query.favoritePeople) {
            return observeCachedResource(
                operation = "获取演员收藏",
                sharedReads = favoritePeopleReads,
                kind = CachedContentKind.FavoritePeople,
                serverId = query.serverId,
                cachePolicy = query.cachePolicy,
                cacheKey = { scope -> query.favoritesCacheKey(scope) },
                observeCached = { scope, key -> observeCachedPersonList(scope, key) },
                readCached = { scope, key -> readCachedPersonList(scope, key) },
                refresh = { context -> refreshFavoritePeople(query, context) },
                maxAgeMs = 0L,
            ).mapResourceValue { people -> people.map(SearchResult::Person) }
        }
        return observeCachedResource(
            operation = "获取收藏列表",
            sharedReads = favoriteReads,
            kind = CachedContentKind.Favorites,
            serverId = query.serverId,
            cachePolicy = query.cachePolicy,
            cacheKey = { scope -> query.favoritesCacheKey(scope) },
            observeCached = { scope, key -> if (isMembershipProjectionInitialized(scope)) observeDerivedItems(scope, query, key, DerivedListKind.Favorites) else observeCachedItems(scope, key) },
            readCached = { scope, key -> if (isMembershipProjectionInitialized(scope)) readDerivedItems(scope, query, key, DerivedListKind.Favorites) else readCachedItems(scope, key) },
            refresh = { context -> refreshFavorites(query, context) },
            maxAgeMs = 0L,
            resubscribeOnMembershipReady = true,
        ).mapResourceValue { items -> items.map(SearchResult::Media) }
    }

    override fun observeCachedSummary(ref: MediaRef): Flow<Resource<MediaItem>> = channelFlow {
        withNewTrace {
            val scope = readCacheScope(ref.serverId)
            if (scope == null) {
                send(
                    Resource(
                        value = null,
                        origin = Resource.Origin.None,
                        lastLoadedAt = null,
                        isRevalidating = false,
                        lastFailure = DomainError.Unauthorized(
                            "No active Emby session for server: ${ref.serverId.value}",
                        ),
                    ),
                )
                return@withNewTrace
            }
            observeCachedMediaSummary(scope, ref)
                .map { read -> read.toLocalResource() }
                .distinctUntilChanged()
                .collect { send(it) }
        }
    }.catch { error ->
        if (error is CancellationException) throw error
        emit(
            Resource(
                value = null,
                origin = Resource.Origin.None,
                lastLoadedAt = null,
                isRevalidating = false,
                lastFailure = DomainError.StorageFailure(
                    "Media repository storage failure.",
                    error.message,
                ),
            ),
        )
    }.flowOn(storageContext)

    private fun logBackgroundRefreshResult(operation: String, result: DomainResult<*>) {
        when (result) {
            is DomainResult.Success -> logger?.log(
                LogLevel.Debug,
                tag = cacheLogTag,
                message = "后台刷新成功，缓存已更新: $operation",
                context = LogContext(
                    domain = LogDomain.Library,
                    operation = null,
                    extras = mapOf(
                        LogContext.EXTRA_REFRESH_STATUS to LogContext.REFRESH_STATUS_SUCCESS,
                    ),
                ),
            )
            is DomainResult.Failure -> logger?.log(
                LogLevel.Warning,
                tag = cacheLogTag,
                message = "后台刷新失败，继续使用陈旧数据: $operation, ${result.error}",
                context = LogContext(
                    domain = LogDomain.Library,
                    operation = null,
                    extras = mapOf(
                        LogContext.EXTRA_REFRESH_STATUS to LogContext.REFRESH_STATUS_FAILED,
                        LogContext.EXTRA_REFRESH_ERROR to result.error.toString(),
                    ),
                ),
            )
        }
    }

    /**
     * 记一条「后台刷新被取消」：发起方停止订阅（页面已离开）或作用域被取消，刷新没跑完就没了结果。
     *
     * 为什么必须与 [logBackgroundRefreshResult] 成对存在：日志查看器按 `refresh.status` 派生陈旧标签，
     * 终态只有 success / failed 两种时，被取消的那轮刷新在日志里与「仍在刷新」不可区分——盒子会**永远**
     * 停在「陈旧缓存·刷新中」。真机 2026-09-24 日志实测：81 个陈旧命中盒子里 39 个成功、7 个失败、
     * **31 个没有任何终态**，全部是页面订阅路径的取消。
     *
     * 级别 [LogLevel.Debug]（与成功同级、低于失败的 Warning）：用户离开页面导致刷新被取消是正常行为，
     * 不是告警，记它只为把「刷新中」收窄成真正还没结束的刷新。
     *
     * **必须是非 suspend 函数**：调用点位于**已取消**的协程内，任何挂起点都会立刻再抛 CancellationException，
     * 日志根本写不出去。
     */
    private fun logBackgroundRefreshCancelled(operation: String) {
        logger?.log(
            LogLevel.Debug,
            tag = cacheLogTag,
            message = "后台刷新已取消，陈旧数据保持不变: $operation",
            context = LogContext(
                domain = LogDomain.Library,
                // 与 success / failed 同形：operation 置 null，标题由同 trace 内的业务日志（陈旧命中那条）提供。
                operation = null,
                extras = mapOf(
                    LogContext.EXTRA_REFRESH_STATUS to LogContext.REFRESH_STATUS_CANCELLED,
                ),
            ),
        )
    }

    /**
     * 记一条「后台刷新被一个代码没预料到的异常终止」。
     *
     * 为什么必须有第三个出口：刷新此前只记录 success / failed / cancelled 三种终态，而非取消的异常
     * （如 [IllegalStateException]、`SQLiteException`）会直接抛出、任何终态都不写——观察路径上异常经
     * channelFlow 到达 [retainResourceOnFailure] 被转成 `DomainError.StorageFailure`，`cachedLoad`
     * 路径上异常落进 `refreshScope`（`SupervisorJob + Dispatchers.IO`，无异常处理器），两条路**都不落日志**。
     * 于是盒子在查看器里与「仍在刷新」不可区分，永久误导。真机 2026-09-24 16:20 日志有 4 例：HTTP 200
     * 已记录，却既无 success/failed 也无 cancelled；只读查询缓存库确认这 4 个身份的
     * `CacheMetadata.last_refresh_epoch_ms` 仍是上一次启动（12:01）写入的值，即本次从未提交。
     *
     * 级别 [LogLevel.Error] 而非 [LogLevel.Warning]：服务器报错、网络失败是数据源**如实返回**的失败，
     * 属预期内的业务结果（已由 [logBackgroundRefreshResult] 的失败分支覆盖）；本函数覆盖的是代码没预料到
     * 的异常，两者必须能分开筛。
     *
     * 终态沿用 `refresh.status = failed`：日志查看器按该键派生「陈旧缓存·刷新失败」，语义正确
     * （缓存确实没刷新成功），无需为此新增取值。
     *
     * **必须是非 suspend 函数**：同 [logBackgroundRefreshCancelled]，调用点在异常路径上。
     *
     * 调用方**必须原样重抛**：本函数只负责留痕，不改变控制流——吞掉异常会伪造成功状态，并改变页面
     * 行为（违反 AGENTS「错误处理原则」）。
     */
    private fun logBackgroundRefreshCrashed(operation: String, error: Throwable) {
        val reason = "${error::class.simpleName}: ${error.message}"
        logger?.log(
            LogLevel.Error,
            tag = cacheLogTag,
            // 文案经当前应用展示语言分支提供（同 membershipSyncMessage 的既有范式）：新增文案一律走这个
            // 唯一入口，为后续多语言解锁预留，不硬编码单一语言。
            message = when (AppLanguageSettings.lockedDisplayLanguage) {
                AppDisplayLanguage.SimplifiedChinese -> "后台刷新异常终止，继续使用陈旧数据: $operation, $reason"
                else -> "Background refresh aborted by an unexpected error; continuing with stale data: $operation, $reason"
            },
            cause = error,
            context = LogContext(
                domain = LogDomain.Library,
                // 与 success / failed / cancelled 同形：operation 置 null，标题由同 trace 内的业务日志提供。
                operation = null,
                extras = mapOf(
                    LogContext.EXTRA_REFRESH_STATUS to LogContext.REFRESH_STATUS_FAILED,
                    LogContext.EXTRA_REFRESH_ERROR to reason,
                ),
            ),
        )
    }

    /**
     * 记一条「回源成功、但把结果读回来时不是 [CacheRead.Hit]」。
     *
     * 这条日志补的是一个**证据空洞**，不是新增埋点凑数：响应式路径在刷新成功后重读缓存并置
     * `Idle`（`observeCachedResource` 与 `observeGenres` 的 `DomainResult.Success` 分支），
     * 该重读**此前一条日志都不打**。重读若得到 `Corrupt`，产出的 `Resource` 三项皆空且
     * `lastFailure == null`，页面永久停在加载态，而日志里一个字都没有 —— 2026-09-01 的现场
     * 就是这样：29 条损坏全部来自订阅时的首读（`:559` / `:345`），刷新后的那次重读毫无痕迹。
     *
     * 与首读的损坏日志刻意区分：首读损坏是**可自愈**的正常路径（丢弃并回源），
     * 而回源之后仍不是 Hit 意味着「刚写进去的东西读不回来」，写读判据不一致，故用
     * [LogLevel.Warning]。级别与 [logBackgroundRefreshResult] 的失败分支一致——两者都是
     * 「回源这件事没真正生效」，只是一个败在网络、一个败在本地。
     *
     * 复用 `EXTRA_CACHE_RESULT = miss` 而不新造通道：日志查看器已按该键派生缓存标签，
     * 语义也确实是「这次读没拿到可用缓存」。tag 沿用 [cacheLogTag]、domain 取
     * [LogDomain.Library]，与 [logCacheResult] 同一三维契约（ADR-0048 词表）。
     */
    private fun logPostRefreshReadNotHit(operation: String, read: CacheRead<*>) {
        val reason = when (read) {
            is CacheRead.Corrupt -> read.reason
            CacheRead.Miss -> "Cache read returned Miss right after a committed refresh."
            is CacheRead.Hit -> return
        }
        logger?.log(
            LogLevel.Warning,
            tag = cacheLogTag,
            message = "$operation：回源成功但读回缓存不可用，页面将没有可显示的数据（$reason）",
            context = LogContext(
                domain = LogDomain.Library,
                operation = operation,
                extras = mapOf(LogContext.EXTRA_CACHE_RESULT to LogContext.CACHE_RESULT_MISS),
            ),
        )
    }

    // --- Cache read helpers ---

    // 新鲜度只有这一个判据，时间一律来自命中那一行（CacheRead.Hit.lastLoadedAtEpochMs）。
    // 曾另有一个 isStale(scope, cacheKey, maxAgeMs) 重载单独点查 CacheMetadata，供当时
    // lastLoadedAtEpochMs 可空的路径回退；该字段收紧为非空后它没有调用点，随之删除。
    // maxAgeMs == 0 时恒为真（同一毫秒内重复读也当作陈旧），即「永远重新校验」。
    private fun isStale(lastLoadedAtEpochMs: Long, maxAgeMs: Long): Boolean =
        (clock() - lastLoadedAtEpochMs) >= maxAgeMs || maxAgeMs == 0L

    private fun readCachedLibraries(scope: CacheScope, cacheKey: String): CacheRead<List<LibrarySummary>> {
        val rows = cache.cachedLibraryQueries.selectReactiveSnapshotByKey(
            cacheKey = cacheKey,
            serverId = scope.serverId.value,
            userId = scope.userId.value,
            mapper = ::CachedLibrarySnapshotRow,
        ).executeAsList()
        return readCachedLibraries(rows, scope)
    }

    private fun observeCachedLibraries(
        scope: CacheScope,
        cacheKey: String,
    ): Flow<CacheRead<List<LibrarySummary>>> =
        cache.cachedLibraryQueries.selectReactiveSnapshotByKey(
            cacheKey = cacheKey,
            serverId = scope.serverId.value,
            userId = scope.userId.value,
            mapper = ::CachedLibrarySnapshotRow,
        ).asFlow()
            .mapToList(storageContext)
            .map { rows -> readCachedLibraries(rows, scope) }

    private fun readCachedLibraries(
        rows: List<CachedLibrarySnapshotRow>,
        scope: CacheScope,
    ): CacheRead<List<LibrarySummary>> {
        if (rows.isEmpty()) return CacheRead.Miss
        val lastLoadedAtEpochMs = rows.first().lastLoadedAtEpochMs
        val libraryRows = rows.filter { it.libraryId != null }
        if (libraryRows.isEmpty()) return CacheRead.Hit(emptyList(), lastLoadedAtEpochMs)
        val libraryIds = libraryRows.map { requireNotNull(it.libraryId) }.distinct()
        val libraries = libraryIds.map { libraryId ->
            val groupedRows = libraryRows.filter { it.libraryId == libraryId }
            val first = groupedRows.first()
            val name = first.libraryName
                ?: return CacheRead.Corrupt("Cached library $libraryId has no name.")
            val supportedTypes = first.supportedTypes
                ?.split(",")
                ?.filter(String::isNotBlank)
                ?.map { raw -> MediaType.entries.firstOrNull { it.name == raw } ?: return CacheRead.Corrupt(
                    "Cached library $libraryId has an unparseable supported type.",
                ) }
                ?.toSet()
                ?: return CacheRead.Corrupt("Cached library $libraryId has no supported types.")
            val images = mutableListOf<MediaImage>()
            groupedRows.forEach { row ->
                val hasImage = row.imageUrl != null || row.imageFullSizeUrl != null || row.imageKind != null
                if (!hasImage) return@forEach
                val url = row.imageUrl
                    ?: return CacheRead.Corrupt("Cached library $libraryId has an incomplete image row.")
                val kind = MediaImageKind.entries.firstOrNull { it.name == row.imageKind }
                    ?: return CacheRead.Corrupt("Cached library $libraryId has an unparseable image kind.")
                images += MediaImage(url = url, fullSizeUrl = row.imageFullSizeUrl ?: url, kind = kind)
            }
            LibrarySummary(
                id = LibraryId(libraryId),
                serverId = scope.serverId,
                name = name,
                supportedTypes = supportedTypes,
                images = images,
            )
        }
        return CacheRead.Hit(libraries, lastLoadedAtEpochMs)
    }

    private fun readCachedItems(scope: CacheScope, cacheKey: String): CacheRead<List<MediaItem>> {
        val rows = cache.cachedQueryResultQueries.selectReactiveSnapshotByKey(
            cacheKey = cacheKey,
            serverId = scope.serverId.value,
            userId = scope.userId.value,
        ).executeAsList()
        return readCachedItems(rows, scope, cacheKey)
    }

    private fun observeCachedItems(scope: CacheScope, cacheKey: String): Flow<CacheRead<List<MediaItem>>> {
        val snapshot = cache.cachedQueryResultQueries.selectReactiveSnapshotByKey(
            cacheKey = cacheKey,
            serverId = scope.serverId.value,
            userId = scope.userId.value,
        )
        // readCachedItems 经有效用户态查询叠加 PendingOperation，但快照查询本身不依赖该表：离线收藏/已看
        // 只入队时不会重发，列表停在旧状态。这里只为登记 PendingOperation 表依赖订阅一个仅依赖该表的查询
        // （asFlow 不执行它），表变化时重发快照；不用 selectEffectiveUserStates，以免用户态写入触发两次重读。
        val pendingQueue = cache.pendingOperationQueries.countPending()
        return combine(snapshot.asFlow(), pendingQueue.asFlow()) { query, _ -> query }
            .mapToList(storageContext)
            .map { rows -> readCachedItems(rows, scope, cacheKey) }
    }

    private fun observeDerivedItems(
        scope: CacheScope,
        query: MediaQuery,
        cacheKey: String,
        kind: DerivedListKind,
    ): Flow<CacheRead<List<MediaItem>>> {
        if (query.libraryId != null || query.sort?.field == MediaSortField.CreatedAt || query.sort?.field == MediaSortField.UpdatedAt) {
            // MediaItem has no created/updated timestamp. Keep this query on the server-ordered
            // snapshot instead of silently replacing CreatedAt/UpdatedAt with title order.
            // P5p（ADR-0069 §4.10）：库标签由页面自带 ParentId 接口提供，成员表不再有库
            // 维度——带 libraryId 的查询与 CreatedAt/UpdatedAt 同形态退回服务器快照。
            return observeCachedItems(scope, cacheKey)
        }
        val idsQuery = cache.cachedMediaLibraryMembershipQueries
            .selectAllMediaIds(scope.serverId.value, scope.userId.value)
        // asFlow registers the query's table dependencies without executing it. The effective-state
        // query observes both confirmed state and PendingOperation; readDerivedItems still owns the
        // actual reads, so subscribing adds no readiness/freshness point queries to the SQL budget.
        val memberAndUserChanges = combine(
            idsQuery.asFlow(),
            cache.cachedMediaUserStateQueries
                .selectEffectiveUserStates(scope.serverId.value, scope.userId.value, emptyList()).asFlow(),
        ) { members, _ -> members }
        val changes = if (kind == DerivedListKind.WatchHistory) {
            combine(
                memberAndUserChanges,
                cache.cachedMediaDetailQueries.selectByScope(scope.serverId.value, scope.userId.value).asFlow(),
            ) { members, _ -> members }
        } else {
            memberAndUserChanges
        }
        return changes
            .mapToList(storageContext)
            .map { ids ->
                readDerivedItems(
                    scope = scope,
                    query = query,
                    cacheKey = cacheKey,
                    kind = kind,
                    memberIds = ids.map(::MediaId),
                )
            }
    }

    private fun readDerivedItems(
        scope: CacheScope,
        query: MediaQuery,
        cacheKey: String,
        kind: DerivedListKind,
    ): CacheRead<List<MediaItem>> {
        if (query.libraryId != null || query.sort?.field == MediaSortField.CreatedAt || query.sort?.field == MediaSortField.UpdatedAt) {
            // MediaItem has no created/updated timestamp. Keep this query on the server-ordered
            // snapshot instead of silently replacing CreatedAt/UpdatedAt with title order.
            // P5p（ADR-0069 §4.10）：库标签由页面自带 ParentId 接口提供，成员表不再有库
            // 维度——带 libraryId 的查询与 CreatedAt/UpdatedAt 同形态退回服务器快照。
            return readCachedItems(scope, cacheKey)
        }
        val memberIds = cache.cachedMediaLibraryMembershipQueries
            .selectAllMediaIds(scope.serverId.value, scope.userId.value)
            .executeAsList()
            .map(::MediaId)
        return readDerivedItems(scope, query, cacheKey, kind, memberIds)
    }

    private fun readDerivedItems(
        scope: CacheScope,
        query: MediaQuery,
        cacheKey: String,
        kind: DerivedListKind,
        memberIds: List<MediaId>,
    ): CacheRead<List<MediaItem>> {
        val lastLoadedAtEpochMs = derivedLastLoadedAt(scope) ?: return CacheRead.Miss
        if (memberIds.isEmpty()) return CacheRead.Hit(emptyList(), lastLoadedAtEpochMs)
        // P5n .2f-b：批量读摘要（`3⌈N/900⌉ + 3` 条语句），替代此前每个成员 3 条的逐条读。
        // 判定顺序仍按 memberIds 的原顺序遍历，故首个损坏/缺行的成员决定返回哪条 Corrupt——
        // 与逐条读时「读到第一个坏的就 return」逐字等价，reason 文本也不变。
        val summaries = cache.readMediaSummaries(scope, memberIds)
        val memberItems = memberIds.distinct().map { mediaId ->
            when (val read = summaries[mediaId] ?: CacheRead.Miss) {
                is CacheRead.Hit -> read.value
                is CacheRead.Corrupt -> return CacheRead.Corrupt(read.reason)
                CacheRead.Miss -> return CacheRead.Corrupt("Membership references missing media row: ${mediaId.value}")
            }
        }
        val candidates = memberItems.associateBy { it.ref }.toMutableMap()
        if (kind == DerivedListKind.WatchHistory) {
            val seriesById = memberItems.filter { it.type == MediaType.Series }.associateBy { it.ref.mediaId.value }
            if (seriesById.isNotEmpty()) {
                // ADR-0069 §4.1: only already-opened series contribute episode context. Top-level
                // Movie/Series membership is not an episode enumeration, and detail owns this blob.
                val detailRows = cache.cachedMediaDetailQueries
                    .selectByScope(scope.serverId.value, scope.userId.value)
                    .executeAsList().filter { it.media_id in seriesById }
                // P5n .2f-b：先把所有已开剧集的 payload 解出来，再**一次**批量读它们涉及的全部
                // 用户态，替代此前「每个 Series 一条 selectEffectiveUserStates」的 O(Series 数)。
                // 解码顺序与下方消费顺序同为 detailRows 顺序，故首个 Corrupt 仍是同一条。
                // 解码本身不发 SQL（decodeCachedDetail 只做 JSON 反序列化），提前解不改变语句数。
                val decodedByMediaId = LinkedHashMap<String, CacheRead.Hit<DecodedMediaDetail>>(detailRows.size)
                detailRows.forEach { row ->
                    val series = seriesById.getValue(row.media_id)
                    when (val read = decodeCachedDetail(row, series.ref)) {
                        is CacheRead.Hit -> decodedByMediaId[row.media_id] = read
                        // An old payload version is unavailable context, as on the detail read path.
                        CacheRead.Miss -> Unit
                        is CacheRead.Corrupt -> return read
                    }
                }
                // 传给 toCacheRead 的是所有剧集用户态的**并集**。这不改变任何一份详情的还原结果：
                // CachedMediaDetailPayload.toDomain 只按 id 做键查（`userStates[mediaId.value]`、
                // `userStates[id]`），从不遍历该 map、也不看它的大小，故超集与精确集等价。
                val batchedUserStates = cache.readEffectiveUserStates(
                    scope, decodedByMediaId.values.flatMap { it.value.mediaIds },
                )
                detailRows.forEach { row ->
                    val series = seriesById.getValue(row.media_id)
                    val decoded = decodedByMediaId[row.media_id] ?: return@forEach
                    val detail = when (
                        val read = decoded.value.toCacheRead(
                            scope, series.ref, batchedUserStates, decoded.lastLoadedAtEpochMs,
                        )
                    ) {
                        is CacheRead.Hit -> read.value
                        CacheRead.Miss -> return CacheRead.Miss
                        is CacheRead.Corrupt -> return read
                    }
                    detail.episodes.forEach { episode ->
                        val ref = MediaRef(scope.serverId, episode.id)
                        // A canonical summary already present in membership keeps precedence.
                        candidates.getOrPut(ref) {
                            MediaItem(
                                ref = ref, title = episode.title, type = MediaType.Episode,
                                libraryId = series.libraryId, overview = episode.overview,
                                runtime = episode.runtime, images = episode.images,
                                watchedState = episode.watchedState, isFavorite = episode.isFavorite,
                                seriesRef = series.ref, seriesTitle = detail.title,
                                seasonNumber = episode.seasonNumber, episodeNumber = episode.episodeNumber,
                            )
                        }
                    }
                }
            }
        }
        val allItems = candidates.values.toList()
        val nextEpisodes = if (kind == DerivedListKind.WatchHistory) {
            allItems
                .filter { it.watchedState?.status == me.paxton.yanamix.domain.playback.WatchStatus.Watched && !it.hasResumeActivity() }
                .groupBy { it.seriesRef }
                .mapNotNull { (seriesRef, watched) ->
                    val maxEpisode = watched.maxOfOrNull { it.episodeNumber ?: Int.MIN_VALUE } ?: return@mapNotNull null
                    allItems.filter { candidate ->
                        candidate.seriesRef == seriesRef &&
                            (candidate.episodeNumber ?: Int.MIN_VALUE) > maxEpisode &&
                            candidate.watchedState?.status != me.paxton.yanamix.domain.playback.WatchStatus.Watched
                    }.minByOrNull { it.episodeNumber ?: Int.MAX_VALUE }
                }
                .toSet()
        } else {
            emptySet()
        }
        val items = allItems.filter { item ->
            (query.mediaTypes.isEmpty() || item.type in query.mediaTypes) && when (kind) {
                DerivedListKind.Favorites -> item.isFavorite
                DerivedListKind.WatchHistory ->
                    item.hasResumeActivity() || item in nextEpisodes
            }
        }
        val sorted = items.sortedWith(derivedComparator(query))
        val page = sorted.drop(query.page.offset).let { values -> query.page.limit?.let(values::take) ?: values }
        return CacheRead.Hit(page, lastLoadedAtEpochMs)
    }

    private fun MediaItem.hasResumeActivity(): Boolean =
        watchedState?.status == me.paxton.yanamix.domain.playback.WatchStatus.InProgress ||
            // SetProgress deliberately does not rewrite watched_status (ADR-0068). Nonzero effective
            // position is resume activity; a later SetWatched clears it through the existing overlay.
            // Do not infer completion from any playback percentage or elapsed-time threshold.
            watchedState?.position?.position?.let { it > kotlin.time.Duration.ZERO } == true

    private fun derivedLastLoadedAt(scope: CacheScope): Long? =
        MediaMembershipStore(cache).state(scope.serverId, scope.userId).lastRefreshEpochMs

    private fun derivedComparator(query: MediaQuery): Comparator<MediaItem> {
        val comparator = when (query.sort?.field ?: MediaSortField.Title) {
            MediaSortField.Title -> compareBy<MediaItem> { it.title }
            MediaSortField.ReleaseDate -> compareBy { it.productionYear ?: Int.MIN_VALUE }
            MediaSortField.Runtime -> compareBy { it.runtime?.inWholeMilliseconds ?: Long.MIN_VALUE }
            MediaSortField.CreatedAt, MediaSortField.UpdatedAt ->
                error("CreatedAt/UpdatedAt must use the server-ordered snapshot because MediaItem has no timestamp.")
        }
        return if (query.sort?.direction == SortDirection.Descending) comparator.reversed() else comparator
    }

    private fun CachedMediaListSnapshotRow.cachedItemOrNull(): CachedMediaItem? {
        val mediaId = item_media_id ?: return null // Missing joined row remains a corrupt member, not a shorter list.
        return CachedMediaItem(
            server_id = requireNotNull(item_server_id),
            user_id = requireNotNull(item_user_id),
            media_id = mediaId,
            title = requireNotNull(item_title),
            type = requireNotNull(item_type),
            library_id = item_library_id,
            overview = item_overview,
            runtime_ms = item_runtime_ms,
            production_year = item_production_year,
            production_end_year = item_production_end_year,
            episode_count = item_episode_count,
            community_rating = item_community_rating,
            genres = item_genres,
            content_rating = item_content_rating,
            tags = item_tags,
            series_id = item_series_id,
            series_title = item_series_title,
            season_number = item_season_number,
            episode_number = item_episode_number,
            aggregate_version = requireNotNull(item_aggregate_version),
            projected_commit_id = requireNotNull(item_projected_commit_id),
            cached_at_epoch_ms = requireNotNull(item_cached_at_epoch_ms),
        )
    }

    private fun readCachedItems(
        rows: List<CachedMediaListSnapshotRow>,
        scope: CacheScope,
        cacheKey: String,
    ): CacheRead<List<MediaItem>> {
        if (rows.isEmpty()) return CacheRead.Miss
        val lastLoadedAtEpochMs = rows.first().metadata_last_refresh_epoch_ms
        val refs = rows.filter { it.result_media_id != null }
        if (refs.isEmpty()) return CacheRead.Hit(emptyList(), lastLoadedAtEpochMs)
        val mediaIds = refs.map { requireNotNull(it.result_media_id) }
        val items = refs.mapNotNull { it.cachedItemOrNull() }.distinctBy { it.media_id }
        if (items.size != mediaIds.distinct().size) {
            // 成员表缺行：快照不自洽。不得只丢缺失的那几条冒充部分成功。
            return CacheRead.Corrupt(
                "Query snapshot references ${mediaIds.distinct().size} items but only ${items.size} rows exist.",
            )
        }
        val allImages = mediaIds.selectInBatches { batch ->
            cache.cachedMediaImageQueries.selectBySourceOwnerIds(
                scope.serverId.value, scope.userId.value, CachedImageOwnerKind.Media.name, cacheKey, batch,
            ).executeAsList()
        }
        val userStates = cache.readEffectiveUserStates(scope, mediaIds)
        val imagesByMedia = allImages.groupBy { it.owner_id }
        val itemsById = items.associateBy { it.media_id }
        val mapped = refs.map { ref ->
            val mediaId = requireNotNull(ref.result_media_id)
            val item = itemsById.getValue(mediaId)
            // null = 该行或其图片有不可接受的枚举/用户态值。整份快照作废，不返回部分成功，
            // 也不把损坏值默认成 Unknown / Primary / Unwatched / false。
            item.toDomain(imagesByMedia[mediaId].orEmpty(), userStates[mediaId])
                ?: return CacheRead.Corrupt(
                    "Cached item $mediaId has an unparseable type, image kind, watched_status, or no known favorite value.",
                )
        }
        return CacheRead.Hit(mapped, lastLoadedAtEpochMs)
    }

    /**
     * 按主键直取单条缓存摘要（ADR-0053）。行不存在 ⇒ [CacheRead.Miss]；行存在但值不可接受
     * （见 [me.paxton.yanamix.data.cache.toDomain]）⇒ [CacheRead.Corrupt]。
     * 图片按同一 `media_id` 取全部 kind，故 hero 的 Backdrop/Thumbnail/Primary 选择与真详情同源。
     */
    private fun readCachedMediaSummary(scope: CacheScope, ref: MediaRef): CacheRead<MediaItem> =
        cache.readMediaSummary(scope, ref.mediaId)

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun observeCachedMediaSummary(scope: CacheScope, ref: MediaRef): Flow<CacheRead<MediaItem>> {
        val mediaId = ref.mediaId.value
        return cache.cachedMediaItemQueries
            .selectByIds(scope.serverId.value, scope.userId.value, listOf(mediaId))
            .asFlow()
            .mapToOneOrNull(storageContext)
            .flatMapLatest { row ->
                if (row == null) return@flatMapLatest flowOf(CacheRead.Miss)
                combine(
                    cache.cachedMediaImageQueries
                        .selectByOwnerIds(
                            scope.serverId.value,
                            scope.userId.value,
                            CachedImageOwnerKind.Media.name,
                            listOf(mediaId),
                        )
                        .asFlow()
                        .mapToList(storageContext),
                    cache.cachedMediaUserStateQueries
                        .selectEffectiveUserStates(scope.serverId.value, scope.userId.value, listOf(mediaId))
                        .asFlow()
                        .mapToOneOrNull(storageContext),
                ) { images, userState ->
                    row.toCachedMediaSummary(images, userState)
                }
            }
            .distinctUntilChanged()
    }

    /**
     * 按主键直取整份详情快照（ADR-0056）。
     *
     * `payload_version` 不等按 [CacheRead.Miss] 处理而非 [CacheRead.Corrupt]：旧版本写下的行**本身没错**，
     * 只是结构已经不认了。判损坏会在日志里把一次正常的版本演进说成数据损坏。
     * 真正的 Corrupt 只留给「版本对得上、却解不出来」——那才是行确实坏了。
     */
    private fun readCachedDetail(scope: CacheScope, ref: MediaRef): CacheRead<MediaDetail> {
        val row = cache.cachedMediaDetailQueries
            .selectById(scope.serverId.value, scope.userId.value, ref.mediaId.value)
            .executeAsOneOrNull()
        return when (val decoded = decodeCachedDetail(row, ref)) {
            is CacheRead.Hit -> {
                // 长剧集的集 id 可远超一批（宿主参数上限见 MediaSummaryBatchSize），走分批读。
                val userStates = cache.readEffectiveUserStates(scope, decoded.value.mediaIds.toList())
                decoded.value.toCacheRead(scope, ref, userStates, decoded.lastLoadedAtEpochMs)
            }
            CacheRead.Miss -> CacheRead.Miss
            is CacheRead.Corrupt -> decoded
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun observeCachedDetail(scope: CacheScope, ref: MediaRef): Flow<CacheRead<MediaDetail>> =
        cache.cachedMediaDetailQueries
            .selectById(scope.serverId.value, scope.userId.value, ref.mediaId.value)
            .asFlow()
            .mapToOneOrNull(storageContext)
            .flatMapLatest { row ->
                when (val decoded = decodeCachedDetail(row, ref)) {
                    is CacheRead.Hit -> decoded.value.mediaIds
                        .observeInBatches(storageContext) { batch ->
                            cache.cachedMediaUserStateQueries
                                .selectEffectiveUserStates(scope.serverId.value, scope.userId.value, batch)
                        }
                        .map { rows ->
                            decoded.value.toCacheRead(
                                scope = scope,
                                ref = ref,
                                userStates = rows.associateBy { it.media_id },
                                lastLoadedAtEpochMs = decoded.lastLoadedAtEpochMs,
                            )
                        }
                    CacheRead.Miss -> flowOf(CacheRead.Miss)
                    is CacheRead.Corrupt -> flowOf(decoded)
                }
            }
            .distinctUntilChanged()

    private fun decodeCachedDetail(
        row: me.paxton.yanamix.data.cache.CachedMediaDetail?,
        ref: MediaRef,
    ): CacheRead<DecodedMediaDetail> {
        row ?: return CacheRead.Miss
        if (row.payload_version != CachedMediaDetailPayload.VERSION) return CacheRead.Miss
        val payload = try {
            json.decodeFromString<CachedMediaDetailPayload>(row.payload)
        } catch (error: SerializationException) {
            return CacheRead.Corrupt("Cached detail ${ref.mediaId.value} payload failed to decode: ${error.message}")
        } catch (error: IllegalArgumentException) {
            return CacheRead.Corrupt("Cached detail ${ref.mediaId.value} payload is not valid: ${error.message}")
        }
        val mediaIds = buildList {
            add(ref.mediaId.value)
            payload.seasons.mapTo(this) { it.id }
            payload.episodes.mapTo(this) { it.id }
        }.distinct()
        return CacheRead.Hit(
            value = DecodedMediaDetail(payload = payload, mediaIds = mediaIds),
            lastLoadedAtEpochMs = row.cached_at_epoch_ms,
        )
    }

    private fun DecodedMediaDetail.toCacheRead(
        scope: CacheScope,
        ref: MediaRef,
        userStates: Map<String, me.paxton.yanamix.data.cache.CachedMediaUserState>,
        lastLoadedAtEpochMs: Long,
    ): CacheRead<MediaDetail> {
        // null = payload 枚举不可接受，或任一条目缺少权威用户态。整份作废回源，不猜默认值。
        val detail = payload.toDomain(scope, ref.mediaId, userStates)
            ?: return CacheRead.Corrupt(
                "Cached detail ${ref.mediaId.value} carries an unknown enum or incomplete user state.",
            )
        return CacheRead.Hit(detail, lastLoadedAtEpochMs)
    }

    /**
     * 写入整份详情快照（ADR-0056）。失败记 Warning 但不改变 [details] 的返回：详情已经拿到了。
     * 不静默吞异常——否则「缓存从来没生效」无从排查。
     */
    private suspend fun writeCachedDetail(
        scope: CacheScope,
        expectedFingerprint: SessionFingerprint,
        ref: MediaRef,
        detail: MediaDetail,
        responseReceivedAtEpochMs: Long = clock(),
    ): CacheWriteOutcome = try {
            val payload = json.encodeToString(detail.toPayload())
            // CT.4：记录在进入取锁动作之前建好；会话拒绝发生在锁内，故它仍是一次真实锁尝试
            // （`entered=true`、`outcome=returned`），而**未走到取锁**的路径不会建出记录。
            val writeLock = beginCacheWriteLockAttempt(CacheWriteLockOperation.MediaDetail)
            try {
                runObservedCacheWriteLock(writeLock) {
                    if (readSession(scope.serverId)?.fingerprint() != expectedFingerprint) {
                        logger?.log(
                            LogLevel.Warning,
                            tag = cacheLogTag,
                            message = "详情缓存写入被拒绝：会话身份已变化",
                            context = LogContext(domain = LogDomain.Library, operation = cachedDetailOperation),
                        )
                        return@runObservedCacheWriteLock CacheWriteOutcome.Rejected
                    }
                    cache.transaction {
                        writeCachedDetailRows(scope, ref, detail, payload, responseReceivedAtEpochMs)
                    }
                    CacheWriteOutcome.Committed
                }
            } finally {
                emitCacheWriteLockAttempt(writeLock)
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            logger?.log(
                LogLevel.Warning,
                tag = cacheLogTag,
                message = "详情缓存写入失败，本次详情不受影响、下次进入不会有首屏加速: ${error.message}",
                context = LogContext(domain = LogDomain.Library, operation = cachedDetailOperation),
            )
            CacheWriteOutcome.Failed
        }

    /** Caller owns the cache write mutex and transaction; membership must commit these rows atomically. */
    private fun writeCachedDetailRows(
        scope: CacheScope,
        ref: MediaRef,
        detail: MediaDetail,
        payload: String,
        responseReceivedAtEpochMs: Long,
    ) {
        cache.cachedMediaDetailQueries.insertOrReplace(
            server_id = scope.serverId.value, user_id = scope.userId.value, media_id = ref.mediaId.value,
            payload = payload, payload_version = CachedMediaDetailPayload.VERSION,
            cached_at_epoch_ms = responseReceivedAtEpochMs,
        )
        writeCachedUserStates(
            scope = scope,
            inputs = buildList {
                add(CachedUserStateInput(ref.mediaId.value, detail.watchedState, detail.isFavorite))
                detail.seasons.mapTo(this) { season ->
                    CachedUserStateInput(season.id.value, season.watchedState, season.isFavorite,
                        unplayedItemCount = season.unplayedItemCount, replaceUnplayedItemCount = true)
                }
                detail.episodes.mapTo(this) { episode ->
                    CachedUserStateInput(episode.id.value, episode.watchedState, episode.isFavorite)
                }
            },
            now = responseReceivedAtEpochMs,
            responseReceivedAtEpochMs = responseReceivedAtEpochMs,
        )
    }

    /**
     * 按主键直取整份人物详情快照（ADR-0059）。与 [readCachedDetail] 逐条同构：
     * `payload_version` 不等按 [CacheRead.Miss] 处理而非 [CacheRead.Corrupt]——旧版本写下的行本身没错，
     * 只是结构已经不认了。真正的 Corrupt 只留给「版本对得上、却解不出来」。
     */
    private fun readCachedPersonDetail(scope: CacheScope, ref: PersonRef): CacheRead<PersonDetail> {
        val row = cache.cachedPersonDetailQueries
            .selectById(scope.serverId.value, scope.userId.value, ref.personId.value)
            .executeAsOneOrNull()
        return when (val decoded = decodeCachedPersonDetail(row, ref)) {
            is CacheRead.Hit -> {
                val userStates = if (decoded.value.mediaIds.isEmpty()) {
                    emptyMap()
                } else {
                    cache.readEffectiveUserStates(scope, decoded.value.mediaIds.toList())
                }
                decoded.value.toCacheRead(scope, ref, userStates, decoded.lastLoadedAtEpochMs)
            }
            CacheRead.Miss -> CacheRead.Miss
            is CacheRead.Corrupt -> decoded
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun observeCachedPersonDetail(scope: CacheScope, ref: PersonRef): Flow<CacheRead<PersonDetail>> =
        cache.cachedPersonDetailQueries
            .selectById(scope.serverId.value, scope.userId.value, ref.personId.value)
            .asFlow()
            .mapToOneOrNull(storageContext)
            .flatMapLatest { row ->
                when (val decoded = decodeCachedPersonDetail(row, ref)) {
                    is CacheRead.Hit -> if (decoded.value.mediaIds.isEmpty()) {
                        flowOf(decoded.value.toCacheRead(scope, ref, emptyMap(), decoded.lastLoadedAtEpochMs))
                    } else {
                        decoded.value.mediaIds
                            .observeInBatches(storageContext) { batch ->
                                cache.cachedMediaUserStateQueries
                                    .selectEffectiveUserStates(scope.serverId.value, scope.userId.value, batch)
                            }
                            .map { rows ->
                                decoded.value.toCacheRead(
                                    scope = scope,
                                    ref = ref,
                                    userStates = rows.associateBy { it.media_id },
                                    lastLoadedAtEpochMs = decoded.lastLoadedAtEpochMs,
                                )
                            }
                    }
                    CacheRead.Miss -> flowOf(CacheRead.Miss)
                    is CacheRead.Corrupt -> flowOf(decoded)
                }
            }
            .distinctUntilChanged()

    private fun decodeCachedPersonDetail(
        row: me.paxton.yanamix.data.cache.CachedPersonDetail?,
        ref: PersonRef,
    ): CacheRead<DecodedPersonDetail> {
        row ?: return CacheRead.Miss
        if (row.payload_version != CachedPersonDetailPayload.VERSION) return CacheRead.Miss
        val payload = try {
            json.decodeFromString<CachedPersonDetailPayload>(row.payload)
        } catch (error: SerializationException) {
            return CacheRead.Corrupt(
                "Cached person ${ref.personId.value} payload failed to decode: ${error.message}",
            )
        } catch (error: IllegalArgumentException) {
            return CacheRead.Corrupt(
                "Cached person ${ref.personId.value} payload is not valid: ${error.message}",
            )
        }
        val mediaIds = (payload.movies + payload.series).map { it.mediaId }.distinct()
        return CacheRead.Hit(
            value = DecodedPersonDetail(payload = payload, mediaIds = mediaIds),
            lastLoadedAtEpochMs = row.cached_at_epoch_ms,
        )
    }

    private fun DecodedPersonDetail.toCacheRead(
        scope: CacheScope,
        ref: PersonRef,
        userStates: Map<String, me.paxton.yanamix.data.cache.CachedMediaUserState>,
        lastLoadedAtEpochMs: Long,
    ): CacheRead<PersonDetail> {
        val detail = payload.toDomain(scope, ref.personId, userStates)
            ?: return CacheRead.Corrupt(
                "Cached person ${ref.personId.value} carries an unknown enum or incomplete user state.",
            )
        return CacheRead.Hit(detail, lastLoadedAtEpochMs)
    }

    /**
     * 写入整份人物详情快照（ADR-0059）。失败记 Warning 但不改变 [personDetails] 的返回。
     */
    private suspend fun writeCachedPersonDetail(
        scope: CacheScope,
        expectedFingerprint: SessionFingerprint,
        ref: PersonRef,
        detail: PersonDetail,
        responseReceivedAtEpochMs: Long = clock(),
    ): CacheWriteOutcome = try {
            val payload = json.encodeToString(detail.toPayload())
            // CT.4：与 writeCachedDetail 同形（记录在取锁前建、日志在解锁后发）。
            val writeLock = beginCacheWriteLockAttempt(CacheWriteLockOperation.PersonDetail)
            try {
                runObservedCacheWriteLock(writeLock) {
                    if (readSession(scope.serverId)?.fingerprint() != expectedFingerprint) {
                        logger?.log(
                            LogLevel.Warning,
                            tag = cacheLogTag,
                            message = "人物详情缓存写入被拒绝：会话身份已变化",
                            context = LogContext(domain = LogDomain.Library, operation = cachedPersonDetailOperation),
                        )
                        return@runObservedCacheWriteLock CacheWriteOutcome.Rejected
                    }
                    val now = responseReceivedAtEpochMs
                    cache.transaction {
                        cache.cachedPersonDetailQueries.insertOrReplace(
                            server_id = scope.serverId.value,
                            user_id = scope.userId.value,
                            person_id = ref.personId.value,
                            payload = payload,
                            payload_version = CachedPersonDetailPayload.VERSION,
                            cached_at_epoch_ms = now,
                        )
                        writeCachedUserStates(
                            scope = scope,
                            inputs = (detail.movies + detail.series).map { item ->
                                CachedUserStateInput(
                                    mediaId = item.ref.mediaId.value,
                                    watchedState = item.watchedState,
                                    isFavorite = item.isFavorite,
                                )
                            },
                            now = now,
                            responseReceivedAtEpochMs = responseReceivedAtEpochMs,
                        )
                    }
                    CacheWriteOutcome.Committed
                }
            } finally {
                emitCacheWriteLockAttempt(writeLock)
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            logger?.log(
                LogLevel.Warning,
                tag = cacheLogTag,
                message = "人物详情缓存写入失败，本次详情不受影响、下次进入不会有首屏加速: ${error.message}",
                context = LogContext(domain = LogDomain.Library, operation = cachedPersonDetailOperation),
            )
            CacheWriteOutcome.Failed
        }

    /**
     * 按查询身份直取演员收藏列表快照（ADR-0059）。版本闸与损坏判据同 [readCachedPersonDetail]。
     *
     * **空列表是合法命中**（用户没收藏任何演员）：行存在即 [CacheRead.Hit]，
     * 与 [emptyListIfSnapshotExists] 对行集表的处理同义——只是这里「快照存在」直接由行本身表达，
     * 不需要另查 metadata。
     */
    private fun readCachedPersonList(scope: CacheScope, cacheKey: String): CacheRead<List<PersonSearchItem>> {
        val row = cache.cachedPersonListQueries
            .selectByKey(scope.serverId.value, scope.userId.value, cacheKey)
            .executeAsOneOrNull()
        return readCachedPersonList(row, scope, cacheKey)
    }

    private fun observeCachedPersonList(
        scope: CacheScope,
        cacheKey: String,
    ): Flow<CacheRead<List<PersonSearchItem>>> =
        cache.cachedPersonListQueries
            .selectByKey(scope.serverId.value, scope.userId.value, cacheKey)
            .asFlow()
            .mapToOneOrNull(storageContext)
            .map { row -> readCachedPersonList(row, scope, cacheKey) }

    private fun readCachedPersonList(
        row: CachedPersonList?,
        scope: CacheScope,
        cacheKey: String,
    ): CacheRead<List<PersonSearchItem>> {
        row ?: return CacheRead.Miss
        if (row.payload_version != CachedPersonListPayload.VERSION) return CacheRead.Miss
        val payload = try {
            json.decodeFromString<CachedPersonListPayload>(row.payload)
        } catch (error: SerializationException) {
            return CacheRead.Corrupt("Cached person list $cacheKey failed to decode: ${error.message}")
        } catch (error: IllegalArgumentException) {
            return CacheRead.Corrupt("Cached person list $cacheKey is not valid: ${error.message}")
        }
        val people = payload.toDomain(scope)
            ?: return CacheRead.Corrupt("Cached person list $cacheKey carries an unusable member.")
        return CacheRead.Hit(people, row.cached_at_epoch_ms)
    }

    /**
     * 演员收藏回源 + 写快照（ADR-0059）。与 [refreshFavorites] 同形：拆不出预期类型即
     * `ExternalFailure` 而不是静默丢掉那一条——那会让「收藏了 10 个演员却只显示 8 个」无从发现。
     */
    private suspend fun refreshFavoritePeople(
        query: MediaQuery,
        context: CacheRefreshContext,
    ): DomainResult<List<PersonSearchItem>> {
        return when (val result = datasource.favorites(context.snapshot.session, query)) {
            is DatasourceResult.Success -> {
                val people = result.value.items.map { searchResult ->
                    (searchResult as? SearchResult.Person)?.person
                        ?: return DomainResult.Failure(
                            DomainError.ExternalFailure(
                                "Favorites people path returned a non-person result.",
                                searchResult::class.simpleName,
                            ),
                        )
                }
                commitOrReject(context, CommitWritePath.People, people) { timing ->
                    writeCachedPersonList(context.snapshot.scope, context.cacheKey, people, timing)
                }
            }
            is DatasourceResult.Failure -> DomainResult.Failure(result.error.toDomainError())
        }
    }

    /**
     * 写入演员收藏列表快照 + 更新 metadata（ADR-0059）。
     *
     * **metadata 必须一起写**：`cachedLoad` 的 [isStale] 读的是 `CacheMetadata`，
     * 不写它就等于「永远没刷新过」，后台刷新会在每次读取时重复启动。
     * 与行集表不同，这里不需要 `deleteUnreferenced*`——成员在 blob 里，`INSERT OR REPLACE` 整份替换。
     */
    private fun writeCachedPersonList(
        scope: CacheScope,
        cacheKey: String,
        people: List<PersonSearchItem>,
        timing: CacheCommitTiming? = null,
    ) {
        val now = clock()
        timing?.recordSize(LogContext.CACHE_TIMING_PEOPLE_SIZE, people.size)
        timingTransaction(timing) {
            cache.cachedPersonListQueries.insertOrReplace(
                server_id = scope.serverId.value,
                user_id = scope.userId.value,
                cache_key = cacheKey,
                payload = json.encodeToString(people.toPersonListPayload()),
                payload_version = CachedPersonListPayload.VERSION,
                cached_at_epoch_ms = now,
            )
            cache.cacheMetadataQueries.upsert(
                cache_key = cacheKey,
                server_id = scope.serverId.value,
                user_id = scope.userId.value,
                family_key = cacheFamilyKey(cacheKey),
                last_refresh_epoch_ms = now,
            )
            retireOlderQueryVersions(scope, cacheKey)
        }
    }

    private fun readCachedGenres(scope: CacheScope, query: GenreQuery, cacheKey: String): CacheRead<List<Genre>> {
        val rows = cache.cachedGenreQueries.selectSnapshotByLibrary(
            libraryId = query.libraryId.value,
            cacheKey = cacheKey,
            serverId = scope.serverId.value,
            userId = scope.userId.value,
            mapper = ::CachedGenreSnapshotRow,
        ).executeAsList()
        return readCachedGenres(rows, query)
    }

    private fun readCachedGenres(
        rows: List<CachedGenreSnapshotRow>,
        query: GenreQuery,
    ): CacheRead<List<Genre>> {
        if (rows.isEmpty()) return CacheRead.Miss
        val lastLoadedAtEpochMs = rows.first().lastLoadedAtEpochMs
        val genreRows = rows.filter { it.genreId != null }
        if (genreRows.isEmpty()) return CacheRead.Hit(emptyList(), lastLoadedAtEpochMs)
        val genres = mutableListOf<Genre>()
        genreRows.groupBy { requireNotNull(it.genreId) }.forEach { (genreId, groupedRows) ->
            val name = groupedRows.first().genreName
                ?: return CacheRead.Corrupt("Cached genre $genreId has no name.")
            val images = mutableListOf<MediaImage>()
            groupedRows.forEach { row ->
                val hasImage = row.imageUrl != null || row.imageFullSizeUrl != null || row.imageKind != null
                if (!hasImage) return@forEach
                val url = row.imageUrl
                    ?: return CacheRead.Corrupt("Cached genre $genreId has an incomplete image row.")
                val kind = MediaImageKind.entries.firstOrNull { it.name == row.imageKind }
                    ?: return CacheRead.Corrupt("Cached genre $genreId has an unparseable image kind.")
                images += MediaImage(url = url, fullSizeUrl = row.imageFullSizeUrl ?: url, kind = kind)
            }
            genres += Genre(
                id = GenreId(genreId),
                serverId = query.serverId,
                libraryId = query.libraryId,
                name = name,
                images = images,
            )
        }
        return CacheRead.Hit(genres, lastLoadedAtEpochMs)
    }

    private fun CacheRead<List<Genre>>.toGenreResource(
        revalidation: GenreRevalidation,
    ): Resource<List<Genre>> = when (this) {
        is CacheRead.Hit -> Resource(
            value = value,
            origin = Resource.Origin.Cache,
            lastLoadedAt = kotlin.time.Instant.fromEpochMilliseconds(lastLoadedAtEpochMs),
            isRevalidating = revalidation is GenreRevalidation.Running,
            lastFailure = (revalidation as? GenreRevalidation.Failed)?.error,
        )
        CacheRead.Miss -> Resource(
            value = null,
            origin = Resource.Origin.None,
            lastLoadedAt = null,
            isRevalidating = revalidation is GenreRevalidation.Running,
            lastFailure = when (revalidation) {
                GenreRevalidation.CacheOnlyMiss -> DomainError.NotFound("Not found")
                is GenreRevalidation.Failed -> revalidation.error
                GenreRevalidation.Idle, GenreRevalidation.Running -> null
            },
        )
        is CacheRead.Corrupt -> Resource(
            value = null,
            origin = Resource.Origin.None,
            lastLoadedAt = null,
            isRevalidating = revalidation is GenreRevalidation.Running,
            lastFailure = when (revalidation) {
                GenreRevalidation.CacheOnlyMiss -> DomainError.NotFound("Not found")
                is GenreRevalidation.Failed -> revalidation.error
                GenreRevalidation.Running -> null
                GenreRevalidation.Idle -> DomainError.Validation(reason)
            },
        )
    }

    private fun <T> CacheRead<T>.toCachedResource(
        revalidation: CacheRevalidation,
    ): Resource<T> = when (this) {
        is CacheRead.Hit -> Resource(
            value = value,
            origin = Resource.Origin.Cache,
            lastLoadedAt = Instant.fromEpochMilliseconds(lastLoadedAtEpochMs),
            isRevalidating = revalidation is CacheRevalidation.Running,
            lastFailure = (revalidation as? CacheRevalidation.Failed)?.error,
        )
        CacheRead.Miss -> Resource(
            value = null,
            origin = Resource.Origin.None,
            lastLoadedAt = null,
            isRevalidating = revalidation is CacheRevalidation.Running,
            lastFailure = when (revalidation) {
                CacheRevalidation.CacheOnlyMiss -> DomainError.NotFound("Not found")
                is CacheRevalidation.Failed -> revalidation.error
                CacheRevalidation.Idle, CacheRevalidation.Running -> null
            },
        )
        is CacheRead.Corrupt -> Resource(
            value = null,
            origin = Resource.Origin.None,
            lastLoadedAt = null,
            isRevalidating = revalidation is CacheRevalidation.Running,
            lastFailure = when (revalidation) {
                CacheRevalidation.CacheOnlyMiss -> DomainError.NotFound("Not found")
                is CacheRevalidation.Failed -> revalidation.error
                CacheRevalidation.Running -> null
                CacheRevalidation.Idle -> DomainError.Validation(reason)
            },
        )
    }

    private fun <T> CacheRead<T>.toRealtimeResource(
        revalidation: RealtimeRevalidation<T>,
    ): Resource<T> = when (revalidation) {
        is RealtimeRevalidation.Succeeded -> Resource(
            value = revalidation.value,
            origin = Resource.Origin.Server,
            lastLoadedAt = revalidation.loadedAt,
            isRevalidating = false,
            lastFailure = null,
        )
        RealtimeRevalidation.Idle,
        RealtimeRevalidation.Running,
        is RealtimeRevalidation.Failed,
        -> when (this) {
            is CacheRead.Hit -> Resource(
                value = value,
                origin = Resource.Origin.Cache,
                lastLoadedAt = Instant.fromEpochMilliseconds(lastLoadedAtEpochMs),
                isRevalidating = revalidation is RealtimeRevalidation.Running,
                lastFailure = (revalidation as? RealtimeRevalidation.Failed)?.error,
            )
            CacheRead.Miss, is CacheRead.Corrupt -> Resource(
                value = null,
                origin = Resource.Origin.None,
                lastLoadedAt = null,
                isRevalidating = revalidation is RealtimeRevalidation.Running,
                lastFailure = (revalidation as? RealtimeRevalidation.Failed)?.error,
            )
        }
    }

    private fun <T> CacheRead<T>.toLocalResource(): Resource<T> = when (this) {
        is CacheRead.Hit -> Resource(
            value = value,
            origin = Resource.Origin.Cache,
            lastLoadedAt = Instant.fromEpochMilliseconds(lastLoadedAtEpochMs),
            isRevalidating = false,
            lastFailure = null,
        )
        CacheRead.Miss -> Resource(
            value = null,
            origin = Resource.Origin.None,
            lastLoadedAt = null,
            isRevalidating = false,
            lastFailure = DomainError.NotFound("No cached summary is available."),
        )
        is CacheRead.Corrupt -> Resource(
            value = null,
            origin = Resource.Origin.None,
            lastLoadedAt = null,
            isRevalidating = false,
            lastFailure = DomainError.Validation(reason),
        )
    }

    private fun <T> Flow<Resource<T>>.retainResourceOnFailure(): Flow<Resource<T>> {
        var lastResource: Resource<T>? = null
        return onEach { resource -> lastResource = resource }
            .catch { error ->
                if (error is CancellationException) throw error
                val failure = DomainError.StorageFailure(
                    "Media repository storage failure.",
                    error.message,
                )
                emit(
                    lastResource?.copy(isRevalidating = false, lastFailure = failure)
                        ?: Resource(
                            value = null,
                            origin = Resource.Origin.None,
                            lastLoadedAt = null,
                            isRevalidating = false,
                            lastFailure = failure,
                        ),
                )
            }
    }

    private fun <T, R> Flow<Resource<T>>.mapResourceValue(transform: (T) -> R): Flow<Resource<R>> =
        map { resource ->
            Resource(
                value = resource.value?.let(transform),
                origin = resource.origin,
                lastLoadedAt = resource.lastLoadedAt,
                isRevalidating = resource.isRevalidating,
                lastFailure = resource.lastFailure,
            )
        }

    /**
     * 成员行为空时区分「合法空快照」（metadata 在）与「没有快照」（metadata 也不在）。
     * 回源时间直接取自同一行 metadata，不需要第二次查询。
     */
    private fun <T> emptyListIfSnapshotExists(scope: CacheScope, cacheKey: String): CacheRead<List<T>> {
        val metadata = cache.cacheMetadataQueries
            .selectByKey(cacheKey, scope.serverId.value, scope.userId.value)
            .executeAsOneOrNull()
            ?: return CacheRead.Miss
        return CacheRead.Hit(emptyList(), metadata.last_refresh_epoch_ms)
    }

    private fun <T> cacheOnlyMiss(): DomainResult<T> =
        DomainResult.Failure(DomainError.NotFound("Not found"))

    private fun cacheFamilyKey(cacheKey: String): String {
        val parts = cacheKey.split(':')
        return if (parts.size >= 2 && parts[1].startsWith("v") && parts[1].drop(1).all(Char::isDigit)) {
            (listOf(parts.first()) + parts.drop(2)).joinToString(":")
        } else {
            cacheKey
        }
    }

    private fun retireOlderQueryVersions(
        scope: CacheScope,
        cacheKey: String,
        detailProtectedMediaIds: Set<String>? = null,
    ) {
        val family = cacheFamilyKey(cacheKey)
        val retired = cache.cacheMetadataQueries
            .selectRetiredKeysByFamily(scope.serverId.value, scope.userId.value, family, cacheKey)
            .executeAsList()
        if (retired.isEmpty()) return
        val affectedMediaIds = cache.cachedMediaItemContributionQueries
            .selectMediaIdsBySources(scope.serverId.value, scope.userId.value, retired)
            .executeAsList()
        cache.cachedQueryResultQueries.deleteByCacheKeys(scope.serverId.value, scope.userId.value, retired)
        cache.cachedLibraryQueries.deleteByCacheKeys(scope.serverId.value, scope.userId.value, retired)
        cache.cachedGenreQueries.deleteByCacheKeys(scope.serverId.value, scope.userId.value, retired)
        cache.cachedPersonListQueries.deleteByCacheKeys(scope.serverId.value, scope.userId.value, retired)
        if (detailProtectedMediaIds == null) {
            cache.cachedMediaImageQueries.deleteBySourceKeys(scope.serverId.value, scope.userId.value, retired)
            cache.cachedMediaItemContributionQueries.deleteBySources(scope.serverId.value, scope.userId.value, retired)
        } else {
            // 详情根保护集随缓存的详情（长剧集的全部集）增长，不能作为一条 NOT IN 参数列表发出。
            // 候选取自退休来源本身，在 Kotlin 侧减去保护集，差集按 MediaSummaryBatchSize 分批删除；
            // 成员保护仍在 SQL 内。同一事务内无并发写入，候选与删除之间不会插入新行。
            cache.cachedMediaImageQueries.deleteNonMediaBySourceKeys(scope.serverId.value, scope.userId.value, retired)
            cache.cachedMediaImageQueries
                .selectMediaOwnerIdsBySourceKeys(scope.serverId.value, scope.userId.value, retired)
                .executeAsList()
                .filterNot { it in detailProtectedMediaIds }
                .executeInBatches { batch ->
                    cache.cachedMediaImageQueries.deleteMediaBySourceKeysAndOwnerIdsExceptMembers(
                        scope.serverId.value,
                        scope.userId.value,
                        retired,
                        batch,
                    )
                }
            affectedMediaIds
                .filterNot { it in detailProtectedMediaIds }
                .executeInBatches { batch ->
                    cache.cachedMediaItemContributionQueries.deleteBySourcesAndMediaIdsExceptMembers(
                        scope.serverId.value,
                        scope.userId.value,
                        retired,
                        batch,
                    )
                }
        }
        reprojectMediaRoots(scope, affectedMediaIds, clock())
        cache.cachedMediaItemContributionQueries.deleteUnreferencedCommits()
        cache.cacheMetadataQueries.deleteRetiredByFamily(scope.serverId.value, scope.userId.value, family, cacheKey)
        logger?.log(
            LogLevel.Debug,
            tag = cacheLogTag,
            message = "缓存旧版本快照已退休",
            context = LogContext(
                domain = LogDomain.Library,
                extras = mapOf(
                    LogContext.EXTRA_CACHE_IDENTITY to CacheIdentity(
                        scope.serverId.value, scope.userId.value, "retirement", cacheKey,
                    ).stableLogId(),
                    LogContext.EXTRA_CACHE_GC_ACTION to "retire_endpoint_family",
                    LogContext.EXTRA_CACHE_RETIRED_KEYS to retired.size.toString(),
                    LogContext.EXTRA_CACHE_GC_CANDIDATES to affectedMediaIds.size.toString(),
                ),
            ),
        )
    }

    /**
     * 包裹一次**协调器参与**（CT.1b，ADR-0075）：创建本次调用独立的记录、按到达顺序取边界读数、
     * 在 `execute` 返回或抛出之后固定 t3 并尝试发一条汇总。
     *
     * 只做这几件事，别的一律不做：不改协调器、不改调度、不增挂起点、不新增超时或阈值。
     * 包装层**不改变** `execute` 实际返回或抛出的内容——正常路径返回同一个 `DomainResult` 对象，
     * 异常路径原样重抛同一个异常对象（外层既有的 `withStorageErrorMapping` / `Flow.catch` 等
     * 仍按各自原规则映射，本层不参与）。
     *
     * **观测与业务严格分离（CT.1b.1 §3）**：五个观测步骤——① 建记录、② t1、③ t2（提交段的 c1/c2 由
     * `commitRefresh` 经同一条记录写入）、④ 固定 t3 与生成快照、⑤ extras 与汇总发送——各自走
     * [runParticipationObservation]。任何一步失败都只让这条**记录**作废：业务照常执行一次，
     * 原返回值与原异常原样对外。业务 lambda（`execute` / `produce` / `commitRefreshBody`）
     * **从不进入**任何吞异常块。
     */
    private suspend fun <T> measuredExecute(
        site: CacheParticipationSite,
        identity: CacheIdentity,
        intent: CacheRefreshIntent,
        produce: suspend (CacheCommitIfCurrent, CacheParticipationTiming?) -> DomainResult<T>,
    ): DomainResult<T> {
        // 观测 1/5：创建记录。失败 ⇒ 本次没有参与记录，业务照常执行一次。
        var participation: CacheParticipationTiming? = null
        runParticipationObservation {
            participation = CacheParticipationTiming.begin(
                nanoTime = monotonicClock,
                site = site,
                identity = identity,
                intentName = intent.name,
            )
        }

        // 观测 2/5、3/5：t1 与 t2。步骤自身失败 ⇒ 记录处在未知状态，**放弃整条观测**（不再发汇总），
        // 而不是带着缺失步骤继续输出一条看似正常的记录。业务不受影响。
        fun observe(action: (CacheParticipationTiming) -> Unit) {
            val active = participation ?: return
            if (!runParticipationObservation { action(active) }) participation = null
        }

        val result = try {
            inFlightCoordinator.execute(identity, intent) { commitIfCurrent ->
                observe { it.enterProduce() }
                var produceCompleted = false
                try {
                    produce(commitIfCurrent, participation).also { produceCompleted = true }
                } finally {
                    observe { it.exitProduce(completed = produceCompleted) }
                }
            }
        } catch (error: Throwable) {
            emitParticipationSummary(
                participation = participation,
                outcome = if (error is CancellationException) {
                    ParticipationOutcome.Cancelled
                } else {
                    ParticipationOutcome.Failed
                },
                result = null,
                errorKind = error::class.simpleName,
            )
            throw error
        }
        emitParticipationSummary(
            participation = participation,
            outcome = ParticipationOutcome.Returned,
            result = if (result is DomainResult.Success) {
                ParticipationResult.Success
            } else {
                ParticipationResult.Failure
            },
            errorKind = null,
        )
        return result
    }

    /**
     * 观测 4/5 与 5/5（CT.1b.1 §3）：固定 t3、生成快照、尝试发一条汇总。
     *
     * 任何一步失败都只意味着**没有这条汇总**：原返回值与原异常不受影响，不递归、不补发。
     * 记录已在前面被放弃（某一步观测失败）时直接返回，绝不把不完整的样本当成正常记录发出去。
     */
    private fun emitParticipationSummary(
        participation: CacheParticipationTiming?,
        outcome: ParticipationOutcome,
        result: ParticipationResult?,
        errorKind: String?,
    ) {
        val active = participation ?: return
        var snapshot: CacheParticipationSnapshot? = null
        runParticipationObservation { snapshot = active.finish(outcome, result, errorKind) }
        logParticipationSummary(snapshot ?: return)
    }

    /**
     * 一条参与汇总（CT.1b，ADR-0075）。每次 `execute` 调用**恰好一条**，成功、失败、取消都发。
     *
     * 发出位置在 t3 固定之后、返回到原调用点之前：因此它早于原调用点的终态日志（如陈旧刷新的
     * `refresh.status`），但**不改变**既有日志彼此的相对顺序（`.12` → CT.1 汇总 → 本记录 → 终态）。
     *
     * 这里不写 [LogContext.EXTRA_REFRESH_STATUS] / [EXTRA_CACHE_RESULT] / [EXTRA_CACHE_COMMIT] /
     * [EXTRA_CACHE_COMMIT_REJECTION]：四者都会驱动日志查看器的状态，本记录复用它们会把
     * 「测到了什么」混进「业务结果是什么」。
     *
     * 观测基础设施自身失败时**允许没有这一条**（不递归重试、不补发、不覆盖业务结果或原异常），
     * 故「每次调用恰好一条」只在 logger 存在且观测链正常时成立。
     */
    private fun logParticipationSummary(snapshot: CacheParticipationSnapshot) {
        try {
            val totalMs = snapshot.totalNs?.let { it / 1_000_000L }
            logger?.log(
                LogLevel.Verbose,
                tag = cacheLogTag,
                message = when (AppLanguageSettings.lockedDisplayLanguage) {
                    AppDisplayLanguage.SimplifiedChinese -> when (totalMs) {
                        // total 不可得时显式说明，不显示 0ms——0 是一个真的测到的零耗时。
                        null -> "缓存协调器参与耗时：${snapshot.kindName} ${snapshot.outcome.logValue}（${snapshot.intentName}），耗时不可得"
                        else -> "缓存协调器参与耗时：${snapshot.kindName} ${snapshot.outcome.logValue}（${snapshot.intentName}），共 ${totalMs}ms"
                    }
                    else -> when (totalMs) {
                        null ->
                            "Cache coordinator participation timing: ${snapshot.kindName} ${snapshot.outcome.logValue} " +
                                "(${snapshot.intentName}), duration unavailable"
                        else ->
                            "Cache coordinator participation timing: ${snapshot.kindName} ${snapshot.outcome.logValue} " +
                                "(${snapshot.intentName}), ${totalMs}ms total"
                    }
                },
                context = LogContext(
                    // operation 留空：参与记录不引入新的操作身份，与同 trace 内既有业务操作节点共处。
                    domain = LogDomain.Library,
                    operation = null,
                    extras = snapshot.toExtras(),
                ),
            )
        } catch (_: Throwable) {
            // 快照 extras 构造或 logger 自身抛异常：不递归用同一 logger 重试、不覆盖业务结果或原异常。
        }
    }

    private suspend fun commitRefresh(
        context: CacheRefreshContext,
        path: CommitWritePath,
        write: suspend (CacheCommitTiming) -> Unit,
    ): Boolean {
        // CT.1b（ADR-0075）：c1/c2 只包住原函数体，**不改**它内部的任何异常处理与返回路径。
        // 拒绝（返回 false）是正常返回，不因此标 commit interrupted；只有抛出才算被打断。
        // CT.1b.1：这两个边界观测同样走观测保护。它们失败时**不丢掉记录**——记录会以
        // 「进入过提交却没有退出观测」的形态被标成 `phase_unclosed:commit`，比一条看似完整的
        // 样本更诚实；而业务控制流一个字节都不受影响。
        val participation = context.participationTiming
        if (participation != null) runParticipationObservation { participation.enterCommit() }
        var bodyCompleted = false
        // CT.4：本次提交尝试的业务写锁记录由函数体在**协调器回调内**采集边界，回到本层（回调之外、
        // 且 `cacheWriteMutex` 已释放）才发出。发出放在 c2 观测**之后**，故它不进 `commit_ns` 的区间。
        val writeLock = WriteLockObservation()
        try {
            val committed = commitRefreshBody(context, path, write, writeLock)
            bodyCompleted = true
            return committed
        } finally {
            if (participation != null) {
                runParticipationObservation { participation.exitCommit(completed = bodyCompleted) }
            }
            emitCacheWriteLockAttempt(writeLock.attempt)
        }
    }

    /**
     * [commitRefresh] 的原函数体（CT.1 的 `.12` 面包屑、分段计时、汇总日志、业务写入都在这里）。
     *
     * 拆成独立函数的唯一原因是让 CT.1b 的两个边界（c1/c2）包住**整段**原逻辑而不改动它的缩进与
     * 控制流：包装层不新增挂起点、不改变异常传播，也不调整任何既有日志的触发条件与相对顺序。
     */
    private suspend fun commitRefreshBody(
        context: CacheRefreshContext,
        path: CommitWritePath,
        write: suspend (CacheCommitTiming) -> Unit,
        writeLock: WriteLockObservation,
    ): Boolean {
        // 提交阶段记录：陈旧刷新此前只可能在「拿到服务器数据之前」留痕，提交阶段一旦卡住或抛异常
        // 就与「从未回源」在日志里不可区分。这条记录把陈旧刷新分成「停在提交前 / 已进提交」两段。
        // **只在陈旧刷新时记**，避免每个回源盒子都多一行（`DefaultMiss` / `ForceRefresh` 不记）。
        //
        // DB.3 起它由**临时诊断埋点转为正式记录**（ADR-0048 决策 28j 修订）：长期保留，用于提交阶段的
        // 可观测性。它**不是**终态，也不能单独判定结果——
        //
        // - 与「可明确关联的终态」之间的时间**不是纯排队时间**：这段路径上还夹着会话校验、协调器或业务锁
        //   等待、驱动写锁等待、SQL 执行与 GC、提交本身以及路径上的后续处理。因此它既不等于纯业务锁等待，
        //   也不等于纯驱动排队或纯 SQL 执行时间；
        // - 看见它**不等于**最终成功提交：提交仍可能被拒绝（`commit rejected`）或在写入时失败，必须结合
        //   终态与提交拒绝信息一起读；
        // - 驱动持锁日志只测驱动写锁那一段，**不能替代**这条记录；
        // - 若某种失败或取消发生在进入提交之前，就不存在也不会存在对应的这一条（那是它的语义，不是缺陷）。
        //
        // 新增的三个 extras 是**分类**字段（哪个缓存对象的哪一类刷新进了提交），不是唯一配对键：
        // `CacheIdentity` 标识的是逻辑缓存对象（同一对象可被多次刷新），`traceId` 标识业务操作
        // （嵌套操作可复用），`requestId` 标识单次 HTTP 逻辑请求——三者都不是「单次刷新编号」。
        // 关联一次具体刷新尝试时，要在能明确区分它的现有操作上下文里结合 trace、操作、日志顺序与终态判断；
        // 多次刷新或上下文缺失导致关联不明确时，应报告歧义，不得按相同 identity 强行配对并计算耗时。
        if (context.intent == CacheRefreshIntent.StaleRevalidate) {
            logger?.log(
                LogLevel.Verbose,
                tag = cacheLogTag,
                // 同 logBackgroundRefreshCrashed：新文案经当前应用展示语言分支，不硬编码单一语言。
                message = when (AppLanguageSettings.lockedDisplayLanguage) {
                    AppDisplayLanguage.SimplifiedChinese ->
                        "后台刷新已取得服务器数据，进入缓存提交: ${context.kind.name}"
                    else -> "Background refresh obtained server data; entering cache commit: ${context.kind.name}"
                },
                context = LogContext(
                    domain = LogDomain.Library,
                    operation = null,
                    extras = mapOf(
                        // identity 与 `commit rejected` 同一算法同一取值，不新增请求 ID、计数器或关联表。
                        LogContext.EXTRA_CACHE_IDENTITY to CacheIdentity(
                            context.snapshot.scope.serverId.value,
                            context.snapshot.scope.userId.value,
                            context.kind.name,
                            context.cacheKey,
                        ).stableLogId(),
                        LogContext.EXTRA_CACHE_KIND to context.kind.name,
                        LogContext.EXTRA_CACHE_INTENT to context.intent.name,
                    ),
                ),
            )
        }
        val timing = CacheCommitTiming.begin(
            nanoTime = monotonicClock,
            path = path,
            kindName = context.kind.name,
            intentName = context.intent.name,
        )
        // 计时归属是**显式参数**，不是仓库级「当前尝试」字段：writeCachedItems 还会从
        // PendingOperationStore 的 episodeSummaryMaterializer 旁路进入（不经 cacheWriteMutex、
        // 也不经本方法），若靠共享字段推断归属，那条旁路会被误记进另一次尝试。
        var callbackEntered = false
        timing.open(CommitTimingPhase.CoordinatorEnter)
        val committed = try {
            context.commitIfCurrent {
                callbackEntered = true
                // 回调开始即收口 coordinator_enter；拒绝路径不经过这里，由下面的收口补上。
                timing.closeIfOpen(CommitTimingPhase.CoordinatorEnter)
                val fingerprintMatches = timing.measure(CommitTimingPhase.SessionCheck) {
                    readSession(context.snapshot.scope.serverId)?.fingerprint() == context.snapshot.fingerprint
                }
                if (!fingerprintMatches) {
                    logger?.log(
                        LogLevel.Warning,
                        tag = cacheLogTag,
                        message = "缓存刷新提交被拒绝：会话身份已变化",
                        context = LogContext(
                            domain = LogDomain.Library,
                            extras = mapOf(
                                LogContext.EXTRA_CACHE_IDENTITY to CacheIdentity(
                                    context.snapshot.scope.serverId.value,
                                    context.snapshot.scope.userId.value,
                                    context.kind.name,
                                    context.cacheKey,
                                ).stableLogId(),
                                LogContext.EXTRA_CACHE_KIND to context.kind.name,
                                LogContext.EXTRA_CACHE_INTENT to context.intent.name,
                                LogContext.EXTRA_CACHE_COMMIT to "rejected",
                                LogContext.EXTRA_CACHE_COMMIT_REJECTION to "session_changed",
                            ),
                        ),
                    )
                    return@commitIfCurrent false
                }
                timing.open(CommitTimingPhase.BusinessLockWait)
                try {
                    // CT.4：与 CT.1 的 business_lock_wait 是**两次独立观测**——本记录的 wait_start 在进入
                    // 取锁动作之前，两者互不替代，也**不移动** CT.1 的任何计时起止。
                    val attempt = beginCacheWriteLockAttempt(CacheWriteLockOperation.CommitRefresh, path)
                    writeLock.attempt = attempt
                    runObservedCacheWriteLock(attempt) {
                        // 进入 withLock 的 lambda 即已持有锁：Mutex.lock() 要么 tryLock 成功、
                        // 要么挂起等待，挂起中被取消时根本不会执行 lambda。
                        timing.close(CommitTimingPhase.BusinessLockWait)
                        timing.open(CommitTimingPhase.Write)
                        var writeCompleted = false
                        try {
                            write(timing)
                            writeCompleted = true
                        } finally {
                            timing.closeIfOpen(CommitTimingPhase.Write, interrupted = !writeCompleted)
                        }
                    }
                } finally {
                    // 未拿到锁就退出（等锁时被取消 / 等锁时失败）时补收 business_lock_wait：
                    // 已正常关闭时这里是空操作。
                    timing.closeIfOpen(CommitTimingPhase.BusinessLockWait, interrupted = true)
                }
                true
            }
        } catch (error: Throwable) {
            timing.closeIfOpen(CommitTimingPhase.CoordinatorEnter, interrupted = true)
            // 失败与取消路径同样出汇总：测量失败不被包装成业务失败，原异常原样重抛。
            logCommitTimingSummary(
                timing,
                context,
                if (error is CancellationException) {
                    CommitAttemptOutcome.Cancelled
                } else {
                    CommitAttemptOutcome.Failed
                },
                errorKind = error::class.simpleName,
            )
            throw error
        }
        timing.closeIfOpen(CommitTimingPhase.CoordinatorEnter)
        logCommitTimingSummary(
            timing,
            context,
            when {
                committed -> CommitAttemptOutcome.Completed
                callbackEntered -> CommitAttemptOutcome.RejectedSession
                else -> CommitAttemptOutcome.RejectedGeneration
            },
            errorKind = null,
        )
        return committed
    }

    /**
     * 一条提交尝试的分段耗时汇总（CT.1，ADR-0075）。**每次 `commitRefresh` 恰好一条**，
     * 成功、拒绝、失败、取消都发；不按 outcome 分叉补发，也不与别的记录配对。
     *
     * 发出位置在业务锁与协调器临界区**退出之后**：不在事务内逐段发日志，不增加挂起点、不新起协程。
     * 总耗时终点已在 `timing.snapshot()` 里固定，本方法的格式化与 [AppLogger.log] 都在它之后。
     *
     * 这里不写 [LogContext.EXTRA_REFRESH_STATUS] / [EXTRA_CACHE_RESULT] / [EXTRA_CACHE_COMMIT]：
     * 三者都会驱动日志查看器的状态（刷新终态、缓存标签、提交拒绝），耗时记录复用它会把
     * 「测到了什么」混进「业务结果是什么」。
     *
     * 观测基础设施自身失败时**允许没有这一条**（不递归重试、不覆盖业务结果、不补发），
     * 故「每次尝试恰好一条」只在 logger 正常时成立。
     */
    private fun logCommitTimingSummary(
        timing: CacheCommitTiming,
        context: CacheRefreshContext,
        outcome: CommitAttemptOutcome,
        errorKind: String?,
    ) {
        val snapshot = try {
            timing.snapshot(outcome, errorKind)
        } catch (_: Throwable) {
            // 快照自身出错：没有可信数据可发，但也绝不能让测量把业务结果带偏。
            return
        }
        try {
            logger?.log(
                LogLevel.Verbose,
                tag = cacheLogTag,
                message = when (AppLanguageSettings.lockedDisplayLanguage) {
                    AppDisplayLanguage.SimplifiedChinese ->
                        "缓存提交阶段耗时：${context.kind.name} ${outcome.logValue}（${context.intent.name}），共 ${snapshot.totalMs}ms"
                    else ->
                        "Cache commit phase timing: ${context.kind.name} ${outcome.logValue} (${context.intent.name}), ${snapshot.totalMs}ms total"
                },
                context = LogContext(
                    // operation 留空：耗时记录不引入新的操作身份，与同 trace 内既有业务操作节点共处。
                    domain = LogDomain.Library,
                    operation = null,
                    extras = buildMap {
                        put(
                            LogContext.EXTRA_CACHE_IDENTITY,
                            CacheIdentity(
                                context.snapshot.scope.serverId.value,
                                context.snapshot.scope.userId.value,
                                context.kind.name,
                                context.cacheKey,
                            ).stableLogId(),
                        )
                        put(LogContext.EXTRA_CACHE_KIND, context.kind.name)
                        put(LogContext.EXTRA_CACHE_INTENT, context.intent.name)
                        putAll(snapshot.toExtras())
                    },
                ),
            )
        } catch (_: Throwable) {
            // logger 自身抛异常：不递归用同一个 logger 重试、不覆盖业务结果或原异常。
        }
    }

    /**
     * 创建一次业务写锁尝试的观测记录（CT.4，ADR-0075）。返回 `null` 表示**观测不可用**（标识生成或
     * 建记录步骤失败）：业务照常执行，只是没有这条记录——不伪造、不降级成别的形状、不补发。
     */
    private fun beginCacheWriteLockAttempt(
        operation: CacheWriteLockOperation,
        path: CommitWritePath? = null,
    ): CacheWriteLockAttempt? {
        var attempt: CacheWriteLockAttempt? = null
        return if (
            runParticipationObservation {
                attempt = CacheWriteLockAttempt.begin(
                    nanoTime = monotonicClock,
                    lockId = cacheWriteLockId,
                    operation = operation,
                    path = path,
                )
            }
        ) {
            attempt
        } else {
            null
        }
    }

    /**
     * 每一步观测都走观测保护块（CT.1b.1 §3 的既有约定）：某一步失败时**作废整条记录**，不让它带着
     * 缺失步骤冒充正常样本。业务控制流与异常传播一个字节都不受影响。
     */
    private inline fun observeWriteLock(attempt: CacheWriteLockAttempt, action: (CacheWriteLockAttempt) -> Unit) {
        if (!runParticipationObservation { action(attempt) }) attempt.abandon()
    }

    /**
     * 取锁 + 执行原锁内业务块 + 解锁，并在三处采集边界（CT.4）。**本方法不发日志**：发送由调用方在
     * 解锁之后、且在它选定的位置（`commit_refresh` 是协调器回调之外）调用 [emitCacheWriteLockAttempt]。
     *
     * 除观测外与原 `cacheWriteMutex.withLock { body() }` **严格等价**：同一个锁对象、同一段临界区、
     * 不移动 SQL / 事务 / 会话检查 / 返回点，不新增挂起点；记录为 `null` 时退化成原来的调用。
     *
     * 原异常原样重抛同一个对象：观测步骤失败只作废记录，不替换、不包装、不吞掉业务异常。
     */
    private suspend fun <T> runObservedCacheWriteLock(
        attempt: CacheWriteLockAttempt?,
        body: suspend () -> T,
    ): T {
        if (attempt == null) return cacheWriteMutex.withLock { body() }
        observeWriteLock(attempt) { it.waitStart() }
        val value = try {
            cacheWriteMutex.withLock {
                observeWriteLock(attempt) { it.bodyEnter() }
                var completed = false
                try {
                    body().also { completed = true }
                } finally {
                    observeWriteLock(attempt) { it.bodyExit(completed) }
                }
            }
        } catch (error: Throwable) {
            observeWriteLock(attempt) { it.callEnd(CacheWriteLockOutcome.of(error), error::class.simpleName) }
            throw error
        }
        observeWriteLock(attempt) { it.callEnd(CacheWriteLockOutcome.Returned, null) }
        return value
    }

    /**
     * 构建并发送一条业务写锁记录（CT.4）。**必须在解锁之后调用**：本方法只做快照与日志发送，
     * 不接触锁、不接触协调器、不取时、不重试。
     *
     * 观测基础设施自身失败（快照或 logger 抛异常、记录已被作废）时**允许没有这一条**，故
     * 「每次锁尝试恰好一条」只在 logger 存在且观测链正常时成立。
     */
    private fun emitCacheWriteLockAttempt(attempt: CacheWriteLockAttempt?) {
        val active = attempt ?: return
        if (active.isAbandoned) return
        var snapshot: CacheWriteLockSnapshot? = null
        runParticipationObservation { snapshot = active.snapshot() }
        logCacheWriteLockAttempt(snapshot ?: return)
    }

    /**
     * 一条业务写锁记录（CT.4，ADR-0075）。成功、失败、取消都发；不按 outcome 分叉补发，也不与
     * 别的记录配对。发出位置由调用方保证在解锁之后（见 [emitCacheWriteLockAttempt]）。
     *
     * 这里不写 [LogContext.EXTRA_REFRESH_STATUS] / [EXTRA_CACHE_RESULT] / [EXTRA_CACHE_COMMIT] /
     * [EXTRA_CACHE_COMMIT_REJECTION]：四者都会驱动日志查看器的状态，本记录复用它们会把
     * 「测到了什么」混进「业务结果是什么」。
     */
    private fun logCacheWriteLockAttempt(snapshot: CacheWriteLockSnapshot) {
        // 时间不可得时显式说明，不显示 0ms——0 是一个真的测到的零耗时。
        fun millis(interval: CacheWriteLockInterval): String? =
            snapshot.nanosOf(interval)?.let { "${it / 1_000_000L}ms" }
        val waited = millis(CacheWriteLockInterval.Wait)
        val inLock = millis(CacheWriteLockInterval.Body)
        val attempt = millis(CacheWriteLockInterval.Total)
        try {
            logger?.log(
                LogLevel.Verbose,
                tag = cacheLogTag,
                message = when (AppLanguageSettings.lockedDisplayLanguage) {
                    AppDisplayLanguage.SimplifiedChinese -> if (snapshot.entered) {
                        "缓存业务写锁：${snapshot.operation.logValue}，等待 ${waited ?: "不可得"}，锁内 ${inLock ?: "不可得"}"
                    } else {
                        // 未进入锁内时不存在「获取锁前区间」的终点：只报整次尝试（等待到取消/失败）。
                        "缓存业务写锁：${snapshot.operation.logValue}（未进入锁内），本次尝试 ${attempt ?: "不可得"}"
                    }
                    else -> if (snapshot.entered) {
                        "Cache write lock: ${snapshot.operation.logValue}, waited ${waited ?: "unavailable"}, " +
                            "in lock ${inLock ?: "unavailable"}"
                    } else {
                        "Cache write lock: ${snapshot.operation.logValue} (lock not entered), " +
                            "attempt ${attempt ?: "unavailable"}"
                    }
                },
                context = LogContext(
                    // operation 留空：耗时记录不引入新的操作身份，与同 trace 内既有业务操作节点共处。
                    domain = LogDomain.Library,
                    operation = null,
                    extras = snapshot.toExtras(),
                ),
            )
        } catch (_: Throwable) {
            // extras 构造或 logger 自身抛异常：不递归用同一 logger 重试、不覆盖业务结果或原异常。
        }
    }

    /**
     * 把一次 `cache.transaction` 包成被测事务区间（第二层），并在嵌套调用时只累计子阶段。
     *
     * - `timing == null`（不属于本次提交尝试的调用，如 materializer 旁路）时退化为插桩前的
     *   `cache.transaction { block() }`，行为完全一致。
     * - 只有最外层调用记 `tx_enter` / `tx_body` / `tx_exit`；内层（membership 的条目写入）不记第二层，
     *   其内部测得的第三、四层归入外层事务体。
     * - **不改事务层级、锁范围、调度与取消行为**：`cache.transaction` 仍在这里被调用一次，
     *   线程与嵌套关系不变；包裹只增加取时与收尾。
     */
    private fun timingTransaction(timing: CacheCommitTiming?, block: () -> Unit) {
        if (timing == null) {
            cache.transaction { block() }
            return
        }
        val ownsLayer = timing.beginTransactionEnter()
        var bodyEntered = false
        var bodyCompleted = false
        try {
            cache.transaction {
                bodyEntered = true
                timing.enterTransactionBody(ownsLayer)
                try {
                    block()
                    bodyCompleted = true
                } finally {
                    timing.leaveTransactionBody(bodyCompleted)
                    // 在 lambda 内部开 tx_exit，才能覆盖「退出到 transaction 返回」这一段。
                    timing.openTransactionExit(ownsLayer)
                }
            }
            timing.closeTransactionExit(ownsLayer, interrupted = false)
        } catch (error: Throwable) {
            if (bodyEntered) {
                timing.closeTransactionExit(ownsLayer, interrupted = true)
            } else {
                // 事务进入失败（连接取得、前置检查或 BEGIN 抛错）：lambda 从未执行，
                // 于是 tx_body / tx_exit 都不该有值，而 tx_enter 已进入并失败，必须就此收口。
                timing.abandonTransactionEnter(ownsLayer)
            }
            throw error
        }
    }

    private suspend fun <T> commitOrReject(
        context: CacheRefreshContext,
        path: CommitWritePath,
        value: T,
        write: suspend (CacheCommitTiming) -> Unit,
    ): DomainResult<T> = if (commitRefresh(context, path, write)) {
        DomainResult.Success(value)
    } else {
        DomainResult.Failure(
            DomainError.ExternalFailure(
                "Cache refresh result was superseded before commit.",
            ),
        )
    }

    // --- Cache write + network refresh ---

    private suspend fun refreshLibraries(query: LibraryQuery, context: CacheRefreshContext): DomainResult<List<LibrarySummary>> {
        return when (val result = datasource.libraries(context.snapshot.session, query)) {
            is DatasourceResult.Success -> {
                val responseReceivedAtEpochMs = clock()
                commitOrReject(context, CommitWritePath.Libraries, result.value) { timing ->
                    writeCachedLibraries(
                        context.snapshot.scope,
                        context.cacheKey,
                        result.value,
                        responseReceivedAtEpochMs,
                        timing,
                    )
                }
            }
            is DatasourceResult.Failure -> DomainResult.Failure(result.error.toDomainError())
        }
    }

    private suspend fun refreshBrowse(query: MediaQuery, context: CacheRefreshContext): DomainResult<List<MediaItem>> {
        return when (val result = datasource.browse(context.snapshot.session, query)) {
            is DatasourceResult.Success -> {
                val responseReceivedAtEpochMs = clock()
                commitOrReject(context, CommitWritePath.Items, result.value.items) { timing ->
                    writeCachedItems(
                        context.snapshot.scope,
                        context.cacheKey,
                        result.value.items,
                        ItemCacheSource.Browse,
                        responseReceivedAtEpochMs,
                        timing = timing,
                    )
                }
            }
            is DatasourceResult.Failure -> DomainResult.Failure(result.error.toDomainError())
        }
    }

    private suspend fun refreshWatchHistory(query: MediaQuery, context: CacheRefreshContext): DomainResult<List<MediaItem>> {
        return when (val result = datasource.watchHistory(context.snapshot.session, query)) {
            is DatasourceResult.Success -> {
                val responseReceivedAtEpochMs = clock()
                commitOrReject(context, CommitWritePath.Items, result.value.items) { timing ->
                    writeCachedItems(
                        context.snapshot.scope,
                        context.cacheKey,
                        result.value.items,
                        ItemCacheSource.WatchHistory,
                        responseReceivedAtEpochMs,
                        timing = timing,
                    )
                }
            }
            is DatasourceResult.Failure -> DomainResult.Failure(result.error.toDomainError())
        }
    }

    /**
     * 收藏列表回源（ADR-0054）。只在媒体路径被调用（演员路径不进这里，见 [favorites]），
     * 故这里把 [SearchResult] 拆回 [MediaItem] 是安全的：拆不出来的元素说明 datasource 在媒体路径上
     * 返回了非媒体条目，那是协议违背而不是可容忍的空缺，直接失败而不是静默丢弃（AGENTS.md 错误处理原则）。
     */
    private suspend fun refreshFavorites(query: MediaQuery, context: CacheRefreshContext): DomainResult<List<MediaItem>> {
        return when (val result = datasource.favorites(context.snapshot.session, query)) {
            is DatasourceResult.Success -> {
                val items = result.value.items.map { searchResult ->
                    (searchResult as? SearchResult.Media)?.item
                        ?: return DomainResult.Failure(
                            DomainError.ExternalFailure(
                                "Favorites media path returned a non-media result.",
                                searchResult::class.simpleName,
                            ),
                        )
                }
                val responseReceivedAtEpochMs = clock()
                commitOrReject(context, CommitWritePath.Items, items) { timing ->
                    writeCachedItems(
                        context.snapshot.scope,
                        context.cacheKey,
                        items,
                        ItemCacheSource.Favorites,
                        responseReceivedAtEpochMs,
                        timing = timing,
                    )
                }
            }
            is DatasourceResult.Failure -> DomainResult.Failure(result.error.toDomainError())
        }
    }

    /**
     * Synchronizes the local membership projection (P5p.2, ADR-0069 §4.10). Network work happens
     * before the commit; the member replacement, reconciliation and server Date watermark are
     * committed through the same commitOrReject/commitRefresh transaction boundary used by
     * ordinary cache refreshes.
     *
     * 唯一路径，无首次/增量分叉：每台服务器每次同步只拉 Resume 与收藏两份**完整清单**
     * （各自分页）+ 剧集 `Ids=` 批量补齐——零库枚举、零 MinDate 增量、零逐条 Ancestors
     * （旧形态的真机代价见 ADR-0069 §4.10 Problem）。
     */
    internal suspend fun synchronizeLibraryMembership(
        serverId: ServerId,
    ): DomainResult<Unit> = withStorageErrorMapping {
        val membershipGeneration = sqlCacheLifecycle.membershipGeneration
        val session = readSession(serverId) ?: return@withStorageErrorMapping unauthorized(serverId)
        val snapshot = SessionSnapshot(
            session = session,
            scope = CacheScope(serverId, session.user.id),
            fingerprint = session.fingerprint(),
        )
        val store = MediaMembershipStore(cache)
        val lists = when (val result = pullActivityLists(session)) {
            is DomainResult.Success -> result.value
            is DomainResult.Failure -> return@withStorageErrorMapping result
        }
        val hydrated = when (val result = hydrateMembershipEpisodes(snapshot, lists.items)) {
            is DomainResult.Success -> result.value
            is DomainResult.Failure -> return@withStorageErrorMapping result
        }
        val userKey = lists.cacheKey + ":user"
        val committed = commitMembershipRefresh(snapshot, userKey) { timing ->
            // 这条外层事务是本次尝试拥有的最外层事务，故它是第二层记录的归属者；里面那次
            // writeCachedItems 的事务与之嵌套，只贡献第三、四层，不另记一条第二层。
            timingTransaction(timing) {
                hydrated.details.forEach { prepared ->
                    writeCachedDetailRows(snapshot.scope, prepared.detail.ref, prepared.detail,
                        prepared.payload, prepared.receivedAtEpochMs)
                }
                writeCachedItems(snapshot.scope, userKey, hydrated.items, ItemCacheSource.Browse,
                    lists.receivedAtEpochMs, replaceSnapshot = false, timing = timing)
                // 对账必须先于成员替换：范围是「本次同步前的成员集」，含被本次清单移出的
                // 条目（别的设备取消收藏/看完移出续播 ⇒ committed 清零，这是移除型变更唯一
                // 的带回通道）。清单内条目的行刚以 receivedAt 写入，被 cached_at 守卫排除。
                store.reconcileCommittedState(
                    scope = snapshot.scope,
                    favoriteIds = lists.favoriteIds,
                    resumableIds = lists.resumableIds,
                    responseReceivedAtEpochMs = lists.receivedAtEpochMs,
                )
                // 完整清单 ⇒ 替换是正确语义：清单外的远端成员退休；local_intent=1 的本机声明
                // 保留、被清单观察到时释放（P5o.4）。双轴水位同取清单 serverDate（含 -1s 重叠）。
                store.replaceMembersAndWatermark(
                    serverId, session.user.id,
                    members = hydrated.items.map { it.ref.mediaId },
                    // P7.5：双轴水位合并为单值（serverDate−1s，含 RFC 9110 一秒精度的 -1s
                    // 重叠边界）——值零生产读点，唯一作用是「非空 = 投影就绪」。
                    watermark = MediaSyncWatermark(lists.serverDate.toSyncWatermark()),
                    lastRefreshEpochMs = clock(),
                )
            }
        }
        if (committed is DomainResult.Success) markMembershipProjectionInitialized(snapshot.scope, membershipGeneration)
        committed
    }

    /**
     * 拉取 Resume 与收藏两份**完整清单**（P5p.2，ADR-0069 §4.10；原 `fetchInitialUserMembership`
     * 去掉 initial 语义后的唯一同步取数路径）。两次 [fetchMembershipItems] 均不带任何
     * MinDate 参数。两份 id 集分别保留——对账用：收藏清单 = 服务器认定的收藏全集，
     * Resume 清单 = 服务器认定的续播全集；items 按 ref 去重合并。
     */
    private suspend fun pullActivityLists(session: DatasourceAuthSession): DomainResult<ActivityLists> {
        val types = setOf(MediaType.Movie, MediaType.Series, MediaType.Episode)
        val resume = when (val result = fetchMembershipItems(session, types, request = { datasource.watchHistory(session, it) })) {
            is DomainResult.Success -> result.value
            is DomainResult.Failure -> return result
        }
        val favorites = when (val result = fetchMembershipItems(session, types, request = { query ->
            when (val result = datasource.favorites(session, query)) {
                is DatasourceResult.Failure -> result
                is DatasourceResult.Success -> if (result.value.items.any { it !is SearchResult.Media }) {
                    DatasourceResult.Failure(DatasourceError.ResponseFailure(membershipFailureText(MembershipFailure.ActivityType)))
                } else {
                    DatasourceResult.Success(PagedResult(result.value.items.map { (it as SearchResult.Media).item },
                        totalRecordCount = result.value.totalRecordCount), serverDate = result.serverDate)
                }
            }
        })) {
            is DomainResult.Success -> result.value
            is DomainResult.Failure -> return result
        }
        // 两份都是完整清单：serverDate 取最早（任一清单拉取期间发生的变更必须落在下次同步内），
        // receivedAt 取最晚（对账守卫的「响应到达时刻」不得早于任一清单的实际到达）。
        return DomainResult.Success(
            ActivityLists(
                cacheKey = resume.cacheKey,
                items = (resume.items + favorites.items).associateBy { it.ref }.values.toList(),
                favoriteIds = favorites.items.map { it.ref.mediaId }.toSet(),
                resumableIds = resume.items.map { it.ref.mediaId }.toSet(),
                serverDate = minOf(resume.serverDate, favorites.serverDate),
                receivedAtEpochMs = maxOf(resume.receivedAtEpochMs, favorites.receivedAtEpochMs),
            ),
        )
    }

    private suspend fun hydrateMembershipEpisodes(
        snapshot: SessionSnapshot,
        items: List<MediaItem>,
    ): DomainResult<MembershipHydration> {
        val scope = snapshot.scope
        if (items.any { it.ref.serverId != scope.serverId }) return membershipProtocolFailure(MembershipFailure.ForeignRef)
        val episodes = items.filter { it.type == MediaType.Episode }
        val existing = episodes.associate { it.ref to readCachedDetail(scope, it.ref) }
        val missing = episodes.filter { existing[it.ref] !is CacheRead.Hit }.map { it.ref }.distinct()
        val detailWrites = mutableListOf<MembershipDetailWrite>()
        val episodeDetails = mutableMapOf<MediaRef, MediaDetail>()
        existing.forEach { (ref, read) -> if (read is CacheRead.Hit) episodeDetails[ref] = read.value }
        if (missing.isNotEmpty()) {
            val result = when (val result = datasource.details(snapshot.session, missing)) {
                is DatasourceResult.Success -> result.value
                is DatasourceResult.Failure -> return DomainResult.Failure(result.error.toDomainError())
            }
            val receivedAt = clock()
            if (result.size != missing.size || result.map { it.ref }.toSet() != missing.toSet() ||
                result.any { it.type != MediaType.Episode }) {
                return membershipProtocolFailure(MembershipFailure.Details)
            }
            result.forEach { detail ->
                episodeDetails[detail.ref] = detail
                detailWrites += MembershipDetailWrite(detail, json.encodeToString(detail.toPayload()), receivedAt)
            }
        }
        // P5p.2（ADR-0069 §4.10）：归属解析整体删除——成员表无库维度，摘要/详情的 libraryId
        // 保持响应原值；本函数只补齐 Episode 的 seriesRef（缺上下文仍按 §4.4 判 Series 失败）。
        val normalized = items.map { item ->
            if (item.type == MediaType.Episode) {
                val series = item.seriesRef ?: episodeDetails[item.ref]?.seriesId?.let { MediaRef(scope.serverId, it) }
                    ?: return membershipProtocolFailure(MembershipFailure.Series)
                if (series.serverId != scope.serverId) return membershipProtocolFailure(MembershipFailure.ForeignRef)
                item.copy(seriesRef = series)
            } else item
        }
        normalized.filter { it.type == MediaType.Episode }.groupBy { requireNotNull(it.seriesRef) }.forEach { (seriesRef, changed) ->
            val requiredIds = changed.map { it.ref.mediaId }.toSet()
            val cached = readCachedDetail(scope, seriesRef)
            if (cached !is CacheRead.Hit || !cached.value.coversMembershipEpisodes(requiredIds)) {
                val detail = when (val result = datasource.details(snapshot.session, seriesRef)) {
                    is DatasourceResult.Success -> result.value
                    is DatasourceResult.Failure -> return DomainResult.Failure(result.error.toDomainError())
                }
                if (detail.ref != seriesRef || !detail.coversMembershipEpisodes(requiredIds)) {
                    return membershipProtocolFailure(MembershipFailure.Series)
                }
                detailWrites += MembershipDetailWrite(detail, json.encodeToString(detail.toPayload()), clock())
            }
        }
        return DomainResult.Success(MembershipHydration(normalized, detailWrites))
    }

    private fun MediaDetail.coversMembershipEpisodes(requiredIds: Set<MediaId>): Boolean =
        type == MediaType.Series && episodes.map { it.id }.toSet().containsAll(requiredIds) &&
            episodes.map { it.id }.distinct().size == episodes.size && seasons.all { season ->
                season.episodeCount == null || season.seasonNumber == null ||
                    episodes.count { it.seasonNumber == season.seasonNumber } == season.episodeCount
            }

    private fun membershipProtocolFailure(reason: MembershipFailure): DomainResult.Failure =
        DomainResult.Failure(DomainError.ResponseFailure(membershipFailureText(reason)))

    private fun membershipFailureText(reason: MembershipFailure): String = when (AppLanguageSettings.lockedDisplayLanguage) {
            AppDisplayLanguage.SimplifiedChinese -> when (reason) {
                MembershipFailure.ActivityType -> "用户活动同步返回了非媒体条目。"
                MembershipFailure.ForeignRef -> "成员同步返回了不属于当前服务器的媒体引用。"
                MembershipFailure.Details -> "集详情补取未完整返回所请求的媒体引用。"
                MembershipFailure.Series -> "集详情补取缺少完整且匹配的所属剧集上下文。"
            }
            // Follow the existing data-layer strings convention while display language is locked.
            else -> when (reason) {
                MembershipFailure.ActivityType -> "User activity synchronization returned a non-media item."
                MembershipFailure.ForeignRef -> "Membership synchronization returned a media reference from another server."
                MembershipFailure.Details -> "Episode detail hydration did not return the complete requested reference set."
                MembershipFailure.Series -> "Episode hydration is missing complete matching series context."
            }
        }

    /**
     * Production session lifecycle hook. The work is launched in the repository refresh scope so
     * login/session restore is not made to wait for a potentially paged membership enumeration.
     * Reads decide readiness from the persisted scope watermark, so this hook remains correct after
     * process restart and cannot enable one server/user from another scope.
     */
    internal fun onSessionUpdated(serverId: ServerId) {
        refreshScope.launch(start = CoroutineStart.UNDISPATCHED) {
            // 整段同步标为「后台同步」来源并建立单一 trace：开始 → 两次取数（各含 HTTP）→ 引用清理 →
            // 协调 → 成功/失败聚为一个操作节点。此前整条路径既无 trace 也无来源，实测一次同步在查看器里
            // 散成 6 个以上互不相干的顶层条目（其中「获取继续观看」「获取收藏列表」还是两个无归属的孤儿
            // 节点），用户什么都不做、光启动 app 就会看到它们占去顶层列表两成。
            // 嵌套顺序沿用队列补发（PendingOperationSynchronizer）的裁定：来源在外、trace 在内——来源是
            // 整段同步的属性，trace 是段内单次同步的追踪单元。
            // UNDISPATCHED 的同步起步不受影响：两个包裹都是 withContext 加非拦截器元素，在 UNDISPATCHED
            // 启动的协程里走 undispatched 路径、不产生派发；该语义由 membershipSyncStillStartsUndispatched 钉住。
            withPageScope(LogEntry.PAGE_SCOPE_SYNC) {
                withNewTrace {
                    logMembershipSyncStarted(serverId)
                    val result = synchronizeLibraryMembership(serverId)
                    when (result) {
                        is DomainResult.Success -> logMembershipSyncFinished(serverId, result = true)
                        is DomainResult.Failure -> logMembershipSyncFinished(
                            serverId,
                            result = false,
                            errorKind = result.error::class.simpleName ?: "Unknown",
                            // error_kind 只给类名；附上 DomainError 原文（含 StorageFailure 的 cause）才能定位存储失败来源。
                            errorDetail = result.error.toString(),
                        )
                    }
                }
            }
        }
    }

    private fun logMembershipSyncStarted(serverId: ServerId) {
        logger?.log(
            LogLevel.Debug,
            tag = cacheLogTag,
            message = membershipSyncMessage("开始", serverId),
            context = membershipSyncContext(LogContext.MEMBERSHIP_SYNC_STARTED),
        )
    }

    private fun logMembershipSyncFinished(
        serverId: ServerId,
        result: Boolean,
        errorKind: String? = null,
        errorDetail: String? = null,
    ) {
        val status = if (result) LogContext.MEMBERSHIP_SYNC_SUCCEEDED else LogContext.MEMBERSHIP_SYNC_FAILED
        logger?.log(
            if (result) LogLevel.Debug else LogLevel.Warning,
            tag = cacheLogTag,
            message = membershipSyncMessage(if (result) "成功" else "失败", serverId),
            context = membershipSyncContext(status, errorKind, errorDetail),
        )
    }

    private fun membershipSyncContext(status: String, errorKind: String? = null, errorDetail: String? = null) = LogContext(
        domain = LogDomain.Library,
        operation = membershipSyncOperation,
        extras = buildMap {
            put(LogContext.EXTRA_CACHE_RESULT, LogContext.CACHE_RESULT_MISS)
            put(LogContext.EXTRA_MEMBERSHIP_SYNC_STATUS, status)
            errorKind?.let { put(LogContext.EXTRA_MEMBERSHIP_SYNC_ERROR_KIND, it) }
            errorDetail?.let { put(LogContext.EXTRA_MEMBERSHIP_SYNC_ERROR_DETAIL, it) }
        },
    )

    private fun membershipSyncMessage(status: String, serverId: ServerId): String =
        when (AppLanguageSettings.lockedDisplayLanguage) {
            AppDisplayLanguage.SimplifiedChinese -> "成员投影同步$status"
            else -> "Membership projection sync $status"
        }

    private suspend fun isMembershipProjectionInitialized(scope: CacheScope): Boolean {
        initializedMembershipScopes
            ?.takeIf { it.generation === sqlCacheLifecycle.membershipGeneration }
            ?.let { return scope in it.scopes }
        // Koin construction must remain SQL-free. Load once per lifecycle generation on demand, within
        // the existing suspend/Flow error boundary; later list reads keep their fixed SQL cost.
        return withContext(storageContext) {
            membershipStateMutex.withLock {
                val generation = sqlCacheLifecycle.membershipGeneration
                val memo = initializedMembershipScopes?.takeIf { it.generation === generation }
                    ?: MembershipScopes(
                        generation,
                        cache.cachedMediaSyncWatermarkQueries.selectInitializedScopes().executeAsList()
                            .map { CacheScope(ServerId(it.server_id), UserId(it.user_id)) }
                            .toSet(),
                    ).also { initializedMembershipScopes = it }
                scope in memo.scopes
            }
        }
    }

    private suspend fun markMembershipProjectionInitialized(scope: CacheScope, generation: Any) {
        // Volatile alone does not make set + scope atomic. Use the same lock as initial loading
        // so concurrent servers cannot lose each other's publication or race a stale initial read.
        val readable = membershipStateMutex.withLock {
            // An unloaded memo stays unloaded: the committed row will be read on first demand.
            initializedMembershipScopes?.let { memo ->
                initializedMembershipScopes = if (
                    generation === sqlCacheLifecycle.membershipGeneration && memo.generation === generation
                ) {
                    memo.copy(scopes = memo.scopes + scope)
                } else {
                    // A clear crossed this sync. Read committed state on next demand instead of
                    // publishing a scope from an older generation into a newly loaded memo.
                    null
                }
            }
            generation === sqlCacheLifecycle.membershipGeneration
        }
        // ADR-0069 §4.7：让已存活的列表订阅重选 SQL 上游。**这一行必须严格排在上面临界区之后**：
        // 就绪信号只是重选触发器，分支仍由 isMembershipProjectionInitialized 读取的状态决定，
        // 所以早发一格（memo 尚未写入就发信号）会让重选时仍读到旧备忘录 ⇒ 又选回 legacy 分支，
        // 而此后再没有第二个信号会到来 ⇒ 该订阅永久绑死 legacy，即本节要修的缺陷原样复现。
        // 仅在代际未被清除穿插时发布，判据与上面的备忘录发布一致。
        if (readable) sqlCacheLifecycle.publishMembershipReady(scope)
    }

    private suspend fun fetchMembershipItems(
        session: DatasourceAuthSession,
        mediaTypes: Set<MediaType>,
        request: suspend (MediaQuery) -> DatasourceResult<PagedResult<MediaItem>>,
    ): DomainResult<MembershipFetch> {
        val items = mutableListOf<MediaItem>()
        var offset = 0
        var totalRecordCount: Int? = null
        var serverDate: Instant? = null
        while (true) {
            val query = MediaQuery(
                serverId = session.serverId,
                recursive = true,
                mediaTypes = mediaTypes,
                page = PageRequest(offset = offset),
                enableTotalRecordCount = true,
            )
            when (val result = request(query)) {
                is DatasourceResult.Failure -> return DomainResult.Failure(result.error.toDomainError())
                is DatasourceResult.Success -> {
                    items += result.value.items
                    totalRecordCount = result.value.totalRecordCount ?: totalRecordCount
                    val date = result.serverDate ?: return DomainResult.Failure(
                        DomainError.ResponseFailure("Membership response did not include HTTP Date."),
                    )
                    serverDate = serverDate?.let { minOf(it, date) } ?: date
                    if (result.value.items.isEmpty()) {
                        if (totalRecordCount != null && items.size < totalRecordCount!!) {
                            return DomainResult.Failure(
                                DomainError.ResponseFailure("Membership page ended before TotalRecordCount was reached."),
                            )
                        }
                        break
                    }
                    if (totalRecordCount != null && items.size >= totalRecordCount!!) break
                    offset += result.value.items.size
                }
            }
        }
        return serverDate?.let { date ->
            DomainResult.Success(
                MembershipFetch(
                    cacheKey = "membership:${session.serverId.value}:${session.user.id.value}",
                    items = items,
                    serverDate = date,
                    receivedAtEpochMs = clock(),
                ),
            )
        } ?: DomainResult.Failure(
            DomainError.ResponseFailure("Membership response did not include HTTP Date."),
        )
    }

    private suspend fun commitMembershipRefresh(
        snapshot: SessionSnapshot,
        cacheKey: String,
        write: suspend (CacheCommitTiming) -> Unit,
    ): DomainResult<Unit> {
        val identity = CacheIdentity(
            serverId = snapshot.scope.serverId.value,
            userId = snapshot.scope.userId.value,
            kind = CachedContentKind.Browse.name,
            cacheKey = cacheKey,
        )
        return measuredExecute(CacheParticipationSite.Membership, identity, CacheRefreshIntent.ForceRefresh) { commitIfCurrent, participation ->
            commitOrReject(
                context = CacheRefreshContext(
                    snapshot = snapshot,
                    cacheKey = cacheKey,
                    commitIfCurrent = commitIfCurrent,
                    kind = CachedContentKind.Browse,
                    intent = CacheRefreshIntent.ForceRefresh,
                    participationTiming = participation,
                ),
                value = Unit,
                path = CommitWritePath.Membership,
                write = write,
            )
        }
    }

    private suspend fun refreshGenres(query: GenreQuery, context: CacheRefreshContext): DomainResult<List<Genre>> {
        return when (val result = datasource.genres(context.snapshot.session, query)) {
            is DatasourceResult.Success -> {
                commitOrReject(context, CommitWritePath.Genres, result.value) { timing ->
                    writeCachedGenres(context.snapshot.scope, query.libraryId, context.cacheKey, result.value, timing)
                }
            }
            is DatasourceResult.Failure -> DomainResult.Failure(result.error.toDomainError())
        }
    }

    private fun writeCachedLibraries(
        scope: CacheScope,
        cacheKey: String,
        libraries: List<LibrarySummary>,
        responseReceivedAtEpochMs: Long = clock(),
        timing: CacheCommitTiming? = null,
    ) {
        val now = responseReceivedAtEpochMs
        timing?.recordSize(LogContext.CACHE_TIMING_LIBRARIES_SIZE, libraries.size)
        timingTransaction(timing) {
            cache.cachedMediaImageQueries.deleteBySourceKey(
                scope.serverId.value, scope.userId.value, CachedImageOwnerKind.Library.name, cacheKey,
            )
            val libraryIds = libraries.map { it.id.value }
            cache.cachedLibraryQueries.deleteByCacheKey(cacheKey, scope.serverId.value, scope.userId.value)
            libraries.forEach { lib ->
                cache.cachedLibraryQueries.insertOrReplace(
                    cache_key = cacheKey,
                    server_id = scope.serverId.value,
                    user_id = scope.userId.value,
                    library_id = lib.id.value,
                    name = lib.name,
                    supported_types = lib.supportedTypes.joinToString(",") { it.name },
                    cached_at_epoch_ms = now,
                )
                lib.images.forEach { image ->
                    cache.cachedMediaImageQueries.insertOrReplace(
                        server_id = scope.serverId.value,
                        user_id = scope.userId.value,
                        owner_kind = CachedImageOwnerKind.Library.name,
                        owner_id = lib.id.value,
                        source_key = cacheKey,
                        source_kind = CachedImageSourceKind.Libraries.name,
                        url = image.url,
                        full_size_url = image.fullSizeUrl,
                        kind = image.kind.name,
                        cached_at_epoch_ms = now,
                    )
                }
            }
            deleteUnreferencedImages(scope)
            cache.cacheMetadataQueries.upsert(
                cache_key = cacheKey,
                server_id = scope.serverId.value,
                user_id = scope.userId.value,
                family_key = cacheFamilyKey(cacheKey),
                last_refresh_epoch_ms = now,
            )
            retireOlderQueryVersions(scope, cacheKey)
        }
    }

    /**
     * P5p.5b（ADR-0069 §4.5 v1.34）：本地无独立摘要但已缓存其所属剧集详情时，从详情 blob
     * 派生该集的摘要行。这是服务器给过的数据（剧集详情响应里的集清单），不是伪造；派生走
     * 既有 [writeCachedItems] 路径（item + contribution + image 三表一致，`readMediaSummary`
     * 可读回非 Corrupt）。收藏值不在 EpisodePayload（详情 blob 的集清单不携带）——取既有
     * committed 行，派生不得回滚已确认用户态；无既有行时为 false（服务器未确认，由 pending
     * 覆盖层给出有效值）。找不到可派生详情时返回 false（调用方保持 MissingSummary）。
     *
     * 由 `PendingOperationStore.enqueue` 在其事务内调用（经 `episodeSummaryMaterializer`
     * 注册）；扫描代价 = 该 scope 已缓存详情数（P5k 之前 `cachedSeriesLibraryId` 同款
     * `selectByScope` 扫描，代价已接受过）。source 取 Browse（详情派生的最近似值；图片
     * canonical 选择偏好非 WatchHistory 来源）。
     */
    internal fun materializeEpisodeSummaryFromCachedSeries(scope: CacheScope, mediaId: MediaId): Boolean {
        cache.cachedMediaDetailQueries
            .selectByScope(scope.serverId.value, scope.userId.value)
            .executeAsList()
            .forEach { row ->
                if (row.payload_version != CachedMediaDetailPayload.VERSION) return@forEach
                val payload = try {
                    json.decodeFromString<CachedMediaDetailPayload>(row.payload)
                } catch (_: SerializationException) {
                    return@forEach
                } catch (_: IllegalArgumentException) {
                    return@forEach
                }
                if (payload.type != MediaType.Series.name) return@forEach
                val episode = payload.episodes.firstOrNull { it.id == mediaId.value } ?: return@forEach
                val existingUserState = cache.cachedMediaUserStateQueries
                    .selectByMediaIds(scope.serverId.value, scope.userId.value, listOf(mediaId.value))
                    .executeAsOneOrNull()
                val item = MediaItem(
                    ref = MediaRef(scope.serverId, mediaId),
                    title = episode.title,
                    type = MediaType.Episode,
                    libraryId = payload.libraryId?.let(::LibraryId),
                    overview = episode.overview,
                    runtime = episode.runtimeMs?.milliseconds,
                    images = episode.images.mapNotNull { it.toDomain() },
                    seriesRef = MediaRef(scope.serverId, MediaId(row.media_id)),
                    seriesTitle = payload.title,
                    seasonNumber = episode.seasonNumber,
                    episodeNumber = episode.episodeNumber,
                    isFavorite = existingUserState?.is_favorite == 1L,
                )
                writeCachedItems(
                    scope = scope,
                    cacheKey = "detail-episodes:" + scope.serverId.value + ":" + scope.userId.value + ":" + row.media_id,
                    items = listOf(item),
                    source = ItemCacheSource.Browse,
                    responseReceivedAtEpochMs = row.cached_at_epoch_ms,
                    replaceSnapshot = false,
                )
                return true
            }
        return false
    }

    private fun writeCachedItems(
        scope: CacheScope,
        cacheKey: String,
        items: List<MediaItem>,
        source: ItemCacheSource,
        responseReceivedAtEpochMs: Long = clock(),
        replaceSnapshot: Boolean = true,
        timing: CacheCommitTiming? = null,
    ) {
        val now = responseReceivedAtEpochMs
        timing?.countItemsWrite()
        timing?.recordSize(LogContext.CACHE_TIMING_ITEMS_SIZE, items.size)
        timingTransaction(timing) {
            // 第三层的「前缀」阶段：已有集合查询、退役判断、逐条写入及相关内存处理。
            // 用开/关而非 measure，因为它必须在 reproject 之前就地收口；异常退出时由
            // timingTransaction 的收尾补偿关闭并标 interrupted，不走丢值。
            timing?.open(CommitTimingPhase.BodyRows)
            val locallyOwnedMediaIds = cache.cachedMediaLibraryMembershipQueries
                .selectLocallyOwnedMediaIds(scope.serverId.value, scope.userId.value).executeAsList().toSet()
            val detailProtectedMediaIds = detailProtectedMediaIds(scope).toSet()
            // Local ownership is unbounded. Keep it out of SQL bind lists: SQLite has finite
            // host-parameter/statement limits. GC and version retirement query membership roots in SQL;
            // this set is only used by the existing in-memory snapshot-omission decisions.
            // A delta is not a replacement snapshot. Retiring absent contributions here would erase
            // untouched metadata after the first incremental batch (ADR-0069 §4.4).
            val previousMediaIds = if (replaceSnapshot) cache.cachedMediaItemContributionQueries
                .selectMediaIdsBySource(scope.serverId.value, scope.userId.value, cacheKey)
                .executeAsList() else emptyList()
            val mediaIds = items.map { it.ref.mediaId.value }
            val retiredMediaIds = previousMediaIds.filterNot {
                it in mediaIds || it in locallyOwnedMediaIds || it in detailProtectedMediaIds
            }
            timing?.recordSize(LogContext.CACHE_TIMING_LOCALLY_OWNED_MEDIA_IDS_SIZE, locallyOwnedMediaIds.size)
            timing?.recordSize(LogContext.CACHE_TIMING_DETAIL_PROTECTED_MEDIA_IDS_SIZE, detailProtectedMediaIds.size)
            // previous_media_ids 只在真做了快照查询时才有意义：非快照替换路径上它是 `emptyList()`
            // 这个占位值而不是查询结果，写 0 会被读成「该来源本来就没有行」。
            if (replaceSnapshot) {
                timing?.recordSize(LogContext.CACHE_TIMING_PREVIOUS_MEDIA_IDS_SIZE, previousMediaIds.size)
            }
            timing?.recordSize(LogContext.CACHE_TIMING_RETIRED_MEDIA_IDS_SIZE, retiredMediaIds.size)
            // 以下 id 列表随响应与快照规模增长，按宿主参数上限分批（MediaSummaryBatchSize）。
            retiredMediaIds.executeInBatches { batch ->
                cache.cachedMediaItemContributionQueries.deleteBySourceMediaIds(
                    scope.serverId.value,
                    scope.userId.value,
                    cacheKey,
                    batch,
                )
            }
            if (source != ItemCacheSource.WatchHistory) {
                (mediaIds + retiredMediaIds).executeInBatches { batch ->
                    cache.cachedMediaImageQueries.deleteBySourceOwnerIds(
                        scope.serverId.value,
                        scope.userId.value,
                        CachedImageOwnerKind.Media.name,
                        cacheKey,
                        batch,
                    )
                }
            }
            if (replaceSnapshot) cache.cachedQueryResultQueries.deleteByCacheKey(cacheKey, scope.serverId.value, scope.userId.value)
            if (source == ItemCacheSource.WatchHistory) {
                val removedMediaIds = previousMediaIds.filterNot {
                    it in mediaIds || it in locallyOwnedMediaIds || it in detailProtectedMediaIds
                }
                removedMediaIds.executeInBatches { batch ->
                    cache.cachedMediaImageQueries.deleteBySourceOwnerIds(
                        scope.serverId.value,
                        scope.userId.value,
                        CachedImageOwnerKind.Media.name,
                        cacheKey,
                        batch,
                    )
                }
            }
            val commitId = if (items.isNotEmpty()) {
                cache.cachedMediaItemContributionQueries.insertCommit()
                cache.cachedMediaItemContributionQueries.selectLastCommitId().executeAsOne()
            } else {
                null
            }
            items.forEachIndexed { index, item ->
                val existingUserState = cache.cachedMediaUserStateQueries
                    .selectByMediaIds(scope.serverId.value, scope.userId.value, listOf(item.ref.mediaId.value))
                    .executeAsOneOrNull()
                // User-state columns are confirmed server values. A response received at or after the
                // current confirmation may replace them; an older response may still update content
                // contributions, but must not roll back a newer confirmation.
                val responseIsCurrent = existingUserState == null ||
                    now >= existingUserState.cached_at_epoch_ms
                val replaceWatched = responseIsCurrent && (item.watchedState != null || existingUserState == null)
                val retainedUserState = if (replaceWatched) null else existingUserState
                val watchedStatus = if (replaceWatched) {
                    item.watchedState?.status?.name ?: existingUserState?.watched_status
                } else {
                    retainedUserState?.watched_status
                }
                val watchedPosition = if (replaceWatched) {
                    item.watchedState?.position?.position?.inWholeMilliseconds
                } else {
                    retainedUserState?.playback_position_ms
                }
                val watchedDuration = if (replaceWatched) {
                    item.watchedState?.position?.duration?.inWholeMilliseconds
                } else {
                    retainedUserState?.playback_duration_ms
                }
                val watchedLastPlayed = if (replaceWatched) {
                    item.watchedState?.lastPlayedDate?.toEpochMilliseconds()
                } else {
                    retainedUserState?.last_played_epoch_ms
                }
                // 当前所有产生 MediaItem 的 Emby 查询都带 EnableUserData=true，且真实 fixture 证明
                // UserData.IsFavorite 在稀疏 UserData 中仍显式返回；因此 Browse/Latest/WatchHistory
                // 都是收藏值稠密来源，回源时应以本次服务器值替换，而不是保留 NULL。未带
                // EnableUserData 的 6 个查询构造器均不产出 MediaItem，本判据不推广到那些路径。
                val userStateFavorite = if (responseIsCurrent) {
                    if (item.isFavorite) 1L else 0L
                } else {
                    existingUserState?.is_favorite
                }
                cache.cachedMediaItemContributionQueries.insertOrReplace(
                    server_id = scope.serverId.value,
                    user_id = scope.userId.value,
                    media_id = item.ref.mediaId.value,
                    source_key = cacheKey,
                    source_kind = source.name,
                    commit_id = requireNotNull(commitId),
                    title = item.title.takeIf { it.isNotBlank() },
                    type = item.type.takeUnless { it == MediaType.Unknown }?.name,
                    library_id = item.libraryId?.value,
                    overview = item.overview?.takeIf { it.isNotBlank() },
                    runtime_ms = item.runtime?.inWholeMilliseconds,
                    production_year = item.productionYear?.toLong(),
                    production_end_year = item.productionEndYear?.toLong(),
                    episode_count = item.episodeCount?.toLong(),
                    community_rating = item.communityRating,
                    genres = encodeCachedStringList(item.genres),
                    content_rating = item.contentRating?.takeIf { it.isNotBlank() },
                    tags = encodeCachedStringList(item.tags),
                    favorite_hint = if (item.isFavorite) 1L else 0L,
                    series_id = item.seriesRef?.mediaId?.value,
                    series_title = item.seriesTitle?.takeIf { it.isNotBlank() },
                    season_number = item.seasonNumber?.toLong(),
                    episode_number = item.episodeNumber?.toLong(),
                    cached_at_epoch_ms = now,
                )
                cache.cachedMediaUserStateQueries.insertOrReplace(
                    server_id = scope.serverId.value,
                    user_id = scope.userId.value,
                    media_id = item.ref.mediaId.value,
                    watched_status = watchedStatus,
                    playback_position_ms = watchedPosition,
                    playback_duration_ms = watchedDuration,
                    last_played_epoch_ms = watchedLastPlayed,
                    is_favorite = userStateFavorite,
                    unplayed_item_count = existingUserState?.unplayed_item_count,
                    cached_at_epoch_ms = if (responseIsCurrent) now else requireNotNull(existingUserState).cached_at_epoch_ms,
                )
                if (source == ItemCacheSource.WatchHistory && item.images.isNotEmpty()) {
                    // WatchHistory 响应通常只携带观看态；只有本次响应明确带出非空图片集合时，
                    // 才替换该条目的 WatchHistory 图片贡献。空集合保留旧图片，避免稀疏刷新抹图。
                    cache.cachedMediaImageQueries.deleteBySourceOwnerIds(
                        scope.serverId.value,
                        scope.userId.value,
                        CachedImageOwnerKind.Media.name,
                        cacheKey,
                        listOf(item.ref.mediaId.value),
                    )
                }
                if (item.images.isNotEmpty()) item.images.forEach { image ->
                    cache.cachedMediaImageQueries.insertOrReplace(
                        scope.serverId.value,
                        scope.userId.value,
                        CachedImageOwnerKind.Media.name,
                        item.ref.mediaId.value,
                        cacheKey,
                        source.name,
                        image.url,
                        image.fullSizeUrl,
                        image.kind.name,
                        now,
                    )
                }
                cache.cachedQueryResultQueries.insertOrReplace(
                    cache_key = cacheKey,
                    media_id = item.ref.mediaId.value,
                    server_id = scope.serverId.value,
                    user_id = scope.userId.value,
                    position = index.toLong(),
                )
            }
            // 前缀阶段到此为止：其后是三个各自独立计时的直接子项。
            timing?.close(CommitTimingPhase.BodyRows)
            timing.measureOrRun(CommitTimingPhase.BodyReproject) {
                reprojectMediaRoots(scope, previousMediaIds + mediaIds, now)
            }
            // A non-null (even empty) detail set selects media retirement with SQL-local protection.
            timing.measureOrRun(CommitTimingPhase.BodyRetireVersions) {
                retireOlderQueryVersions(scope, cacheKey, detailProtectedMediaIds)
            }
            timing.measureOrRun(CommitTimingPhase.GcScopeTotal) {
                deleteUnreferencedMediaItemsAndImages(scope, detailProtectedMediaIds.toList(), timing)
            }
            // 这一条是事务体内那次全局 commits 清理；retireOlderQueryVersions 内部那条同名的
            // 计入 body_retire_versions，不在这里重复计。
            timing.measureOrRun(CommitTimingPhase.GcCommits) {
                cache.cachedMediaItemContributionQueries.deleteUnreferencedCommits()
            }
            timing.measureOrRun(CommitTimingPhase.BodyMetadata) {
                cache.cacheMetadataQueries.upsert(
                    cache_key = cacheKey,
                    server_id = scope.serverId.value,
                    user_id = scope.userId.value,
                    family_key = cacheFamilyKey(cacheKey),
                    last_refresh_epoch_ms = now,
                )
            }
        }
    }

    private fun reprojectMediaRoots(scope: CacheScope, mediaIds: Collection<String>, now: Long) {
        val distinctMediaIds = mediaIds.distinct()
        if (distinctMediaIds.isEmpty()) return
        // 按 media_id 分批：同一条目的全部贡献落在同一批内，批内 ORDER BY 决定的组内顺序不变。
        val contributionsByMediaId = distinctMediaIds.selectInBatches { batch ->
            cache.cachedMediaItemContributionQueries
                .selectByMediaIds(scope.serverId.value, scope.userId.value, batch)
                .executeAsList()
        }.groupBy { it.media_id }
        val userStatesByMediaId = distinctMediaIds.selectInBatches { batch ->
            cache.cachedMediaUserStateQueries
                .selectByMediaIds(scope.serverId.value, scope.userId.value, batch)
                .executeAsList()
        }.associateBy { it.media_id }
        val invalidMediaIds = mutableListOf<String>()

        distinctMediaIds.forEach { mediaId ->
            val contributions = contributionsByMediaId[mediaId].orEmpty()
            val ordinary = contributions.filter { it.source_kind != ItemCacheSource.WatchHistory.name }
            fun <T> pick(selector: (CachedMediaItemContribution) -> T?): T? =
                ordinary.firstNotNullOfOrNull(selector) ?: contributions.firstNotNullOfOrNull(selector)

            val title = pick { it.title }
            val type = pick { it.type }
            if (title == null || type == null) {
                invalidMediaIds += mediaId
                return@forEach
            }
            val userState = userStatesByMediaId[mediaId]
            // P7.3：legacy 用户态列已随 8.sqm 删除，投影只写结构列。favorite_hint 的
            // legacy 兜底（userState.is_favorite NULL 时经 is_favorite 列兜住）失去载体
            // ——收藏真值只经 writeUserStates 写独立表；hint 列与写入点保留（响应事实）。
            cache.cachedMediaItemQueries.insertOrReplaceProjected(
                server_id = scope.serverId.value,
                user_id = scope.userId.value,
                media_id = mediaId,
                title = title,
                type = type,
                library_id = pick { it.library_id },
                overview = pick { it.overview },
                runtime_ms = pick { it.runtime_ms },
                production_year = pick { it.production_year },
                production_end_year = pick { it.production_end_year },
                episode_count = pick { it.episode_count },
                community_rating = pick { it.community_rating },
                genres = pick { it.genres },
                content_rating = pick { it.content_rating },
                tags = pick { it.tags },
                series_id = pick { it.series_id },
                series_title = pick { it.series_title },
                season_number = pick { it.season_number },
                episode_number = pick { it.episode_number },
                aggregate_version = CachedMediaAggregateVersion,
                projected_commit_id = contributions.maxOf { it.commit_id },
                cached_at_epoch_ms = now,
            )
        }
        invalidMediaIds.executeInBatches { batch ->
            cache.cachedMediaItemQueries.deleteByMediaIds(
                scope.serverId.value,
                scope.userId.value,
                batch,
            )
        }
    }

    private fun writeCachedUserStates(
        scope: CacheScope,
        inputs: List<CachedUserStateInput>,
        now: Long,
        responseReceivedAtEpochMs: Long = now,
    ) {
        if (inputs.isEmpty()) return
        val existingByMediaId = inputs.map { it.mediaId }.selectInBatches { batch ->
            cache.cachedMediaUserStateQueries
                .selectByMediaIds(scope.serverId.value, scope.userId.value, batch)
                .executeAsList()
        }.associateBy { it.media_id }
        inputs.forEach { input ->
            val existing = existingByMediaId[input.mediaId]
            val responseIsCurrent = existing == null || responseReceivedAtEpochMs >= existing.cached_at_epoch_ms
            val replaceWatched = responseIsCurrent && (input.watchedState != null || existing == null)
            cache.cachedMediaUserStateQueries.insertOrReplace(
                server_id = scope.serverId.value,
                user_id = scope.userId.value,
                media_id = input.mediaId,
                watched_status = if (replaceWatched) input.watchedState?.status?.name else existing?.watched_status,
                playback_position_ms = if (replaceWatched) {
                    input.watchedState?.position?.position?.inWholeMilliseconds
                } else {
                    existing?.playback_position_ms
                },
                playback_duration_ms = if (replaceWatched) {
                    input.watchedState?.position?.duration?.inWholeMilliseconds
                } else {
                    existing?.playback_duration_ms
                },
                last_played_epoch_ms = if (replaceWatched) {
                    input.watchedState?.lastPlayedDate?.toEpochMilliseconds()
                } else {
                    existing?.last_played_epoch_ms
                },
                is_favorite = if (responseIsCurrent) {
                    if (input.isFavorite) 1L else 0L
                } else {
                    existing?.is_favorite
                },
                unplayed_item_count = if (input.replaceUnplayedItemCount) {
                    input.unplayedItemCount?.toLong()
                } else {
                    existing?.unplayed_item_count
                },
                cached_at_epoch_ms = if (responseIsCurrent) now else requireNotNull(existing).cached_at_epoch_ms,
            )
        }
    }

    private fun writeCachedGenres(
        scope: CacheScope,
        libraryId: me.paxton.yanamix.domain.id.LibraryId,
        cacheKey: String,
        genres: List<Genre>,
        timing: CacheCommitTiming? = null,
    ) {
        val now = clock()
        timing?.recordSize(LogContext.CACHE_TIMING_GENRES_SIZE, genres.size)
        timingTransaction(timing) {
            cache.cachedMediaImageQueries.deleteBySourceKey(
                scope.serverId.value, scope.userId.value, CachedImageOwnerKind.Genre.name, cacheKey,
            )
            cache.cachedGenreQueries.deleteByLibrary(cacheKey, scope.serverId.value, scope.userId.value, libraryId.value)
            genres.forEach { genre ->
                cache.cachedGenreQueries.insertOrReplace(
                    cache_key = cacheKey,
                    server_id = scope.serverId.value,
                    user_id = scope.userId.value,
                    library_id = libraryId.value,
                    genre_id = genre.id.value,
                    name = genre.name,
                    cached_at_epoch_ms = now,
                )
                genre.images.forEach { image ->
                    cache.cachedMediaImageQueries.insertOrReplace(
                        server_id = scope.serverId.value,
                        user_id = scope.userId.value,
                        owner_kind = CachedImageOwnerKind.Genre.name,
                        owner_id = genre.id.value,
                        source_key = cacheKey,
                        source_kind = CachedImageSourceKind.Genres.name,
                        url = image.url,
                        full_size_url = image.fullSizeUrl,
                        kind = image.kind.name,
                        cached_at_epoch_ms = now,
                    )
                }
            }
            deleteUnreferencedImages(scope)
            cache.cacheMetadataQueries.upsert(
                cache_key = cacheKey,
                server_id = scope.serverId.value,
                user_id = scope.userId.value,
                family_key = cacheFamilyKey(cacheKey),
                last_refresh_epoch_ms = now,
            )
            retireOlderQueryVersions(scope, cacheKey)
        }
    }

    private fun deleteUnreferencedMediaItemsAndImages(
        scope: CacheScope,
        detailProtectedMediaIds: List<String>,
        timing: CacheCommitTiming? = null,
    ) {
        // Media writes always use the protected form. The shared-root component always builds the
        // database-side roots (CachedQueryResult + membership rows + Pending(Pending/InFlight); any
        // member row is a GC root, P5o.1) and there is no fallback to the old unprotected queries —
        // an empty detail set only means no extra per-id roots.
        // CT.5d：保持的顺序仍是「三表删除 → 图片 GC → 外层 commit GC」，新增的只是 TEMP 根表的准备与
        // 销毁。三步删除的子阶段计时在组件内用同一个 timing 完成，这里不再重复外包；TEMP 准备/销毁的
        // 耗时不计入任何子项，落在 GcScopeTotal 的余项 gc_scope_other 里。
        sharedScopeMediaGc.deleteUnreferencedMediaRows(
            scope = scope,
            detailProtectedMediaIds = detailProtectedMediaIds,
            timing = timing,
        )
        timing.measureOrRun(CommitTimingPhase.GcImage) { deleteUnreferencedImages(scope) }
        // 既有 GC 日志与上面的调用包装落进 gc_scope_other（父项减四项之和的余项）。
        logger?.log(
            LogLevel.Debug,
            tag = cacheLogTag,
            message = "缓存引用安全清理已执行",
            context = LogContext(
                domain = LogDomain.Library,
                extras = mapOf(
                    LogContext.EXTRA_CACHE_IDENTITY to CacheIdentity(
                        scope.serverId.value, scope.userId.value, "gc", "reference-safe",
                    ).stableLogId(),
                    LogContext.EXTRA_CACHE_GC_ACTION to "reference_safe_scope_gc",
                ),
            ),
        )
    }

    private fun detailProtectedMediaIds(scope: CacheScope): List<String> = buildSet {
        cache.cachedMediaDetailQueries
            .selectByScope(scope.serverId.value, scope.userId.value)
            .executeAsList()
            .forEach { row ->
                if (row.payload_version != CachedMediaDetailPayload.VERSION) return@forEach
                val payload = try {
                    json.decodeFromString<CachedMediaDetailPayload>(row.payload)
                } catch (error: SerializationException) {
                    logger?.log(
                        LogLevel.Warning,
                        cacheLogTag,
                        "详情缓存根解码失败: ${row.media_id}",
                        error,
                    )
                    return@forEach
                } catch (error: IllegalArgumentException) {
                    logger?.log(
                        LogLevel.Warning,
                        cacheLogTag,
                        "详情缓存根格式无效: ${row.media_id}",
                        error,
                    )
                    return@forEach
                }
                add(row.media_id)
                payload.seriesId?.let(::add)
                payload.seasons.mapTo(this) { it.id }
                payload.episodes.mapTo(this) { it.id }
            }
    }.toList()

    private fun deleteUnreferencedImages(scope: CacheScope) {
        cache.cachedMediaImageQueries.deleteUnreferencedByScope(scope.serverId.value, scope.userId.value)
    }

    private fun LibraryQuery.librariesCacheKey(scope: CacheScope): String = buildString {
        // v3：图片改双 URL（服务端缩略图 url + 原图 full_size_url，见 ADR-0030/0045）；v2 缓存行只存无尺寸
        //   参数的原图 url，命中会让约束卡片继续拉原图客户端降采样发糊，故递增使旧行失效后按新策略重拉。
        append("libraries:v3:").append(scope.serverId.value).append(":").append(scope.userId.value)
        append(":").append(mediaTypes.map { it.name }.sorted().joinToString(","))
    }

    private fun GenreQuery.genresCacheKey(scope: CacheScope): String =
        "genres:v2:${scope.serverId.value}:${scope.userId.value}:${libraryId.value}"

    /**
     * 继续观看的快照键（ADR-0052）。维度取该端点实际接受的全部查询参数，与 browse 同口径：
     * 媒体库页传 `mediaTypes={Movie,Episode}` 无 libraryId；分区浏览页传 libraryId + recursive。
     * v1 为首版。
     * v2：ADR-0054 缓存表补齐集归属四列（series_id / series_title / season_number / episode_number）。
     *   v1 行读回时这四个字段恒为 null，于是继续观看卡把**集标题当主标题**、副标题退化成同一串，
     *   且 `toWatchHistoryNavigation()` 因 seriesRef 为 null 把点击目标指向集自身而不是
     *   「剧集页 + 续播定位」。这是本端点唯一靠这四列渲染的消费者，故递增使旧行失效后重拉。
     */
    private fun MediaQuery.watchHistoryCacheKey(scope: CacheScope): String = buildString {
        append("watchHistory:v2:").append(scope.serverId.value).append(":").append(scope.userId.value)
        append(":").append(libraryId?.value.orEmpty())
        append(":").append(mediaTypes.map { it.name }.sorted().joinToString(","))
        append(":").append(recursive?.toString().orEmpty())
        append(":").append(page.offset)
        append(":").append(page.limit?.toString().orEmpty())
    }

    /**
     * 收藏列表的快照键（ADR-0054）。维度取 `toEmbyFavoritesQueryParameters` 实际发出的全部参数：
     * `IncludeItemTypes`（由 mediaTypes 派生，即页签）+ StartIndex + Limit + ParentId（库限定）。
     *
     * `favoritePeople` 也编进键：它虽然决定了**走不走缓存**（true 直连、根本到不了这里），
     * 但「一个键唯一对应一次查询身份」这条不变量不该依赖调用点的分流仍然成立
     * （`.trellis/spec/backend/network-retry-cache-governance.md` §2）。
     * v2（P5p.2，ADR-0069 §4.10）：补 `libraryId` 段并整体升版——P5p.1 起带 libraryId 的
     * 收藏查询恒读快照（成员表无库维度），v1 键不含 libraryId 会让两个库的收藏标签页
     * 互相覆盖同一份快照；升版使既有 v1 行全部失效重拉。
     */
    private fun MediaQuery.favoritesCacheKey(scope: CacheScope): String = buildString {
        append("favorites:v2:").append(scope.serverId.value).append(":").append(scope.userId.value)
        append(":").append(libraryId?.value.orEmpty())
        append(":").append(mediaTypes.map { it.name }.sorted().joinToString(","))
        append(":").append(page.offset)
        append(":").append(page.limit?.toString().orEmpty())
        append(":").append(favoritePeople)
    }

    private fun MediaQuery.browseCacheKey(scope: CacheScope): String = buildString {
        // v2：ADR-0040 v1.1 缓存表新增 episode_count / community_rating 列，且 browse Fields 在
        //   ADR-0040 v1.0 已补 CommunityRating；v1 缓存行既无该列数据、表中也无新列，递增使其失效，
        //   升级后首次进媒体库即拉新数据带角标（而非等 12h TTL）。
        // v3：ADR-0040 v1.2 集数角标语义修正——Series 由 ChildCount（季数）改为 RecursiveItemCount（全季总集数），
        //   且 browse Fields 在 v1.2 才补上 ChildCount/RecursiveItemCount（此前从未请求，episode_count 恒为 null）；
        //   v2 缓存行的 episode_count 要么为 null、要么是错误的季数，故递增使其失效。
        // v4：ADR-0040 v1.3 评分新增 CriticRating fallback——browse Fields 追加 CriticRating，且 community_rating
        //   存储值由「纯 CommunityRating」改为「CommunityRating ?: CriticRating/10」；v3 缓存行无 critic 数据、
        //   亦未应用 fallback 解析，故递增使其失效。
        // v5：保留历史 key（社区评分/集数角标稳定后的基线）。
        // v6：CachedMediaItem 新增 genres/content_rating/tags 列并参与读写；browse Fields 补 OfficialRating；
        //   v5 缓存行流派/分级/标签恒空（推荐信息行与亲和度推算依赖它们），故递增使其失效后重拉。
        // v8：ADR-0052 缓存条目补齐观看态四列（watched_status / playback_position_ms /
        //   playback_duration_ms / last_played_epoch_ms）；v7 行读回时 watchedState 恒为 null，
        //   使「播放状态」筛选把所有条目判为未观看，故递增使其失效后重拉。
        // v7：图片改双 URL（服务端缩略图 url + 原图 full_size_url，见 ADR-0030/0045）；v6 行只存无尺寸原图 url，
        //   命中会让约束卡片继续拉原图客户端降采样发糊，故递增使旧行失效后按新策略重拉。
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

    // --- Session resolution (same as old RealMediaRepository) ---

    private suspend fun readCacheScope(serverId: ServerId): CacheScope? =
        readSession(serverId)?.let { session -> CacheScope(serverId, session.user.id) }

    private suspend fun readSession(serverId: ServerId): DatasourceAuthSession? {
        return readStoredSession(serverId, settingsStore, tokenStore)
    }

    private fun DatasourceAuthSession.fingerprint(): SessionFingerprint = SessionFingerprint(
        sessionId = sessionId,
        userId = user.id.value,
        accessToken = accessToken,
        serverUrl = serverUrl,
        authState = authState,
    )

    private data class SessionSnapshot(
        val session: DatasourceAuthSession,
        val scope: CacheScope,
        val fingerprint: SessionFingerprint,
    )

    private data class CacheReadIdentity(
        val cache: CacheIdentity,
        val session: SessionFingerprint,
        val generation: SqlCacheLifecycle.ReadGeneration,
    )

    private data class SessionFingerprint(
        val sessionId: String?,
        val userId: String,
        val accessToken: String?,
        val serverUrl: String,
        val authState: DatasourceAuthState,
    )

    private data class MembershipFetch(
        val cacheKey: String,
        val items: List<MediaItem>,
        val serverDate: Instant,
        val receivedAtEpochMs: Long,
    )

    private data class MembershipDetailWrite(val detail: MediaDetail, val payload: String, val receivedAtEpochMs: Long)
    private data class MembershipHydration(val items: List<MediaItem>, val details: List<MembershipDetailWrite>)
    private enum class MembershipFailure { ActivityType, ForeignRef, Details, Series }

    /**
     * 同步拉取的两份完整清单（P5p.2，ADR-0069 §4.10）。[favoriteIds]/[resumableIds] 分别保留
     * 供 [MediaMembershipStore.reconcileCommittedState] 对账；[items] 按 ref 去重合并。
     */
    private data class ActivityLists(
        val cacheKey: String,
        val items: List<MediaItem>,
        val favoriteIds: Set<MediaId>,
        val resumableIds: Set<MediaId>,
        val serverDate: Instant,
        val receivedAtEpochMs: Long,
    )

    private data class CacheRefreshContext(
        val snapshot: SessionSnapshot,
        val cacheKey: String,
        val commitIfCurrent: CacheCommitIfCurrent,
        val kind: CachedContentKind,
        val intent: CacheRefreshIntent,
        /**
         * 本次 `execute` 调用的参与记录（CT.1b，ADR-0075）。由调用点**显式**从 produce 闭包传入，
         * 不是一个仓库级「当前记录」字段——同一次提交可能来自四条不同的 produce 路径，靠共享字段
         * 推断归属必然串线。
         *
         * 为空有两种情形（CT.1b.1）：① 该 produce 不属于任何被覆盖的参与；② 本次调用的某个观测步骤
         * 自身失败，整条观测已被放弃（此时 `commitRefresh` 不再写 c1/c2，也就不会有半截记录被发出去）。
         */
        val participationTiming: CacheParticipationTiming? = null,
    )

    private data class CachedGenreSnapshotRow(
        val lastLoadedAtEpochMs: Long,
        val genreId: String?,
        val genreName: String?,
        val imageUrl: String?,
        val imageFullSizeUrl: String?,
        val imageKind: String?,
    )

    private data class CachedLibrarySnapshotRow(
        val lastLoadedAtEpochMs: Long,
        val libraryId: String?,
        val libraryName: String?,
        val supportedTypes: String?,
        val imageUrl: String?,
        val imageFullSizeUrl: String?,
        val imageKind: String?,
    )

    private data class DecodedMediaDetail(
        val payload: CachedMediaDetailPayload,
        val mediaIds: List<String>,
    )

    private data class DecodedPersonDetail(
        val payload: CachedPersonDetailPayload,
        val mediaIds: List<String>,
    )

    private sealed interface RealtimeRevalidation<out T> {
        data object Idle : RealtimeRevalidation<Nothing>
        data object Running : RealtimeRevalidation<Nothing>
        data class Succeeded<T>(val value: T, val loadedAt: Instant) : RealtimeRevalidation<T>
        data class Failed(val error: DomainError) : RealtimeRevalidation<Nothing>
    }

    private data class RealtimeRefresh<T>(
        val result: DomainResult<T>,
        val cacheCommitted: Boolean,
    )

    private enum class CacheWriteOutcome {
        Committed,
        Rejected,
        Failed,
    }

    /**
     * CT.4：把协调器回调内采集到的锁尝试记录带到回调之外再发出。
     *
     * **不是**共享的「当前尝试」表：一个实例只属于一次 `commitRefresh` 调用，回调与发出都在同一条
     * 协程里，别的尝试各有各的实例，故不存在把 A 的读数记到 B 头上的路径。
     */
    private class WriteLockObservation {
        var attempt: CacheWriteLockAttempt? = null
    }

    private sealed interface GenreRevalidation {
        data object Idle : GenreRevalidation
        data object Running : GenreRevalidation
        data object CacheOnlyMiss : GenreRevalidation
        data class Failed(val error: DomainError) : GenreRevalidation
    }

    private sealed interface CacheRevalidation {
        data object Idle : CacheRevalidation
        data object Running : CacheRevalidation
        data object CacheOnlyMiss : CacheRevalidation
        data class Failed(val error: DomainError) : CacheRevalidation
    }

    private enum class DerivedListKind {
        Favorites,
        WatchHistory,
    }

    private enum class CachedImageSourceKind {
        Libraries,
        Genres,
    }

    /**
     * 每个对外方法的唯一出入口：既做存储错误映射，也把整段工作搬到 [storageDispatcher]。
     * 两件事合并在这里是因为它恰好是本类所有方法的单一收口点；`CancellationException` 仍先重抛
     * （`.trellis/spec/backend/network-retry-cache-governance.md` §3），`withContext` 不改变这一语义。
     */
    private suspend fun <T> withStorageErrorMapping(block: suspend () -> DomainResult<T>): DomainResult<T> =
        withContext(storageContext) {
            mapStorageErrors({ error ->
                DomainResult.Failure(DomainError.StorageFailure("Media repository storage failure.", error.message))
            }) { block() }
        }

    private fun <T> unauthorized(serverId: ServerId): DomainResult<T> =
        DomainResult.Failure(DomainError.Unauthorized("No active Emby session for server: ${serverId.value}"))

    private companion object {
        // 缓存结果日志的 tag / component（component 固定此值，与 EmbyDatasource/EmbyPlaybackReporter 同范式）。
        const val cacheLogTag = "CachingMediaRepository"

        // 条目级摘要读的操作名（ADR-0053）。与列表端点的操作名并列出现在日志查看器里，
        // 使「详情页首屏用的是本地缓存」这件事可直接读出来。
        const val cachedSummaryOperation = "读取条目摘要缓存"

        // 条目级完整详情读的操作名（ADR-0056）。与摘要读分开命名，使日志能区分「垫了摘要」
        // 与「整份详情都来自本地」——两者的首屏完整度差着季 / 集 / 演职人员几栏。
        const val cachedDetailOperation = "读取条目详情缓存"

        // 人物级完整详情读的操作名（ADR-0059）。与条目侧分开命名，理由相同：
        // 日志要能区分这次首屏垫的是条目还是人物。
        const val cachedPersonDetailOperation = "读取人物详情缓存"

        const val membershipSyncOperation = "同步媒体库成员关系"
    }
}

private fun Instant.toSyncWatermark(): MembershipSyncWatermark {
    // HTTP Date has one-second precision (RFC 9110); subtracting one second overlaps the boundary.
    // The three P5 operations are set-to-value and idempotent (ADR-0068 §5), so this overlap has no cost.
    // A 404 can carry Date (ADR-0069 §3.2), but Date is committed only after this axis succeeds and lands.
    // P7.5: metadata/user two helpers merged — both axes take the same list serverDate since P5p.2.
    return MembershipSyncWatermark(this - 1.seconds)
}
