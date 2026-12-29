package me.paxton.yanamix.appshell.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Composable
import me.paxton.yanamix.ui.foundation.theme.YanamixTheme
import me.paxton.yanamix.ui.foundation.theme.SceneThemePublishIntervalNanos
import me.paxton.yanamix.ui.foundation.theme.animateColorSchemeAsPacedState

/**
 * Keep frame-by-frame color reads in this restartable scope. Reading the animated scheme in
 * AppShell reruns its setup, DI lookups and composition-time reads on every color frame.
 * Target coordination stays with the caller; all existing color roles and timing remain intact.
 *
 * The scheme is published at most every [SceneThemePublishIntervalNanos] (1/60 s). Frames in
 * between hand the same [ColorScheme] instance to [YanamixTheme], so the navigation shell below
 * skips recomposition; see docs/development/ui/theme.md for the approved cadence.
 */
@Composable
internal fun AnimatedSceneTheme(targetScheme: ColorScheme, content: @Composable () -> Unit) {
    YanamixTheme(colorScheme = animateColorSchemeAsPacedState(targetScheme), content = content)
}
