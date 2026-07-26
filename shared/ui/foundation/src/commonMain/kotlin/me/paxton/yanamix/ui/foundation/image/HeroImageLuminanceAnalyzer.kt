package me.paxton.yanamix.ui.foundation.image

import coil3.Image

/**
 * Hero 图片亮度分析器：用于分析详情页顶部大图的亮度，以决定悬浮按钮（返回/刷新）应使用亮色还是暗色。
 *
 * 采样策略：分析图片顶部区域（按钮可能覆盖的位置）的平均亮度，而非整张图片。
 * 与 LogoLuminanceAnalyzer（专门用于 Logo 图片）和 CoverColorExtractor（提取主题色）的用途不同。
 *
 * 平台 actual 实现会先缩放到最长边 256px 再采样以提高性能。
 */
expect object HeroImageLuminanceAnalyzer {
    /**
     * 分析图片顶部区域的平均亮度。
     *
     * @param image Coil 图片对象
     * @param topFraction 采样区域占图片高度的比例（0.0-1.0），默认 0.25（顶部 25%）
     * @return 亮度值 0.0-1.0，其中 < 0.5 为暗色背景（需要亮色按钮），>= 0.5 为亮色背景（需要暗色按钮）；
     *         如果分析失败返回 null
     */
    suspend fun analyzeTopRegion(image: Image, topFraction: Float = 0.25f): Float?
}
