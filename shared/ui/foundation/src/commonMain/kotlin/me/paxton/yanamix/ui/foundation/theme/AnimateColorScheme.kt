package me.paxton.yanamix.ui.foundation.theme

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.TweenSpec
import androidx.compose.animation.core.tween
import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color

/**
 * 场景动态主题（ADR-0031 §4.3 P-T8/P-T6）整张色板过渡的默认时长（毫秒）。
 *
 * 与图片 crossfade（`ImageTransitionSpec.crossfadeMillis` = 300ms）解耦：用户要求「减缓全局主题色切换时的
 * 过渡速度」，故上调至 480ms。图片淡入与整张色板过渡属两种不同的视觉节奏，不再强制对齐同一常量；
 * 纯 UI 呈现参数、非新增硬编码超时或功能限制。
 */
const val SceneThemeTransitionMillis: Int = 480

/**
 * 对一整张 [ColorScheme] 的全部颜色字段做缓动过渡（ADR-0031 §4.3 P-T8 媒体库动态主题）。
 *
 * 翻页 / 换封面切到新种子色后，新生成的 ColorScheme 与当前各颜色字段之间逐字段用 [SceneThemeTransitionMillis]
 * 缓动插值，使整张色板平滑平移到新色。默认时长已与图片 crossfade 解耦（见 [SceneThemeTransitionMillis]）。
 *
 * 对全部颜色字段插值而非仅 primary/secondary：MaterialKolor 的 tonal 色板各色同源派生，全字段插值
 * 才能整体平移、避免「新 primary 配旧 background / 新 primary 配旧 surfaceContainer」的撕裂
 * （M3 1.11 色板含 surfaceDim、surfaceContainer 系列、Fixed 系列等扩展字段，漏插会在过渡中段出现跳变）。
 *
 * 实现为对每个颜色字段单独 [animateColorAsState] 后用 [ColorScheme.copy] 合成。状态对象数量与字段数
 * 一致、稳定；新增字段时在此追加对应一行即可保持全字段插值。
 *
 * @param targetScheme 目标色板（已由 resolveColorScheme 从新种子派生）。
 * @param durationMillis 过渡时长，默认 [SceneThemeTransitionMillis]。
 * @return 过渡中的当前 ColorScheme。
 */
@Composable
fun animateColorSchemeAsState(
    targetScheme: ColorScheme,
    durationMillis: Int = SceneThemeTransitionMillis,
): ColorScheme {
    val spec = tween<Color>(durationMillis)
    return targetScheme.copy(
        primary = targetScheme.primary.animate(spec),
        onPrimary = targetScheme.onPrimary.animate(spec),
        primaryContainer = targetScheme.primaryContainer.animate(spec),
        onPrimaryContainer = targetScheme.onPrimaryContainer.animate(spec),
        inversePrimary = targetScheme.inversePrimary.animate(spec),
        secondary = targetScheme.secondary.animate(spec),
        onSecondary = targetScheme.onSecondary.animate(spec),
        secondaryContainer = targetScheme.secondaryContainer.animate(spec),
        onSecondaryContainer = targetScheme.onSecondaryContainer.animate(spec),
        tertiary = targetScheme.tertiary.animate(spec),
        onTertiary = targetScheme.onTertiary.animate(spec),
        tertiaryContainer = targetScheme.tertiaryContainer.animate(spec),
        onTertiaryContainer = targetScheme.onTertiaryContainer.animate(spec),
        background = targetScheme.background.animate(spec),
        onBackground = targetScheme.onBackground.animate(spec),
        surface = targetScheme.surface.animate(spec),
        onSurface = targetScheme.onSurface.animate(spec),
        surfaceVariant = targetScheme.surfaceVariant.animate(spec),
        onSurfaceVariant = targetScheme.onSurfaceVariant.animate(spec),
        surfaceTint = targetScheme.surfaceTint.animate(spec),
        inverseSurface = targetScheme.inverseSurface.animate(spec),
        inverseOnSurface = targetScheme.inverseOnSurface.animate(spec),
        error = targetScheme.error.animate(spec),
        onError = targetScheme.onError.animate(spec),
        errorContainer = targetScheme.errorContainer.animate(spec),
        onErrorContainer = targetScheme.onErrorContainer.animate(spec),
        outline = targetScheme.outline.animate(spec),
        outlineVariant = targetScheme.outlineVariant.animate(spec),
        scrim = targetScheme.scrim.animate(spec),
        surfaceBright = targetScheme.surfaceBright.animate(spec),
        surfaceDim = targetScheme.surfaceDim.animate(spec),
        surfaceContainer = targetScheme.surfaceContainer.animate(spec),
        surfaceContainerHigh = targetScheme.surfaceContainerHigh.animate(spec),
        surfaceContainerHighest = targetScheme.surfaceContainerHighest.animate(spec),
        surfaceContainerLow = targetScheme.surfaceContainerLow.animate(spec),
        surfaceContainerLowest = targetScheme.surfaceContainerLowest.animate(spec),
        primaryFixed = targetScheme.primaryFixed.animate(spec),
        primaryFixedDim = targetScheme.primaryFixedDim.animate(spec),
        onPrimaryFixed = targetScheme.onPrimaryFixed.animate(spec),
        onPrimaryFixedVariant = targetScheme.onPrimaryFixedVariant.animate(spec),
        secondaryFixed = targetScheme.secondaryFixed.animate(spec),
        secondaryFixedDim = targetScheme.secondaryFixedDim.animate(spec),
        onSecondaryFixed = targetScheme.onSecondaryFixed.animate(spec),
        onSecondaryFixedVariant = targetScheme.onSecondaryFixedVariant.animate(spec),
        tertiaryFixed = targetScheme.tertiaryFixed.animate(spec),
        tertiaryFixedDim = targetScheme.tertiaryFixedDim.animate(spec),
        onTertiaryFixed = targetScheme.onTertiaryFixed.animate(spec),
        onTertiaryFixedVariant = targetScheme.onTertiaryFixedVariant.animate(spec),
    )
}

@Composable
private fun Color.animate(spec: TweenSpec<Color>): Color {
    val state by animateColorAsState(targetValue = this, animationSpec = spec, label = "schemeColor")
    return state
}
