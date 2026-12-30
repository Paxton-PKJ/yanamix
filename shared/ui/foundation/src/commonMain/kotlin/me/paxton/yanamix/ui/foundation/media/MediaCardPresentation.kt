package me.paxton.yanamix.ui.foundation.media

import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.media.MediaImage
import me.paxton.yanamix.domain.media.MediaImageKind
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaProductionYears
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.SearchResult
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
    language: AppDisplayLanguage = AppLanguageSettings.currentDisplayLanguage,
): String {
    val typeName = type.toMediaCardTypeLabel(language)
    val yearLabel = productionYearRangeLabel(language)
    return yearLabel?.let { "$typeName · $it" } ?: typeName
}

/** 集数角标仅剧集显示（电影不需要）；与媒体库页 MediaPoster 一致。 */
fun MediaItem.episodeCountIfSeries(): Int? =
    seriesEpisodeCount()

/** 集数角标仅剧集 / 季显示（电影不需要集数），供收藏 / 媒体库网格 / 搜索共用。 */
fun MediaItem.episodeCountIfSeriesOrSeason(): Int? =
    if (type == MediaType.Series || type == MediaType.Season) episodeCount else null

fun MediaItem.imageUrl(kind: MediaImageKind): String? =
    images.firstOrNull { it.kind == kind }?.url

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
    language: AppDisplayLanguage = AppLanguageSettings.currentDisplayLanguage,
): String? = when {
    startYear != null && endYear != null && endYear != startYear -> "$startYear-$endYear"
    startYear != null && endYear == null && isSeries -> "$startYear-${language.ongoingYearLabel()}"
    startYear != null -> startYear.toString()
    endYear != null -> endYear.toString()
    else -> null
}

/** 媒体年份范围文案，复用 [productionYearRangeLabel] 统一口径。 */
fun MediaItem.yearRangeLabel(language: AppDisplayLanguage): String? =
    productionYearRangeLabel(language)

/** 「集」主标题 = 剧名（无剧名时回退到集自身标题，避免空标题）。 */
fun MediaItem.episodeMainTitle(): String = seriesTitle ?: title

/** 「集」副标题 = SxEx · 集标题；缺季/集编号时仅显示已有部分，缺则回退到集标题。 */
fun MediaItem.episodeSubtitle(): String? {
    val marker = seasonEpisodeMarker()
    return when {
        marker != null -> "$marker · $title"
        else -> title
    }
}

private fun MediaItem.seasonEpisodeMarker(): String? {
    val season = seasonNumber
    val episode = episodeNumber
    if (season == null && episode == null) return null
    val seasonPart = season?.let { "S" + it.toString().padStart(2, '0') } ?: ""
    val episodePart = episode?.let { "E" + it.toString().padStart(2, '0') } ?: ""
    return (seasonPart + episodePart).ifEmpty { null }
}

fun SearchResult.stableKey(): String = when (this) {
    is SearchResult.Media -> "media:${item.ref.serverId.value}:${item.ref.mediaId.value}"
    is SearchResult.Person -> "person:${person.ref.serverId.value}:${person.ref.personId.value}:${person.name}"
}

fun SearchResult.title(): String = when (this) {
    is SearchResult.Media -> item.title
    is SearchResult.Person -> person.name
}

fun SearchResult.images(): List<MediaImage> = when (this) {
    is SearchResult.Media -> item.images
    is SearchResult.Person -> person.images
}

fun SearchResult.imageUrl(kind: MediaImageKind): String? =
    images().firstOrNull { it.kind == kind }?.url

fun SearchResult.open(
    onMediaClick: (MediaRef) -> Unit,
    onPersonClick: (PersonRef) -> Unit,
) {
    when (this) {
        is SearchResult.Media -> onMediaClick(item.ref)
        is SearchResult.Person -> onPersonClick(person.ref)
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

fun AppDisplayLanguage.ongoingYearLabel(): String = when (this) {
    AppDisplayLanguage.SimplifiedChinese -> "至今"
    AppDisplayLanguage.TraditionalChinese -> "至今"
    else -> "Present"
}
