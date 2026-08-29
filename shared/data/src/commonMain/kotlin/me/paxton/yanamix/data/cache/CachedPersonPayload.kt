package me.paxton.yanamix.data.cache

import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PersonId
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.media.ExternalIdSource
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.PersonDetail
import me.paxton.yanamix.domain.media.PersonSearchItem

/**
 * `CachedPersonDetail.payload` 与 `CachedPersonList.payload` 的结构（ADR-0059）。
 *
 * **这是 data 层的镜像 DTO，不是 domain 类型**——沿用 [CachedMediaDetailPayload] 的全部取舍：
 * domain 全树零序列化注解、枚举存 `name` 而非 ordinal、`Duration` 存毫秒、`Instant` 存 epoch 毫秒、
 * `serverId` / `userId` 不入 payload（恒等于本行的 scope，读取时补回）。
 *
 * [ImagePayload] 直接复用 `CachedMediaDetailPayload.kt` 里的同包 internal 定义，不重复定义一份：
 * 人物图片与媒体图片是同一个 `MediaImage` 类型，两份镜像会立刻分叉。
 */
@Serializable
internal data class CachedPersonDetailPayload(
    // name 必须入 payload：还原 PersonRef 需要它（PersonRef 三个字段全必需），
    // 而它刻意**不在**主键里（见 CachedPersonDetail.sq 表头）。
    @SerialName("n") val name: String,
    @SerialName("ov") val overview: String? = null,
    @SerialName("im") val images: List<ImagePayload> = emptyList(),
    @SerialName("xid") val externalIds: Map<String, String> = emptyMap(),
    @SerialName("mv") val movies: List<PersonWorkPayload> = emptyList(),
    @SerialName("sr") val series: List<PersonWorkPayload> = emptyList(),
) {
    companion object {
        /**
         * payload 结构版本。**改动本文件里任何字段的含义 / 名称 / 类型时必须递增。**
         * 读取端比较该值，不等即当作未命中（旧行不是损坏，只是结构已经不认了）。
         */
        // Long 而非 Int：SQLDelight 把 INTEGER 列映射成 Long。
        const val VERSION: Long = 1L
    }
}

/**
 * `CachedPersonList.payload` 的结构（ADR-0059）——收藏演员页签的整份列表快照。
 *
 * 包一层对象而不直接序列化 `List<PersonSummaryPayload>`：给将来可能的列表级字段
 * （总数、服务端排序标记等）留位置，且顶层是 object 时加字段不会破坏旧行的解码。
 */
@Serializable
internal data class CachedPersonListPayload(
    @SerialName("p") val people: List<PersonSummaryPayload> = emptyList(),
) {
    companion object {
        const val VERSION: Long = 1L
    }
}

/** 人物摘要（`PersonSearchItem` 的镜像）。 */
@Serializable
internal data class PersonSummaryPayload(
    @SerialName("pid") val personId: String,
    @SerialName("n") val name: String,
    @SerialName("ov") val overview: String? = null,
    @SerialName("im") val images: List<ImagePayload> = emptyList(),
)

/**
 * 参演作品（`MediaItem` 的镜像）。
 *
 * 与 [CachedMediaItem] 那张表的列**刻意不共用一套映射**：那是关系表的列，这是 blob 里的字段，
 * 两者演进节奏不同（那边加列要 ALTER TABLE + 递增缓存键，这边只递增 payload 版本）。
 */
@Serializable
internal data class PersonWorkPayload(
    @SerialName("id") val mediaId: String,
    @SerialName("t") val title: String,
    @SerialName("ty") val type: String,
    @SerialName("li") val libraryId: String? = null,
    @SerialName("ov") val overview: String? = null,
    @SerialName("rt") val runtimeMs: Long? = null,
    @SerialName("py") val productionYear: Int? = null,
    @SerialName("pey") val productionEndYear: Int? = null,
    @SerialName("im") val images: List<ImagePayload> = emptyList(),
    @SerialName("ws") val watchedState: WatchedStatePayload? = null,
    @SerialName("st") val seriesTitle: String? = null,
    @SerialName("sid") val seriesId: String? = null,
    @SerialName("sn") val seasonNumber: Int? = null,
    @SerialName("en") val episodeNumber: Int? = null,
    @SerialName("cr") val contentRating: String? = null,
    @SerialName("g") val genres: List<String> = emptyList(),
    @SerialName("tg") val tags: List<String> = emptyList(),
    @SerialName("ec") val episodeCount: Int? = null,
    @SerialName("fav") val isFavorite: Boolean = false,
    @SerialName("cmr") val communityRating: Double? = null,
)

// --- domain → payload ---

internal fun PersonDetail.toPayload(): CachedPersonDetailPayload = CachedPersonDetailPayload(
    name = name,
    overview = overview,
    images = images.map { it.toPayload() },
    externalIds = externalIds.entries.associate { (source, id) -> source.name to id },
    movies = movies.map { it.toPersonWorkPayload() },
    series = series.map { it.toPersonWorkPayload() },
)

internal fun List<PersonSearchItem>.toPersonListPayload(): CachedPersonListPayload =
    CachedPersonListPayload(people = map { it.toPayload() })

private fun PersonSearchItem.toPayload() = PersonSummaryPayload(
    personId = ref.personId.value,
    name = name,
    overview = overview,
    images = images.map { it.toPayload() },
)

private fun MediaItem.toPersonWorkPayload() = PersonWorkPayload(
    mediaId = ref.mediaId.value,
    title = title,
    type = type.name,
    libraryId = libraryId?.value,
    overview = overview,
    runtimeMs = runtime?.inWholeMilliseconds,
    productionYear = productionYear,
    productionEndYear = productionEndYear,
    images = images.map { it.toPayload() },
    watchedState = watchedState?.toPayload(),
    seriesTitle = seriesTitle,
    seriesId = seriesRef?.mediaId?.value,
    seasonNumber = seasonNumber,
    episodeNumber = episodeNumber,
    contentRating = contentRating,
    genres = genres,
    tags = tags,
    episodeCount = episodeCount,
    isFavorite = isFavorite,
    communityRating = communityRating,
)

// --- payload → domain ---

/**
 * 还原整份人物详情。[scope] 提供 payload 里刻意省掉的 serverId / userId。
 * [personId] 来自行的主键——它不在 payload 里。
 *
 * 返回 `null` 表示**该行不可接受**（枚举名已不认识）。调用方据此判 [CacheRead.Corrupt] 回源重建，
 * **不做「猜一个默认值」**：猜 `MediaType.Unknown` 会让参演 rail 上的卡片按错类型渲染、
 * 点进去落到错的详情形态。
 */
internal fun CachedPersonDetailPayload.toDomain(scope: CacheScope, personId: PersonId): PersonDetail? {
    val restoredImages = images.map { it.toDomain() ?: return null }
    return PersonDetail(
        ref = PersonRef(scope.serverId, personId, name),
        name = name,
        overview = overview,
        images = restoredImages,
        // 不认识的 provider 来源整份作废而不是丢掉那一条：externalIds 撑着人物外链行，
        // 少一个 key 会让那一行静默少一个入口，那是错值而不是缺值（沿用 ADR-0056 的判据）。
        externalIds = externalIds.entries.associate { (name, id) ->
            (ExternalIdSource.entries.firstOrNull { it.name == name } ?: return null) to id
        },
        movies = movies.map { it.toDomain(scope) ?: return null },
        series = series.map { it.toDomain(scope) ?: return null },
    )
}

/** 还原收藏演员列表。语义同上：任一成员不可接受则整份作废。 */
internal fun CachedPersonListPayload.toDomain(scope: CacheScope): List<PersonSearchItem>? =
    people.map { it.toDomain(scope) ?: return null }

private fun PersonSummaryPayload.toDomain(scope: CacheScope): PersonSearchItem? {
    val restoredImages = images.map { it.toDomain() ?: return null }
    return PersonSearchItem(
        ref = PersonRef(scope.serverId, PersonId(personId), name),
        name = name,
        overview = overview,
        images = restoredImages,
    )
}

private fun PersonWorkPayload.toDomain(scope: CacheScope): MediaItem? {
    val mediaType = MediaType.entries.firstOrNull { it.name == type } ?: return null
    val restoredImages = images.map { it.toDomain() ?: return null }
    val restoredWatchedState = watchedState?.let { it.toDomain(scope) ?: return null }
    return MediaItem(
        ref = MediaRef(scope.serverId, MediaId(mediaId)),
        title = title,
        type = mediaType,
        libraryId = libraryId?.let { LibraryId(it) },
        overview = overview,
        runtime = runtimeMs?.milliseconds,
        productionYear = productionYear,
        images = restoredImages,
        watchedState = restoredWatchedState,
        seriesTitle = seriesTitle,
        seriesRef = seriesId?.let { MediaRef(scope.serverId, MediaId(it)) },
        seasonNumber = seasonNumber,
        episodeNumber = episodeNumber,
        contentRating = contentRating,
        genres = genres,
        tags = tags,
        episodeCount = episodeCount,
        isFavorite = isFavorite,
        productionEndYear = productionEndYear,
        communityRating = communityRating,
    )
}
