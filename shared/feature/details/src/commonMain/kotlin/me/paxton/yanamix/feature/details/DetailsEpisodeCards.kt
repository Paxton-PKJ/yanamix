package me.paxton.yanamix.feature.details

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlin.time.Duration
import me.paxton.yanamix.domain.media.EpisodeSummary
import me.paxton.yanamix.domain.media.MediaImageKind
import me.paxton.yanamix.domain.playback.WatchStatus
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.ui.foundation.component.YanamixHighlightableCard
import me.paxton.yanamix.ui.foundation.component.LocalCardHighlighted
import me.paxton.yanamix.ui.foundation.image.AsyncMediaImage
import me.paxton.yanamix.ui.foundation.media.toMinuteSecondLabel
import me.paxton.yanamix.ui.foundation.theme.cardHighlightPadding
import me.paxton.yanamix.ui.foundation.theme.cardTitleFontWeight
import me.paxton.yanamix.ui.foundation.theme.cornerRadiusM
import me.paxton.yanamix.ui.foundation.theme.readableOnPageBackground
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.ui.foundation.theme.spacingXS

@Composable
internal fun EpisodeCard(
    episode: EpisodeSummary,
    selected: Boolean,
    watched: Boolean,
    onClick: () -> Unit,
    onToggleFavorite: () -> Unit,
    onToggleWatched: () -> Unit,
    appDisplayLanguage: AppDisplayLanguage,
) {
    val thumbUrl = episode.images.firstOrNull { it.kind == MediaImageKind.Primary }?.url
    val cardFocusRequester = remember { FocusRequester() }
    YanamixHighlightableCard(
        onClick = onClick,
        modifier = Modifier
            .width(200.dp)
            .focusRequester(cardFocusRequester),
        contentDescription = episode.title,
        // 常态透明；悬停半透明阴影（与媒体库同口径，避免毛玻璃页常亮底板）。
        color = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = if (selected) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
        contentPadding = PaddingValues(cardHighlightPadding),
        // 图上两个角标按钮各自独立放大，并在激活时让本卡片退回非高亮态（见 DetailsCardCornerButton）。
        allowNestedHighlightClaim = true,
    ) {
        val isHighlighted = LocalCardHighlighted.current
        val imageScale by animateFloatAsState(
            targetValue = if (isHighlighted) 1.06f else 1f,
            animationSpec = spring(),
            label = "episodeImageScale",
        )
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(112.dp)
                    .graphicsLayer {
                        scaleX = imageScale
                        scaleY = imageScale
                        shape = RoundedCornerShape(cornerRadiusM)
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
                if (thumbUrl != null) {
                    AsyncMediaImage(
                        url = thumbUrl,
                        contentDescription = episode.title,
                        modifier = Modifier.matchParentSize(),
                        contentScale = ContentScale.Crop,
                    )
                }
                // 左上角：集收藏按钮；右上角：集已看按钮。半透明圆形底衬保证在任意缩略图上可辨识。
                DetailsCardCornerButton(
                    onClick = onToggleFavorite,
                    focusReturnRequester = cardFocusRequester,
                    contentDescription = if (episode.isFavorite) {
                        episodeCardLabel(appDisplayLanguage, EpisodeCardKey.Favorited)
                    } else {
                        episodeCardLabel(appDisplayLanguage, EpisodeCardKey.Favorite)
                    },
                    icon = if (episode.isFavorite) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                    tint = if (episode.isFavorite) Color(0xFFE53935) else Color.White,
                    modifier = Modifier.align(Alignment.TopStart),
                )
                DetailsCardCornerButton(
                    onClick = onToggleWatched,
                    focusReturnRequester = cardFocusRequester,
                    contentDescription = if (watched) {
                        episodeCardLabel(appDisplayLanguage, EpisodeCardKey.Watched)
                    } else {
                        episodeCardLabel(appDisplayLanguage, EpisodeCardKey.MarkWatched)
                    },
                    icon = if (watched) Icons.Filled.CheckCircle else Icons.Outlined.CheckCircle,
                    tint = if (watched) MaterialTheme.colorScheme.primary else Color.White,
                    modifier = Modifier.align(Alignment.TopEnd),
                )
                // InProgress：底部悬浮进度条（不贴左右/底边）+ 上排「已观看/总时长」「剩余」时长文本。
                // 与继续观看卡同观感：文本纯白带阴影、分:秒；进度条焦点态起波、未观看部分不波浪（LinearWavyProgressIndicator）。
                val state = episode.watchedState
                if (state?.status == WatchStatus.InProgress) {
                    state.progressFraction()?.let { fraction ->
                        val position = state.position?.position
                        val duration = state.position?.duration ?: episode.runtime
                        val (positionLabel, remainingLabel) = episodeProgressLabels(position, duration)
                        EpisodeProgressOverlay(
                            progress = fraction,
                            selected = selected,
                            positionLabel = positionLabel,
                            remainingLabel = remainingLabel,
                            modifier = Modifier.align(Alignment.BottomCenter),
                        )
                    }
                }
            }
            Text(
                text = episode.episodeTitle(),
                style = MaterialTheme.typography.bodyMedium,
                // 卡片主标题统一加重字重，与下方 bodySmall 简介副标题拉开层级（见 cardTitleFontWeight）。
                fontWeight = cardTitleFontWeight,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = spacingXS),
            )
            episode.overview?.let { overview ->
                Text(
                    text = overview,
                    style = MaterialTheme.typography.bodySmall,
                    // 直接压在 hero 图 / 毛玻璃页面背景上，按真实背景对比度自适应（ADR-0050）。
                    color = readableOnPageBackground(MaterialTheme.colorScheme.onSurfaceVariant),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

internal fun episodeProgressLabels(
    position: Duration?,
    duration: Duration?,
): Pair<String?, String?> {
    if (position == null || duration == null) return null to null
    val positionLabel = "${position.toMinuteSecondLabel()} / ${duration.toMinuteSecondLabel()}"
    val remainingLabel = (duration - position).coerceAtLeast(Duration.ZERO).toMinuteSecondLabel()
    return positionLabel to remainingLabel
}

/**
 * 集卡片底部悬浮进度区（与继续观看卡同观感）：上排左「已观看/总时长」、右「剩余」纯白带阴影文本（分:秒），
 * 下方为焦点态起波、未观看部分不波浪的进度条。四周留白不贴边（左/右/下 spacingS）。
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun EpisodeProgressOverlay(
    progress: Float,
    selected: Boolean,
    positionLabel: String?,
    remainingLabel: String?,
    modifier: Modifier = Modifier,
) {
    val labelShadow = Shadow(color = Color.Black.copy(alpha = 0.85f), offset = Offset(0f, 2f), blurRadius = 6f)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = spacingS, vertical = spacingS),
    ) {
        if (positionLabel != null || remainingLabel != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = positionLabel ?: "",
                    style = MaterialTheme.typography.labelMedium.copy(shadow = labelShadow),
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = remainingLabel ?: "",
                    style = MaterialTheme.typography.labelMedium.copy(shadow = labelShadow),
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(modifier = Modifier.height(spacingXS))
        }
        // 静态/波浪统一交给 LinearWavyProgressIndicator：振幅只依赖 selected 的阶跃回调，由组件内部平滑起波/落回。
        // 未观看部分（track）恒为直线不波浪，只有已观看的进度段在 selected 时起波（组件天然行为）。
        LinearWavyProgressIndicator(
            progress = { progress },
            modifier = Modifier.fillMaxWidth().height(WavyProgressContainerHeight),
            color = MaterialTheme.colorScheme.primary,
            trackColor = Color.White.copy(alpha = 0.32f),
            gapSize = 0.dp,
            stopSize = 0.dp,
            amplitude = { if (selected) SelectedEpisodeProgressAmplitude else 0f },
        )
    }
}

private const val SelectedEpisodeProgressAmplitude = 0.75f
// 与 M3 WavyProgressIndicatorDefaults.LinearContainerHeight(WaveHeight=10dp) 对齐，
// 波形绕容器垂直中心摆动，0.75 振幅峰值约 2.25dp，加圆头半宽仍落在 10dp 内不裁切。
private val WavyProgressContainerHeight = 10.dp

private enum class EpisodeCardKey { Favorite, Favorited, MarkWatched, Watched }

// 集卡片角标按钮的无障碍文案：走 AppDisplayLanguage 分支（当前锁定简中，其余回退英文），
// 为后续多语言解锁预留唯一入口——与 externalLinksLabel / watchedToggleContentDescription 同构。
private fun episodeCardLabel(appDisplayLanguage: AppDisplayLanguage, key: EpisodeCardKey): String =
    when (appDisplayLanguage) {
        AppDisplayLanguage.SimplifiedChinese -> when (key) {
            EpisodeCardKey.Favorite -> "收藏本集"
            EpisodeCardKey.Favorited -> "已收藏本集，点击取消"
            EpisodeCardKey.MarkWatched -> "标记本集已看"
            EpisodeCardKey.Watched -> "本集已看，点击取消"
        }
        else -> when (key) {
            EpisodeCardKey.Favorite -> "Favorite this episode"
            EpisodeCardKey.Favorited -> "Favorited — tap to clear"
            EpisodeCardKey.MarkWatched -> "Mark episode as watched"
            EpisodeCardKey.Watched -> "Watched — tap to clear"
        }
    }

internal fun EpisodeSummary.episodeTitle(): String {
    val s = seasonNumber?.let { "S$it" }.orEmpty()
    val e = episodeNumber?.let { "E$it" }.orEmpty()
    val prefix = "$s$e".takeIf { it.isNotBlank() }?.let { "$it. " }.orEmpty()
    return "$prefix$title"
}

private fun me.paxton.yanamix.domain.playback.WatchedState.progressFraction(): Float? {
    val pos = position ?: return null
    val duration = pos.duration ?: return null
    if (duration.inWholeMilliseconds <= 0) return null
    return (pos.position.inWholeMilliseconds.toFloat() / duration.inWholeMilliseconds.toFloat())
        .coerceIn(0f, 1f)
}
