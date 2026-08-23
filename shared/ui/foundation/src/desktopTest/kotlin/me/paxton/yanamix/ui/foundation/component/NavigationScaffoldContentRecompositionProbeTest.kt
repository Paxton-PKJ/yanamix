package me.paxton.yanamix.ui.foundation.component

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * 导航壳「页面内容 lambda 被重组多少次」的量化探针。
 *
 * 为什么需要：栈内页面切换掉帧的归档调查（08-19）用的是**确定性同型页面**，其结论按原文只覆盖
 * 主题/毛玻璃/fade 三条机制本身，明确声明「不替代真实媒体库和详情页」。也就是说，
 * **页面内容树在过渡期被重组多少次，从未被测过**。本测试补上这个缺口。
 *
 * 计数口径是导航壳交给页面的 `content(padding)` lambda 的调用次数。页面内容是整棵媒体库 / 详情树的
 * 根，它每被调一次，整页就有一次重组机会；若在一次 220ms 的毛玻璃淡入淡出里被调十几次，
 * 那就是每帧一次，与页面滑动叠加即掉帧。
 *
 * 阈值不设绝对毫秒数，��判「远小于帧数」这一数量级：220ms 在 60Hz 下约 13 帧、165Hz 下约 36 帧。
 */
@OptIn(ExperimentalTestApi::class)
class NavigationScaffoldContentRecompositionProbeTest {

    @Test
    fun contentIsNotRecomposedPerFrameWhileTheFrostedLayerFadesOut() = runComposeUiTest {
        var backdropUrl by mutableStateOf<String?>("https://example.invalid/backdrop.jpg")
        var contentCalls = 0

        mainClock.autoAdvance = false
        setContent {
            MaterialTheme {
                Surface(Modifier.size(width = 1280.dp, height = 800.dp)) {
                    YanamixNavigationScaffold(
                        layout = YanamixNavigationLayout.Side,
                        items = emptyList(),
                        compactItems = emptyList(),
                        onItemSelected = {},
                        showNavigation = false,
                        frostedBackdropUrl = backdropUrl,
                    ) {
                        contentCalls++
                        Box(Modifier.fillMaxSize())
                    }
                }
            }
        }

        settle()
        val callsBeforeFade = contentCalls

        // 模拟「媒体库 → 分区浏览」：目标路由不在毛玻璃场景集合内，app-shell 立刻把图源置空，
        // 导航壳随之跑 220ms 的整窗 alpha 淡出——这段时间正好压在页面滑动上。
        backdropUrl = null
        settle()

        val callsDuringFade = contentCalls - callsBeforeFade
        println("[probe] 毛玻璃淡出期间页面内容 composable 调用次数=$callsDuringFade（阈值 $MaxAcceptableContentCalls）")
        assertTrue(
            callsDuringFade <= MaxAcceptableContentCalls,
            "毛玻璃淡出期间页面内容被重组 $callsDuringFade 次；220ms 约 13（60Hz）～36（165Hz）帧，" +
                "接近帧数即为逐帧重组整页，与页面切换动画叠加会掉帧",
        )
    }

    @Test
    fun contentIsNotRecomposedPerFrameWhileTheFrostedLayerFadesIn() = runComposeUiTest {
        var backdropUrl by mutableStateOf<String?>(null)
        var contentCalls = 0

        mainClock.autoAdvance = false
        setContent {
            MaterialTheme {
                Surface(Modifier.size(width = 1280.dp, height = 800.dp)) {
                    YanamixNavigationScaffold(
                        layout = YanamixNavigationLayout.Side,
                        items = emptyList(),
                        compactItems = emptyList(),
                        onItemSelected = {},
                        showNavigation = false,
                        frostedBackdropUrl = backdropUrl,
                    ) {
                        contentCalls++
                        Box(Modifier.fillMaxSize())
                    }
                }
            }
        }

        settle()
        val callsBeforeFade = contentCalls

        // 反向：分区浏览 → 媒体库，毛玻璃淡入。
        backdropUrl = "https://example.invalid/backdrop.jpg"
        settle()

        val callsDuringFade = contentCalls - callsBeforeFade
        println("[probe] 毛玻璃淡入期间页面内容 composable 调用次数=$callsDuringFade（阈值 $MaxAcceptableContentCalls）")
        assertTrue(
            callsDuringFade <= MaxAcceptableContentCalls,
            "毛玻璃淡入期间页面内容被重组 $callsDuringFade 次；同上，接近帧数即为逐帧重组整页",
        )
    }

    /** 推进到所有动画结束（毛玻璃 alpha 220ms、背景 crossfade 480ms，留足余量）。 */
    private fun ComposeUiTest.settle() {
        mainClock.advanceTimeBy(2_000)
        waitForIdle()
    }

    private companion object {
        /**
         * 判据不是「多少毫秒」而是「是否逐帧」。220ms 最少约 13 帧（60Hz）。取 5 作上限：
         * 允许进出各若干次结构性重组，但远低于帧数——一旦逐帧就必然超过。
         */
        const val MaxAcceptableContentCalls = 5
    }
}
