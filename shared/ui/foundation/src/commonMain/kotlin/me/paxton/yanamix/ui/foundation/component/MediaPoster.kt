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
            // 悬浮缩放（scaleX/Y=imageScale）与圆角 clip 放在同一 graphicsLayer 内。
            //
            // 离屏合成**只在缩放态挂**（ADR-0030 v1.13）：v1.10 引入 CompositingStrategy.Offscreen 是为了
            // 「消除缩放图层内圆角边缘抗锯齿丢失」，并明确写了「仅悬浮态一次离屏合成开销，常态不受影响」——
            // 但当时是无条件设置的，于是**每张卡片在静止态也一直持有离屏缓冲**，与该断言不符。
            // 真机实测（台账 §一之四）：整窗网格首次绘制时这笔常态开销约 28ms。
            // 改为按 imageScale 门控后行为与 v1.10 的原意一致：静止态圆角走普通 clip（不缩放、不丢抗锯齿），
            // 缩放态照旧离屏合成；整窗网格里同时只有一张卡片处于缩放态，故峰值开销恒为 1 份。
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
                    // CardRenderExperiment.posterOffscreen 为临时实验开关（`=0` 时连缩放态也不离屏），
                    // 缺省为 true，即上面描述的生产行为。
                    compositingStrategy = if (imageScale != 1f && CardRenderExperiment.posterOffscreen) {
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
