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
    /** 拖动毛玻璃滑块进入 / 退出预览态回调，app-shell 据此驱动真实导航壳背景层铺满整窗预览。 */
    onFrostedPreviewActiveChange: (Boolean) -> Unit = {},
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
        onFrostedContentScrimChanged = holder::setFrostedContentScrimAlpha,
        onFrostedSidebarScrimChanged = holder::setFrostedSidebarScrimAlpha,
        onFrostedBlurChanged = holder::setFrostedBackdropBlurDp,
        onFrostedPreviewActiveChange = onFrostedPreviewActiveChange,
    )
}
