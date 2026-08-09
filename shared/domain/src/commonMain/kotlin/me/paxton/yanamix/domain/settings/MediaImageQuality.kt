package me.paxton.yanamix.domain.settings

/**
 * 媒体图片质量等级：控制向服务端请求约束图（卡片/网格/rail 等非 hero 图）时的缩略图尺寸。
 *
 * 数据源层按图片类型的「基准显示框像素」乘以本档位的 [sizeMultiplier]，作为服务端 `MaxWidth/MaxHeight`
 * 请求缩略图（见 EmbyMediaMapper）。倍率是相对显示框的**过采样系数**：>1 为高 DPI 屏与悬浮 1.06× 放大
 * 留余量，让服务端做高质量 resize、客户端绘制期高质量缩小，避免解码期低质量降采样发糊（见 ADR-0030 v1.10）。
 *
 * - [High] 2×：最清晰，带宽/内存开销最高；接近 Phase A 固定值行为。
 * - [Medium] 1.5×：清晰度与开销平衡，默认档。
 * - [Low] 1×：精确显示尺寸，最省带宽/内存；低 DPI 屏足够，高 DPI 或悬浮放大时略软。
 *
 * hero/全幅大图与 Logo 不受本档位影响（始终取原图，见 MediaImage.fullSizeUrl 与 kind 分支）。
 * 持久化 key `media_image_quality`，值为 [name]；默认 [Medium]。
 */
enum class MediaImageQuality(val sizeMultiplier: Float) {
    High(2.0f),
    Medium(1.5f),
    Low(1.0f);

    companion object {
        val Default: MediaImageQuality = Medium

        fun fromName(name: String?): MediaImageQuality =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: Default
    }
}
