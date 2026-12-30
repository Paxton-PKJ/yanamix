package me.paxton.yanamix.videoplayer.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import me.paxton.yanamix.ui.foundation.i18n.LocaleFormatters

// overlay「系统时间」信息簇的刷新节奏：本值不是防御性上限，而是显示刷新节奏——时钟只显示到分钟（HH:mm），
// 每秒重算一次即可保证分钟翻转与运行时时区变化在 1s 内反映到界面。启用开关关闭时 ticker 不运行。
private const val ClockRefreshIntervalMillis = 1_000L

/**
 * 平台当前墙钟时间格式化器（遵循 ADR-0038：顶栏时钟恒为语言中立的 24 小时制 `HH:mm`，不随系统 12/24 小时制或语言切换）：
 * - Android / Desktop：经 [LocaleFormatters.formatWallClockForTag]（`is24Hour = true`，`languageTag = "und"`）
 *   线程安全格式化，实时响应运行时系统时区变化。
 */
@Composable
internal expect fun rememberWallClockFormatter(
    nowMillis: () -> Long = ::currentWallClockEpochMillis,
): () -> String

internal expect fun currentWallClockEpochMillis(): Long

internal expect fun formatWallClockTime(
    epochMillis: Long? = null,
): String

/**
 * overlay 顶栏系统时间标签：[enabled] 为 true 时每秒重算当前「HH:mm」并返回，为 false 时返回 null（顶栏据此隐藏该项）。
 * ticker 仅在启用时运行，随组合体离场自动停止，不引入任何静默兜底。
 */
@Composable
internal fun rememberSystemTimeLabel(
    enabled: Boolean,
    nowMillis: () -> Long = ::currentWallClockEpochMillis,
): String? {
    if (!enabled) return null
    val formatNow = rememberWallClockFormatter(nowMillis)
    var label by remember(formatNow) { mutableStateOf(formatNow()) }
    LaunchedEffect(formatNow) {
        while (true) {
            label = formatNow()
            delay(ClockRefreshIntervalMillis)
        }
    }
    return label
}
