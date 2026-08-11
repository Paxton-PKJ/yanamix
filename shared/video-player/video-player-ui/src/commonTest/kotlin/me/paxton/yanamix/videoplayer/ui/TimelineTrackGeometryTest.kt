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
}
