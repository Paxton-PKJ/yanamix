package me.paxton.yanamix.videoplayer.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import me.paxton.yanamix.ui.foundation.i18n.LocaleFormatters

// overlay「系统时间」信息簇的刷新节奏：本值不是防御性上限，而是显示刷新节奏——时钟只显示到分钟，
// 每秒重算一次即可保证分钟翻转与运行时 12/24 小时制/时区变化在 1s 内反映到界面。启用开关关闭时 ticker 不运行。
private const val ClockRefreshIntervalMillis = 1_000L

/**
 * 平台当前墙钟时间格式化器：
 * - Android：每次读取 `android.text.format.DateFormat.is24HourFormat(context)` 并经 [LocaleFormatters.formatWallClock]
 *   使用线程安全的 `DateTimeFormatter` 格式化，实时响应系统 12/24 小时制、时区与语言变化。
 * - Desktop：经 [LocaleFormatters.formatWallClock] 使用线程安全的 `DateTimeFormatter` 格式化，实时响应时区与语言变化。
 */
@Composable
internal expect fun rememberWallClockFormatter(): () -> String

internal expect fun formatWallClockTime(
    epochMillis: Long? = null,
    is24Hour: Boolean? = null,
    languageTag: String? = null,
): String

/**
 * overlay 顶栏系统时间标签：[enabled] 为 true 时每秒重算当前墙钟时间并返回，为 false 时返回 null（顶栏据此隐藏该项）。
 * ticker 仅在启用时运行，随组合体离场自动停止，不引入任何静默兜底。
 */
@Composable
internal fun rememberSystemTimeLabel(enabled: Boolean): String? {
    if (!enabled) return null
    val formatNow = rememberWallClockFormatter()
    var label by remember(formatNow) { mutableStateOf(formatNow()) }
    LaunchedEffect(formatNow) {
        while (true) {
            label = formatNow()
            delay(ClockRefreshIntervalMillis)
        }
    }
    return label
}
