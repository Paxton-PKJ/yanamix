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
    /** 退出预览信号（计数器）：app-shell 在预览态收到返回 / Esc 时自增，本页据此退出预览（清拖动 + 清焦点）。 */
    exitPreviewSignal: Int = 0,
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
        onFrostedContentScrimChanged = holder::previewFrostedContentScrimAlpha,
        onFrostedSidebarScrimChanged = holder::previewFrostedSidebarScrimAlpha,
        onFrostedBlurChanged = holder::previewFrostedBackdropBlurDp,
        onFrostedInteractionFinished = holder::commitFrostedPreviews,
        onFrostedPreviewActiveChange = onFrostedPreviewActiveChange,
        exitPreviewSignal = exitPreviewSignal,
    )
}
