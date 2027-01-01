package me.paxton.yanamix.ui.foundation.i18n

import androidx.compose.runtime.Composable
import java.math.RoundingMode
import java.text.NumberFormat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.LinkedHashMap
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

internal const val DESKTOP_FORMATTER_CACHE_MAX_ENTRIES = 64

private data class DesktopWallClockCacheKey(
    val languageTag: String,
    val is24Hour: Boolean?,
)

private data class DesktopDecimalCacheKey(
    val languageTag: String,
    val minFractionDigits: Int,
    val maxFractionDigits: Int,
    val groupingUsed: Boolean,
)

private data class DesktopPercentCacheKey(
    val languageTag: String,
    val fractionDigits: Int,
)

private class DesktopBoundedConcurrentCache<K : Any, V : Any>(
    private val maxEntries: Int = DESKTOP_FORMATTER_CACHE_MAX_ENTRIES,
) {
    private val map = ConcurrentHashMap<K, V>()
    private val insertionOrder = ArrayDeque<K>(maxEntries)

    fun getOrPut(key: K, create: () -> V): V {
        map[key]?.let { return it }
        val created = create()
        synchronized(this) {
            map[key]?.let { return it }
            if (map.size >= maxEntries) {
                val oldest = insertionOrder.removeFirstOrNull()
                if (oldest != null) {
                    map.remove(oldest)
                } else {
                    map.clear()
                }
            }
            map[key] = created
            insertionOrder.addLast(key)
            return created
        }
    }

    fun containsKey(key: K): Boolean = map.containsKey(key)

    fun size(): Int = map.size

    fun clear() {
        synchronized(this) {
            map.clear()
            insertionOrder.clear()
        }
    }
}

private fun <K, V> desktopBoundedLruMap(
    maxEntries: Int = DESKTOP_FORMATTER_CACHE_MAX_ENTRIES,
): MutableMap<K, V> = object : LinkedHashMap<K, V>(16, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>?): Boolean =
        size > maxEntries
}

private class DesktopThreadLocalNumberFormatters {
    val decimal: MutableMap<DesktopDecimalCacheKey, NumberFormat> = desktopBoundedLruMap()
    val integer: MutableMap<String, NumberFormat> = desktopBoundedLruMap()
    val percent: MutableMap<DesktopPercentCacheKey, NumberFormat> = desktopBoundedLruMap()
}

internal object DesktopLocaleFormatterCache {
    private val locales = DesktopBoundedConcurrentCache<String, Locale>()
    private val dateTimeFormatters = DesktopBoundedConcurrentCache<String, DateTimeFormatter>()
    private val wallClockFormatters = DesktopBoundedConcurrentCache<DesktopWallClockCacheKey, DateTimeFormatter>()
    private val threadLocalNumberFormatters = object : ThreadLocal<DesktopThreadLocalNumberFormatters>() {
        override fun initialValue(): DesktopThreadLocalNumberFormatters = DesktopThreadLocalNumberFormatters()
    }

    private fun currentThread(): DesktopThreadLocalNumberFormatters =
        threadLocalNumberFormatters.get()
            ?: DesktopThreadLocalNumberFormatters().also(threadLocalNumberFormatters::set)

    fun locale(languageTag: String): Locale = locales.getOrPut(languageTag) {
        Locale.forLanguageTag(languageTag)
    }

    fun dateTimeFormatter(languageTag: String): DateTimeFormatter =
        dateTimeFormatters.getOrPut(languageTag) {
            DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
                .withLocale(locale(languageTag))
        }

    fun wallClockFormatter(languageTag: String, is24Hour: Boolean?): DateTimeFormatter {
        val key = DesktopWallClockCacheKey(languageTag = languageTag, is24Hour = is24Hour)
        return wallClockFormatters.getOrPut(key) {
            val resolvedLocale = locale(languageTag)
            when (is24Hour) {
                true -> DateTimeFormatter.ofPattern("HH:mm", resolvedLocale)
                false -> DateTimeFormatter.ofPattern("h:mm a", resolvedLocale)
                null -> DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(resolvedLocale)
            }
        }
    }

    fun decimalFormatter(
        languageTag: String,
        minFractionDigits: Int,
        maxFractionDigits: Int,
        groupingUsed: Boolean,
    ): NumberFormat {
        val key = DesktopDecimalCacheKey(
            languageTag = languageTag,
            minFractionDigits = minFractionDigits,
            maxFractionDigits = maxFractionDigits,
            groupingUsed = groupingUsed,
        )
        return currentThread().decimal.getOrPut(key) {
            NumberFormat.getNumberInstance(locale(languageTag)).apply {
                isGroupingUsed = groupingUsed
                minimumFractionDigits = minFractionDigits
                maximumFractionDigits = maxFractionDigits
                roundingMode = RoundingMode.HALF_UP
            }
        }
    }

    fun integerFormatter(languageTag: String): NumberFormat =
        currentThread().integer.getOrPut(languageTag) {
            NumberFormat.getIntegerInstance(locale(languageTag)).apply {
                isGroupingUsed = true
            }
        }

    fun percentFormatter(languageTag: String, fractionDigits: Int): NumberFormat {
        val key = DesktopPercentCacheKey(languageTag = languageTag, fractionDigits = fractionDigits)
        return currentThread().percent.getOrPut(key) {
            NumberFormat.getPercentInstance(locale(languageTag)).apply {
                isGroupingUsed = false
                minimumFractionDigits = fractionDigits
                maximumFractionDigits = fractionDigits
                roundingMode = RoundingMode.HALF_UP
            }
        }
    }

    fun containsLocale(languageTag: String): Boolean = locales.containsKey(languageTag)
    fun localeCacheSize(): Int = locales.size()
    fun dateTimeFormatterCacheSize(): Int = dateTimeFormatters.size()
    fun wallClockFormatterCacheSize(): Int = wallClockFormatters.size()
    fun currentThreadDecimalCacheSize(): Int = currentThread().decimal.size
    fun currentThreadIntegerCacheSize(): Int = currentThread().integer.size
    fun currentThreadPercentCacheSize(): Int = currentThread().percent.size

    fun clearCurrentThreadAndSharedCaches() {
        locales.clear()
        dateTimeFormatters.clear()
        wallClockFormatters.clear()
        threadLocalNumberFormatters.remove()
    }
}

@Composable
actual fun rememberPlatformIs24HourClock(): Boolean? = null

internal actual fun platformFormatDateTime(epochMillis: Long, languageTag: String): String? = runCatching {
    val zoned = Instant.ofEpochMilli(epochMillis).atZone(ZoneId.systemDefault())
    DesktopLocaleFormatterCache.dateTimeFormatter(languageTag).format(zoned)
}.getOrNull()

internal actual fun platformFormatWallClock(
    epochMillis: Long,
    is24Hour: Boolean?,
    languageTag: String,
): String {
    val zoned = Instant.ofEpochMilli(epochMillis).atZone(ZoneId.systemDefault())
    return DesktopLocaleFormatterCache.wallClockFormatter(languageTag, is24Hour).format(zoned)
}

internal actual fun platformFormatDecimal(
    value: Double,
    minFractionDigits: Int,
    maxFractionDigits: Int,
    groupingUsed: Boolean,
    languageTag: String,
): String {
    val formatter = DesktopLocaleFormatterCache.decimalFormatter(
        languageTag = languageTag,
        minFractionDigits = minFractionDigits,
        maxFractionDigits = maxFractionDigits,
        groupingUsed = groupingUsed,
    )
    return formatter.format(value)
}

internal actual fun platformFormatInteger(
    value: Long,
    languageTag: String,
): String {
    val formatter = DesktopLocaleFormatterCache.integerFormatter(languageTag)
    return formatter.format(value)
}

internal actual fun platformFormatPercent(
    fraction: Double,
    fractionDigits: Int,
    languageTag: String,
): String {
    val formatter = DesktopLocaleFormatterCache.percentFormatter(
        languageTag = languageTag,
        fractionDigits = fractionDigits,
    )
    return formatter.format(fraction)
}
