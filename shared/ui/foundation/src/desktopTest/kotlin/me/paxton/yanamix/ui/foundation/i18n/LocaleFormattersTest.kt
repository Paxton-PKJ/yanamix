package me.paxton.yanamix.ui.foundation.i18n

import java.math.RoundingMode
import java.text.NumberFormat
import java.time.Instant as JavaInstant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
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

    @Test
    fun immutableFormattersAreSharedAcrossThreadsAndNumberFormattersAreThreadLocal() {
        DesktopLocaleFormatterCache.clearCurrentThreadAndSharedCaches()
        val tag = AppDisplayLanguage.German.tag

        val mainLocale1 = DesktopLocaleFormatterCache.locale(tag)
        val mainLocale2 = DesktopLocaleFormatterCache.locale(tag)
        assertSame(mainLocale1, mainLocale2)

        val mainDateTime1 = DesktopLocaleFormatterCache.dateTimeFormatter(tag)
        val mainDateTime2 = DesktopLocaleFormatterCache.dateTimeFormatter(tag)
        assertSame(mainDateTime1, mainDateTime2)

        val mainWallClock1 = DesktopLocaleFormatterCache.wallClockFormatter(tag, true)
        val mainWallClock2 = DesktopLocaleFormatterCache.wallClockFormatter(tag, true)
        assertSame(mainWallClock1, mainWallClock2)

        val mainDecimal1 = DesktopLocaleFormatterCache.decimalFormatter(tag, 2, 2, false)
        val mainDecimal2 = DesktopLocaleFormatterCache.decimalFormatter(tag, 2, 2, false)
        assertSame(mainDecimal1, mainDecimal2)

        val mainInteger1 = DesktopLocaleFormatterCache.integerFormatter(tag)
        val mainInteger2 = DesktopLocaleFormatterCache.integerFormatter(tag)
        assertSame(mainInteger1, mainInteger2)

        val mainPercent1 = DesktopLocaleFormatterCache.percentFormatter(tag, 1)
        val mainPercent2 = DesktopLocaleFormatterCache.percentFormatter(tag, 1)
        assertSame(mainPercent1, mainPercent2)

        val executor = Executors.newSingleThreadExecutor()
        try {
            val workerResult = executor.submit(Callable {
                listOf(
                    DesktopLocaleFormatterCache.locale(tag),
                    DesktopLocaleFormatterCache.dateTimeFormatter(tag),
                    DesktopLocaleFormatterCache.wallClockFormatter(tag, true),
                    DesktopLocaleFormatterCache.decimalFormatter(tag, 2, 2, false),
                    DesktopLocaleFormatterCache.integerFormatter(tag),
                    DesktopLocaleFormatterCache.percentFormatter(tag, 1),
                )
            }).get()

            assertSame(mainLocale1, workerResult[0], "Immutable Locale should be shared across threads")
            assertSame(mainDateTime1, workerResult[1], "Immutable DateTimeFormatter should be shared across threads")
            assertSame(mainWallClock1, workerResult[2], "Immutable wall-clock DateTimeFormatter should be shared across threads")
            assertNotSame(mainDecimal1, workerResult[3], "Mutable decimal NumberFormat must be thread-local")
            assertNotSame(mainInteger1, workerResult[4], "Mutable integer NumberFormat must be thread-local")
            assertNotSame(mainPercent1, workerResult[5], "Mutable percent NumberFormat must be thread-local")
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun cachesEnforceFixedUpperBoundAndEvictOldestEntriesOnArbitraryTags() {
        DesktopLocaleFormatterCache.clearCurrentThreadAndSharedCaches()
        val epochMillis = Instant.parse("2026-07-12T14:35:00Z").toEpochMilliseconds()
        val totalTags = DESKTOP_FORMATTER_CACHE_MAX_ENTRIES + 36

        withDefaultTimeZone("UTC") {
            val firstTag = "en-x-t0"
            DesktopLocaleFormatterCache.locale(firstTag)
            val firstDateTime = DesktopLocaleFormatterCache.dateTimeFormatter(firstTag)
            val firstWallClock = DesktopLocaleFormatterCache.wallClockFormatter(firstTag, true)
            val firstDecimal = DesktopLocaleFormatterCache.decimalFormatter(firstTag, 1, 1, false)
            val firstInteger = DesktopLocaleFormatterCache.integerFormatter(firstTag)
            val firstPercent = DesktopLocaleFormatterCache.percentFormatter(firstTag, 0)

            for (i in 0 until totalTags) {
                val tag = "en-x-t$i"
                assertEquals("14:35", LocaleFormatters.formatWallClockForTag(epochMillis, is24Hour = true, languageTag = tag))
                assertNotNull(platformFormatDateTime(epochMillis, tag))
                assertEquals("8.7", platformFormatDecimal(8.7, 1, 1, false, tag))
                assertEquals("1,234", platformFormatInteger(1234L, tag))
                assertEquals("85%", platformFormatPercent(0.85, 0, tag))
            }

            assertEquals(DESKTOP_FORMATTER_CACHE_MAX_ENTRIES, DesktopLocaleFormatterCache.localeCacheSize())
            assertEquals(DESKTOP_FORMATTER_CACHE_MAX_ENTRIES, DesktopLocaleFormatterCache.dateTimeFormatterCacheSize())
            assertEquals(DESKTOP_FORMATTER_CACHE_MAX_ENTRIES, DesktopLocaleFormatterCache.wallClockFormatterCacheSize())
            assertEquals(DESKTOP_FORMATTER_CACHE_MAX_ENTRIES, DesktopLocaleFormatterCache.currentThreadDecimalCacheSize())
            assertEquals(DESKTOP_FORMATTER_CACHE_MAX_ENTRIES, DesktopLocaleFormatterCache.currentThreadIntegerCacheSize())
            assertEquals(DESKTOP_FORMATTER_CACHE_MAX_ENTRIES, DesktopLocaleFormatterCache.currentThreadPercentCacheSize())

            val lastTag = "en-x-t${totalTags - 1}"
            assertTrue(DesktopLocaleFormatterCache.containsLocale(lastTag))
            assertFalse(DesktopLocaleFormatterCache.containsLocale(firstTag))
            val lastFormatterBefore = DesktopLocaleFormatterCache.dateTimeFormatter(lastTag)
            val lastFormatterAfter = DesktopLocaleFormatterCache.dateTimeFormatter(lastTag)
            assertSame(lastFormatterBefore, lastFormatterAfter)

            assertNotSame(firstDateTime, DesktopLocaleFormatterCache.dateTimeFormatter(firstTag))
            assertNotSame(firstWallClock, DesktopLocaleFormatterCache.wallClockFormatter(firstTag, true))
            assertNotSame(firstDecimal, DesktopLocaleFormatterCache.decimalFormatter(firstTag, 1, 1, false))
            assertNotSame(firstInteger, DesktopLocaleFormatterCache.integerFormatter(firstTag))
            assertNotSame(firstPercent, DesktopLocaleFormatterCache.percentFormatter(firstTag, 0))

            assertEquals("14:35", LocaleFormatters.formatWallClockForTag(epochMillis, is24Hour = true, languageTag = firstTag))
        }
    }

    @Test
    fun cachedFormattersMatchFreshOutputAcrossTimezoneRolloversAndLanguages() {
        DesktopLocaleFormatterCache.clearCurrentThreadAndSharedCaches()
        val instants = listOf(
            Instant.parse("2026-07-12T22:35:00Z"),
            Instant.parse("2026-07-13T01:15:00Z"),
        )
        val zones = listOf("UTC", "Asia/Tokyo", "America/New_York", "UTC")

        for (zoneId in zones) {
            withDefaultTimeZone(zoneId) {
                for (language in AppDisplayLanguage.entries) {
                    val freshLocale = Locale.forLanguageTag(language.tag)
                    for (instant in instants) {
                        val epochMillis = instant.toEpochMilliseconds()
                        val zoned = JavaInstant.ofEpochMilli(epochMillis).atZone(ZoneId.systemDefault())

                        val expectedDateTime = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
                            .withLocale(freshLocale)
                            .format(zoned)
                        assertEquals(expectedDateTime, LocaleFormatters.formatDateTime(instant, language))

                        val expected24 = DateTimeFormatter.ofPattern("HH:mm", freshLocale).format(zoned)
                        assertEquals(expected24, LocaleFormatters.formatWallClock(epochMillis, is24Hour = true, language = language))

                        val expected12 = DateTimeFormatter.ofPattern("h:mm a", freshLocale).format(zoned)
                        assertEquals(expected12, LocaleFormatters.formatWallClock(epochMillis, is24Hour = false, language = language))

                        val expectedDefault = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)
                            .withLocale(freshLocale)
                            .format(zoned)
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
                    println("[BENCH-DESKTOP] $label ($iterations calls): ${"%.2f".format(Locale.ROOT, elapsedMs)} ms (sample=$sample)")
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
                println("[BENCH-DESKTOP] TOTAL (6 x $iterations calls): ${"%.2f".format(Locale.ROOT, totalMs)} ms")
            }
        }
    }
}
