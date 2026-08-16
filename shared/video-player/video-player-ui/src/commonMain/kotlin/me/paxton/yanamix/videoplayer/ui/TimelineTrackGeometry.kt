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

/**
 * 轨道横坐标 → 归一化比例，是 thumb 落位映射的**逆运算**。
 *
 * thumb 中心画在 `thumbWidth / 2 + fraction * (trackWidth - thumbWidth)`（见 TimelineTrack），
 * 即 M3 的「两端各内缩半个 thumb」模型。悬停取位置必须走同一套映射的逆运算，否则鼠标指着的
 * 像素与算出的时间会有最多半个 thumb 的偏移——进度条越窄、片长越长，偏差越明显。
 *
 * 轨道宽度不足一个 thumb（尚未布局 / 极端窄）时无可用映射区间，返回 0 而不是除零。
 * 结果 clamp 到 [0,1]：指针可能落在 thumb 内缩区之外（轨道两端），此时归到端点。
 */
internal fun trackFractionAtX(x: Float, trackWidth: Float, thumbWidth: Float): Float {
    val usable = trackWidth - thumbWidth
    if (usable <= 0f) return 0f
    return ((x - thumbWidth / 2f) / usable).coerceIn(0f, 1f)
}

/**
 * 把宽为 [elementWidth] 的悬停元素**居中**对齐到 [anchorX]，clamp 在 `[0, trackWidth]` 内，
 * 返回其左边缘的横向偏移。
 *
 * 关键：clamp 依据的是**该元素自身的宽度**，不是整张悬停卡片的宽度。曾经把时间胶囊与缩略图当成
 * 一个 160dp 宽的整体去 clamp，结果时间在距轨道两端约 80dp（半个卡片宽）处就停止跟随指针——
 * 21:38 的片子实测卡在约 1:10 / 20:30，且该位置随窗口宽度变化。时间胶囊只有几十 dp，按自身宽度
 * clamp 后可一路跟随到轨道最左 / 最右端；缩略图仍按自己的 160dp clamp，因此不会出界。
 *
 * 元素比轨道还宽时（极端窄窗口）上界会变负，退化为 0，避免 `coerceIn` 收到非法区间而抛异常。
 */
internal fun centeredOffsetX(anchorX: Float, elementWidth: Float, trackWidth: Float): Float {
    val maxOffset = (trackWidth - elementWidth).coerceAtLeast(0f)
    return (anchorX - elementWidth / 2f).coerceIn(0f, maxOffset)
}

