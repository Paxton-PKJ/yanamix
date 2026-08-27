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
    /** 进度条左上「已观看/总时长」文本（分:秒，如 `10:00 / 45:00`）；无播放位置时为 null。 */
    val progressTimeLabel: String?,
    /** 进度条右上「剩余」文本（分:秒，如 `35:00`）；无播放位置时为 null。 */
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
    // 时长文本纯为「分:秒」数字（无本地化词汇），故不随 language 分支；language 仅保留给标题/副标题回退语义与未来解锁。
    val progressTimeLabel = if (position != null && duration != null && duration > Duration.ZERO) {
        "${position.toMinuteSecondLabel()} / ${duration.toMinuteSecondLabel()}"
    } else {
        null
    }
    return WatchHistoryCardDisplay(
        title = watchHistoryTitle(),
        subtitle = watchHistorySubtitle(),
        progressFraction = progressFraction,
        progressTimeLabel = progressTimeLabel,
        remainingLabel = remaining?.toMinuteSecondLabel(),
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
 * 继续观看卡图片回落顺序按类型区分：Episode 优先本集 Primary；Movie 优先 Backdrop / Thumbnail，
 * 再回落 Primary 海报。两类条目都只在首选不可用时取任意首图。
 */
fun MediaItem.watchHistoryImageUrl(): String? = when (type) {
    MediaType.Episode ->
        images.firstOrNull { it.kind == MediaImageKind.Primary }?.url
            ?: images.firstOrNull { it.kind == MediaImageKind.Thumbnail }?.url
            ?: images.firstOrNull { it.kind == MediaImageKind.Backdrop }?.url
            ?: images.firstOrNull()?.url
    else ->
        images.firstOrNull { it.kind == MediaImageKind.Backdrop }?.url
            ?: images.firstOrNull { it.kind == MediaImageKind.Thumbnail }?.url
            ?: images.firstOrNull { it.kind == MediaImageKind.Primary }?.url
            ?: images.firstOrNull()?.url
}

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

/** 时长格式化为「分:秒」（分、秒均零填充两位，如 35 分钟 → `35:00`，1 分 5 秒 → `01:05`）。纯数字，无本地化词汇。 */
fun Duration.toMinuteSecondLabel(): String {
    val totalSeconds = inWholeSeconds.coerceAtLeast(0L)
    val minutes = totalSeconds / 60
    val seconds = totalSeconds % 60
    return "${minutes.toString().padStart(2, '0')}:${seconds.toString().padStart(2, '0')}"
}
