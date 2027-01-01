package me.paxton.yanamix.ui.foundation.component

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.ui.adaptive.LocalAdaptiveLayoutSpec
import me.paxton.yanamix.ui.foundation.image.AsyncMediaImage
import me.paxton.yanamix.ui.foundation.media.WatchHistoryCardDisplay
import me.paxton.yanamix.ui.foundation.media.watchHistoryImageUrl
import me.paxton.yanamix.ui.foundation.theme.cardTitleFontWeight
import me.paxton.yanamix.ui.foundation.theme.continueWatchingCardImageHeight
import me.paxton.yanamix.ui.foundation.theme.continueWatchingCardWidth
import me.paxton.yanamix.ui.foundation.theme.readableOnPageBackground
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.ui.foundation.theme.spacingXS

/**
 * 继续观看横向卡（16:9），与 [MediaPoster] 同构的公共内容组件：
 * 只渲染卡片内容本身，外层 [YanamixHighlightableCard] / rail / 点击由调用方提供。
 *
 * 高亮缩放读取 [LocalCardHighlighted]；进度条与剩余时长角标由 [display] 驱动。
 * 原 library 私有 WatchHistoryLandscapeCard 上移（ADR-0042），视觉与语义零改动。
 */
@Composable
fun ContinueWatchingCard(
    media: MediaItem,
    display: WatchHistoryCardDisplay,
    loadImage: Boolean = true,
    width: Dp = LocalAdaptiveLayoutSpec.current.continueWatchingCardWidth,
    imageHeight: Dp = LocalAdaptiveLayoutSpec.current.continueWatchingCardImageHeight,
    onImageSuccess: () -> Unit = {},
    onImageError: () -> Unit = {},
    onImageTerminalError: () -> Unit = {},
) {
    val isHighlighted = LocalCardHighlighted.current
    val imageScale by animateFloatAsState(
        targetValue = if (isHighlighted) 1.06f else 1f,
        animationSpec = spring(),
        label = "continueWatchingImageScale",
    )
    val imageUrl = media.watchHistoryImageUrl()

    Column(
        modifier = Modifier.width(width),
    ) {
        val cardShape = MaterialTheme.shapes.medium
        Box(
            // 悬浮缩放 + 圆角 clip 同 graphicsLayer；离屏合成只在缩放态挂（ADR-0030 v1.13），
            // 静止态圆角走普通 clip（与 MediaPoster 一致）。
            modifier = Modifier
                .fillMaxWidth()
                .height(imageHeight)
                .graphicsLayer {
                    scaleX = imageScale
                    scaleY = imageScale
                    shape = cardShape
                    clip = true
                    // 离屏合成只在缩放态挂，见 MediaPoster 同处说明与 ADR-0030 v1.13。
                    compositingStrategy = if (imageScale != 1f) {
                        CompositingStrategy.Offscreen
                    } else {
                        CompositingStrategy.Auto
                    }
                }
                .background(MaterialTheme.colorScheme.surfaceVariant),
        ) {
            if (imageUrl != null) {
                AsyncMediaImage(
                    url = imageUrl,
                    contentDescription = display.title,
                    modifier = Modifier.matchParentSize(),
                    contentScale = ContentScale.Crop,
                    loadImage = loadImage,
                    onSuccess = onImageSuccess,
                    onError = onImageError,
                    onTerminalError = onImageTerminalError,
                )
            } else if (loadImage) {
                LaunchedEffect(imageUrl) {
                    onImageSuccess()
                }
            }
            // 底部悬浮进度区（左/右/下留白不贴边）：上排左「已观看/总时长」、右「剩余」纯文本（时:分，无背景），
            // 下方为四角圆润的悬浮进度条。仅在有播放进度时出现；收藏页覆写标签为 null 后仅剩进度条。
            display.progressFraction?.let { fraction ->
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(horizontal = spacingS, vertical = spacingS),
                ) {
                    if (display.progressTimeLabel != null || display.remainingLabel != null) {
                        // 时长文本浮于图片之上、无背景：加较明显字体阴影提升在浅色/杂乱图片上的可读性。
                        val timeLabelShadow = Shadow(
                            color = Color.Black.copy(alpha = 0.85f),
                            offset = Offset(0f, 2f),
                            blurRadius = 6f,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = display.progressTimeLabel ?: "",
                                style = MaterialTheme.typography.labelMedium.copy(shadow = timeLabelShadow),
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = display.remainingLabel ?: "",
                                style = MaterialTheme.typography.labelMedium.copy(shadow = timeLabelShadow),
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Spacer(modifier = Modifier.height(spacingXS))
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .clip(RoundedCornerShape(percent = 50))
                            .background(Color.White.copy(alpha = 0.32f)),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(fraction)
                                .height(4.dp)
                                .clip(RoundedCornerShape(percent = 50))
                                .background(MaterialTheme.colorScheme.primary),
                        )
                    }
                }
            }
        }
        Text(
            text = display.title,
            style = MaterialTheme.typography.bodyMedium,
            // 卡片主标题统一加重字重，与下方 bodySmall 低强调副标题拉开层级（见 cardTitleFontWeight）。
            fontWeight = cardTitleFontWeight,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = spacingXS).fillMaxWidth(),
        )
        // 副标题行始终占位（以「有副标题」为准）：无副标题时渲染等高空行，
        // 使卡片与外层高亮底板在有/无副标题时高度一致，避免同一 rail 内电影卡与剧集卡底板范围不齐。
        Text(
            text = display.subtitle ?: " ",
            style = MaterialTheme.typography.bodySmall,
            // 与 MediaPoster 副标题同口径：显式低强调色需按真实页面背景自适应（ADR-0050）。
            color = readableOnPageBackground(MaterialTheme.colorScheme.onSurfaceVariant),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
