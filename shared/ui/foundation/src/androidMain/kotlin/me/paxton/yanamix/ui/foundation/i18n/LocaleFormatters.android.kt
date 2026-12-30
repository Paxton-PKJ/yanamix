package me.paxton.yanamix.ui.foundation.i18n

import android.text.format.DateFormat as AndroidDateFormat
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import java.math.RoundingMode
import java.text.DateFormat
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

@Composable
actual fun rememberPlatformIs24HourClock(): Boolean? =
    AndroidDateFormat.is24HourFormat(LocalContext.current)

internal actual fun platformFormatDateTime(epochMillis: Long, languageTag: String): String? {
    val locale = Locale.forLanguageTag(languageTag)
    val formatter = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, locale).apply {
        timeZone = TimeZone.getDefault()
    }
    return formatter.format(Date(epochMillis))
}

internal actual fun platformFormatWallClock(
    epochMillis: Long,
    is24Hour: Boolean?,
    languageTag: String,
): String {
    val locale = Locale.forLanguageTag(languageTag)
    val formatter = when (is24Hour) {
        true -> SimpleDateFormat("HH:mm", locale)
        false -> SimpleDateFormat("h:mm a", locale)
        null -> DateFormat.getTimeInstance(DateFormat.SHORT, locale)
    }.apply {
        timeZone = TimeZone.getDefault()
    }
    return formatter.format(Date(epochMillis))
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
