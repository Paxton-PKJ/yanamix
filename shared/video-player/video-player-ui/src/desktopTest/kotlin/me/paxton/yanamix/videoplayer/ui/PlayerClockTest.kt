package me.paxton.yanamix.videoplayer.ui

import java.util.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.time.Instant

class PlayerClockTest {

    @Test
    fun formatWallClockTimeHonors12And24HourPreferencesAndTimezoneChanges() {
        val epochMillis = Instant.parse("2026-07-12T14:35:00Z").toEpochMilliseconds()
        val previousZone = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
            val utc24 = formatWallClockTime(
                epochMillis = epochMillis,
                is24Hour = true,
                languageTag = "en",
            )
            val utc12 = formatWallClockTime(
                epochMillis = epochMillis,
                is24Hour = false,
                languageTag = "en",
            )
            assertEquals("14:35", utc24)
            assertEquals("2:35 PM", utc12)

            TimeZone.setDefault(TimeZone.getTimeZone("Asia/Tokyo"))
            val tokyo24 = formatWallClockTime(
                epochMillis = epochMillis,
                is24Hour = true,
                languageTag = "en",
            )
            assertEquals("23:35", tokyo24)
            assertNotEquals(utc24, tokyo24)
        } finally {
            TimeZone.setDefault(previousZone)
        }
    }
}
