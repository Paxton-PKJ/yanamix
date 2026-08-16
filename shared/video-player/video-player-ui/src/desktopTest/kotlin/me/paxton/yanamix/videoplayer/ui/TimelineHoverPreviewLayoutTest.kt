package me.paxton.yanamix.videoplayer.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import me.paxton.yanamix.ui.adaptive.InputProfile
import me.paxton.yanamix.ui.adaptive.LocalInputProfile
import me.paxton.yanamix.videoplayer.api.PlayerPosition

/**
 * 悬停时间提示的**真实指针**落位验证。
 *
 * 为什么必须真渲染 + 真移动鼠标：这两个缺陷（时间与进度条重叠、时间在距两端一段距离处停止跟随）
 * 纯几何单测都通不过——`centeredOffsetX` / `trackFractionAtX` 自身都是对的，错的是
 * 「用哪个宽度去 clamp」与「纵向以哪条边为基准」。这类落位缺陷只有实测布局坐标能证伪。
 *
 * 定位方式刻意不预测时间文本：文本取决于 thumb 内缩映射，预测值容易与实现的换算差一两秒而
 * 让测试因「找不到节点」假失败。改为按结构定位——时间轨道下方恒有「已播放 / 总时长」两个时钟
 * 文本，悬停时间是**唯一位于轨道之上**的时钟文本，取纵向最靠上的那个即可，顺带也验证了它在轨道上方。
 */
@OptIn(ExperimentalTestApi::class)
class TimelineHoverPreviewLayoutTest {
    private val trackWidthDp = 400f
    private val topPaddingDp = 140f

    private fun content(): @Composable () -> Unit = {
        CompositionLocalProvider(LocalInputProfile provides InputProfile.Pointer) {
            // 顶部留出足够 padding，让悬停卡片有地方向上生长（否则会被裁到根边界之外）。
            Box(Modifier.background(Color.Black).padding(top = topPaddingDp.dp)) {
                Box(Modifier.width(trackWidthDp.dp)) {
                    TimelineControlForTest(
                        position = PlayerPosition(0.seconds, 1298.seconds), // 21:38，与用户报告一致
                        cachedRanges = null,
                        contentColor = Color.White,
                    )
                }
            }
        }
    }

    @Test
    fun hoverTimeSitsAboveTheProgressBarInsteadOfOverlappingIt() = runComposeUiTest {
        setContent(content())
        hover(0.5f)

        val clocks = clockNodes()
        assertEquals(3, clocks.size, "while hovering there must be hover time + elapsed + total")

        // 悬停时间是最靠上的时钟文本；它的底边必须在轨道顶端之上（不与进度条重叠）。
        val hoverBottom = clocks.minByOrNull { it.top }!!.bottom
        val trackTop = topPaddingDp
        assertTrue(
            hoverBottom <= trackTop,
            "hover time bottom ($hoverBottom) must sit at or above the track top ($trackTop); " +
                "otherwise it visually overlaps the progress bar",
        )
    }

    @Test
    fun hoverTimeFollowsThePointerAllTheWayToBothEnds() = runComposeUiTest {
        setContent(content())

        // 回归点：曾把时间胶囊与 160dp 缩略图当成一个整体 clamp，时间在距两端约 80dp（半个卡片宽）
        // 处就不再移动——21:38 的片子表现为约 1:10 之前 / 20:30 之后时间不跟随鼠标。
        // 0.02 与 0.98 都落在那个失效区内，故这串采样能直接证伪该缺陷。
        val samples = listOf(0.02f, 0.06f, 0.10f, 0.5f, 0.90f, 0.94f, 0.98f)

        val lefts = samples.map { fraction ->
            hover(fraction)
            fraction to clockNodes().minByOrNull { it.top }!!.left
        }

        lefts.zipWithNext { (prevFraction, prevLeft), (nextFraction, nextLeft) ->
            assertTrue(
                nextLeft > prevLeft,
                "hover time must keep tracking the pointer: at $prevFraction left=$prevLeft, " +
                    "at $nextFraction left=$nextLeft — it stopped following",
            )
        }
    }

    @Test
    fun hoverTimeIsHiddenWhenThePointerLeavesTheBar() = runComposeUiTest {
        setContent(content())

        hover(0.5f)
        assertEquals(3, clockNodes().size, "hover time shows while hovering")

        // 移到进度条之外（顶部 padding 区域）。
        onRoot().performMouseInput { moveTo(Offset(trackWidthDp / 2f, 2f)) }
        waitForIdle()
        assertEquals(2, clockNodes().size, "only elapsed + total remain once the pointer leaves the bar")
    }

    /** 把指针移到轨道横向 [fraction] 处（纵向落在 thumb 中段，确保命中进度条）。 */
    private fun androidx.compose.ui.test.ComposeUiTest.hover(fraction: Float) {
        onRoot().performMouseInput { moveTo(Offset(trackWidthDp * fraction, topPaddingDp + 22f)) }
        waitForIdle()
    }

    private class Bounds(val left: Float, val top: Float, val bottom: Float)

    /** 所有形如 `m:ss` / `h:mm:ss` 的时钟文本节点及其 root 坐标（px；测试密度为 1）。 */
    private fun androidx.compose.ui.test.ComposeUiTest.clockNodes(): List<Bounds> =
        onAllNodes(matcher = isClockText).fetchSemanticsNodes().map { node ->
            Bounds(
                left = node.boundsInRoot.left,
                top = node.boundsInRoot.top,
                bottom = node.boundsInRoot.bottom,
            )
        }

    private companion object {
        private val clockPattern = Regex("""\d+:\d{2}(:\d{2})?""")

        val isClockText = SemanticsMatcher("clock text") { node ->
            node.config.getOrNull(SemanticsProperties.Text)
                ?.any { clockPattern.matches(it.text) } == true
        }
    }
}
