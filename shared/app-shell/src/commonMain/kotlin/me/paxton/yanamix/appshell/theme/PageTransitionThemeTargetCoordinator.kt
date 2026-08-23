package me.paxton.yanamix.appshell.theme

import androidx.compose.ui.graphics.Color
import me.paxton.yanamix.domain.settings.ThemeMode

internal data class SceneThemeTarget(
    val themeMode: ThemeMode,
    val systemInDark: Boolean,
    val seed: Color,
    val amoledBlack: Boolean,
)

/**
 * 页面过渡期间保持已提交主题目标，避免全色板逐帧动画与两棵 live 页面树同时运行。
 *
 * 覆盖两类过渡（ADR-0033 v1.7）：顶层标签淡入淡出，以及 `NavDisplay` 栈内 push / pop 横向滑动
 * （媒体库→详情 / 媒体库→分区浏览等）。二者的过渡期都同时保留来源页与目标页两棵树，
 * 而 `animateColorSchemeAsState` 每帧生成新 `ColorScheme` 经 `MaterialTheme` 静态 CompositionLocal
 * 下发，会让两棵树逐帧整体重组——这正是归档调查测到的乘法成本主因。
 *
 * 不维护 pending 队列：transition idle 时调用方传入的 [latestTarget] 就是唯一应提交的最终目标，
 * 因而快速连续切换不会补播中间主题动画。过渡 idle 期间目标变化仍立即提交（如同一页内翻页换封面色）。
 */
internal class PageTransitionThemeTargetCoordinator<T>(
    initialTarget: T,
) {
    private var committedTarget: T = initialTarget

    fun targetFor(
        latestTarget: T,
        transitionRunning: Boolean,
    ): T {
        if (!transitionRunning) {
            committedTarget = latestTarget
        }
        return committedTarget
    }
}
