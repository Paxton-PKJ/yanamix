package me.paxton.yanamix.videoplayer.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Text
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.time.Duration
import me.paxton.yanamix.ui.foundation.accessibility.BufferingStatusDebounceMillis
import me.paxton.yanamix.ui.foundation.accessibility.DebouncedStatusRegion
import me.paxton.yanamix.ui.foundation.accessibility.StatusLiveRegionRole
import me.paxton.yanamix.ui.foundation.component.ScrimPillSurface
import me.paxton.yanamix.ui.foundation.component.YanamixIconButton
import me.paxton.yanamix.ui.foundation.i18n.LocaleFormatters
import me.paxton.yanamix.ui.foundation.image.AsyncLogoImage
import me.paxton.yanamix.ui.foundation.theme.spacingL
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.videoplayer.api.PlayerBufferingState
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.appStringResource
import me.paxton.yanamix.ui.strings.resolveAppString

private val PlayerIconButtonSize = 48.dp

// Overlay top-left logo bounds. The logo keeps its aspect ratio via ContentScale.Fit inside a
// maxHeight × maxWidth allowance box: Fit maximizes the image within that box, so a WIDE logo hits the
// width cap (and stays short), a TALL logo hits the height cap (and stays narrow), a square one fits
// both. Height was previously capped at 40dp for exit-button alignment, but that squeezed a vertical
// logo into a thin sliver (40dp tall → proportionally tiny width). The height cap is raised to 96dp so
// a tall logo has real vertical room; wide logos are unaffected (still limited by the 200dp width).
private val PlayerLogoMaxHeight = 96.dp
private val PlayerLogoMaxWidth = 200.dp

// seek HUD 的带符号增量文案："+00:30" / "-01:05" / "00:00"。纯函数，供单测覆盖。
internal fun formatSignedClock(deltaMillis: Long): String {
    val absSeconds = abs(deltaMillis) / 1000
    val hours = absSeconds / 3600
    val minutes = (absSeconds % 3600) / 60
    val seconds = absSeconds % 60
    val body = if (hours > 0) {
        "$hours:${minutes.twoDigits()}:${seconds.twoDigits()}"
    } else {
        "${minutes.twoDigits()}:${seconds.twoDigits()}"
    }
    val sign = when {
        deltaMillis > 0 -> "+"
        deltaMillis < 0 -> "-"
        else -> ""
    }
    return "$sign$body"
}

// 缓冲下载速率 → 自动单位文案：<1024 B/s 显示「B/s」，<1024 KB/s 显示「KB/s」，否则「MB/s」（按 1024 进制）。
// KB/s、MB/s 保留一位小数，B/s 取整。纯数字/符号指示，语言中立，无需本地化（ADR-0038）。纯函数，供单测覆盖。
// 负值（不应出现）按 0 处理。
internal fun formatDownloadRate(bytesPerSec: Long): String {
    val rate = bytesPerSec.coerceAtLeast(0L)
    return when {
        rate < 1024L -> "$rate B/s"
        rate < 1024L * 1024L -> {
            val tenths = (rate * 10 / 1024L)
            "${tenths / 10}.${tenths % 10} KB/s"
        }
        else -> {
            val tenths = (rate * 10 / (1024L * 1024L))
            "${tenths / 10}.${tenths % 10} MB/s"
        }
    }
}

/**
 * 顶部状态栏（跟随控件自动隐藏淡出）。
 *
 * - 退出按钮：仅全屏时显示（窗口化时主窗口导航骨架已提供返回入口）。
 * - logo：任意平台、任意 overlay 状态都显示（窗口/全屏均显示），但跟控件一起淡出；尺寸限高 + 限宽保比例。
 */
@Composable
internal fun PlayerOverlayTopBar(
    showExit: Boolean,
    logoUrl: String?,
    contentColor: Color,
    strings: PlayerOverlayStrings,
    alpha: Float,
    onExit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.alpha(alpha),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(spacingM),
    ) {
        if (showExit) {
            PlayerIconButton(
                icon = Icons.AutoMirrored.Filled.ArrowBack,
                label = strings.exit,
                contentColor = contentColor,
                onClick = onExit,
            )
        }
        if (logoUrl != null) {
            AsyncLogoImage(
                url = logoUrl,
                contentDescription = strings.logo,
                alignment = Alignment.CenterStart,
                modifier = Modifier
                    .heightIn(max = PlayerLogoMaxHeight)
                    .widthIn(max = PlayerLogoMaxWidth),
            )
        }
    }
}

// 顶部右上角常驻信息簇：系统时间 / 缓冲速度 / 电量，横向排列。各项独立门控：
// - 系统时间：showSystemTime 开时每秒刷新「HH:mm」；关时 ticker 不运行（rememberSystemTimeLabel 返回 null）。
// - 缓冲速度：showBufferSpeed 开且 downloadRateBytesPerSec 非空时显示自动单位速率；数据为 null（该端未上报）即隐藏。
// - 电量：showBattery 开且 batteryPercent 非空时显示「NN%」；桌面无电量能力时 batteryPercent 为 null 即隐藏（ADR-0037 口径）。
// 三项全隐时 Row 为空布局节点，无背景、不占位。纯样式无胶囊底，白色前景叠在视频上（对齐 ADR-0037 Q12）。见 ADR-0038。
@Composable
internal fun PlayerOverlayInfoCluster(
    showSystemTime: Boolean,
    showBufferSpeed: Boolean,
    showBattery: Boolean,
    downloadRateBytesPerSec: Long?,
    batteryPercent: Int?,
    contentColor: Color,
    modifier: Modifier = Modifier,
) {
    val timeLabel = rememberSystemTimeLabel(enabled = showSystemTime)
    val speedLabel = if (showBufferSpeed && downloadRateBytesPerSec != null) {
        formatDownloadRate(downloadRateBytesPerSec)
    } else {
        null
    }
    val batteryLabel = if (showBattery && batteryPercent != null) "$batteryPercent%" else null
    val hasAnyItem = speedLabel != null || batteryLabel != null || timeLabel != null

    if (!hasAnyItem) {
        Row(modifier = modifier) {}
        return
    }

    ScrimPillSurface(
        modifier = modifier,
        shape = RoundedCornerShape(999.dp),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(spacingM),
        ) {
            if (speedLabel != null) {
                Text(
                    text = speedLabel,
                    style = MaterialTheme.typography.labelLarge,
                    color = contentColor,
                )
            }
            if (batteryLabel != null) {
                Text(
                    text = batteryLabel,
                    style = MaterialTheme.typography.labelLarge,
                    color = contentColor,
                )
            }
            if (timeLabel != null) {
                Text(
                    text = timeLabel,
                    style = MaterialTheme.typography.labelLarge,
                    color = contentColor,
                )
            }
        }
    }
}

internal const val PlaybackBufferingLiveRegionTag = "playback-buffering-live-region"

@Composable
internal fun PlaybackStateBanner(
    state: PlayerState,
    buffering: PlayerBufferingState,
    modifier: Modifier = Modifier,
    strings: PlayerOverlayStrings = playerOverlayStrings(),
    contentColor: Color = MaterialTheme.colorScheme.onSurface,
) {
    // Only the buffering spinner remains centered; play/pause/stop/ready/completed text states were
    // removed so the center stays clear during normal playback (their meaning is conveyed by the
    // overlay controls and timeline instead). Loading is treated as buffering so the spinner covers
    // the surface-mounted-but-not-yet-playing window (VideoPlayerUi no longer shows a full-screen
    // loading page).
    val isLoadingOrBuffering = buffering.isBuffering ||
        state == PlayerState.Buffering ||
        state == PlayerState.Loading
    DebouncedStatusRegion(
        message = if (isLoadingOrBuffering) strings.buffering else null,
        role = StatusLiveRegionRole.Progress,
        debounceMillis = BufferingStatusDebounceMillis,
        clearImmediatelyOnNull = true,
        modifier = Modifier.testTag(PlaybackBufferingLiveRegionTag),
    )
    if (!isLoadingOrBuffering) return
    Column(
        modifier = modifier.padding(spacingL),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        CircularProgressIndicator(color = contentColor)
        Spacer(modifier = Modifier.height(spacingM))
        Text(strings.buffering, color = contentColor)
    }
}

internal fun playerShowsPauseAction(state: PlayerState): Boolean = state == PlayerState.Playing

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PlayerIconButton(
    icon: ImageVector,
    label: String,
    contentColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
        tooltip = {
            PlainTooltip {
                Text(label)
            }
        },
        state = rememberTooltipState(),
    ) {
        YanamixIconButton(
            onClick = onClick,
            contentDescription = label,
            enabled = enabled,
            modifier = modifier.size(PlayerIconButtonSize),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (enabled) contentColor else contentColor.copy(alpha = 0.38f),
            )
        }
    }
}

internal data class PlayerOverlayStrings(
    val play: String,
    val pause: String,
    val stop: String,
    val exit: String,
    val logo: String,
    val videoTrack: String,
    val audioTrack: String,
    val subtitleTrack: String,
    val source: String,
    val subtitlesOff: String,
    val statsOverlay: String,
    // 截图按钮的提示与无障碍标签。
    val screenshot: String,
    // 锁定入口按钮的提示与无障碍标签（解除按钮的文字由 PlayerPageLockOverlay 自带）。
    val lock: String,
    val fullscreen: String,
    val exitFullscreen: String,
    val buffering: String,
    val previousEpisode: String,
    val nextEpisode: String,
    val episodeList: String,
    val watchedBadge: String,
    // 移动端手势 HUD 与桌面音量控件的语义标签（工具提示与无障碍 contentDescription）。
    val brightness: String,
    val volume: String,
    // 单点步进与弹出调节控件的无障碍标签（快退/快进、音量/亮度增减与静音/重置、倍速加速与选中状态）。
    val skipBackward: String,
    val skipForward: String,
    val increaseVolume: String,
    val decreaseVolume: String,
    val muteVolume: String,
    val unmuteVolume: String,
    val increaseBrightness: String,
    val decreaseBrightness: String,
    val resetBrightness: String,
    // 常驻倍速控件的无障碍标签：整列语义名 / 加速按钮 / 减速按钮 / 倍速加速切换与选中状态。
    // 倍率数字本身语言中立（formatPlaybackSpeedPercent）。
    val playbackSpeed: String,
    val increaseSpeed: String,
    val decreaseSpeed: String,
    val speedBoost: String,
    val speedBoostOn: String,
    val speedBoostOff: String,
    val speedSelected: String,
    val speedUnselected: String,
    // 季分隔标题在无季名时的退化格式化：传入季号得到「第 N 季」/「Season N」。
    val seasonFallback: (Int) -> String,
)

@Composable
internal fun playerOverlayStrings(): PlayerOverlayStrings {
    val seasonPattern = appStringResource(AppStrings.player_season_number, "%s")
    return PlayerOverlayStrings(
        play = appStringResource(AppStrings.player_play),
        pause = appStringResource(AppStrings.player_pause),
        stop = appStringResource(AppStrings.player_stop),
        exit = appStringResource(AppStrings.player_exit),
        logo = appStringResource(AppStrings.player_logo),
        videoTrack = appStringResource(AppStrings.player_video_track),
        audioTrack = appStringResource(AppStrings.player_audio_track),
        subtitleTrack = appStringResource(AppStrings.player_subtitle_track),
        source = appStringResource(AppStrings.player_source),
        subtitlesOff = appStringResource(AppStrings.player_subtitles_off),
        statsOverlay = appStringResource(AppStrings.player_stats_overlay),
        screenshot = appStringResource(AppStrings.player_screenshot),
        lock = appStringResource(AppStrings.player_lock),
        fullscreen = appStringResource(AppStrings.player_fullscreen),
        exitFullscreen = appStringResource(AppStrings.player_exit_fullscreen),
        buffering = appStringResource(AppStrings.player_buffering),
        previousEpisode = appStringResource(AppStrings.player_previous_episode),
        nextEpisode = appStringResource(AppStrings.player_next_episode),
        episodeList = appStringResource(AppStrings.player_episode_list),
        watchedBadge = appStringResource(AppStrings.player_watched_badge),
        brightness = appStringResource(AppStrings.player_brightness),
        volume = appStringResource(AppStrings.player_volume),
        skipBackward = appStringResource(AppStrings.player_skip_backward),
        skipForward = appStringResource(AppStrings.player_skip_forward),
        increaseVolume = appStringResource(AppStrings.player_increase_volume),
        decreaseVolume = appStringResource(AppStrings.player_decrease_volume),
        muteVolume = appStringResource(AppStrings.player_mute_volume),
        unmuteVolume = appStringResource(AppStrings.player_unmute_volume),
        increaseBrightness = appStringResource(AppStrings.player_increase_brightness),
        decreaseBrightness = appStringResource(AppStrings.player_decrease_brightness),
        resetBrightness = appStringResource(AppStrings.player_reset_brightness),
        playbackSpeed = appStringResource(AppStrings.player_playback_speed),
        increaseSpeed = appStringResource(AppStrings.player_increase_speed),
        decreaseSpeed = appStringResource(AppStrings.player_decrease_speed),
        speedBoost = appStringResource(AppStrings.player_speed_boost),
        speedBoostOn = appStringResource(AppStrings.player_speed_boost_on),
        speedBoostOff = appStringResource(AppStrings.player_speed_boost_off),
        speedSelected = appStringResource(AppStrings.player_speed_selected),
        speedUnselected = appStringResource(AppStrings.player_speed_unselected),
        seasonFallback = { number -> seasonPattern.replace("%s", number.toString()) },
    )
}

internal fun androidMissingVideoSurfaceErrorMessage(
    language: AppDisplayLanguage = AppLanguageSettings.lockedDisplayLanguage,
): String = resolveAppString(language, AppStrings.player_android_missing_video_surface)

internal fun Duration.formatClock(): String = LocaleFormatters.formatDuration(this)

private fun Long.twoDigits(): String = if (this < 10) "0$this" else toString()
