package me.paxton.yanamix.ui.foundation.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

// 焦点/悬停高亮容器色：当前映射到 surfaceVariant（灰色调），比卡片 surface 背景稍亮。
// 后续若新增专用主题 token，只需改这一个 getter，所有 YanamixHighlightableCard 高亮底板全局跟随。
val ColorScheme.focusHighlight: Color
    get() = surfaceVariant

private val DarkColorScheme = darkColorScheme(
    primary = ColorPrimary,
    onPrimary = ColorOnPrimary,
    primaryContainer = ColorPrimaryContainer,
    onPrimaryContainer = ColorOnPrimaryContainer,
    secondary = ColorSecondary,
    onSecondary = ColorOnSecondary,
    secondaryContainer = ColorSecondaryContainer,
    onSecondaryContainer = ColorOnSecondaryContainer,
    tertiary = ColorTertiary,
    onTertiary = ColorOnTertiary,
    tertiaryContainer = ColorTertiaryContainer,
    onTertiaryContainer = ColorOnTertiaryContainer,
    surface = ColorSurface,
    surfaceVariant = ColorSurfaceVariant,
    onSurface = ColorOnSurface,
    onSurfaceVariant = ColorOnSurfaceVariant,
    background = ColorBackground,
    onBackground = ColorOnBackground,
    error = ColorError,
    onError = ColorOnError,
    errorContainer = ColorErrorContainer,
    onErrorContainer = ColorOnErrorContainer,
    outline = ColorOutline,
    outlineVariant = ColorOutlineVariant,
)

@Composable
fun YanamixTheme(
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = DarkColorScheme,
        typography = YanamixTypography,
        content = content,
    )
}
