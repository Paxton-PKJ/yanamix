package me.paxton.yanamix.ui.foundation.i18n

import android.text.format.DateFormat as AndroidDateFormat
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import java.math.RoundingMode
import java.text.DateFormat
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.LinkedHashMap
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap

internal const val ANDROID_FORMATTER_CACHE_MAX_ENTRIES = 64

private data class AndroidDateTimeCacheKey(
    val languageTag: String,
    val timeZoneId: String,
)

private data class AndroidWallClockCacheKey(
    val languageTag: String,
    val is24Hour: Boolean?,
    val timeZoneId: String,
)

private data class AndroidDecimalCacheKey(
    val languageTag: String,
    val minFractionDigits: Int,
    val maxFractionDigits: Int,
    val groupingUsed: Boolean,
)

private data class AndroidPercentCacheKey(
    val languageTag: String,
    val fractionDigits: Int,
)

private class AndroidBoundedConcurrentCache<K : Any, V : Any>(
    private val maxEntries: Int = ANDROID_FORMATTER_CACHE_MAX_ENTRIES,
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

private fun <K, V> androidBoundedLruMap(
    maxEntries: Int = ANDROID_FORMATTER_CACHE_MAX_ENTRIES,
): MutableMap<K, V> = object : LinkedHashMap<K, V>(16, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>?): Boolean =
        size > maxEntries
}

private class AndroidThreadLocalFormatters {
    val dateTime: MutableMap<AndroidDateTimeCacheKey, DateFormat> = androidBoundedLruMap()
    val wallClock: MutableMap<AndroidWallClockCacheKey, DateFormat> = androidBoundedLruMap()
    val decimal: MutableMap<AndroidDecimalCacheKey, NumberFormat> = androidBoundedLruMap()
    val integer: MutableMap<String, NumberFormat> = androidBoundedLruMap()
    val percent: MutableMap<AndroidPercentCacheKey, NumberFormat> = androidBoundedLruMap()
}

internal object AndroidLocaleFormatterCache {
    private val locales = AndroidBoundedConcurrentCache<String, Locale>()
    private val threadLocalFormatters = object : ThreadLocal<AndroidThreadLocalFormatters>() {
        override fun initialValue(): AndroidThreadLocalFormatters = AndroidThreadLocalFormatters()
    }

    private fun currentThread(): AndroidThreadLocalFormatters =
        threadLocalFormatters.get() ?: AndroidThreadLocalFormatters().also(threadLocalFormatters::set)

    fun locale(languageTag: String): Locale = locales.getOrPut(languageTag) {
        Locale.forLanguageTag(languageTag)
    }

    fun dateTimeFormatter(languageTag: String, timeZone: TimeZone): DateFormat {
        val key = AndroidDateTimeCacheKey(languageTag = languageTag, timeZoneId = timeZone.id)
        return currentThread().dateTime.getOrPut(key) {
            DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, locale(languageTag)).apply {
                this.timeZone = timeZone
            }
        }
    }

    fun wallClockFormatter(languageTag: String, is24Hour: Boolean?, timeZone: TimeZone): DateFormat {
        val key = AndroidWallClockCacheKey(
            languageTag = languageTag,
            is24Hour = is24Hour,
            timeZoneId = timeZone.id,
        )
        return currentThread().wallClock.getOrPut(key) {
            val resolvedLocale = locale(languageTag)
            when (is24Hour) {
                true -> SimpleDateFormat("HH:mm", resolvedLocale)
                false -> SimpleDateFormat("h:mm a", resolvedLocale)
                null -> DateFormat.getTimeInstance(DateFormat.SHORT, resolvedLocale)
            }.apply {
                this.timeZone = timeZone
            }
        }
    }

    fun decimalFormatter(
        languageTag: String,
        minFractionDigits: Int,
        maxFractionDigits: Int,
        groupingUsed: Boolean,
    ): NumberFormat {
        val key = AndroidDecimalCacheKey(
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
        val key = AndroidPercentCacheKey(languageTag = languageTag, fractionDigits = fractionDigits)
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
    fun currentThreadDateTimeCacheSize(): Int = currentThread().dateTime.size
    fun currentThreadWallClockCacheSize(): Int = currentThread().wallClock.size
    fun currentThreadDecimalCacheSize(): Int = currentThread().decimal.size
    fun currentThreadIntegerCacheSize(): Int = currentThread().integer.size
    fun currentThreadPercentCacheSize(): Int = currentThread().percent.size

    fun clearCurrentThreadAndSharedCaches() {
        locales.clear()
        threadLocalFormatters.remove()
    }
}

@Composable
actual fun rememberPlatformIs24HourClock(): Boolean? =
    AndroidDateFormat.is24HourFormat(LocalContext.current)

internal actual fun platformFormatDateTime(epochMillis: Long, languageTag: String): String? {
    val formatter = AndroidLocaleFormatterCache.dateTimeFormatter(
        languageTag = languageTag,
        timeZone = TimeZone.getDefault(),
    )
    return formatter.format(Date(epochMillis))
}

internal actual fun platformFormatWallClock(
    epochMillis: Long,
    is24Hour: Boolean?,
    languageTag: String,
): String {
    val formatter = AndroidLocaleFormatterCache.wallClockFormatter(
        languageTag = languageTag,
        is24Hour = is24Hour,
        timeZone = TimeZone.getDefault(),
    )
    return formatter.format(Date(epochMillis))
}

internal actual fun platformFormatDecimal(
    value: Double,
    minFractionDigits: Int,
    maxFractionDigits: Int,
    groupingUsed: Boolean,
    languageTag: String,
): String {
    val formatter = AndroidLocaleFormatterCache.decimalFormatter(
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
    val formatter = AndroidLocaleFormatterCache.integerFormatter(languageTag)
    return formatter.format(value)
}

internal actual fun platformFormatPercent(
    fraction: Double,
    fractionDigits: Int,
    languageTag: String,
): String {
    val formatter = AndroidLocaleFormatterCache.percentFormatter(
        languageTag = languageTag,
        fractionDigits = fractionDigits,
    )
    return formatter.format(fraction)
}
