package me.paxton.yanamix.appshell.navigation

import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.ui.LocalNavAnimatedContentScope
import androidx.navigation3.ui.NavDisplay
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import me.paxton.yanamix.appshell.theme.PageTransitionThemeTargetCoordinator
import me.paxton.yanamix.ui.foundation.transition.PageTransitionRegistry
import me.paxton.yanamix.ui.foundation.transition.Register

/**
 * 栈内 push/pop 期间冻结场景主题目标的集成测试（ADR-0033 v1.7）。
 *
 * 守的是两个既有 seam 接起来之后的整体行为，而不是各自的单元语义：
 * `PageTransitionRegistry` 收集条目自身的 enter/exit `Transition`，`PageTransitionThemeTargetCoordinator`
 * 据此冻结主题目标。二者单独都已有测试，但「栈内滑动能否真的冻住主题」只有接起来才成立——
 * v1.6 正是漏了这条路径（只门控顶层标签 fade），才让媒体库→详情的滑动仍与 480ms 全色板动画重叠。
 *
 * 归档调查（08-19 四组合 + 单变量 + JFR）已证明该重叠是掉帧主因，故本测试直接钉住「滑动期不换目标」。
 */
@OptIn(ExperimentalTestApi::class)
class StackTransitionThemeFreezeDesktopTest {

    @Test
    fun sceneThemeTargetIsFrozenWhileTheStackSlideRunsAndCommitsAfterIdle() = runComposeUiTest {
        val registry = PageTransitionRegistry()
        val coordinator = PageTransitionThemeTargetCoordinator(initialTarget = InitialTarget)
        val backStack = mutableStateListOf("library")
        var latestSceneTarget by mutableStateOf(InitialTarget)
        val committedOverTime = mutableListOf<String>()

        mainClock.autoAdvance = false
        setContent {
            StackUnderTest(registry, coordinator, backStack, latestSceneTarget, committedOverTime)
        }

        settle()
        assertEquals(listOf(InitialTarget), committedOverTime)

        backStack.add("details")
        enterTransitionRunning(registry)

        // 详情页取色成功、上报新种子——正落在滑动期内。此刻不得提交，否则 480ms 全色板动画会与
        // 两棵 live 页面树重叠（v1.6 前的行为）。
        latestSceneTarget = "details-seed"
        mainClock.advanceTimeByFrame()
        waitForIdle()
        assertEquals(
            listOf(InitialTarget),
            committedOverTime,
            "栈内滑动进行中必须保持切换前的主题目标",
        )

        settle()
        assertEquals(
            listOf(InitialTarget, "details-seed"),
            committedOverTime,
            "滑动结束后才提交最新目标",
        )
    }

    @Test
    fun intermediateTargetsDuringTheSlideAreNotReplayed() = runComposeUiTest {
        val registry = PageTransitionRegistry()
        val coordinator = PageTransitionThemeTargetCoordinator(initialTarget = InitialTarget)
        val backStack = mutableStateListOf("library")
        var latestSceneTarget by mutableStateOf(InitialTarget)
        val committedOverTime = mutableListOf<String>()

        mainClock.autoAdvance = false
        setContent {
            StackUnderTest(registry, coordinator, backStack, latestSceneTarget, committedOverTime)
        }

        settle()
        backStack.add("details")
        enterTransitionRunning(registry)

        // 滑动期内种子连变（首图取色 → 更清晰的图再取色）：中间目标不得各播一次动画。
        latestSceneTarget = "details-seed-a"
        mainClock.advanceTimeByFrame()
        waitForIdle()
        latestSceneTarget = "details-seed-b"
        mainClock.advanceTimeByFrame()
        waitForIdle()

        settle()
        assertEquals(
            listOf(InitialTarget, "details-seed-b"),
            committedOverTime,
            "只提交滑动结束时的最新目标，不补播中间的 details-seed-a",
        )
    }

    @androidx.compose.runtime.Composable
    private fun StackUnderTest(
        registry: PageTransitionRegistry,
        coordinator: PageTransitionThemeTargetCoordinator<String>,
        backStack: MutableList<String>,
        latestSceneTarget: String,
        committedOverTime: MutableList<String>,
    ) {
        // 与 App.kt 同构：主题目标门控读 registry；场景目标色用字符串代表已解析的主题目标，
        // 避免把 ColorScheme 的相等性引进本测试。
        val committed = coordinator.targetFor(
            latestTarget = latestSceneTarget,
            transitionRunning = registry.running,
        )
        if (committedOverTime.lastOrNull() != committed) committedOverTime += committed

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

    /**
     * 推进到滑动真正开始并断言之。
     *
     * 登记经 `DisposableEffect` 生效，比触发它的那次组合晚一帧（见 `PageTransitionRegistry` 说明），
     * 故不能在 push 后立刻改种子——那测的是「登记尚未生效」而非「滑动期冻结」。生产上无此风险：
     * 新页要等数据 + 图片 + 取色才上报种子，早已过了首帧。这里显式断言前置条件，
     * 避免测试因帧数猜错而静默地什么都没测。
     */
    private fun ComposeUiTest.enterTransitionRunning(registry: PageTransitionRegistry) {
        waitForIdle()
        repeat(2) {
            mainClock.advanceTimeByFrame()
            waitForIdle()
        }
        assertTrue(registry.running, "前置条件不成立：滑动应已开始并完成登记")
    }

    /** 推进到所有动画结束（滑动 300ms，留足余量）。 */
    private fun ComposeUiTest.settle() {
        mainClock.advanceTimeBy(2_000)
        waitForIdle()
    }

    private companion object {
        const val InitialTarget = "library-seed"
    }
}
