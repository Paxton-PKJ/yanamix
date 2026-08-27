package me.paxton.yanamix.appshell.navigation

import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.ui.LocalNavAnimatedContentScope
import androidx.navigation3.ui.NavDisplay
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import me.paxton.yanamix.ui.foundation.transition.PageTransitionRegistry
import me.paxton.yanamix.ui.foundation.transition.Register

/**
 * 栈内页面过渡（`NavDisplay` push/pop 横向滑动）能否被壳层感知的集成测试。
 *
 * 为什么必须测：壳层拿不到 `NavDisplay` 内部那个 `AnimatedContent` 的 `Transition`，只能在每个条目内容里
 * 读 Nav3 提供的 `LocalNavAnimatedContentScope.transition`（见 `App.kt` 的 `entryProvider` 包装）。若该
 * `Transition` 并不按预期在滑动期间报 running，整窗毛玻璃背景的「过渡结束后再换图」就会**静默失效**——
 * 不报错、也看不出来。本测试把这条假设钉住，同时守住后续 Nav3 版本升级。
 */
@OptIn(ExperimentalTestApi::class)
class NavEntryPageTransitionSignalDesktopTest {

    @Test
    fun stackPushReportsRunningWhileTheSlideIsInFlight() = runComposeUiTest {
        val registry = PageTransitionRegistry()
        val backStack = mutableStateListOf("root")

        mainClock.autoAdvance = false
        setContent {
            Box(Modifier.fillMaxSize()) {
                NavDisplay(
                    backStack = backStack,
                    onBack = { backStack.removeLastOrNull() },
                    // 与 App.kt 的条目包装同构：条目内容就地登记自身 enter/exit 过渡状态。
                    entryProvider = { key ->
                        NavEntry(key) { routeKey ->
                            val entryTransition = LocalNavAnimatedContentScope.current.transition
                            registry.Register(
                                entryTransition.isRunning ||
                                    entryTransition.currentState != entryTransition.targetState,
                            )
                            Text(routeKey)
                        }
                    },
                    // 与 App.kt 的栈内过渡同构（横向滑动）。
                    transitionSpec = {
                        slideInHorizontally(initialOffsetX = { it }) togetherWith
                            slideOutHorizontally(targetOffsetX = { -it })
                    },
                    popTransitionSpec = {
                        slideInHorizontally(initialOffsetX = { -it }) togetherWith
                            slideOutHorizontally(targetOffsetX = { it })
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }

        mainClock.advanceTimeBy(2_000)
        waitForIdle()
        assertFalse(registry.running, "栈稳定时不应有过渡在跑")

        backStack.add("child")
        waitForIdle()
        // 让动画真正起步（首帧注册子动画）后立即取样：此刻滑动尚未结束。
        mainClock.advanceTimeByFrame()
        waitForIdle()
        mainClock.advanceTimeByFrame()
        waitForIdle()
        assertTrue(registry.running, "push 滑动进行中必须报 running，否则背景换图的推迟会静默失效")

        mainClock.advanceTimeBy(2_000)
        waitForIdle()
        assertFalse(registry.running, "滑动结束后必须回到 idle，否则背景再也不会换图")
    }

    @Test
    fun stackPopReturnsToIdleAfterTheSlideCompletes() = runComposeUiTest {
        val registry = PageTransitionRegistry()
        val backStack = mutableStateListOf("root", "child")

        mainClock.autoAdvance = false
        setContent {
            NavDisplay(
                backStack = backStack,
                onBack = { backStack.removeLastOrNull() },
                entryProvider = { key ->
                    NavEntry(key) { routeKey ->
                        val entryTransition = LocalNavAnimatedContentScope.current.transition
                        registry.Register(
                            entryTransition.isRunning ||
                                entryTransition.currentState != entryTransition.targetState,
                        )
                        Text(routeKey)
                    }
                },
                popTransitionSpec = {
                    slideInHorizontally(initialOffsetX = { -it }) togetherWith
                        slideOutHorizontally(targetOffsetX = { it })
                },
                modifier = Modifier.fillMaxSize(),
            )
        }

        mainClock.advanceTimeBy(2_000)
        waitForIdle()

        backStack.removeLastOrNull()
        waitForIdle()
        mainClock.advanceTimeByFrame()
        waitForIdle()
        mainClock.advanceTimeByFrame()
        waitForIdle()
        assertTrue(registry.running, "pop 滑动进行中必须报 running")

        // 离场条目在滑动结束时被移出组合：登记要随之注销，计数必须回到 0。
        mainClock.advanceTimeBy(2_000)
        waitForIdle()
        assertFalse(registry.running)
    }
}
