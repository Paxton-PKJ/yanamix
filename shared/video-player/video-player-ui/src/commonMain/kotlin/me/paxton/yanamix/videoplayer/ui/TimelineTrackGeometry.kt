package me.paxton.yanamix.videoplayer.ui

/**
 * 进度条轨道的分段几何。
 *
 * 轨道被表达为若干条互不重叠的「段」，每段是 [0,1] 归一化的横向区间。分段的唯一来源是两件事：
 * 播放头把轨道分成「已播放 / 未播放」，缓存区间再把「未播放」侧分成「已缓存 / 未缓存」。
 *
 * 为什么单独成文件、且不依赖 Compose：这是纯几何，需要在 commonTest 里直接断言边界情形
 * （播放头落在段内 / 段外 / 段边界、空区间、多段、极短段），像素测试无法覆盖这些组合。
 */
internal data class TrackSegment(
    val start: Float,
    val end: Float,
    /** 该段的左端是否因被打断而产生（true 用小圆角，false 用轨道端点的全圆角）。 */
    val startIsInner: Boolean,
    /** 该段的右端是否因被打断而产生。 */
    val endIsInner: Boolean,
) {
    val width: Float get() = end - start
}

/**
 * 从轨道上挖掉 thumb 两侧的间隙，返回剩余的段。
 *
 * 这是一次标准的区间差集，不是逐段特判：无论传入多少段，落在间隙内的部分一律被减掉，
 * 跨越间隙的段自然裂成两段，完全在间隙外的段原样返回。因此「多段各自切间隙」不需要任何
 * 额外分支——这是把间隙建模成减法而非建模成「对每段做处理」的直接收益。
 *
 * 被挖出的新端点标记为 inner（内侧），供绘制时选用较小的圆角，与 M3 default track 在 thumb
 * 两侧使用 TrackInsideCornerSize 的做法一致。
 *
 * @param gapStart 间隙左边界（归一化）
 * @param gapEnd 间隙右边界（归一化）
 */
internal fun List<TrackSegment>.subtractGap(gapStart: Float, gapEnd: Float): List<TrackSegment> {
    if (gapEnd <= gapStart) return this
    return flatMap { segment ->
        when {
            // 完全在间隙外：原样保留。
            segment.end <= gapStart || segment.start >= gapEnd -> listOf(segment)
            // 完全被间隙吞掉：消失。
            segment.start >= gapStart && segment.end <= gapEnd -> emptyList()
            // 间隙落在段内部：裂成左右两段，新产生的端点是内侧端。
            segment.start < gapStart && segment.end > gapEnd -> listOf(
                segment.copy(end = gapStart, endIsInner = true),
                segment.copy(start = gapEnd, startIsInner = true),
            )
            // 间隙盖住段的右半：右端内缩。
            segment.end > gapStart && segment.end <= gapEnd -> listOf(
                segment.copy(end = gapStart, endIsInner = true),
            )
            // 间隙盖住段的左半：左端内推。
            else -> listOf(segment.copy(start = gapEnd, startIsInner = true))
        }
    }.filter { it.width > 0f }
}

/**
 * 把缓存区间裁剪到播放头右侧，并转成轨道段。
 *
 * 播放头左侧一律显示为「已播放」色，不再区分那一段是否仍在缓存中（产品决定：三分法只需
 * 「已播放 > 未播放已缓存 > 未播放」）。因此落在播放头左侧的缓存部分被裁掉；跨越播放头的
 * 区间只保留右半。
 *
 * @param ranges 归一化的缓存区间，允许乱序、允许重叠（mpv 文档明确 ranges 顺序任意且可能短暂重叠）
 * @param playedFraction 播放头位置（归一化）
 */
internal fun cachedSegmentsAheadOfPlayhead(
    ranges: List<ClosedFloatingPointRange<Float>>,
    playedFraction: Float,
): List<TrackSegment> = ranges
    .mapNotNull { range ->
        val start = maxOf(range.start, playedFraction)
        val end = minOf(range.endInclusive, 1f)
        if (end > start) TrackSegment(start, end, startIsInner = true, endIsInner = true) else null
    }
    .sortedBy { it.start }
