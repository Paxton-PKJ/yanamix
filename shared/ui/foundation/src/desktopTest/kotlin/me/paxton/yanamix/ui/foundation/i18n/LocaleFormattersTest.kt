package me.paxton.yanamix.ui.foundation.i18n

import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import me.paxton.yanamix.domain.settings.AppDisplayLanguage

class LocaleFormattersTest {

    private fun withDefaultLocale(locale: Locale, block: () -> Unit) {
        val previous = Locale.getDefault()
        Locale.setDefault(locale)
        try {
            block()
        } finally {
            Locale.setDefault(previous)
        }
    }

    private fun withDefaultTimeZone(zoneId: String, block: () -> Unit) {
        val previous = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone(zoneId))
        try {
            block()
        } finally {
            TimeZone.setDefault(previous)
        }
    }

    @Test
    fun formattersFollowPassedAppDisplayLanguageRegardlessOfDefaultJvmLocale() {
        val jvmLocales = listOf(Locale.US, Locale.GERMANY, Locale.SIMPLIFIED_CHINESE)

        for (jvmLocale in jvmLocales) {
            withDefaultLocale(jvmLocale) {
                assertEquals("1.5", LocaleFormatters.formatDecimal(1.5, 1, language = AppDisplayLanguage.English))
                assertEquals("1.5", LocaleFormatters.formatDecimal(1.5, 1, language = AppDisplayLanguage.SimplifiedChinese))
                assertEquals("1,5", LocaleFormatters.formatDecimal(1.5, 1, language = AppDisplayLanguage.German))

                assertEquals("1,234", LocaleFormatters.formatInteger(1234, language = AppDisplayLanguage.English))
                assertEquals("1,234", LocaleFormatters.formatInteger(1234, language = AppDisplayLanguage.SimplifiedChinese))
                assertEquals("1.234", LocaleFormatters.formatInteger(1234, language = AppDisplayLanguage.German))

                assertEquals("8.7", LocaleFormatters.formatRating(8.6999, language = AppDisplayLanguage.English))
                assertEquals("8.7", LocaleFormatters.formatRating(8.6999, language = AppDisplayLanguage.SimplifiedChinese))
                assertEquals("8,7", LocaleFormatters.formatRating(8.6999, language = AppDisplayLanguage.German))

                assertEquals("32.0 MB", LocaleFormatters.formatFileSize(32L * 1024L * 1024L, language = AppDisplayLanguage.SimplifiedChinese))
                assertEquals("32.0 MB", LocaleFormatters.formatFileSize(32L * 1024L * 1024L, language = AppDisplayLanguage.English))
                assertEquals("32,0 MB", LocaleFormatters.formatFileSize(32L * 1024L * 1024L, language = AppDisplayLanguage.German))

                assertEquals("1.5 KB/s", LocaleFormatters.formatDownloadRate(1536L, language = AppDisplayLanguage.English))
                assertEquals("1,5 KB/s", LocaleFormatters.formatDownloadRate(1536L, language = AppDisplayLanguage.German))

                assertEquals("1.5x", LocaleFormatters.formatMultiplier(1.5, minFractionDigits = 0, maxFractionDigits = 1, language = AppDisplayLanguage.English))
                assertEquals("2x", LocaleFormatters.formatMultiplier(2.0, minFractionDigits = 0, maxFractionDigits = 1, language = AppDisplayLanguage.English))
                assertEquals("1,5x", LocaleFormatters.formatMultiplier(1.5, minFractionDigits = 0, maxFractionDigits = 1, language = AppDisplayLanguage.German))
                assertEquals("1.25x", LocaleFormatters.formatMultiplier(1.25, minFractionDigits = 2, maxFractionDigits = 2, language = AppDisplayLanguage.SimplifiedChinese))

                assertEquals("85%", LocaleFormatters.formatPercent(0.85, language = AppDisplayLanguage.English))
                assertEquals("85%", LocaleFormatters.formatPercent(0.85, language = AppDisplayLanguage.SimplifiedChinese))
                assertTrue(LocaleFormatters.formatPercent(0.85, language = AppDisplayLanguage.German).contains("85"))
            }
        }
    }

    @Test
    fun allSupportedAppDisplayLanguagesFormatDatesAndNumbersWithoutError() {
        val instant = Instant.parse("2026-07-12T14:35:00Z")
        for (language in AppDisplayLanguage.entries) {
            val dateText = LocaleFormatters.formatDateTime(instant, language)
            assertNotNull(dateText, "formatDateTime should succeed for $language")
            assertTrue(dateText.isNotBlank())

            assertTrue(LocaleFormatters.formatRelativeDays(0, language).isNotBlank())
            assertTrue(LocaleFormatters.formatRelativeDays(3, language).isNotBlank())
            assertTrue(LocaleFormatters.formatInteger(12345, language).isNotBlank())
            assertTrue(LocaleFormatters.formatWallClock(instant.toEpochMilliseconds(), is24Hour = true, language = language).isNotBlank())
            assertTrue(LocaleFormatters.formatWallClock(instant.toEpochMilliseconds(), is24Hour = false, language = language).isNotBlank())
        }
    }

    @Test
    fun durationFormatsHourLongAsHMMSSAndShorterAsMMSS() {
        assertEquals("2:28:00", LocaleFormatters.formatDuration(148.minutes))
        assertEquals("1:00:00", LocaleFormatters.formatDuration(60.minutes))
        assertEquals("45:00", LocaleFormatters.formatDuration(45.minutes))
        assertEquals("01:05", LocaleFormatters.formatDuration(65.seconds))
        assertEquals("00:00", LocaleFormatters.formatDuration(0.seconds))
        assertEquals("00:00", LocaleFormatters.formatDuration((-10).seconds))
    }

    @Test
    fun relativeDaysNeverReturnsZeroDaysAgo() {
        assertEquals("今天", LocaleFormatters.formatRelativeDays(0, AppDisplayLanguage.SimplifiedChinese))
        assertEquals("今天", LocaleFormatters.formatRelativeDays(-2, AppDisplayLanguage.SimplifiedChinese))
        assertEquals("Today", LocaleFormatters.formatRelativeDays(0, AppDisplayLanguage.English))
        assertEquals("Today", LocaleFormatters.formatRelativeDays(-5, AppDisplayLanguage.English))
        assertEquals("3天前", LocaleFormatters.formatRelativeDays(3, AppDisplayLanguage.SimplifiedChinese))
        assertEquals("3d ago", LocaleFormatters.formatRelativeDays(3, AppDisplayLanguage.English))
        assertEquals("1,200d ago", LocaleFormatters.formatRelativeDays(1200, AppDisplayLanguage.English))
    }

    @Test
    fun wallClockHonors12And24HourModesAndRuntimeTimezoneChanges() {
        // 2026-07-12T14:35:00Z -> UTC: 14:35 / 2:35 PM; Asia/Tokyo (UTC+9): 23:35 / 11:35 PM
        val epochMillis = Instant.parse("2026-07-12T14:35:00Z").toEpochMilliseconds()

        var utc24 = ""
        var utc12 = ""
        withDefaultTimeZone("UTC") {
            utc24 = LocaleFormatters.formatWallClock(epochMillis, is24Hour = true, language = AppDisplayLanguage.English)
            utc12 = LocaleFormatters.formatWallClock(epochMillis, is24Hour = false, language = AppDisplayLanguage.English)
        }
        assertEquals("14:35", utc24)
        assertEquals("2:35 PM", utc12)

        var tokyo24 = ""
        withDefaultTimeZone("Asia/Tokyo") {
            tokyo24 = LocaleFormatters.formatWallClock(epochMillis, is24Hour = true, language = AppDisplayLanguage.English)
        }
        assertEquals("23:35", tokyo24)
        assertNotEquals(utc24, tokyo24)
    }

    @Test
    fun formattersAreThreadSafeUnderConcurrentAccess() {
        val epochMillis = Instant.parse("2026-07-12T14:35:00Z").toEpochMilliseconds()
        val pool = Executors.newFixedThreadPool(8)
        try {
            withDefaultTimeZone("UTC") {
                val tasks = (0 until 100).map { i ->
                    Callable {
                        val lang = if (i % 2 == 0) AppDisplayLanguage.English else AppDisplayLanguage.German
                        val clock = LocaleFormatters.formatWallClock(epochMillis, is24Hour = true, language = lang)
                        val dec = LocaleFormatters.formatDecimal(12.34, 2, language = lang)
                        val expectedDec = if (lang == AppDisplayLanguage.English) "12.34" else "12,34"
                        assertEquals("14:35", clock)
                        assertEquals(expectedDec, dec)
                        true
                    }
                }
                val results = pool.invokeAll(tasks).map { it.get() }
                assertTrue(results.all { it })
            }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun dateTimeFormattingAdaptsToLanguage() {
        val instant = Instant.parse("2026-07-12T14:35:00Z")
        withDefaultTimeZone("UTC") {
            val en = LocaleFormatters.formatDateTime(instant, AppDisplayLanguage.English)
            val zh = LocaleFormatters.formatDateTime(instant, AppDisplayLanguage.SimplifiedChinese)
            assertNotNull(en)
            assertNotNull(zh)
            assertFalse(en.matches(Regex("\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}")))
        }
    }
}
