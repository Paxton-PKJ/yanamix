package me.paxton.yanamix.ui.foundation.i18n

import androidx.compose.runtime.Composable
import kotlin.time.Duration
import kotlin.time.Instant
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings

/**
 * 跨平台、线程安全的区域敏感格式化门面（`:shared:ui:foundation`）。
 *
 * - 统一以 [AppDisplayLanguage] 的 BCP-47 tag（经 `Locale.forLanguageTag`）驱动日期、时钟与数字格式，
 *   不依赖易漂移的默认 JVM Locale，也不共享非线程安全的 `SimpleDateFormat` / `NumberFormat` 实例。
 * - 机器可读的日志文件名与结构化诊断日志不经过本门面，继续使用 `Locale.ROOT` / ISO 格式。
 */
object LocaleFormatters {

    /**
     * 按 [language] 与当前系统时区格式化日期时间；输入非法或平台无法格式化时返回 null。
     */
    fun formatDateTime(
        instant: Instant,
        language: AppDisplayLanguage = AppLanguageSettings.currentDisplayLanguage,
    ): String? = platformFormatDateTime(
        epochMillis = instant.toEpochMilliseconds(),
        languageTag = language.tag,
    )

    /**
     * 按当前系统时区与 [language] 格式化墙钟时间（如播放器顶栏时钟）。
     *
     * @param is24Hour 显式指定 24 小时制（`true`）或 12 小时制（`false`）；传 `null` 时按 [language]
     *                 对应区域习惯格式化（Android 侧通过 `DateFormat.is24HourFormat(context)` 传入显式值）。
     */
    fun formatWallClock(
        epochMillis: Long,
        is24Hour: Boolean? = null,
        language: AppDisplayLanguage,
    ): String = platformFormatWallClock(
        epochMillis = epochMillis,
        is24Hour = is24Hour,
        languageTag = language.tag,
    )

    fun formatWallClock(
        epochMillis: Long,
        is24Hour: Boolean? = null,
    ): String = platformFormatWallClock(
        epochMillis = epochMillis,
        is24Hour = is24Hour,
        languageTag = AppLanguageSettings.currentDisplayLanguage.tag,
    )

    fun formatWallClockForTag(
        epochMillis: Long,
        is24Hour: Boolean? = null,
        languageTag: String,
    ): String = platformFormatWallClock(
        epochMillis = epochMillis,
        is24Hour = is24Hour,
        languageTag = languageTag,
    )

    /**
     * 相对天数展示：不足 24 小时（`days <= 0`）展示本地化「今天 / Today」，不再出现 `0天前` / `0d ago`；
     * 1 天及以上按 [language] 格式化分组整数并拼接本地化天数文案。
     */
    fun formatRelativeDays(
        days: Long,
        language: AppDisplayLanguage = AppLanguageSettings.currentDisplayLanguage,
    ): String {
        val coercedDays = days.coerceAtLeast(0L)
        if (coercedDays == 0L) {
            return when (language) {
                AppDisplayLanguage.SimplifiedChinese -> "今天"
                AppDisplayLanguage.TraditionalChinese -> "今天"
                AppDisplayLanguage.English -> "Today"
                AppDisplayLanguage.Japanese -> "今日"
                AppDisplayLanguage.Korean -> "오늘"
                AppDisplayLanguage.French -> "Aujourd'hui"
                AppDisplayLanguage.German -> "Heute"
                AppDisplayLanguage.Spanish -> "Hoy"
                AppDisplayLanguage.Portuguese -> "Hoje"
                AppDisplayLanguage.Russian -> "Сегодня"
                AppDisplayLanguage.Italian -> "Oggi"
            }
        }
        val count = formatInteger(coercedDays, language)
        return when (language) {
            AppDisplayLanguage.SimplifiedChinese -> "${count}天前"
            AppDisplayLanguage.TraditionalChinese -> "${count}天前"
            AppDisplayLanguage.English -> "${count}d ago"
            AppDisplayLanguage.Japanese -> "${count}日前"
            AppDisplayLanguage.Korean -> "${count}일 전"
            AppDisplayLanguage.French -> "il y a $count j"
            AppDisplayLanguage.German -> "vor $count T."
            AppDisplayLanguage.Spanish -> "hace $count d"
            AppDisplayLanguage.Portuguese -> "há $count d"
            AppDisplayLanguage.Russian -> "$count дн. назад"
            AppDisplayLanguage.Italian -> "$count g fa"
        }
    }

    /**
     * 媒体时长统一格式化：满 60 分钟使用 `H:MM:SS`（如 `2:28:00`），不足 60 分钟使用 `MM:SS`（如 `45:00`）。
     * 负时长归零为 `00:00`。
     */
    fun formatDuration(duration: Duration): String {
        val totalSeconds = duration.inWholeSeconds.coerceAtLeast(0L)
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        return if (hours > 0L) {
            "$hours:${minutes.twoDigits()}:${seconds.twoDigits()}"
        } else {
            "${minutes.twoDigits()}:${seconds.twoDigits()}"
        }
    }

    /**
     * 按 [language] 格式化小数，支持指定最小/最大小数位与千分位分组。
     */
    fun formatDecimal(
        value: Double,
        fractionDigits: Int,
        minFractionDigits: Int = fractionDigits,
        groupingUsed: Boolean = false,
        language: AppDisplayLanguage = AppLanguageSettings.currentDisplayLanguage,
    ): String {
        val normalized = if (value == 0.0) 0.0 else value
        return platformFormatDecimal(
            value = normalized,
            minFractionDigits = minFractionDigits.coerceAtLeast(0),
            maxFractionDigits = fractionDigits.coerceAtLeast(minFractionDigits.coerceAtLeast(0)),
            groupingUsed = groupingUsed,
            languageTag = language.tag,
        )
    }

    /**
     * 按 [language] 格式化带千分位分组的整数。
     */
    fun formatInteger(
        value: Long,
        language: AppDisplayLanguage = AppLanguageSettings.currentDisplayLanguage,
    ): String = platformFormatInteger(
        value = value,
        languageTag = language.tag,
    )

    fun formatInteger(
        value: Int,
        language: AppDisplayLanguage = AppLanguageSettings.currentDisplayLanguage,
    ): String = formatInteger(value.toLong(), language)

    /**
     * 按 [language] 格式化百分比（[fraction] 为 0.0..1.0 比例，如 `0.85` → `85%`）。
     */
    fun formatPercent(
        fraction: Double,
        fractionDigits: Int = 0,
        language: AppDisplayLanguage = AppLanguageSettings.currentDisplayLanguage,
    ): String {
        val normalized = if (fraction == 0.0) 0.0 else fraction
        return platformFormatPercent(
            fraction = normalized,
            fractionDigits = fractionDigits.coerceAtLeast(0),
            languageTag = language.tag,
        )
    }

    /**
     * 按 [language] 格式化倍率（如 `1.5x`、`2x`、`1.00x`）。
     */
    fun formatMultiplier(
        value: Double,
        minFractionDigits: Int = 0,
        maxFractionDigits: Int = 2,
        language: AppDisplayLanguage = AppLanguageSettings.currentDisplayLanguage,
    ): String = "${
        formatDecimal(
            value = value,
            fractionDigits = maxFractionDigits,
            minFractionDigits = minFractionDigits,
            groupingUsed = false,
            language = language,
        )
    }x"

    /**
     * 按 1024 进制格式化字节大小：B（整数）、KB（1 位小数）、MB（1 位小数）、GB（2 位小数）。
     */
    fun formatFileSize(
        bytes: Long,
        language: AppDisplayLanguage = AppLanguageSettings.currentDisplayLanguage,
    ): String {
        val coerced = bytes.coerceAtLeast(0L)
        return when {
            coerced < BYTES_PER_KIB -> "${formatInteger(coerced, language)} B"
            coerced < BYTES_PER_MIB -> "${formatDecimal(coerced / BYTES_PER_KIB.toDouble(), 1, language = language)} KB"
            coerced < BYTES_PER_GIB -> "${formatDecimal(coerced / BYTES_PER_MIB.toDouble(), 1, language = language)} MB"
            else -> "${formatDecimal(coerced / BYTES_PER_GIB.toDouble(), 2, language = language)} GB"
        }
    }

    /**
     * 按 1024 进制格式化缓冲/下载速率：B/s（整数）、KB/s（1 位小数）、MB/s（1 位小数）。
     */
    fun formatDownloadRate(
        bytesPerSec: Long,
        language: AppDisplayLanguage,
    ): String {
        val rate = bytesPerSec.coerceAtLeast(0L)
        return when {
            rate < BYTES_PER_KIB -> "${formatInteger(rate, language)} B/s"
            rate < BYTES_PER_MIB -> "${formatDecimal(rate / BYTES_PER_KIB.toDouble(), 1, language = language)} KB/s"
            else -> "${formatDecimal(rate / BYTES_PER_MIB.toDouble(), 1, language = language)} MB/s"
        }
    }

    fun formatDownloadRate(bytesPerSec: Long): String =
        formatDownloadRate(bytesPerSec, AppLanguageSettings.currentDisplayLanguage)

    /**
     * 媒体评分统一格式化：固定 1 位小数（HALF_UP 四舍五入），小数点遵循 [language]。
     */
    fun formatRating(
        value: Double,
        language: AppDisplayLanguage = AppLanguageSettings.currentDisplayLanguage,
    ): String = formatDecimal(
        value = value,
        fractionDigits = 1,
        minFractionDigits = 1,
        groupingUsed = false,
        language = language,
    )

    private const val BYTES_PER_KIB = 1024L
    private const val BYTES_PER_MIB = 1024L * 1024L
    private const val BYTES_PER_GIB = 1024L * 1024L * 1024L
}

private fun Long.twoDigits(): String = if (this < 10L) "0$this" else toString()

/**
 * 读取当前平台是否偏好 24 小时制时钟：
 * - Android：`android.text.format.DateFormat.is24HourFormat(LocalContext.current)`
 * - Desktop：`null`（交由 `DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)` 遵循区域设置）
 */
@Composable
expect fun rememberPlatformIs24HourClock(): Boolean?

internal expect fun platformFormatDateTime(epochMillis: Long, languageTag: String): String?

internal expect fun platformFormatWallClock(
    epochMillis: Long,
    is24Hour: Boolean?,
    languageTag: String,
): String

internal expect fun platformFormatDecimal(
    value: Double,
    minFractionDigits: Int,
    maxFractionDigits: Int,
    groupingUsed: Boolean,
    languageTag: String,
): String

internal expect fun platformFormatInteger(
    value: Long,
    languageTag: String,
): String

internal expect fun platformFormatPercent(
    fraction: Double,
    fractionDigits: Int,
    languageTag: String,
): String
