package me.paxton.yanamix.platform.api.system

import kotlin.time.Instant

/**
 * Java 平台实现：`kotlin.time.Instant.toEpochMilliseconds()` 得到 epoch 毫秒，再由
 * `java.time.Instant` + `atZone(ZoneId.systemDefault())` 换算到当前系统时区，按
 * 「年-月-日 时:分:秒」格式化（24小时制）。桌面与 Android 均运行在 JVM，共用同一实现。
 */
actual fun Instant.formatLocalDateTime(): String? = runCatching {
    val javaInstant = java.time.Instant.ofEpochMilli(toEpochMilliseconds())
    val zoned = javaInstant.atZone(java.time.ZoneId.systemDefault())
    "${zoned.year}-${zoned.monthValue.toString().padStart(2, '0')}-${zoned.dayOfMonth.toString().padStart(2, '0')} " +
        "${zoned.hour.toString().padStart(2, '0')}:${zoned.minute.toString().padStart(2, '0')}:${zoned.second.toString().padStart(2, '0')}"
}.getOrNull()

/**
 * Java 平台实现：epoch 毫秒 → `ZoneId.systemDefault()` → 「时:分:秒.毫秒」（24 小时制）。
 * 桌面与 Android 均运行在 JVM，共用同一实现（如需改动请两处同步）。
 */
actual fun formatLocalTimeOfDay(epochMillis: Long): String? = runCatching {
    val zoned = java.time.Instant.ofEpochMilli(epochMillis).atZone(java.time.ZoneId.systemDefault())
    "${zoned.hour.toString().padStart(2, '0')}:${zoned.minute.toString().padStart(2, '0')}:" +
        "${zoned.second.toString().padStart(2, '0')}.${(zoned.nano / 1_000_000).toString().padStart(3, '0')}"
}.getOrNull()

/**
 * Java 平台实现：epoch 毫秒 → `ZoneId.systemDefault()` → 「yyyyMMdd-HHmmss」。
 * 桌面与 Android 均运行在 JVM，共用同一实现（如需改动请两处同步）。
 */
actual fun formatLogFileTimestamp(epochMillis: Long): String = runCatching {
    val zoned = java.time.Instant.ofEpochMilli(epochMillis).atZone(java.time.ZoneId.systemDefault())
    "${zoned.year}${zoned.monthValue.toString().padStart(2, '0')}${zoned.dayOfMonth.toString().padStart(2, '0')}-" +
        "${zoned.hour.toString().padStart(2, '0')}${zoned.minute.toString().padStart(2, '0')}${zoned.second.toString().padStart(2, '0')}"
}.getOrElse {
    // 兜底回退：若时区库出现不可预期异常，按 UTC 计算避免直接崩溃
    val seconds = (epochMillis / 1000).coerceAtLeast(0)
    "fallback-$seconds"
}
