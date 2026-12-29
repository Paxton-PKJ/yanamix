package me.paxton.yanamix.domain.media

import me.paxton.yanamix.domain.id.MediaRef

/** 媒体的制作年份信息；年份间隔与持续状态由领域判断，文本由展示层格式化。 */
sealed interface MediaProductionYears {
    data class Single(val year: Int) : MediaProductionYears

    data class Range(val startYear: Int, val endYear: Int) : MediaProductionYears

    data class Ongoing(val startYear: Int) : MediaProductionYears
}

fun MediaItem.productionYears(): MediaProductionYears? {
    val startYear = productionYear ?: return productionEndYear?.let { MediaProductionYears.Single(it) }
    val endYear = productionEndYear
    return when {
        endYear != null && endYear != startYear -> MediaProductionYears.Range(startYear, endYear)
        endYear == null && type == MediaType.Series -> MediaProductionYears.Ongoing(startYear)
        else -> MediaProductionYears.Single(startYear)
    }
}

fun MediaItem.seriesEpisodeCount(): Int? =
    if (type == MediaType.Series) episodeCount else null

/** 继续观看条目中的单集内容，不包含集号和标题的展示格式。 */
data class WatchHistoryEpisode(
    val title: String?,
    val seasonNumber: Int?,
    val episodeNumber: Int?,
)

fun MediaItem.watchHistoryEpisode(): WatchHistoryEpisode? =
    if (type == MediaType.Episode) {
        WatchHistoryEpisode(
            title = title.takeIf { it.isNotBlank() },
            seasonNumber = seasonNumber,
            episodeNumber = episodeNumber,
        )
    } else {
        null
    }

fun MediaItem.watchHistoryTitle(): String =
    if (type == MediaType.Episode) seriesTitle?.takeIf { it.isNotBlank() } ?: title else title

/** 继续观看条目的详情身份及可选续播身份，始终保留完整服务器引用。 */
data class WatchHistoryTarget(
    val detailsRef: MediaRef,
    val playbackTargetRef: MediaRef?,
)

fun MediaItem.watchHistoryTarget(): WatchHistoryTarget {
    val series = seriesRef
    return if (type == MediaType.Episode && series != null) {
        WatchHistoryTarget(detailsRef = series, playbackTargetRef = ref)
    } else {
        WatchHistoryTarget(detailsRef = ref, playbackTargetRef = null)
    }
}
