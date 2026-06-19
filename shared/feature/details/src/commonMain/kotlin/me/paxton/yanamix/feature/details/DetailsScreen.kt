package me.paxton.yanamix.feature.details

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaImageKind
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.ui.foundation.component.MediaPoster
import me.paxton.yanamix.ui.foundation.component.YanamixActionSurface
import me.paxton.yanamix.ui.foundation.component.YanamixButton
import me.paxton.yanamix.ui.foundation.component.YanamixTonalButton
import me.paxton.yanamix.ui.foundation.image.AsyncMediaImage
import me.paxton.yanamix.ui.foundation.state.ErrorState
import me.paxton.yanamix.ui.foundation.state.LoadingState
import me.paxton.yanamix.ui.foundation.theme.spacingL
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.ui.foundation.theme.spacingS
import kotlin.time.Duration

@Composable
fun DetailsScreen(
    state: DetailsUiState,
    onRetry: () -> Unit,
    onPlay: (MediaRef, Boolean) -> Unit,
    onToggleFavorite: () -> Unit,
    onClearFavoriteError: () -> Unit,
    onBack: () -> Unit,
) {
    when (state) {
        is DetailsUiState.Loading -> LoadingState(message = "正在加载详情…")
        is DetailsUiState.Error -> ErrorState(message = state.message, onRetry = onRetry)
        is DetailsUiState.Content -> DetailsContent(
            detail = state.detail,
            favoriteError = state.favoriteError,
            onPlay = onPlay,
            onToggleFavorite = onToggleFavorite,
            onClearFavoriteError = onClearFavoriteError,
            onBack = onBack,
        )
    }
}

@Composable
private fun DetailsContent(
    detail: MediaDetail,
    favoriteError: String?,
    onPlay: (MediaRef, Boolean) -> Unit,
    onToggleFavorite: () -> Unit,
    onClearFavoriteError: () -> Unit,
    onBack: () -> Unit,
) {
    Column(
        modifier = Modifier.verticalScroll(rememberScrollState()),
    ) {
        // Hero backdrop area
        DetailsHeroBackdrop(detail = detail)

        // Poster + metadata side by side
        Row(modifier = Modifier.padding(spacingL)) {
            MediaPoster(
                images = detail.images,
                title = "",
            )

            Spacer(Modifier.width(spacingL))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = detail.title,
                    style = MaterialTheme.typography.headlineSmall,
                )

                detail.productionYear?.let { year ->
                    Text(
                        text = year.toString(),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                detail.runtime?.let { runtime ->
                    Text(
                        text = runtime.formatClock(),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                Text(
                    text = detail.type.name,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }

        // Action buttons: Play + Favorite
        Row(
            modifier = Modifier.padding(horizontal = spacingL),
            horizontalArrangement = Arrangement.spacedBy(spacingS),
        ) {
            val playbackRef = detail.primaryPlaybackRef()
            YanamixButton(
                text = detail.primaryPlaybackButtonText(),
                onClick = { playbackRef?.let { onPlay(it, false) } },
                modifier = Modifier.weight(1f),
                enabled = playbackRef != null,
            )

            YanamixTonalButton(
                text = if (detail.isFavorite) "已收藏" else "收藏",
                onClick = onToggleFavorite,
                modifier = Modifier.weight(1f),
            )
        }

        // Favorite error feedback
        if (favoriteError != null) {
            Text(
                text = favoriteError,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(horizontal = spacingL, vertical = spacingS),
            )
        }

        // Overview
        detail.overview?.let { overview ->
            Spacer(Modifier.height(spacingM))
            Text(
                text = "简介",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(horizontal = spacingL),
            )
            Text(
                text = overview,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(horizontal = spacingL, vertical = 4.dp),
            )
        }

        // Seasons (Series only)
        if (detail.type == MediaType.Series && detail.seasons.isNotEmpty()) {
            Spacer(Modifier.height(spacingM))
            HorizontalDivider(modifier = Modifier.padding(horizontal = spacingL))
            Spacer(Modifier.height(spacingS))
            Text(
                text = "季",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(horizontal = spacingL),
            )
            detail.seasons.forEach { season ->
                Text(
                    text = "${season.title}（${season.episodeCount ?: "?"} 集）",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(horizontal = spacingL, vertical = 2.dp),
                )
            }
        }

        // Episodes (Series only)
        if (detail.type == MediaType.Series && detail.episodes.isNotEmpty()) {
            Spacer(Modifier.height(spacingM))
            HorizontalDivider(modifier = Modifier.padding(horizontal = spacingL))
            Spacer(Modifier.height(spacingS))
            Text(
                text = "集",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(horizontal = spacingL),
            )
            detail.episodes.forEach { episode ->
                val season = episode.seasonNumber?.let { "S$it" }.orEmpty()
                val number = episode.episodeNumber?.let { "E$it" }.orEmpty()
                val runtime = episode.runtime?.let { " · ${it.formatClock()}" }.orEmpty()
                val label = listOf(season, number).filter { it.isNotBlank() }.joinToString(" ") +
                    " ${episode.title}$runtime"
                YanamixActionSurface(
                    onClick = { onPlay(MediaRef(detail.ref.serverId, episode.id), false) },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = spacingL, vertical = 2.dp),
                    contentDescription = label,
                    color = MaterialTheme.colorScheme.surfaceVariant,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }
        }

        // External IDs (diagnostic, low priority)
        if (detail.externalIds.isNotEmpty()) {
            Spacer(Modifier.height(spacingM))
            HorizontalDivider(modifier = Modifier.padding(horizontal = spacingL))
            Spacer(Modifier.height(spacingS))
            Text(
                text = "外部 ID",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = spacingL),
            )
            detail.externalIds.forEach { (source, id) ->
                Text(
                    text = "${source.name}: $id",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = spacingL),
                )
            }
        }

        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun DetailsHeroBackdrop(detail: MediaDetail) {
    val backdropUrl = detail.images.firstOrNull { it.kind == MediaImageKind.Backdrop }?.url
    val thumbUrl = detail.images.firstOrNull { it.kind == MediaImageKind.Thumbnail }?.url
    val primaryUrl = detail.images.firstOrNull { it.kind == MediaImageKind.Primary }?.url

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(220.dp),
    ) {
        when {
            backdropUrl != null -> {
                AsyncMediaImage(
                    url = backdropUrl,
                    contentDescription = detail.title,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                )
            }
            thumbUrl != null -> {
                AsyncMediaImage(
                    url = thumbUrl,
                    contentDescription = detail.title,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                )
            }
            primaryUrl != null -> {
                AsyncMediaImage(
                    url = primaryUrl,
                    contentDescription = "",
                    modifier = Modifier
                        .fillMaxSize()
                        .blur(32.dp),
                    contentScale = ContentScale.Crop,
                )
                AsyncMediaImage(
                    url = primaryUrl,
                    contentDescription = detail.title,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .fillMaxSize(0.35f),
                    contentScale = ContentScale.Fit,
                )
            }
        }

        // startY 用像素计算：verticalGradient.startY 是像素而非比例，写 0.5f 会从顶部铺满整高而非仅下半部分渐变。
        val gradientColor = MaterialTheme.colorScheme.background
        Box(
            modifier = Modifier
                .fillMaxSize()
                .drawWithCache {
                    val brush = Brush.verticalGradient(
                        colors = listOf(Color.Transparent, gradientColor),
                        startY = size.height * 0.5f,
                    )
                    onDrawBehind { drawRect(brush) }
                },
        )
    }
}

private fun Duration.formatClock(): String {
    val totalSeconds = inWholeSeconds
    val h = totalSeconds / 3600
    val m = (totalSeconds % 3600) / 60
    val s = totalSeconds % 60
    return if (h > 0) {
        "${h}:${m.toString().padStart(2, '0')}:${s.toString().padStart(2, '0')}"
    } else {
        "${m}:${s.toString().padStart(2, '0')}"
    }
}
