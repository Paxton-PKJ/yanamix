package me.paxton.yanamix.data.media

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import me.paxton.yanamix.data.cache.CachedMediaItem
import me.paxton.yanamix.data.cache.CacheScope
import me.paxton.yanamix.domain.media.GenreQuery
import me.paxton.yanamix.domain.media.LibraryQuery
import me.paxton.yanamix.domain.media.MediaQuery

private const val BROWSE_V8_PAYLOAD_SEGMENT_COUNT = 11
private const val BROWSE_V9_PAYLOAD_SEGMENT_COUNT = 13

internal fun cacheFamilyKey(cacheKey: String): String {
    val parts = cacheKey.split(':')
    if (parts.size < 2 || !parts[1].startsWith("v") || !parts[1].drop(1).all(Char::isDigit)) {
        return cacheKey
    }
    val version = parts[1].drop(1).toIntOrNull()
    val payload = parts.drop(2)
    val normalizedPayload = if (
        parts.first() == "browse" &&
        version != null &&
        version >= 9 &&
        payload.size == BROWSE_V9_PAYLOAD_SEGMENT_COUNT &&
        payload[BROWSE_V8_PAYLOAD_SEGMENT_COUNT].isEmpty() &&
        payload[BROWSE_V8_PAYLOAD_SEGMENT_COUNT + 1].isEmpty()
    ) {
        // v9 在 v8 末尾追加了 genreName 与 tagId 两段；两者皆空时归一化回 v8 的 family_key，
        // 使升级后首次写入未筛选 v9 快照能按 family_key 等值查询命中并退休真实 v8 快照，
        // 同时保持所有非空 genreName/tagId 组合拥有各自独立的 family_key。
        payload.dropLast(2)
    } else {
        payload
    }
    return (listOf(parts.first()) + normalizedPayload).joinToString(":")
}

internal fun LibraryQuery.librariesCacheKey(scope: CacheScope): String = buildString {
    // v3：图片改双 URL（服务端缩略图 url + 原图 full_size_url，见 ADR-0030/0045）；v2 缓存行只存无尺寸
    //   参数的原图 url，命中会让约束卡片继续拉原图客户端降采样发糊，故递增使旧行失效后按新策略重拉。
    append("libraries:v3:").append(scope.serverId.value).append(":").append(scope.userId.value)
    append(":").append(mediaTypes.map { it.name }.sorted().joinToString(","))
}

internal fun GenreQuery.genresCacheKey(scope: CacheScope): String =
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
internal fun MediaQuery.watchHistoryCacheKey(scope: CacheScope): String = buildString {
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
internal fun MediaQuery.favoritesCacheKey(scope: CacheScope): String = buildString {
    append("favorites:v2:").append(scope.serverId.value).append(":").append(scope.userId.value)
    append(":").append(libraryId?.value.orEmpty())
    append(":").append(mediaTypes.map { it.name }.sorted().joinToString(","))
    append(":").append(page.offset)
    append(":").append(page.limit?.toString().orEmpty())
    append(":").append(favoritePeople)
}

private fun escapeCacheKeySegment(value: String): String =
    value.replace("%", "%25").replace(":", "%3A")

internal fun MediaQuery.browseCacheKey(scope: CacheScope): String = buildString {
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
    // v9：补齐 genreName（空白归一并转义 `%`/`:`）与 tagId 段——v8 键省略两者，导致详情页流派筛选、
    //   标签筛选与无筛选库浏览碰撞同一快照，故递增使既有 v8 行立即失效。
    append("browse:v9:").append(scope.serverId.value).append(":").append(scope.userId.value)
    append(":").append(libraryId?.value.orEmpty())
    append(":").append(genreId?.value.orEmpty())
    append(":").append(mediaTypes.map { it.name }.sorted().joinToString(","))
    append(":").append(recursive?.toString().orEmpty())
    append(":").append(sort?.field?.name.orEmpty())
    append(":").append(sort?.direction?.name.orEmpty())
    append(":").append(page.offset)
    append(":").append(page.limit?.toString().orEmpty())
    append(":").append(favoritePeople)
    append(":").append(escapeCacheKeySegment(genreName?.takeIf { it.isNotBlank() }.orEmpty()))
    append(":").append(tagId?.value.orEmpty())
}
