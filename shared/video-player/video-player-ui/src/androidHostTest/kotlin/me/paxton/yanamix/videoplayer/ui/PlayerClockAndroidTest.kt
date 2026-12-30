package me.paxton.yanamix.videoplayer.ui

import java.util.Locale
import java.util.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.time.Instant

class PlayerClockAndroidTest {

    private fun withLocaleAndTimeZone(locale: Locale, zoneId: String, block: () -> Unit) {
        val previousLocale = Locale.getDefault()
        val previousZone = TimeZone.getDefault()
        Locale.setDefault(locale)
        TimeZone.setDefault(TimeZone.getTimeZone(zoneId))
        try {
            block()
        } finally {
            Locale.setDefault(previousLocale)
            TimeZone.setDefault(previousZone)
        }
    }

    @Test
    fun androidFormatWallClockTimeAlwaysUses24HourHHmmAcrossLocalesAndTimeZones() {
        val epochMillis = Instant.parse("2026-07-12T14:35:00Z").toEpochMilliseconds()
        val locales = listOf(Locale.US, Locale.GERMANY, Locale.SIMPLIFIED_CHINESE, Locale.FRANCE)

        for (locale in locales) {
            withLocaleAndTimeZone(locale, "UTC") {
                val utcClock = formatWallClockTime(epochMillis = epochMillis)
                assertEquals("14:35", utcClock, "Android overlay clock must stay HH:mm under $locale")
            }
            withLocaleAndTimeZone(locale, "Asia/Tokyo") {
                val tokyoClock = formatWallClockTime(epochMillis = epochMillis)
                assertEquals("23:35", tokyoClock, "Android overlay clock must follow timezone under $locale")
                assertNotEquals("14:35", tokyoClock)
            }
        }
    }
}
