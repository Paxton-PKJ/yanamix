package me.paxton.yanamix.data.media

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import me.paxton.yanamix.data.cache.CacheRead
import me.paxton.yanamix.data.cache.CachedMediaDetailPayload
import me.paxton.yanamix.data.cache.CachedMediaAggregateVersion
import me.paxton.yanamix.data.cache.CachedMediaItemContribution
import me.paxton.yanamix.data.cache.CachedPersonDetailPayload
import me.paxton.yanamix.data.cache.CachedPersonListPayload
import me.paxton.yanamix.data.cache.CacheScope
import me.paxton.yanamix.data.cache.YanamixCache
import me.paxton.yanamix.data.cache.currentEpochMs
import me.paxton.yanamix.data.cache.decodeCachedStringList
import me.paxton.yanamix.data.cache.encodeCachedStringList
import me.paxton.yanamix.data.cache.toDomain
import me.paxton.yanamix.data.cache.toPayload
import me.paxton.yanamix.data.cache.toPersonListPayload
import me.paxton.yanamix.data.server.RealServerRepository
import me.paxton.yanamix.data.toDomainError
import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.datasource.api.DatasourceServerInfo
import me.paxton.yanamix.datasource.api.DatasourceAuthState
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.api.DatasourceUser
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
import me.paxton.yanamix.domain.media.GenreId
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
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogDomain
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.logging.currentPageScope
import me.paxton.yanamix.platform.api.logging.currentTraceId
import me.paxton.yanamix.platform.api.logging.pageScopeContextElement
import me.paxton.yanamix.platform.api.logging.withNewTrace
import me.paxton.yanamix.platform.api.logging.traceIdContextElement
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore

private fun String?.nonBlankOr(existing: String?): String? =
    takeUnless { it.isNullOrBlank() } ?: existing

class CachingMediaRepository internal constructor(
    private val datasource: MediaDatasource,
    private val cache: YanamixCache,
    private val settingsStore: SettingsStore,
    private val tokenStore: TokenStore,
    private val refreshScope: CoroutineScope,
    private val dataChangeBus: DataChangeBus,
    private val clock: () -> Long = { currentEpochMs() },
    private val cacheMaxAgeMs: Long = 12 * 60 * 60 * 1000L,
    private val logger: AppLogger? = null,
    private val inFlightCoordinator: CacheInFlightCoordinator = CacheInFlightCoordinator(),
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
) : MediaRepository, CachedMediaSummarySource {
    // A YanamixCache instance owns one SqlDriver. Different cache identities may fetch in parallel,
    // but SQLite/JDBC rejects overlapping transactions on that shared driver. This mutex protects
    // only cache writes; datasource/network work remains concurrent.
    private val cacheWriteMutex = Mutex()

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

    override suspend fun latest(query: MediaQuery): DomainResult<List<MediaItem>> = withStorageErrorMapping {
        // 缓存键带数据来源语义版本段（v4）：latest() 的数据源语义每次变更时递增该段，使旧缓存自然失效，
        // 不被新代码原样命中返回而导致变更在既有服务器上「不生效」。变更历史：
        //   v2：ADR-0036 将数据源从 /Items/Latest 切换为 /Users/{UserId}/Suggestions；
        //   v3：datasource 层对 Suggestions/回退结果新增按 query.mediaTypes 的客户端类型收敛
        //       （ADR-0025：Emby IncludeItemTypes 运行时不可靠，部分服务器仍返回文件夹/合集等非请求类型），
        //       v2 缓存里可能存有未收敛的杂类型条目，故递增使其失效。
        //   v4：ADR-0036 v1.4 实测 Suggestions 端点忽略 Fields、只回裸条目（缺 CommunityRating/
        //       OfficialRating/Genres），datasource 改为「Suggestions 取 Id → /Items?Ids= 两步补全」；
        //       v3 缓存里存的是缺评分/分级/题材的裸条目，故递增使其失效。
        //   v5：ADR-0040 v1.1 缓存表新增 episode_count / community_rating 列；v4 缓存行表无新列，
        //       读回的 episodeCount/communityRating 恒为 null，推荐轮播角标不显示，故递增使其失效。
        //   v6：ADR-0040 v1.2 集数角标语义修正——Series 改用 RecursiveItemCount（全季总集数），
        //       且查询 Fields 此前从未请求 ChildCount/RecursiveItemCount，v5 缓存行 episode_count 恒为 null，
        //       故递增使其失效。
        //   v7：ADR-0040 v1.3 评分新增 CriticRating fallback——latestDetail Fields 追加 CriticRating，且
        //       community_rating 存储值改为「CommunityRating ?: CriticRating/10」；v6 缓存行未应用 fallback，故递增使其失效。
        cachedLoad(
            operation = "获取推荐内容",
            kind = CachedContentKind.Latest,
            serverId = query.serverId,
            cachePolicy = query.cachePolicy,
            cacheKey = { scope -> query.latestCacheKey(scope) },
            readCached = { scope, key -> readCachedItems(scope, key) },
            refresh = { context -> refreshLatest(query, context) },
        )
    }

    /**
     * 继续观看（ADR-0052）。**缓存 + 永远重新校验**：`maxAgeMs = 0` 使命中即返回本地快照、
     * 同时无条件启动后台刷新，刷新成功经 `CachedContentRefreshed` 把服务器真值送回 UI。
     *
     * 为什么不用 12h TTL：现有 SWR 在**新鲜命中时根本不刷新**，那会让「已在别处看过」的进度
     * 最长 12 小时不更正——正是 ADR-0041 当初把本端点列为实时端点所要避免的。
     * TTL=0 把陈旧窗口压到一次网络往返，且**不引入任何可调时间常数**。
     */
    override suspend fun watchHistory(query: MediaQuery): DomainResult<List<MediaItem>> = withStorageErrorMapping {
        cachedLoad(
            operation = "获取继续观看",
            kind = CachedContentKind.WatchHistory,
            serverId = query.serverId,
            cachePolicy = query.cachePolicy,
            cacheKey = { scope -> query.watchHistoryCacheKey(scope) },
            readCached = { scope, key -> readCachedItems(scope, key) },
            refresh = { context -> refreshWatchHistory(query, context) },
            maxAgeMs = 0L,
        )
    }

    override suspend fun browse(query: MediaQuery): DomainResult<List<MediaItem>> = withStorageErrorMapping {
        cachedLoad(
            operation = "浏览媒体内容",
            kind = CachedContentKind.Browse,
            serverId = query.serverId,
            cachePolicy = query.cachePolicy,
            cacheKey = { scope -> query.browseCacheKey(scope) },
            readCached = { scope, key -> readCachedItems(scope, key) },
            refresh = { context -> refreshBrowse(query, context) },
        )
    }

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
     * （`maxAgeMs = 0`，与 [watchHistory] 同口径）：命中即返回本地快照、同时无条件后台刷新，
     * 刷新成功经 `CachedContentRefreshed` 把服务器真值送回收藏页 / 聚合收藏页。
     *
     * 两条路径**存在不同的表、发不同的事件 kind**：媒体路径落
     * `CachedMediaItem` + `CachedQueryResult`（发 `Favorites`），演员路径落 `CachedPersonList`
     * 整份 blob（发 `FavoritePeople`）。键沿用同一个 `favoritesCacheKey`——它本就把
     * `favoritePeople` 编进了键，故两者天然是不同快照。
     *
     * 媒体路径内部按 [MediaItem] 缓存、对外再包回 [SearchResult.Media]：datasource 映射
     * （`EmbyDatasource.favorites`）本就是 `toMediaItem(...).map { SearchResult.Media(it) }`，
     * 故包装是无损的。演员路径同理按 [PersonSearchItem] 缓存、对外包回 [SearchResult.Person]。
     */
    override suspend fun favorites(query: MediaQuery): DomainResult<List<SearchResult>> = withStorageErrorMapping {
        if (query.favoritePeople) return@withStorageErrorMapping favoritePeople(query)
        when (
            val result = cachedLoad(
                operation = "获取收藏列表",
                kind = CachedContentKind.Favorites,
                serverId = query.serverId,
                cachePolicy = query.cachePolicy,
                cacheKey = { scope -> query.favoritesCacheKey(scope) },
                readCached = { scope, key -> readCachedItems(scope, key) },
                refresh = { context -> refreshFavorites(query, context) },
                maxAgeMs = 0L,
            )
        ) {
            is DomainResult.Success -> DomainResult.Success(result.value.map { SearchResult.Media(it) })
            is DomainResult.Failure -> result
        }
    }

    /**
     * 演员收藏（ADR-0059）。与媒体路径同为「缓存 + 永远重新校验」。
     *
     * **此前这里有一句 `if (cachePolicy == CacheOnly) return cacheOnlyMiss()`，本轮删除。**
     * 它当初存在的理由是「一个不缓存的端点唯一诚实的答复就是显式 NotFound」——现在这条路有缓存了，
     * 那个理由随之消失。留着它会让 `CacheOnly` 在**有缓存**的情况下也返回 NotFound，
     * 即把「零网络保证」变成「零结果」，那才是新的雷。零网络现在由 [cachedLoad] 本身保证。
     */
    private suspend fun favoritePeople(query: MediaQuery): DomainResult<List<SearchResult>> =
        when (
            val result = cachedLoad(
                operation = "获取演员收藏",
                kind = CachedContentKind.FavoritePeople,
                serverId = query.serverId,
                cachePolicy = query.cachePolicy,
                cacheKey = { scope -> query.favoritesCacheKey(scope) },
                readCached = { scope, key -> readCachedPersonList(scope, key) },
                refresh = { context -> refreshFavoritePeople(query, context) },
                maxAgeMs = 0L,
            )
        ) {
            is DomainResult.Success -> DomainResult.Success(result.value.map { SearchResult.Person(it) })
            is DomainResult.Failure -> result
        }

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
        when (val result = datasource.details(session, ref)) {
            is DatasourceResult.Success -> {
                writeCachedDetail(CacheScope(ref.serverId, session.user.id), ref, result.value)
                DomainResult.Success(result.value)
            }
            is DatasourceResult.Failure -> DomainResult.Failure(result.error.toDomainError())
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
     * 不接 [cachedLoad]、不设新鲜窗口、不做 SWR、不发 `CachedContentRefreshed`）。
     * 本轮新增的只是「成功后把整份人物详情写进缓存」这一步，供下次进入时 [cachedPersonDetail] 垫首屏。
     *
     * 写失败不影响本次返回：详情已经拿到了，缓存写不进去只是下次少一次首屏加速。
     * 但**不静默吞掉**——记一条 Warning（AGENTS.md 错误处理原则）。
     */
    override suspend fun personDetails(ref: PersonRef): DomainResult<PersonDetail> = withStorageErrorMapping {
        val session = readSession(ref.serverId) ?: return@withStorageErrorMapping unauthorized(ref.serverId)
        when (val result = datasource.personDetails(session, ref)) {
            is DatasourceResult.Success -> {
                writeCachedPersonDetail(CacheScope(ref.serverId, session.user.id), ref, result.value)
                DomainResult.Success(result.value)
            }
            is DatasourceResult.Failure -> DomainResult.Failure(result.error.toDomainError())
        }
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
        val session = readSession(ref.serverId) ?: return@withStorageErrorMapping unauthorized(ref.serverId)
        when (val result = datasource.setFavorite(session, ref, favorite)) {
            is DatasourceResult.Success -> {
                cacheWriteMutex.withLock {
                    val existing = cache.cachedMediaUserStateQueries
                        .selectByMediaIds(session.serverId.value, session.user.id.value, listOf(ref.mediaId.value))
                        .executeAsOneOrNull()
                    cache.cachedMediaUserStateQueries.insertOrReplace(
                        server_id = session.serverId.value,
                        user_id = session.user.id.value,
                        media_id = ref.mediaId.value,
                        watched_status = existing?.watched_status,
                        playback_position_ms = existing?.playback_position_ms,
                        playback_duration_ms = existing?.playback_duration_ms,
                        last_played_epoch_ms = existing?.last_played_epoch_ms,
                        is_favorite = if (favorite) 1L else 0L,
                        cached_at_epoch_ms = clock(),
                    )
                }
                // 收藏写成功后广播，供当前未在栈顶的收藏页 / 详情页在下次可见时重读（见 ADR-0041）。
                dataChangeBus.emit(DataChangeEvent.FavoriteChanged(ref, favorite))
                DomainResult.Success(Unit)
            }
            is DatasourceResult.Failure -> DomainResult.Failure(result.error.toDomainError())
        }
    }

    // 条目归属缓存（ADR-0035）：itemId -> 顶层库 libraryId。
    // 主要来源——进库详情页 browse 整库 Series 的副产品批量写入（key 为 seriesId）。做去重写入：内容未变则不重复落库。
    override suspend fun cacheItemLibraryAttribution(
        serverId: ServerId,
        entries: Map<MediaId, LibraryId>,
    ) {
        if (entries.isEmpty()) return
        // 归因写入是成功 browse/resolve 后的可选缓存副作用。若调用期间 session 已被清除，
        // 必须跳过而不能写入无用户作用域的行，业务数据结果本身仍保持成功。
        val session = readSession(serverId) ?: return
        val scope = CacheScope(serverId, session.user.id)
        val now = clock()
        cacheWriteMutex.withLock {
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
        readCached: (CacheScope, String) -> CacheRead<T>,
        refresh: suspend (CacheRefreshContext) -> DomainResult<T>,
        /**
         * 该端点的新鲜窗口。缺省沿用类级 [cacheMaxAgeMs]（12h）。
         * 观看历史传 **0**：见 ADR-0052 §4——它不是阈值，而是「不设新鲜窗口」，
         * 使 [isStale] 恒为真 ⇒ 立刻返回缓存 + **无条件**后台刷新 + 刷新成功经
         * `CachedContentRefreshed` 回传，即「先显示本地已有内容，刷新完成后更新页面」。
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
        suspend fun coordinatedRefresh(intent: CacheRefreshIntent, notifyOnCommit: Boolean): DomainResult<T> =
            inFlightCoordinator.execute(identity, intent) { commitIfCurrent ->
                refresh(
                    CacheRefreshContext(
                        snapshot = snapshot,
                        cacheKey = key,
                        commitIfCurrent = commitIfCurrent,
                        notifyOnCommit = notifyOnCommit,
                        kind = kind,
                        intent = intent,
                    ),
                )
            }
        if (cachePolicy == CachePolicy.ForceRefresh) {
            logCacheResult(operation, serverId, LogContext.CACHE_RESULT_MISS, forceRefresh = true)
            return@withNewTrace coordinatedRefresh(CacheRefreshIntent.ForceRefresh, notifyOnCommit = false)
        }
        when (val read = readCached(snapshot.scope, key)) {
            is CacheRead.Hit -> {
                val stale = cachePolicy != CachePolicy.CacheOnly && isStale(snapshot.scope, key, maxAgeMs)
                if (stale) {
                    launchBackgroundRefresh(operation, serverId) {
                        coordinatedRefresh(CacheRefreshIntent.StaleRevalidate, notifyOnCommit = true)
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
                    coordinatedRefresh(CacheRefreshIntent.DefaultMiss, notifyOnCommit = false)
                }
            }
            CacheRead.Miss -> {
                if (cachePolicy == CachePolicy.CacheOnly) {
                    cacheOnlyMiss()
                } else {
                    logCacheResult(operation, serverId, LogContext.CACHE_RESULT_MISS)
                    coordinatedRefresh(CacheRefreshIntent.DefaultMiss, notifyOnCommit = false)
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
        refreshScope.launch(traceContext + pageContext) {
            try {
                val result = refresh()
                when (result) {
                    is DomainResult.Success -> {
                        // 成功时记日志，标记 refresh.status = success，供 UI 层识别并更新陈旧标签为"已刷新"。
                        logger?.log(
                            LogLevel.Debug,
                            tag = cacheLogTag,
                            message = "后台刷新成功，缓存已更新: $operation",
                            context = LogContext(
                                domain = LogDomain.Library,
                                operation = null, // 不影响父节点标题提取
                                extras = mapOf(
                                    LogContext.EXTRA_REFRESH_STATUS to LogContext.REFRESH_STATUS_SUCCESS,
                                ),
                            )
                        )
                    }
                    is DomainResult.Failure -> {
                        // 失败则记 Warning（陈旧数据已返回，但缓存持续陈旧影响后续请求，需告警）。
                        logger?.log(
                            LogLevel.Warning,
                            tag = cacheLogTag,
                            message = "后台刷新失败，继续使用陈旧数据: $operation, ${result.error}",
                            context = LogContext(
                                domain = LogDomain.Library,
                                operation = null, // 不影响父节点标题提取
                                extras = mapOf(
                                    LogContext.EXTRA_REFRESH_STATUS to LogContext.REFRESH_STATUS_FAILED,
                                    LogContext.EXTRA_REFRESH_ERROR to result.error.toString(),
                                ),
                            )
                        )
                    }
                }
            } catch (error: CancellationException) {
                throw error
            }
        }
    }

    // --- Cache read helpers ---

    private fun isStale(scope: CacheScope, cacheKey: String, maxAgeMs: Long): Boolean {
        val metadata = cache.cacheMetadataQueries.selectByKey(cacheKey, scope.serverId.value, scope.userId.value).executeAsOneOrNull()
            ?: return true
        // maxAgeMs == 0 时恒为真（同一毫秒内重复读也当作陈旧），即「永远重新校验」。
        return (clock() - metadata.last_refresh_epoch_ms) >= maxAgeMs || maxAgeMs == 0L
    }

    private fun readCachedLibraries(scope: CacheScope, cacheKey: String): CacheRead<List<LibrarySummary>> {
        val rows = cache.cachedLibraryQueries.selectByKey(cacheKey, scope.serverId.value, scope.userId.value).executeAsList()
        if (rows.isEmpty()) return emptyListIfSnapshotExists(scope, cacheKey)
        val libraryIds = rows.map { it.library_id }
        val allImages = cache.cachedMediaImageQueries.selectBySourceOwnerIds(
            scope.serverId.value, scope.userId.value, CachedImageOwnerKind.Library.name, cacheKey, libraryIds,
        ).executeAsList()
        val imagesByLibrary = allImages.groupBy { it.owner_id }
        val libraries = rows.map { row ->
            row.toDomain(imagesByLibrary[row.library_id].orEmpty())
                ?: return CacheRead.Corrupt("Cached library ${row.library_id} has an unparseable image kind.")
        }
        return CacheRead.Hit(libraries)
    }

    private fun readCachedItems(scope: CacheScope, cacheKey: String): CacheRead<List<MediaItem>> {
        val refs = cache.cachedQueryResultQueries.selectByKey(cacheKey, scope.serverId.value, scope.userId.value).executeAsList()
        if (refs.isEmpty()) return emptyListIfSnapshotExists(scope, cacheKey)
        val mediaIds = refs.map { it.media_id }
        val items = cache.cachedMediaItemQueries.selectByIds(scope.serverId.value, scope.userId.value, mediaIds).executeAsList()
        if (items.size != mediaIds.distinct().size) {
            // 成员表缺行：快照不自洽。不得只丢缺失的那几条冒充部分成功。
            return CacheRead.Corrupt(
                "Query snapshot references ${mediaIds.distinct().size} items but only ${items.size} rows exist.",
            )
        }
        val allImages = cache.cachedMediaImageQueries.selectBySourceOwnerIds(
            scope.serverId.value, scope.userId.value, CachedImageOwnerKind.Media.name, cacheKey, mediaIds,
        ).executeAsList()
        val userStates = cache.cachedMediaUserStateQueries
            .selectByMediaIds(scope.serverId.value, scope.userId.value, mediaIds)
            .executeAsList()
            .associateBy { it.media_id }
        val imagesByMedia = allImages.groupBy { it.owner_id }
        val itemsById = items.associateBy { it.media_id }
        val mapped = refs.map { ref ->
            val item = itemsById.getValue(ref.media_id)
            // null = 该行或其图片有不可接受的枚举/用户态值。整份快照作废，不返回部分成功，
            // 也不把损坏值默认成 Unknown / Primary / Unwatched / false。
            item.toDomain(imagesByMedia[ref.media_id].orEmpty(), userStates[ref.media_id])
                ?: return CacheRead.Corrupt(
                    "Cached item ${ref.media_id} has an unparseable type, image kind, watched_status, or no known favorite value.",
                )
        }
        return CacheRead.Hit(mapped)
    }

    /**
     * 按主键直取单条缓存摘要（ADR-0053）。行不存在 ⇒ [CacheRead.Miss]；行存在但值不可接受
     * （见 [me.paxton.yanamix.data.cache.toDomain]）⇒ [CacheRead.Corrupt]。
     * 图片按同一 `media_id` 取全部 kind，故 hero 的 Backdrop/Thumbnail/Primary 选择与真详情同源。
     */
    private fun readCachedMediaSummary(scope: CacheScope, ref: MediaRef): CacheRead<MediaItem> {
        val mediaId = ref.mediaId.value
        val row = cache.cachedMediaItemQueries
            .selectByIds(scope.serverId.value, scope.userId.value, listOf(mediaId))
            .executeAsOneOrNull()
            ?: return CacheRead.Miss
        val images = cache.cachedMediaImageQueries
            .selectByOwnerIds(
                scope.serverId.value, scope.userId.value, CachedImageOwnerKind.Media.name, listOf(mediaId),
            )
            .executeAsList()
        val userState = cache.cachedMediaUserStateQueries
            .selectByMediaIds(scope.serverId.value, scope.userId.value, listOf(mediaId))
            .executeAsOneOrNull()
        val item = row.toDomain(selectCanonicalImageRows(images)[mediaId].orEmpty(), userState)
            ?: return CacheRead.Corrupt(
                "Cached item $mediaId has an unparseable type, image kind, watched_status, or no known favorite value.",
            )
        return CacheRead.Hit(item)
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
            ?: return CacheRead.Miss
        if (row.payload_version != CachedMediaDetailPayload.VERSION) return CacheRead.Miss
        val payload = try {
            json.decodeFromString<CachedMediaDetailPayload>(row.payload)
        } catch (error: SerializationException) {
            return CacheRead.Corrupt("Cached detail ${ref.mediaId.value} payload failed to decode: ${error.message}")
        } catch (error: IllegalArgumentException) {
            return CacheRead.Corrupt("Cached detail ${ref.mediaId.value} payload is not valid: ${error.message}")
        }
        // null = payload 里有不认识的枚举名（删过/改过名的成员）。整份作废回源，不猜默认值——
        // 猜 MediaType.Unknown 会让季/集栏不渲染，猜 WatchStatus.Unwatched 会让「已看」按钮显示错值。
        val detail = payload.toDomain(scope, ref.mediaId)
            ?: return CacheRead.Corrupt(
                "Cached detail ${ref.mediaId.value} carries an enum name this build no longer knows.",
            )
        return CacheRead.Hit(detail)
    }

    /**
     * 写入整份详情快照（ADR-0056）。失败记 Warning 但不改变 [details] 的返回：详情已经拿到了。
     * 不静默吞异常——否则「缓存从来没生效」无从排查。
     */
    private suspend fun writeCachedDetail(scope: CacheScope, ref: MediaRef, detail: MediaDetail) {
        try {
            val payload = json.encodeToString(detail.toPayload())
            cacheWriteMutex.withLock {
                cache.cachedMediaDetailQueries.insertOrReplace(
                    server_id = scope.serverId.value,
                    user_id = scope.userId.value,
                    media_id = ref.mediaId.value,
                    payload = payload,
                    payload_version = CachedMediaDetailPayload.VERSION,
                    cached_at_epoch_ms = clock(),
                )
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
        }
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
            ?: return CacheRead.Miss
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
        // null = payload 里有不认识的枚举名。整份作废回源，不猜默认值——猜 MediaType.Unknown 会让
        // 参演 rail 上的卡片按错类型渲染、点进去落到错的详情形态。
        val detail = payload.toDomain(scope, ref.personId)
            ?: return CacheRead.Corrupt(
                "Cached person ${ref.personId.value} carries an enum name this build no longer knows.",
            )
        return CacheRead.Hit(detail)
    }

    /**
     * 写入整份人物详情快照（ADR-0059）。失败记 Warning 但不改变 [personDetails] 的返回。
     */
    private suspend fun writeCachedPersonDetail(scope: CacheScope, ref: PersonRef, detail: PersonDetail) {
        try {
            val payload = json.encodeToString(detail.toPayload())
            cacheWriteMutex.withLock {
                cache.cachedPersonDetailQueries.insertOrReplace(
                    server_id = scope.serverId.value,
                    user_id = scope.userId.value,
                    person_id = ref.personId.value,
                    payload = payload,
                    payload_version = CachedPersonDetailPayload.VERSION,
                    cached_at_epoch_ms = clock(),
                )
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
        }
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
            ?: return CacheRead.Miss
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
        return CacheRead.Hit(people)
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
                commitOrReject(context, people) {
                    writeCachedPersonList(context.snapshot.scope, context.cacheKey, people)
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
    private fun writeCachedPersonList(scope: CacheScope, cacheKey: String, people: List<PersonSearchItem>) {
        val now = clock()
        cache.transaction {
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
        val rows = cache.cachedGenreQueries.selectByLibrary(
            cache_key = cacheKey,
            server_id = scope.serverId.value,
            user_id = scope.userId.value,
            library_id = query.libraryId.value,
        ).executeAsList()
        if (rows.isEmpty()) return emptyListIfSnapshotExists(scope, cacheKey)
        val genreIds = rows.map { it.genre_id }
        val allImages = cache.cachedMediaImageQueries.selectBySourceOwnerIds(
            scope.serverId.value, scope.userId.value, CachedImageOwnerKind.Genre.name, cacheKey, genreIds,
        ).executeAsList()
        val imagesByGenre = allImages.groupBy { it.owner_id }
        val genres = rows.map { row ->
            val restoredImages = imagesByGenre[row.genre_id].orEmpty().map { image ->
                image.toDomain()
                    ?: return CacheRead.Corrupt("Cached genre ${row.genre_id} has an unparseable image kind.")
            }
            Genre(
                    id = GenreId(row.genre_id),
                    serverId = ServerId(row.server_id),
                    libraryId = me.paxton.yanamix.domain.id.LibraryId(row.library_id),
                    name = row.name,
                    images = restoredImages,
                )
        }
        return CacheRead.Hit(genres)
    }

    /** 成员行为空时区分「合法空快照」（metadata 在）与「没有快照」（metadata 也不在）。 */
    private fun <T> emptyListIfSnapshotExists(scope: CacheScope, cacheKey: String): CacheRead<List<T>> =
        if (cache.cacheMetadataQueries.selectByKey(cacheKey, scope.serverId.value, scope.userId.value).executeAsOneOrNull() != null) {
            CacheRead.Hit(emptyList())
        } else {
            CacheRead.Miss
        }

    private fun <T> cacheOnlyMiss(): DomainResult<T> =
        DomainResult.Failure(DomainError.NotFound("Not found"))

    private fun selectCanonicalImageRows(rows: List<me.paxton.yanamix.data.cache.CachedMediaImage>) =
        rows.groupBy { it.owner_id }.mapValues { (_, ownerRows) ->
            val sourceGroups = ownerRows.groupBy { it.source_key }
            val preferredGroups = sourceGroups.values.filter { sourceRows ->
                sourceRows.firstOrNull()?.source_kind != ItemCacheSource.WatchHistory.name
            }
            val candidates = preferredGroups.ifEmpty { sourceGroups.values.toList() }
            candidates.maxWithOrNull(
                compareBy<List<me.paxton.yanamix.data.cache.CachedMediaImage>>(
                    { sourceRows -> sourceRows.maxOf { it.cached_at_epoch_ms } },
                    { sourceRows -> sourceRows.firstOrNull()?.source_key.orEmpty() },
                ),
            ).orEmpty()
        }

    private fun cacheFamilyKey(cacheKey: String): String {
        val parts = cacheKey.split(':')
        return if (parts.size >= 2 && parts[1].startsWith("v") && parts[1].drop(1).all(Char::isDigit)) {
            (listOf(parts.first()) + parts.drop(2)).joinToString(":")
        } else {
            cacheKey
        }
    }

    private fun retireOlderQueryVersions(scope: CacheScope, cacheKey: String) {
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
        cache.cachedMediaImageQueries.deleteBySourceKeys(scope.serverId.value, scope.userId.value, retired)
        cache.cachedMediaItemContributionQueries.deleteBySources(scope.serverId.value, scope.userId.value, retired)
        affectedMediaIds.forEach { reprojectMediaRoot(scope, it, clock()) }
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

    private suspend fun commitRefresh(
        context: CacheRefreshContext,
        write: suspend () -> Unit,
    ): Boolean = context.commitIfCurrent {
        val current = readSession(context.snapshot.scope.serverId)
        if (current?.fingerprint() != context.snapshot.fingerprint) {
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
        cacheWriteMutex.withLock { write() }
        if (context.notifyOnCommit) {
            dataChangeBus.emit(
                DataChangeEvent.CachedContentRefreshed(
                    serverId = context.snapshot.scope.serverId,
                    kind = context.kind,
                    userId = context.snapshot.scope.userId,
                ),
            )
        }
        true
    }

    private suspend fun <T> commitOrReject(
        context: CacheRefreshContext,
        value: T,
        write: suspend () -> Unit,
    ): DomainResult<T> = if (commitRefresh(context, write)) {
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
                commitOrReject(context, result.value) {
                    writeCachedLibraries(context.snapshot.scope, context.cacheKey, result.value)
                }
            }
            is DatasourceResult.Failure -> DomainResult.Failure(result.error.toDomainError())
        }
    }

    private suspend fun refreshLatest(query: MediaQuery, context: CacheRefreshContext): DomainResult<List<MediaItem>> {
        return when (val result = datasource.latest(context.snapshot.session, query)) {
            is DatasourceResult.Success -> {
                commitOrReject(context, result.value.items) {
                    writeCachedItems(context.snapshot.scope, context.cacheKey, result.value.items, ItemCacheSource.Latest)
                }
            }
            is DatasourceResult.Failure -> DomainResult.Failure(result.error.toDomainError())
        }
    }

    private suspend fun refreshBrowse(query: MediaQuery, context: CacheRefreshContext): DomainResult<List<MediaItem>> {
        return when (val result = datasource.browse(context.snapshot.session, query)) {
            is DatasourceResult.Success -> {
                commitOrReject(context, result.value.items) {
                    writeCachedItems(context.snapshot.scope, context.cacheKey, result.value.items, ItemCacheSource.Browse)
                }
            }
            is DatasourceResult.Failure -> DomainResult.Failure(result.error.toDomainError())
        }
    }

    private suspend fun refreshWatchHistory(query: MediaQuery, context: CacheRefreshContext): DomainResult<List<MediaItem>> {
        return when (val result = datasource.watchHistory(context.snapshot.session, query)) {
            is DatasourceResult.Success -> {
                commitOrReject(context, result.value.items) {
                    writeCachedItems(context.snapshot.scope, context.cacheKey, result.value.items, ItemCacheSource.WatchHistory)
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
                commitOrReject(context, items) {
                    writeCachedItems(context.snapshot.scope, context.cacheKey, items, ItemCacheSource.Favorites)
                }
            }
            is DatasourceResult.Failure -> DomainResult.Failure(result.error.toDomainError())
        }
    }

    private suspend fun refreshGenres(query: GenreQuery, context: CacheRefreshContext): DomainResult<List<Genre>> {
        return when (val result = datasource.genres(context.snapshot.session, query)) {
            is DatasourceResult.Success -> {
                commitOrReject(context, result.value) {
                    writeCachedGenres(context.snapshot.scope, query.libraryId, context.cacheKey, result.value)
                }
            }
            is DatasourceResult.Failure -> DomainResult.Failure(result.error.toDomainError())
        }
    }

    private fun writeCachedLibraries(scope: CacheScope, cacheKey: String, libraries: List<LibrarySummary>) {
        val now = clock()
        cache.transaction {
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

    private fun writeCachedItems(
        scope: CacheScope,
        cacheKey: String,
        items: List<MediaItem>,
        source: ItemCacheSource,
    ) {
        val now = clock()
        cache.transaction {
            val previousMediaIds = cache.cachedMediaItemContributionQueries
                .selectMediaIdsBySource(scope.serverId.value, scope.userId.value, cacheKey)
                .executeAsList()
            cache.cachedMediaItemContributionQueries.deleteBySource(scope.serverId.value, scope.userId.value, cacheKey)
            if (source != ItemCacheSource.WatchHistory) {
                cache.cachedMediaImageQueries.deleteBySourceKey(
                    scope.serverId.value, scope.userId.value, CachedImageOwnerKind.Media.name, cacheKey,
                )
            }
            cache.cachedQueryResultQueries.deleteByCacheKey(cacheKey, scope.serverId.value, scope.userId.value)
            val mediaIds = items.map { it.ref.mediaId.value }
            if (source == ItemCacheSource.WatchHistory) {
                val removedMediaIds = previousMediaIds.filterNot { it in mediaIds }
                if (removedMediaIds.isNotEmpty()) {
                    cache.cachedMediaImageQueries.deleteBySourceOwnerIds(
                        scope.serverId.value,
                        scope.userId.value,
                        CachedImageOwnerKind.Media.name,
                        cacheKey,
                        removedMediaIds,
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
                val replaceWatched = item.watchedState != null || existingUserState == null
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
                val userStateFavorite = if (source == ItemCacheSource.Favorites) {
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
                    cached_at_epoch_ms = now,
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
            (previousMediaIds + mediaIds).distinct().forEach { reprojectMediaRoot(scope, it, now) }
            retireOlderQueryVersions(scope, cacheKey)
            deleteUnreferencedMediaItemsAndImages(scope)
            cache.cachedMediaItemContributionQueries.deleteUnreferencedCommits()
            cache.cacheMetadataQueries.upsert(
                cache_key = cacheKey,
                server_id = scope.serverId.value,
                user_id = scope.userId.value,
                family_key = cacheFamilyKey(cacheKey),
                last_refresh_epoch_ms = now,
            )
        }
    }

    private fun reprojectMediaRoot(scope: CacheScope, mediaId: String, now: Long) {
        val contributions = cache.cachedMediaItemContributionQueries
            .selectByMediaIds(scope.serverId.value, scope.userId.value, listOf(mediaId))
            .executeAsList()
        if (contributions.isEmpty()) {
            cache.cachedMediaItemQueries.deleteByMediaId(scope.serverId.value, scope.userId.value, mediaId)
            return
        }
        val ordinary = contributions.filter { it.source_kind != ItemCacheSource.WatchHistory.name }
        fun <T> pick(selector: (CachedMediaItemContribution) -> T?): T? =
            ordinary.firstNotNullOfOrNull(selector) ?: contributions.firstNotNullOfOrNull(selector)

        val title = pick { it.title } ?: run {
            cache.cachedMediaItemQueries.deleteByMediaId(scope.serverId.value, scope.userId.value, mediaId)
            return
        }
        val type = pick { it.type } ?: run {
            cache.cachedMediaItemQueries.deleteByMediaId(scope.serverId.value, scope.userId.value, mediaId)
            return
        }
        val userState = cache.cachedMediaUserStateQueries
            .selectByMediaIds(scope.serverId.value, scope.userId.value, listOf(mediaId))
            .executeAsOneOrNull()
        val favorite = userState?.is_favorite
            ?: if (contributions.any { it.favorite_hint == 1L }) 1L else 0L
        cache.cachedMediaItemQueries.insertOrIgnore(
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
            watched_status = userState?.watched_status,
            playback_position_ms = userState?.playback_position_ms,
            playback_duration_ms = userState?.playback_duration_ms,
            last_played_epoch_ms = userState?.last_played_epoch_ms,
            is_favorite = favorite,
            series_id = pick { it.series_id },
            series_title = pick { it.series_title },
            season_number = pick { it.season_number },
            episode_number = pick { it.episode_number },
            aggregate_version = CachedMediaAggregateVersion,
            projected_commit_id = contributions.maxOf { it.commit_id },
            cached_at_epoch_ms = now,
        )
        cache.cachedMediaItemQueries.updateProjected(
            serverId = scope.serverId.value,
            userId = scope.userId.value,
            mediaId = mediaId,
            title = title,
            type = type,
            libraryId = pick { it.library_id },
            overview = pick { it.overview },
            runtimeMs = pick { it.runtime_ms },
            productionYear = pick { it.production_year },
            productionEndYear = pick { it.production_end_year },
            episodeCount = pick { it.episode_count },
            communityRating = pick { it.community_rating },
            genres = pick { it.genres },
            contentRating = pick { it.content_rating },
            tags = pick { it.tags },
            watchedStatus = userState?.watched_status,
            playbackPositionMs = userState?.playback_position_ms,
            playbackDurationMs = userState?.playback_duration_ms,
            lastPlayedEpochMs = userState?.last_played_epoch_ms,
            isFavorite = favorite,
            seriesId = pick { it.series_id },
            seriesTitle = pick { it.series_title },
            seasonNumber = pick { it.season_number },
            episodeNumber = pick { it.episode_number },
            aggregateVersion = CachedMediaAggregateVersion,
            projectedCommitId = contributions.maxOf { it.commit_id },
            cachedAtEpochMs = now,
        )
    }

    private fun writeCachedGenres(
        scope: CacheScope,
        libraryId: me.paxton.yanamix.domain.id.LibraryId,
        cacheKey: String,
        genres: List<Genre>,
    ) {
        val now = clock()
        cache.transaction {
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

    private fun deleteUnreferencedMediaItemsAndImages(scope: CacheScope) {
        cache.cachedMediaItemContributionQueries.deleteUnreferencedByScope(scope.serverId.value, scope.userId.value)
        cache.cachedMediaItemQueries.deleteUnreferencedByScope(scope.serverId.value, scope.userId.value)
        cache.cachedMediaUserStateQueries.deleteUnreferencedByScope(scope.serverId.value, scope.userId.value)
        deleteUnreferencedImages(scope)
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

    private fun deleteUnreferencedImages(scope: CacheScope) {
        cache.cachedMediaImageQueries.deleteUnreferencedByScope(scope.serverId.value, scope.userId.value)
    }

    private fun LibraryQuery.librariesCacheKey(scope: CacheScope): String = buildString {
        // v3：图片改双 URL（服务端缩略图 url + 原图 full_size_url，见 ADR-0030/0045）；v2 缓存行只存无尺寸
        //   参数的原图 url，命中会让约束卡片继续拉原图客户端降采样发糊，故递增使旧行失效后按新策略重拉。
        append("libraries:v3:").append(scope.serverId.value).append(":").append(scope.userId.value)
        append(":").append(mediaTypes.map { it.name }.sorted().joinToString(","))
    }

    private fun MediaQuery.latestCacheKey(scope: CacheScope): String = buildString {
        // v9：CachedMediaItem 新增 genres/content_rating/tags 列并参与读写；v8 行无流派/分级/标签，递增失效。
        // v10：图片改双 URL（服务端缩略图 url + 原图 full_size_url，见 ADR-0030/0045）；v9 行只存无尺寸原图 url，
        //   命中会让约束卡片继续拉原图客户端降采样发糊，故递增使旧行失效后按新策略重拉。
        append("latest:v11:").append(scope.serverId.value).append(":").append(scope.userId.value)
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
     * `IncludeItemTypes`（由 mediaTypes 派生，即页签）+ StartIndex + Limit。
     *
     * `favoritePeople` 也编进键：它虽然决定了**走不走缓存**（true 直连、根本到不了这里），
     * 但「一个键唯一对应一次查询身份」这条不变量不该依赖调用点的分流仍然成立
     * （`.trellis/spec/backend/network-retry-cache-governance.md` §2）。
     * v1 为首版；表已含集归属四列（本轮同时落地），故无历史行需要失效。
     */
    private fun MediaQuery.favoritesCacheKey(scope: CacheScope): String = buildString {
        append("favorites:v1:").append(scope.serverId.value).append(":").append(scope.userId.value)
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

    private data class SessionFingerprint(
        val sessionId: String,
        val userId: String,
        val accessToken: String?,
        val serverUrl: String,
        val authState: DatasourceAuthState,
    )

    private data class CacheRefreshContext(
        val snapshot: SessionSnapshot,
        val cacheKey: String,
        val commitIfCurrent: CacheCommitIfCurrent,
        val notifyOnCommit: Boolean,
        val kind: CachedContentKind,
        val intent: CacheRefreshIntent,
    )

    private enum class ItemCacheSource(
    ) {
        Latest,
        Browse,
        WatchHistory,
        Favorites,
    }

    private enum class CachedImageOwnerKind {
        Media,
        Library,
        Genre,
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
            try {
                block()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                DomainResult.Failure(DomainError.ExternalFailure("Media repository storage failure.", error.message))
            }
        }

    private fun <T> unauthorized(serverId: ServerId): DomainResult<T> =
        DomainResult.Failure(DomainError.Unauthorized("No active Emby session for server: ${serverId.value}"))

    private companion object {
        const val serversKey = "emby.servers"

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

        val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = false
        }
    }
}
