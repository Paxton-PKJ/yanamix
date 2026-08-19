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
 * 顶层标签过渡期间保持已提交主题目标，避免全色板逐帧动画与两棵 live 页面树同时运行。
 *
 * 不维护 pending 队列：transition idle 时调用方传入的 [latestTarget] 就是唯一应提交的最终目标，
 * 因而快速连续切换不会补播中间主题动画。同一 tab 下 transition 保持 idle，目标变化仍立即提交。
 */
internal class TabTransitionThemeTargetCoordinator<T>(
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
