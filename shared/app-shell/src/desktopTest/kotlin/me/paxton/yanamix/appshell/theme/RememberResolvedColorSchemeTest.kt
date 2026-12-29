package me.paxton.yanamix.appshell.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import me.paxton.yanamix.ui.foundation.theme.ThemeMode
import me.paxton.yanamix.ui.foundation.theme.resolveColorScheme

@OptIn(ExperimentalTestApi::class)
class RememberResolvedColorSchemeTest {
    @Test
    fun unrelatedRecompositionReusesPaletteAndEveryThemeInputInvalidatesIt() = runDesktopComposeUiTest {
        val mode = mutableStateOf(ThemeMode.Auto)
        val dark = mutableStateOf(false)
        val seed = mutableStateOf<Color?>(Color(0xFF3B82F6))
        val amoled = mutableStateOf(false)
        val animationFrame = mutableIntStateOf(0)
        lateinit var latest: ColorScheme
        var observedFrame = -1
        setContent {
            val frame = animationFrame.intValue
            val scheme = rememberResolvedColorScheme(mode.value, dark.value, seed.value, amoled.value)
            SideEffect {
                latest = scheme
                observedFrame = frame
            }
        }
        waitForIdle()
        val initial = runOnIdle { latest }
        runOnIdle { animationFrame.intValue++ }
        waitForIdle()
        runOnIdle {
            assertEquals(1, observedFrame, "The caller actually recomposed for the next animation frame")
            assertSame(initial, latest, "Identical inputs must reuse the resolved palette during animation")
        }
        val changes = listOf<() -> Unit>(
            { dark.value = true },
            { amoled.value = true },
            { mode.value = ThemeMode.Light },
            { seed.value = Color(0xFFEF4444) },
            { seed.value = null },
        )
        changes.forEach { change ->
            val previous = runOnIdle { latest }
            runOnIdle(change)
            waitForIdle()
            runOnIdle {
                assertNotSame(previous, latest, "Each changed resolver input must invalidate the palette")
                assertEquals(
                    resolveColorScheme(mode.value, dark.value, seed.value, amoled.value).roles(), latest.roles(),
                    "Memoization must retain the existing theme resolver's color roles",
                )
            }
        }
    }

    private fun ColorScheme.roles() = listOf(
        primary, onPrimary, primaryContainer, onPrimaryContainer, inversePrimary,
        secondary, onSecondary, secondaryContainer, onSecondaryContainer,
        tertiary, onTertiary, tertiaryContainer, onTertiaryContainer,
        background, onBackground, surface, onSurface, surfaceVariant, onSurfaceVariant,
        surfaceTint, inverseSurface, inverseOnSurface, error, onError, errorContainer, onErrorContainer,
        outline, outlineVariant, scrim, surfaceBright, surfaceDim, surfaceContainerLowest,
        surfaceContainerLow, surfaceContainer, surfaceContainerHigh, surfaceContainerHighest,
        primaryFixed, primaryFixedDim, onPrimaryFixed, onPrimaryFixedVariant,
        secondaryFixed, secondaryFixedDim, onSecondaryFixed, onSecondaryFixedVariant,
        tertiaryFixed, tertiaryFixedDim, onTertiaryFixed, onTertiaryFixedVariant,
    )
}
