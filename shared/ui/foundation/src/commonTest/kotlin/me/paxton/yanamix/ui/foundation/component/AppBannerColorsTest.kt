package me.paxton.yanamix.ui.foundation.component

import androidx.compose.ui.graphics.Color
import kotlin.test.Test
import kotlin.test.assertTrue
import me.paxton.yanamix.ui.foundation.theme.DarkColorScheme
import me.paxton.yanamix.ui.foundation.theme.LightColorScheme
import me.paxton.yanamix.ui.foundation.theme.MinNonTextContrastRatio
import me.paxton.yanamix.ui.foundation.theme.MinReadableContrastRatio
import me.paxton.yanamix.ui.foundation.theme.ThemeMode
import me.paxton.yanamix.ui.foundation.theme.contrastRatio
import me.paxton.yanamix.ui.foundation.theme.resolveColorScheme

class AppBannerColorsTest {

    @Test
    fun bannerTextAndIconMeetWcagContrastAcrossThemesAndSeverities() {
        val schemes = listOf(
            "Light" to LightColorScheme,
            "Dark" to DarkColorScheme,
            "AMOLED" to resolveColorScheme(ThemeMode.Dark, systemInDark = true, seed = null, amoled = true),
            "SeededLight" to resolveColorScheme(ThemeMode.Light, systemInDark = false, seed = Color(0xFF4CAF50), amoled = false),
            "SeededDark" to resolveColorScheme(ThemeMode.Dark, systemInDark = true, seed = Color(0xFFFF9800), amoled = false),
            "SeededAmoled" to resolveColorScheme(ThemeMode.Dark, systemInDark = true, seed = Color(0xFFEF4444), amoled = true),
        )
        for ((schemeName, scheme) in schemes) {
            for (severity in AppBannerSeverity.entries) {
                val colors = resolveAppBannerColors(severity = severity, colorScheme = scheme)
                val textContrast = contrastRatio(colors.contentColor, colors.containerColor)
                val iconContrast = contrastRatio(colors.iconColor, colors.containerColor)
                assertTrue(
                    textContrast >= MinReadableContrastRatio,
                    "Expected >= $MinReadableContrastRatio text contrast for $schemeName/$severity, got $textContrast",
                )
                assertTrue(
                    iconContrast >= MinNonTextContrastRatio,
                    "Expected >= $MinNonTextContrastRatio icon contrast for $schemeName/$severity, got $iconContrast",
                )
            }
        }
    }
}
