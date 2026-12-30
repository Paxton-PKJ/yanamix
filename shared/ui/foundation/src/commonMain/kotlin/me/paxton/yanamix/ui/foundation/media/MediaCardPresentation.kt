package me.paxton.yanamix.ui.foundation.media

import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaProductionYears
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.productionYears
import me.paxton.yanamix.domain.media.seriesEpisodeCount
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
    seriesEpisodeCount()

fun MediaItem.productionYearRangeLabel(language: AppDisplayLanguage): String? =
    when (val years = productionYears()) {
        is MediaProductionYears.Single -> years.year.toString()
        is MediaProductionYears.Range -> "${years.startYear}-${years.endYear}"
        is MediaProductionYears.Ongoing -> "${years.startYear}-${language.ongoingYearLabel()}"
        null -> null
    }

/**
 * 统一的年份区间格式化口径（供详情页等持有 `productionYear` / `productionEndYear` 的模型复用）：
 * - 起止年份不同 → `startYear-endYear`
 * - 剧集无结束年份 → `startYear-至今` / `startYear-Present`
 * - 其余有任一年份 → 单一年份
 */
fun formatProductionYearRange(
    startYear: Int?,
    endYear: Int?,
    isSeries: Boolean,
    language: AppDisplayLanguage = AppLanguageSettings.lockedDisplayLanguage,
): String? = when {
    startYear != null && endYear != null && endYear != startYear -> "$startYear-$endYear"
    startYear != null && endYear == null && isSeries -> "$startYear-${language.ongoingYearLabel()}"
    startYear != null -> startYear.toString()
    endYear != null -> endYear.toString()
    else -> null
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

fun AppDisplayLanguage.ongoingYearLabel(): String = when (this) {
    AppDisplayLanguage.SimplifiedChinese -> "至今"
    AppDisplayLanguage.TraditionalChinese -> "至今"
    else -> "Present"
}
