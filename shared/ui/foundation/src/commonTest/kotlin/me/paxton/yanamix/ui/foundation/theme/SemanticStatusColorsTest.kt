package me.paxton.yanamix.ui.foundation.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import kotlin.test.Test
import kotlin.test.assertTrue
import me.paxton.yanamix.ui.foundation.component.AppSnackbarSeverity
import me.paxton.yanamix.ui.foundation.component.resolvePlayerFeedbackIconColor
import me.paxton.yanamix.ui.foundation.component.resolveSnackbarFocusRingColor
import me.paxton.yanamix.ui.foundation.component.resolveSnackbarIconColor

/**
 * Verifies WCAG 2.2 AA contrast minimums for semantic status tokens (>= 4.5:1 text on standard
 * surfaces & tinted chips, >= 3:1 icon contrast on inverseSurface) and shared scrim surfaces
 * across Light, Dark, AMOLED, and dynamically seeded schemes.
 */
class SemanticStatusColorsTest {

    private val seeds = listOf(
        Color(0xFFEF4444), // Red
        Color(0xFF22C55E), // Green
        Color(0xFFEAB308), // Yellow
        Color(0xFF6366F1), // Indigo
        Color(0xFF06B6D4), // Cyan
        Color(0xFFA855F7), // Purple
    )

    private fun allTestSchemes(): List<Pair<String, ColorScheme>> = buildList {
        add("LightColorScheme" to LightColorScheme)
        add("DarkColorScheme" to DarkColorScheme)
        add("ResolvedLight" to resolveColorScheme(ThemeMode.Light, systemInDark = false, seed = null, amoled = false))
        add("ResolvedDark" to resolveColorScheme(ThemeMode.Dark, systemInDark = true, seed = null, amoled = false))
        add("ResolvedAmoled" to resolveColorScheme(ThemeMode.Dark, systemInDark = true, seed = null, amoled = true))
        for (seed in seeds) {
            val hex = seed.value.toString(16)
            add("Seed($hex,Light)" to resolveColorScheme(ThemeMode.Light, systemInDark = false, seed = seed, amoled = false))
            add("Seed($hex,Dark)" to resolveColorScheme(ThemeMode.Dark, systemInDark = true, seed = seed, amoled = false))
            add("Seed($hex,AMOLED)" to resolveColorScheme(ThemeMode.Dark, systemInDark = true, seed = seed, amoled = true))
        }
    }

    @Test
    fun semanticStatusTokensMeetTextContrastOnStandardSurfacesAndTintedChips() {
        for ((name, scheme) in allTestSchemes()) {
            val semantic = scheme.semanticColors
            val tokens = listOf(
                "success" to semantic.success,
                "warning" to semantic.warning,
                "info" to semantic.info,
                "error" to semantic.error,
            )
            val surfaces = listOf(
                "background" to scheme.background,
                "surface" to scheme.surface,
                "surfaceContainerHigh" to scheme.surfaceContainerHigh,
            )
            for ((tokenName, fg) in tokens) {
                for ((surfaceName, bg) in surfaces) {
                    val ratio = contrastRatio(fg, bg)
                    assertTrue(
                        ratio >= MinReadableContrastRatio,
                        "$name $tokenName on $surfaceName contrast $ratio < $MinReadableContrastRatio",
                    )
                    // TintedChip composites fg @ 0.15 over the card surface.
                    val chipBg = fg.copy(alpha = 0.15f).compositeOver(bg)
                    val chipRatio = contrastRatio(fg, chipBg)
                    assertTrue(
                        chipRatio >= MinReadableContrastRatio,
                        "$name $tokenName on TintedChip($surfaceName) contrast $chipRatio < $MinReadableContrastRatio",
                    )
                }
            }
        }
    }

    @Test
    fun snackbarIconColorsAndInverseTokensMeetNonTextContrastOnInverseSurface() {
        for ((name, scheme) in allTestSchemes()) {
            val semantic = scheme.semanticColors
            val inverseTokens = listOf(
                "inverseSuccess" to semantic.inverseSuccess,
                "inverseWarning" to semantic.inverseWarning,
                "inverseInfo" to semantic.inverseInfo,
                "inverseError" to semantic.inverseError,
            )
            for ((tokenName, fg) in inverseTokens) {
                val ratio = contrastRatio(fg, scheme.inverseSurface)
                assertTrue(
                    ratio >= MinNonTextContrastRatio,
                    "$name $tokenName on inverseSurface contrast $ratio < $MinNonTextContrastRatio",
                )
            }
            for (severity in AppSnackbarSeverity.entries) {
                val iconColor = resolveSnackbarIconColor(severity, scheme)
                val ratio = contrastRatio(iconColor, scheme.inverseSurface)
                assertTrue(
                    ratio >= MinNonTextContrastRatio,
                    "$name snackbar($severity) on inverseSurface contrast $ratio < $MinNonTextContrastRatio",
                )
            }
            val focusRingColor = resolveSnackbarFocusRingColor(scheme)
            val focusRingRatio = contrastRatio(focusRingColor, scheme.inverseSurface)
            assertTrue(
                focusRingRatio >= MinNonTextContrastRatio,
                "$name snackbar focusRing on inverseSurface contrast $focusRingRatio < $MinNonTextContrastRatio",
            )
        }
    }

    @Test
    fun sharedScrimSurfacesMeetTextAndIconContrastOverPureWhiteAndBlack() {
        val worstCaseBackdrops = listOf("white" to Color.White, "black" to Color.Black)
        for ((backdropName, backdrop) in worstCaseBackdrops) {
            val hudBg = PlayerHudScrimColor.compositeOver(backdrop)
            val hudTextRatio = contrastRatio(Color.White, hudBg)
            assertTrue(
                hudTextRatio >= MinReadableContrastRatio,
                "PlayerHudScrimColor white text over $backdropName contrast $hudTextRatio < $MinReadableContrastRatio",
            )

            val cornerBg = CardCornerButtonScrimColor.compositeOver(backdrop)
            val whiteIconRatio = contrastRatio(Color.White, cornerBg)
            val favIconRatio = contrastRatio(ColorFavoriteDark, cornerBg)
            val watchedIconRatio = contrastRatio(ColorPrimary, cornerBg)
            assertTrue(
                whiteIconRatio >= MinNonTextContrastRatio,
                "CardCornerButtonScrimColor white icon over $backdropName contrast $whiteIconRatio < $MinNonTextContrastRatio",
            )
            assertTrue(
                favIconRatio >= MinNonTextContrastRatio,
                "CardCornerButtonScrimColor favorite icon over $backdropName contrast $favIconRatio < $MinNonTextContrastRatio",
            )
            assertTrue(
                watchedIconRatio >= MinNonTextContrastRatio,
                "CardCornerButtonScrimColor watched icon over $backdropName contrast $watchedIconRatio < $MinNonTextContrastRatio",
            )
        }
    }

    @Test
    fun playerFeedbackBannerIconColorsMeetNonTextContrastOverPureWhiteAndBlack() {
        val worstCaseBackdrops = listOf("white" to Color.White, "black" to Color.Black)
        for ((schemeName, scheme) in allTestSchemes()) {
            for (severity in AppSnackbarSeverity.entries) {
                val iconColor = resolvePlayerFeedbackIconColor(severity, scheme)
                for ((backdropName, backdrop) in worstCaseBackdrops) {
                    val scrimBg = PlayerHudScrimColor.compositeOver(backdrop)
                    val ratio = contrastRatio(iconColor, scrimBg)
                    assertTrue(
                        ratio >= MinNonTextContrastRatio,
                        "$schemeName PlayerFeedbackBanner($severity) over $backdropName contrast $ratio < $MinNonTextContrastRatio",
                    )
                }
            }
        }
    }
}
