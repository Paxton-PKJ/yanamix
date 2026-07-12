package me.paxton.yanamix.ui.foundation.component

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.ui.foundation.image.AsyncMediaImage
import me.paxton.yanamix.ui.foundation.media.WatchHistoryCardDisplay
import me.paxton.yanamix.ui.foundation.media.watchHistoryImageUrl
import me.paxton.yanamix.ui.foundation.theme.continueWatchingCardImageHeight
import me.paxton.yanamix.ui.foundation.theme.continueWatchingCardWidth
import me.paxton.yanamix.ui.foundation.theme.cornerRadiusM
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
    width: Dp = continueWatchingCardWidth,
    imageHeight: Dp = continueWatchingCardImageHeight,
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
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(imageHeight)
                .graphicsLayer(scaleX = imageScale, scaleY = imageScale)
                .clip(MaterialTheme.shapes.medium)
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
            display.remainingLabel?.let { label ->
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.inverseOnSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = spacingXS, bottom = spacingXS + 3.dp)
                        .background(
                            color = MaterialTheme.colorScheme.inverseSurface.copy(alpha = 0.86f),
                            shape = RoundedCornerShape(cornerRadiusM),
                        )
                        .padding(horizontal = spacingXS, vertical = 1.dp),
                )
            }
            display.progressFraction?.let { fraction ->
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth(fraction)
                        .height(3.dp)
                        .background(MaterialTheme.colorScheme.primary),
                )
            }
        }
        Text(
            text = display.title,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = spacingXS).fillMaxWidth(),
        )
        display.subtitle?.let { subtitle ->
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
