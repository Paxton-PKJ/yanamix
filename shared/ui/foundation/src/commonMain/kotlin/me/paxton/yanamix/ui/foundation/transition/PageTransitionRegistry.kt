package me.paxton.yanamix.ui.foundation.transition

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue

/**
 * 「页面过渡动画进行中」登记表（导航壳单实例）。
 *
 * 为什么需要：整窗毛玻璃背景换图是两张全窗模糊图的 crossfade，与页面过渡动画（标签淡入淡出 / 栈内横向
 * 滑动）同时跑会掉帧。故换图必须等过渡结束——而「结束」只能问真实 `Transition`，不能用 delay / 超时 /
 * 轮询推测（与顶层 tab `Transition` 的既有判定同口径）。
 *
 * 为什么是登记表而不是一个布尔参数：栈内过渡由 `NavDisplay` 内部的 `AnimatedContent` 驱动，壳层拿不到
 * 那个 `Transition`；但每个条目的内容都能读到自身的 enter/exit `Transition`。于是各处把自己「在动」的
 * 状态登记进本表，消费方只看总数。进场与离场两个条目会同时在动，故用计数而非布尔。
 *
 * 只在真正需要该状态的最内层组件里读 [running]：本类持有 Compose 状态，谁读谁重组——在壳层顶部读会让
 * 整棵导航壳在每次过渡起止各重组一次，与本类要解决的性能问题自相矛盾。
 */
class PageTransitionRegistry {
    private var activeCount by mutableIntStateOf(0)

    /** 是否有任一已登记的页面过渡动画正在进行。 */
    val running: Boolean
        get() = activeCount > 0

    internal fun enter() {
        activeCount++
    }

    internal fun leave() {
        activeCount--
    }
}

/**
 * 把调用点的「过渡是否在跑」登记进本表；随调用点的组合生命周期自动登记与注销
 * （离场条目在动画途中被移除时也不会漏掉注销）。
 */
@Composable
fun PageTransitionRegistry.Register(active: Boolean) {
    DisposableEffect(this, active) {
        if (active) enter()
        onDispose { if (active) leave() }
    }
}
