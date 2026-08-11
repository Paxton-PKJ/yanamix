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
import me.paxton.yanamix.videoplayer.api.CachedRange
import me.paxton.yanamix.videoplayer.api.PlayerPosition

/**
 * 进度条的**像素级**几何验证。
 *
 * 为什么必须真实渲染：缓冲段第一版把 Canvas 画在 Slider 之下，编译与逻辑单测全部通过，但 M3
 * Slider 的 track 不透明，缓冲段被完全遮住——用户看不到。这类「画了但被遮住 / 位置不对」的
 * 缺陷只有实测像素能证伪。自绘 track 后风险更高（间隙、圆角、分段全部自算，没有 M3 兜底），
 * 因此这里除可见性外还要守住 thumb 两侧的间隙与拖动时的实时遮盖。
 *
 * 本测试固定用：位置 30s / 总时长 100s / 已缓冲到 70s，即
 * 已播放 0–30%、缓冲段 30–70%、未缓冲 70–100%。
 */
@OptIn(ExperimentalTestApi::class)
class TimelineBufferedTrackRenderTest {
    private val widthDp = 400

    /** 缓存覆盖 0–70s；播放头在 30s，故缓存段的可见范围是 30%–70%。 */
    private val cachedTo70s = listOf(CachedRange(Duration.ZERO, 70.seconds))

    private class Frame(val pixels: IntArray, val width: Int, val height: Int) {
        fun column(fraction: Float): List<Int> {
            val x = ((width - 1) * fraction).toInt().coerceIn(0, width - 1)
            return (0 until height).map { y -> pixels[y * width + x] }
        }

        /** 该列上非背景色的像素数；用于判断某一横向位置是否画了轨道。 */
        fun paintedRows(fraction: Float): Int =
            column(fraction).count { it != BACKGROUND_ARGB }

        /** 指定列号上非背景色的像素数。 */
        fun paintedRowsAt(x: Int): Int {
            if (x !in 0 until width) return 0
            return (0 until height).count { y -> pixels[y * width + x] != BACKGROUND_ARGB }
        }

        /**
         * playhead（thumb）所占的列。thumb 高 44dp、轨道高 16dp，用高度阈值区分即可，
         * 不依赖任何比例硬编码——thumb 的落位按 M3 语义内缩半个 thumb 宽，硬编码比例会漂移。
         */
        fun thumbColumns(): List<Int> =
            (0 until width).filter { paintedRowsAt(it) >= 30 }
    }

    private fun render(cachedRanges: List<CachedRange>?, dragFraction: Float? = null): Frame {
        var frame: Frame? = null
        runComposeUiTest {
            setContent {
                Box(Modifier.background(Color.Black).width(widthDp.dp)) {
                    TimelineControlForTest(
                        position = PlayerPosition(position = 30.seconds, duration = 100.seconds),
                        cachedRanges = cachedRanges,
                        contentColor = Color.White,
                        dragFraction = dragFraction,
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
        val withBuffer = render(cachedTo70s)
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
        val withBuffer = render(cachedTo70s)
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
        val withBuffer = render(cachedTo70s)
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
        val withBuffer = render(cachedTo70s)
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

    @Test
    fun trackLeavesAGapOnBothSidesOfTheThumb() {
        // 本次修复的核心缺陷：M3 的 track 在 thumb 两侧留 6dp 间隙，而缓冲段是叠加在其上的自绘
        // roundRect，会直接从空隙中穿过（用户可见为灰条穿过滑块）。自绘 track 后间隙必须真实存在。
        val frame = render(cachedTo70s)

        // 不按固定比例采样：thumb 的落位按 M3 语义内缩半个 thumb 宽，硬编码比例会随该映射漂移。
        // 直接从渲染结果里找 thumb（其列高 44dp 远高于轨道 16dp），再检查它两侧是否真有空列。
        val thumb = frame.thumbColumns()
        assertTrue(thumb.isNotEmpty(), "playhead not found in the rendered frame")

        assertTrue(
            frame.paintedRowsAt(thumb.first() - 1) == 0,
            "no gap on the left side of the thumb: the track runs right up against it, " +
                "so segments would pass through the thumb gap",
        )
        assertTrue(
            frame.paintedRowsAt(thumb.last() + 1) == 0,
            "no gap on the right side of the thumb; the cached segment must be interrupted " +
                "by the same gap the M3 track uses",
        )
        // 间隙之外必须有轨道，否则上面两条会因「整条都没画」而假通过。
        assertTrue(frame.paintedRows(0.20f) > 0, "no track painted left of the gap")
        assertTrue(frame.paintedRows(0.40f) > 0, "no track painted right of the gap")
    }

    @Test
    fun draggingCoversTheCachedSegmentInRealTime() {
        // 拖动时分界跟随手指而非真实播放头：拖到缓存段中部，其左侧应实时变为已播放色。
        val idle = render(cachedTo70s)
        val dragged = render(cachedTo70s, dragFraction = 0.55f)

        assertTrue(
            columnDiff(idle, dragged, 0.45f) > 0,
            "dragging did not repaint the region between the playhead and the drag position; " +
                "the played/cached boundary must follow the finger in real time",
        )
        // 拖动位置右侧仍在缓存区内，不得随拖动消失。
        assertTrue(
            dragged.paintedRows(0.65f) > 0,
            "the cached segment ahead of the drag position disappeared; " +
                "only the part behind the drag position may be covered",
        )
    }

    @Test
    fun theGapMovesWithTheBoundaryWhileDragging() {
        // 间隙属于分界（拖动时即手指位置），不得停在真实播放头。
        val dragged = render(cachedTo70s, dragFraction = 0.55f)
        val thumb = dragged.thumbColumns()
        assertTrue(thumb.isNotEmpty(), "playhead not found while dragging")

        // 分界（及其间隙、thumb）应位于拖动位置 55% 附近，而不再是真实播放头 30%。
        val center = (thumb.first() + thumb.last()) / 2
        val expected = (dragged.width - 1) * 0.55f
        assertTrue(
            kotlin.math.abs(center - expected) < 10,
            "the playhead is at column $center but the drag position is ~${expected.toInt()}; " +
                "the boundary must follow the drag, not stay at the real playhead",
        )
        assertTrue(
            dragged.paintedRowsAt(thumb.first() - 1) == 0 && dragged.paintedRowsAt(thumb.last() + 1) == 0,
            "the gap did not move with the boundary while dragging",
        )
    }
}

/** 测试容器的背景（不透明黑）在像素缓冲中的 ARGB 值。 */
private const val BACKGROUND_ARGB: Int = 0xFF000000.toInt()
