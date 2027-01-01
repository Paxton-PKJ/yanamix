package me.paxton.yanamix.data.media

import me.paxton.yanamix.data.cache.CachedImageOwnerKind
import me.paxton.yanamix.data.cache.ItemCacheSource
import me.paxton.yanamix.data.cache.executeInBatches
import me.paxton.yanamix.data.cache.selectInBatches
import me.paxton.yanamix.data.cache.readMediaSummary
import me.paxton.yanamix.data.cache.selectEffectiveUserStates
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.serialization.SerializationException
import me.paxton.yanamix.data.cache.CachedMediaDetailPayload
import me.paxton.yanamix.data.cache.CachedMediaAggregateVersion
import me.paxton.yanamix.data.cache.CachedMediaItemContribution
import me.paxton.yanamix.data.cache.CachedMediaUserState
import me.paxton.yanamix.data.cache.CachedPersonDetailPayload
import me.paxton.yanamix.data.cache.CachedPersonListPayload
import me.paxton.yanamix.data.cache.CacheScope
import me.paxton.yanamix.data.cache.SqlCacheLifecycle
import me.paxton.yanamix.data.cache.cachedMediaJson
import me.paxton.yanamix.data.cache.encodeCachedStringList
import me.paxton.yanamix.data.cache.toDomain
import me.paxton.yanamix.data.cache.toPayload
import me.paxton.yanamix.data.cache.toPersonListPayload
import me.paxton.yanamix.data.sync.PendingOperationStore
import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.Genre
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.PersonDetail
import me.paxton.yanamix.domain.media.PersonSearchItem
import me.paxton.yanamix.domain.playback.WatchedState
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogDomain
import me.paxton.yanamix.platform.api.logging.LogLevel

private fun String?.nonBlankOr(existing: String?): String? =
    takeUnless { it.isNullOrBlank() } ?: existing

private data class CachedUserStateInput(
    val mediaId: String,
    val watchedState: WatchedState?,
    val isFavorite: Boolean,
    val unplayedItemCount: Int? = null,
    val replaceUnplayedItemCount: Boolean = false,
)

internal class MediaCacheWrites(
    private val sqlCacheLifecycle: SqlCacheLifecycle,
    private val sharedScopeMediaGc: SharedScopeMediaGc,
    private val clock: () -> Long,
    private val logger: AppLogger?,
    private val commits: MediaCacheCommitPipeline,
    private val readSession: suspend (ServerId) -> DatasourceAuthSession?,
) {
    private val cache = sqlCacheLifecycle.sqlCache
    private val json = cachedMediaJson

    /**
     * 写入整份详情快照（ADR-0056）。失败记 Warning 但不改变 [details] 的返回：详情已经拿到了。
     * 不静默吞异常——否则「缓存从来没生效」无从排查。
     */
    internal suspend fun writeCachedDetail(
        scope: CacheScope,
        expectedFingerprint: SessionFingerprint,
        expectedWriteEpoch: SqlCacheLifecycle.WriteEpoch,
        ref: MediaRef,
        detail: MediaDetail,
        responseReceivedAtEpochMs: Long = clock(),
        canCommit: () -> Boolean = { true },
    ): CacheWriteOutcome = try {
            val payload = json.encodeToString(detail.toPayload())
            sqlCacheLifecycle.onBeforeWriterAcquireMutationLock?.invoke()
            // CT.4：记录在进入取锁动作之前建好；会话拒绝发生在锁内，故它仍是一次真实锁尝试
            // （`entered=true`、`outcome=returned`），而**未走到取锁**的路径不会建出记录。
            val writeLock = commits.beginCacheWriteLockAttempt(CacheWriteLockOperation.MediaDetail)
            try {
                commits.runObservedCacheWriteLock(writeLock) {
                    if (readSession(scope.serverId)?.fingerprint() != expectedFingerprint) {
                        logger?.log(
                            LogLevel.Warning,
                            tag = cacheLogTag,
                            message = "详情缓存写入被拒绝：会话身份已变化",
                            context = LogContext(domain = LogDomain.Library, operation = cachedDetailOperation),
                        )
                        return@runObservedCacheWriteLock CacheWriteOutcome.Rejected
                    }
                    if (!sqlCacheLifecycle.isCurrentWriteEpoch(scope, expectedWriteEpoch)) {
                        logger?.log(
                            LogLevel.Warning,
                            tag = cacheLogTag,
                            message = "详情缓存写入被拒绝：缓存代际已失效",
                            context = LogContext(domain = LogDomain.Library, operation = cachedDetailOperation),
                        )
                        return@runObservedCacheWriteLock CacheWriteOutcome.Rejected
                    }
                    if (!canCommit()) {
                        logger?.log(
                            LogLevel.Warning,
                            tag = cacheLogTag,
                            message = "详情缓存写入被拒绝：缓存已在请求期间失效",
                            context = LogContext(domain = LogDomain.Library, operation = cachedDetailOperation),
                        )
                        return@runObservedCacheWriteLock CacheWriteOutcome.Rejected
                    }
                    val committedAtEpochMs = cache.transactionWithResult {
                        writeCachedDetailRows(scope, ref, detail, payload, responseReceivedAtEpochMs)
                    }
                    CacheWriteOutcome.Committed(committedAtEpochMs)
                }
            } finally {
                commits.emitCacheWriteLockAttempt(writeLock)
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
    internal fun writeCachedDetailRows(
        scope: CacheScope,
        ref: MediaRef,
        detail: MediaDetail,
        payload: String,
        responseReceivedAtEpochMs: Long,
    ): Long {
        val serverId = scope.serverId.value
        val userId = scope.userId.value
        val detailMediaId = ref.mediaId.value
        val payloadVersion = CachedMediaDetailPayload.VERSION
        val existingCachedAtEpochMs = cache.cachedMediaDetailQueries
            .selectById(serverId, userId, detailMediaId)
            .executeAsOneOrNull()
            ?.cached_at_epoch_ms
        val committedAtEpochMs = existingCachedAtEpochMs
            ?.let { existing -> maxOf(responseReceivedAtEpochMs, existing + 1L) }
            ?: responseReceivedAtEpochMs
        cache.cachedMediaDetailQueries.insertOrReplace(
            server_id = serverId, user_id = userId, media_id = detailMediaId,
            payload = payload, payload_version = payloadVersion,
            cached_at_epoch_ms = committedAtEpochMs,
        )
        cache.cachedMediaDetailRefQueries.deleteByDetail(
            server_id = serverId,
            user_id = userId,
            detail_media_id = detailMediaId,
        )
        insertDetailRefs(
            serverId = serverId,
            userId = userId,
            detailMediaId = detailMediaId,
            seriesId = detail.seriesId?.value,
            seasonIds = detail.seasons.map { it.id.value },
            episodeIds = detail.episodes.map { it.id.value },
            payloadVersion = payloadVersion,
        )
        writeCachedUserStates(
            scope = scope,
            inputs = buildList {
                add(CachedUserStateInput(detailMediaId, detail.watchedState, detail.isFavorite))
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
        return committedAtEpochMs
    }

    /**
     * 写入整份人物详情快照（ADR-0059）。失败记 Warning 但不改变 [personDetails] 的返回。
     */
    internal suspend fun writeCachedPersonDetail(
        scope: CacheScope,
        expectedFingerprint: SessionFingerprint,
        expectedWriteEpoch: SqlCacheLifecycle.WriteEpoch,
        ref: PersonRef,
        detail: PersonDetail,
        responseReceivedAtEpochMs: Long = clock(),
    ): CacheWriteOutcome = try {
            val payload = json.encodeToString(detail.toPayload())
            // CT.4：与 writeCachedDetail 同形（记录在取锁前建、日志在解锁后发）。
            val writeLock = commits.beginCacheWriteLockAttempt(CacheWriteLockOperation.PersonDetail)
            try {
                commits.runObservedCacheWriteLock(writeLock) {
                    if (readSession(scope.serverId)?.fingerprint() != expectedFingerprint) {
                        logger?.log(
                            LogLevel.Warning,
                            tag = cacheLogTag,
                            message = "人物详情缓存写入被拒绝：会话身份已变化",
                            context = LogContext(domain = LogDomain.Library, operation = cachedPersonDetailOperation),
                        )
                        return@runObservedCacheWriteLock CacheWriteOutcome.Rejected
                    }
                    if (!sqlCacheLifecycle.isCurrentWriteEpoch(scope, expectedWriteEpoch)) {
                        logger?.log(
                            LogLevel.Warning,
                            tag = cacheLogTag,
                            message = "人物详情缓存写入被拒绝：缓存代际已失效",
                            context = LogContext(domain = LogDomain.Library, operation = cachedPersonDetailOperation),
                        )
                        return@runObservedCacheWriteLock CacheWriteOutcome.Rejected
                    }
                    val committedAtEpochMs = cache.transactionWithResult {
                        val serverId = scope.serverId.value
                        val userId = scope.userId.value
                        val personId = ref.personId.value
                        val payloadVersion = CachedPersonDetailPayload.VERSION
                        val existingCachedAtEpochMs = cache.cachedPersonDetailQueries
                            .selectById(serverId, userId, personId)
                            .executeAsOneOrNull()
                            ?.cached_at_epoch_ms
                        val committedAt = existingCachedAtEpochMs
                            ?.let { existing -> maxOf(responseReceivedAtEpochMs, existing + 1L) }
                            ?: responseReceivedAtEpochMs
                        cache.cachedPersonDetailQueries.insertOrReplace(
                            server_id = serverId,
                            user_id = userId,
                            person_id = personId,
                            payload = payload,
                            payload_version = payloadVersion,
                            cached_at_epoch_ms = committedAt,
                        )
                        cache.cachedPersonDetailRefQueries.deleteByPerson(
                            server_id = serverId,
                            user_id = userId,
                            person_id = personId,
                        )
                        insertPersonDetailRefs(
                            serverId = serverId,
                            userId = userId,
                            personId = personId,
                            movieIds = detail.movies.map { it.ref.mediaId.value },
                            seriesIds = detail.series.map { it.ref.mediaId.value },
                            payloadVersion = payloadVersion,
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
                            now = responseReceivedAtEpochMs,
                            responseReceivedAtEpochMs = responseReceivedAtEpochMs,
                        )
                        committedAt
                    }
                    CacheWriteOutcome.Committed(committedAtEpochMs)
                }
            } finally {
                commits.emitCacheWriteLockAttempt(writeLock)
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
     * 写入演员收藏列表快照 + 更新 metadata（ADR-0059）。
     *
     * **metadata 必须一起写**：`cachedLoad` 的 [isStale] 读的是 `CacheMetadata`，
     * 不写它就等于「永远没刷新过」，后台刷新会在每次读取时重复启动。
     * 与行集表不同，这里不需要 `deleteUnreferenced*`——成员在 blob 里，`INSERT OR REPLACE` 整份替换。
     */
    internal fun writeCachedPersonList(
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

    private fun retireOlderQueryVersions(
        scope: CacheScope,
        cacheKey: String,
        loadDetailProtectedMediaIds: (() -> Set<String>)? = null,
    ): List<String> {
        val family = cacheFamilyKey(cacheKey)
        val retired = cache.cacheMetadataQueries
            .selectRetiredKeysByFamily(scope.serverId.value, scope.userId.value, family, cacheKey)
            .executeAsList()
        if (retired.isEmpty()) return emptyList()
        val affectedMediaIds = cache.cachedMediaItemContributionQueries
            .selectMediaIdsBySources(scope.serverId.value, scope.userId.value, retired)
            .executeAsList()
        cache.cachedQueryResultQueries.deleteByCacheKeys(scope.serverId.value, scope.userId.value, retired)
        cache.cachedLibraryQueries.deleteByCacheKeys(scope.serverId.value, scope.userId.value, retired)
        cache.cachedGenreQueries.deleteByCacheKeys(scope.serverId.value, scope.userId.value, retired)
        cache.cachedPersonListQueries.deleteByCacheKeys(scope.serverId.value, scope.userId.value, retired)
        if (loadDetailProtectedMediaIds == null) {
            cache.cachedMediaImageQueries.deleteBySourceKeys(scope.serverId.value, scope.userId.value, retired)
            cache.cachedMediaItemContributionQueries.deleteBySources(scope.serverId.value, scope.userId.value, retired)
        } else {
            val detailProtectedMediaIds = loadDetailProtectedMediaIds()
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
                    LogContext.EXTRA_CACHE_IDENTITY to stableCacheLogId(
                        scope.serverId.value, scope.userId.value, "retirement", cacheKey,
                    ),
                    LogContext.EXTRA_CACHE_GC_ACTION to "retire_endpoint_family",
                    LogContext.EXTRA_CACHE_RETIRED_KEYS to retired.size.toString(),
                    LogContext.EXTRA_CACHE_GC_CANDIDATES to affectedMediaIds.size.toString(),
                ),
            ),
        )
        return affectedMediaIds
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
    internal fun timingTransaction(timing: CacheCommitTiming?, block: () -> Unit) {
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

    internal fun writeCachedLibraries(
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
     * 本地无独立摘要但已缓存详情时，从详情 blob 派生摘要行并走既有 [writeCachedItems] 路径
     * （item + contribution + image 三表一致，`readMediaSummary` 可读回非 Corrupt）。
     *
     * 查找顺序：
     * 1. 先按主键查 `CachedMediaDetail`（`Self` 详情，如电影或剧集根详情）；
     * 2. 再经 `CachedMediaDetailRef` 查 `Season` 所属剧集详情并映射 `SeasonPayload`；
     * 3. 最后经 `CachedMediaDetailRef` 查 `Episode` 所属剧集详情并映射 `EpisodePayload`。
     *
     * 收藏值取既有 committed 行，且 `watchedState = null`，保证派生不得覆盖已确认的观看进度、
     * `unplayed_item_count` 或收藏态；找不到有效可派生详情时返回 false（调用方保持 MissingSummary）。
     */
    internal fun materializeSummaryFromCachedDetail(scope: CacheScope, mediaId: MediaId): Boolean {
        if (materializeSelfSummaryFromCachedDetail(scope, mediaId)) {
            return true
        }
        ensureDetailRefsBackfilled(scope)
        if (materializeSeasonSummaryFromCachedSeriesInternal(scope, mediaId)) {
            return true
        }
        return materializeEpisodeSummaryFromCachedSeriesInternal(scope, mediaId)
    }

    /**
     * P5p.5b（ADR-0069 §4.5 v1.34）：本地无独立摘要但已缓存其所属剧集详情时，从详情 blob
     * 派生该集的摘要行。这是服务器给过的数据（剧集详情响应里的集清单），不是伪造；派生走
     * 既有 [writeCachedItems] 路径（item + contribution + image 三表一致，`readMediaSummary`
     * 可读回非 Corrupt）。收藏值不在 EpisodePayload（详情 blob 的集清单不携带）——取既有
     * committed 行，派生不得回滚已确认用户态；无既有行时为 false（服务器未确认，由 pending
     * 覆盖层给出有效值）。找不到可派生详情时返回 false（调用方保持 MissingSummary）。
     *
     * 由 `PendingOperationStore.enqueue` 在其事务内调用（经 `detailSummaryMaterializer`
     * 注册）；source 取 Browse（详情派生的最近似值；图片 canonical 选择偏好非 WatchHistory 来源）。
     */
    internal fun materializeEpisodeSummaryFromCachedSeries(scope: CacheScope, mediaId: MediaId): Boolean {
        ensureDetailRefsBackfilled(scope)
        return materializeEpisodeSummaryFromCachedSeriesInternal(scope, mediaId)
    }

    private fun materializeSelfSummaryFromCachedDetail(scope: CacheScope, mediaId: MediaId): Boolean {
        val row = cache.cachedMediaDetailQueries
            .selectById(scope.serverId.value, scope.userId.value, mediaId.value)
            .executeAsOneOrNull()
            ?: return false
        if (row.payload_version != CachedMediaDetailPayload.VERSION) return false
        val payload = decodeDetailPayloadOrNull(row.payload) ?: return false
        if (payload.title.isBlank()) return false
        val mediaType = MediaType.entries
            .firstOrNull { it.name == payload.type }
            ?.takeUnless { it == MediaType.Unknown }
            ?: return false
        val existingUserState = cache.cachedMediaUserStateQueries
            .selectByMediaIds(scope.serverId.value, scope.userId.value, listOf(mediaId.value))
            .executeAsOneOrNull()
        val writeUserStates = shouldWriteMaterializedUserState(scope, mediaId, existingUserState)
        val item = MediaItem(
            ref = MediaRef(scope.serverId, mediaId),
            title = payload.title,
            type = mediaType,
            libraryId = payload.libraryId?.let(::LibraryId),
            overview = payload.overview,
            runtime = payload.runtimeMs?.milliseconds,
            productionYear = payload.productionYear,
            productionEndYear = payload.productionEndYear,
            images = payload.images.mapNotNull { it.toDomain() },
            watchedState = null,
            seriesRef = payload.seriesId?.let { MediaRef(scope.serverId, MediaId(it)) },
            contentRating = payload.contentRating,
            genres = payload.genres,
            communityRating = payload.communityRating,
            isFavorite = existingUserState?.is_favorite == 1L,
        )
        writeCachedItems(
            scope = scope,
            cacheKey = "detail-self:" + scope.serverId.value + ":" + scope.userId.value + ":" + row.media_id,
            items = listOf(item),
            source = ItemCacheSource.Browse,
            responseReceivedAtEpochMs = row.cached_at_epoch_ms,
            replaceSnapshot = false,
            writeUserStates = writeUserStates,
        )
        return true
    }

    private fun materializeSeasonSummaryFromCachedSeriesInternal(scope: CacheScope, mediaId: MediaId): Boolean {
        val detailMediaIds = cache.cachedMediaDetailRefQueries
            .selectDetailMediaIdsByRef(
                server_id = scope.serverId.value,
                user_id = scope.userId.value,
                payload_version = CachedMediaDetailPayload.VERSION,
                ref_media_id = mediaId.value,
                ref_kind = CachedMediaDetailRefKind.Season.name,
            )
            .executeAsList()
        detailMediaIds.forEach { detailMediaId ->
            val row = cache.cachedMediaDetailQueries
                .selectById(scope.serverId.value, scope.userId.value, detailMediaId)
                .executeAsOneOrNull()
                ?: return@forEach
            if (row.payload_version != CachedMediaDetailPayload.VERSION) return@forEach
            val payload = decodeDetailPayloadOrNull(row.payload) ?: return@forEach
            if (payload.type != MediaType.Series.name) return@forEach
            val season = payload.seasons.firstOrNull { it.id == mediaId.value } ?: return@forEach
            if (season.title.isBlank()) return@forEach
            val existingUserState = cache.cachedMediaUserStateQueries
                .selectByMediaIds(scope.serverId.value, scope.userId.value, listOf(mediaId.value))
                .executeAsOneOrNull()
            val writeUserStates = shouldWriteMaterializedUserState(scope, mediaId, existingUserState)
            val item = MediaItem(
                ref = MediaRef(scope.serverId, mediaId),
                title = season.title,
                type = MediaType.Season,
                libraryId = payload.libraryId?.let(::LibraryId),
                overview = season.overview,
                images = season.images.mapNotNull { it.toDomain() },
                watchedState = null,
                seriesRef = MediaRef(scope.serverId, MediaId(row.media_id)),
                seriesTitle = payload.title,
                seasonNumber = season.seasonNumber,
                episodeCount = season.episodeCount,
                communityRating = season.communityRating,
                isFavorite = existingUserState?.is_favorite == 1L,
            )
            writeCachedItems(
                scope = scope,
                cacheKey = "detail-seasons:" + scope.serverId.value + ":" + scope.userId.value + ":" + row.media_id,
                items = listOf(item),
                source = ItemCacheSource.Browse,
                responseReceivedAtEpochMs = row.cached_at_epoch_ms,
                replaceSnapshot = false,
                writeUserStates = writeUserStates,
            )
            return true
        }
        return false
    }

    private fun materializeEpisodeSummaryFromCachedSeriesInternal(scope: CacheScope, mediaId: MediaId): Boolean {
        val detailMediaIds = cache.cachedMediaDetailRefQueries
            .selectDetailMediaIdsByRef(
                server_id = scope.serverId.value,
                user_id = scope.userId.value,
                payload_version = CachedMediaDetailPayload.VERSION,
                ref_media_id = mediaId.value,
                ref_kind = CachedMediaDetailRefKind.Episode.name,
            )
            .executeAsList()
        detailMediaIds.forEach { detailMediaId ->
            val row = cache.cachedMediaDetailQueries
                .selectById(scope.serverId.value, scope.userId.value, detailMediaId)
                .executeAsOneOrNull()
                ?: return@forEach
            if (row.payload_version != CachedMediaDetailPayload.VERSION) return@forEach
            val payload = decodeDetailPayloadOrNull(row.payload) ?: return@forEach
            if (payload.type != MediaType.Series.name) return@forEach
            val episode = payload.episodes.firstOrNull { it.id == mediaId.value } ?: return@forEach
            if (episode.title.isBlank()) return@forEach
            val existingUserState = cache.cachedMediaUserStateQueries
                .selectByMediaIds(scope.serverId.value, scope.userId.value, listOf(mediaId.value))
                .executeAsOneOrNull()
            val writeUserStates = shouldWriteMaterializedUserState(scope, mediaId, existingUserState)
            val item = MediaItem(
                ref = MediaRef(scope.serverId, mediaId),
                title = episode.title,
                type = MediaType.Episode,
                libraryId = payload.libraryId?.let(::LibraryId),
                overview = episode.overview,
                runtime = episode.runtimeMs?.milliseconds,
                images = episode.images.mapNotNull { it.toDomain() },
                watchedState = null,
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
                writeUserStates = writeUserStates,
            )
            return true
        }
        return false
    }

    private fun shouldWriteMaterializedUserState(
        scope: CacheScope,
        mediaId: MediaId,
        existingUserState: CachedMediaUserState?,
    ): Boolean {
        if (existingUserState != null) return false
        val effective = cache.cachedMediaUserStateQueries
            .selectEffectiveUserStates(scope.serverId.value, scope.userId.value, listOf(mediaId.value))
            .executeAsOneOrNull()
        return effective?.is_favorite == null
    }

    private fun decodeDetailPayloadOrNull(raw: String): CachedMediaDetailPayload? = try {
        json.decodeFromString<CachedMediaDetailPayload>(raw)
    } catch (_: SerializationException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    internal fun writeCachedItems(
        scope: CacheScope,
        cacheKey: String,
        items: List<MediaItem>,
        source: ItemCacheSource,
        responseReceivedAtEpochMs: Long = clock(),
        replaceSnapshot: Boolean = true,
        retireAbsentContributions: Boolean = replaceSnapshot,
        runScopeGc: Boolean = true,
        writeUserStates: Boolean = true,
        timing: CacheCommitTiming? = null,
    ): Boolean {
        val now = responseReceivedAtEpochMs
        timing?.countItemsWrite()
        timing?.recordSize(LogContext.CACHE_TIMING_ITEMS_SIZE, items.size)
        var removedMediaRoots = false
        timingTransaction(timing) {
            // 第三层的「前缀」阶段：已有集合查询、退役判断、逐条写入及相关内存处理。
            // 用开/关而非 measure，因为它必须在 reproject 之前就地收口；异常退出时由
            // timingTransaction 的收尾补偿关闭并标 interrupted，不走丢值。
            timing?.open(CommitTimingPhase.BodyRows)
            var loadedDetailProtectedMediaIds: Set<String>? = null
            var detailRefsBackfilled = false
            fun loadDetailProtectedMediaIds(): Set<String> {
                loadedDetailProtectedMediaIds?.let { return it }
                val loaded = detailProtectedMediaIds(scope)
                loadedDetailProtectedMediaIds = loaded
                detailRefsBackfilled = true
                timing?.recordSize(LogContext.CACHE_TIMING_DETAIL_PROTECTED_MEDIA_IDS_SIZE, loaded.size)
                return loaded
            }
            // Local ownership is unbounded. Keep it out of SQL bind lists: SQLite has finite
            // host-parameter/statement limits. GC and version retirement query membership roots in SQL;
            // this set is only used by the existing in-memory snapshot-omission decisions.
            // Incremental single-item writes (e.g. episode materialization) do not represent a complete
            // set for cacheKey, so they leave retireAbsentContributions = false. Full membership sync
            // fetches complete Favorites + Resume lists and retires absent membership contributions
            // without writing CachedQueryResult or CacheMetadata rows.
            val previousMediaIds = if (retireAbsentContributions) cache.cachedMediaItemContributionQueries
                .selectMediaIdsBySource(scope.serverId.value, scope.userId.value, cacheKey)
                .executeAsList() else emptyList()
            val mediaIds = items.map { it.ref.mediaId.value }
            val incomingMediaIdSet = HashSet<String>(mediaIds.size).apply { addAll(mediaIds) }
            val absentMediaIds = previousMediaIds.filterNot { it in incomingMediaIdSet }
            val retiredMediaIds = if (absentMediaIds.isEmpty()) {
                emptyList()
            } else {
                val locallyOwnedMediaIds = cache.cachedMediaLibraryMembershipQueries
                    .selectLocallyOwnedMediaIds(scope.serverId.value, scope.userId.value)
                    .executeAsList()
                    .toHashSet()
                val detailProtectedMediaIds = loadDetailProtectedMediaIds()
                timing?.recordSize(LogContext.CACHE_TIMING_LOCALLY_OWNED_MEDIA_IDS_SIZE, locallyOwnedMediaIds.size)
                absentMediaIds.filterNot {
                    it in locallyOwnedMediaIds || it in detailProtectedMediaIds
                }
            }
            // previous_media_ids 只在真做了来源集合查询时才有意义：增量旁路上它是 `emptyList()`
            // 这个占位值而不是查询结果，写 0 会被读成「该来源本来就没有行」。
            if (retireAbsentContributions) {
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
            val removedQueryResultMediaIds = if (replaceSnapshot && !retireAbsentContributions) {
                cache.cachedQueryResultQueries
                    .selectByKey(cacheKey, scope.serverId.value, scope.userId.value)
                    .executeAsList()
                    .map { it.media_id }
                    .filterNot { it in incomingMediaIdSet }
            } else {
                emptyList()
            }
            if (replaceSnapshot) cache.cachedQueryResultQueries.deleteByCacheKey(cacheKey, scope.serverId.value, scope.userId.value)
            val lastWatchHistoryImageIndexByMediaId = if (source == ItemCacheSource.WatchHistory) {
                buildMap<String, Int> {
                    items.forEachIndexed { index, item ->
                        if (item.images.isNotEmpty()) {
                            put(item.ref.mediaId.value, index)
                        }
                    }
                }
            } else {
                emptyMap()
            }
            if (source == ItemCacheSource.WatchHistory) {
                // WatchHistory 响应通常只携带观看态；只有本次响应明确带出非空图片集合时，
                // 才替换该条目的 WatchHistory 图片贡献。空集合保留旧图片，避免稀疏刷新抹图。
                (lastWatchHistoryImageIndexByMediaId.keys + retiredMediaIds).executeInBatches { batch ->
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
            val existingUserStatesByMediaId = if (writeUserStates && mediaIds.isNotEmpty()) {
                mediaIds.selectInBatches { batch ->
                    cache.cachedMediaUserStateQueries
                        .selectByMediaIds(scope.serverId.value, scope.userId.value, batch)
                        .executeAsList()
                }.associateByTo(HashMap(mediaIds.size)) { it.media_id }
            } else {
                HashMap()
            }
            items.forEachIndexed { index, item ->
                val mediaId = item.ref.mediaId.value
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
                if (writeUserStates) {
                    val existingUserState = existingUserStatesByMediaId[mediaId]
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
                    val userStateFavorite = if (responseIsCurrent || existingUserState.is_favorite == null) {
                        if (item.isFavorite) 1L else 0L
                    } else {
                        existingUserState.is_favorite
                    }
                    val userStateUnplayedItemCount = existingUserState?.unplayed_item_count
                    val userStateCachedAtEpochMs = if (responseIsCurrent) now else requireNotNull(existingUserState).cached_at_epoch_ms
                    cache.cachedMediaUserStateQueries.insertOrReplace(
                        server_id = scope.serverId.value,
                        user_id = scope.userId.value,
                        media_id = mediaId,
                        watched_status = watchedStatus,
                        playback_position_ms = watchedPosition,
                        playback_duration_ms = watchedDuration,
                        last_played_epoch_ms = watchedLastPlayed,
                        is_favorite = userStateFavorite,
                        unplayed_item_count = userStateUnplayedItemCount,
                        cached_at_epoch_ms = userStateCachedAtEpochMs,
                    )
                    existingUserStatesByMediaId[mediaId] = CachedMediaUserState(
                        server_id = scope.serverId.value,
                        user_id = scope.userId.value,
                        media_id = mediaId,
                        watched_status = watchedStatus,
                        playback_position_ms = watchedPosition,
                        playback_duration_ms = watchedDuration,
                        last_played_epoch_ms = watchedLastPlayed,
                        is_favorite = userStateFavorite,
                        unplayed_item_count = userStateUnplayedItemCount,
                        cached_at_epoch_ms = userStateCachedAtEpochMs,
                    )
                }
                val shouldInsertImages = item.images.isNotEmpty() && (
                    source != ItemCacheSource.WatchHistory ||
                        lastWatchHistoryImageIndexByMediaId[mediaId] == index
                    )
                if (shouldInsertImages) item.images.forEach { image ->
                    cache.cachedMediaImageQueries.insertOrReplace(
                        scope.serverId.value,
                        scope.userId.value,
                        CachedImageOwnerKind.Media.name,
                        mediaId,
                        cacheKey,
                        source.name,
                        image.url,
                        image.fullSizeUrl,
                        image.kind.name,
                        now,
                    )
                }
                if (replaceSnapshot) {
                    cache.cachedQueryResultQueries.insertOrReplace(
                        cache_key = cacheKey,
                        media_id = item.ref.mediaId.value,
                        server_id = scope.serverId.value,
                        user_id = scope.userId.value,
                        position = index.toLong(),
                    )
                }
            }
            // 前缀阶段到此为止：其后是各自独立计时的直接子项。
            timing?.close(CommitTimingPhase.BodyRows)
            val invalidMediaIds = timing.measureOrRun(CommitTimingPhase.BodyReproject) {
                reprojectMediaRoots(scope, previousMediaIds + mediaIds, now)
            }
            removedMediaRoots = invalidMediaIds.isNotEmpty()
            val gcCandidateMediaIds = LinkedHashSet<String>(
                retiredMediaIds.size + invalidMediaIds.size + removedQueryResultMediaIds.size,
            ).apply {
                addAll(retiredMediaIds)
                addAll(invalidMediaIds)
                addAll(removedQueryResultMediaIds)
            }
            if (replaceSnapshot) {
                // A non-null loader selects media retirement with SQL-local membership protection
                // and lazily loads detailProtectedMediaIds only when older cache keys exist.
                val retiredVersionMediaIds = timing.measureOrRun(CommitTimingPhase.BodyRetireVersions) {
                    retireOlderQueryVersions(scope, cacheKey, ::loadDetailProtectedMediaIds)
                }
                gcCandidateMediaIds.addAll(retiredVersionMediaIds)
            }
            if (runScopeGc) {
                if (gcCandidateMediaIds.isNotEmpty()) {
                    timing.measureOrRun(CommitTimingPhase.GcScopeTotal) {
                        deleteUnreferencedMediaItemsAndImagesForCandidates(
                            scope = scope,
                            candidateMediaIds = gcCandidateMediaIds,
                            detailRefsBackfilled = detailRefsBackfilled,
                            forceImageGc = invalidMediaIds.isNotEmpty(),
                            timing = timing,
                        )
                    }
                }
                // retireOlderQueryVersions 内的提交清理已经计入 BodyRetireVersions。
                timing.measureOrRun(CommitTimingPhase.GcCommits) {
                    cache.cachedMediaItemContributionQueries.deleteUnreferencedCommits()
                }
            }
            if (replaceSnapshot) {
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
        return removedMediaRoots
    }

    /**
     * 必须在同一事务内调用。执行全作用域 GC 前会确保媒体与人物详情引用已完成惰性回填，
     * 使 [MediaCacheMembership] 等直接调用方即使在前序写入跳过根加载时也能完整保护详情引用。
     */
    internal fun runScopeMediaGc(
        scope: CacheScope,
        timing: CacheCommitTiming? = null,
        forceImageGc: Boolean = false,
    ) {
        timing.measureOrRun(CommitTimingPhase.GcScopeTotal) {
            deleteUnreferencedMediaItemsAndImages(scope, timing, forceImageGc = forceImageGc)
        }
        // retireOlderQueryVersions 内的提交清理已经计入 BodyRetireVersions。
        timing.measureOrRun(CommitTimingPhase.GcCommits) {
            cache.cachedMediaItemContributionQueries.deleteUnreferencedCommits()
        }
    }

    private fun reprojectMediaRoots(scope: CacheScope, mediaIds: Collection<String>, now: Long): List<String> {
        val distinctMediaIds = mediaIds.distinct()
        if (distinctMediaIds.isEmpty()) return emptyList()
        // 按 media_id 分批：同一条目的全部贡献落在同一批内，批内 ORDER BY 决定的组内顺序不变。
        val contributionsByMediaId = distinctMediaIds.selectInBatches { batch ->
            cache.cachedMediaItemContributionQueries
                .selectByMediaIds(scope.serverId.value, scope.userId.value, batch)
                .executeAsList()
        }.groupBy { it.media_id }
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
        return invalidMediaIds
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
                is_favorite = if (responseIsCurrent || existing.is_favorite == null) {
                    if (input.isFavorite) 1L else 0L
                } else {
                    existing.is_favorite
                },
                unplayed_item_count = if (responseIsCurrent && input.replaceUnplayedItemCount) {
                    input.unplayedItemCount?.toLong()
                } else {
                    existing?.unplayed_item_count
                },
                cached_at_epoch_ms = if (responseIsCurrent) now else requireNotNull(existing).cached_at_epoch_ms,
            )
        }
    }

    internal fun writeCachedGenres(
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
        timing: CacheCommitTiming? = null,
        forceImageGc: Boolean = false,
    ) {
        ensureDetailRefsBackfilled(scope)
        ensurePersonDetailRefsBackfilled(scope)
        // Media writes always use the protected form. The shared-root component builds all
        // database-side roots in SQL (CachedQueryResult + membership rows + Pending(Pending/InFlight)
        // + CachedMediaDetailRef + CachedPersonDetailRef).
        // CT.5d：保持的顺序仍是「三表删除 → 图片 GC → 外层 commit GC」，新增的只是 TEMP 根表的准备与
        // 销毁。三步删除的子阶段计时在组件内用同一个 timing 完成，这里不再重复外包；TEMP 准备/销毁的
        // 耗时不计入任何子项，落在 GcScopeTotal 的余项 gc_scope_other 里。
        val gcResult = sharedScopeMediaGc.deleteUnreferencedMediaRows(
            scope = scope,
            timing = timing,
        )
        if (gcResult.deletedMediaItems > 0L || forceImageGc) {
            timing.measureOrRun(CommitTimingPhase.GcImage) { deleteUnreferencedImages(scope) }
        }
        // 既有 GC 日志与上面的调用包装落进 gc_scope_other（父项减四项之和的余项）。
        logger?.log(
            LogLevel.Debug,
            tag = cacheLogTag,
            message = "缓存引用安全清理已执行",
            context = LogContext(
                domain = LogDomain.Library,
                extras = mapOf(
                    LogContext.EXTRA_CACHE_IDENTITY to stableCacheLogId(
                        scope.serverId.value, scope.userId.value, "gc", "reference-safe",
                    ),
                    LogContext.EXTRA_CACHE_GC_ACTION to "reference_safe_scope_gc",
                ),
            ),
        )
    }

    private fun deleteUnreferencedMediaItemsAndImagesForCandidates(
        scope: CacheScope,
        candidateMediaIds: Collection<String>,
        detailRefsBackfilled: Boolean,
        forceImageGc: Boolean,
        timing: CacheCommitTiming? = null,
    ) {
        if (!detailRefsBackfilled) {
            ensureDetailRefsBackfilled(scope)
            ensurePersonDetailRefsBackfilled(scope)
        }
        val gcResult = sharedScopeMediaGc.deleteUnreferencedMediaRowsForCandidates(
            scope = scope,
            candidateMediaIds = candidateMediaIds,
            timing = timing,
        )
        if (gcResult.deletedMediaItems > 0L || forceImageGc) {
            timing.measureOrRun(CommitTimingPhase.GcImage) { deleteUnreferencedImages(scope) }
        }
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

    private fun detailProtectedMediaIds(scope: CacheScope): Set<String> {
        ensureDetailRefsBackfilled(scope)
        ensurePersonDetailRefsBackfilled(scope)
        val serverId = scope.serverId.value
        val userId = scope.userId.value
        val protectedIds = cache.cachedMediaDetailRefQueries
            .selectDistinctRefMediaIdsByScopeAndVersion(
                server_id = serverId,
                user_id = userId,
                payload_version = CachedMediaDetailPayload.VERSION,
            )
            .executeAsList()
            .toHashSet()
        protectedIds.addAll(
            cache.cachedPersonDetailRefQueries
                .selectDistinctRefMediaIdsByScopeAndVersion(
                    server_id = serverId,
                    user_id = userId,
                    payload_version = CachedPersonDetailPayload.VERSION,
                )
                .executeAsList(),
        )
        return protectedIds
    }

    private fun ensurePersonDetailRefsBackfilled(scope: CacheScope) {
        val serverId = scope.serverId.value
        val userId = scope.userId.value
        val version = CachedPersonDetailPayload.VERSION
        val unindexed = cache.cachedPersonDetailRefQueries
            .selectUnindexedPersonsByScopeAndVersion(serverId, userId, version)
            .executeAsList()
        if (unindexed.isEmpty()) return
        unindexed.forEach { row ->
            val payload = try {
                json.decodeFromString<CachedPersonDetailPayload>(row.payload)
            } catch (error: SerializationException) {
                logger?.log(
                    LogLevel.Warning,
                    cacheLogTag,
                    "人物详情缓存根解码失败: ${row.person_id}",
                    error,
                )
                markPersonDetailRefCorrupt(serverId, userId, row.person_id, row.payload_version)
                return@forEach
            } catch (error: IllegalArgumentException) {
                logger?.log(
                    LogLevel.Warning,
                    cacheLogTag,
                    "人物详情缓存根格式无效: ${row.person_id}",
                    error,
                )
                markPersonDetailRefCorrupt(serverId, userId, row.person_id, row.payload_version)
                return@forEach
            }
            cache.cachedPersonDetailRefQueries.deleteByPerson(serverId, userId, row.person_id)
            insertPersonDetailRefs(
                serverId = serverId,
                userId = userId,
                personId = row.person_id,
                movieIds = payload.movies.map { it.mediaId },
                seriesIds = payload.series.map { it.mediaId },
                payloadVersion = row.payload_version,
            )
        }
    }

    private fun markPersonDetailRefCorrupt(
        serverId: String,
        userId: String,
        personId: String,
        payloadVersion: Long,
    ) {
        val queries = cache.cachedPersonDetailRefQueries
        queries.deleteByPerson(serverId, userId, personId)
        queries.insertOrReplace(
            server_id = serverId,
            user_id = userId,
            person_id = personId,
            ref_media_id = "",
            ref_kind = CachedPersonDetailRefKind.Corrupt.name,
            payload_version = payloadVersion,
        )
    }

    private fun insertPersonDetailRefs(
        serverId: String,
        userId: String,
        personId: String,
        movieIds: List<String>,
        seriesIds: List<String>,
        payloadVersion: Long,
    ) {
        val queries = cache.cachedPersonDetailRefQueries
        queries.insertOrReplace(
            server_id = serverId,
            user_id = userId,
            person_id = personId,
            ref_media_id = "",
            ref_kind = CachedPersonDetailRefKind.Indexed.name,
            payload_version = payloadVersion,
        )
        movieIds.forEach { movieId ->
            queries.insertOrReplace(
                server_id = serverId,
                user_id = userId,
                person_id = personId,
                ref_media_id = movieId,
                ref_kind = CachedPersonDetailRefKind.Movie.name,
                payload_version = payloadVersion,
            )
        }
        seriesIds.forEach { seriesId ->
            queries.insertOrReplace(
                server_id = serverId,
                user_id = userId,
                person_id = personId,
                ref_media_id = seriesId,
                ref_kind = CachedPersonDetailRefKind.Series.name,
                payload_version = payloadVersion,
            )
        }
    }

    private fun ensureDetailRefsBackfilled(scope: CacheScope) {
        val serverId = scope.serverId.value
        val userId = scope.userId.value
        val version = CachedMediaDetailPayload.VERSION
        val unindexed = cache.cachedMediaDetailRefQueries
            .selectUnindexedDetailsByScopeAndVersion(serverId, userId, version)
            .executeAsList()
        if (unindexed.isEmpty()) return
        unindexed.forEach { row ->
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
            cache.cachedMediaDetailRefQueries.deleteByDetail(serverId, userId, row.media_id)
            insertDetailRefs(
                serverId = serverId,
                userId = userId,
                detailMediaId = row.media_id,
                seriesId = payload.seriesId,
                seasonIds = payload.seasons.map { it.id },
                episodeIds = payload.episodes.map { it.id },
                payloadVersion = row.payload_version,
            )
        }
    }

    private fun insertDetailRefs(
        serverId: String,
        userId: String,
        detailMediaId: String,
        seriesId: String?,
        seasonIds: List<String>,
        episodeIds: List<String>,
        payloadVersion: Long,
    ) {
        val queries = cache.cachedMediaDetailRefQueries
        queries.insertOrReplace(
            server_id = serverId,
            user_id = userId,
            detail_media_id = detailMediaId,
            ref_media_id = detailMediaId,
            ref_kind = CachedMediaDetailRefKind.Self.name,
            payload_version = payloadVersion,
        )
        if (seriesId != null) {
            queries.insertOrReplace(
                server_id = serverId,
                user_id = userId,
                detail_media_id = detailMediaId,
                ref_media_id = seriesId,
                ref_kind = CachedMediaDetailRefKind.Series.name,
                payload_version = payloadVersion,
            )
        }
        seasonIds.forEach { seasonId ->
            queries.insertOrReplace(
                server_id = serverId,
                user_id = userId,
                detail_media_id = detailMediaId,
                ref_media_id = seasonId,
                ref_kind = CachedMediaDetailRefKind.Season.name,
                payload_version = payloadVersion,
            )
        }
        episodeIds.forEach { episodeId ->
            queries.insertOrReplace(
                server_id = serverId,
                user_id = userId,
                detail_media_id = detailMediaId,
                ref_media_id = episodeId,
                ref_kind = CachedMediaDetailRefKind.Episode.name,
                payload_version = payloadVersion,
            )
        }
    }

    private fun deleteUnreferencedImages(scope: CacheScope) {
        cache.cachedMediaImageQueries.deleteUnreferencedByScope(scope.serverId.value, scope.userId.value)
    }

    private enum class CachedImageSourceKind {
        Libraries,
        Genres,
    }

    private enum class CachedMediaDetailRefKind {
        Self,
        Series,
        Season,
        Episode,
    }

    private enum class CachedPersonDetailRefKind {
        Indexed,
        Corrupt,
        Movie,
        Series,
    }

}
