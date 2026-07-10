package me.paxton.yanamix.ui.foundation.media

import kotlin.math.max
import kotlin.math.min
import kotlin.time.Duration
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.media.MediaImageKind
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings

/**
 * 继续观看卡的展示模型（原 library 私有，ADR-0042 上移为公共供聚合历史复用）。
 *
 * 仅承载与 UI 直接相关的已格式化字段，语义与 library 版本零改动。
 */
data class WatchHistoryCardDisplay(
    val title: String,
    val subtitle: String?,
    val progressFraction: Float?,
    val remainingLabel: String?,
)

/**
 * 继续观看卡的导航目标：单集回落到剧集详情，并携带回放目标（该集）。
 */
data class WatchHistoryNavigation(
    val detailsRef: MediaRef,
    val playbackTargetRef: MediaRef?,
)

fun MediaItem.toWatchHistoryCardDisplay(
    language: AppDisplayLanguage = AppLanguageSettings.lockedDisplayLanguage,
): WatchHistoryCardDisplay {
    val playbackPosition = watchedState?.position
    val position = playbackPosition?.position
    val duration = playbackPosition?.duration ?: runtime
    val progressFraction = progressFraction(position, duration)
    val remaining = remainingDuration(position, duration)
    return WatchHistoryCardDisplay(
        title = watchHistoryTitle(),
        subtitle = watchHistorySubtitle(),
        progressFraction = progressFraction,
        remainingLabel = remaining?.let { language.remainingLabel(it) },
    )
}

fun watchHistorySectionTitle(
    language: AppDisplayLanguage = AppLanguageSettings.lockedDisplayLanguage,
): String = when (language) {
    AppDisplayLanguage.SimplifiedChinese -> "继续观看"
    AppDisplayLanguage.TraditionalChinese -> "繼續觀看"
    AppDisplayLanguage.English -> "Continue Watching"
    AppDisplayLanguage.Japanese -> "続きを見る"
    AppDisplayLanguage.Korean -> "이어서 보기"
    AppDisplayLanguage.French -> "Continuer"
    AppDisplayLanguage.German -> "Weiterschauen"
    AppDisplayLanguage.Spanish -> "Continuar viendo"
    AppDisplayLanguage.Portuguese -> "Continuar assistindo"
    AppDisplayLanguage.Russian -> "Продолжить просмотр"
    AppDisplayLanguage.Italian -> "Continua a guardare"
}

fun MediaItem.toWatchHistoryNavigation(): WatchHistoryNavigation {
    val series = seriesRef
    return if (type == MediaType.Episode && series != null) {
        WatchHistoryNavigation(detailsRef = series, playbackTargetRef = ref)
    } else {
        WatchHistoryNavigation(detailsRef = ref, playbackTargetRef = null)
    }
}

/**
 * 继续观看卡图片回落顺序：Primary → Thumbnail → 首个可用（原 library 私有 watchHistoryImageUrl）。
 */
fun MediaItem.watchHistoryImageUrl(): String? =
    images.firstOrNull { it.kind == MediaImageKind.Primary }?.url
        ?: images.firstOrNull { it.kind == MediaImageKind.Thumbnail }?.url
        ?: images.firstOrNull()?.url

private fun MediaItem.watchHistoryTitle(): String =
    if (type == MediaType.Episode) seriesTitle?.takeIf { it.isNotBlank() } ?: title else title

private fun MediaItem.watchHistorySubtitle(): String? {
    if (type != MediaType.Episode) return null
    val season = seasonNumber?.let { "S${it.toString().padStart(2, '0')}" }
    val episode = episodeNumber?.let { "E${it.toString().padStart(2, '0')}" }
    val numberLabel = listOfNotNull(season, episode).joinToString(" · ").takeIf { it.isNotBlank() }
    val episodeTitle = title.takeIf { it.isNotBlank() }
    return when {
        numberLabel != null && episodeTitle != null -> "$numberLabel $episodeTitle"
        numberLabel != null -> numberLabel
        else -> episodeTitle
    }
}

private fun progressFraction(position: Duration?, duration: Duration?): Float? {
    if (position == null || duration == null || duration <= Duration.ZERO) return null
    val raw = position.inWholeMilliseconds.toFloat() / duration.inWholeMilliseconds.toFloat()
    return min(1f, max(0f, raw))
}

private fun remainingDuration(position: Duration?, duration: Duration?): Duration? {
    if (position == null || duration == null || duration <= Duration.ZERO) return null
    return (duration - position).coerceAtLeast(Duration.ZERO)
}

private fun AppDisplayLanguage.remainingLabel(duration: Duration): String = when (this) {
    AppDisplayLanguage.SimplifiedChinese -> "剩余 ${duration.formatForDisplay(this)}"
    AppDisplayLanguage.TraditionalChinese -> "剩餘 ${duration.formatForDisplay(this)}"
    AppDisplayLanguage.English -> "${duration.formatForDisplay(this)} left"
    AppDisplayLanguage.Japanese -> "残り ${duration.formatForDisplay(this)}"
    AppDisplayLanguage.Korean -> "${duration.formatForDisplay(this)} 남음"
    AppDisplayLanguage.French -> "${duration.formatForDisplay(this)} restantes"
    AppDisplayLanguage.German -> "Noch ${duration.formatForDisplay(this)}"
    AppDisplayLanguage.Spanish -> "Quedan ${duration.formatForDisplay(this)}"
    AppDisplayLanguage.Portuguese -> "Restam ${duration.formatForDisplay(this)}"
    AppDisplayLanguage.Russian -> "Осталось ${duration.formatForDisplay(this)}"
    AppDisplayLanguage.Italian -> "${duration.formatForDisplay(this)} rimanenti"
}

private fun Duration.formatForDisplay(language: AppDisplayLanguage): String {
    val totalMinutes = inWholeMinutes
    val hours = totalMinutes / 60
    val minutes = totalMinutes % 60
    val isChinese = language == AppDisplayLanguage.SimplifiedChinese || language == AppDisplayLanguage.TraditionalChinese
    return when {
        totalMinutes <= 0L -> if (isChinese) "不足1分钟" else "<1 min"
        isChinese && hours > 0L && minutes > 0L -> "${hours}小时${minutes}分钟"
        isChinese && hours > 0L -> "${hours}小时"
        isChinese -> "${minutes}分钟"
        hours > 0L && minutes > 0L -> "${hours}h ${minutes}m"
        hours > 0L -> "${hours}h"
        else -> "${minutes}m"
    }
}
