package me.paxton.yanamix.appshell.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import me.paxton.yanamix.ui.foundation.theme.ThemeMode
import me.paxton.yanamix.ui.foundation.theme.resolveColorScheme

@Composable
internal fun rememberResolvedColorScheme(
    mode: ThemeMode,
    systemInDark: Boolean,
    seed: Color?,
    amoled: Boolean,
): ColorScheme = remember(mode, systemInDark, seed, amoled) {
    // AppShell also recomposes for interpolated animation colors. Only a changed resolver input
    // needs another tonal palette; the existing unconditional animation consumes this target.
    resolveColorScheme(mode, systemInDark, seed, amoled)
}
