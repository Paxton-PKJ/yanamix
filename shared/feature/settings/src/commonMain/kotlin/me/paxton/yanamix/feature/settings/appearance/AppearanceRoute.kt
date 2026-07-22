package me.paxton.yanamix.feature.settings.appearance

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings

@Composable
fun AppearanceRoute(
    holder: AppearanceStateHolder,
    systemAccentAvailable: Boolean,
    displayLanguage: AppDisplayLanguage = AppLanguageSettings.lockedDisplayLanguage,
) {
    val state by holder.state.collectAsState()
    val strings = remember(displayLanguage) { appearanceStrings(displayLanguage) }

    AppearanceScreen(
        state = state,
        strings = strings,
        systemAccentAvailable = systemAccentAvailable,
        onThemeModeSelected = holder::selectThemeMode,
        onPaletteSelected = holder::selectPalette,
        onDynamicColorChanged = holder::setDynamicColorEnabled,
        onAmoledChanged = holder::setAmoledBlack,
        onLibraryDynamicChanged = holder::setLibraryDynamicThemeEnabled,
        onDetailDynamicChanged = holder::setDetailDynamicThemeEnabled,
        onFrostedPageBackgroundChanged = holder::setFrostedPageBackgroundEnabled,
    )
}
