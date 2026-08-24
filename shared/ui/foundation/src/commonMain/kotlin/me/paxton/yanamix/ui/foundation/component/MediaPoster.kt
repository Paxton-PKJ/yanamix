package me.paxton.yanamix.ui.foundation.component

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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import me.paxton.yanamix.ui.foundation.experiment.CardRenderExperiment
import me.paxton.yanamix.domain.media.MediaImage
import me.paxton.yanamix.domain.media.MediaImageKind
import me.paxton.yanamix.ui.foundation.image.AsyncMediaImage
import me.paxton.yanamix.ui.foundation.theme.cornerRadiusM
import me.paxton.yanamix.ui.foundation.theme.posterHeight
import me.paxton.yanamix.ui.foundation.theme.posterWidth
import me.paxton.yanamix.ui.foundation.theme.readableOnPageBackground
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.ui.foundation.theme.spacingXS

@Composable
fun MediaPoster(
    title: String,
    images: List<MediaImage>,
    subtitle: String? = null,
    modifier: Modifier = Modifier,
    width: Dp = posterWidth,
    height: Dp = posterHeight,
    loadImage: Boolean = true,
    imageScale: Float = 1f,
    // 海报角标数据：episodeCount 仅剧集/季传入（电影不传），communityRating 有评分即传。
    // 两者均空时不渲染角标层。详见 [MediaPosterBadges]。
    episodeCount: Int? = null,
    communityRating: Double? = null,
    onImageSuccess: () -> Unit = {},
    onImageError: () -> Unit = {},
    onImageTerminalError: () -> Unit = {},
) {
    val posterUrl = images
        .firstOrNull { it.kind == MediaImageKind.Primary }
        ?.url
        ?: images.firstOrNull()?.url

    Column(modifier = modifier.width(width)) {
        Box(
            // 悬浮缩放（scaleX/Y=imageScale）与圆角 clip 放在同一 graphicsLayer 内，并启用
            // CompositingStrategy.Offscreen：内容先渲染到离屏缓冲，圆角以带抗锯齿的 alpha 蒙版合成，
            // 消除「缩放图层内圆角边缘抗锯齿丢失」导致的悬浮锯齿。与详情页 hero 既有做法一致。
            modifier = Modifier
                .width(width)
                .then(
                    if (height != Dp.Unspecified) Modifier.height(height) else Modifier
                )
                .graphicsLayer {
                    scaleX = imageScale
                    scaleY = imageScale
                    shape = RoundedCornerShape(cornerRadiusM)
                    clip = true
                    // 临时实验（CardRenderExperiment）：`-Pyanamix.experiment.posterOffscreen=0` 时改为
                    // Auto。Auto 下纯 clip 不离屏（缩放态圆角会丢抗锯齿），故仅供归因、不可当产品改法。
                    compositingStrategy = if (CardRenderExperiment.posterOffscreen) {
                        CompositingStrategy.Offscreen
                    } else {
                        CompositingStrategy.Auto
                    }
                }
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            if (posterUrl != null) {
                AsyncMediaImage(
                    url = posterUrl,
                    contentDescription = title,
                    modifier = Modifier.matchParentSize(),
                    contentScale = ContentScale.Crop,
                    loadImage = loadImage,
                    onSuccess = onImageSuccess,
                    onError = onImageError,
                    onTerminalError = onImageTerminalError,
                )
            } else if (loadImage) {
                // 无图项：视为已尝试结束，通知调用方推进预加载链。
                LaunchedEffect(posterUrl) {
                    onImageSuccess()
                }
            }
            if (episodeCount != null || communityRating != null) {
                MediaPosterBadges(
                    episodeCount = episodeCount,
                    communityRating = communityRating,
                )
            }
        }
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = spacingXS).fillMaxWidth(),
        )
        if (subtitle != null) {
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                // 副标题与标题一样坐在页面背景上，但显式指定了低强调色，故同样按真实背景自适应（ADR-0050）；
                // 标题走 LocalContentColor，已由 YanamixHighlightableCard 统一处理。
                color = readableOnPageBackground(MaterialTheme.colorScheme.onSurfaceVariant),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
