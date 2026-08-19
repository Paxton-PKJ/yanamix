package me.paxton.yanamix.domain.media

import kotlin.time.Duration
import kotlin.time.Instant
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.playback.WatchedState

data class EpisodeSummary(
    val id: MediaId,
    val title: String,
    val seasonNumber: Int? = null,
    val episodeNumber: Int? = null,
    val runtime: Duration? = null,
    val overview: String? = null,
    val images: List<MediaImage> = emptyList(),
    val watchedState: WatchedState? = null,
    val isFavorite: Boolean = false,
    val dateCreated: Instant? = null,
    /** Emby ExternalUrls 原样透传（名称 + URL）。缺失时为空列表，不自造 URL 模板。 */
    val externalLinks: List<ExternalLink> = emptyList(),
    /** Emby BaseItemDto.Chapters 映射；缺失时为空列表。 */
    val chapters: List<MediaChapter> = emptyList(),
)
