package me.paxton.yanamix.videoplayer.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 轨道分段几何的边界验证。
 *
 * 这些组合（播放头落在段内 / 段外 / 恰在段边界、空区间、多段、跨越间隙）像素测试无法穷举，
 * 而它们正是「多段各自切间隙」是否真的不需要特判的判据：若差集实现里藏了分支错误，
 * 表现是某种排布下段丢失或端点圆角标记错误，肉眼在像素图上极难发现。
 */
class TimelineTrackGeometryTest {

    private fun seg(start: Float, end: Float, startInner: Boolean = false, endInner: Boolean = false) =
        TrackSegment(start, end, startInner, endInner)

    // ------------------------------------------------------------ subtractGap

    @Test
    fun gapInsideSegmentSplitsItInTwo() {
        val result = listOf(seg(0f, 1f)).subtractGap(0.4f, 0.6f)

        assertEquals(2, result.size, "gap inside a segment must split it into exactly two parts")
        assertEquals(0f, result[0].start)
        assertEquals(0.4f, result[0].end)
        assertEquals(0.6f, result[1].start)
        assertEquals(1f, result[1].end)
    }

    @Test
    fun splitMarksOnlyTheNewlyCreatedEndsAsInner() {
        val result = listOf(seg(0f, 1f)).subtractGap(0.4f, 0.6f)

        // 外侧端点（0 与 1）是轨道真实两端，必须保持全圆角；被间隙切出的两端才是内侧。
        assertTrue(!result[0].startIsInner, "the track's outer left end must stay a full-radius end")
        assertTrue(result[0].endIsInner, "the end created by the gap must be an inner end")
        assertTrue(result[1].startIsInner, "the start created by the gap must be an inner end")
        assertTrue(!result[1].endIsInner, "the track's outer right end must stay a full-radius end")
    }

    @Test
    fun segmentEntirelyOutsideTheGapIsUntouched() {
        val original = seg(0f, 0.3f)

        assertEquals(listOf(original), listOf(original).subtractGap(0.4f, 0.6f))
        assertEquals(listOf(original), listOf(original).subtractGap(0.0f, 0.0f))
    }

    @Test
    fun segmentEntirelySwallowedByTheGapDisappears() {
        val result = listOf(seg(0.45f, 0.55f)).subtractGap(0.4f, 0.6f)

        assertTrue(result.isEmpty(), "a segment fully covered by the gap must not be drawn at all")
    }

    @Test
    fun gapOverlappingOneSideTrimsThatSideOnly() {
        val trimmedRight = listOf(seg(0.2f, 0.5f)).subtractGap(0.4f, 0.6f).single()
        assertEquals(0.2f, trimmedRight.start)
        assertEquals(0.4f, trimmedRight.end)
        assertTrue(trimmedRight.endIsInner)

        val trimmedLeft = listOf(seg(0.5f, 0.8f)).subtractGap(0.4f, 0.6f).single()
        assertEquals(0.6f, trimmedLeft.start)
        assertEquals(0.8f, trimmedLeft.end)
        assertTrue(trimmedLeft.startIsInner)
    }

    @Test
    fun multipleSegmentsAreEachHandledWithoutSpecialCasing() {
        // 三段：一段完全在间隙左、一段跨越间隙、一段完全在间隙右。
        val result = listOf(seg(0f, 0.2f), seg(0.3f, 0.7f), seg(0.8f, 1f))
            .subtractGap(0.45f, 0.55f)

        assertEquals(4, result.size, "only the straddling segment should split; the others pass through")
        assertEquals(listOf(0f, 0.3f, 0.55f, 0.8f), result.map { it.start })
        assertEquals(listOf(0.2f, 0.45f, 0.7f, 1f), result.map { it.end })
    }

    @Test
    fun zeroWidthGapLeavesEverythingIntact() {
        val segments = listOf(seg(0f, 0.5f), seg(0.6f, 1f))

        // 播放头在轨道最左端时 gapStart==gapEnd==0，不得意外吞段。
        assertEquals(segments, segments.subtractGap(0f, 0f))
    }

    @Test
    fun emptyInputProducesEmptyOutput() {
        assertTrue(emptyList<TrackSegment>().subtractGap(0.4f, 0.6f).isEmpty())
    }

    // --------------------------------------------- cachedSegmentsAheadOfPlayhead

    @Test
    fun cachedRangeIsClippedToTheRightOfThePlayhead() {
        // 播放头左侧一律显示为「已播放」色，缓存区间跨越播放头时只保留右半。
        val result = cachedSegmentsAheadOfPlayhead(listOf(0.1f..0.8f), playedFraction = 0.4f).single()

        assertEquals(0.4f, result.start, "cached segment must not extend left of the playhead")
        assertEquals(0.8f, result.end)
    }

    @Test
    fun cachedRangeEntirelyBehindThePlayheadIsDropped() {
        val result = cachedSegmentsAheadOfPlayhead(listOf(0.1f..0.3f), playedFraction = 0.5f)

        assertTrue(result.isEmpty(), "cache behind the playhead is covered by the played colour, not drawn")
    }

    @Test
    fun cachedRangesAreSortedAndClampedToTheTrack() {
        // mpv 文档明确 seekable-ranges 顺序任意；末端可能因估算略微越过 1。
        val result = cachedSegmentsAheadOfPlayhead(
            listOf(0.7f..1.2f, 0.2f..0.4f),
            playedFraction = 0.1f,
        )

        assertEquals(listOf(0.2f, 0.7f), result.map { it.start }, "ranges must be sorted by start")
        assertEquals(1f, result.last().end, "a range beyond the end of the track must be clamped to 1")
    }

    @Test
    fun cachedSegmentsUseInnerEndsSoTheyReadAsInterruptions() {
        val result = cachedSegmentsAheadOfPlayhead(listOf(0.2f..0.5f), playedFraction = 0f).single()

        assertTrue(result.startIsInner && result.endIsInner)
    }

    // —— 悬停位置映射（trackFractionAtX）——
    // 这些断言把「指针像素 → 比例」钉成 thumb 落位映射的逆运算：thumb 中心画在
    // thumbWidth/2 + fraction * (trackWidth - thumbWidth)，若悬停另走一套映射，
    // 鼠标指着的画面与算出的时间会相差最多半个 thumb。

    @Test
    fun hoverFractionIsTheInverseOfThumbPlacement() {
        val trackWidth = 1000f
        val thumbWidth = 8f
        for (fraction in listOf(0f, 0.25f, 0.5f, 0.75f, 1f)) {
            // 正向映射与 TimelineTrack 的 boundaryPx 公式一致。
            val x = thumbWidth / 2f + fraction * (trackWidth - thumbWidth)
            assertEquals(
                fraction,
                trackFractionAtX(x, trackWidth, thumbWidth),
                absoluteTolerance = 1e-4f,
                message = "hover mapping must invert thumb placement at fraction=$fraction",
            )
        }
    }

    @Test
    fun hoverFractionClampsOutsideTheThumbInsetArea() {
        // 指针可落在两端半个 thumb 的内缩区之外；此时归到端点，不得给出负数或超过 1 的比例
        // （否则会算出负时间或超过总时长的时间）。
        assertEquals(0f, trackFractionAtX(x = 0f, trackWidth = 1000f, thumbWidth = 8f))
        assertEquals(0f, trackFractionAtX(x = -50f, trackWidth = 1000f, thumbWidth = 8f))
        assertEquals(1f, trackFractionAtX(x = 1000f, trackWidth = 1000f, thumbWidth = 8f))
        assertEquals(1f, trackFractionAtX(x = 1200f, trackWidth = 1000f, thumbWidth = 8f))
    }

    @Test
    fun hoverFractionIsZeroWhenTrackIsNarrowerThanThumb() {
        // 尚未布局（宽 0）或极端窄窗口：没有可用映射区间，返回 0 而不是除零得到 NaN / Infinity。
        assertEquals(0f, trackFractionAtX(x = 5f, trackWidth = 0f, thumbWidth = 8f))
        assertEquals(0f, trackFractionAtX(x = 5f, trackWidth = 8f, thumbWidth = 8f))
    }

    // —— 悬停元素横向落位（centeredOffsetX）——

    @Test
    fun narrowElementKeepsFollowingThePointerAllTheWayToBothEnds() {
        // 回归：曾把时间胶囊与 160dp 缩略图当成一个整体 clamp，时间在距两端半个卡片宽处就卡住
        // （21:38 的片子实测停在约 1:10 / 20:30，且随窗口宽度变化）。按自身宽度 clamp 后，
        // 窄元素必须能一路贴到两端。
        val trackWidth = 1500f
        val timeWidth = 60f

        // 最左端：元素左边缘贴 0，而不是停在 (160-60)/2 这类偏移上。
        assertEquals(0f, centeredOffsetX(anchorX = 0f, elementWidth = timeWidth, trackWidth = trackWidth))
        // 最右端：元素右边缘贴轨道右沿。
        assertEquals(
            trackWidth - timeWidth,
            centeredOffsetX(anchorX = trackWidth, elementWidth = timeWidth, trackWidth = trackWidth),
        )
        // 曾经卡住的位置（距端点 80f，即半个缩略图宽）必须仍在跟随：偏移严格随锚点变化。
        assertTrue(
            centeredOffsetX(80f, timeWidth, trackWidth) > centeredOffsetX(60f, timeWidth, trackWidth),
            "narrow element must still track the pointer near the ends",
        )
    }

    @Test
    fun elementIsCentredOnTheAnchorInTheMiddleOfTheTrack() {
        // 轨道中段不受 clamp 影响：元素中心正对锚点。
        assertEquals(500f - 80f, centeredOffsetX(anchorX = 500f, elementWidth = 160f, trackWidth = 1500f))
    }

    @Test
    fun wideElementIsClampedInsideTheTrack() {
        // 缩略图按自身宽度 clamp，两端都不出界。
        assertEquals(0f, centeredOffsetX(anchorX = 0f, elementWidth = 160f, trackWidth = 1500f))
        assertEquals(1500f - 160f, centeredOffsetX(anchorX = 1500f, elementWidth = 160f, trackWidth = 1500f))
    }

    @Test
    fun elementWiderThanTrackDegradesToZeroInsteadOfThrowing() {
        // 极端窄窗口：上界会变负，必须退化为 0，否则 coerceIn 收到非法区间会抛异常。
        assertEquals(0f, centeredOffsetX(anchorX = 50f, elementWidth = 200f, trackWidth = 100f))
    }
}
