package me.paxton.yanamix.domain.media

import kotlin.time.Duration
import kotlin.time.Instant
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.playback.WatchedState

data class MediaDetail(
    val ref: MediaRef,
    val title: String,
    val type: MediaType,
    // For an episode, the id of its parent series (Emby SeriesId). Lets the player resolve the sibling
    // episode list for prev/next navigation without re-deriving the parent from navigation state.
    val seriesId: MediaId? = null,
    val libraryId: LibraryId? = null,
    val overview: String? = null,
    val runtime: Duration? = null,
    /** 入库时间（Emby DateCreated，UTC ISO-8601）。缺失时为 null，不伪造时间。 */
    val dateCreated: Instant? = null,
    val productionYear: Int? = null,
    /** 剧集完结年份（Emby EndDate 的年份）。用于详情页展示整部剧集的年份区间；电影/未完结剧集为 null。 */
    val productionEndYear: Int? = null,
    val contentRating: String? = null,
    val communityRating: Double? = null,
    val genres: List<String> = emptyList(),
    val externalIds: Map<ExternalIdSource, String> = emptyMap(),
    /** Emby ExternalUrls 原样透传（名称 + URL）。缺失时为空列表，不自造 URL 模板。 */
    val externalLinks: List<ExternalLink> = emptyList(),
    val images: List<MediaImage> = emptyList(),
    val credits: List<MediaCredit> = emptyList(),
    val watchedState: WatchedState? = null,
    val isFavorite: Boolean = false,
    val seasons: List<SeasonSummary> = emptyList(),
    val episodes: List<EpisodeSummary> = emptyList(),
    /** Emby BaseItemDto.Chapters 映射；缺失时为空列表。 */
    val chapters: List<MediaChapter> = emptyList(),
)
