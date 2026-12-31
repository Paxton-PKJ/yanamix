package me.paxton.yanamix.datasource.emby.mapper

import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant
import me.paxton.yanamix.datasource.emby.dto.EmbyBaseItemDto
import me.paxton.yanamix.datasource.emby.dto.EmbyPersonDto
import me.paxton.yanamix.datasource.emby.dto.EmbyUserItemDataDto
import me.paxton.yanamix.datasource.emby.http.EmbyEndpoint
import me.paxton.yanamix.datasource.emby.http.EmbyQueryParameter
import me.paxton.yanamix.datasource.emby.http.EmbyRequest
import me.paxton.yanamix.datasource.emby.http.EmbyHttpClient
import me.paxton.yanamix.datasource.emby.http.get
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PersonId
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.datasource.emby.dto.EmbyExternalUrlDto
import me.paxton.yanamix.domain.media.EpisodeSummary
import me.paxton.yanamix.domain.media.ExternalIdSource
import me.paxton.yanamix.domain.media.ExternalLink
import me.paxton.yanamix.domain.media.sanitizeExternalHttpUrl
import me.paxton.yanamix.domain.media.Genre
import me.paxton.yanamix.domain.media.GenreId
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.media.MediaChapter
import me.paxton.yanamix.domain.media.MediaCredit
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaImage
import me.paxton.yanamix.domain.media.MediaImageKind
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.PersonDetail
import me.paxton.yanamix.domain.media.PersonSearchItem
import me.paxton.yanamix.domain.media.SeasonSummary
import me.paxton.yanamix.domain.settings.MediaImageQuality
import me.paxton.yanamix.domain.playback.PlaybackPosition
import me.paxton.yanamix.domain.playback.WatchStatus
import me.paxton.yanamix.domain.playback.WatchedState

internal fun EmbyBaseItemDto.toLibrarySummary(
    serverId: ServerId,
    imageUrlFactory: (String, MediaImageKind, String?) -> MediaImage,
): LibrarySummary? {
    val itemId = id?.takeIf { it.isNotBlank() } ?: return null
    return LibrarySummary(
        id = LibraryId(itemId),
        serverId = serverId,
        name = name?.takeIf { it.isNotBlank() } ?: itemId,
        supportedTypes = collectionTypeToSupportedTypes(collectionType),
        images = toMediaImages(itemId, imageUrlFactory),
    )
}

internal fun EmbyBaseItemDto.toGenre(
    serverId: ServerId,
    libraryId: LibraryId,
    imageUrlFactory: (String, MediaImageKind, String?) -> MediaImage,
): Genre? {
    val itemId = id?.takeIf { it.isNotBlank() } ?: return null
    return Genre(
        id = GenreId(itemId),
        serverId = serverId,
        libraryId = libraryId,
        name = name?.takeIf { it.isNotBlank() } ?: itemId,
        images = toMediaImages(itemId, imageUrlFactory),
    )
}

internal fun EmbyBaseItemDto.toTag(
    serverId: ServerId,
    libraryId: LibraryId,
    imageUrlFactory: (String, MediaImageKind, String?) -> MediaImage,
): me.paxton.yanamix.domain.media.Tag? {
    val itemId = id?.takeIf { it.isNotBlank() } ?: return null
    return me.paxton.yanamix.domain.media.Tag(
        id = me.paxton.yanamix.domain.media.TagId(itemId),
        serverId = serverId,
        libraryId = libraryId,
        name = name?.takeIf { it.isNotBlank() } ?: itemId,
        images = toMediaImages(itemId, imageUrlFactory),
    )
}

internal fun EmbyBaseItemDto.toMediaItem(
    serverId: ServerId,
    userId: UserId,
    imageUrlFactory: (String, MediaImageKind, String?) -> MediaImage,
): MediaItem? {
    val itemId = id?.takeIf { it.isNotBlank() } ?: return null
    val mediaType = type.toMediaType()
    return MediaItem(
        ref = MediaRef(serverId, MediaId(itemId)),
        title = name?.takeIf { it.isNotBlank() } ?: originalTitle?.takeIf { it.isNotBlank() } ?: itemId,
        type = mediaType,
        libraryId = parentId?.takeIf { it.isNotBlank() }?.let(::LibraryId),
        overview = overview,
        runtime = runTimeTicks.toDuration(),
        productionYear = productionYear ?: premiereDate.toIsoYearOrNull(),
        productionEndYear = endDate.toIsoYearOrNull(),
        images = toMediaImages(itemId, imageUrlFactory),
        watchedState = userData?.toWatchedState(serverId, userId, MediaId(itemId), runTimeTicks.toDuration()),
        seriesTitle = seriesName?.takeIf { it.isNotBlank() },
        seriesRef = seriesId?.takeIf { it.isNotBlank() }?.let { MediaRef(serverId, MediaId(it)) },
        seasonNumber = parentIndexNumber,
        episodeNumber = indexNumber,
        contentRating = officialRating?.takeIf { it.isNotBlank() },
        genres = genres.filter { it.isNotBlank() },
        tags = tags.filter { it.isNotBlank() },
        // 集数角标语义：Series 显示全季总集数（RecursiveItemCount），Season 显示该季集数（ChildCount，
        // 即 Season 的直接子项）。两字段皆 Emby Fields 门控，须在查询 Fields 显式请求。电影等类型不显示集数。
        episodeCount = when (mediaType) {
            MediaType.Series -> recursiveItemCount
            MediaType.Season -> childCount
            else -> null
        },
        isFavorite = userData?.isFavorite ?: false,
        communityRating = resolveDisplayRating(communityRating, criticRating),
    )
}

internal fun EmbyBaseItemDto.toMediaDetail(
    serverId: ServerId,
    userId: UserId,
    imageUrlFactory: (String, MediaImageKind, String?) -> MediaImage,
    chapterImageUrlFactory: (String, Int, String?) -> String,
    seasons: List<SeasonSummary> = emptyList(),
    episodes: List<EpisodeSummary> = emptyList(),
): MediaDetail? {
    val itemId = id?.takeIf { it.isNotBlank() } ?: return null
    val mediaId = MediaId(itemId)
    return MediaDetail(
        ref = MediaRef(serverId, mediaId),
        title = name?.takeIf { it.isNotBlank() } ?: originalTitle?.takeIf { it.isNotBlank() } ?: itemId,
        type = type.toMediaType(),
        seriesId = seriesId?.takeIf { it.isNotBlank() }?.let(::MediaId),
        libraryId = parentId?.takeIf { it.isNotBlank() }?.let(::LibraryId),
        overview = overview,
        runtime = runTimeTicks.toDuration(),
        dateCreated = dateCreated.toInstantOrNull(),
        productionYear = productionYear ?: premiereDate.toIsoYearOrNull(),
        productionEndYear = endDate.toIsoYearOrNull(),
        contentRating = officialRating?.takeIf { it.isNotBlank() },
        communityRating = resolveDisplayRating(communityRating, criticRating),
        genres = genres.filter { it.isNotBlank() },
        externalIds = providerIds.toExternalIds(),
        externalLinks = externalUrls.toExternalLinks(),
        images = toMediaImages(itemId, imageUrlFactory),
        credits = people.mapNotNull { it.toMediaCredit(serverId, imageUrlFactory) },
        watchedState = userData?.toWatchedState(serverId, userId, mediaId, runTimeTicks.toDuration()),
        isFavorite = userData?.isFavorite ?: false,
        seasons = seasons,
        episodes = episodes,
        chapters = toMediaChapters(itemId, chapterImageUrlFactory),
    )
}

internal fun EmbyBaseItemDto.toSeasonSummary(
    serverId: ServerId,
    userId: UserId,
    imageUrlFactory: (String, MediaImageKind, String?) -> MediaImage,
): SeasonSummary? {
    val itemId = id?.takeIf { it.isNotBlank() } ?: return null
    val mediaId = MediaId(itemId)
    return SeasonSummary(
        id = mediaId,
        title = name?.takeIf { it.isNotBlank() } ?: itemId,
        seasonNumber = indexNumber,
        episodeCount = childCount,
        communityRating = resolveDisplayRating(communityRating, criticRating),
        overview = overview,
        externalLinks = externalUrls.toExternalLinks(),
        images = primaryImageOnly(itemId, imageUrlFactory),
        watchedState = userData?.toSeasonWatchedState(serverId, userId, mediaId),
        isFavorite = userData?.isFavorite ?: false,
        unplayedItemCount = userData?.unplayedItemCount,
    )
}

internal fun EmbyBaseItemDto.toEpisodeSummary(
    serverId: ServerId,
    userId: UserId,
    imageUrlFactory: (String, MediaImageKind, String?) -> MediaImage,
    chapterImageUrlFactory: (String, Int, String?) -> String,
): EpisodeSummary? {
    val itemId = id?.takeIf { it.isNotBlank() } ?: return null
    val mediaId = MediaId(itemId)
    return EpisodeSummary(
        id = mediaId,
        title = name?.takeIf { it.isNotBlank() } ?: itemId,
        seasonNumber = parentIndexNumber,
        episodeNumber = indexNumber,
        runtime = runTimeTicks.toDuration(),
        overview = overview,
        externalLinks = externalUrls.toExternalLinks(),
        images = primaryImageOnly(itemId, imageUrlFactory),
        watchedState = userData?.toWatchedState(serverId, userId, mediaId, runTimeTicks.toDuration()),
        isFavorite = userData?.isFavorite ?: false,
        dateCreated = dateCreated.toInstantOrNull(),
        chapters = toMediaChapters(itemId, chapterImageUrlFactory),
    )
}

private fun EmbyPersonDto.toMediaCredit(
    serverId: ServerId,
    imageUrlFactory: (String, MediaImageKind, String?) -> MediaImage,
): MediaCredit? {
    val displayName = name?.takeIf { it.isNotBlank() } ?: return null
    val personId = id?.takeIf { it.isNotBlank() }
    return MediaCredit(
        name = displayName,
        role = role?.takeIf { it.isNotBlank() },
        category = type?.takeIf { it.isNotBlank() },
        image = personId?.let { imageUrlFactory(it, MediaImageKind.Primary, primaryImageTag) },
        // 同时需要 personId 与 name 才能寻址人物详情与参演作品；缺任一只展示不可跳转。
        personRef = personId?.let { PersonRef(serverId, PersonId(it), displayName) },
    )
}

// 人物详情：人物条目的 BaseItemDto + 参演作品列表（已按 Movie / Series 拆分）。
internal fun EmbyBaseItemDto.toPersonDetail(
    ref: PersonRef,
    imageUrlFactory: (String, MediaImageKind, String?) -> MediaImage,
    movies: List<MediaItem>,
    series: List<MediaItem>,
): PersonDetail {
    val itemId = id?.takeIf { it.isNotBlank() }
    return PersonDetail(
        ref = ref,
        name = name?.takeIf { it.isNotBlank() } ?: ref.name,
        overview = overview?.takeIf { it.isNotBlank() },
        images = itemId?.let { primaryImageOnly(it, imageUrlFactory) }.orEmpty(),
        externalIds = providerIds.toExternalIds(),
        movies = movies,
        series = series,
    )
}

internal fun EmbyBaseItemDto.toPersonSearchItem(
    serverId: ServerId,
    imageUrlFactory: (String, MediaImageKind, String?) -> MediaImage,
): PersonSearchItem? {
    val itemId = id?.takeIf { it.isNotBlank() } ?: return null
    val displayName = name?.takeIf { it.isNotBlank() } ?: itemId
    return PersonSearchItem(
        ref = PersonRef(serverId, PersonId(itemId), displayName),
        name = displayName,
        overview = overview?.takeIf { it.isNotBlank() },
        images = primaryImageOnly(itemId, imageUrlFactory),
    )
}

// 生成媒体图片的双 URL：
// - fullSizeUrl：无尺寸参数的原图，供 hero/全幅大图（fullSize 消费点）使用。
// - url：按图片类型附带服务端 MaxWidth/MaxHeight/Quality 的缩略图，供约束卡片/网格/rail 使用，
//   让服务端做高质量 resize，避免客户端对原图低质量解码期降采样导致发糊（见 ADR-0030/0045）。
// Logo/LogoLight 不限尺寸（url == fullSizeUrl）：logo 常用于 hero 大尺寸且为透明图，保留原图。
internal fun EmbyHttpClient.imageUrl(
    itemId: String,
    kind: MediaImageKind,
    tag: String?,
): MediaImage {
    val embyType = kind.toEmbyImageType()
    val fullSizeUrl = buildUrl(
        EmbyRequest.get(
            endpoint = EmbyEndpoint.itemImage(itemId, embyType),
            queryParameters = listOfNotNull(tag?.let { EmbyQueryParameter("Tag", it) }),
        ),
    ).toString()
    // 按当前质量档位（High/Medium/Low）把基准显示框放大为服务端目标尺寸；档位在 URL 生成瞬间同步读取。
    val maxSize = kind.constrainedMaxSize(sizeTierProvider.current())
    val url = if (maxSize == null) {
        fullSizeUrl
    } else {
        buildUrl(
            EmbyRequest.get(
                endpoint = EmbyEndpoint.itemImage(itemId, embyType),
                queryParameters = listOfNotNull(
                    tag?.let { EmbyQueryParameter("Tag", it) },
                    EmbyQueryParameter("MaxWidth", maxSize.first.toString()),
                    EmbyQueryParameter("MaxHeight", maxSize.second.toString()),
                    EmbyQueryParameter("Quality", EmbyImageQuality.toString()),
                ),
            ),
        ).toString()
    }
    return MediaImage(url = url, fullSizeUrl = fullSizeUrl, kind = kind)
}

// 约束卡片的服务端目标最大像素 = 该类型在 App 内最大约束显示框（基准 1×）× 质量档位倍率
// （High 2× / Medium 1.5× / Low 1×，给高 DPI 与悬浮 1.06× 放大留余量，见 MediaImageQuality）。
// null = 不限尺寸（Logo 类，走原图）。基准显示框依据见 docs/adr 图片尺寸档位记录。
private fun MediaImageKind.constrainedMaxSize(quality: MediaImageQuality): Pair<Int, Int>? {
    val base = constrainedBaseSize() ?: return null
    val m = quality.sizeMultiplier
    return (base.first * m).roundToInt() to (base.second * m).roundToInt()
}

private fun MediaImageKind.constrainedBaseSize(): Pair<Int, Int>? = when (this) {
    // Primary 2:3：最大约束框 140×210dp
    MediaImageKind.Primary -> 140 to 210
    // Backdrop / Thumbnail 16:9：最大约束框约 280×158dp
    MediaImageKind.Backdrop -> 280 to 158
    MediaImageKind.Thumbnail -> 280 to 158
    // Banner 4:1：最大约束框约 360×90dp
    MediaImageKind.Banner -> 360 to 90
    // Logo 常用于 hero 大尺寸、且透明图缩放损失明显，保留原图。
    MediaImageKind.Logo -> null
    MediaImageKind.LogoLight -> null
}

// 章节缩略图基准显示框（16:9，详情页 200×112dp 卡），与 Backdrop/Thumbnail 同档。
private val ChapterImageBaseSize: Pair<Int, Int> = 280 to 158

// Emby 图片 Quality 默认 90（0-100），官方文档称多数场景足够；此处对缩略图显式声明以固定行为。
private const val EmbyImageQuality = 90

// 章节缩略图走独立端点 Items/{id}/Images/Chapter/{index}，与标准 itemImage(type) 不同：
// Emby 用章节序号而非图片类型寻址章节图。见 docs/external/emby-sdk Documentation: GET /Items/{Id}/Images/Chapter/{Index}。
// 章节缩略图恒为约束显示（详情页 200×112dp 16:9 卡，无 hero 消费），故直接附带服务端尺寸参数取缩略图，
// 与 Backdrop/Thumbnail 同档（560×316）。章节图无独立 fullSize 需求，返回单一 URL 即可。
internal fun EmbyHttpClient.chapterImageUrl(
    itemId: String,
    index: Int,
    tag: String?,
): String {
    val m = sizeTierProvider.current().sizeMultiplier
    val maxWidth = (ChapterImageBaseSize.first * m).roundToInt()
    val maxHeight = (ChapterImageBaseSize.second * m).roundToInt()
    return buildUrl(
        EmbyRequest.get(
            endpoint = EmbyEndpoint.itemChapterImage(itemId, index),
            queryParameters = listOfNotNull(
                tag?.let { EmbyQueryParameter("Tag", it) },
                EmbyQueryParameter("MaxWidth", maxWidth.toString()),
                EmbyQueryParameter("MaxHeight", maxHeight.toString()),
                EmbyQueryParameter("Quality", EmbyImageQuality.toString()),
            ),
        ),
    ).toString()
}

internal fun Long?.toDuration(): Duration? = this?.let { (it / ticksPerMillisecond).milliseconds }

internal fun Duration.toEmbyTicks(): Long = inWholeMilliseconds * ticksPerMillisecond

private fun String?.toMediaType(): MediaType = when (this) {
    "Movie" -> MediaType.Movie
    "Series" -> MediaType.Series
    "Season" -> MediaType.Season
    "Episode" -> MediaType.Episode
    "BoxSet", "Playlist" -> MediaType.Collection
    "Folder", "CollectionFolder", "UserView" -> MediaType.Folder
    else -> MediaType.Unknown
}

private fun collectionTypeToSupportedTypes(collectionType: String?): Set<MediaType> = when (collectionType) {
    "movies" -> setOf(MediaType.Movie)
    "tvshows" -> setOf(MediaType.Series)
    "boxsets" -> setOf(MediaType.Collection)
    else -> emptySet()
}

private fun EmbyBaseItemDto.toMediaImages(
    itemId: String,
    imageUrlFactory: (String, MediaImageKind, String?) -> MediaImage,
): List<MediaImage> = listOfNotNull(
    imageTags.imageFor("Primary", MediaImageKind.Primary, itemId, imageUrlFactory),
    // Emby 把 Backdrop 标签放在独立的 BackdropImageTags 数组字段，不在 ImageTags 字典里。
    backdropImageTags.firstOrNull()?.let { tag ->
        imageUrlFactory(itemId, MediaImageKind.Backdrop, tag)
    },
    // Prefer the item's own Logo; fall back to the parent (series) Logo so an episode shows the series
    // logo on the player overlay. Episodes have no own Logo, only ParentLogo* fields.
    imageTags.imageFor("Logo", MediaImageKind.Logo, itemId, imageUrlFactory)
        ?: parentLogo(imageUrlFactory),
    imageTags.imageFor("LogoLightColor", MediaImageKind.LogoLight, itemId, imageUrlFactory),
    imageTags.imageFor("Thumb", MediaImageKind.Thumbnail, itemId, imageUrlFactory),
    imageTags.imageFor("Banner", MediaImageKind.Banner, itemId, imageUrlFactory),
)

private fun EmbyBaseItemDto.parentLogo(
    imageUrlFactory: (String, MediaImageKind, String?) -> MediaImage,
): MediaImage? {
    val parentItemId = parentLogoItemId?.takeIf { it.isNotBlank() } ?: return null
    val tag = parentLogoImageTag?.takeIf { it.isNotBlank() } ?: return null
    return imageUrlFactory(parentItemId, MediaImageKind.Logo, tag)
}

// Season/episode 卡片只需要 Primary 海报/缩略图，缺失时返回空列表，不引入专用 image mapper。
private fun EmbyBaseItemDto.primaryImageOnly(
    itemId: String,
    imageUrlFactory: (String, MediaImageKind, String?) -> MediaImage,
): List<MediaImage> = listOfNotNull(
    imageTags.imageFor("Primary", MediaImageKind.Primary, itemId, imageUrlFactory),
)

// Emby BaseItemDto.Chapters 逐章节映射为领域 MediaChapter：
// - index 取自章节在数组中的顺序（Emby 章节图端点按序号寻址）。
// - startPosition 由 StartPositionTicks 换算；缺失时按 0 处理（章节起点默认从头）。
// - imageUrl 仅在该章节有 ImageTag 时生成，无 tag 则为 null，不自造 URL。
private fun EmbyBaseItemDto.toMediaChapters(
    itemId: String,
    chapterImageUrlFactory: (String, Int, String?) -> String,
): List<MediaChapter> = chapters.mapIndexed { index, dto ->
    MediaChapter(
        title = dto.name?.takeIf { it.isNotBlank() },
        startPosition = dto.startPositionTicks.toDuration() ?: Duration.ZERO,
        imageUrl = dto.imageTag?.takeIf { it.isNotBlank() }?.let {
            chapterImageUrlFactory(itemId, index, it)
        },
    )
}

// Emby BaseItemDto.ExternalUrls 校验为合法 HTTP(S) 外链后映射为领域 ExternalLink；name 为空或 url 非法/非 HTTP(S) 的项丢弃，不自造 URL。
private fun List<EmbyExternalUrlDto>.toExternalLinks(): List<ExternalLink> = mapNotNull { dto ->
    val name = dto.name?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
    val url = dto.url?.let(::sanitizeExternalHttpUrl) ?: return@mapNotNull null
    ExternalLink(name = name, url = url)
}

private fun Map<String, String>.toExternalIds(): Map<ExternalIdSource, String> = mapNotNull { (source, value) ->
    val cleanValue = value.takeIf { it.isNotBlank() } ?: return@mapNotNull null
    val externalSource = when (source.lowercase()) {
        "tmdb" -> ExternalIdSource.TMDB
        "tvdb" -> ExternalIdSource.TVDB
        "imdb" -> ExternalIdSource.IMDB
        else -> return@mapNotNull null
    }
    externalSource to cleanValue
}.toMap()

private fun Map<String, String>.imageFor(
    embyType: String,
    kind: MediaImageKind,
    itemId: String,
    imageUrlFactory: (String, MediaImageKind, String?) -> MediaImage,
): MediaImage? {
    if (!containsKey(embyType)) return null
    return imageUrlFactory(itemId, kind, get(embyType))
}

private fun MediaImageKind.toEmbyImageType(): String = when (this) {
    MediaImageKind.Primary -> "Primary"
    MediaImageKind.Backdrop -> "Backdrop"
    MediaImageKind.Logo -> "Logo"
    MediaImageKind.LogoLight -> "LogoLightColor"
    MediaImageKind.Thumbnail -> "Thumb"
    MediaImageKind.Banner -> "Banner"
}

private fun EmbyUserItemDataDto.toWatchedState(
    serverId: ServerId,
    userId: UserId,
    mediaId: MediaId,
    duration: Duration?,
): WatchedState? {
    val resumePosition = playbackPositionTicks.toDuration()
    val status = when {
        played == true || (playCount ?: 0) > 0 -> WatchStatus.Watched
        resumePosition != null && resumePosition > Duration.ZERO -> WatchStatus.InProgress
        played != null || playCount != null || playbackPositionTicks != null -> WatchStatus.Unwatched
        else -> return null
    }
    return WatchedState(
        serverId = serverId,
        userId = userId,
        mediaId = mediaId,
        status = status,
        position = resumePosition?.let { PlaybackPosition(position = it, duration = duration) },
        lastPlayedDate = lastPlayedDate?.takeIf { it.isNotBlank() }?.let { raw ->
            // Emby UserData.LastPlayedDate 是 ISO-8601 时间戳；解析失败时按缺失处理，不伪造时间。
            runCatching { Instant.parse(raw) }.getOrNull()
        },
    )
}

/** Season 的 watched 只消费 UserData.Played；不得让 PlayCount/resume 改写 Season 状态。 */
private fun EmbyUserItemDataDto.toSeasonWatchedState(
    serverId: ServerId,
    userId: UserId,
    mediaId: MediaId,
): WatchedState? {
    val playedValue = played ?: return null
    return WatchedState(
        serverId = serverId,
        userId = userId,
        mediaId = mediaId,
        status = if (playedValue) WatchStatus.Watched else WatchStatus.Unwatched,
    )
}

private const val ticksPerMillisecond = 10_000L

private val isoYearPrefixRegex = Regex("^(\\d{4})-")

internal fun String?.toIsoYearOrNull(): Int? {
    val value = this?.trim()?.takeIf { it.isNotBlank() } ?: return null
    return isoYearPrefixRegex.find(value)?.groupValues?.getOrNull(1)?.toIntOrNull()
}

// Emby DateCreated 等时间字段为 ISO-8601 时间戳；解析失败时按缺失处理，不伪造时间（与 toWatchedState 一致）。
internal fun String?.toInstantOrNull(): Instant? =
    this?.takeIf { it.isNotBlank() }?.let { raw -> runCatching { Instant.parse(raw) }.getOrNull() }

/**
 * 解析展示用评分：CommunityRating 优先（0-10，IMDb/TMDB 式），缺失时回退 CriticRating 并 /10 归一化
 * （CriticRating 为 0-100 的 RT 番茄计式尺度，查证于 Emby/Jellyfin BaseItem.CriticRating）。
 * 两者均缺失返回 null（角标/评分行不显示）。归一化依据：CriticRating 在当前 Emby 为 0-100 尺度，
 * 非 AGENTS.md 禁止的「无依据逻辑」——查证见 ADR-0040 v1.3。
 */
internal fun resolveDisplayRating(communityRating: Double?, criticRating: Double?): Double? =
    communityRating ?: criticRating?.let { it / 10.0 }
