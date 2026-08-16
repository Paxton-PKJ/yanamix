package me.paxton.yanamix.datasource.api

import kotlin.time.Duration

/**
 * 进度条悬停预览缩略图索引：某条媒体在服务端**已生成**的等距采样帧清单。
 *
 * 语义边界：这是「服务端已经存在的一组帧」的索引，不是「按需生成某一帧」的能力。
 * 因此上层只能在这些采样点里就近取帧，不能要求任意毫秒精度的画面——这是服务端生成模型的
 * 客观限制（Emby 按库设置的固定间隔在扫描期离线抽帧），不是客户端偷懒。
 *
 * [frames] 按 [SeekPreviewFrame.position] 升序。空列表表示「该媒体没有生成预览帧」，
 * 与「数据源不支持该能力」（`DatasourceError.Unsupported`）是两件不同的事，不可互相冒充。
 */
data class DatasourceSeekPreviewIndex(
    val frames: List<SeekPreviewFrame>,
    /** 帧的宽高比（宽 / 高）。服务端未给出时为 null，由 UI 自行决定占位尺寸。 */
    val aspectRatio: Double? = null,
) {
    /**
     * 取距 [position] 最近的采样帧；无帧时返回 null。
     *
     * 放在契约层而不是 UI：命中哪一帧取决于服务端的采样模型，UI 不应理解采样间隔。
     * 「最近」而非「向下取整」：位于两帧中点之后时，后一帧在视觉上更贴合鼠标位置。
     */
    fun frameAt(position: Duration): SeekPreviewFrame? {
        if (frames.isEmpty()) return null
        // frames 已按位置升序；线性扫描到第一个不早于目标的帧，再与前一帧比距离。
        val nextIndex = frames.indexOfFirst { it.position >= position }
        if (nextIndex < 0) return frames.last()
        if (nextIndex == 0) return frames.first()
        val previous = frames[nextIndex - 1]
        val next = frames[nextIndex]
        return if (position - previous.position <= next.position - position) previous else next
    }
}

/**
 * 单个预览帧。[index] 是该帧在服务端帧序列中的位置，[cacheTag] 为服务端给出的强缓存标识
 * （可能缺失）。二者共同构成取图寻址所需的信息，具体 URL 形状由各 datasource 内部决定。
 */
data class SeekPreviewFrame(
    val index: Int,
    val position: Duration,
    val cacheTag: String? = null,
)

/** 取某一帧图片的请求。[maxWidth] 是客户端期望的最大宽度，服务端可返回更小的已生成尺寸。 */
data class DatasourceSeekPreviewImageRequest(
    val frame: SeekPreviewFrame,
    val maxWidth: Int,
)
