package me.paxton.yanamix.videoplayer.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onRoot
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import me.paxton.yanamix.videoplayer.api.PlayerPosition

/**
 * 进度条缓冲段的**像素级**几何验证。
 *
 * 为什么必须真实渲染：缓冲段第一版把 Canvas 画在 Slider 之下，编译与逻辑单测全部通过，但 M3
 * Slider 的 track 不透明，缓冲段被完全遮住——用户看不到。这类「画了但被遮住 / 位置不对」的
 * 缺陷只有实测像素能证伪。
 *
 * 本测试固定用：位置 30s / 总时长 100s / 已缓冲到 70s，即
 * 已播放 0–30%、缓冲段 30–70%、未缓冲 70–100%。
 */
@OptIn(ExperimentalTestApi::class)
class TimelineBufferedTrackRenderTest {
    private val widthDp = 400

    private class Frame(val pixels: IntArray, val width: Int, val height: Int) {
        fun column(fraction: Float): List<Int> {
            val x = ((width - 1) * fraction).toInt().coerceIn(0, width - 1)
            return (0 until height).map { y -> pixels[y * width + x] }
        }
    }

    private fun render(bufferedPosition: Duration?): Frame {
        var frame: Frame? = null
        runComposeUiTest {
            setContent {
                Box(Modifier.background(Color.Black).width(widthDp.dp)) {
                    TimelineControlForTest(
                        position = PlayerPosition(position = 30.seconds, duration = 100.seconds),
                        bufferedPosition = bufferedPosition,
                        contentColor = Color.White,
                    )
                }
            }
            val image = onRoot().captureToImage()
            val buffer = IntArray(image.width * image.height)
            image.readPixels(buffer)
            frame = Frame(buffer, image.width, image.height)
        }
        return requireNotNull(frame) { "render produced no frame" }
    }

    /** 某一列上，两帧之间不同的像素数。 */
    private fun columnDiff(a: Frame, b: Frame, fraction: Float): Int {
        val ca = a.column(fraction)
        val cb = b.column(fraction)
        return ca.indices.count { ca[it] != cb[it] }
    }

    @Test
    fun bufferedTrackIsVisibleBetweenPlayheadAndBufferedEnd() {
        val withBuffer = render(70.seconds)
        val withoutBuffer = render(null)

        // 缓冲区间内（30%~70%）必须出现差异——否则缓冲段没画出来或被完全遮住。
        listOf(0.40f, 0.50f, 0.60f).forEach { fraction ->
            assertTrue(
                columnDiff(withBuffer, withoutBuffer, fraction) > 0,
                "no buffered pixels at ${(fraction * 100).toInt()}% of the timeline; " +
                    "the buffered track is missing or occluded by the slider track",
            )
        }
    }

    @Test
    fun bufferedTrackDoesNotPaintOverThePlayedSegment() {
        val withBuffer = render(70.seconds)
        val withoutBuffer = render(null)

        // 已播放区间（0%~30%）必须逐像素一致：缓冲段不得覆盖已播放段。
        listOf(0.05f, 0.15f, 0.25f).forEach { fraction ->
            assertTrue(
                columnDiff(withBuffer, withoutBuffer, fraction) == 0,
                "buffered track painted over the played segment at ${(fraction * 100).toInt()}%; " +
                    "it must start at the playhead, not at zero",
            )
        }
    }

    @Test
    fun bufferedTrackDoesNotExtendBeyondTheBufferedEnd() {
        val withBuffer = render(70.seconds)
        val withoutBuffer = render(null)

        // 未缓冲区间（>70%）必须一致：缓冲段不得越过已缓冲末端。
        listOf(0.80f, 0.90f).forEach { fraction ->
            assertTrue(
                columnDiff(withBuffer, withoutBuffer, fraction) == 0,
                "buffered track extended past the buffered end at ${(fraction * 100).toInt()}%",
            )
        }
    }

    @Test
    fun bufferedTrackMatchesTheProgressBarThicknessAndAlignment() {
        val withBuffer = render(70.seconds)
        val withoutBuffer = render(null)

        // 缓冲段占据的行 = 该列上发生变化的行号集合（即缓冲段的垂直范围与厚度）。
        val bufferedColA = withBuffer.column(0.50f)
        val bufferedColB = withoutBuffer.column(0.50f)
        val bufferedRows = bufferedColA.indices.filter { bufferedColA[it] != bufferedColB[it] }.toSet()

        assertTrue(bufferedRows.isNotEmpty(), "buffered track occupies no rows")

        // 参照物：已播放段（10%）与未缓冲段（85%）各自占据的行。三者必须完全一致——
        // 即缓冲段与进度条同粗、同垂直位置。用行号集合直接比较，不做连续区间推断。
        // 背景色直接用 ARGB 常量：Color.Black.value 是 ULong 位模式，.toInt() 截断后
        // 并不等于像素缓冲里的 0xFF000000。
        val background = BACKGROUND_ARGB
        val playedRows = withoutBuffer.column(0.10f)
            .let { col -> col.indices.filter { col[it] != background }.toSet() }
        val unbufferedRows = withoutBuffer.column(0.85f)
            .let { col -> col.indices.filter { col[it] != background }.toSet() }

        assertTrue(
            bufferedRows == playedRows,
            "buffered segment rows ${bufferedRows.sorted().first()}..${bufferedRows.sorted().last()} " +
                "(${bufferedRows.size} px) differ from the played segment " +
                "(${playedRows.size} px); the buffered segment must be exactly as thick as the " +
                "progress bar and vertically aligned with it",
        )
        assertTrue(
            bufferedRows == unbufferedRows,
            "buffered segment (${bufferedRows.size} px) differs from the un-buffered track " +
                "(${unbufferedRows.size} px)",
        )
    }
}

/** 测试容器的背景（不透明黑）在像素缓冲中的 ARGB 值。 */
private const val BACKGROUND_ARGB: Int = 0xFF000000.toInt()
