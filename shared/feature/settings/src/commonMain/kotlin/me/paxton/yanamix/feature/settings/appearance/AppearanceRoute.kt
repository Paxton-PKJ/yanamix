package me.paxton.yanamix.feature.settings.appearance

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import me.paxton.yanamix.data.settings.SettingsRepository
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings

@Composable
fun AppearanceRoute(
    settingsRepository: SettingsRepository,
    systemAccentAvailable: Boolean,
    displayLanguage: AppDisplayLanguage = AppLanguageSettings.lockedDisplayLanguage,
) {
    val scope = rememberCoroutineScope()
    val holder = remember(settingsRepository) {
        AppearanceStateHolder(settingsRepository, scope)
    }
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
    )
}
