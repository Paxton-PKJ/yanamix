package me.paxton.yanamix.ui.foundation.theme

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.TweenSpec
import androidx.compose.animation.core.tween
import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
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

/**
 * 场景主题色板过渡期间，两次向下游发布新 [ColorScheme] 之间的节奏：1/60 秒。
 *
 * 为什么需要这层限制：[ColorScheme] 没有 `equals`，每次发布都是新实例；`MaterialTheme` 用
 * `staticCompositionLocalOf` 下发它（material3 1.12.0-alpha03，javap 核实），新实例会让整个导航壳无法跳过重组。
 * 原实现每帧发布一次，165Hz 屏上一次 480ms 过渡最多约 79 次整树重组；2026-10-30 用户真机对照显示，
 * 关闭媒体库封面取色后卡顿明显减轻。按 60Hz 节奏发布后约 29 次，颜色分级与 60Hz 屏上看到的相同。
 *
 * 触发条件：仅在色板过渡进行中；静止时不请求帧。影响范围：只限制色板的发布频率，480ms 时长、缓动曲线、
 * 48 个字段的插值和结束时的目标色都不变；60Hz 及以下的屏幕上与逐帧发布相同。其他动画仍按屏幕刷新率运行。
 * 2026-10-30 经用户批准，依据见 docs/development/ui/theme.md「场景生命周期与动画」。要调整时改此常量。
 */
const val SceneThemePublishIntervalNanos: Long = 1_000_000_000L / 60

/**
 * 与 [animateColorSchemeAsState] 相同的全色板过渡，但最多每 [publishIntervalNanos] 向下游发布一次新色板。
 *
 * 每个颜色字段仍逐帧推进；本函数只决定这一帧返回新合成的色板，还是继续返回上次发布的同一实例。
 * 返回同一实例时 `MaterialTheme` 的 static local 值相等，下游不重组。发布的色板就是同一时刻
 * [animateColorSchemeAsState] 的结果；所有字段到达目标时总会立即发布，因此结束色与原实现一致。
 *
 * 帧节拍按「自过渡开始起第几个 1/60 秒」取整计算，而不是距上次发布的间隔：60Hz 屏的帧间隔有抖动，
 * 用间隔判定会时而隔帧才发布。
 */
@Composable
fun animateColorSchemeAsPacedState(
    targetScheme: ColorScheme,
    durationMillis: Int = SceneThemeTransitionMillis,
    publishIntervalNanos: Long = SceneThemePublishIntervalNanos,
): ColorScheme {
    val animated = animateColorSchemeAsState(targetScheme, durationMillis)
    val gate = remember(publishIntervalNanos) { ColorSchemePublishGate(publishIntervalNanos) }
    val settled = animated.sameColorsAs(targetScheme)
    if (!settled) {
        // 只在过渡进行中读帧时间；结束后协程随组合离开而取消，静止时不额外请求帧。
        // 与各颜色动画同一次组合启动，因此第一次回调就是动画的第一帧，以它为第 0 拍。
        // 写入放在帧回调内：回调与动画取值同步执行，本帧重组才能读到；挂起恢复后的代码要等下一次调度。
        LaunchedEffect(gate) {
            withFrameNanos { gate.beginTransition(it) }
            while (true) withFrameNanos { gate.frameNanos = it }
        }
    }
    val published = gate.select(animated, settled)
    SideEffect { gate.commit(published) }
    return published
}

/**
 * [animateColorSchemeAsPacedState] 的发布判定，不依赖 Compose，便于直接验证节拍。
 *
 * [frameNanos] 由过渡期间的帧回调写入；同一帧里 Recomposer 先执行帧回调再重组，所以 [select] 读到的是本帧时间。
 */
internal class ColorSchemePublishGate(private val intervalNanos: Long) {
    var frameNanos: Long = NoFrame

    private var published: ColorScheme? = null
    private var anchorNanos: Long = NoFrame
    private var publishedSlot: Long = 0

    /** 过渡的第一帧。此帧颜色仍在起点，记为第 0 拍；中途换目标不重新开始计拍。 */
    fun beginTransition(nanos: Long) {
        anchorNanos = nanos
        frameNanos = nanos
        publishedSlot = 0
    }

    fun select(animated: ColorScheme, settled: Boolean): ColorScheme {
        val last = published ?: return animated
        if (last.sameColorsAs(animated)) return last
        // 到达目标总是立即发布；还没拿到本次过渡的帧时间时也不扣下颜色。
        if (settled || anchorNanos == NoFrame) return animated
        return if (slotOf(frameNanos) != publishedSlot) animated else last
    }

    fun commit(scheme: ColorScheme) {
        if (scheme === published) return
        published = scheme
        if (anchorNanos != NoFrame) publishedSlot = slotOf(frameNanos)
    }

    private fun slotOf(nanos: Long): Long = (nanos - anchorNanos + intervalNanos / 2) / intervalNanos

    private companion object {
        const val NoFrame = Long.MIN_VALUE
    }
}

private fun ColorScheme.sameColorsAs(other: ColorScheme): Boolean =
    this === other || colorRoles() == other.colorRoles()

/** 与 [animateColorSchemeAsState] 插值的 48 个字段一一对应，新增字段时两处同步追加。 */
internal fun ColorScheme.colorRoles(): List<Color> = listOf(
    primary, onPrimary, primaryContainer, onPrimaryContainer, inversePrimary,
    secondary, onSecondary, secondaryContainer, onSecondaryContainer,
    tertiary, onTertiary, tertiaryContainer, onTertiaryContainer,
    background, onBackground, surface, onSurface, surfaceVariant, onSurfaceVariant,
    surfaceTint, inverseSurface, inverseOnSurface, error, onError, errorContainer, onErrorContainer,
    outline, outlineVariant, scrim, surfaceBright, surfaceDim, surfaceContainer,
    surfaceContainerHigh, surfaceContainerHighest, surfaceContainerLow, surfaceContainerLowest,
    primaryFixed, primaryFixedDim, onPrimaryFixed, onPrimaryFixedVariant,
    secondaryFixed, secondaryFixedDim, onSecondaryFixed, onSecondaryFixedVariant,
    tertiaryFixed, tertiaryFixedDim, onTertiaryFixed, onTertiaryFixedVariant,
)
