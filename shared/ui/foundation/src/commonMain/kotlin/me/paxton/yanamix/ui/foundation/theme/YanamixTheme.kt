package me.paxton.yanamix.ui.foundation.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance

// 焦点/悬停高亮容器色：当前映射到 surfaceVariant（灰色调），比卡片 surface 背景稍亮。
// 后续若新增专用主题 token，只需改这一个 getter，所有仍用实心高亮底板的场景全局跟随。
val ColorScheme.focusHighlight: Color
    get() = surfaceVariant

/**
 * 卡片悬停 / 按压半透明阴影色（[YanamixHighlightableCard] 等）。
 * 浅色主题：半透明黑；深色主题：半透明白。直接切换、不做两色插值，避免闪烁。
 * 明暗判定用 background 亮度（与推荐区 Logo 明暗选择一致）。
 * 键盘 / D-pad 焦点轮廓统一改用 [focusRingColor] 与 [focusRingHaloColor]。
 */
val ColorScheme.cardHighlightShadow: Color
    get() = if (background.luminance() < 0.5f) {
        Color.White.copy(alpha = 0.16f)
    } else {
        Color.Black.copy(alpha = 0.14f)
    }

/**
 * 键盘 / D-pad 焦点环主描边色（WCAG 2.2 SC 1.4.11 / G195）。
 *
 * 取高对比主色阶 [onPrimaryContainer]（暗色主题亮主色调、浅色主题深主色调），与 [focusRingHaloColor]
 * 组成 >= 9:1 互对比的双色焦点轮廓（C40 / G209），从数学上保证在深色、浅色、动态取色、任意封面图
 * 与中间调毛玻璃背景上至少有一层描边达到 >= 3:1 的非文本对比度。
 */
val ColorScheme.focusRingColor: Color
    get() = onPrimaryContainer

/**
 * 键盘 / D-pad 焦点环外层反差描边色（halo）。
 *
 * 深色主题取 [background]、浅色主题取 [Color.White]，与 [focusRingColor] 形成 >= 9:1 的明暗反差，
 * 避免单色焦点环在动态封面图或相反极性毛玻璃背景上失焦。
 */
val ColorScheme.focusRingHaloColor: Color
    get() = if (background.luminance() < 0.5f) {
        background
    } else {
        Color.White
    }

/**
 * Theme-aware semantic status color tokens for standard surfaces and inverse surfaces (e.g. snackbars).
 * Standard tokens target >= 4.5:1 text contrast on surface/background; inverse tokens target >= 3:1
 * non-text contrast against [ColorScheme.inverseSurface].
 */
@Immutable
data class SemanticStatusColors(
    val success: Color,
    val warning: Color,
    val info: Color,
    val error: Color,
    val inverseSuccess: Color,
    val inverseWarning: Color,
    val inverseInfo: Color,
    val inverseError: Color,
)

/**
 * Resolves WCAG 2.2 AA semantic status tokens for any [ColorScheme] (Light, Dark, AMOLED, or dynamic seed).
 */
fun resolveSemanticStatusColors(colorScheme: ColorScheme): SemanticStatusColors {
    val isDarkSurface = colorScheme.background.luminance() < 0.5f
    val isDarkInverse = colorScheme.inverseSurface.luminance() < 0.5f

    val standardRefBg = colorScheme.surfaceContainerHigh
    val inverseRefBg = colorScheme.inverseSurface

    val baseSuccess = if (isDarkSurface) ColorSuccess else ColorSuccessLight
    val baseWarning = if (isDarkSurface) ColorWarning else ColorWarningLight
    val baseInfo = if (isDarkSurface) ColorInfo else ColorInfoLight
    val baseError = if (isDarkSurface) ColorError else ColorSemanticErrorLight

    val baseInverseSuccess = if (isDarkInverse) ColorSuccess else ColorSuccessLight
    val baseInverseWarning = if (isDarkInverse) ColorWarning else ColorWarningLight
    val baseInverseInfo = if (isDarkInverse) ColorInfo else ColorInfoLight
    val baseInverseError = if (isDarkInverse) ColorError else ColorSemanticErrorLight

    return SemanticStatusColors(
        success = ensureContrastOnBackground(baseSuccess, standardRefBg, MinReadableContrastRatio),
        warning = ensureContrastOnBackground(baseWarning, standardRefBg, MinReadableContrastRatio),
        info = ensureContrastOnBackground(baseInfo, standardRefBg, MinReadableContrastRatio),
        error = ensureContrastOnBackground(baseError, standardRefBg, MinReadableContrastRatio),
        inverseSuccess = ensureContrastOnBackground(baseInverseSuccess, inverseRefBg, MinNonTextContrastRatio),
        inverseWarning = ensureContrastOnBackground(baseInverseWarning, inverseRefBg, MinNonTextContrastRatio),
        inverseInfo = ensureContrastOnBackground(baseInverseInfo, inverseRefBg, MinNonTextContrastRatio),
        inverseError = ensureContrastOnBackground(baseInverseError, inverseRefBg, MinNonTextContrastRatio),
    )
}

private fun ensureContrastOnBackground(
    preferred: Color,
    background: Color,
    minRatio: Float,
): Color {
    if (contrastRatio(preferred, background) >= minRatio) return preferred
    return readableColorOnBackground(preferred, background)
}

val ColorScheme.semanticColors: SemanticStatusColors
    get() = resolveSemanticStatusColors(this)

val LocalSemanticStatusColors = staticCompositionLocalOf {
    resolveSemanticStatusColors(DarkColorScheme)
}

// v1.1: DarkColorScheme / LightColorScheme 作为基础方案，供 resolveColorScheme 消费。
// 场景覆盖（播放页强制深色、详情页/媒体库动态主题）与全局主题都由 resolveColorScheme 派生。
val DarkColorScheme: ColorScheme = darkColorScheme(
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

val LightColorScheme: ColorScheme = lightColorScheme(
    primary = ColorPrimaryLight,
    onPrimary = ColorOnPrimaryLight,
    primaryContainer = ColorPrimaryContainerLight,
    onPrimaryContainer = ColorOnPrimaryContainerLight,
    secondary = ColorSecondaryLight,
    onSecondary = ColorOnSecondaryLight,
    secondaryContainer = ColorSecondaryContainerLight,
    onSecondaryContainer = ColorOnSecondaryContainerLight,
    tertiary = ColorTertiaryLight,
    onTertiary = ColorOnTertiaryLight,
    tertiaryContainer = ColorTertiaryContainerLight,
    onTertiaryContainer = ColorOnTertiaryContainerLight,
    surface = ColorSurfaceLight,
    surfaceVariant = ColorSurfaceVariantLight,
    onSurface = ColorOnSurfaceLight,
    onSurfaceVariant = ColorOnSurfaceVariantLight,
    background = ColorBackgroundLight,
    onBackground = ColorOnBackgroundLight,
    error = ColorErrorLight,
    onError = ColorOnErrorLight,
    errorContainer = ColorErrorContainerLight,
    onErrorContainer = ColorOnErrorContainerLight,
    outline = ColorOutlineLight,
    outlineVariant = ColorOutlineVariantLight,
)

/**
 * Compose 主题薄壳。v1.1 起签名从零参数变为接收一个已解析好的 [ColorScheme]。
 * 场景覆盖（播放页强制深色、详情页封面取色、媒体库推荐图取色）通过在子树再包一层
 * [YanamixTheme] 传不同 [colorScheme] 实现，退出子树自然恢复外层主题。
 *
 * 所有主题解析（Light/Dark 选择、种子色 tonal 映射、AMOLED 派生）由调用方经
 * [resolveColorScheme] 纯函数完成后传入。见 ADR-0031 v1.1 §2.3。
 */
@Composable
fun YanamixTheme(
    colorScheme: ColorScheme = DarkColorScheme,
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(
        LocalSemanticStatusColors provides resolveSemanticStatusColors(colorScheme),
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = rememberYanamixTypography(),
            shapes = YanamixShapes,
            content = content,
        )
    }
}
