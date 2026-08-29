package me.paxton.yanamix.ui.foundation.image

import androidx.compose.ui.graphics.Color
import coil3.Image

/**
 * 毛玻璃背景图采样器：求整张模糊背景图的**平均色**，供页面文本按真实背景判定可读性
 * （见 `theme/FrostedPageBackground.kt` 与 ADR-0050）。
 *
 * 与既有分析器按用途区分（同 [HeroImageLuminanceAnalyzer] 文档中的约定）：
 * - [CoverColorExtractor][me.paxton.yanamix.ui.foundation.theme.CoverColorExtractor]：取封面主色作主题种子。
 * - [HeroImageLuminanceAnalyzer]：判详情页 hero 顶部区域明暗，决定悬浮按钮明暗。
 * - 本采样器：判毛玻璃整窗背景的平均色，决定页面文本是否需要反极性。
 *
 * 返回**平均色**而非平均亮度：遮罩与背景图的合成必须逐通道在 sRGB（gamma）空间做，这既是 GPU 的行为，
 * 也是 `Modifier.blur` 的行为。先把图压成亮度标量再与遮罩混合会在中间调产生可观误差。
 *
 * 平台 actual 实现先缩放到最长边 256px 再采样（与 [HeroImageLuminanceAnalyzer] 同口径）。
 */
expect object FrostedBackdropSampler {
    /**
     * 求整张图的 sRGB 各通道平均色。
     *
     * @param image Coil 图片对象
     * @return 平均色；无法读取位图时返回 null（由调用方保留上一次成功样本）
     */
    suspend fun averageColor(image: Image): Color?
}
