package me.paxton.yanamix.data.cache

import kotlin.time.Duration.Companion.milliseconds
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.media.MediaImage
import me.paxton.yanamix.domain.media.MediaImageKind
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaType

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

internal fun CachedMediaItem.toDomain(images: List<CachedMediaImage>): MediaItem = MediaItem(
    ref = MediaRef(ServerId(server_id), MediaId(media_id)),
    title = title,
    type = runCatching { MediaType.valueOf(type) }.getOrDefault(MediaType.Unknown),
    libraryId = library_id?.let { LibraryId(it) },
    overview = overview,
    runtime = runtime_ms?.let { it.milliseconds },
    productionYear = production_year?.toInt(),
    productionEndYear = production_end_year?.toInt(),
    images = images.map { it.toDomain() },
    watchedState = null,
    contentRating = content_rating?.takeIf { it.isNotBlank() },
    genres = decodeCachedStringList(genres),
    tags = decodeCachedStringList(tags),
    episodeCount = episode_count?.toInt(),
    communityRating = community_rating,
)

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
