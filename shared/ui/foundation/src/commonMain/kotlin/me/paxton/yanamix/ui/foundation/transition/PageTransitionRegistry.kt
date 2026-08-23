package me.paxton.yanamix.ui.foundation.transition

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue

/**
 * 「页面过渡动画进行中」登记表（导航壳单实例）。
 *
 * 为什么需要：页面过渡期间来源页与目标页两棵树同时存活，此时若还在跑整窗级别的逐帧动画，成本是乘法的。
 * 已知两处消费者：
 * - 整窗毛玻璃背景换图（两张全窗模糊图的 crossfade）；
 * - 场景动态主题的全色板 480ms 动画（每帧新建 `ColorScheme` 经 `MaterialTheme` 静态 CompositionLocal
 *   下发，会让两棵树逐帧整体重组——归档调查实测为主因，见 ADR-0033 v1.7）。
 * 二者都改为「等过渡结束再开始」。而「结束」只能问真实 `Transition`，不能用 delay / 超时 / 轮询推测
 * （与顶层 tab `Transition` 的既有判定同口径）。
 *
 * 为什么是登记表而不是一个布尔参数：栈内过渡由 `NavDisplay` 内部的 `AnimatedContent` 驱动，壳层拿不到
 * 那个 `Transition`；但每个条目的内容都能读到自身的 enter/exit `Transition`。于是各处把自己「在动」的
 * 状态登记进本表，消费方只看总数。进场与离场两个条目会同时在动，故用计数而非布尔。
 *
 * 读 [running] 会让读它的组合单元在过渡起止各重组一次，故**按需就近读**：
 * - 背景层在自己内部读，不上提到导航壳顶部（否则整棵壳每次过渡都多两次重组）。
 * - 主题目标门控只能在壳层顶部读——它要决定下发给整棵壳的 `ColorScheme`。这笔开销是值得的：
 *   代价是每次过渡两次重组，换掉的是约 29 帧 × 48 个颜色字段 × 两棵页面树的逐帧重组。
 *   壳层顶部本就因 `tabTransition.isRunning` 有同样的两次重组，量级未变。
 *
 * 登记经 `DisposableEffect` 生效，比读到它的那次组合**晚一帧**。消费方若要求同帧生效，须另行显式或上
 * 自己能直接拿到的 `Transition` 状态（见 `App.kt` 主题门控对 `tabTransitionRunning` 的处理）。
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
