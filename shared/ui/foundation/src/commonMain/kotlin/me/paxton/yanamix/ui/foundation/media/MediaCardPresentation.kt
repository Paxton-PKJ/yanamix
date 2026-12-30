package me.paxton.yanamix.ui.foundation.media

import androidx.compose.runtime.Composable
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaProductionYears
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.productionYears
import me.paxton.yanamix.domain.media.seriesEpisodeCount
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.ui.strings.Res
import me.paxton.yanamix.ui.strings.applyPlatformLocale
import me.paxton.yanamix.ui.strings.media_type_collection
import me.paxton.yanamix.ui.strings.media_type_episode
import me.paxton.yanamix.ui.strings.media_type_folder
import me.paxton.yanamix.ui.strings.media_type_movie
import me.paxton.yanamix.ui.strings.media_type_season
import me.paxton.yanamix.ui.strings.media_type_series
import me.paxton.yanamix.ui.strings.media_type_unknown
import me.paxton.yanamix.ui.strings.media_year_present
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource

/**
 * 媒体库横向 rail / 媒体库详情网格共用的卡片副标题口径：
 * `类型 · 年份`；剧集年份可带结束年或「至今」；缺年份时仅类型。
 * 文件夹等无年份类型只显示类型标签（如「文件夹」）。
 */
@Composable
fun MediaItem.libraryMediaCardSubtitle(): String {
    val typeName = type.toMediaCardTypeLabel()
    val yearLabel = productionYearRangeLabel()
    return yearLabel?.let { "$typeName · $it" } ?: typeName
}

suspend fun MediaItem.resolveLibraryMediaCardSubtitle(language: AppDisplayLanguage? = null): String {
    if (language != null) applyPlatformLocale(language)
    val typeName = getString(type.toMediaCardTypeLabelRes())
    val yearLabel = resolveProductionYearRangeLabel()
    return yearLabel?.let { "$typeName · $it" } ?: typeName
}

/** 集数角标仅剧集显示（电影不需要）；与媒体库页 MediaPoster 一致。 */
fun MediaItem.episodeCountIfSeries(): Int? =
    seriesEpisodeCount()

@Composable
fun MediaItem.productionYearRangeLabel(): String? =
    formatProductionYearRange(productionYears(), stringResource(Res.string.media_year_present))

suspend fun MediaItem.resolveProductionYearRangeLabel(language: AppDisplayLanguage? = null): String? {
    if (language != null) applyPlatformLocale(language)
    return formatProductionYearRange(productionYears(), getString(Res.string.media_year_present))
}

fun formatProductionYearRange(years: MediaProductionYears?, ongoingLabel: String): String? =
    when (years) {
        is MediaProductionYears.Single -> years.year.toString()
        is MediaProductionYears.Range -> "${years.startYear}-${years.endYear}"
        is MediaProductionYears.Ongoing -> "${years.startYear}-$ongoingLabel"
        null -> null
    }

fun MediaType.toMediaCardTypeLabelRes(): StringResource = when (this) {
    MediaType.Movie -> Res.string.media_type_movie
    MediaType.Series -> Res.string.media_type_series
    MediaType.Episode -> Res.string.media_type_episode
    MediaType.Season -> Res.string.media_type_season
    MediaType.Collection -> Res.string.media_type_collection
    MediaType.Folder -> Res.string.media_type_folder
    MediaType.Unknown -> Res.string.media_type_unknown
}

@Composable
fun MediaType.toMediaCardTypeLabel(): String = stringResource(toMediaCardTypeLabelRes())
