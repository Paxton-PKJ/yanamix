package me.paxton.yanamix.data.cache

import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.media.MediaImage
import me.paxton.yanamix.domain.media.MediaImageKind
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.playback.PlaybackPosition
import me.paxton.yanamix.domain.playback.WatchStatus
import me.paxton.yanamix.domain.playback.WatchedState

internal const val CachedMediaAggregateVersion: Long = 1L

internal fun CachedLibrary.toDomain(images: List<CachedMediaImage>): LibrarySummary? {
    val restoredImages = images.map { it.toDomain() ?: return null }
    return LibrarySummary(
        id = LibraryId(library_id),
        serverId = ServerId(server_id),
        name = name,
        supportedTypes = supported_types.split(",")
            .filter { it.isNotBlank() }
            .map { runCatching { MediaType.valueOf(it) }.getOrNull() ?: return null }
            .toSet(),
        images = restoredImages,
    )
}

/**
 * 缓存行 → 领域条目。**返回可空**，两种情况判该行损坏，由调用方
 * （`readCachedItems` / `readCachedMediaSummary`）把整份读判为 [CacheRead.Corrupt]：
 *
 * 1. `watched_status` 非空但无法解析。不得默认成 `Unwatched`——那会让「播放状态」筛选与继续观看
 *    进度静默给出错误结果（`.trellis/spec/backend/network-retry-cache-governance.md` §3 明禁
 *    default-to-false）。
 * 2. 独立用户状态（[CachedMediaUserState]）为 NULL 或其 `is_favorite` 为 NULL
 *    （P7.3：legacy `CachedMediaItem` 列已随 8.sqm 删除，判据退化为单 NULL——ADR-0065 §5 v1.x）。
 *    NULL 表示该来源尚未建立权威收藏值，读到即判损坏、回源取真值，不得默认成 false，
 *    否则详情页摘要态的收藏按钮会显示一个错值。
 */
internal fun CachedMediaItem.toDomain(
    images: List<CachedMediaImage>,
    userState: CachedMediaUserState? = null,
): MediaItem? {
    if (aggregate_version != CachedMediaAggregateVersion || projected_commit_id <= 0L) return null
    // P7.3：观看态唯一真相是独立表（ADR-0065）；无独立行或四列全为 null = 无观看记录
    // （watchedState == null，ADR-0065 §5 第一条）。当 watched_status 为 null 但播放进度
    // 列非空（如待同步/已确认的 SetProgress）时，从进度列派生状态；非空但无法解析则判损坏。
    val watched = when (
        val restored = userState?.toRestoredWatchedState(
            serverId = ServerId(server_id),
            userId = UserId(user_id),
            mediaId = MediaId(media_id),
        )
    ) {
        null -> null
        is RestoredWatchedState.Valid -> restored.value
        RestoredWatchedState.Corrupt -> return null
    }
    val favorite = userState?.is_favorite ?: return null
    val mediaType = MediaType.entries.firstOrNull { it.name == type } ?: return null
    val restoredImages = images.map { it.toDomain() ?: return null }
    return MediaItem(
        ref = MediaRef(ServerId(server_id), MediaId(media_id)),
        title = title,
        type = mediaType,
        libraryId = library_id?.let { LibraryId(it) },
        overview = overview,
        runtime = runtime_ms?.let { it.milliseconds },
        productionYear = production_year?.toInt(),
        productionEndYear = production_end_year?.toInt(),
        images = restoredImages,
        watchedState = watched,
        contentRating = content_rating?.takeIf { it.isNotBlank() },
        genres = decodeCachedStringList(genres),
        tags = decodeCachedStringList(tags),
        episodeCount = episode_count?.toInt(),
        communityRating = community_rating,
        isFavorite = favorite != 0L,
        // 集归属（ADR-0054）：四列皆可空且 NULL 合法（非集条目本来就没有），不参与损坏判定。
        // 缺了它们，继续观看卡会拿集标题当主标题、并把点击目标错指到集自身而非剧集页（见该列注释）。
        seriesRef = series_id?.let { MediaRef(ServerId(server_id), MediaId(it)) },
        seriesTitle = series_title,
        seasonNumber = season_number?.toInt(),
        episodeNumber = episode_number?.toInt(),
    )
}

internal sealed interface RestoredWatchedState {
    data class Valid(val value: WatchedState?) : RestoredWatchedState
    data object Corrupt : RestoredWatchedState
}

internal fun CachedMediaUserState.toRestoredWatchedState(
    serverId: ServerId,
    userId: UserId,
    mediaId: MediaId,
): RestoredWatchedState {
    val status = when (val raw = watched_status) {
        null -> {
            if (playback_position_ms == null &&
                playback_duration_ms == null &&
                last_played_epoch_ms == null
            ) {
                return RestoredWatchedState.Valid(null)
            }
            if (playback_position_ms != null && playback_position_ms > 0L) {
                WatchStatus.InProgress
            } else {
                WatchStatus.Unwatched
            }
        }
        else -> WatchStatus.entries.firstOrNull { it.name == raw }
            ?: return RestoredWatchedState.Corrupt
    }
    return RestoredWatchedState.Valid(
        WatchedState(
            serverId = serverId,
            userId = userId,
            mediaId = mediaId,
            status = status,
            position = playback_position_ms?.let {
                PlaybackPosition(position = it.milliseconds, duration = playback_duration_ms?.milliseconds)
            },
            lastPlayedDate = last_played_epoch_ms?.let { Instant.fromEpochMilliseconds(it) },
        ),
    )
}

internal fun CachedMediaImage.toDomain(): MediaImage? {
    val imageKind = MediaImageKind.entries.firstOrNull { it.name == kind } ?: return null
    return MediaImage(
        url = url,
        // 旧缓存行无 full_size_url（迁移前写入）时回退到 url，保持行为不崩；新行携带原图 URL 供 hero 使用。
        fullSizeUrl = full_size_url ?: url,
        kind = imageKind,
    )
}

/** 缓存表列表字段分隔符：U+001F，避免 genre/tag 显示名中的逗号被误切。 */
internal const val CachedStringListSeparator: String = "\u001F"

internal fun encodeCachedStringList(values: List<String>): String? =
    values.map { it.trim() }.filter { it.isNotEmpty() }.takeIf { it.isNotEmpty() }
        ?.joinToString(CachedStringListSeparator)

internal fun decodeCachedStringList(raw: String?): List<String> =
    raw?.split(CachedStringListSeparator)
        ?.map { it.trim() }
        ?.filter { it.isNotEmpty() }
        .orEmpty()
