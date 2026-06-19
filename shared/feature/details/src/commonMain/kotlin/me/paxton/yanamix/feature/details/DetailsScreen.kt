package me.paxton.yanamix.feature.details

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaImageKind
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.ui.foundation.component.YanamixActionSurface
import me.paxton.yanamix.ui.foundation.component.YanamixButton
import me.paxton.yanamix.ui.foundation.component.YanamixTonalButton
import me.paxton.yanamix.ui.foundation.image.AsyncMediaImage
import me.paxton.yanamix.ui.foundation.state.ErrorState
import me.paxton.yanamix.ui.foundation.state.LoadingState
import me.paxton.yanamix.ui.foundation.theme.cornerRadiusM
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
    contentPadding: PaddingValues = PaddingValues(0.dp),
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
            contentPadding = contentPadding,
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
    contentPadding: PaddingValues,
) {
    val layoutDirection = LocalLayoutDirection.current
    val startInset = contentPadding.calculateStartPadding(layoutDirection)
    val endInset = contentPadding.calculateEndPadding(layoutDirection)
    val bottomInset = contentPadding.calculateBottomPadding()

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        // hero 加高到 55%，为叠加在 hero 下边缘的海报/名称/元数据/简介预览留出空间。
        val heroHeight = maxHeight * 0.55f

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
        ) {
            DetailsHeroBackdrop(
                detail = detail,
                startInset = startInset,
                endInset = endInset,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(heroHeight),
            )

            Row(
                modifier = Modifier.padding(
                    start = startInset + spacingL,
                    end = endInset + spacingL,
                    top = spacingL,
                ),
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

            if (favoriteError != null) {
                Text(
                    text = favoriteError,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(
                        start = startInset + spacingL,
                        end = endInset + spacingL,
                        top = spacingS,
                    ),
                )
            }

            detail.overview?.let { overview ->
                Spacer(Modifier.height(spacingM))
                Text(
                    text = "简介",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(horizontal = startInset + spacingL),
                )
                Text(
                    text = overview,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(
                        start = startInset + spacingL,
                        end = endInset + spacingL,
                        top = 4.dp,
                    ),
                )
            }

            if (detail.type == MediaType.Series && detail.seasons.isNotEmpty()) {
                Spacer(Modifier.height(spacingM))
                HorizontalDivider(modifier = Modifier.padding(horizontal = startInset + spacingL))
                Spacer(Modifier.height(spacingS))
                Text(
                    text = "季",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(horizontal = startInset + spacingL),
                )
                detail.seasons.forEach { season ->
                    Text(
                        text = "${season.title}（${season.episodeCount ?: "?"} 集）",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(
                            start = startInset + spacingL,
                            end = endInset + spacingL,
                            top = 2.dp,
                            bottom = 2.dp,
                        ),
                    )
                }
            }
            if (detail.type == MediaType.Series && detail.episodes.isNotEmpty()) {
                Spacer(Modifier.height(spacingM))
                HorizontalDivider(modifier = Modifier.padding(horizontal = startInset + spacingL))
                Spacer(Modifier.height(spacingS))
                Text(
                    text = "集",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(horizontal = startInset + spacingL),
                )
                detail.episodes.forEach { episode ->
                    val season = episode.seasonNumber?.let { "S$it" }.orEmpty()
                    val number = episode.episodeNumber?.let { "E$it" }.orEmpty()
                    val runtime = episode.runtime?.let { " · ${it.formatClock()}" }.orEmpty()
                    val label = listOf(season, number).filter { it.isNotBlank() }
                        .joinToString(" ") + " ${episode.title}$runtime"
                    YanamixActionSurface(
                        onClick = { onPlay(MediaRef(detail.ref.serverId, episode.id), false) },
                        modifier = Modifier.fillMaxWidth().padding(
                            start = startInset + spacingL,
                            end = endInset + spacingL,
                            top = 2.dp,
                            bottom = 2.dp,
                        ),
                        contentDescription = label,
                        color = MaterialTheme.colorScheme.surfaceVariant,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(text = label, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }

            if (detail.externalIds.isNotEmpty()) {
                Spacer(Modifier.height(spacingM))
                HorizontalDivider(modifier = Modifier.padding(horizontal = startInset + spacingL))
                Spacer(Modifier.height(spacingS))
                Text(
                    text = "外部 ID",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = startInset + spacingL),
                )
                detail.externalIds.forEach { (source, id) ->
                    Text(
                        text = "${source.name}: $id",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = startInset + spacingL),
                    )
                }
            }

            Spacer(Modifier.height(bottomInset + 24.dp))
        }
    }
}

@Composable
private fun DetailsHeroBackdrop(
    detail: MediaDetail,
    startInset: Dp,
    endInset: Dp,
    modifier: Modifier = Modifier,
) {
    val backdropUrl = detail.images.firstOrNull { it.kind == MediaImageKind.Backdrop }?.url
    val thumbUrl = detail.images.firstOrNull { it.kind == MediaImageKind.Thumbnail }?.url
    val primaryUrl = detail.images.firstOrNull { it.kind == MediaImageKind.Primary }?.url

    Box(modifier = modifier) {
        when {
            backdropUrl != null -> AsyncMediaImage(
                url = backdropUrl,
                contentDescription = detail.title,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
            thumbUrl != null -> AsyncMediaImage(
                url = thumbUrl,
                contentDescription = detail.title,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
            primaryUrl != null -> {
                AsyncMediaImage(
                    url = primaryUrl,
                    contentDescription = "",
                    modifier = Modifier.fillMaxSize().blur(32.dp),
                    contentScale = ContentScale.Crop,
                )
                AsyncMediaImage(
                    url = primaryUrl,
                    contentDescription = detail.title,
                    modifier = Modifier.align(Alignment.Center).fillMaxSize(0.35f),
                    contentScale = ContentScale.Fit,
                )
            }
        }

        // 渐变遮罩：起点上移到 35%，两段渐变让 hero 下边缘足够暗以承载叠加文字。
        val gradientColor = MaterialTheme.colorScheme.background
        Box(
            modifier = Modifier.fillMaxSize().drawWithCache {
                val brush = Brush.verticalGradient(
                    colors = listOf(
                        Color.Transparent,
                        gradientColor.copy(alpha = 0.6f),
                        gradientColor,
                    ),
                    startY = size.height * 0.35f,
                    endY = size.height,
                )
                onDrawBehind { drawRect(brush) }
            },
        )

        // 叠加层：海报 + 名称/元数据/简介预览，贴 hero 下边缘。
        // hero 内直接用 AsyncMediaImage 构建海报框，避免 MediaPoster 空 title 占位影响贴底对齐。
        val posterUrl = primaryUrl
            ?: detail.images.firstOrNull { it.kind == MediaImageKind.Backdrop }?.url
        Row(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .padding(
                    start = startInset + spacingL,
                    end = endInset + spacingL,
                    bottom = spacingL,
                ),
        ) {
            Box(
                modifier = Modifier
                    .width(100.dp)
                    .height(150.dp)
                    .clip(RoundedCornerShape(cornerRadiusM))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center,
            ) {
                if (posterUrl != null) {
                    AsyncMediaImage(
                        url = posterUrl,
                        contentDescription = detail.title,
                        modifier = Modifier.matchParentSize(),
                        contentScale = ContentScale.Crop,
                    )
                }
            }

            Spacer(Modifier.width(spacingL))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = detail.title,
                    style = MaterialTheme.typography.headlineSmall,
                    color = Color.White,
                )
                val metaParts = buildList {
                    detail.productionYear?.let { add(it.toString()) }
                    detail.runtime?.let { add(it.formatClock()) }
                }
                if (metaParts.isNotEmpty()) {
                    Text(
                        text = metaParts.joinToString(" · "),
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.White.copy(alpha = 0.7f),
                    )
                }
                Text(
                    text = detail.type.name,
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White.copy(alpha = 0.7f),
                )
                detail.overview?.let { overview ->
                    Spacer(Modifier.height(spacingS))
                    Text(
                        text = overview,
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.White.copy(alpha = 0.85f),
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

private fun Duration.formatClock(): String {
    val totalSeconds = inWholeSeconds
    val h = totalSeconds / 3600
    val m = (totalSeconds % 3600) / 60
    val s = totalSeconds % 60
    return if (h > 0) "${h}:${m.toString().padStart(2, '0')}:${s.toString().padStart(2, '0')}"
    else "${m}:${s.toString().padStart(2, '0')}"
}
