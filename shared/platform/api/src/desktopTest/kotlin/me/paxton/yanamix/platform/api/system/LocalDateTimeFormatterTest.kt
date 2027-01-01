package me.paxton.yanamix.platform.api.system

import java.util.Locale
import java.util.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

class LocalDateTimeFormatterTest {
    @Test
    fun formatsEpochZeroInUtc() = withDefaultTimeZone("UTC") {
        val epoch = Instant.fromEpochMilliseconds(0L)
        assertEquals("1970-01-01 00:00:00", epoch.formatLocalDateTime())
        assertEquals("00:00:00.000", formatLocalTimeOfDay(0L))
        assertEquals("19700101-000000", formatLogFileTimestamp(0L))
    }

    @Test
    fun appliesPositiveTimezoneOffsetAndPadsFields() = withDefaultTimeZone("GMT+08:00") {
        // 2026-09-19T11:43:03.053Z -> 2026-09-19 19:43:03.053 in GMT+08:00
        val instant = Instant.parse("2026-09-19T11:43:03.053Z")
        val millis = instant.toEpochMilliseconds()
        assertEquals("2026-09-19 19:43:03", instant.formatLocalDateTime())
        assertEquals("19:43:03.053", formatLocalTimeOfDay(millis))
        assertEquals("20260919-194303", formatLogFileTimestamp(millis))
    }

    @Test
    fun appliesNegativeTimezoneOffsetAcrossDateBoundary() = withDefaultTimeZone("GMT-05:00") {
        // 2026-01-01T02:05:09.007Z -> 2025-12-31 21:05:09.007 in GMT-05:00
        val instant = Instant.parse("2026-01-01T02:05:09.007Z")
        val millis = instant.toEpochMilliseconds()
        assertEquals("2025-12-31 21:05:09", instant.formatLocalDateTime())
        assertEquals("21:05:09.007", formatLocalTimeOfDay(millis))
        assertEquals("20251231-210509", formatLogFileTimestamp(millis))
    }

    @Test
    fun alwaysEmitsAsciiDigitsUnderNonAsciiDigitLocale() = withDefaultTimeZone("UTC") {
        val previousLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("ar-EG"))
            val instant = Instant.parse("2026-03-04T05:06:07.008Z")
            val millis = instant.toEpochMilliseconds()
            assertEquals("2026-03-04 05:06:07", instant.formatLocalDateTime())
            assertEquals("05:06:07.008", formatLocalTimeOfDay(millis))
            assertEquals("20260304-050607", formatLogFileTimestamp(millis))
        } finally {
            Locale.setDefault(previousLocale)
        }
    }

    private fun withDefaultTimeZone(zoneId: String, block: () -> Unit) {
        val previous = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone(zoneId))
            block()
        } finally {
            TimeZone.setDefault(previous)
        }
    }
}
