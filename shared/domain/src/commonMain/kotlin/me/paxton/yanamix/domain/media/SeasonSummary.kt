package me.paxton.yanamix.domain.media

import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.playback.WatchedState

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
    /** Season.UserData.Played 的领域投影；字段缺失时为 null，不根据 Episodes 派生。 */
    val watchedState: WatchedState? = null,
    val isFavorite: Boolean = false,
    /** Emby Season.UserData.UnplayedItemCount；null 表示服务端未提供。 */
    val unplayedItemCount: Int? = null,
)
