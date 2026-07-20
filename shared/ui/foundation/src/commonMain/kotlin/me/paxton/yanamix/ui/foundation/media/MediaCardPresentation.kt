package me.paxton.yanamix.ui.foundation.media

import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings

/**
 * 媒体库横向 rail / 媒体库详情网格共用的卡片副标题口径：
 * `类型 · 年份`；剧集年份可带结束年或「至今」；缺年份时仅类型。
 * 文件夹等无年份类型只显示类型标签（如「文件夹」）。
 */
fun MediaItem.libraryMediaCardSubtitle(
    language: AppDisplayLanguage = AppLanguageSettings.lockedDisplayLanguage,
): String {
    val typeName = type.toMediaCardTypeLabel(language)
    val yearLabel = productionYearRangeLabel(language)
    return yearLabel?.let { "$typeName · $it" } ?: typeName
}

/** 集数角标仅剧集显示（电影不需要）；与媒体库页 MediaPoster 一致。 */
fun MediaItem.episodeCountIfSeries(): Int? =
    if (type == MediaType.Series) episodeCount else null

fun MediaItem.productionYearRangeLabel(language: AppDisplayLanguage): String? {
    val startYear = productionYear ?: return productionEndYear?.toString()
    val endYear = productionEndYear
    return when {
        endYear != null && endYear != startYear -> "$startYear-$endYear"
        endYear == null && type == MediaType.Series -> "$startYear-${language.ongoingYearLabel()}"
        else -> startYear.toString()
    }
}

fun MediaType.toMediaCardTypeLabel(language: AppDisplayLanguage): String = when (language) {
    AppDisplayLanguage.SimplifiedChinese -> when (this) {
        MediaType.Movie -> "电影"
        MediaType.Series -> "剧集"
        MediaType.Episode -> "单集"
        MediaType.Season -> "季"
        MediaType.Collection -> "合集"
        MediaType.Folder -> "文件夹"
        MediaType.Unknown -> "未知"
    }
    else -> name
}

private fun AppDisplayLanguage.ongoingYearLabel(): String = when (this) {
    AppDisplayLanguage.SimplifiedChinese -> "至今"
    else -> "Present"
}
