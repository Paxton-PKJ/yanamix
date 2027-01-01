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
import me.paxton.yanamix.domain.media.EpisodeSummary
import me.paxton.yanamix.domain.media.ExternalIdSource
import me.paxton.yanamix.domain.media.ExternalLink
import me.paxton.yanamix.domain.media.sanitizeExternalHttpUrl
import me.paxton.yanamix.domain.media.MediaChapter
import me.paxton.yanamix.domain.media.MediaCredit
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaImage
import me.paxton.yanamix.domain.media.MediaImageKind
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.SeasonSummary
import me.paxton.yanamix.domain.playback.WatchStatus
import me.paxton.yanamix.domain.playback.WatchedState

/**
 * `CachedMediaDetail.payload` 的结构（ADR-0056）。
 *
 * **这是 data 层的镜像 DTO，不是 domain 类型。** 刻意不给 `MediaDetail` 及其嵌套类型加
 * `@Serializable`：`shared/domain` 全树零序列化注解是既有约定，破了它就等于让领域模型开始承担
 * 「怎么落盘」的责任，且以后每加一个字段都要同时想它的序列化形态。镜像的代价是这一份样板映射代码，
 * 换来的是 domain 不动、且缓存格式可以独立演进（见 [VERSION]）。
 *
 * **枚举一律存 `name` 字符串而不是 ordinal**：ordinal 会因为枚举里插入一个成员而让所有旧行错位，
 * 而那种错位是静默的（读出来是另一个合法值）。存 name 时，删掉或改名一个成员会让解码失败 ⇒
 * 走 [CacheRead.Corrupt] 显式回源，而不是悄悄给出错值。
 *
 * **`Duration` 存毫秒、`Instant` 存 epoch 毫秒**：两者都是平台无关的整数表示，
 * 不引入 kotlinx-datetime 的序列化器依赖。
 */
@Serializable
internal data class CachedMediaDetailPayload(
    @SerialName("t") val title: String,
    @SerialName("ty") val type: String,
    @SerialName("si") val seriesId: String? = null,
    @SerialName("li") val libraryId: String? = null,
    @SerialName("ov") val overview: String? = null,
    @SerialName("rt") val runtimeMs: Long? = null,
    @SerialName("dc") val dateCreatedEpochMs: Long? = null,
    @SerialName("py") val productionYear: Int? = null,
    @SerialName("pey") val productionEndYear: Int? = null,
    @SerialName("cr") val contentRating: String? = null,
    @SerialName("cmr") val communityRating: Double? = null,
    @SerialName("g") val genres: List<String> = emptyList(),
    @SerialName("xid") val externalIds: Map<String, String> = emptyMap(),
    @SerialName("xl") val externalLinks: List<LinkPayload> = emptyList(),
    @SerialName("im") val images: List<ImagePayload> = emptyList(),
    @SerialName("cd") val credits: List<CreditPayload> = emptyList(),
    @SerialName("se") val seasons: List<SeasonPayload> = emptyList(),
    @SerialName("ep") val episodes: List<EpisodePayload> = emptyList(),
    @SerialName("ch") val chapters: List<ChapterPayload> = emptyList(),
) {
    companion object {
        /**
         * payload 结构版本。**改动本文件里任何字段的含义 / 名称 / 类型时必须递增。**
         *
         * 读取端比较该值，不等即当作未命中（见 `CachedMediaDetail.sq` 的 `payload_version` 注释）：
         * 旧版本写的行不是「损坏」，只是结构已经不认了，回源重建即可。这条通道替代了 schema 迁移——
         * 本表只有一个 blob 列，没有可 ALTER 的业务列。
         */
        // Long 而非 Int：SQLDelight 把 INTEGER 列映射成 Long，写入与比较都在该类型上进行。
        const val VERSION: Long = 3L
    }
}

@Serializable
internal data class LinkPayload(
    @SerialName("n") val name: String,
    @SerialName("u") val url: String,
)

@Serializable
internal data class ImagePayload(
    @SerialName("u") val url: String,
    @SerialName("f") val fullSizeUrl: String,
    @SerialName("k") val kind: String,
)

@Serializable
internal data class CreditPayload(
    @SerialName("n") val name: String,
    @SerialName("r") val role: String? = null,
    @SerialName("c") val category: String? = null,
    @SerialName("im") val image: ImagePayload? = null,
    // personRef 的 serverId 不入 payload：它恒等于本行的 server_id（读取时补回），存了只是冗余。
    @SerialName("pid") val personId: String? = null,
    @SerialName("pn") val personName: String? = null,
)

@Serializable
internal data class SeasonPayload(
    @SerialName("id") val id: String,
    @SerialName("t") val title: String,
    @SerialName("sn") val seasonNumber: Int? = null,
    @SerialName("ec") val episodeCount: Int? = null,
    @SerialName("cmr") val communityRating: Double? = null,
    @SerialName("ov") val overview: String? = null,
    @SerialName("im") val images: List<ImagePayload> = emptyList(),
    @SerialName("xl") val externalLinks: List<LinkPayload> = emptyList(),
)

@Serializable
internal data class EpisodePayload(
    @SerialName("id") val id: String,
    @SerialName("t") val title: String,
    @SerialName("sn") val seasonNumber: Int? = null,
    @SerialName("en") val episodeNumber: Int? = null,
    @SerialName("rt") val runtimeMs: Long? = null,
    @SerialName("ov") val overview: String? = null,
    @SerialName("im") val images: List<ImagePayload> = emptyList(),
    @SerialName("dc") val dateCreatedEpochMs: Long? = null,
    @SerialName("xl") val externalLinks: List<LinkPayload> = emptyList(),
    @SerialName("ch") val chapters: List<ChapterPayload> = emptyList(),
)

@Serializable
internal data class ChapterPayload(
    @SerialName("t") val title: String? = null,
    @SerialName("sp") val startPositionMs: Long,
    @SerialName("iu") val imageUrl: String? = null,
)

// --- domain → payload ---

internal fun MediaDetail.toPayload(): CachedMediaDetailPayload = CachedMediaDetailPayload(
    title = title,
    type = type.name,
    seriesId = seriesId?.value,
    libraryId = libraryId?.value,
    overview = overview,
    runtimeMs = runtime?.inWholeMilliseconds,
    dateCreatedEpochMs = dateCreated?.toEpochMilliseconds(),
    productionYear = productionYear,
    productionEndYear = productionEndYear,
    contentRating = contentRating,
    communityRating = communityRating,
    genres = genres,
    externalIds = externalIds.entries.associate { (source, id) -> source.name to id },
    externalLinks = externalLinks.map { it.toPayload() },
    images = images.map { it.toPayload() },
    credits = credits.map { it.toPayload() },
    seasons = seasons.map { it.toPayload() },
    episodes = episodes.map { it.toPayload() },
    chapters = chapters.map { it.toPayload() },
)

private fun ExternalLink.toPayload() = LinkPayload(name = name, url = url)

// internal（非 private）：人物缓存（ADR-0059）复用同一份映射。MediaImage / WatchedState 是同一个
// domain 类型，各写一份镜像映射必然分叉——分叉后两张表存出结构不同的同名字段，且没有编译期约束。
internal fun MediaImage.toPayload() = ImagePayload(url = url, fullSizeUrl = fullSizeUrl, kind = kind.name)

private fun MediaCredit.toPayload() = CreditPayload(
    name = name,
    role = role,
    category = category,
    image = image?.toPayload(),
    personId = personRef?.personId?.value,
    personName = personRef?.name,
)

private fun SeasonSummary.toPayload() = SeasonPayload(
    id = id.value,
    title = title,
    seasonNumber = seasonNumber,
    episodeCount = episodeCount,
    communityRating = communityRating,
    overview = overview,
    images = images.map { it.toPayload() },
    externalLinks = externalLinks.map { it.toPayload() },
)

private fun EpisodeSummary.toPayload() = EpisodePayload(
    id = id.value,
    title = title,
    seasonNumber = seasonNumber,
    episodeNumber = episodeNumber,
    runtimeMs = runtime?.inWholeMilliseconds,
    overview = overview,
    images = images.map { it.toPayload() },
    dateCreatedEpochMs = dateCreated?.toEpochMilliseconds(),
    externalLinks = externalLinks.map { it.toPayload() },
    chapters = chapters.map { it.toPayload() },
)

private fun MediaChapter.toPayload() = ChapterPayload(
    title = title,
    startPositionMs = startPosition.inWholeMilliseconds,
    imageUrl = imageUrl,
)

// --- payload → domain ---

/**
 * 还原整份详情。[scope] 提供 payload 里刻意省掉的 serverId / userId（它们恒等于本行的 scope）。
 *
 * 返回 `null` 表示**该行不可接受**（枚举名已不认识 ⇒ 是删过/改过名的成员）。调用方据此判
 * [CacheRead.Corrupt] 并回源重建，**不做「猜一个默认值」**——把不认识的 `MediaType` 当成
 * `Unknown`、或把不认识的 `WatchStatus` 当成 `Unwatched`，都会在详情页上显示一个错值
 * （前者影响季/集栏是否渲染，后者影响「已看」按钮）。见 `.trellis/spec/backend/network-retry-cache-governance.md` §3。
 */
internal fun CachedMediaDetailPayload.toDomain(
    scope: CacheScope,
    mediaId: MediaId,
    userStates: Map<String, CachedMediaUserState>,
): MediaDetail? {
    val mediaType = MediaType.entries.firstOrNull { it.name == type } ?: return null
    val rootUserState = userStates[mediaId.value]?.toDetailUserState(scope) ?: return null
    val restoredEpisodes = episodes.map { it.toDomain(scope, userStates) ?: return null }
    val episodesBySeasonNumber = if (seasons.isEmpty()) {
        emptyMap()
    } else {
        buildMap<Int, MutableList<EpisodeSummary>> {
            for (episode in restoredEpisodes) {
                val number = episode.seasonNumber ?: continue
                getOrPut(number) { mutableListOf() }.add(episode)
            }
        }
    }
    return MediaDetail(
        ref = MediaRef(scope.serverId, mediaId),
        title = title,
        type = mediaType,
        seriesId = seriesId?.let { MediaId(it) },
        libraryId = libraryId?.let { LibraryId(it) },
        overview = overview,
        runtime = runtimeMs?.milliseconds,
        dateCreated = dateCreatedEpochMs?.let { Instant.fromEpochMilliseconds(it) },
        productionYear = productionYear,
        productionEndYear = productionEndYear,
        contentRating = contentRating,
        communityRating = communityRating,
        genres = genres,
        // 不认识的 provider 来源整份作废而不是丢掉那一条：externalIds 是判同强键，
        // 少一个 key 会让判同静默降级到弱键（标「可能是」），那是个错值而不是缺值。
        externalIds = externalIds.entries.associate { (name, id) ->
            (ExternalIdSource.entries.firstOrNull { it.name == name } ?: return null) to id
        },
        externalLinks = externalLinks.mapNotNull { it.toDomain() },
        images = images.map { it.toDomain() ?: return null },
        credits = credits.map { it.toDomain(scope) ?: return null },
        watchedState = rootUserState.watchedState,
        isFavorite = rootUserState.isFavorite,
        seasons = seasons.map { season ->
            val seasonEpisodes = season.seasonNumber?.let { number -> episodesBySeasonNumber[number].orEmpty() }
            season.toDomain(scope, userStates, seasonEpisodes) ?: return null
        },
        episodes = restoredEpisodes,
        chapters = chapters.map { it.toDomain() },
    )
}

private fun LinkPayload.toDomain(): ExternalLink? {
    val cleanName = name.takeIf { it.isNotBlank() } ?: return null
    val cleanUrl = sanitizeExternalHttpUrl(url) ?: return null
    return ExternalLink(name = cleanName, url = cleanUrl)
}

internal fun ImagePayload.toDomain(): MediaImage? {
    val imageKind = MediaImageKind.entries.firstOrNull { it.name == kind } ?: return null
    return MediaImage(url = url, fullSizeUrl = fullSizeUrl, kind = imageKind)
}

private fun CreditPayload.toDomain(scope: CacheScope): MediaCredit? {
    val restoredImage = image?.let { it.toDomain() ?: return null }
    return MediaCredit(
        name = name,
        role = role,
        category = category,
        image = restoredImage,
        // personId 与 personName 同时存在才还原 PersonRef：PersonRef 两者都必需（见其 KDoc），
        // 缺任一就是「只展示、不可跳转」，与写入侧 personRef == null 的情形等价。
        personRef = if (personId != null && personName != null) {
            PersonRef(scope.serverId, PersonId(personId), personName)
        } else {
            null
        },
    )
}

internal data class DetailUserState(
    val watchedState: WatchedState?,
    val isFavorite: Boolean,
    val unplayedItemCount: Int?,
)

internal fun CachedMediaUserState.toDetailUserState(scope: CacheScope): DetailUserState? {
    val restoredWatchedState = when (
        val restored = toRestoredWatchedState(
            serverId = scope.serverId,
            userId = scope.userId,
            mediaId = MediaId(media_id),
        )
    ) {
        is RestoredWatchedState.Valid -> restored.value
        RestoredWatchedState.Corrupt -> return null
    }
    val favorite = is_favorite ?: return null
    return DetailUserState(
        watchedState = restoredWatchedState,
        isFavorite = favorite != 0L,
        unplayedItemCount = unplayed_item_count?.toInt(),
    )
}

private fun SeasonPayload.toDomain(
    scope: CacheScope,
    userStates: Map<String, CachedMediaUserState>,
    seasonEpisodes: List<EpisodeSummary>?,
): SeasonSummary? {
    val userState = userStates[id]?.toDetailUserState(scope) ?: return null
    // ADR-0069 §4.3: incomplete/unknown episode context cannot prove a local season count. Keep the
    // existing server value in that case, rather than treating missing episodes/states as unwatched
    // or fabricating zero. The complete path reuses the same effective-state read, with no extra SQL.
    val unplayedItemCount = computeSeasonUnplayedItemCount(
        episodeCount = episodeCount,
        seasonEpisodes = seasonEpisodes,
        fallbackUnplayedItemCount = userState.unplayedItemCount,
    )
    return SeasonSummary(
        id = MediaId(id),
        title = title,
        seasonNumber = seasonNumber,
        episodeCount = episodeCount,
        communityRating = communityRating,
        overview = overview,
        images = images.map { it.toDomain() ?: return null },
        externalLinks = externalLinks.mapNotNull { it.toDomain() },
        watchedState = userState.watchedState,
        isFavorite = userState.isFavorite,
        unplayedItemCount = unplayedItemCount,
    )
}

private fun computeSeasonUnplayedItemCount(
    episodeCount: Int?,
    seasonEpisodes: List<EpisodeSummary>?,
    fallbackUnplayedItemCount: Int?,
): Int? {
    if (episodeCount == null || seasonEpisodes == null || seasonEpisodes.size != episodeCount) {
        return fallbackUnplayedItemCount
    }
    if (episodeCount == 0) return 0
    val seenIds = HashSet<MediaId>(episodeCount)
    var unplayed = 0
    for (episode in seasonEpisodes) {
        val watchedState = episode.watchedState ?: return fallbackUnplayedItemCount
        if (!seenIds.add(episode.id)) return fallbackUnplayedItemCount
        if (watchedState.status != WatchStatus.Watched) {
            unplayed++
        }
    }
    return unplayed
}

private fun EpisodePayload.toDomain(
    scope: CacheScope,
    userStates: Map<String, CachedMediaUserState>,
): EpisodeSummary? {
    val userState = userStates[id]?.toDetailUserState(scope) ?: return null
    return EpisodeSummary(
        id = MediaId(id),
        title = title,
        seasonNumber = seasonNumber,
        episodeNumber = episodeNumber,
        runtime = runtimeMs?.milliseconds,
        overview = overview,
        images = images.map { it.toDomain() ?: return null },
        watchedState = userState.watchedState,
        isFavorite = userState.isFavorite,
        dateCreated = dateCreatedEpochMs?.let { Instant.fromEpochMilliseconds(it) },
        externalLinks = externalLinks.mapNotNull { it.toDomain() },
        chapters = chapters.map { it.toDomain() },
    )
}

private fun ChapterPayload.toDomain() = MediaChapter(
    title = title,
    startPosition = startPositionMs.milliseconds,
    imageUrl = imageUrl,
)
