package me.paxton.yanamix.platform.api.system

import java.util.Calendar
import java.util.TimeZone
import kotlin.time.Instant

/**
 * Java 平台实现：`kotlin.time.Instant.toEpochMilliseconds()` 得到 epoch 毫秒，再由
 * `java.util.Calendar.getInstance(TimeZone.getDefault())` 换算到当前系统时区，按
 * 「年-月-日 时:分:秒」格式化（24小时制）。
 *
 * 桌面与 Android 均运行在 JVM 且 Android `minSdk = 24`（未开启 `coreLibraryDesugaring`），
 * 使用 `java.util.Calendar` + ASCII 补零避免 API 24/25 缺失 `java.time` 导致静默失败。
 */
actual fun Instant.formatLocalDateTime(): String? = runCatching {
    val calendar = localCalendar(toEpochMilliseconds())
    val year = calendar.get(Calendar.YEAR)
    val month = calendar.get(Calendar.MONTH) + 1
    val day = calendar.get(Calendar.DAY_OF_MONTH)
    val hour = calendar.get(Calendar.HOUR_OF_DAY)
    val minute = calendar.get(Calendar.MINUTE)
    val second = calendar.get(Calendar.SECOND)
    "${padAscii(year, 4)}-${padAscii(month, 2)}-${padAscii(day, 2)} " +
        "${padAscii(hour, 2)}:${padAscii(minute, 2)}:${padAscii(second, 2)}"
}.getOrNull()

/**
 * Java 平台实现：epoch 毫秒 → `TimeZone.getDefault()` → 「时:分:秒.毫秒」（24 小时制）。
 * 桌面与 Android（含 API 24/25）共用此实现。
 */
actual fun formatLocalTimeOfDay(epochMillis: Long): String? = runCatching {
    val calendar = localCalendar(epochMillis)
    val hour = calendar.get(Calendar.HOUR_OF_DAY)
    val minute = calendar.get(Calendar.MINUTE)
    val second = calendar.get(Calendar.SECOND)
    val millis = calendar.get(Calendar.MILLISECOND)
    "${padAscii(hour, 2)}:${padAscii(minute, 2)}:${padAscii(second, 2)}.${padAscii(millis, 3)}"
}.getOrNull()

/**
 * Java 平台实现：epoch 毫秒 → `TimeZone.getDefault()` → 「yyyyMMdd-HHmmss」。
 * 桌面与 Android（含 API 24/25）共用此实现。
 */
actual fun formatLogFileTimestamp(epochMillis: Long): String = runCatching {
    val calendar = localCalendar(epochMillis)
    val year = calendar.get(Calendar.YEAR)
    val month = calendar.get(Calendar.MONTH) + 1
    val day = calendar.get(Calendar.DAY_OF_MONTH)
    val hour = calendar.get(Calendar.HOUR_OF_DAY)
    val minute = calendar.get(Calendar.MINUTE)
    val second = calendar.get(Calendar.SECOND)
    "${padAscii(year, 4)}${padAscii(month, 2)}${padAscii(day, 2)}-" +
        "${padAscii(hour, 2)}${padAscii(minute, 2)}${padAscii(second, 2)}"
}.getOrElse {
    // 保留既有失败路径：返回带非负 epoch 秒数的文件名标记。
    val seconds = (epochMillis / 1000).coerceAtLeast(0)
    "fallback-$seconds"
}

private fun localCalendar(epochMillis: Long): Calendar =
    Calendar.getInstance(TimeZone.getDefault()).apply {
        timeInMillis = epochMillis
    }

private fun padAscii(value: Int, width: Int): String = value.toString().padStart(width, '0')
