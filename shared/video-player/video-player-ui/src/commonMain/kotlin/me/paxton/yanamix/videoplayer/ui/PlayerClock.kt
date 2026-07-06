package me.paxton.yanamix.videoplayer.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay

// overlay「系统时间」信息簇的刷新节奏：本值不是防御性上限，而是显示刷新节奏——时钟只显示到分钟（HH:mm），
// 每秒重算一次即可保证分钟翻转在 1s 内反映到界面；节奏够慢，不会造成明显开销。启用开关关闭时 ticker 不运行。
private const val ClockRefreshIntervalMillis = 1_000L

/**
 * 平台当前墙钟时间，格式化为 24 小时制「HH:mm」。项目未引入 kotlinx-datetime，故由各平台用系统 API 格式化。
 * - Android / 桌面（均为 JVM）：`java.text.SimpleDateFormat("HH:mm")`，跟随系统默认时区。
 * ticker 单线程调用，故各平台可安全复用同一个 SimpleDateFormat 实例。
 */
internal expect fun formatWallClockTime(): String

/**
 * overlay 顶栏系统时间标签：[enabled] 为 true 时每秒重算当前「HH:mm」并返回，为 false 时返回 null（顶栏据此隐藏该项）。
 * ticker 仅在启用时运行，随组合体离场自动停止，不引入任何静默兜底。
 */
@Composable
internal fun rememberSystemTimeLabel(enabled: Boolean): String? {
    if (!enabled) return null
    var label by remember { mutableStateOf(formatWallClockTime()) }
    LaunchedEffect(Unit) {
        while (true) {
            label = formatWallClockTime()
            delay(ClockRefreshIntervalMillis)
        }
    }
    return label
}
