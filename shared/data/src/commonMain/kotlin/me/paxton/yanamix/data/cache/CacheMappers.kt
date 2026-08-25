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

internal fun CachedLibrary.toDomain(images: List<CachedMediaImage>): LibrarySummary = LibrarySummary(
    id = LibraryId(library_id),
    serverId = ServerId(server_id),
    name = name,
    supportedTypes = supported_types.split(",")
        .filter { it.isNotBlank() }
        .mapNotNull { runCatching { MediaType.valueOf(it) }.getOrNull() }
        .toSet(),
    images = images.map { it.toDomain() },
)

/**
 * 缓存行 → 领域条目。**返回可空**：`watched_status` 非空但无法解析时返回 `null`，由调用方
 * （`readCachedItems`）把整份快照判为 [CacheRead.Corrupt]。不得默认成 `Unwatched`——
 * 那会让「播放状态」筛选与继续观看进度静默给出错误结果
 * （`.trellis/spec/backend/network-retry-cache-governance.md` §3 明禁 default-to-false）。
 */
internal fun CachedMediaItem.toDomain(images: List<CachedMediaImage>): MediaItem? {
    // 四列全为 null ⇔ 无观看记录。只要 watched_status 有值就必须解析成功，否则该行损坏。
    val watched = if (watched_status == null) {
        null
    } else {
        val status = WatchStatus.entries.firstOrNull { it.name == watched_status } ?: return null
        WatchedState(
            serverId = ServerId(server_id),
            userId = UserId(user_id),
            mediaId = MediaId(media_id),
            status = status,
            position = playback_position_ms?.let {
                PlaybackPosition(position = it.milliseconds, duration = playback_duration_ms?.milliseconds)
            },
            lastPlayedDate = last_played_epoch_ms?.let { Instant.fromEpochMilliseconds(it) },
        )
    }
    return MediaItem(
        ref = MediaRef(ServerId(server_id), MediaId(media_id)),
        title = title,
        type = runCatching { MediaType.valueOf(type) }.getOrDefault(MediaType.Unknown),
        libraryId = library_id?.let { LibraryId(it) },
        overview = overview,
        runtime = runtime_ms?.let { it.milliseconds },
        productionYear = production_year?.toInt(),
        productionEndYear = production_end_year?.toInt(),
        images = images.map { it.toDomain() },
        watchedState = watched,
        contentRating = content_rating?.takeIf { it.isNotBlank() },
        genres = decodeCachedStringList(genres),
        tags = decodeCachedStringList(tags),
        episodeCount = episode_count?.toInt(),
        communityRating = community_rating,
    )
}

internal fun CachedMediaImage.toDomain(): MediaImage = MediaImage(
    url = url,
    // 旧缓存行无 full_size_url（迁移前写入）时回退到 url，保持行为不崩；新行携带原图 URL 供 hero 使用。
    fullSizeUrl = full_size_url ?: url,
    kind = runCatching { MediaImageKind.valueOf(kind) }.getOrDefault(MediaImageKind.Primary),
)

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
