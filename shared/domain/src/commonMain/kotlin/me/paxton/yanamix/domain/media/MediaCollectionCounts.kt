package me.paxton.yanamix.domain.media

/**
 * 当前用户在单个服务器上可见的媒体集合计数。
 *
 * 所有字段均可空：数据源未返回某个字段时保留 `null`，不得将“未知”伪装为 0。
 */
data class MediaCollectionCounts(
    val movieCount: Int?,
    val seriesCount: Int?,
    val episodeCount: Int?,
    val artistCount: Int?,
    val programCount: Int?,
    val trailerCount: Int?,
    val songCount: Int?,
    val albumCount: Int?,
    val musicVideoCount: Int?,
    val boxSetCount: Int?,
    val bookCount: Int?,
    val itemCount: Int?,
)
