package me.paxton.yanamix.appshell.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import me.paxton.yanamix.ui.foundation.theme.SceneThemeTransitionMillis
import me.paxton.yanamix.ui.foundation.theme.animateColorSchemeAsState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class AnimatedSceneThemeTest {
    @Test
    fun animationFramesPreserveEveryColorWithoutRecomposingTheCaller() = runDesktopComposeUiTest {
        mainClock.autoAdvance = false
        val start = lightColorScheme()
        val end = darkColorScheme()
        val target = mutableStateOf(start)
        var parentCommits = 0
        var themedCommits = 0
        var delivered: List<Color> = emptyList()
        var reference: List<Color> = emptyList()
        setContent {
            SideEffect { parentCommits++ }
            AnimatedSceneTheme(target.value) {
                val roles = MaterialTheme.colorScheme.roles()
                SideEffect { themedCommits++; delivered = roles }
            }
            ReferenceAnimation(target.value) { reference = it }
        }
        waitForIdle()
        assertEquals(start.roles(), delivered)
        runOnIdle { target.value = end }
        mainClock.advanceTimeByFrame()
        waitForIdle()
        val targetCommitCount = runOnIdle { parentCommits }
        val themedBefore = runOnIdle { themedCommits }
        var referenceChanges = 0
        var deliveredChanges = 0
        var sawIntermediateColors = false
        var lastReference = runOnIdle { reference }
        var lastDelivered = runOnIdle { delivered }
        // This harness renders on a 16ms frame grid (62.5Hz); exact 165Hz pacing is covered by
        // PacedColorSchemeTest in ui/foundation. The step count spans the existing 480ms duration
        // plus two frames to settle and is not a product budget.
        repeat(SceneThemeTransitionMillis / HarnessFrameMillis + 2) {
            mainClock.advanceTimeByFrame()
            waitForIdle()
            runOnIdle {
                if (reference != lastReference) referenceChanges++
                if (delivered != lastDelivered) {
                    deliveredChanges++
                    assertEquals(reference, delivered, "A published scheme must equal the existing animation on that frame")
                }
                lastReference = reference
                lastDelivered = delivered
                sawIntermediateColors = sawIntermediateColors || (delivered != start.roles() && delivered != end.roles())
                assertEquals(targetCommitCount, parentCommits,
                    "A theme animation frame must not rerun its caller's app setup")
            }
        }
        runOnIdle {
            val themedFrames = themedCommits - themedBefore
            println("AnimatedSceneTheme: reference changed on $referenceChanges frames, themed content ran $themedFrames times")
            assertTrue(sawIntermediateColors, "The animation must remain active, not jump directly to its target")
            assertEquals(end.roles(), reference)
            assertEquals(end.roles(), delivered)
            assertEquals(targetCommitCount, parentCommits)
            assertEquals(deliveredChanges, themedFrames, "Themed content must rerun only when a new scheme is published")
            // At 62.5Hz one frame lands in an already published 1/60 s slot and is withheld; the
            // unpaced animation would publish on every color frame.
            assertTrue(themedFrames < referenceChanges,
                "Themed content ran $themedFrames times for $referenceChanges color frames; it must follow the 60Hz cadence")
        }
    }
}

private const val HarnessFrameMillis = 16

@Composable
private fun ReferenceAnimation(target: ColorScheme, onColors: (List<Color>) -> Unit) {
    val roles = animateColorSchemeAsState(target).roles()
    SideEffect { onColors(roles) }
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
