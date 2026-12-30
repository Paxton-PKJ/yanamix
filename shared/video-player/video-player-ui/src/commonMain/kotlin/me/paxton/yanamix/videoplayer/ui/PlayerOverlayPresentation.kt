package me.paxton.yanamix.videoplayer.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.time.Duration
import me.paxton.yanamix.ui.foundation.component.YanamixIconButton
import me.paxton.yanamix.ui.foundation.i18n.currentLocalizedAppText
import me.paxton.yanamix.ui.foundation.i18n.localizedAppText
import me.paxton.yanamix.ui.foundation.image.AsyncLogoImage
import me.paxton.yanamix.ui.foundation.theme.spacingL
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.videoplayer.api.PlayerBufferingState
import me.paxton.yanamix.videoplayer.api.PlayerState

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
// KB/s、MB/s 保留一位小数，B/s 取整。纯数字/符号指示，语言中立，无需本地化。纯函数，供单测覆盖。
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

    Row(
        modifier = modifier,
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
            modifier = Modifier.size(PlayerIconButtonSize),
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
    // 移动端手势 HUD：亮度/音量条的图标语义标签（无障碍 contentDescription）。
    val brightness: String,
    val volume: String,
    // 常驻倍速控件的无障碍标签：整列语义名 / 加速按钮 / 减速按钮。倍率数字本身语言中立（formatPlaybackSpeedPercent）。
    val playbackSpeed: String,
    val increaseSpeed: String,
    val decreaseSpeed: String,
    // 季分隔标题在无季名时的退化格式化：传入季号得到「第 N 季」/「Season N」。
    val seasonFallback: (Int) -> String,
)

@Composable
internal fun playerOverlayStrings(): PlayerOverlayStrings {
    val seasonFallbackPrefix = localizedAppText(simplifiedChinese = "第 ", english = "Season ")
    val seasonFallbackSuffix = localizedAppText(simplifiedChinese = " 季", english = "")
    return PlayerOverlayStrings(
        play = localizedAppText(simplifiedChinese = "播放", english = "Play"),
        pause = localizedAppText(simplifiedChinese = "暂停", english = "Pause"),
        stop = localizedAppText(simplifiedChinese = "停止", english = "Stop"),
        exit = localizedAppText(simplifiedChinese = "退出播放", english = "Exit player"),
        logo = localizedAppText(simplifiedChinese = "节目标志", english = "Title logo"),
        videoTrack = localizedAppText(simplifiedChinese = "视频轨", english = "Video track"),
        audioTrack = localizedAppText(simplifiedChinese = "音轨", english = "Audio track"),
        subtitleTrack = localizedAppText(simplifiedChinese = "字幕", english = "Subtitles"),
        source = localizedAppText(simplifiedChinese = "版本", english = "Version"),
        subtitlesOff = localizedAppText(simplifiedChinese = "关闭字幕", english = "Subtitles off"),
        statsOverlay = localizedAppText(simplifiedChinese = "播放统计数据", english = "Playback stats"),
        screenshot = localizedAppText(simplifiedChinese = "截图", english = "Screenshot"),
        lock = localizedAppText(simplifiedChinese = "锁定页面", english = "Lock page"),
        fullscreen = localizedAppText(simplifiedChinese = "全屏", english = "Fullscreen"),
        exitFullscreen = localizedAppText(simplifiedChinese = "退出全屏", english = "Exit fullscreen"),
        buffering = localizedAppText(simplifiedChinese = "正在缓冲", english = "Buffering"),
        previousEpisode = localizedAppText(simplifiedChinese = "上一集", english = "Previous episode"),
        nextEpisode = localizedAppText(simplifiedChinese = "下一集", english = "Next episode"),
        episodeList = localizedAppText(simplifiedChinese = "选集", english = "Episodes"),
        watchedBadge = localizedAppText(simplifiedChinese = "已看", english = "Watched"),
        brightness = localizedAppText(simplifiedChinese = "亮度", english = "Brightness"),
        volume = localizedAppText(simplifiedChinese = "音量", english = "Volume"),
        playbackSpeed = localizedAppText(simplifiedChinese = "播放倍速", english = "Playback speed"),
        increaseSpeed = localizedAppText(simplifiedChinese = "加快倍速", english = "Increase speed"),
        decreaseSpeed = localizedAppText(simplifiedChinese = "减慢倍速", english = "Decrease speed"),
        seasonFallback = { number -> "$seasonFallbackPrefix$number$seasonFallbackSuffix" },
    )
}

internal fun androidMissingVideoSurfaceErrorMessage(): String = currentLocalizedAppText(
    simplifiedChinese = "Android MediaMP 视频输出需要注入 videoSurface。",
    english = "Android MediaMP video output requires an injected videoSurface.",
)

internal fun Duration.formatClock(): String {
    val totalSeconds = inWholeSeconds
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    return if (hours > 0) {
        "$hours:${minutes.twoDigits()}:${seconds.twoDigits()}"
    } else {
        "${minutes.twoDigits()}:${seconds.twoDigits()}"
    }
}

private fun Long.twoDigits(): String = if (this < 10) "0$this" else toString()
