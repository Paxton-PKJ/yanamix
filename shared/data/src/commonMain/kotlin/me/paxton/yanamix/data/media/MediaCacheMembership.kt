package me.paxton.yanamix.data.media

import me.paxton.yanamix.data.cache.ItemCacheSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import me.paxton.yanamix.data.cache.CacheRead
import me.paxton.yanamix.data.cache.CacheScope
import me.paxton.yanamix.data.cache.MediaMembershipStore
import me.paxton.yanamix.data.cache.MembershipSyncWatermark
import me.paxton.yanamix.data.cache.MediaSyncWatermark
import me.paxton.yanamix.data.cache.SqlCacheLifecycle
import me.paxton.yanamix.data.cache.cachedMediaJson
import me.paxton.yanamix.data.cache.toPayload
import me.paxton.yanamix.data.toDomainError
import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.datasource.api.DatasourceError
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.api.MediaDatasource
import me.paxton.yanamix.datasource.api.PagedResult
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainErrorCode
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.media.PageRequest
import me.paxton.yanamix.domain.media.SearchResult
import me.paxton.yanamix.domain.repository.CachedContentKind
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogDomain
import me.paxton.yanamix.platform.api.logging.LogEntry
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.logging.withNewTrace
import me.paxton.yanamix.platform.api.logging.withPageScope

internal class MediaCacheMembership(
    private val datasource: MediaDatasource,
    private val sqlCacheLifecycle: SqlCacheLifecycle,
    private val refreshScope: CoroutineScope,
    private val clock: () -> Long,
    private val logger: AppLogger?,
    private val storageContext: CoroutineContext,
    private val snapshots: MediaCacheSnapshots,
    private val writes: MediaCacheWrites,
    private val commits: MediaCacheCommitPipeline,
    private val readSession: suspend (ServerId) -> DatasourceAuthSession?,
    private val beforePublishMembershipReady: suspend (CacheScope) -> Unit = {},
    /**
     * 成员同步补齐未命中或不完整剧集详情（`datasource.details(session, seriesRef)`）时的并发上限。
     * 依据：Emby `loadDetails` 每部剧集在主请求之后会并行发起季+集 2 条 HTTP 请求，取 4 路剧集并发时
     * 峰值并发 HTTP 请求数为 8，与仓储既有的 `DEFAULT_ATTRIBUTION_RESOLVE_CONCURRENCY = 8` 扇出预算一致，
     * 避免冷登录多剧集同时扇出压垮媒体服务端或连接池；作为显式构造参数可由调用方与测试注入。
     */
    private val seriesHydrationConcurrency: Int = DEFAULT_SERIES_HYDRATION_CONCURRENCY,
) {
    init {
        require(seriesHydrationConcurrency > 0) {
            "seriesHydrationConcurrency must be positive, got $seriesHydrationConcurrency"
        }
    }

    private val cache = sqlCacheLifecycle.sqlCache
    private val json = cachedMediaJson

    private val membershipStateMutex = Mutex()
    @Volatile
    private var initializedMembershipScopes: MembershipScopes? = null
    private data class MembershipScopes(val generation: Any, val scopes: Set<CacheScope>)
    /**
     * Synchronizes the local membership projection (P5p.2, ADR-0069 §4.10). The full fetch,
     * hydration, and commit lifecycle executes inside a single [CacheInFlightCoordinator] slot
     * keyed by scope so overlapping syncs coalesce and stale/pre-clear fetches cannot commit.
     *
     * 唯一路径，无首次/增量分叉：每台服务器每次同步只拉 Resume 与收藏两份**完整清单**
     * （各自分页）+ 剧集 `Ids=` 批量补齐——零库枚举、零 MinDate 增量、零逐条 Ancestors
     * （旧形态的真机代价见 ADR-0069 §4.10 Problem）。
     */
    internal suspend fun synchronizeLibraryMembership(
        serverId: ServerId,
    ): DomainResult<Unit> = withStorageErrorMapping(storageContext) {
        val session = readSession(serverId) ?: return@withStorageErrorMapping unauthorized(serverId)
        val snapshot = SessionSnapshot(
            session = session,
            scope = CacheScope(serverId, session.user.id),
            fingerprint = session.fingerprint(),
        )
        val userKey = membershipCacheKey(snapshot.scope)
        val writeEpoch = sqlCacheLifecycle.currentWriteEpoch(snapshot.scope)
        val identity = CacheIdentity(
            serverId = snapshot.scope.serverId.value,
            userId = snapshot.scope.userId.value,
            kind = CachedContentKind.Browse.name,
            cacheKey = userKey,
            sessionScope = SessionCoordinationKey.of(snapshot.fingerprint),
            writeEpoch = WriteEpochCoordinationKey.of(writeEpoch),
        )
        val store = MediaMembershipStore(cache)
        commits.measuredExecute(
            CacheParticipationSite.Membership,
            identity,
            CacheRefreshIntent.ForceRefresh,
        ) { commitIfCurrent, participation ->
            val lists = when (val result = pullActivityLists(session)) {
                is DomainResult.Success -> result.value
                is DomainResult.Failure -> return@measuredExecute result
            }
            val hydrated = when (val result = hydrateMembershipEpisodes(snapshot, lists.items)) {
                is DomainResult.Success -> result.value
                is DomainResult.Failure -> return@measuredExecute result
            }
            var written = false
            val committed = commits.commitOrReject(
                context = CacheRefreshContext(
                    snapshot = snapshot,
                    cacheKey = userKey,
                    commitIfCurrent = commitIfCurrent,
                    kind = CachedContentKind.Browse,
                    intent = CacheRefreshIntent.ForceRefresh,
                    writeEpoch = writeEpoch,
                    participationTiming = participation,
                ),
                value = Unit,
                path = CommitWritePath.Membership,
                canCommit = { sqlCacheLifecycle.isCurrentWriteEpoch(snapshot.scope, writeEpoch) },
            ) { timing ->
                // 这条外层事务是本次尝试拥有的最外层事务，故它是第二层记录的归属者；里面那次
                // writeCachedItems 的事务与之嵌套，只贡献第三、四层，不另记一条第二层。
                writes.timingTransaction(timing) {
                    if (!sqlCacheLifecycle.isCurrentWriteEpoch(snapshot.scope, writeEpoch)) {
                        return@timingTransaction
                    }
                    hydrated.details.forEach { prepared ->
                        writes.writeCachedDetailRows(
                            snapshot.scope, prepared.detail.ref, prepared.detail,
                            prepared.payload, prepared.receivedAtEpochMs,
                        )
                    }
                    val removedMediaRoots = writes.writeCachedItems(
                        snapshot.scope,
                        userKey,
                        hydrated.items,
                        ItemCacheSource.Browse,
                        lists.receivedAtEpochMs,
                        replaceSnapshot = false,
                        retireAbsentContributions = true,
                        runScopeGc = false,
                        timing = timing,
                    )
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
                    // 成员替换完成后在同一事务内执行作用域 GC，使刚移出成员表且无其他根引用的条目立即可回收。
                    writes.runScopeMediaGc(snapshot.scope, timing, forceImageGc = removedMediaRoots)
                    written = true
                }
            }
            val result = if (committed is DomainResult.Success && !written) {
                DomainResult.Failure(
                    DomainError.ExternalFailure("Cache refresh result was superseded before commit."),
                )
            } else {
                committed
            }
            if (result is DomainResult.Success) {
                markMembershipProjectionInitialized(snapshot.scope, writeEpoch)
            }
            result
        }
    }

    private fun membershipCacheKey(scope: CacheScope): String =
        "membership:${scope.serverId.value}:${scope.userId.value}:user"

    /**
     * 拉取 Resume 与收藏两份**完整清单**（P5p.2，ADR-0069 §4.10；原 `fetchInitialUserMembership`
     * 去掉 initial 语义后的唯一同步取数路径）。两次 [fetchMembershipItems] 均不带任何
     * MinDate 参数。两份 id 集分别保留——对账用：收藏清单 = 服务器认定的收藏全集，
     * Resume 清单 = 服务器认定的续播全集；items 按 ref 去重合并。
     */
    private suspend fun pullActivityLists(session: DatasourceAuthSession): DomainResult<ActivityLists> {
        val watchHistoryTypes = setOf(MediaType.Movie, MediaType.Series, MediaType.Episode)
        val favoriteTypes = setOf(MediaType.Movie, MediaType.Series, MediaType.Season, MediaType.Episode)
        val (resume, favorites) = try {
            coroutineScope {
                val resumeDeferred = async {
                    when (val result = fetchMembershipItems(session, watchHistoryTypes, request = { datasource.watchHistory(session, it) })) {
                        is DomainResult.Success -> result.value
                        is DomainResult.Failure -> throw MembershipAbortException(result)
                    }
                }
                val favoritesDeferred = async {
                    when (val result = fetchMembershipItems(session, favoriteTypes, request = { query ->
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
                        is DomainResult.Failure -> throw MembershipAbortException(result)
                    }
                }
                resumeDeferred.await() to favoritesDeferred.await()
            }
        } catch (abort: MembershipAbortException) {
            currentCoroutineContext().ensureActive()
            return abort.failure
        }
        // 两份都是完整清单：serverDate 取最早（任一清单拉取期间发生的变更必须落在下次同步内），
        // receivedAt 取最晚（对账守卫的「响应到达时刻」不得早于任一清单的实际到达）。
        return DomainResult.Success(
            ActivityLists(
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
        val existing = snapshots.readCachedDetails(scope, episodes.map { it.ref })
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
        val episodesBySeries = normalized.filter { it.type == MediaType.Episode }.groupBy { requireNotNull(it.seriesRef) }
        val cachedSeries = snapshots.readCachedDetails(scope, episodesBySeries.keys)
        val missingSeries = episodesBySeries.entries.mapNotNull { (seriesRef, changed) ->
            val requiredIds = changed.map { it.ref.mediaId }.toSet()
            val cached = cachedSeries[seriesRef]
            if (cached !is CacheRead.Hit || !cached.value.coversMembershipEpisodes(requiredIds)) {
                seriesRef to requiredIds
            } else {
                null
            }
        }
        if (missingSeries.isNotEmpty()) {
            val semaphore = Semaphore(seriesHydrationConcurrency)
            val seriesWrites = try {
                coroutineScope {
                    missingSeries.map { (seriesRef, requiredIds) ->
                        async {
                            semaphore.withPermit {
                                val detail = when (val result = datasource.details(snapshot.session, seriesRef)) {
                                    is DatasourceResult.Success -> result.value
                                    is DatasourceResult.Failure ->
                                        throw MembershipAbortException(DomainResult.Failure(result.error.toDomainError()))
                                }
                                if (detail.ref != seriesRef || !detail.coversMembershipEpisodes(requiredIds)) {
                                    throw MembershipAbortException(membershipProtocolFailure(MembershipFailure.Series))
                                }
                                MembershipDetailWrite(detail, json.encodeToString(detail.toPayload()), clock())
                            }
                        }
                    }.awaitAll()
                }
            } catch (abort: MembershipAbortException) {
                currentCoroutineContext().ensureActive()
                return abort.failure
            }
            detailWrites += seriesWrites
        }
        return DomainResult.Success(MembershipHydration(normalized, detailWrites))
    }

    private fun membershipProtocolFailure(reason: MembershipFailure): DomainResult.Failure =
        DomainResult.Failure(
            DomainError.ResponseFailure(
                message = membershipFailureText(reason),
                code = when (reason) {
                    MembershipFailure.ActivityType -> DomainErrorCode.MembershipNonMediaItem
                    MembershipFailure.ForeignRef -> DomainErrorCode.MembershipForeignMediaRef
                    MembershipFailure.Details -> DomainErrorCode.MembershipIncompleteDetails
                    MembershipFailure.Series -> DomainErrorCode.MembershipMissingSeriesContext
                },
            ),
        )

    private fun membershipFailureText(reason: MembershipFailure): String = when (reason) {
        MembershipFailure.ActivityType -> "User activity synchronization returned a non-media item."
        MembershipFailure.ForeignRef -> "Membership synchronization returned a media reference from another server."
        MembershipFailure.Details -> "Episode detail hydration did not return the complete requested reference set."
        MembershipFailure.Series -> "Episode hydration is missing complete matching series context."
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

    internal suspend fun isMembershipProjectionInitialized(scope: CacheScope): Boolean {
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

    private suspend fun markMembershipProjectionInitialized(
        scope: CacheScope,
        writeEpoch: SqlCacheLifecycle.WriteEpoch,
    ) {
        // Volatile alone does not make set + scope atomic. Use the same lock as initial loading
        // so concurrent servers cannot lose each other's publication or race a stale initial read.
        val readable = membershipStateMutex.withLock {
            val currentMemoGeneration = sqlCacheLifecycle.membershipGeneration
            val epochCurrent = sqlCacheLifecycle.isCurrentWriteEpoch(scope, writeEpoch)
            // An unloaded memo stays unloaded: the committed row will be read on first demand.
            initializedMembershipScopes?.let { memo ->
                initializedMembershipScopes = if (epochCurrent && memo.generation === currentMemoGeneration) {
                    memo.copy(scopes = memo.scopes + scope)
                } else {
                    // A clear crossed this sync (either this scope or another scope that bumped
                    // the memo generation). Read committed state on next demand instead of
                    // publishing a scope into a stale memo.
                    null
                }
            }
            epochCurrent
        }
        // ADR-0069 §4.7：让已存活的列表订阅重选 SQL 上游。**这一行必须严格排在上面临界区之后**：
        // 就绪信号只是重选触发器，分支仍由 isMembershipProjectionInitialized 读取的状态决定，
        // 所以早发一格（memo 尚未写入就发信号）会让重选时仍读到旧备忘录 ⇒ 又选回 legacy 分支，
        // 而此后再没有第二个信号会到来 ⇒ 该订阅永久绑死 legacy，即本节要修的缺陷原样复现。
        // 发布与清除在 SqlCacheLifecycle 内以同一写代际原子协调，避免解锁后、发布前被当前作用域清除穿插导致重新发布旧 ready。
        if (readable) {
            beforePublishMembershipReady(scope)
            sqlCacheLifecycle.publishMembershipReady(scope, writeEpoch)
        }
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
                        DomainError.ResponseFailure(
                            message = "Membership response did not include HTTP Date.",
                            code = DomainErrorCode.MembershipMissingHttpDate,
                        ),
                    )
                    serverDate = serverDate?.let { minOf(it, date) } ?: date
                    if (result.value.items.isEmpty()) {
                        if (totalRecordCount != null && items.size < totalRecordCount!!) {
                            return DomainResult.Failure(
                                DomainError.ResponseFailure(
                                    message = "Membership page ended before TotalRecordCount was reached.",
                                    code = DomainErrorCode.MembershipIncompletePage,
                                ),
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
                    items = items,
                    serverDate = date,
                    receivedAtEpochMs = clock(),
                ),
            )
        } ?: DomainResult.Failure(
            DomainError.ResponseFailure(
                message = "Membership response did not include HTTP Date.",
                code = DomainErrorCode.MembershipMissingHttpDate,
            ),
        )
    }

    private data class MembershipFetch(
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
        val items: List<MediaItem>,
        val favoriteIds: Set<MediaId>,
        val resumableIds: Set<MediaId>,
        val serverDate: Instant,
        val receivedAtEpochMs: Long,
    )

    private class MembershipAbortException(val failure: DomainResult.Failure) : RuntimeException()

    companion object {
        /**
         * 成员同步剧集详情补齐的默认并发上限。
         * Emby `loadDetails` 每部剧集在首跳后并行发起季+集 2 条 HTTP 请求，4 路并发对应峰值 8 条并发请求，
         * 与 [CachingMediaRepository.DEFAULT_ATTRIBUTION_RESOLVE_CONCURRENCY] 保持同一连接池扇出预算。
         */
        internal const val DEFAULT_SERIES_HYDRATION_CONCURRENCY: Int = 4
    }

}

internal fun MediaDetail.coversMembershipEpisodes(requiredIds: Set<MediaId>): Boolean {
    if (type != MediaType.Series || episodes.size < requiredIds.size) return false
    val needsSeasonCounts = seasons.any { it.episodeCount != null && it.seasonNumber != null }
    val seenIds = HashSet<MediaId>(episodes.size)
    val countsBySeasonNumber = if (needsSeasonCounts) HashMap<Int, Int>() else null
    for (episode in episodes) {
        if (!seenIds.add(episode.id)) return false
        val seasonNumber = episode.seasonNumber
        if (countsBySeasonNumber != null && seasonNumber != null) {
            countsBySeasonNumber[seasonNumber] = (countsBySeasonNumber[seasonNumber] ?: 0) + 1
        }
    }
    if (!seenIds.containsAll(requiredIds)) return false
    if (countsBySeasonNumber == null) return true
    return seasons.all { season ->
        val expectedCount = season.episodeCount ?: return@all true
        val seasonNumber = season.seasonNumber ?: return@all true
        (countsBySeasonNumber[seasonNumber] ?: 0) == expectedCount
    }
}

private fun Instant.toSyncWatermark(): MembershipSyncWatermark {
    // HTTP Date has one-second precision (RFC 9110); subtracting one second overlaps the boundary.
    // The three P5 operations are set-to-value and idempotent (ADR-0068 §5), so this overlap has no cost.
    // A 404 can carry Date (ADR-0069 §3.2), but Date is committed only after this axis succeeds and lands.
    // P7.5: metadata/user two helpers merged — both axes take the same list serverDate since P5p.2.
    return MembershipSyncWatermark(this - 1.seconds)
}
