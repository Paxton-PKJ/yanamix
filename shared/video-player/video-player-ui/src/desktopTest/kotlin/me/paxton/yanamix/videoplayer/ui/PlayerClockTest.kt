package me.paxton.yanamix.videoplayer.ui

import androidx.compose.material3.Text
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.runComposeUiTest
import java.util.Locale
import java.util.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

@OptIn(ExperimentalTestApi::class)
class PlayerClockTest {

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
    fun formatWallClockTimeAlwaysUses24HourHHmmAcrossLocalesAndTimezoneChanges() {
        val epochMillis = Instant.parse("2026-07-12T14:35:00Z").toEpochMilliseconds()
        val locales = listOf(Locale.US, Locale.GERMANY, Locale.SIMPLIFIED_CHINESE, Locale.FRANCE)

        for (locale in locales) {
            withLocaleAndTimeZone(locale, "UTC") {
                val utcClock = formatWallClockTime(epochMillis = epochMillis)
                assertEquals("14:35", utcClock, "UTC clock must stay HH:mm under $locale")
            }
            withLocaleAndTimeZone(locale, "Asia/Tokyo") {
                val tokyoClock = formatWallClockTime(epochMillis = epochMillis)
                assertEquals("23:35", tokyoClock, "Asia/Tokyo clock must stay HH:mm under $locale")
                assertNotEquals("14:35", tokyoClock)
            }
        }
    }

    @Test
    fun rememberSystemTimeLabelProductionEntryStaysHHmmUnder12HourAndLocalizedSystemLocales() {
        val epochMillis = Instant.parse("2026-07-12T14:35:00Z").toEpochMilliseconds()
        val locales = listOf(Locale.US, Locale.GERMANY, Locale.SIMPLIFIED_CHINESE, Locale.FRANCE)

        for (locale in locales) {
            withLocaleAndTimeZone(locale, "UTC") {
                var capturedEnabled: String? = null
                var capturedDisabled: String? = "sentinel"
                runComposeUiTest {
                    setContent {
                        capturedEnabled = rememberSystemTimeLabel(enabled = true, nowMillis = { epochMillis })
                        capturedDisabled = rememberSystemTimeLabel(enabled = false, nowMillis = { epochMillis })
                        capturedEnabled?.let { Text(it) }
                    }
                    onNodeWithText("14:35").assertExists()
                }
                assertEquals("14:35", capturedEnabled, "rememberSystemTimeLabel must stay HH:mm under $locale")
                assertNull(capturedDisabled)
            }
        }
    }

    @Test
    fun playerOverlayInfoClusterRendersLanguageNeutralClockAndDownloadRateAcrossLocales() {
        val locales = listOf(Locale.US, Locale.GERMANY, Locale.SIMPLIFIED_CHINESE, Locale.FRANCE)

        for (locale in locales) {
            withLocaleAndTimeZone(locale, "UTC") {
                runComposeUiTest {
                    setContent {
                        PlayerOverlayInfoCluster(
                            showSystemTime = true,
                            showBufferSpeed = true,
                            showBattery = true,
                            downloadRateBytesPerSec = 1536L,
                            batteryPercent = 85,
                            contentColor = Color.White,
                        )
                    }
                    onNodeWithText("1.5 KB/s").assertExists()
                    onNodeWithText("85%").assertExists()
                    val renderedTexts = onAllNodes(
                        SemanticsMatcher("hasText") { SemanticsProperties.Text in it.config },
                    ).fetchSemanticsNodes()
                        .flatMap { node -> node.config[SemanticsProperties.Text].map { it.text } }
                    val renderedClock = renderedTexts.single { it != "1.5 KB/s" && it != "85%" }
                    assertTrue(
                        renderedClock.matches(Regex("^\\d{2}:\\d{2}$")),
                        "Rendered clock in PlayerOverlayInfoCluster must match HH:mm under $locale, got: $renderedClock",
                    )
                    assertFalse(
                        renderedClock.contains("AM") ||
                            renderedClock.contains("PM") ||
                            renderedClock.contains("上午") ||
                            renderedClock.contains("下午"),
                        "Rendered clock must not use 12-hour markers under $locale, got: $renderedClock",
                    )
                }
            }
        }
    }
}
