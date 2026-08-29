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
 *
 * v1.8 增补「登记空档」判定。此前只看 `transitionRunning`，而栈内 push/pop 的登记经 `DisposableEffect`
 * 晚一帧生效，于是路由刚变的那一两帧里 `transitionRunning` 仍为 false。离开场景页方向的目标变化恰好
 * 落在这个空档里——`App.kt` 的 `LaunchedEffect(currentRoute) { sceneSeed = null }` 不等数据 / 图片 /
 * 取色，在路由变化那一帧末就跑完——因而被抢先提交，480ms 全色板动画完整覆盖整段滑动
 * （真机实测：大窗口「媒体库 → 分区浏览」100% 掉帧）。改为「路由变化后，登记表须先动过一次，
 * `transitionRunning` 才算权威」。不引入帧计数或超时，且不会永久冻结：即便某次路由变化没有过渡，
 * 新条目仍会组合并应用其 `Register`，[registrationEpoch] 照样自增。
 */
internal class PageTransitionThemeTargetCoordinator<T>(
    initialTarget: T,
) {
    private var committedTarget: T = initialTarget
    private var lastRoute: Any? = NoRouteYet
    private var epochAtRouteChange: Int = 0

    /**
     * @param route 当前路由。仅用于识别「刚刚发生了路由变化」，不参与目标解析。
     * @param registrationEpoch [me.paxton.yanamix.ui.foundation.transition.PageTransitionRegistry.registrationEpoch]。
     * @param transitionRunning 已知在跑的过渡（含调用方能同帧拿到的顶层标签 `Transition`）。
     */
    fun targetFor(
        latestTarget: T,
        route: Any?,
        registrationEpoch: Int,
        transitionRunning: Boolean,
    ): T {
        if (route != lastRoute) {
            lastRoute = route
            epochAtRouteChange = registrationEpoch
        }
        // 路由变化后登记表还没动过 ⇒ 条目的 Register 效应尚未跑过一轮 ⇒ transitionRunning 尚不权威。
        val registrationPending = registrationEpoch == epochAtRouteChange
        if (!transitionRunning && !registrationPending) {
            committedTarget = latestTarget
        }
        return committedTarget
    }

    private object NoRouteYet
}
