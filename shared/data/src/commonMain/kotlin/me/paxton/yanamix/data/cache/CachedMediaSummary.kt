package me.paxton.yanamix.data.cache

import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.data.serialization.DataJson

/** One cache payload codec shared by summary/membership readers. */
internal val cachedMediaJson = DataJson.snapshot

// P7.1（ADR-0070 §6 判据 1）：Latest 随旧 suspend latest 读退役删除。活库已存的
// 'Latest' source_kind 行仍按普通贡献行处理——source_kind 只做字符串比较
// （!= WatchHistory.name），全仓无 valueOf/entries 反射（已核）。
internal enum class ItemCacheSource {
    Browse,
    WatchHistory,
    Favorites,
}

internal enum class CachedImageOwnerKind {
    Media,
    Library,
    Genre,
}

/**
 * SQLite 宿主参数上限下的分批大小（P5n .2f-b）。
 *
 * 依据是**客观平台限制**，不是防御性阈值：`SQLITE_MAX_VARIABLE_NUMBER` 在较新版本是 32,766，
 * 但 3.32.0 之前的默认值是 **999**；本项目的 Android 侧驱动版本随设备系统库而变，无法假定新值。
 * 三条集合查询各有 2 个固定占位（`server_id` / `user_id`），故一批 900 个 id 在 999 的下限下
 * 仍有余量。
 *
 * 为什么**不做运行时探测**：探测本身要发查询、要处理探测失败的分支，且结果会让同一份代码在不同
 * 设备上走不同批数，使「分批数 == ceil(N/B)」这类断言不可复算。取一个在已知下限下安全的定值，
 * 行为在所有平台一致。
 *
 * 分批**只是实现细节**：分批读的结果与逐条读逐字节相同（见 [readMediaSummaries]），
 * 不截断、不设条数上限、不改变成功路径。
 *
 * P5o.4（ADR-0069 §4.8.4）起第二个使用者：`MediaMembershipStore.replaceMembersAndWatermark`
 * 的本地所有权释放语句（`releaseLocallyOwnedByMediaIds`，同样 2 个固定占位 + IN 列表）共用
 * 本常量与同一条平台限制依据。
 */
internal const val MediaSummaryBatchSize: Int = 900

/**
 * 批量读缓存摘要（P5n .2f-b）。语义与逐条 [readMediaSummary] **完全一致**，只是把每条 3 次查询
 * 合并成每批 3 次：`3N + 3` ⇒ `3⌈N/900⌉ + 3`。
 *
 * 返回按**请求中出现的每个不同 id** 给出一个结果：行缺失 ⇒ [CacheRead.Miss]，
 * 行在但值不可接受 ⇒ [CacheRead.Corrupt]（reason 与逐条读同文本）。
 * 调用方据此保留自己的缺行语义，本函数不代为判整份损坏，也不静默跳过任何 id。
 *
 * 图片刻意沿用 [readMediaSummary] 的 `selectByOwnerIds` + [selectCanonicalImageRows]
 * （取该 media 全部来源再按规则选一份），**不是** `readCachedItems` 的 `selectBySourceOwnerIds`
 * （按单个 cacheKey 过滤）。两者选出的图片集不同，混用会静默改变 hero 图。
 */
internal fun YanamixCache.readMediaSummaries(
    scope: CacheScope,
    mediaIds: List<MediaId>,
): Map<MediaId, CacheRead<MediaItem>> {
    val distinctIds = mediaIds.distinct()
    if (distinctIds.isEmpty()) return emptyMap()
    return withReadTransaction {
        val results = LinkedHashMap<MediaId, CacheRead<MediaItem>>(distinctIds.size)
        distinctIds.chunked(MediaSummaryBatchSize).forEach { batch ->
            val rawIds = batch.map { it.value }
            val rows = cachedMediaItemQueries
                .selectByIds(scope.serverId.value, scope.userId.value, rawIds)
                .executeAsList()
                .associateBy { it.media_id }
            // 只按 owner 分组、**不**在此处做 canonical 选择：canonical 选择由
            // [toCachedMediaSummary] 内部完成，与逐条读同一处代码。若这里先选一次，
            // 那边会再选一次——当前规则下恰好幂等，但那是巧合，不是契约。
            val imagesByOwner = cachedMediaImageQueries
                .selectByOwnerIds(scope.serverId.value, scope.userId.value, CachedImageOwnerKind.Media.name, rawIds)
                .executeAsList()
                .groupBy { it.owner_id }
            val userStates = cachedMediaUserStateQueries
                .selectEffectiveUserStates(scope.serverId.value, scope.userId.value, rawIds)
                .executeAsList()
                .associateBy { it.media_id }
            batch.forEach { mediaId ->
                val row = rows[mediaId.value]
                results[mediaId] = if (row == null) {
                    CacheRead.Miss
                } else {
                    row.toCachedMediaSummary(imagesByOwner[mediaId.value].orEmpty(), userStates[mediaId.value])
                }
            }
        }
        results
    }
}

/**
 * 批量读有效用户态（P5n .2f-b），按 [MediaSummaryBatchSize] 分批合并成 `⌈N/900⌉` 条语句。
 *
 * 返回的是所有请求 id 的**并集** map。消费方 [CachedMediaDetailPayload.toDomain] 只按 id 做键查、
 * 从不遍历该 map 也不看其大小，故「并集」与「逐份精确集」对还原结果等价。
 */
internal fun YanamixCache.readEffectiveUserStates(
    scope: CacheScope,
    mediaIds: List<String>,
): Map<String, CachedMediaUserState> {
    val distinctIds = mediaIds.distinct()
    if (distinctIds.isEmpty()) return emptyMap()
    return withReadTransaction {
        val states = LinkedHashMap<String, CachedMediaUserState>(distinctIds.size)
        distinctIds.chunked(MediaSummaryBatchSize).forEach { batch ->
            cachedMediaUserStateQueries
                .selectEffectiveUserStates(scope.serverId.value, scope.userId.value, batch)
                .executeAsList()
                .forEach { states[it.media_id] = it }
        }
        states
    }
}

/**
 * 批量读仅来自活跃 Pending/InFlight 操作的用户态叠加，不关联已确认的 [CachedMediaUserState] 行。
 * 供未落库详情回退路径使用，避免陈旧已确认行覆盖刚从服务端取回的新状态。
 */
internal fun YanamixCache.readPendingUserStateOverlays(
    scope: CacheScope,
    mediaIds: List<String>,
): Map<String, CachedMediaUserState> {
    val distinctIds = mediaIds.distinct()
    if (distinctIds.isEmpty()) return emptyMap()
    val states = LinkedHashMap<String, CachedMediaUserState>(distinctIds.size)
    distinctIds.chunked(MediaSummaryBatchSize).forEach { batch ->
        cachedMediaUserStateQueries
            .selectPendingUserStateOverlays(scope.serverId.value, scope.userId.value, batch)
            .executeAsList()
            .forEach { states[it.media_id] = it }
    }
    return states
}

/** Shared by ordinary summary reads and local membership admission; preserves the three-query read. */
internal fun YanamixCache.readMediaSummary(scope: CacheScope, mediaId: MediaId): CacheRead<MediaItem> =
    withReadTransaction {
        val row = cachedMediaItemQueries
            .selectByIds(scope.serverId.value, scope.userId.value, listOf(mediaId.value))
            .executeAsOneOrNull()
            ?: return@withReadTransaction CacheRead.Miss
        val images = cachedMediaImageQueries
            .selectByOwnerIds(scope.serverId.value, scope.userId.value, CachedImageOwnerKind.Media.name, listOf(mediaId.value))
            .executeAsList()
        val userState = cachedMediaUserStateQueries
            .selectEffectiveUserStates(scope.serverId.value, scope.userId.value, listOf(mediaId.value))
            .executeAsOneOrNull()
        row.toCachedMediaSummary(images, userState)
    }

internal fun CachedMediaItem.toCachedMediaSummary(
    images: List<CachedMediaImage>,
    userState: CachedMediaUserState?,
): CacheRead<MediaItem> {
    val item = toDomain(selectCanonicalImageRows(images)[media_id].orEmpty(), userState)
        ?: return CacheRead.Corrupt(
            "Cached item $media_id has an unparseable type, image kind, watched_status, or no known favorite value.",
        )
    return CacheRead.Hit(item, cached_at_epoch_ms)
}

private fun selectCanonicalImageRows(rows: List<CachedMediaImage>) =
    rows.groupBy { it.owner_id }.mapValues { (_, ownerRows) ->
        val sourceGroups = ownerRows.groupBy { it.source_key }
        val preferredGroups = sourceGroups.values.filter { sourceRows ->
            sourceRows.firstOrNull()?.source_kind != ItemCacheSource.WatchHistory.name
        }
        val candidates = preferredGroups.ifEmpty { sourceGroups.values.toList() }
        candidates.maxWithOrNull(
            compareBy<List<CachedMediaImage>>(
                { sourceRows -> sourceRows.maxOf { it.cached_at_epoch_ms } },
                { sourceRows -> sourceRows.firstOrNull()?.source_key.orEmpty() },
            ),
        ).orEmpty()
    }
