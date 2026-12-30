package me.paxton.yanamix.ui.foundation.i18n

import android.text.format.DateFormat
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import java.math.RoundingMode
import java.text.NumberFormat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

@Composable
actual fun rememberPlatformIs24HourClock(): Boolean? =
    DateFormat.is24HourFormat(LocalContext.current)

internal actual fun platformFormatDateTime(epochMillis: Long, languageTag: String): String? = runCatching {
    val locale = Locale.forLanguageTag(languageTag)
    val zoned = Instant.ofEpochMilli(epochMillis).atZone(ZoneId.systemDefault())
    DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
        .withLocale(locale)
        .format(zoned)
}.getOrNull()

internal actual fun platformFormatWallClock(
    epochMillis: Long,
    is24Hour: Boolean?,
    languageTag: String,
): String {
    val locale = Locale.forLanguageTag(languageTag)
    val zoned = Instant.ofEpochMilli(epochMillis).atZone(ZoneId.systemDefault())
    val formatter = when (is24Hour) {
        true -> DateTimeFormatter.ofPattern("HH:mm", locale)
        false -> DateTimeFormatter.ofPattern("h:mm a", locale)
        null -> DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale)
    }
    return formatter.format(zoned)
}

internal actual fun platformFormatDecimal(
    value: Double,
    minFractionDigits: Int,
    maxFractionDigits: Int,
    groupingUsed: Boolean,
    languageTag: String,
): String {
    val formatter = NumberFormat.getNumberInstance(Locale.forLanguageTag(languageTag)).apply {
        isGroupingUsed = groupingUsed
        minimumFractionDigits = minFractionDigits
        maximumFractionDigits = maxFractionDigits
        roundingMode = RoundingMode.HALF_UP
    }
    return formatter.format(value)
}

internal actual fun platformFormatInteger(
    value: Long,
    languageTag: String,
): String {
    val formatter = NumberFormat.getIntegerInstance(Locale.forLanguageTag(languageTag)).apply {
        isGroupingUsed = true
    }
    return formatter.format(value)
}

internal actual fun platformFormatPercent(
    fraction: Double,
    fractionDigits: Int,
    languageTag: String,
): String {
    val formatter = NumberFormat.getPercentInstance(Locale.forLanguageTag(languageTag)).apply {
        isGroupingUsed = false
        minimumFractionDigits = fractionDigits
        maximumFractionDigits = fractionDigits
        roundingMode = RoundingMode.HALF_UP
    }
    return formatter.format(fraction)
}
