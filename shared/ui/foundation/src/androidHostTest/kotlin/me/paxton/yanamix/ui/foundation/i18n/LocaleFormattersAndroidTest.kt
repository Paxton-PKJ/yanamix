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
import kotlin.time.Instant
import me.paxton.yanamix.domain.settings.AppDisplayLanguage

class LocaleFormattersAndroidTest {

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
    fun dateTimeAndWallClockSupportAllLanguagesRegardlessOfDefaultJvmLocale() {
        val instant = Instant.parse("2026-07-12T14:35:00Z")
        val epochMillis = instant.toEpochMilliseconds()
        val jvmLocales = listOf(Locale.US, Locale.GERMANY, Locale.SIMPLIFIED_CHINESE)

        for (jvmLocale in jvmLocales) {
            withDefaultLocale(jvmLocale) {
                withDefaultTimeZone("UTC") {
                    for (language in AppDisplayLanguage.entries) {
                        val dateTime = LocaleFormatters.formatDateTime(instant, language)
                        assertNotNull(dateTime, "formatDateTime should return non-null for $language under $jvmLocale")
                        assertTrue(dateTime.isNotBlank(), "formatDateTime should be non-blank for $language")

                        val clock24 = LocaleFormatters.formatWallClock(epochMillis, is24Hour = true, language = language)
                        val clock12 = LocaleFormatters.formatWallClock(epochMillis, is24Hour = false, language = language)
                        val clockDefault = LocaleFormatters.formatWallClock(epochMillis, is24Hour = null, language = language)
                        assertEquals("14:35", clock24, "24h wall clock should format as 14:35 for $language")
                        assertTrue(clock12.contains("2:35"), "12h wall clock should contain 2:35 for $language, got: $clock12")
                        assertTrue(clockDefault.isNotBlank(), "locale-default wall clock should be non-blank for $language")
                    }
                }
            }
        }
    }

    @Test
    fun dateTimeAndWallClockDifferAcrossLanguages() {
        val instant = Instant.parse("2026-07-12T14:35:00Z")
        val epochMillis = instant.toEpochMilliseconds()

        withDefaultLocale(Locale.US) {
            withDefaultTimeZone("UTC") {
                val enDate = assertNotNull(LocaleFormatters.formatDateTime(instant, AppDisplayLanguage.English))
                val zhDate = assertNotNull(LocaleFormatters.formatDateTime(instant, AppDisplayLanguage.SimplifiedChinese))
                val deDate = assertNotNull(LocaleFormatters.formatDateTime(instant, AppDisplayLanguage.German))

                assertFalse(enDate.matches(Regex("\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}")))
                assertNotEquals(enDate, zhDate)
                assertNotEquals(enDate, deDate)

                val en12 = LocaleFormatters.formatWallClock(epochMillis, is24Hour = false, language = AppDisplayLanguage.English)
                val zh12 = LocaleFormatters.formatWallClock(epochMillis, is24Hour = false, language = AppDisplayLanguage.SimplifiedChinese)
                assertEquals("2:35 PM", en12)
                assertNotEquals(en12, zh12)
            }
        }
    }

    @Test
    fun dateTimeAndWallClockRespectRuntimeTimezoneChangesIncludingDateRollover() {
        // 2026-07-12T22:35:00Z -> UTC: Jul 12 22:35 / 10:35 PM; Asia/Tokyo (UTC+9): Jul 13 07:35 / 7:35 AM
        val instant = Instant.parse("2026-07-12T22:35:00Z")
        val epochMillis = instant.toEpochMilliseconds()

        var utcDate = ""
        var utc24 = ""
        var utc12 = ""
        withDefaultTimeZone("UTC") {
            utcDate = assertNotNull(LocaleFormatters.formatDateTime(instant, AppDisplayLanguage.English))
            utc24 = LocaleFormatters.formatWallClock(epochMillis, is24Hour = true, language = AppDisplayLanguage.English)
            utc12 = LocaleFormatters.formatWallClock(epochMillis, is24Hour = false, language = AppDisplayLanguage.English)
        }
        assertEquals("22:35", utc24)
        assertEquals("10:35 PM", utc12)
        assertTrue(utcDate.contains("12"), "UTC date should be on the 12th, got: $utcDate")

        var tokyoDate = ""
        var tokyo24 = ""
        var tokyo12 = ""
        withDefaultTimeZone("Asia/Tokyo") {
            tokyoDate = assertNotNull(LocaleFormatters.formatDateTime(instant, AppDisplayLanguage.English))
            tokyo24 = LocaleFormatters.formatWallClock(epochMillis, is24Hour = true, language = AppDisplayLanguage.English)
            tokyo12 = LocaleFormatters.formatWallClock(epochMillis, is24Hour = false, language = AppDisplayLanguage.English)
        }
        assertEquals("07:35", tokyo24)
        assertEquals("7:35 AM", tokyo12)
        assertTrue(tokyoDate.contains("13"), "Asia/Tokyo date should roll over to the 13th, got: $tokyoDate")
        assertNotEquals(utcDate, tokyoDate)
    }

    @Test
    fun androidFormattersAreThreadSafeUnderConcurrentAccess() {
        val instant = Instant.parse("2026-07-12T14:35:00Z")
        val epochMillis = instant.toEpochMilliseconds()
        val pool = Executors.newFixedThreadPool(8)
        try {
            withDefaultTimeZone("UTC") {
                val tasks = (0 until 120).map { i ->
                    Callable {
                        val lang = when (i % 3) {
                            0 -> AppDisplayLanguage.English
                            1 -> AppDisplayLanguage.German
                            else -> AppDisplayLanguage.SimplifiedChinese
                        }
                        val dateTime = assertNotNull(LocaleFormatters.formatDateTime(instant, lang))
                        assertTrue(dateTime.isNotBlank())
                        assertEquals("14:35", LocaleFormatters.formatWallClock(epochMillis, is24Hour = true, language = lang))
                        val dec = LocaleFormatters.formatDecimal(12.34, 2, language = lang)
                        val expectedDec = if (lang == AppDisplayLanguage.German) "12,34" else "12.34"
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
}
