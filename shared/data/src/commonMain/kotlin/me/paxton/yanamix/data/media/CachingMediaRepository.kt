package me.paxton.yanamix.data.media

import me.paxton.yanamix.data.cache.ItemCacheSource
import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext
import kotlin.time.Instant
import me.paxton.yanamix.data.cache.CacheRead
import me.paxton.yanamix.data.cache.CachedMediaDetailPayload
import me.paxton.yanamix.data.cache.CachedMediaItem
import kotlinx.coroutines.flow.update
import me.paxton.yanamix.domain.repository.SessionIdentity
import me.paxton.yanamix.data.cache.CachedPersonList
import me.paxton.yanamix.data.cache.CachedPersonDetailPayload
import me.paxton.yanamix.data.cache.CacheScope
import me.paxton.yanamix.data.cache.SqlCacheLifecycle
import me.paxton.yanamix.data.cache.currentEpochMs
import me.paxton.yanamix.data.playback.PlaybackSeriesDetailCache
import me.paxton.yanamix.data.server.AuthSessionLifecycle
import me.paxton.yanamix.data.toDomainError
import me.paxton.yanamix.data.sync.PendingOperationInput
import me.paxton.yanamix.data.sync.PendingOperationKind
import me.paxton.yanamix.data.sync.PendingOperationStore
import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.api.MediaDatasource
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.media.Genre
import me.paxton.yanamix.domain.media.GenreQuery
import me.paxton.yanamix.domain.media.CachePolicy
import me.paxton.yanamix.domain.media.ExternalIdSource
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.LibraryQuery
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.media.MediaCollectionCounts
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaQuery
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
import me.paxton.yanamix.platform.api.logging.traceIdContextElement
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore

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
    /**
     * 批量归属解析（[resolveItemLibraryIds]）未命中缓存时并发回源 `GET /Items/{Id}/Ancestors` 的并发上限。
     * 必须设限：避免冷缓存 100+ 条目同时扇出压垮媒体服务端或耗尽连接池；做成可注入参数便于测试与调优。
     */
    private val attributionResolveConcurrency: Int = DEFAULT_ATTRIBUTION_RESOLVE_CONCURRENCY,
    private val authSessionLifecycle: AuthSessionLifecycle = AuthSessionLifecycle(),
    private val membershipSeriesHydrationConcurrency: Int = MediaCacheMembership.DEFAULT_SERIES_HYDRATION_CONCURRENCY,
) : MediaRepository, CachedMediaSummarySource, PlaybackSeriesDetailCache {
    init {
        require(attributionResolveConcurrency > 0) {
            "attributionResolveConcurrency must be positive, got $attributionResolveConcurrency"
        }
        require(membershipSeriesHydrationConcurrency > 0) {
            "membershipSeriesHydrationConcurrency must be positive, got $membershipSeriesHydrationConcurrency"
        }
    }
    private val cache = sqlCacheLifecycle.sqlCache
    private val commits = MediaCacheCommitPipeline(sqlCacheLifecycle, inFlightCoordinator, monotonicClock, logger, ::readSession)
    private val cacheSnapshots = MediaCacheSnapshots(sqlCacheLifecycle, storageContext)
    private val writes = MediaCacheWrites(sqlCacheLifecycle, sharedScopeMediaGc, clock, logger, commits, ::readSession)
    private val membership = MediaCacheMembership(
        datasource = datasource,
        sqlCacheLifecycle = sqlCacheLifecycle,
        refreshScope = refreshScope,
        clock = clock,
        logger = logger,
        storageContext = storageContext,
        snapshots = cacheSnapshots,
        writes = writes,
        commits = commits,
        readSession = ::readSession,
        seriesHydrationConcurrency = membershipSeriesHydrationConcurrency,
    )

    internal suspend fun synchronizeLibraryMembership(serverId: ServerId): DomainResult<Unit> =
        membership.synchronizeLibraryMembership(serverId)

    internal fun onSessionUpdated(serverId: ServerId) {
        evictSearchFilterOptions(serverId)
        membership.onSessionUpdated(serverId)
    }

    private val filterOptionsMutex = Mutex()
    private val filterOptionsCache = mutableMapOf<FilterOptionsCacheKey, CachedFilterOptions>()
    private val inFlightFilterOptions = mutableMapOf<FilterOptionsCacheKey, InFlightFilterOptions>()
    private val filterOptionsServerGeneration = mutableMapOf<ServerId, Long>()

    private data class ServerSessionIdentityState(
        var activeDigest: SessionDigest? = null,
        var activeIdentity: String? = null,
        var lastAppliedToken: Long = 0L,
    )

    private val sessionIdentityMutex = Mutex()
    private val sessionIdentityByServer = mutableMapOf<ServerId, ServerSessionIdentityState>()
    private var nextSessionIdentityGeneration: Long = 0L
    private var nextSessionReadToken: Long = 0L
    private val sessionGenerationsByServer = MutableStateFlow<Map<ServerId, Long>>(emptyMap())

    /**
     * 真实会话变更钩子（登录换号、登出、删除服务器、或恢复出不同用户/会话 ID）：
     * 立即撤销该服务器旧会话身份并释放摘要，推进单调令牌阻止迟到读取回写，并广播代际递增。
     */
    internal suspend fun onSessionChanged(serverId: ServerId) {
        sessionIdentityMutex.withLock {
            val token = ++nextSessionReadToken
            val state = sessionIdentityByServer.getOrPut(serverId) { ServerSessionIdentityState() }
            state.activeDigest = null
            state.activeIdentity = null
            state.lastAppliedToken = token
        }
        bumpSessionGeneration(serverId)
    }

    private fun bumpSessionGeneration(serverId: ServerId) {
        sessionGenerationsByServer.update { current ->
            current + (serverId to ((current[serverId] ?: 0L) + 1L))
        }
    }

    override fun observeSessionGeneration(serverId: ServerId): Flow<Long> =
        sessionGenerationsByServer.map { it[serverId] ?: 0L }.distinctUntilChanged()

    override suspend fun currentSessionIdentity(serverId: ServerId): DomainResult<SessionIdentity> =
        withContext(storageContext) {
            try {
                val readToken = sessionIdentityMutex.withLock { ++nextSessionReadToken }
                val digest = readSession(serverId)?.fingerprint()?.toDigest()
                var generationChanged = false
                val resolved = sessionIdentityMutex.withLock {
                    val state = sessionIdentityByServer.getOrPut(serverId) { ServerSessionIdentityState() }
                    if (readToken < state.lastAppliedToken) {
                        return@withLock state.activeIdentity
                            ?.let(SessionIdentity::Active)
                            ?: SessionIdentity.LoggedOut
                    }
                    state.lastAppliedToken = readToken
                    if (digest == null) {
                        val hadActive = state.activeIdentity != null || state.activeDigest != null
                        state.activeDigest = null
                        state.activeIdentity = null
                        if (hadActive) generationChanged = true
                        SessionIdentity.LoggedOut
                    } else if (state.activeDigest == digest && state.activeIdentity != null) {
                        SessionIdentity.Active(state.activeIdentity!!)
                    } else {
                        val hadActive = state.activeIdentity != null
                        val generation = ++nextSessionIdentityGeneration
                        val identity = "session-$generation"
                        state.activeDigest = digest
                        state.activeIdentity = identity
                        if (hadActive) generationChanged = true
                        SessionIdentity.Active(identity)
                    }
                }
                if (generationChanged) {
                    bumpSessionGeneration(serverId)
                }
                DomainResult.Success(resolved)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                // 不透出 error.message：JsonDecodingException 等异常消息可能包含 emby.servers 原始配置。
                DomainResult.Failure(
                    DomainError.StorageFailure(
                        message = "Failed to read session identity.",
                        cause = error::class.simpleName,
                    ),
                )
            }
        }

    internal fun materializeEpisodeSummaryFromCachedSeries(scope: CacheScope, mediaId: MediaId): Boolean =
        writes.materializeEpisodeSummaryFromCachedSeries(scope, mediaId)

    // Separate typed registries are part of reader identity; no cross-reader payload cast/replay.
    private val libraryReads = SharedCacheReadSource<CacheReadIdentity, List<LibrarySummary>>()
    private val browseReads = SharedCacheReadSource<CacheReadIdentity, List<MediaItem>>()
    private val watchHistoryReads = SharedCacheReadSource<CacheReadIdentity, List<MediaItem>>()
    private val favoriteReads = SharedCacheReadSource<CacheReadIdentity, List<MediaItem>>()
    private val favoritePeopleReads = SharedCacheReadSource<CacheReadIdentity, List<PersonSearchItem>>()

    init {
        // P5p.5b（ADR-0069 §4.5 v1.34）：注册集摘要派生钩子——条目写入路径（writeCachedItems）
        // 在本仓储，PendingOperationStore 无法自达；注册后其 enqueue 的准入在 Miss 时可从
        // 已缓存剧集详情派生集摘要（同一事务）。替身/未注入 store 时保持 P5p.1 行为。
        pendingOperationStore?.episodeSummaryMaterializer = ::materializeEpisodeSummaryFromCachedSeries
    }

    override suspend fun libraries(query: LibraryQuery): DomainResult<List<LibrarySummary>> = withStorageErrorMapping(storageContext) {
        cachedLoad(
            operation = "获取媒体库列表",
            kind = CachedContentKind.Libraries,
            serverId = query.serverId,
            cachePolicy = query.cachePolicy,
            cacheKey = { scope -> query.librariesCacheKey(scope) },
            readCached = { scope, key -> cacheSnapshots.readCachedLibraries(scope, key) },
            refresh = { context -> refreshLibraries(query, context) },
        )
    }

    override suspend fun collectionCounts(serverId: ServerId): DomainResult<MediaCollectionCounts> = withStorageErrorMapping(storageContext) {
        val session = readSession(serverId) ?: return@withStorageErrorMapping unauthorized(serverId)
        when (val result = datasource.collectionCounts(session)) {
            is DatasourceResult.Success -> DomainResult.Success(result.value)
            is DatasourceResult.Failure -> DomainResult.Failure(result.error.toDomainError())
        }
    }

    override suspend fun lastPlayedDate(serverId: ServerId): DomainResult<kotlin.time.Instant?> = withStorageErrorMapping(storageContext) {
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
        observeCached = { scope, key -> cacheSnapshots.observeCachedLibraries(scope, key) },
        readCached = { scope, key -> cacheSnapshots.readCachedLibraries(scope, key) },
        refresh = { context -> refreshLibraries(query, context) },
    )

    override fun observeWatchHistory(query: MediaQuery): Flow<Resource<List<MediaItem>>> = observeCachedResource(
        operation = "获取继续观看",
        sharedReads = watchHistoryReads,
        kind = CachedContentKind.WatchHistory,
        serverId = query.serverId,
        cachePolicy = query.cachePolicy,
        cacheKey = { scope -> query.watchHistoryCacheKey(scope) },
        observeCached = { scope, key -> if (membership.isMembershipProjectionInitialized(scope)) cacheSnapshots.observeDerivedItems(scope, query, key, DerivedListKind.WatchHistory) else cacheSnapshots.observeCachedItems(scope, key) },
        readCached = { scope, key -> if (membership.isMembershipProjectionInitialized(scope)) cacheSnapshots.readDerivedItems(scope, query, key, DerivedListKind.WatchHistory) else cacheSnapshots.readCachedItems(scope, key) },
        refresh = { context -> refreshWatchHistory(query, context) },
        maxAgeMs = 0L,
        resubscribeOnMembershipReady = true,
    )

    override suspend fun genres(query: GenreQuery): DomainResult<List<Genre>> = withStorageErrorMapping(storageContext) {
        cachedLoad(
            operation = "获取题材列表",
            kind = CachedContentKind.Genres,
            serverId = query.serverId,
            cachePolicy = query.cachePolicy,
            cacheKey = { scope -> query.genresCacheKey(scope) },
            readCached = { scope, key -> cacheSnapshots.readCachedGenres(scope, query, key) },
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
        observeCached = { scope, key -> cacheSnapshots.observeCachedItems(scope, key) },
        readCached = { scope, key -> cacheSnapshots.readCachedItems(scope, key) },
        refresh = { context -> refreshBrowse(query, context) },
    )

    @OptIn(ExperimentalCoroutinesApi::class)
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
            sqlCacheLifecycle.observeReadGeneration(snapshot.scope).flatMapLatest { generation ->
                if (generation.isClearing) return@flatMapLatest emptyFlow()
                channelFlow {
                    val snapshots = cache.cachedGenreQueries.selectSnapshotByLibrary(
                        libraryId = query.libraryId.value,
                        cacheKey = cacheKey,
                        serverId = snapshot.scope.serverId.value,
                        userId = snapshot.scope.userId.value,
                        mapper = ::CachedGenreSnapshotRow,
                    ).asFlow()
                        .mapToList(storageContext)
                        .map { rows -> cacheSnapshots.readCachedGenres(rows, query) }
                        .shareIn(this, SharingStarted.Eagerly, replay = 1)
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
                    val observation = CacheObservation(
                        initial = initialRead,
                        refreshing = intent != null,
                        cacheOnly = query.cachePolicy == CachePolicy.CacheOnly,
                        readBack = { cacheSnapshots.readCachedGenres(snapshot.scope, query, cacheKey) },
                    )
                    launch(start = CoroutineStart.UNDISPATCHED) {
                        snapshots.collect { read ->
                            if (sqlCacheLifecycle.isCurrentReadGeneration(snapshot.scope, generation)) {
                                observation.onRead(read)
                            }
                        }
                    }
                    launch(start = CoroutineStart.UNDISPATCHED) {
                        observation.resources {
                            sqlCacheLifecycle.isCurrentReadGeneration(snapshot.scope, generation)
                        }.collect { send(it) }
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
                            commits.measuredExecute(CacheParticipationSite.GenresObserve, identity, intent) { commitIfCurrent, participation ->
                                val writeEpoch = sqlCacheLifecycle.currentWriteEpoch(snapshot.scope)
                                refreshGenres(
                                    query,
                                    CacheRefreshContext(
                                        snapshot = snapshot,
                                        cacheKey = cacheKey,
                                        commitIfCurrent = commitIfCurrent,
                                        writeEpoch = writeEpoch,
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
                            is DomainResult.Success -> observation.onSuccess { read ->
                                logPostRefreshReadNotHit("获取题材列表", read)
                                when (read) {
                                    is CacheRead.Hit -> null
                                    CacheRead.Miss -> DomainError.NotFound("Cache refresh completed but the genre snapshot was not found.")
                                    is CacheRead.Corrupt -> DomainError.Validation("Cache refresh completed but the genre snapshot could not be read back.")
                                }
                            }
                            is DomainResult.Failure -> observation.onFailure(result.error)
                        }
                    }
                }
            }.collect { send(it) }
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

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun <T> observeRealtimeResource(
        serverId: ServerId,
        observeCached: (CacheScope) -> Flow<CacheRead<T>>,
        readCached: (CacheScope) -> CacheRead<T>,
        refresh: suspend (DatasourceAuthSession, CacheScope) -> RealtimeRefresh<T>,
        applyEffectiveUserStates: (CacheScope, T) -> T = { _, value -> value },
        observeEffectiveUserStates: (CacheScope, T) -> Flow<T> = { _, value -> flowOf(value) },
    ): Flow<Resource<T>> {
        var boundUserId: UserId? = null
        val resources = channelFlow {
            withNewTrace {
                val session = try {
                    readSession(serverId)
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Throwable) {
                    logger?.log(
                        LogLevel.Warning,
                        tag = cacheLogTag,
                        message = "读取当前会话失败：${error::class.simpleName}",
                        context = LogContext(domain = LogDomain.Library),
                    )
                    send(
                        Resource(
                            value = null,
                            origin = Resource.Origin.None,
                            lastLoadedAt = null,
                            isRevalidating = false,
                            lastFailure = sessionVerificationStorageFailure(),
                        ),
                    )
                    return@withNewTrace
                }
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
                boundUserId = scope.userId
                var accountInvalidated = false
                var lastSent: Resource<T>? = null

                suspend fun checkAccountOwnership(): AccountOwnership = try {
                    val active = readSession(serverId)
                    if (active != null && active.user.id == scope.userId) {
                        AccountOwnership.SameAccount
                    } else {
                        AccountOwnership.AccountChangedOrMissing
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Throwable) {
                    AccountOwnership.StorageError(error)
                }

                // ADR-0069 §4.2: pause live realtime observers during cache clear, discard pre-clear
                // state, re-subscribe to SQLite, and refresh under the new read generation.
                sqlCacheLifecycle.observeReadGeneration(scope).flatMapLatest { readGeneration ->
                    if (readGeneration.isClearing || accountInvalidated) return@flatMapLatest emptyFlow()
                    channelFlow {
                        val snapshots = observeCached(scope)
                            .shareIn(this, SharingStarted.Eagerly, replay = 1)
                        val initialRead = snapshots.first()
                        if (!sqlCacheLifecycle.isCurrentReadGeneration(scope, readGeneration)) {
                            return@channelFlow
                        }
                        var state = RealtimeState(
                            snapshot = initialRead,
                            retainedHit = initialRead as? CacheRead.Hit<T>,
                            revalidation = RealtimeRevalidation.Running,
                        )
                        val stateLock = Mutex()
                        var confirmedCommitEpochMs: Long? = null
                        var unpersistedFallback: UnpersistedFallback<T>? = null
                        var unpersistedUserStateJob: Job? = null
                        var lastEmittedInGeneration: Resource<T>? = null

                        fun clearUnpersistedFallbackLocked() {
                            unpersistedFallback = null
                            unpersistedUserStateJob?.cancel()
                            unpersistedUserStateJob = null
                        }

                        suspend fun emitStateLocked(nextState: RealtimeState<T>) {
                            if (!sqlCacheLifecycle.isCurrentReadGeneration(scope, readGeneration)) return
                            state = nextState
                            val resource = nextState.toResource()
                            if (resource != lastEmittedInGeneration) {
                                lastEmittedInGeneration = resource
                                send(resource)
                            }
                        }

                        suspend fun invalidateAccountLocked(
                            error: DomainError = DomainError.Unauthorized(
                                "Active Emby session for server ${serverId.value} is no longer bound to this account.",
                            ),
                        ) {
                            accountInvalidated = true
                            confirmedCommitEpochMs = null
                            clearUnpersistedFallbackLocked()
                            emitStateLocked(
                                RealtimeState(
                                    snapshot = CacheRead.Miss,
                                    retainedHit = null,
                                    revalidation = RealtimeRevalidation.Failed(error),
                                ),
                            )
                        }

                        suspend fun emitSessionVerificationStorageFailureLocked(error: Throwable) {
                            logger?.log(
                                LogLevel.Warning,
                                tag = cacheLogTag,
                                message = "校验当前会话归属失败：${error::class.simpleName}",
                                context = LogContext(domain = LogDomain.Library),
                            )
                            confirmedCommitEpochMs = null
                            clearUnpersistedFallbackLocked()
                            emitStateLocked(
                                RealtimeState(
                                    snapshot = CacheRead.Miss,
                                    retainedHit = null,
                                    revalidation = RealtimeRevalidation.Failed(sessionVerificationStorageFailure()),
                                ),
                            )
                        }

                        var shouldLaunchRefresh = false
                        stateLock.withLock {
                            if (!sqlCacheLifecycle.isCurrentReadGeneration(scope, readGeneration)) {
                                return@channelFlow
                            }
                            when (val ownership = checkAccountOwnership()) {
                                AccountOwnership.SameAccount -> {
                                    emitStateLocked(state)
                                    shouldLaunchRefresh = true
                                }
                                AccountOwnership.AccountChangedOrMissing -> {
                                    invalidateAccountLocked()
                                    return@channelFlow
                                }
                                is AccountOwnership.StorageError -> {
                                    emitSessionVerificationStorageFailureLocked(ownership.error)
                                }
                            }
                        }

                        launch(start = CoroutineStart.UNDISPATCHED) {
                            snapshots.collect { read ->
                                stateLock.withLock {
                                    if (accountInvalidated) return@withLock
                                    if (!sqlCacheLifecycle.isCurrentReadGeneration(scope, readGeneration)) return@withLock
                                    when (val ownership = checkAccountOwnership()) {
                                        AccountOwnership.SameAccount -> Unit
                                        AccountOwnership.AccountChangedOrMissing -> {
                                            invalidateAccountLocked()
                                            return@withLock
                                        }
                                        is AccountOwnership.StorageError -> {
                                            emitSessionVerificationStorageFailureLocked(ownership.error)
                                            return@withLock
                                        }
                                    }
                                    val current = state
                                    val activeUnpersisted = unpersistedFallback
                                    val confirmed = confirmedCommitEpochMs
                                    val effectiveRead = when {
                                        activeUnpersisted != null -> when (read) {
                                            is CacheRead.Hit -> if (
                                                activeUnpersisted.baselinePersistedEpochMs != null &&
                                                read.lastLoadedAtEpochMs <= activeUnpersisted.baselinePersistedEpochMs
                                            ) {
                                                val reoverlaid = try {
                                                    applyEffectiveUserStates(scope, activeUnpersisted.serverValue)
                                                } catch (error: CancellationException) {
                                                    throw error
                                                } catch (error: Throwable) {
                                                    if (!sqlCacheLifecycle.isCurrentReadGeneration(scope, readGeneration)) {
                                                        return@withLock
                                                    }
                                                    logger?.log(
                                                        LogLevel.Warning,
                                                        tag = cacheLogTag,
                                                        message = "详情缓存写失败后的后续用户态叠加读取失败：${error.message ?: error::class.simpleName}",
                                                        context = LogContext(domain = LogDomain.Library),
                                                    )
                                                    emitStateLocked(
                                                        current.copy(
                                                            revalidation = RealtimeRevalidation.Failed(
                                                                DomainError.StorageFailure(
                                                                    "Failed to read effective user states after detail cache write failure.",
                                                                    error.message,
                                                                ),
                                                            ),
                                                        ),
                                                    )
                                                    return@withLock
                                                }
                                                CacheRead.Hit(reoverlaid, activeUnpersisted.loadedAtEpochMs)
                                            } else {
                                                clearUnpersistedFallbackLocked()
                                                read
                                            }
                                            CacheRead.Miss, is CacheRead.Corrupt -> {
                                                clearUnpersistedFallbackLocked()
                                                read
                                            }
                                        }
                                        confirmed != null && (
                                            read !is CacheRead.Hit ||
                                                read.lastLoadedAtEpochMs < confirmed ||
                                                (read.lastLoadedAtEpochMs == confirmed && read != current.snapshot)
                                            ) -> {
                                            val verified = try {
                                                readCached(scope)
                                            } catch (error: CancellationException) {
                                                throw error
                                            } catch (error: Throwable) {
                                                if (!sqlCacheLifecycle.isCurrentReadGeneration(scope, readGeneration)) {
                                                    return@withLock
                                                }
                                                logger?.log(
                                                    LogLevel.Warning,
                                                    tag = cacheLogTag,
                                                    message = "详情快照复核读取失败：${error.message ?: error::class.simpleName}",
                                                    context = LogContext(domain = LogDomain.Library),
                                                )
                                                emitStateLocked(
                                                    current.copy(
                                                        revalidation = RealtimeRevalidation.Failed(
                                                            DomainError.StorageFailure(
                                                                "Detail cache verification failed after refresh.",
                                                                error.message,
                                                            ),
                                                        ),
                                                    ),
                                                )
                                                return@withLock
                                            }
                                            if (!sqlCacheLifecycle.isCurrentReadGeneration(scope, readGeneration)) {
                                                return@withLock
                                            }
                                            if (verified is CacheRead.Hit && verified.lastLoadedAtEpochMs >= confirmed) {
                                                if (verified.lastLoadedAtEpochMs > confirmed) {
                                                    confirmedCommitEpochMs = verified.lastLoadedAtEpochMs
                                                }
                                                verified
                                            } else {
                                                confirmedCommitEpochMs = null
                                                verified
                                            }
                                        }
                                        else -> {
                                            if (confirmed != null && read is CacheRead.Hit && read.lastLoadedAtEpochMs > confirmed) {
                                                confirmedCommitEpochMs = read.lastLoadedAtEpochMs
                                            }
                                            read
                                        }
                                    }
                                    if (!sqlCacheLifecycle.isCurrentReadGeneration(scope, readGeneration)) return@withLock
                                    val nextRetainedHit = when (effectiveRead) {
                                        is CacheRead.Hit -> effectiveRead
                                        CacheRead.Miss, is CacheRead.Corrupt -> current.retainedHit
                                    }
                                    val nextRevalidation = when {
                                        current.revalidation is RealtimeRevalidation.Running -> current.revalidation
                                        effectiveRead is CacheRead.Miss -> RealtimeRevalidation.Failed(
                                            DomainError.NotFound("Cached detail snapshot was cleared or is no longer available."),
                                        )
                                        effectiveRead is CacheRead.Corrupt -> RealtimeRevalidation.Failed(
                                            DomainError.Validation(effectiveRead.reason),
                                        )
                                        current.revalidation is RealtimeRevalidation.Failed &&
                                            effectiveRead is CacheRead.Hit &&
                                            effectiveRead != current.snapshot -> RealtimeRevalidation.Idle
                                        else -> current.revalidation
                                    }
                                    emitStateLocked(
                                        RealtimeState(
                                            snapshot = effectiveRead,
                                            retainedHit = nextRetainedHit,
                                            revalidation = nextRevalidation,
                                        ),
                                    )
                                }
                            }
                        }

                        if (!shouldLaunchRefresh) return@channelFlow

                        val refreshed = refresh(session, scope)
                        when (val result = refreshed.result) {
                            is DomainResult.Success -> {
                                val committedAtEpochMs = refreshed.committedAtEpochMs
                                if (committedAtEpochMs != null) {
                                    stateLock.withLock {
                                        if (accountInvalidated) return@withLock
                                        if (!sqlCacheLifecycle.isCurrentReadGeneration(scope, readGeneration)) return@withLock
                                        when (val ownership = checkAccountOwnership()) {
                                            AccountOwnership.SameAccount -> Unit
                                            AccountOwnership.AccountChangedOrMissing -> {
                                                invalidateAccountLocked()
                                                return@withLock
                                            }
                                            is AccountOwnership.StorageError -> {
                                                emitSessionVerificationStorageFailureLocked(ownership.error)
                                                return@withLock
                                            }
                                        }
                                        if (!sqlCacheLifecycle.isCurrentReadGeneration(scope, readGeneration)) return@withLock
                                        val readBack = try {
                                            readCached(scope)
                                        } catch (error: CancellationException) {
                                            throw error
                                        } catch (error: Throwable) {
                                            if (!sqlCacheLifecycle.isCurrentReadGeneration(scope, readGeneration)) {
                                                return@withLock
                                            }
                                            logger?.log(
                                                LogLevel.Warning,
                                                tag = cacheLogTag,
                                                message = "详情刷新提交后回读失败：${error.message ?: error::class.simpleName}",
                                                context = LogContext(domain = LogDomain.Library),
                                            )
                                            emitStateLocked(
                                                state.copy(
                                                    revalidation = RealtimeRevalidation.Failed(
                                                        DomainError.StorageFailure(
                                                            "Detail cache read-back failed after refresh.",
                                                            error.message,
                                                        ),
                                                    ),
                                                ),
                                            )
                                            return@withLock
                                        }
                                        if (!sqlCacheLifecycle.isCurrentReadGeneration(scope, readGeneration)) return@withLock
                                        when (readBack) {
                                            is CacheRead.Hit -> if (readBack.lastLoadedAtEpochMs >= committedAtEpochMs) {
                                                val currentHit = state.snapshot as? CacheRead.Hit<T>
                                                val authoritativeHit = if (
                                                    currentHit != null &&
                                                    currentHit.lastLoadedAtEpochMs > readBack.lastLoadedAtEpochMs
                                                ) {
                                                    currentHit
                                                } else {
                                                    readBack
                                                }
                                                confirmedCommitEpochMs = authoritativeHit.lastLoadedAtEpochMs
                                                emitStateLocked(
                                                    RealtimeState(
                                                        snapshot = authoritativeHit,
                                                        retainedHit = authoritativeHit,
                                                        revalidation = RealtimeRevalidation.Succeeded(
                                                            value = authoritativeHit.value,
                                                            loadedAt = Instant.fromEpochMilliseconds(authoritativeHit.lastLoadedAtEpochMs),
                                                        ),
                                                    ),
                                                )
                                                emitStateLocked(
                                                    state.copy(revalidation = RealtimeRevalidation.Idle),
                                                )
                                            } else {
                                                emitStateLocked(
                                                    state.copy(
                                                        revalidation = RealtimeRevalidation.Failed(
                                                            DomainError.NotFound(
                                                                "Cache refresh completed but the committed snapshot was not found.",
                                                            ),
                                                        ),
                                                    ),
                                                )
                                            }
                                            CacheRead.Miss -> emitStateLocked(
                                                state.copy(
                                                    snapshot = CacheRead.Miss,
                                                    revalidation = RealtimeRevalidation.Failed(
                                                        DomainError.NotFound(
                                                            "Cache refresh completed but the cached snapshot was not found.",
                                                        ),
                                                    ),
                                                ),
                                            )
                                            is CacheRead.Corrupt -> emitStateLocked(
                                                state.copy(
                                                    snapshot = readBack,
                                                    revalidation = RealtimeRevalidation.Failed(
                                                        DomainError.Validation(readBack.reason),
                                                    ),
                                                ),
                                            )
                                        }
                                    }
                                } else {
                                    stateLock.withLock {
                                        if (accountInvalidated) return@withLock
                                        if (!sqlCacheLifecycle.isCurrentReadGeneration(scope, readGeneration)) return@withLock
                                        when (val ownership = checkAccountOwnership()) {
                                            AccountOwnership.SameAccount -> Unit
                                            AccountOwnership.AccountChangedOrMissing -> {
                                                invalidateAccountLocked()
                                                return@withLock
                                            }
                                            is AccountOwnership.StorageError -> {
                                                emitSessionVerificationStorageFailureLocked(ownership.error)
                                                return@withLock
                                            }
                                        }
                                        val baselinePersistedEpochMs = (state.snapshot as? CacheRead.Hit<T>)?.lastLoadedAtEpochMs
                                        val overlaid = try {
                                            applyEffectiveUserStates(scope, result.value)
                                        } catch (error: CancellationException) {
                                            throw error
                                        } catch (error: Throwable) {
                                            if (!sqlCacheLifecycle.isCurrentReadGeneration(scope, readGeneration)) {
                                                return@withLock
                                            }
                                            logger?.log(
                                                LogLevel.Warning,
                                                tag = cacheLogTag,
                                                message = "详情缓存写失败后的有效用户态叠加读取失败：${error.message ?: error::class.simpleName}",
                                                context = LogContext(domain = LogDomain.Library),
                                            )
                                            emitStateLocked(
                                                state.copy(
                                                    revalidation = RealtimeRevalidation.Failed(
                                                        DomainError.StorageFailure(
                                                            "Failed to read effective user states after detail cache write failure.",
                                                            error.message,
                                                        ),
                                                    ),
                                                ),
                                            )
                                            return@withLock
                                        }
                                        if (!sqlCacheLifecycle.isCurrentReadGeneration(scope, readGeneration)) return@withLock
                                        val loadedAtEpochMs = clock()
                                        val fallback = UnpersistedFallback(
                                            serverValue = result.value,
                                            loadedAtEpochMs = loadedAtEpochMs,
                                            baselinePersistedEpochMs = baselinePersistedEpochMs,
                                        )
                                        clearUnpersistedFallbackLocked()
                                        unpersistedFallback = fallback
                                        val syntheticHit = CacheRead.Hit(overlaid, loadedAtEpochMs)
                                        emitStateLocked(
                                            RealtimeState(
                                                snapshot = syntheticHit,
                                                retainedHit = syntheticHit,
                                                revalidation = RealtimeRevalidation.Succeeded(
                                                    value = overlaid,
                                                    loadedAt = Instant.fromEpochMilliseconds(loadedAtEpochMs),
                                                ),
                                            ),
                                        )
                                        emitStateLocked(
                                            state.copy(revalidation = RealtimeRevalidation.Idle),
                                        )
                                        unpersistedUserStateJob = launch(start = CoroutineStart.UNDISPATCHED) {
                                            try {
                                                observeEffectiveUserStates(scope, fallback.serverValue).collect { overlaidValue ->
                                                    stateLock.withLock {
                                                        if (accountInvalidated || unpersistedFallback !== fallback) return@withLock
                                                        if (!sqlCacheLifecycle.isCurrentReadGeneration(scope, readGeneration)) return@withLock
                                                        when (val ownership = checkAccountOwnership()) {
                                                            AccountOwnership.SameAccount -> {
                                                                val updatedHit = CacheRead.Hit(overlaidValue, fallback.loadedAtEpochMs)
                                                                val nextRevalidation = if (
                                                                    state.revalidation is RealtimeRevalidation.Failed &&
                                                                    updatedHit != state.snapshot
                                                                ) {
                                                                    RealtimeRevalidation.Idle
                                                                } else {
                                                                    state.revalidation
                                                                }
                                                                emitStateLocked(
                                                                    RealtimeState(
                                                                        snapshot = updatedHit,
                                                                        retainedHit = updatedHit,
                                                                        revalidation = nextRevalidation,
                                                                    ),
                                                                )
                                                            }
                                                            AccountOwnership.AccountChangedOrMissing -> {
                                                                invalidateAccountLocked()
                                                            }
                                                            is AccountOwnership.StorageError -> {
                                                                emitSessionVerificationStorageFailureLocked(ownership.error)
                                                            }
                                                        }
                                                    }
                                                }
                                            } catch (error: CancellationException) {
                                                throw error
                                            } catch (error: Throwable) {
                                                stateLock.withLock {
                                                    if (accountInvalidated || unpersistedFallback !== fallback) return@withLock
                                                    if (!sqlCacheLifecycle.isCurrentReadGeneration(scope, readGeneration)) return@withLock
                                                    logger?.log(
                                                        LogLevel.Warning,
                                                        tag = cacheLogTag,
                                                        message = "未落库详情的有效用户态订阅读取失败：${error::class.simpleName}",
                                                        context = LogContext(domain = LogDomain.Library),
                                                    )
                                                    when (val ownership = checkAccountOwnership()) {
                                                        AccountOwnership.SameAccount -> emitStateLocked(
                                                            state.copy(
                                                                revalidation = RealtimeRevalidation.Failed(
                                                                    DomainError.StorageFailure(
                                                                        "Failed to observe effective user states after detail cache write failure.",
                                                                        error.message,
                                                                    ),
                                                                ),
                                                            ),
                                                        )
                                                        AccountOwnership.AccountChangedOrMissing -> invalidateAccountLocked()
                                                        is AccountOwnership.StorageError -> {
                                                            emitSessionVerificationStorageFailureLocked(ownership.error)
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            is DomainResult.Failure -> {
                                stateLock.withLock {
                                    if (accountInvalidated) return@withLock
                                    if (!sqlCacheLifecycle.isCurrentReadGeneration(scope, readGeneration)) return@withLock
                                    when (val ownership = checkAccountOwnership()) {
                                        AccountOwnership.SameAccount -> emitStateLocked(
                                            state.copy(
                                                revalidation = RealtimeRevalidation.Failed(result.error),
                                            ),
                                        )
                                        AccountOwnership.AccountChangedOrMissing -> {
                                            invalidateAccountLocked(error = result.error)
                                        }
                                        is AccountOwnership.StorageError -> {
                                            emitSessionVerificationStorageFailureLocked(ownership.error)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }.collect { resource ->
                    if (resource != lastSent) {
                        lastSent = resource
                        send(resource)
                    }
                }
            }
        }
        return resources.retainResourceOnFailure(
            canRetain = {
                val expectedUserId = boundUserId ?: return@retainResourceOnFailure false
                readSession(serverId)?.user?.id == expectedUserId
            },
        ).flowOn(storageContext)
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
         * `if (membership.isMembershipProjectionInitialized(scope)) ... else ...` 分支，需要在投影就绪后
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
                        val observation = CacheObservation(
                            initial = initialRead,
                            refreshing = intent != null,
                            cacheOnly = cachePolicy == CachePolicy.CacheOnly,
                            readBack = { readCached(snapshot.scope, key) },
                        )
                        launch(start = CoroutineStart.UNDISPATCHED) {
                            snapshots.collect { read ->
                                if (sqlCacheLifecycle.isCurrentReadGeneration(snapshot.scope, generation)) {
                                    observation.onRead(read)
                                }
                            }
                        }
                        launch(start = CoroutineStart.UNDISPATCHED) {
                            observation.resources {
                                sqlCacheLifecycle.isCurrentReadGeneration(snapshot.scope, generation)
                            }.collect { send(it) }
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
                                commits.measuredExecute(CacheParticipationSite.ResourceObserve, identity, intent) { commitIfCurrent, participation ->
                                    val writeEpoch = sqlCacheLifecycle.currentWriteEpoch(snapshot.scope)
                                    refresh(
                                        CacheRefreshContext(
                                            snapshot = snapshot,
                                            cacheKey = key,
                                            commitIfCurrent = commitIfCurrent,
                                            writeEpoch = writeEpoch,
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
                                is DomainResult.Success -> observation.onSuccess { read ->
                                    logPostRefreshReadNotHit(operation, read)
                                    when (read) {
                                        is CacheRead.Hit -> null
                                        CacheRead.Miss -> DomainError.NotFound("Cache refresh completed but the cached snapshot was not found.")
                                        is CacheRead.Corrupt -> DomainError.Validation("Cache refresh completed but the cached snapshot could not be read back.")
                                    }
                                }
                                is DomainResult.Failure -> observation.onFailure(result.error)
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
        withStorageErrorMapping(storageContext) {
            val session = readSession(query.serverId) ?: return@withStorageErrorMapping unauthorized(query.serverId)
            when (val result = datasource.tags(session, query)) {
                is DatasourceResult.Success -> DomainResult.Success(result.value)
                is DatasourceResult.Failure -> DomainResult.Failure(result.error.toDomainError())
            }
        }

    override suspend fun search(query: SearchQuery): DomainResult<List<MediaItem>> = withStorageErrorMapping(storageContext) {
        val session = readSession(query.serverId) ?: return@withStorageErrorMapping unauthorized(query.serverId)
        val expectedFingerprint = session.fingerprint()
        val result = datasource.search(session, query)
        if (readSession(query.serverId)?.fingerprint() != expectedFingerprint) {
            return@withStorageErrorMapping supersededSessionFailure("Search result was superseded by a session change.")
        }
        when (result) {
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
    ): DomainResult<List<MediaItem>> = withStorageErrorMapping(storageContext) {
        val session = readSession(serverId) ?: return@withStorageErrorMapping unauthorized(serverId)
        when (val result = datasource.findByExternalIds(session, externalIds, mediaTypes)) {
            is DatasourceResult.Success -> DomainResult.Success(result.value.items)
            is DatasourceResult.Failure -> DomainResult.Failure(result.error.toDomainError())
        }
    }

    override suspend fun searchResults(query: SearchQuery): DomainResult<List<SearchResult>> = withStorageErrorMapping(storageContext) {
        val session = readSession(query.serverId) ?: return@withStorageErrorMapping unauthorized(query.serverId)
        val expectedFingerprint = session.fingerprint()
        val result = datasource.searchResults(session, query)
        if (readSession(query.serverId)?.fingerprint() != expectedFingerprint) {
            return@withStorageErrorMapping supersededSessionFailure("Search results were superseded by a session change.")
        }
        when (result) {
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
    override suspend fun searchSuggestions(query: SearchSuggestionQuery): DomainResult<List<SearchSuggestion>> = withStorageErrorMapping(storageContext) {
        val session = readSession(query.serverId) ?: return@withStorageErrorMapping unauthorized(query.serverId)
        val expectedFingerprint = session.fingerprint()
        val result = datasource.searchSuggestions(session, query)
        if (readSession(query.serverId)?.fingerprint() != expectedFingerprint) {
            return@withStorageErrorMapping supersededSessionFailure("Search suggestions were superseded by a session change.")
        }
        when (result) {
            is DatasourceResult.Success -> DomainResult.Success(result.value)
            is DatasourceResult.Failure -> DomainResult.Failure(result.error.toDomainError())
        }
    }

    override suspend fun searchFilterOptions(query: SearchFilterOptionsQuery): DomainResult<SearchFilterOptions> =
        withStorageErrorMapping(storageContext) {
            loadSearchFilterOptions(query)
        }

    private suspend fun loadSearchFilterOptions(query: SearchFilterOptionsQuery): DomainResult<SearchFilterOptions> {
        val initialSession = readSession(query.serverId) ?: return unauthorized(query.serverId)
        val expectedFingerprint = initialSession.fingerprint()
        var currentSession = initialSession
        while (true) {
            val key = FilterOptionsCacheKey(
                scope = CacheScope(query.serverId, currentSession.user.id),
                sessionFingerprint = expectedFingerprint,
            )
            val (cached, entry, isProducer) = filterOptionsMutex.withLock {
                val existing = filterOptionsCache[key]
                if (existing != null && !isStale(existing.cachedAtEpochMs, cacheMaxAgeMs)) {
                    Triple(existing.value, null, false)
                } else {
                    if (existing != null) {
                        filterOptionsCache.remove(key)
                    }
                    val currentInFlight = inFlightFilterOptions[key]
                    if (currentInFlight != null) {
                        Triple(null, currentInFlight, false)
                    } else {
                        val generation = filterOptionsServerGeneration[query.serverId] ?: 0L
                        val created = InFlightFilterOptions(generation = generation)
                        inFlightFilterOptions[key] = created
                        Triple(null, created, true)
                    }
                }
            }
            if (cached != null) {
                return DomainResult.Success(cached)
            }
            val inFlight = checkNotNull(entry)
            if (isProducer) {
                try {
                    val dsResult = datasource.searchFilterOptions(currentSession, query)
                    val result = if (readSession(query.serverId)?.fingerprint() != expectedFingerprint) {
                        supersededSessionFailure("Search filter options were superseded by a session change.")
                    } else {
                        when (dsResult) {
                            is DatasourceResult.Success -> DomainResult.Success(dsResult.value)
                            is DatasourceResult.Failure -> DomainResult.Failure(dsResult.error.toDomainError())
                        }
                    }
                    withContext(NonCancellable) {
                        filterOptionsMutex.withLock {
                            if (inFlightFilterOptions[key] === inFlight) {
                                inFlightFilterOptions.remove(key)
                            }
                            val currentGeneration = filterOptionsServerGeneration[query.serverId] ?: 0L
                            if (result is DomainResult.Success && currentGeneration == inFlight.generation) {
                                filterOptionsCache[key] = CachedFilterOptions(
                                    value = result.value,
                                    cachedAtEpochMs = clock(),
                                )
                            }
                        }
                        inFlight.result.complete(result)
                    }
                    return result
                } catch (error: CancellationException) {
                    withContext(NonCancellable) {
                        filterOptionsMutex.withLock {
                            if (inFlightFilterOptions[key] === inFlight) {
                                inFlightFilterOptions.remove(key)
                            }
                        }
                        inFlight.result.cancel(error)
                    }
                    throw error
                } catch (error: Throwable) {
                    withContext(NonCancellable) {
                        filterOptionsMutex.withLock {
                            if (inFlightFilterOptions[key] === inFlight) {
                                inFlightFilterOptions.remove(key)
                            }
                        }
                        inFlight.result.completeExceptionally(error)
                    }
                    throw error
                }
            } else {
                try {
                    val result = inFlight.result.await()
                    if (readSession(query.serverId)?.fingerprint() != expectedFingerprint) {
                        return supersededSessionFailure("Search filter options were superseded by a session change.")
                    }
                    return result
                } catch (error: CancellationException) {
                    if (!currentCoroutineContext().isActive) throw error
                    val refreshedSession = readSession(query.serverId)
                    if (refreshedSession == null || refreshedSession.fingerprint() != expectedFingerprint) {
                        return supersededSessionFailure("Search filter options were superseded by a session change.")
                    }
                    currentSession = refreshedSession
                }
            }
        }
    }

    private fun evictSearchFilterOptions(serverId: ServerId) {
        if (filterOptionsMutex.tryLock()) {
            try {
                evictSearchFilterOptionsLocked(serverId)
            } finally {
                filterOptionsMutex.unlock()
            }
        } else {
            refreshScope.launch(start = CoroutineStart.UNDISPATCHED) {
                filterOptionsMutex.withLock {
                    evictSearchFilterOptionsLocked(serverId)
                }
            }
        }
    }

    private fun evictSearchFilterOptionsLocked(serverId: ServerId) {
        filterOptionsServerGeneration[serverId] = (filterOptionsServerGeneration[serverId] ?: 0L) + 1L
        filterOptionsCache.keys.removeAll { it.scope.serverId == serverId }
        val evictedInFlight = inFlightFilterOptions.entries
            .filter { it.key.scope.serverId == serverId }
            .map { it.key to it.value }
        evictedInFlight.forEach { (key, entry) ->
            inFlightFilterOptions.remove(key)
            entry.result.cancel(CancellationException("Session updated for server ${serverId.value}"))
        }
    }

    private data class FilterOptionsCacheKey(
        val scope: CacheScope,
        val sessionFingerprint: SessionFingerprint,
    )

    private data class CachedFilterOptions(
        val value: SearchFilterOptions,
        val cachedAtEpochMs: Long,
    )

    private class InFlightFilterOptions(
        val generation: Long,
        val result: CompletableDeferred<DomainResult<SearchFilterOptions>> = CompletableDeferred(),
    )

    /**
     * 详情仍是**每次进入都回源**的端点（ADR-0056 沿用 ADR-0041 的实时语义，不设新鲜窗口、不做 SWR）。
     * 本轮新增的只是「成功后把整份详情写进缓存」这一步，供下次进入时 [cachedDetail] 垫首屏。
     *
     * 写失败不影响本次返回：详情已经拿到了，缓存写不进去只是下次少一次首屏加速。
     * 但**不静默吞掉**——记一条 Warning，否则「缓存一直没生效」将无从排查（AGENTS.md 错误处理原则）。
     */
    override suspend fun details(ref: MediaRef): DomainResult<MediaDetail> = withStorageErrorMapping(storageContext) {
        val authVersion = authSessionLifecycle.currentVersion(ref.serverId)
        val session = readSession(ref.serverId) ?: return@withStorageErrorMapping unauthorized(ref.serverId)
        if (!authSessionLifecycle.isCurrent(ref.serverId, authVersion)) {
            return@withStorageErrorMapping unauthorized(ref.serverId)
        }
        refreshDetail(session, CacheScope(ref.serverId, session.user.id), ref, authVersion).result
    }

    override fun observeDetails(ref: MediaRef): Flow<Resource<MediaDetail>> = observeRealtimeResource(
        serverId = ref.serverId,
        observeCached = { scope -> cacheSnapshots.observeCachedDetail(scope, ref) },
        readCached = { scope -> cacheSnapshots.readCachedDetail(scope, ref) },
        refresh = { session, scope -> refreshDetail(session, scope, ref) },
        applyEffectiveUserStates = { scope, detail -> cacheSnapshots.applyEffectiveUserStates(scope, detail) },
        observeEffectiveUserStates = { scope, detail -> cacheSnapshots.observeEffectiveUserStates(scope, detail) },
    )

    private suspend fun refreshDetail(
        session: DatasourceAuthSession,
        scope: CacheScope,
        ref: MediaRef,
        expectedAuthVersion: Long? = null,
    ): RealtimeRefresh<MediaDetail> {
        val writeEpoch = sqlCacheLifecycle.currentWriteEpoch(scope)
        return when (val result = datasource.details(session, ref)) {
            is DatasourceResult.Success -> {
                val responseReceivedAtEpochMs = clock()
                when (
                    val outcome = writes.writeCachedDetail(
                        scope = scope,
                        expectedFingerprint = session.fingerprint(),
                        expectedWriteEpoch = writeEpoch,
                        ref = ref,
                        detail = result.value,
                        responseReceivedAtEpochMs = responseReceivedAtEpochMs,
                        canCommit = {
                            expectedAuthVersion == null || authSessionLifecycle.isCurrent(ref.serverId, expectedAuthVersion)
                        },
                    )
                ) {
                    is CacheWriteOutcome.Committed -> RealtimeRefresh(
                        result = DomainResult.Success(result.value),
                        committedAtEpochMs = outcome.committedAtEpochMs,
                    )
                    CacheWriteOutcome.Failed -> RealtimeRefresh(
                        result = DomainResult.Success(result.value),
                        committedAtEpochMs = null,
                    )
                    CacheWriteOutcome.Rejected -> RealtimeRefresh(
                        DomainResult.Failure(
                            DomainError.ExternalFailure("Detail result was superseded before cache commit.", superseded = true),
                        ),
                        committedAtEpochMs = null,
                    )
                }
            }
            is DatasourceResult.Failure -> RealtimeRefresh(
                result = DomainResult.Failure(result.error.toDomainError()),
                committedAtEpochMs = null,
            )
        }
    }

    /**
     * 条目级完整详情缓存读（ADR-0056）。零网络、按主键直取，与 [cachedSummary] 同构。
     *
     * 三种「本地没有可信内容」一律返回 `NotFound`，差别只在日志：
     * - 行不存在（这个条目没被打开过）
     * - `payload_version` 与当前 [CachedMediaDetailPayload.VERSION] 不等（结构已经不认了）
     * - 反序列化失败（行确实坏了）
     */
    override suspend fun cachedDetail(ref: MediaRef): DomainResult<MediaDetail> = withStorageErrorMapping(storageContext) {
        withNewTrace {
            val scope = readCacheScope(ref.serverId)
                ?: return@withNewTrace unauthorized<MediaDetail>(ref.serverId)
            when (val read = cacheSnapshots.readCachedDetail(scope, ref)) {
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

    override fun captureCacheGeneration(serverId: ServerId, userId: UserId): Any =
        sqlCacheLifecycle.currentReadGeneration(CacheScope(serverId, userId))

    override suspend fun readFresh(seriesRef: MediaRef, userId: UserId): MediaDetail? =
        withContext(storageContext) {
            val scope = CacheScope(seriesRef.serverId, userId)
            when (val read = cacheSnapshots.readCachedDetail(scope, seriesRef)) {
                is CacheRead.Hit -> {
                    if (isStale(read.lastLoadedAtEpochMs, cacheMaxAgeMs)) {
                        logCacheResult(
                            operation = cachedDetailOperation,
                            serverId = seriesRef.serverId,
                            cacheResult = LogContext.CACHE_RESULT_HIT_STALE,
                        )
                        null
                    } else {
                        logCacheResult(
                            operation = cachedDetailOperation,
                            serverId = seriesRef.serverId,
                            cacheResult = LogContext.CACHE_RESULT_HIT_FRESH,
                        )
                        read.value
                    }
                }
                is CacheRead.Corrupt -> {
                    logCacheResult(
                        operation = cachedDetailOperation,
                        serverId = seriesRef.serverId,
                        cacheResult = LogContext.CACHE_RESULT_MISS,
                        corruptReason = read.reason,
                    )
                    null
                }
                CacheRead.Miss -> {
                    logCacheResult(
                        operation = cachedDetailOperation,
                        serverId = seriesRef.serverId,
                        cacheResult = LogContext.CACHE_RESULT_MISS,
                    )
                    null
                }
            }
        }

    override suspend fun writeFullSeriesDetailIfSessionMatches(
        session: DatasourceAuthSession,
        seriesRef: MediaRef,
        fullDetail: MediaDetail,
        expectedGeneration: Any?,
        canCommit: () -> Boolean,
    ): Boolean = withContext(storageContext) {
        val scope = CacheScope(seriesRef.serverId, session.user.id)
        val writeEpoch = (expectedGeneration as? SqlCacheLifecycle.ReadGeneration)
            ?.let(SqlCacheLifecycle::WriteEpoch)
            ?: sqlCacheLifecycle.currentWriteEpoch(scope)
        val responseReceivedAtEpochMs = clock()
        writes.writeCachedDetail(
            scope = scope,
            expectedFingerprint = session.fingerprint(),
            expectedWriteEpoch = writeEpoch,
            ref = seriesRef,
            detail = fullDetail,
            responseReceivedAtEpochMs = responseReceivedAtEpochMs,
            canCommit = {
                (expectedGeneration !is SqlCacheLifecycle.ReadGeneration ||
                    sqlCacheLifecycle.isCurrentReadGeneration(scope, expectedGeneration)) &&
                    canCommit()
            },
        ) is CacheWriteOutcome.Committed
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
    override suspend fun cachedSummary(ref: MediaRef): DomainResult<MediaItem> = withStorageErrorMapping(storageContext) {
        withNewTrace {
            val scope = readCacheScope(ref.serverId)
                ?: return@withNewTrace unauthorized<MediaItem>(ref.serverId)
            when (val read = cacheSnapshots.readCachedMediaSummary(scope, ref)) {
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
    override suspend fun personDetails(ref: PersonRef): DomainResult<PersonDetail> = withStorageErrorMapping(storageContext) {
        val session = readSession(ref.serverId) ?: return@withStorageErrorMapping unauthorized(ref.serverId)
        refreshPersonDetail(session, CacheScope(ref.serverId, session.user.id), ref).result
    }

    override fun observePersonDetails(ref: PersonRef): Flow<Resource<PersonDetail>> = observeRealtimeResource(
        serverId = ref.serverId,
        observeCached = { scope -> cacheSnapshots.observeCachedPersonDetail(scope, ref) },
        readCached = { scope -> cacheSnapshots.readCachedPersonDetail(scope, ref) },
        refresh = { session, scope -> refreshPersonDetail(session, scope, ref) },
        applyEffectiveUserStates = { scope, detail -> cacheSnapshots.applyEffectiveUserStates(scope, detail) },
        observeEffectiveUserStates = { scope, detail -> cacheSnapshots.observeEffectiveUserStates(scope, detail) },
    )

    private suspend fun refreshPersonDetail(
        session: DatasourceAuthSession,
        scope: CacheScope,
        ref: PersonRef,
    ): RealtimeRefresh<PersonDetail> {
        val writeEpoch = sqlCacheLifecycle.currentWriteEpoch(scope)
        return when (val result = datasource.personDetails(session, ref)) {
            is DatasourceResult.Success -> {
                val responseReceivedAtEpochMs = clock()
                when (val outcome = writes.writeCachedPersonDetail(scope, session.fingerprint(), writeEpoch, ref, result.value, responseReceivedAtEpochMs)) {
                    is CacheWriteOutcome.Committed -> RealtimeRefresh(
                        result = DomainResult.Success(result.value),
                        committedAtEpochMs = outcome.committedAtEpochMs,
                    )
                    CacheWriteOutcome.Failed -> RealtimeRefresh(
                        result = DomainResult.Success(result.value),
                        committedAtEpochMs = null,
                    )
                    CacheWriteOutcome.Rejected -> RealtimeRefresh(
                        DomainResult.Failure(
                            DomainError.ExternalFailure("Person detail result was superseded before cache commit.", superseded = true),
                        ),
                        committedAtEpochMs = null,
                    )
                }
            }
            is DatasourceResult.Failure -> RealtimeRefresh(
                result = DomainResult.Failure(result.error.toDomainError()),
                committedAtEpochMs = null,
            )
        }
    }

    /**
     * 人物级完整详情缓存读（ADR-0059）。零网络、按主键直取，与 [cachedDetail] 同构。
     *
     * 三种「本地没有可信内容」一律返回 `NotFound`，差别只在日志：行不存在（这个人物没被打开过）、
     * `payload_version` 与当前 [CachedPersonDetailPayload.VERSION] 不等、反序列化失败。
     */
    override suspend fun cachedPersonDetail(ref: PersonRef): DomainResult<PersonDetail> = withStorageErrorMapping(storageContext) {
        withNewTrace {
            val scope = readCacheScope(ref.serverId)
                ?: return@withNewTrace unauthorized<PersonDetail>(ref.serverId)
            when (val read = cacheSnapshots.readCachedPersonDetail(scope, ref)) {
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

    override suspend fun setFavorite(ref: MediaRef, favorite: Boolean): DomainResult<Unit> = withStorageErrorMapping(storageContext) {
        // 写入口与同文件全部读路径同一口径：自建 trace（有则复用、无则新建），使本地的入队留证日志
        // （`PendingOperationStore.logEnqueued`）与来源变更广播落在同一个操作节点。此前漏包，该日志在
        // 查看器里是没有父节点的素行——真机实测两处写入口（本处与 `RealMediaUserDataUseCase.writeWatchState`）
        // 贡献了剩余 10 条素行中的 3 条。嵌套顺序沿用 `cachedDetail` / `cachedSummary` 的既有写法：
        // 错误映射在外、trace 在内。
        withNewTrace {
            val store = pendingOperationStore
                ?: return@withNewTrace DomainResult.Failure(
                    DomainError.StorageFailure("Pending operation store is not configured."),
                )
            val deletionEpoch = store.currentDeletionEpoch(ref.serverId.value)
            val session = readSession(ref.serverId) ?: return@withNewTrace unauthorized(ref.serverId)
            val enqueued = store.enqueueIfCurrent(
                PendingOperationInput(
                    serverId = session.serverId.value,
                    userId = session.user.id.value,
                    entityId = ref.mediaId.value,
                    kind = PendingOperationKind.SetFavorite,
                    payload = favorite.toString(),
                ),
                expectedDeletionEpoch = deletionEpoch,
            ) {
                // 回调在存储块内、事务提交之后执行（ADR-0051 v1.2 §3.2 手段 1）：调用方此刻被取消
                // 也丢不掉这条通知，而它拿不到返回值、不会用旧结果覆盖新状态。
                dataChangeBus.emit(DataChangeEvent.FavoriteChanged(ref, favorite))
            }
            if (enqueued == null) return@withNewTrace unauthorized(ref.serverId)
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
            val writeEpoch = sqlCacheLifecycle.currentWriteEpoch(scope)
            writeItemLibraryAttribution(
                scope = scope,
                expectedFingerprint = session.fingerprint(),
                expectedWriteEpoch = writeEpoch,
                entries = entries,
            )
        }
    }

    private fun supersededSessionFailure(message: String): DomainResult.Failure = DomainResult.Failure(
        DomainError.ExternalFailure(message, superseded = true),
    )

    private fun supersededAttributionFailure(): DomainResult.Failure =
        supersededSessionFailure("Item library attribution result was superseded before commit.")

    private enum class AttributionWriteOutcome {
        Committed,
        RejectedBySession,
        RejectedByWriteEpoch,
    }

    private suspend fun writeItemLibraryAttribution(
        scope: CacheScope,
        expectedFingerprint: SessionFingerprint,
        expectedWriteEpoch: SqlCacheLifecycle.WriteEpoch,
        entries: Map<MediaId, LibraryId>,
    ): AttributionWriteOutcome {
        if (entries.isEmpty()) return AttributionWriteOutcome.Committed
        val now = clock()
        // CT.4：锁尝试的分类是固定常量；记录在进入取锁动作之前建好，日志在解锁之后才发。
        val writeLock = commits.beginCacheWriteLockAttempt(CacheWriteLockOperation.ItemLibraryAttribution)
        var outcome = AttributionWriteOutcome.RejectedBySession
        try {
            commits.runObservedCacheWriteLock(writeLock) {
                // 持锁后再次校验当前活跃会话指纹与缓存写代际，防止切号跨账号污染或清缓存后旧数据复活。
                if (readSession(scope.serverId)?.fingerprint() != expectedFingerprint) {
                    outcome = AttributionWriteOutcome.RejectedBySession
                    return@runObservedCacheWriteLock
                }
                if (!sqlCacheLifecycle.isCurrentWriteEpoch(scope, expectedWriteEpoch)) {
                    outcome = AttributionWriteOutcome.RejectedByWriteEpoch
                    return@runObservedCacheWriteLock
                }
                cache.transaction {
                    // 分批查询已有归属以去重（每批 <= 500 避开 SQLite 999 参数上限），单次事务内完成写入。
                    val existingByItemId = buildMap<String, String> {
                        entries.keys.map { it.value }.chunked(ATTRIBUTION_QUERY_CHUNK_SIZE).forEach { chunk ->
                            cache.itemLibraryAttributionQueries
                                .selectLibraryIdByItemIds(scope.serverId.value, scope.userId.value, chunk)
                                .executeAsList()
                                .forEach { row -> put(row.item_id, row.library_id) }
                        }
                    }
                    entries.forEach { (itemId, libraryId) ->
                        // 去重：已存在且归属未变，则跳过写入，避免无意义落库与缓存清理压力。
                        if (existingByItemId[itemId.value] == libraryId.value) return@forEach
                        cache.itemLibraryAttributionQueries.insertOrReplace(
                            server_id = scope.serverId.value,
                            user_id = scope.userId.value,
                            item_id = itemId.value,
                            library_id = libraryId.value,
                            cached_at_epoch_ms = now,
                        )
                    }
                }
                outcome = AttributionWriteOutcome.Committed
            }
        } finally {
            commits.emitCacheWriteLockAttempt(writeLock)
        }
        return outcome
    }

    // 解析条目所属顶层库（ADR-0035）：先查本地归属缓存，未命中再走数据源祖先链兜底，兜底结果写回缓存。
    // 无法解析时返回 Success(null)，由上层保留该条目（不误伤）。
    override suspend fun resolveItemLibraryId(ref: MediaRef): DomainResult<LibraryId?> = withStorageErrorMapping(storageContext) {
        val session = readSession(ref.serverId)
            ?: return@withStorageErrorMapping unauthorized(ref.serverId)
        val scope = CacheScope(ref.serverId, session.user.id)
        val expectedFingerprint = session.fingerprint()
        val cached = cache.itemLibraryAttributionQueries
            .selectByServerAndItem(scope.serverId.value, scope.userId.value, ref.mediaId.value)
            .executeAsOneOrNull()
        if (cached != null) {
            return@withStorageErrorMapping DomainResult.Success(LibraryId(cached))
        }
        val writeEpoch = sqlCacheLifecycle.currentWriteEpoch(scope)
        val result = datasource.resolveLibraryId(session, ref)
        if (readSession(ref.serverId)?.fingerprint() != expectedFingerprint) {
            return@withStorageErrorMapping supersededAttributionFailure()
        }
        when (result) {
            is DatasourceResult.Success -> {
                val libraryId = result.value
                if (libraryId != null) {
                    // 兜底解析成功且活跃会话未切换时才写回缓存，避免跨账号污染，后续该条目稳态零请求。
                    val writeOutcome = writeItemLibraryAttribution(scope, expectedFingerprint, writeEpoch, mapOf(ref.mediaId to libraryId))
                    if (writeOutcome == AttributionWriteOutcome.RejectedBySession) {
                        return@withStorageErrorMapping supersededAttributionFailure()
                    }
                }
                DomainResult.Success(libraryId)
            }
            is DatasourceResult.Failure -> DomainResult.Failure(result.error.toDomainError())
        }
    }

    // 批量解析条目所属顶层库（ADR-0035）：单次读会话 + 分块批量读本地归属缓存 + 仅对未命中条目做有界并发回源
    // + 单次写锁事务落库。单条语义与 [resolveItemLibraryId] 完全等价。
    override suspend fun resolveItemLibraryIds(
        serverId: ServerId,
        itemIds: Set<MediaId>,
    ): DomainResult<Map<MediaId, DomainResult<LibraryId?>>> {
        if (itemIds.isEmpty()) return DomainResult.Success(emptyMap())
        return withStorageErrorMapping(storageContext) {
            val session = readSession(serverId)
                ?: return@withStorageErrorMapping unauthorized(serverId)
            val scope = CacheScope(serverId, session.user.id)
            val expectedFingerprint = session.fingerprint()
            val cachedById = LinkedHashMap<MediaId, LibraryId>()
            // 按 500 分块：SQLite 旧版本（Android < 3.32）单条语句绑定参数上限为 999，
            // 叠加 server_id/user_id 后 500 留足安全余量，且分块不截断、不改变语义。
            itemIds.map { it.value }.chunked(ATTRIBUTION_QUERY_CHUNK_SIZE).forEach { chunk ->
                cache.itemLibraryAttributionQueries
                    .selectLibraryIdByItemIds(scope.serverId.value, scope.userId.value, chunk)
                    .executeAsList()
                    .forEach { row -> cachedById[MediaId(row.item_id)] = LibraryId(row.library_id) }
            }

            val missedIds = ArrayList<MediaId>()
            for (itemId in itemIds) {
                if (itemId !in cachedById) {
                    missedIds += itemId
                }
            }

            val resolvedById = HashMap<MediaId, DomainResult<LibraryId?>>(missedIds.size)
            if (missedIds.isNotEmpty()) {
                val writeEpoch = sqlCacheLifecycle.currentWriteEpoch(scope)
                val semaphore = Semaphore(attributionResolveConcurrency)
                val resolvedFromDatasource = coroutineScope {
                    missedIds.map { itemId ->
                        async {
                            semaphore.withPermit {
                                val ref = MediaRef(serverId, itemId)
                                val resolved = when (val dsResult = datasource.resolveLibraryId(session, ref)) {
                                    is DatasourceResult.Success -> DomainResult.Success(dsResult.value)
                                    is DatasourceResult.Failure -> DomainResult.Failure(dsResult.error.toDomainError())
                                }
                                itemId to resolved
                            }
                        }
                    }.awaitAll()
                }
                if (readSession(serverId)?.fingerprint() != expectedFingerprint) {
                    return@withStorageErrorMapping supersededAttributionFailure()
                }
                val toCache = LinkedHashMap<MediaId, LibraryId>()
                for ((itemId, resolved) in resolvedFromDatasource) {
                    resolvedById[itemId] = resolved
                    if (resolved is DomainResult.Success) {
                        val libraryId = resolved.value
                        if (libraryId != null) {
                            toCache[itemId] = libraryId
                        }
                    }
                }
                if (toCache.isNotEmpty()) {
                    val writeOutcome = writeItemLibraryAttribution(scope, expectedFingerprint, writeEpoch, toCache)
                    if (writeOutcome == AttributionWriteOutcome.RejectedBySession) {
                        return@withStorageErrorMapping supersededAttributionFailure()
                    }
                }
            }

            val results = LinkedHashMap<MediaId, DomainResult<LibraryId?>>(itemIds.size)
            for (itemId in itemIds) {
                val cached = cachedById[itemId]
                results[itemId] = if (cached != null) {
                    DomainResult.Success(cached)
                } else {
                    resolvedById.getValue(itemId)
                }
            }

            DomainResult.Success(results)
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
            commits.measuredExecute(CacheParticipationSite.Load, identity, intent) { commitIfCurrent, participation ->
                val writeEpoch = sqlCacheLifecycle.currentWriteEpoch(snapshot.scope)
                refresh(
                    CacheRefreshContext(
                        snapshot = snapshot,
                        cacheKey = key,
                        commitIfCurrent = commitIfCurrent,
                        writeEpoch = writeEpoch,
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
                observeCached = { scope, key -> cacheSnapshots.observeCachedPersonList(scope, key) },
                readCached = { scope, key -> cacheSnapshots.readCachedPersonList(scope, key) },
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
            observeCached = { scope, key -> if (membership.isMembershipProjectionInitialized(scope)) cacheSnapshots.observeDerivedItems(scope, query, key, DerivedListKind.Favorites) else cacheSnapshots.observeCachedItems(scope, key) },
            readCached = { scope, key -> if (membership.isMembershipProjectionInitialized(scope)) cacheSnapshots.readDerivedItems(scope, query, key, DerivedListKind.Favorites) else cacheSnapshots.readCachedItems(scope, key) },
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
            cacheSnapshots.observeCachedMediaSummary(scope, ref)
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
                commits.commitOrReject(context, CommitWritePath.People, people) { timing ->
                    writes.writeCachedPersonList(context.snapshot.scope, context.cacheKey, people, timing)
                }
            }
            is DatasourceResult.Failure -> DomainResult.Failure(result.error.toDomainError())
        }
    }


    private fun <T> RealtimeState<T>.toResource(): Resource<T> = when (val state = revalidation) {
        is RealtimeRevalidation.Succeeded -> Resource(
            value = state.value,
            origin = Resource.Origin.Server,
            lastLoadedAt = state.loadedAt,
            isRevalidating = false,
            lastFailure = null,
        )
        RealtimeRevalidation.Running -> {
            val hit = (snapshot as? CacheRead.Hit<T>) ?: retainedHit
            if (hit != null) {
                Resource(
                    value = hit.value,
                    origin = Resource.Origin.Cache,
                    lastLoadedAt = Instant.fromEpochMilliseconds(hit.lastLoadedAtEpochMs),
                    isRevalidating = true,
                    lastFailure = null,
                )
            } else {
                Resource(
                    value = null,
                    origin = Resource.Origin.None,
                    lastLoadedAt = null,
                    isRevalidating = true,
                    lastFailure = null,
                )
            }
        }
        is RealtimeRevalidation.Failed -> {
            val hit = (snapshot as? CacheRead.Hit<T>) ?: retainedHit
            if (hit != null) {
                Resource(
                    value = hit.value,
                    origin = Resource.Origin.Cache,
                    lastLoadedAt = Instant.fromEpochMilliseconds(hit.lastLoadedAtEpochMs),
                    isRevalidating = false,
                    lastFailure = state.error,
                )
            } else {
                Resource(
                    value = null,
                    origin = Resource.Origin.None,
                    lastLoadedAt = null,
                    isRevalidating = false,
                    lastFailure = state.error,
                )
            }
        }
        RealtimeRevalidation.Idle -> when (val read = snapshot) {
            is CacheRead.Hit -> Resource(
                value = read.value,
                origin = Resource.Origin.Cache,
                lastLoadedAt = Instant.fromEpochMilliseconds(read.lastLoadedAtEpochMs),
                isRevalidating = false,
                lastFailure = null,
            )
            CacheRead.Miss -> {
                val hit = retainedHit
                if (hit != null) {
                    Resource(
                        value = hit.value,
                        origin = Resource.Origin.Cache,
                        lastLoadedAt = Instant.fromEpochMilliseconds(hit.lastLoadedAtEpochMs),
                        isRevalidating = false,
                        lastFailure = DomainError.NotFound("Cached detail snapshot is no longer available."),
                    )
                } else {
                    Resource(
                        value = null,
                        origin = Resource.Origin.None,
                        lastLoadedAt = null,
                        isRevalidating = false,
                        lastFailure = DomainError.NotFound("Cached detail snapshot is no longer available."),
                    )
                }
            }
            is CacheRead.Corrupt -> {
                val hit = retainedHit
                if (hit != null) {
                    Resource(
                        value = hit.value,
                        origin = Resource.Origin.Cache,
                        lastLoadedAt = Instant.fromEpochMilliseconds(hit.lastLoadedAtEpochMs),
                        isRevalidating = false,
                        lastFailure = DomainError.Validation(read.reason),
                    )
                } else {
                    Resource(
                        value = null,
                        origin = Resource.Origin.None,
                        lastLoadedAt = null,
                        isRevalidating = false,
                        lastFailure = DomainError.Validation(read.reason),
                    )
                }
            }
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

    private fun <T> Flow<Resource<T>>.retainResourceOnFailure(
        canRetain: suspend () -> Boolean = { true },
    ): Flow<Resource<T>> {
        var lastResource: Resource<T>? = null
        return onEach { resource -> lastResource = resource }
            .catch { error ->
                if (error is CancellationException) throw error
                val failure = DomainError.StorageFailure(
                    "Media repository storage failure.",
                    error.message,
                )
                val retainable = try {
                    canRetain()
                } catch (checkError: CancellationException) {
                    throw checkError
                } catch (_: Throwable) {
                    false
                }
                emit(
                    lastResource?.takeIf { retainable && it.value != null }
                        ?.copy(isRevalidating = false, lastFailure = failure)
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

    private fun <T> cacheOnlyMiss(): DomainResult<T> =
        DomainResult.Failure(DomainError.NotFound("Not found"))

    // --- Cache write + network refresh ---

    private suspend fun refreshLibraries(query: LibraryQuery, context: CacheRefreshContext): DomainResult<List<LibrarySummary>> {
        return when (val result = datasource.libraries(context.snapshot.session, query)) {
            is DatasourceResult.Success -> {
                val responseReceivedAtEpochMs = clock()
                commits.commitOrReject(context, CommitWritePath.Libraries, result.value) { timing ->
                    writes.writeCachedLibraries(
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
                commits.commitOrReject(context, CommitWritePath.Items, result.value.items) { timing ->
                    writes.writeCachedItems(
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
                commits.commitOrReject(context, CommitWritePath.Items, result.value.items) { timing ->
                    writes.writeCachedItems(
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
                commits.commitOrReject(context, CommitWritePath.Items, items) { timing ->
                    writes.writeCachedItems(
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

    private suspend fun refreshGenres(query: GenreQuery, context: CacheRefreshContext): DomainResult<List<Genre>> {
        return when (val result = datasource.genres(context.snapshot.session, query)) {
            is DatasourceResult.Success -> {
                commits.commitOrReject(context, CommitWritePath.Genres, result.value) { timing ->
                    writes.writeCachedGenres(context.snapshot.scope, query.libraryId, context.cacheKey, result.value, timing)
                }
            }
            is DatasourceResult.Failure -> DomainResult.Failure(result.error.toDomainError())
        }
    }

    // --- Session resolution (same as old RealMediaRepository) ---

    private suspend fun readCacheScope(serverId: ServerId): CacheScope? =
        readSession(serverId)?.let { session -> CacheScope(serverId, session.user.id) }

    private suspend fun readSession(serverId: ServerId): DatasourceAuthSession? {
        return readStoredSession(serverId, settingsStore, tokenStore)
    }

    private data class CacheReadIdentity(
        val cache: CacheIdentity,
        val session: SessionFingerprint,
        val generation: SqlCacheLifecycle.ReadGeneration,
    )

    private data class RealtimeState<T>(
        val snapshot: CacheRead<T>,
        val retainedHit: CacheRead.Hit<T>?,
        val revalidation: RealtimeRevalidation<T>,
    )

    private sealed interface RealtimeRevalidation<out T> {
        data object Idle : RealtimeRevalidation<Nothing>
        data object Running : RealtimeRevalidation<Nothing>
        data class Succeeded<T>(val value: T, val loadedAt: Instant) : RealtimeRevalidation<T>
        data class Failed(val error: DomainError) : RealtimeRevalidation<Nothing>
    }

    private data class RealtimeRefresh<T>(
        val result: DomainResult<T>,
        val committedAtEpochMs: Long? = null,
    )

    private data class UnpersistedFallback<T>(
        val serverValue: T,
        val loadedAtEpochMs: Long,
        val baselinePersistedEpochMs: Long?,
    )

    private sealed interface AccountOwnership {
        data object SameAccount : AccountOwnership
        data object AccountChangedOrMissing : AccountOwnership
        data class StorageError(val error: Throwable) : AccountOwnership
    }

    private fun sessionVerificationStorageFailure(): DomainError.StorageFailure =
        DomainError.StorageFailure("Failed to verify active session from local storage.")

    companion object {
        // 单条 selectLibraryIdByItemIds 语句的 item_id 分块上限（远低于 SQLite 999 参数上限）。
        internal const val ATTRIBUTION_QUERY_CHUNK_SIZE = 500
        // 冷缓存归属回源的默认并发上限（6~8 区间，避免压垮媒体服务器连接池）。
        internal const val DEFAULT_ATTRIBUTION_RESOLVE_CONCURRENCY = 8
    }
}
