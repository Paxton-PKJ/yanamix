package me.paxton.yanamix.appshell

import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.graphics.Color
import me.paxton.yanamix.appshell.theme.rememberResolvedColorScheme
import me.paxton.yanamix.data.settings.SettingsRepository
import me.paxton.yanamix.domain.settings.ThemeMode
import me.paxton.yanamix.platform.api.PlatformServices
import me.paxton.yanamix.ui.foundation.theme.YanamixTheme
import me.paxton.yanamix.ui.foundation.theme.resolveIsDarkTheme
import me.paxton.yanamix.ui.foundation.theme.seedColor
import org.koin.compose.koinInject

internal data class AppGlobalTheme(
    val themeMode: ThemeMode,
    val systemInDark: Boolean,
    val seed: Color,
    val amoledBlack: Boolean,
    val systemAccentArgb: Long?,
    val colorScheme: ColorScheme,
) {
    val isDark: Boolean
        get() = resolveIsDarkTheme(mode = themeMode, systemInDark = systemInDark)
}

// 全局主题解析：收集 SettingsRepository 主题偏好流与 SystemAppearanceProvider 系统深浅 / 强调色，
// 经 resolveColorScheme 纯函数派生全局 ColorScheme 传入薄壳 YanamixTheme。见 ADR-0031 §2.4。
@Composable
internal fun ResolvedYanamixTheme(
    onDarkThemeChanged: (Boolean) -> Unit = {},
    content: @Composable (AppGlobalTheme) -> Unit,
) {
    val settingsRepository = koinInject<SettingsRepository>()
    val platformServices = koinInject<PlatformServices>()
    val appearance = platformServices.systemAppearanceProvider

    val themeMode by settingsRepository.themeMode.collectAsState()
    val dynamicColorEnabled by settingsRepository.dynamicColorEnabled.collectAsState()
    val selectedPalette by settingsRepository.selectedPalette.collectAsState()
    val amoledBlack by settingsRepository.amoledBlack.collectAsState()
    val systemInDark by appearance.isSystemInDarkTheme.collectAsState()
    val systemAccentArgb by appearance.systemAccentColorArgb.collectAsState()

    // Level 2 色源二选一：动态色开启且系统能读到强调色时用强调色，否则回退调色板种子色（ADR-0031 §2.6）。
    val seed: Color = if (dynamicColorEnabled && systemAccentArgb != null) {
        Color(systemAccentArgb!!)
    } else {
        selectedPalette.seedColor
    }

    val colorScheme = rememberResolvedColorScheme(
        mode = themeMode,
        systemInDark = systemInDark,
        seed = seed,
        amoled = amoledBlack,
    )

    val globalTheme = AppGlobalTheme(themeMode, systemInDark, seed, amoledBlack, systemAccentArgb, colorScheme)
    val latestOnDarkThemeChanged = rememberUpdatedState(onDarkThemeChanged)
    LaunchedEffect(globalTheme.isDark) {
        latestOnDarkThemeChanged.value(globalTheme.isDark)
    }
    YanamixTheme(colorScheme = colorScheme) { content(globalTheme) }
}
