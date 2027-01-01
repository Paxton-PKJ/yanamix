package me.paxton.yanamix.ui.foundation.i18n

import java.math.RoundingMode
import java.text.DateFormat
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertSame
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

    @Test
    fun mutableFormattersAreReusedPerThreadAndIsolatedAcrossThreadsWhileLocalesAreShared() {
        AndroidLocaleFormatterCache.clearCurrentThreadAndSharedCaches()
        val utc = TimeZone.getTimeZone("UTC")
        val tag = AppDisplayLanguage.German.tag

        val mainLocale1 = AndroidLocaleFormatterCache.locale(tag)
        val mainLocale2 = AndroidLocaleFormatterCache.locale(tag)
        assertSame(mainLocale1, mainLocale2)

        val mainDateTime1 = AndroidLocaleFormatterCache.dateTimeFormatter(tag, utc)
        val mainDateTime2 = AndroidLocaleFormatterCache.dateTimeFormatter(tag, utc)
        assertSame(mainDateTime1, mainDateTime2)

        val mainWallClock1 = AndroidLocaleFormatterCache.wallClockFormatter(tag, true, utc)
        val mainWallClock2 = AndroidLocaleFormatterCache.wallClockFormatter(tag, true, utc)
        assertSame(mainWallClock1, mainWallClock2)

        val mainDecimal1 = AndroidLocaleFormatterCache.decimalFormatter(tag, 2, 2, false)
        val mainDecimal2 = AndroidLocaleFormatterCache.decimalFormatter(tag, 2, 2, false)
        assertSame(mainDecimal1, mainDecimal2)

        val mainInteger1 = AndroidLocaleFormatterCache.integerFormatter(tag)
        val mainInteger2 = AndroidLocaleFormatterCache.integerFormatter(tag)
        assertSame(mainInteger1, mainInteger2)

        val mainPercent1 = AndroidLocaleFormatterCache.percentFormatter(tag, 1)
        val mainPercent2 = AndroidLocaleFormatterCache.percentFormatter(tag, 1)
        assertSame(mainPercent1, mainPercent2)

        val executor = Executors.newSingleThreadExecutor()
        try {
            val workerResult = executor.submit(Callable {
                listOf(
                    AndroidLocaleFormatterCache.locale(tag),
                    AndroidLocaleFormatterCache.dateTimeFormatter(tag, utc),
                    AndroidLocaleFormatterCache.wallClockFormatter(tag, true, utc),
                    AndroidLocaleFormatterCache.decimalFormatter(tag, 2, 2, false),
                    AndroidLocaleFormatterCache.integerFormatter(tag),
                    AndroidLocaleFormatterCache.percentFormatter(tag, 1),
                )
            }).get()

            assertSame(mainLocale1, workerResult[0], "Immutable Locale should be shared across threads")
            assertNotSame(mainDateTime1, workerResult[1], "Mutable DateFormat must be thread-local")
            assertNotSame(mainWallClock1, workerResult[2], "Mutable SimpleDateFormat must be thread-local")
            assertNotSame(mainDecimal1, workerResult[3], "Mutable decimal NumberFormat must be thread-local")
            assertNotSame(mainInteger1, workerResult[4], "Mutable integer NumberFormat must be thread-local")
            assertNotSame(mainPercent1, workerResult[5], "Mutable percent NumberFormat must be thread-local")
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun cachesEnforceFixedUpperBoundAndEvictOldestEntriesOnArbitraryTags() {
        AndroidLocaleFormatterCache.clearCurrentThreadAndSharedCaches()
        val epochMillis = Instant.parse("2026-07-12T14:35:00Z").toEpochMilliseconds()
        val totalTags = ANDROID_FORMATTER_CACHE_MAX_ENTRIES + 36

        withDefaultTimeZone("UTC") {
            val firstTag = "en-x-t0"
            AndroidLocaleFormatterCache.locale(firstTag)
            val firstWallClock = AndroidLocaleFormatterCache.wallClockFormatter(firstTag, true, TimeZone.getDefault())
            val firstDecimal = AndroidLocaleFormatterCache.decimalFormatter(firstTag, 1, 1, false)
            val firstInteger = AndroidLocaleFormatterCache.integerFormatter(firstTag)
            val firstPercent = AndroidLocaleFormatterCache.percentFormatter(firstTag, 0)
            val firstDateTime = AndroidLocaleFormatterCache.dateTimeFormatter(firstTag, TimeZone.getDefault())

            for (i in 0 until totalTags) {
                val tag = "en-x-t$i"
                assertEquals("14:35", LocaleFormatters.formatWallClockForTag(epochMillis, is24Hour = true, languageTag = tag))
                assertNotNull(platformFormatDateTime(epochMillis, tag))
                assertEquals("8.7", platformFormatDecimal(8.7, 1, 1, false, tag))
                assertEquals("1,234", platformFormatInteger(1234L, tag))
                assertEquals("85%", platformFormatPercent(0.85, 0, tag))
            }

            assertEquals(ANDROID_FORMATTER_CACHE_MAX_ENTRIES, AndroidLocaleFormatterCache.localeCacheSize())
            assertEquals(ANDROID_FORMATTER_CACHE_MAX_ENTRIES, AndroidLocaleFormatterCache.currentThreadDateTimeCacheSize())
            assertEquals(ANDROID_FORMATTER_CACHE_MAX_ENTRIES, AndroidLocaleFormatterCache.currentThreadWallClockCacheSize())
            assertEquals(ANDROID_FORMATTER_CACHE_MAX_ENTRIES, AndroidLocaleFormatterCache.currentThreadDecimalCacheSize())
            assertEquals(ANDROID_FORMATTER_CACHE_MAX_ENTRIES, AndroidLocaleFormatterCache.currentThreadIntegerCacheSize())
            assertEquals(ANDROID_FORMATTER_CACHE_MAX_ENTRIES, AndroidLocaleFormatterCache.currentThreadPercentCacheSize())

            val lastTag = "en-x-t${totalTags - 1}"
            assertTrue(AndroidLocaleFormatterCache.containsLocale(lastTag))
            assertFalse(AndroidLocaleFormatterCache.containsLocale(firstTag))

            assertNotSame(firstDateTime, AndroidLocaleFormatterCache.dateTimeFormatter(firstTag, TimeZone.getDefault()))
            assertNotSame(firstWallClock, AndroidLocaleFormatterCache.wallClockFormatter(firstTag, true, TimeZone.getDefault()))
            assertNotSame(firstDecimal, AndroidLocaleFormatterCache.decimalFormatter(firstTag, 1, 1, false))
            assertNotSame(firstInteger, AndroidLocaleFormatterCache.integerFormatter(firstTag))
            assertNotSame(firstPercent, AndroidLocaleFormatterCache.percentFormatter(firstTag, 0))

            assertEquals("14:35", LocaleFormatters.formatWallClockForTag(epochMillis, is24Hour = true, languageTag = firstTag))
        }
    }

    @Test
    fun cachedFormattersMatchFreshJavaTextOutputAcrossTimezonesAndLanguages() {
        AndroidLocaleFormatterCache.clearCurrentThreadAndSharedCaches()
        val instants = listOf(
            Instant.parse("2026-07-12T22:35:00Z"),
            Instant.parse("2026-07-13T01:15:00Z"),
        )
        val zones = listOf("UTC", "Asia/Tokyo", "America/New_York", "UTC")

        for (zoneId in zones) {
            withDefaultTimeZone(zoneId) {
                val tz = TimeZone.getDefault()
                for (language in AppDisplayLanguage.entries) {
                    val freshLocale = Locale.forLanguageTag(language.tag)
                    for (instant in instants) {
                        val epochMillis = instant.toEpochMilliseconds()
                        val expectedDateTime = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, freshLocale)
                            .apply { timeZone = tz }
                            .format(Date(epochMillis))
                        assertEquals(expectedDateTime, LocaleFormatters.formatDateTime(instant, language))

                        val expected24 = SimpleDateFormat("HH:mm", freshLocale)
                            .apply { timeZone = tz }
                            .format(Date(epochMillis))
                        assertEquals(expected24, LocaleFormatters.formatWallClock(epochMillis, is24Hour = true, language = language))

                        val expected12 = SimpleDateFormat("h:mm a", freshLocale)
                            .apply { timeZone = tz }
                            .format(Date(epochMillis))
                        assertEquals(expected12, LocaleFormatters.formatWallClock(epochMillis, is24Hour = false, language = language))

                        val expectedDefault = DateFormat.getTimeInstance(DateFormat.SHORT, freshLocale)
                            .apply { timeZone = tz }
                            .format(Date(epochMillis))
                        assertEquals(expectedDefault, LocaleFormatters.formatWallClock(epochMillis, is24Hour = null, language = language))
                    }

                    val expectedDecimal = NumberFormat.getNumberInstance(freshLocale).apply {
                        isGroupingUsed = false
                        minimumFractionDigits = 2
                        maximumFractionDigits = 2
                        roundingMode = RoundingMode.HALF_UP
                    }.format(1234.565)
                    assertEquals(expectedDecimal, LocaleFormatters.formatDecimal(1234.565, 2, language = language))

                    val expectedInteger = NumberFormat.getIntegerInstance(freshLocale).apply {
                        isGroupingUsed = true
                    }.format(987654L)
                    assertEquals(expectedInteger, LocaleFormatters.formatInteger(987654L, language))

                    val expectedPercent = NumberFormat.getPercentInstance(freshLocale).apply {
                        isGroupingUsed = false
                        minimumFractionDigits = 1
                        maximumFractionDigits = 1
                        roundingMode = RoundingMode.HALF_UP
                    }.format(0.8765)
                    assertEquals(expectedPercent, LocaleFormatters.formatPercent(0.8765, fractionDigits = 1, language = language))
                }
            }
        }
    }

    @Test
    fun microbenchmarkTenThousandFormattingCalls() {
        val instant = Instant.parse("2026-07-12T14:35:00Z")
        val epochMillis = instant.toEpochMilliseconds()
        val iterations = 10_000
        val warmup = 500

        withDefaultLocale(Locale.US) {
            withDefaultTimeZone("UTC") {
                repeat(warmup) {
                    LocaleFormatters.formatRating(8.7, AppDisplayLanguage.English)
                    LocaleFormatters.formatPercent(0.85, 0, AppDisplayLanguage.English)
                    LocaleFormatters.formatDecimal(12.34, 2, language = AppDisplayLanguage.English)
                    LocaleFormatters.formatInteger(123456, AppDisplayLanguage.English)
                    LocaleFormatters.formatDateTime(instant, AppDisplayLanguage.English)
                    LocaleFormatters.formatWallClock(epochMillis, is24Hour = true, language = AppDisplayLanguage.English)
                }

                fun measureMs(label: String, block: () -> String?): Double {
                    var last: String? = null
                    val startNs = System.nanoTime()
                    repeat(iterations) {
                        last = block()
                    }
                    val elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0
                    val sample = assertNotNull(last, "$label produced null")
                    assertTrue(sample.isNotBlank(), "$label produced blank output")
                    println("[BENCH-ANDROID] $label ($iterations calls): ${"%.2f".format(Locale.ROOT, elapsedMs)} ms (sample=$sample)")
                    return elapsedMs
                }

                val ratingMs = measureMs("formatRating") {
                    LocaleFormatters.formatRating(8.7, AppDisplayLanguage.English)
                }
                val percentMs = measureMs("formatPercent") {
                    LocaleFormatters.formatPercent(0.85, 0, AppDisplayLanguage.English)
                }
                val decimalMs = measureMs("formatDecimal") {
                    LocaleFormatters.formatDecimal(12.34, 2, language = AppDisplayLanguage.English)
                }
                val integerMs = measureMs("formatInteger") {
                    LocaleFormatters.formatInteger(123456, AppDisplayLanguage.English)
                }
                val dateTimeMs = measureMs("formatDateTime") {
                    LocaleFormatters.formatDateTime(instant, AppDisplayLanguage.English)
                }
                val wallClockMs = measureMs("formatWallClock") {
                    LocaleFormatters.formatWallClock(epochMillis, is24Hour = true, language = AppDisplayLanguage.English)
                }
                val totalMs = ratingMs + percentMs + decimalMs + integerMs + dateTimeMs + wallClockMs
                println("[BENCH-ANDROID] TOTAL (6 x $iterations calls): ${"%.2f".format(Locale.ROOT, totalMs)} ms")
            }
        }
    }
}
