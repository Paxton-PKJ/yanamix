package me.paxton.yanamix.videoplayer.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.runComposeUiTest
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import me.paxton.yanamix.videoplayer.api.CachedRange
import me.paxton.yanamix.videoplayer.api.PlayerPosition

/**
 * 进度条必须以**亚像素**精度移动。
 *
 * 背景（实测确认的真实缺陷）：M3 的默认 thumb 是 Slider 布局的子组件，落位经整数像素取整——
 * 实测其重心恒为 299.5 / 300.5 / 301.5，两次采样之间的位移只可能是 0 或 1 像素。25 分钟的剧集
 * 配约 1500px 宽的进度条时，播放 1 秒 thumb 才移动约 1px，取整后就是用户看到的「每秒跳一格」。
 * 这与数据无关：位置上报实测每 13ms 一次、548 个不同取值，链路上完全平滑。
 *
 * 因此本测试固定用真实比例（25 分钟片长 / 600dp 进度条 ≈ 每秒 0.4px），逐 200ms 采样，
 * 要求相邻采样之间画面必须发生变化——只要有取整，0.4px 的位移就会被吞掉。
 */
@OptIn(ExperimentalTestApi::class)
class TimelineSubPixelMotionTest {
    private val durationMinutes = 25
    private val widthDp = 600

    private fun render(posMillis: Long): IntArray {
        var out = IntArray(0)
        runComposeUiTest {
            setContent {
                Box(Modifier.background(Color.Black).width(widthDp.dp)) {
                    TimelineControlForTest(
                        position = PlayerPosition(posMillis.milliseconds, durationMinutes.minutes),
                        cachedRanges = listOf(CachedRange(Duration.ZERO, 20.minutes)),
                        contentColor = Color.White,
                    )
                }
            }
            val image = onRoot().captureToImage()
            val buffer = IntArray(image.width * image.height)
            image.readPixels(buffer)
            out = buffer
        }
        return out
    }

    @Test
    fun theProgressBarMovesOnEverySubSecondStep() {
        val base = 750_000L
        var previous = render(base)

        // 每步 200ms ≈ 0.08px 的位移，必须靠抗锯齿体现。任何一步没有像素变化，
        // 都说明该步被取整吞掉——那正是「逐秒跳一格」的成因。
        listOf(200L, 400L, 600L, 800L, 1000L).forEach { delta ->
            val current = render(base + delta)
            val changed = previous.indices.count { previous[it] != current[it] }
            assertTrue(
                changed > 0,
                "no pixel changed between +${delta - 200}ms and +${delta}ms of playback. " +
                    "At ${durationMinutes}min / ${widthDp}dp the playhead advances well under one " +
                    "pixel per second, so integer-rounded placement freezes it and the bar appears " +
                    "to jump once per second. Draw the playhead with sub-pixel precision.",
            )
            previous = current
        }
    }

    @Test
    fun thePlayheadCentroidAdvancesFractionally() {
        // 更直接的判据：thumb 的**亚像素重心**必须能分辨出小于 1px 的位移。
        fun centroid(posMillis: Long): Double {
            val pixels = render(posMillis)
            // 由 render 的容器宽度反推每行像素数：图像宽度 = 容器宽度（密度 1）。
            val width = widthDp
            val height = pixels.size / width
            val background = 0xFF000000.toInt()
            val columnHeights = IntArray(width) { x ->
                (0 until height).count { y -> pixels[y * width + x] != background }
            }
            // thumb 列远高于轨道（44dp vs 16dp），用高度阈值筛出，再按高度加权求重心。
            val thumbColumns = columnHeights.indices.filter { columnHeights[it] >= 30 }
            require(thumbColumns.isNotEmpty()) { "playhead not found in the rendered frame" }
            val weight = thumbColumns.sumOf { columnHeights[it].toDouble() }
            return thumbColumns.sumOf { it * columnHeights[it].toDouble() } / weight
        }

        val start = centroid(750_000L)
        val end = centroid(752_000L)
        val movement = end - start

        assertTrue(
            movement > 0.0,
            "the playhead did not move at all over 2s of playback (centroid $start -> $end)",
        )
        // 2 秒播放在该比例下约移动 0.8px：若落位被取整，位移只会是 0 或 1 这样的整数。
        assertTrue(
            movement % 1.0 != 0.0,
            "the playhead moved exactly ${movement}px — an integer displacement means its position " +
                "is rounded to whole pixels, which is what makes the bar step once per second",
        )
    }
}
