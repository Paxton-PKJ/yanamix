package me.paxton.yanamix.ui.foundation.component

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlin.math.round
import me.paxton.yanamix.ui.foundation.theme.spacingXS

/**
 * 海报角标层：右上角集数圆形角标 + 左下角评分三角角标。
 *
 * - 集数角标：仅当 [episodeCount] 非空时渲染（调用方按类型决定是否传入——电影不传）。
 *   圆形、纯数字、primary 底 + onPrimary 字。
 * - 评分角标：仅当 [communityRating] 非空时渲染。左下角填充直角三角形（直角在左下，
 *   斜边从左上往右下），评分文字水平、纯数字一位小数、primary 底 + onPrimary 字。
 *
 * 两角标均为纯数字，无用户可见文本，不涉及 i18n。配色统一用主题 primary，随主题切换。
 * 调用方需把本组件放进海报图像 Box 内并让其 matchParentSize，角标按角对齐。
 */
@Composable
fun BoxScope.MediaPosterBadges(
    episodeCount: Int?,
    communityRating: Double?,
) {
    communityRating?.let { RatingTriangleBadge(rating = it) }
    episodeCount?.let { EpisodeCountCircleBadge(count = it) }
}

@Composable
private fun BoxScope.EpisodeCountCircleBadge(count: Int) {
    Box(
        modifier = Modifier
            .align(Alignment.TopEnd)
            .padding(spacingXS)
            .size(badgeSize)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.primary),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = count.toString(),
            style = MaterialTheme.typography.labelSmall.badgeLine(),
            color = MaterialTheme.colorScheme.onPrimary,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun BoxScope.RatingTriangleBadge(rating: Double) {
    // 左下角直角三角形：直角在左下，斜边从左上 (0,0) 到右下 (w,h)。文字水平置于左下角内。
    Box(
        modifier = Modifier
            .align(Alignment.BottomStart)
            .size(width = triangleSize, height = triangleSize)
            .clip(BottomLeftRightTriangle)
            .background(MaterialTheme.colorScheme.primary),
        contentAlignment = Alignment.BottomStart,
    ) {
        Text(
            text = formatRatingOneDecimal(rating),
            style = MaterialTheme.typography.labelLarge.badgeLine(),
            color = MaterialTheme.colorScheme.onPrimary,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(start = spacingXS, bottom = spacingXS),
        )
    }
}

private val badgeSize = 24.dp
// 三角尺寸：v1.4 定为 56dp 以匹配 labelLarge（~14sp）的「8.5」不裁切斜边；v1.5 按用户要求缩到 90% = 50.4dp。
// 缩小后 labelLarge 仍不裁切：「8.5」约 24dp 宽、Trim 后约 16dp 高 + padding 4+4，需 H ≥ 48dp，50.4 满足。见 ADR-0040 v1.5。
private val triangleSize = 50.4.dp

// 角标文字行样式：用 LineHeightStyle(Center, Trim.Both) 裁掉行上下多余间距（等效去除旧 includeFontPadding
// 把数字视觉推低、显偏下的效果），使短数字在圆形/三角内真正居中。见 ADR-0040 v1.4。
private fun TextStyle.badgeLine(): TextStyle = copy(
    lineHeightStyle = LineHeightStyle(
        alignment = LineHeightStyle.Alignment.Center,
        trim = LineHeightStyle.Trim.Both,
    ),
)

// 评分保留一位小数（8.5 / 9.0），与详情页 meta 行 formatRating 精度一致。
// 用 round 四舍五入而非 toLong 截断：浮点下 8.7 实存为 8.6999…，截断会得 8.6；
// CriticRating/10 归一化后同样受影响（如 RT 87 → 8.7）。见 ADR-0040 v1.3。
private fun formatRatingOneDecimal(value: Double): String {
    val rounded = round(value * 10) / 10.0
    return rounded.toString()
}

/**
 * 左下角直角三角形 Shape：顶点 (0,0) 左上、(0,h) 左下（直角）、(w,h) 右下。
 * 斜边从左上到右下，三角形覆盖左下三角区域。
 */
private object BottomLeftRightTriangle : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val w = size.width
        val h = size.height
        val path = Path().apply {
            moveTo(0f, 0f)
            lineTo(0f, h)
            lineTo(w, h)
            close()
        }
        return Outline.Generic(path)
    }
}
