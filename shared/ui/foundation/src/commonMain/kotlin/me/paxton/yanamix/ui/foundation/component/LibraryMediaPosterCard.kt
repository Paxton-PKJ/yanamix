package me.paxton.yanamix.ui.foundation.component

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import me.paxton.yanamix.domain.media.MediaImage
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.ui.adaptive.LocalAdaptiveLayoutSpec
import me.paxton.yanamix.ui.foundation.media.episodeCountIfSeries
import me.paxton.yanamix.ui.foundation.media.libraryMediaCardSubtitle
import me.paxton.yanamix.ui.foundation.theme.cardHighlightPadding
import me.paxton.yanamix.ui.foundation.theme.posterWidth

/**
 * 媒体库页横向 rail 使用的媒体海报卡（高亮底板 + 固定尺寸 [MediaPoster] + 角标）。
 *
 * 媒体库详情网格 / 分类 rail 等场景须**直接复用本组件**，不得再平行拼一套
 * HighlightableCard + MediaPoster 以免尺寸或交互漂移。
 *
 * 外包宽度 = [posterWidth] + 两侧 [cardHighlightPadding]；海报本体默认遵循 [LocalAdaptiveLayoutSpec]。
 */
val LibraryMediaPosterCardMinCellWidth: Dp = posterWidth + cardHighlightPadding * 2

/** 响应当前 [LocalAdaptiveLayoutSpec] 的海报网格最小单元宽度。 */
@Composable
fun adaptiveLibraryMediaPosterCardMinCellWidth(): Dp =
    LocalAdaptiveLayoutSpec.current.posterCardWidth + cardHighlightPadding * 2

@Composable
fun LibraryMediaPosterCard(
    media: MediaItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    loadImage: Boolean = true,
    onImageSuccess: () -> Unit = {},
    onImageError: () -> Unit = {},
    onImageTerminalError: () -> Unit = {},
) {
    LibraryMediaPosterCard(
        title = media.title,
        images = media.images,
        subtitle = media.libraryMediaCardSubtitle(),
        episodeCount = media.episodeCountIfSeries(),
        communityRating = media.communityRating,
        onClick = onClick,
        modifier = modifier,
        loadImage = loadImage,
        onImageSuccess = onImageSuccess,
        onImageError = onImageError,
        onImageTerminalError = onImageTerminalError,
    )
}

/**
 * 通用海报卡入口（类型卡、无完整 [MediaItem] 时用）：交互与尺寸与 [LibraryMediaPosterCard] 媒体项完全一致。
 * [subtitle] / [episodeCount] / [communityRating] 按需传入，缺省不占位、不渲染角标。
 */
@Composable
fun LibraryMediaPosterCard(
    title: String,
    images: List<MediaImage>,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    episodeCount: Int? = null,
    communityRating: Double? = null,
    loadImage: Boolean = true,
    onImageSuccess: () -> Unit = {},
    onImageError: () -> Unit = {},
    onImageTerminalError: () -> Unit = {},
) {
    YanamixHighlightableCard(
        onClick = onClick,
        modifier = modifier,
        contentDescription = title,
        // 常态透明：仅悬停/焦点显示高亮底板，避免在媒体库毛玻璃背景上「常亮选中」。
        color = Color.Transparent,
        contentPadding = PaddingValues(cardHighlightPadding),
    ) {
        val isHighlighted = LocalCardHighlighted.current
        val imageScale by animateFloatAsState(
            targetValue = if (isHighlighted) 1.06f else 1f,
            animationSpec = spring(),
            label = "libraryMediaPosterCardImageScale",
        )
        MediaPoster(
            images = images,
            title = title,
            subtitle = subtitle,
            loadImage = loadImage,
            imageScale = imageScale,
            // 集数角标仅剧集（电影不传 episodeCount）；评分角标有评分即显示。
            episodeCount = episodeCount,
            communityRating = communityRating,
            onImageSuccess = onImageSuccess,
            onImageError = onImageError,
            onImageTerminalError = onImageTerminalError,
        )
    }
}
