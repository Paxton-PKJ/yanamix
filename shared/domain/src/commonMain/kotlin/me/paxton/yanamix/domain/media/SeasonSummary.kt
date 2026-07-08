package me.paxton.yanamix.domain.media

import me.paxton.yanamix.domain.id.MediaId

data class SeasonSummary(
    val id: MediaId,
    val title: String,
    val seasonNumber: Int? = null,
    val episodeCount: Int? = null,
    /** 季评分（Emby CommunityRating）。用于详情页季卡片评分角标；缺失为 null。 */
    val communityRating: Double? = null,
    val overview: String? = null,
    val images: List<MediaImage> = emptyList(),
    val externalLinks: List<ExternalLink> = emptyList(),
)
