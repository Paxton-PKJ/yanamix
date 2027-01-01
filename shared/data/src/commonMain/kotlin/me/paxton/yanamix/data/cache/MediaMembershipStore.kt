package me.paxton.yanamix.data.cache

import kotlin.time.Instant
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.playback.WatchStatus

/**
 * P7.5（ADR-0069 §4.10 v1.37）：P5p.2 起两轴同源（同步只拉两份清单，水位均取清单
 * serverDate−1s），双列合并为单列 `watermark_epoch_ms`。值本身零生产读点——它的
 * 唯一作用是「非空 = 成员投影就绪」（`selectInitializedScopes`）。
 */
data class MediaSyncWatermark(
    val watermark: MembershipSyncWatermark?,
)

data class MediaMembershipState(
    val watermark: MediaSyncWatermark,
    val lastRefreshEpochMs: Long?,
)

@JvmInline
value class MembershipSyncWatermark(val value: Instant)

internal enum class MembershipListKind {
    Favorites,
    WatchHistory,
}

internal enum class LocalMembershipAdmission {
    Added,
    MissingSummary,
    CorruptSummary,
    /** P5p.5b：本地无独立摘要，但已缓存其所属剧集详情，摘要行由详情 blob 派生后准入。 */
    AddedFromSeriesDetail;

    /** P5p.5a：入队留证/跳过判定的公共值——成员已入表即非跳过（.5b 的派生准入也归此类）。 */
    val isAdmitted: Boolean
        get() = this == Added || this == AddedFromSeriesDetail
}

/** Persists derived library membership and the two independent server watermarks in one database. */
class MediaMembershipStore(
    private val cache: YanamixCache,
) {
    /**
     * Caller owns the queue transaction. Never commits an independent membership transaction.
     *
     * P5p.1（ADR-0069 §4.10）：本机准入不再解析库——本地有可读摘要即入成员表。旧的
     * `MissingLibrary`/`CorruptSeriesContext`/`AmbiguousLibrary` 三种失败与
     * `cachedSeriesLibraryId` 归属回退（P5k 方案 A）随库维度一并删除。
     *
     * P5p.5b（ADR-0069 §4.5 v1.34）：`Miss` 分支在 [materializeDetailSummary] 钩子非空时先
     * 尝试**从已缓存详情（Self / Season / Episode）派生摘要**（服务器给过的数据，非伪造）——
     * 派生成功即入成员表并返回 [LocalMembershipAdmission.AddedFromSeriesDetail]；钩子为空
     * （替身/未注册）或派生不到任何有效详情时保持 [LocalMembershipAdmission.MissingSummary]。
     * 钩子在调用方（`PendingOperationStore.enqueue`）的同一事务内执行。
     */
    internal fun admitLocalMember(
        scope: CacheScope,
        mediaId: MediaId,
        materializeDetailSummary: ((CacheScope, MediaId) -> Boolean)? = null,
    ): LocalMembershipAdmission =
        when (val read = cache.readMediaSummary(scope, mediaId)) {
            is CacheRead.Hit -> {
                cache.cachedMediaLibraryMembershipQueries.insertOrReplaceLocal(
                    scope.serverId.value, scope.userId.value, mediaId.value,
                )
                LocalMembershipAdmission.Added
            }
            CacheRead.Miss -> {
                if (materializeDetailSummary != null && materializeDetailSummary(scope, mediaId)) {
                    cache.cachedMediaLibraryMembershipQueries.insertOrReplaceLocal(
                        scope.serverId.value, scope.userId.value, mediaId.value,
                    )
                    LocalMembershipAdmission.AddedFromSeriesDetail
                } else {
                    LocalMembershipAdmission.MissingSummary
                }
            }
            is CacheRead.Corrupt -> LocalMembershipAdmission.CorruptSummary
        }

    /**
     * 以完整清单替换远端成员并推进水位（P5p.2，ADR-0069 §4.10；P5o.4 §4.8.4 的释放语义延续）。
     *
     * 同步拉的是收藏与 Resume 的**完整清单**，替换是正确语义：清单之外的远端成员
     * （local_intent = 0）退休；local_intent = 1 的本机声明行保留，被清单观察到的
     * （members 去重）在该批 `releaseLocallyOwnedByMediaIds` 中释放——服务器在清单里返回
     * 该媒体即视为观察；成员表已无库维度，释放天然不限库。
     *
     * 单一事务内顺序固定：`deleteRemoteByScope` → 成员 `insertOrIgnore` → 本地所有权释放 →
     * 水位 upsert，四者要么一起提交、要么一起回滚（水位不越过未释放的所有权，与 §3.2 同一
     * 原子性口径）。释放按 [MediaSummaryBatchSize] 分批，空集零语句；分批只是语句数问题，
     * 不截断、不设条数上限。本机声明行（intent=1）只随显式清除
     * （[SqlCacheLifecycle] 的 deleteByServer/deleteByUser/deleteAll）消失。
     */
    fun replaceMembersAndWatermark(
        serverId: ServerId,
        userId: UserId,
        members: List<MediaId>,
        watermark: MediaSyncWatermark,
        lastRefreshEpochMs: Long,
    ) {
        cache.transaction {
            val distinctMembers = members.distinct()
            cache.cachedMediaLibraryMembershipQueries.deleteRemoteByScope(
                server_id = serverId.value,
                user_id = userId.value,
            )
            distinctMembers.forEach { mediaId ->
                cache.cachedMediaLibraryMembershipQueries.insertOrIgnore(
                    server_id = serverId.value,
                    user_id = userId.value,
                    media_id = mediaId.value,
                )
            }
            // 释放必须在 insertOrIgnore 之后、水位之前：与成员写入同事务，水位不越过未释放
            // 的所有权（§3.2 同一原子性口径）。
            distinctMembers.map { it.value }
                .chunked(MediaSummaryBatchSize).forEach { batch ->
                    cache.cachedMediaLibraryMembershipQueries.releaseLocallyOwnedByMediaIds(
                        server_id = serverId.value,
                        user_id = userId.value,
                        media_id = batch,
                    )
                }
            cache.cachedMediaSyncWatermarkQueries.upsert(
                server_id = serverId.value,
                user_id = userId.value,
                watermark_epoch_ms = watermark.watermark?.value?.toEpochMilliseconds(),
                last_refresh_epoch_ms = lastRefreshEpochMs,
            )
        }
    }

    /**
     * 全列表对账（P5p.2，ADR-0069 §4.10）：committed 用户态里「收藏但不在收藏清单」/
     * 「有续播位置但不在 Resume 清单」的行清零。
     *
     * - **只在成员表范围内对账**：列表之外从未同步过的条目不碰。调用时机必须在
     *   [replaceMembersAndWatermark] **之前**——对账范围是「本次同步前的成员集」，含被本次
     *   清单移出的条目（别的设备取消收藏/看完移出续播 ⇒ committed 清零，这正是移除型变更
     *   唯一的带回通道）。
     * - **守卫 `cached_at < responseReceivedAtEpochMs`**：比列表响应更晚写入的 committed 行
     *   （队列刚确认的）不动；pending 行在 PendingOperation 表，天然不受影响。有效态 =
     *   pending 覆盖 committed（P4），故本对账不改任何用户可见的有效值语义，只清除过期
     *   的 committed 基线。
     * - **分批**：`NOT IN ?` 不能按宿主参数上限分批（拆批语义会错），故先 SELECT 候选 id、
     *   Kotlin 侧减去清单 id，再对差集按 [MediaSummaryBatchSize] 分批 UPDATE（差集 UPDATE
     *   不重复子查询/守卫——id 集已含两者，同一事务内无并发写入）。watched_status 没有
     *   完整清单可依，不对账（已知局限，见 fix report）。
     */
    internal fun reconcileCommittedState(
        scope: CacheScope,
        favoriteIds: Set<MediaId>,
        resumableIds: Set<MediaId>,
        responseReceivedAtEpochMs: Long,
    ) {
        val staleFavoriteIds = cache.cachedMediaUserStateQueries
            .selectFavoriteIdsForReconciliation(
                serverId = scope.serverId.value,
                userId = scope.userId.value,
                responseReceivedAtEpochMs = responseReceivedAtEpochMs,
            )
            .executeAsList().toSet() - favoriteIds.map(MediaId::value).toSet()
        staleFavoriteIds.chunked(MediaSummaryBatchSize).forEach { batch ->
            cache.cachedMediaUserStateQueries.clearFavoriteByMediaIds(
                server_id = scope.serverId.value,
                user_id = scope.userId.value,
                media_id = batch,
            )
        }
        val staleResumeIds = cache.cachedMediaUserStateQueries
            .selectResumableIdsForReconciliation(
                serverId = scope.serverId.value,
                userId = scope.userId.value,
                responseReceivedAtEpochMs = responseReceivedAtEpochMs,
            )
            .executeAsList().toSet() - resumableIds.map(MediaId::value).toSet()
        staleResumeIds.chunked(MediaSummaryBatchSize).forEach { batch ->
            cache.cachedMediaUserStateQueries.clearResumePositionByMediaIds(
                server_id = scope.serverId.value,
                user_id = scope.userId.value,
                media_id = batch,
            )
        }
    }

    /**
     * 单列表刷新对账：必须在调用方已开启的刷新写入事务内、且在返回条目的摘要与用户态落库之后调用。
     *
     * 1. 将本次服务器返回的媒体条目准入 [CachedMediaLibraryMembership]（`insertOrIgnore`），
     *    并按 [MediaSummaryBatchSize] 分批释放已被服务器观察到的本机所有权（`local_intent = 0`）。
     * 2. 当 [reconcileAbsent] 为 true（完整无作用域清单）时：
     *    - 按 [kind] 与 [mediaTypes]（非空时按 `CachedMediaItem.type` 过滤）选出
     *      `cached_at_epoch_ms < responseReceivedAtEpochMs` 的过期 committed 行，减去本次返回集后
     *      按 [MediaSummaryBatchSize] 分批清零对应状态列。
     *    - 仅对本次被清零的条目中满足 `local_intent = 0`、既不再收藏也不再续播且无活跃
     *      `PendingOperation` 的远端成员执行退休删除。
     *    - 若当前作用域成员投影已初始化（`watermark_epoch_ms IS NOT NULL`），单调推进
     *      `CachedMediaSyncWatermark.last_refresh_epoch_ms`；绝不初始化未就绪作用域。
     */
    internal fun reconcileSingleListRefresh(
        scope: CacheScope,
        kind: MembershipListKind,
        returnedMediaIds: List<MediaId>,
        reconcileAbsent: Boolean,
        mediaTypes: Set<MediaType>,
        responseReceivedAtEpochMs: Long,
    ) {
        val distinctReturnedIds = returnedMediaIds.map(MediaId::value).distinct()
        distinctReturnedIds.forEach { mediaId ->
            cache.cachedMediaLibraryMembershipQueries.insertOrIgnore(
                server_id = scope.serverId.value,
                user_id = scope.userId.value,
                media_id = mediaId,
            )
        }
        distinctReturnedIds.chunked(MediaSummaryBatchSize).forEach { batch ->
            cache.cachedMediaLibraryMembershipQueries.releaseLocallyOwnedByMediaIds(
                server_id = scope.serverId.value,
                user_id = scope.userId.value,
                media_id = batch,
            )
        }
        if (!reconcileAbsent) return
        val returnedIdSet = distinctReturnedIds.toSet()
        val mediaTypeNames = mediaTypes.map(MediaType::name)
        val staleIds = when (kind) {
            MembershipListKind.Favorites -> {
                val candidates = if (mediaTypeNames.isEmpty()) {
                    cache.cachedMediaUserStateQueries.selectFavoriteIdsForReconciliation(
                        serverId = scope.serverId.value,
                        userId = scope.userId.value,
                        responseReceivedAtEpochMs = responseReceivedAtEpochMs,
                    ).executeAsList()
                } else {
                    cache.cachedMediaUserStateQueries.selectFavoriteIdsForReconciliationByMediaTypes(
                        serverId = scope.serverId.value,
                        userId = scope.userId.value,
                        responseReceivedAtEpochMs = responseReceivedAtEpochMs,
                        mediaTypes = mediaTypeNames,
                    ).executeAsList()
                }
                val diff = candidates.toSet() - returnedIdSet
                diff.chunked(MediaSummaryBatchSize).forEach { batch ->
                    cache.cachedMediaUserStateQueries.clearFavoriteByMediaIds(
                        server_id = scope.serverId.value,
                        user_id = scope.userId.value,
                        media_id = batch,
                    )
                }
                diff
            }
            MembershipListKind.WatchHistory -> {
                val candidates = if (mediaTypeNames.isEmpty()) {
                    cache.cachedMediaUserStateQueries.selectResumableIdsForReconciliation(
                        serverId = scope.serverId.value,
                        userId = scope.userId.value,
                        responseReceivedAtEpochMs = responseReceivedAtEpochMs,
                    ).executeAsList()
                } else {
                    cache.cachedMediaUserStateQueries.selectResumableIdsForReconciliationByMediaTypes(
                        serverId = scope.serverId.value,
                        userId = scope.userId.value,
                        responseReceivedAtEpochMs = responseReceivedAtEpochMs,
                        mediaTypes = mediaTypeNames,
                    ).executeAsList()
                }
                val diff = candidates.toSet() - returnedIdSet
                diff.chunked(MediaSummaryBatchSize).forEach { batch ->
                    cache.cachedMediaUserStateQueries.clearResumePositionByMediaIds(
                        server_id = scope.serverId.value,
                        user_id = scope.userId.value,
                        media_id = batch,
                    )
                }
                diff
            }
        }
        staleIds.chunked(MediaSummaryBatchSize).forEach { batch ->
            cache.cachedMediaLibraryMembershipQueries.deleteInactiveRemoteByMediaIds(
                serverId = scope.serverId.value,
                userId = scope.userId.value,
                mediaIds = batch,
            )
        }
        cache.cachedMediaSyncWatermarkQueries.updateLastRefreshIfInitialized(
            lastRefreshEpochMs = responseReceivedAtEpochMs,
            serverId = scope.serverId.value,
            userId = scope.userId.value,
        )
    }

    fun allMediaIds(serverId: ServerId, userId: UserId): List<MediaId> =
        cache.cachedMediaLibraryMembershipQueries
            .selectAllMediaIds(serverId.value, userId.value)
            .executeAsList()
            .map(::MediaId)

    fun watermark(serverId: ServerId, userId: UserId): MediaSyncWatermark {
        return state(serverId, userId).watermark
    }

    fun state(serverId: ServerId, userId: UserId): MediaMembershipState {
        val row = cache.cachedMediaSyncWatermarkQueries.selectByScope(serverId.value, userId.value).executeAsOneOrNull()
        return MediaMembershipState(
            watermark = MediaSyncWatermark(
                watermark = row?.watermark_epoch_ms?.let(Instant::fromEpochMilliseconds)?.let(::MembershipSyncWatermark),
            ),
            lastRefreshEpochMs = row?.last_refresh_epoch_ms,
        )
    }

    fun unplayedItemCount(serverId: ServerId, userId: UserId, episodeIds: List<MediaId>): Int {
        if (episodeIds.isEmpty()) return 0
        val watched = cache.readEffectiveUserStates(CacheScope(serverId, userId), episodeIds.map(MediaId::value))
        return episodeIds.count { watched[it.value]?.watched_status != WatchStatus.Watched.name }
    }

    fun writeWatermark(serverId: ServerId, userId: UserId, watermark: MediaSyncWatermark) {
        cache.cachedMediaSyncWatermarkQueries.upsert(
            server_id = serverId.value,
            user_id = userId.value,
            watermark_epoch_ms = watermark.watermark?.value?.toEpochMilliseconds(),
            last_refresh_epoch_ms = null,
        )
    }

}
