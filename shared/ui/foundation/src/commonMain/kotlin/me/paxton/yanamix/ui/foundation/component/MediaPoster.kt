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
import me.paxton.yanamix.domain.media.MediaImage
import me.paxton.yanamix.domain.media.MediaImageKind
import me.paxton.yanamix.ui.adaptive.LocalAdaptiveLayoutSpec
import me.paxton.yanamix.ui.foundation.image.AsyncMediaImage
import me.paxton.yanamix.ui.foundation.theme.cardTitleFontWeight
import me.paxton.yanamix.ui.foundation.theme.cornerRadiusM
import me.paxton.yanamix.ui.foundation.theme.posterHeight
import me.paxton.yanamix.ui.foundation.theme.posterWidth
import me.paxton.yanamix.ui.foundation.theme.readableOnPageBackground
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.ui.foundation.theme.spacingXS

/**
 * 海报图本体（图 + 角标），**不含题注**。
 *
 * 从 [MediaPoster] 中拆出，供「只要图、标题另行排布」的场景使用——典型是各页「列表」显示样式的行：
 * 左侧缩略图 + 右侧标题/副标题。此前这些行直接用 [MediaPoster]，因其题注无条件渲染，
 * 同一标题会在一行内出现两次（左侧被 140dp 宽挤成截断版、右侧完整版）。
 *
 * 之所以拆成两个组件而不是给 [MediaPoster] 加 `showCaption: Boolean`：
 * [MediaPoster] 的 `title` 同时担任题注文本与图片 `contentDescription` 两个职责，布尔开关会让
 * 同一组件有两种形态，而组合式拆分在类型上就把「缩略图」与「完整卡片」区分开。
 * 本组件因此单独暴露 [contentDescription]，与题注文本解耦。
 */
@Composable
fun MediaPosterImage(
    images: List<MediaImage>,
    contentDescription: String,
    modifier: Modifier = Modifier,
    width: Dp = LocalAdaptiveLayoutSpec.current.posterCardWidth,
    height: Dp = LocalAdaptiveLayoutSpec.current.posterCardHeight,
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

    Box(
        // 悬浮缩放（scaleX/Y=imageScale）与圆角 clip 放在同一 graphicsLayer 内。
        //
        // 离屏合成**只在缩放态挂**（ADR-0030 v1.13）：v1.10 引入 CompositingStrategy.Offscreen 是为了
        // 「消除缩放图层内圆角边缘抗锯齿丢失」，并明确写了「仅悬浮态一次离屏合成开销，常态不受影响」——
        // 但当时是无条件设置的，于是**每张卡片在静止态也一直持有离屏缓冲**，与该断言不符。
        // 真机实测（台账 §一之四）：整窗网格首次绘制时这笔常态开销约 28ms。
        // 改为按 imageScale 门控后行为与 v1.10 的原意一致：静止态圆角走普通 clip（不缩放、不丢抗锯齿），
        // 缩放态照旧离屏合成；整窗网格里同时只有一张卡片处于缩放态，故峰值开销恒为 1 份。
        modifier = modifier
            .width(width)
            .then(
                if (height != Dp.Unspecified) Modifier.height(height) else Modifier
            )
            .graphicsLayer {
                scaleX = imageScale
                scaleY = imageScale
                shape = RoundedCornerShape(cornerRadiusM)
                clip = true
                compositingStrategy = if (imageScale != 1f) {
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
                contentDescription = contentDescription,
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
}

/**
 * 海报卡内容：[MediaPosterImage] + 居中题注（主标题 + 可选副标题）。
 *
 * 需要「只要图不要题注」时直接用 [MediaPosterImage]，不要给本组件传空标题——
 * `title` 同时作为图片的 `contentDescription`，传空会连无障碍描述一起丢掉。
 */
@Composable
fun MediaPoster(
    title: String,
    images: List<MediaImage>,
    subtitle: String? = null,
    modifier: Modifier = Modifier,
    width: Dp = LocalAdaptiveLayoutSpec.current.posterCardWidth,
    height: Dp = LocalAdaptiveLayoutSpec.current.posterCardHeight,
    loadImage: Boolean = true,
    imageScale: Float = 1f,
    episodeCount: Int? = null,
    communityRating: Double? = null,
    onImageSuccess: () -> Unit = {},
    onImageError: () -> Unit = {},
    onImageTerminalError: () -> Unit = {},
) {
    Column(modifier = modifier.width(width)) {
        MediaPosterImage(
            images = images,
            contentDescription = title,
            width = width,
            height = height,
            loadImage = loadImage,
            imageScale = imageScale,
            episodeCount = episodeCount,
            communityRating = communityRating,
            onImageSuccess = onImageSuccess,
            onImageError = onImageError,
            onImageTerminalError = onImageTerminalError,
        )
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            // 卡片主标题统一加重字重，与下方 bodySmall 低强调副标题拉开层级（见 cardTitleFontWeight）。
            fontWeight = cardTitleFontWeight,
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
