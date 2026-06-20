package me.paxton.yanamix.feature.details

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AssistChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.time.Duration
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.media.EpisodeSummary
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaImageKind
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.SeasonSummary
import me.paxton.yanamix.domain.playback.WatchStatus
import me.paxton.yanamix.ui.foundation.component.YanamixButton
import me.paxton.yanamix.ui.foundation.component.YanamixDropdownMenu
import me.paxton.yanamix.ui.foundation.component.YanamixDropdownMenuItem
import me.paxton.yanamix.ui.foundation.component.YanamixIconButton
import me.paxton.yanamix.ui.foundation.image.AsyncMediaImage
import me.paxton.yanamix.ui.foundation.state.ErrorState
import me.paxton.yanamix.ui.foundation.state.LoadingState
import me.paxton.yanamix.ui.foundation.theme.cornerRadiusM
import me.paxton.yanamix.ui.foundation.theme.spacingL
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.ui.foundation.theme.spacingXS

@Composable
fun DetailsScreen(
    state: DetailsUiState,
    onRetry: () -> Unit,
    onPlay: (MediaRef, Boolean) -> Unit,
    onSelectSeason: (Int?) -> Unit,
    onSelectAudioTrack: (String?) -> Unit,
    onSelectSubtitleTrack: (String?) -> Unit,
    onSelectVideoTrack: (String?) -> Unit,
    onToggleFavorite: () -> Unit,
    onClearFavoriteError: () -> Unit,
    onBack: () -> Unit,
    contentPadding: PaddingValues = PaddingValues(0.dp),
) {
    when (state) {
        is DetailsUiState.Loading -> LoadingState(message = "正在加载详情…")
        is DetailsUiState.Error -> ErrorState(message = state.message, onRetry = onRetry)
        is DetailsUiState.Content -> DetailsContent(
            state = state,
            onPlay = onPlay,
            onSelectSeason = onSelectSeason,
            onSelectAudioTrack = onSelectAudioTrack,
            onSelectSubtitleTrack = onSelectSubtitleTrack,
            onSelectVideoTrack = onSelectVideoTrack,
            onToggleFavorite = onToggleFavorite,
            contentPadding = contentPadding,
        )
    }
}

@Composable
private fun DetailsContent(
    state: DetailsUiState.Content,
    onPlay: (MediaRef, Boolean) -> Unit,
    onSelectSeason: (Int?) -> Unit,
    onSelectAudioTrack: (String?) -> Unit,
    onSelectSubtitleTrack: (String?) -> Unit,
    onSelectVideoTrack: (String?) -> Unit,
    onToggleFavorite: () -> Unit,
    contentPadding: PaddingValues,
) {
    val detail = state.detail
    val layoutDirection = LocalLayoutDirection.current
    val startInset = contentPadding.calculateStartPadding(layoutDirection)
    val endInset = contentPadding.calculateEndPadding(layoutDirection)
    val bottomInset = contentPadding.calculateBottomPadding()
    val horizontal = Modifier.padding(start = startInset + spacingL, end = endInset + spacingL)

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val heroHeight = maxHeight * 0.55f

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
        ) {
            DetailsHeroBackdrop(
                detail = detail,
                modifier = Modifier.fillMaxWidth().height(heroHeight),
            )

            Spacer(Modifier.height(spacingM))

            // 分级 · 年份 · 评分，左对齐
            val metaParts = buildList {
                detail.contentRating?.let { add(it) }
                detail.productionYear?.let { add(it.toString()) }
                detail.communityRating?.let { add("★ ${formatRating(it)}") }
            }
            if (metaParts.isNotEmpty()) {
                Text(
                    text = metaParts.joinToString("  ·  "),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = horizontal,
                )
            }

            if (detail.genres.isNotEmpty()) {
                Spacer(Modifier.height(spacingS))
                GenreRow(genres = detail.genres, modifier = horizontal)
            }

            Spacer(Modifier.height(spacingM))
            ActionRow(
                state = state,
                onPlay = onPlay,
                onSelectAudioTrack = onSelectAudioTrack,
                onSelectSubtitleTrack = onSelectSubtitleTrack,
                onSelectVideoTrack = onSelectVideoTrack,
                onToggleFavorite = onToggleFavorite,
                modifier = horizontal,
            )

            state.tracksError?.let { message ->
                Spacer(Modifier.height(spacingS))
                Text(
                    text = "轨道信息加载失败：$message",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = horizontal,
                )
            }

            state.favoriteError?.let { message ->
                Spacer(Modifier.height(spacingS))
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = horizontal,
                )
            }

            if (detail.type == MediaType.Series && state.seasonEpisodes.isNotEmpty()) {
                Spacer(Modifier.height(spacingL))
                SectionTitle("剧集", modifier = horizontal)
                Spacer(Modifier.height(spacingS))
                EpisodeRail(
                    episodes = state.seasonEpisodes,
                    onPlay = { episodeId -> onPlay(MediaRef(detail.ref.serverId, episodeId), true) },
                    contentPadding = PaddingValues(start = startInset + spacingL, end = endInset + spacingL),
                )
            }

            if (detail.type == MediaType.Series && detail.seasons.isNotEmpty()) {
                Spacer(Modifier.height(spacingL))
                SectionTitle("季", modifier = horizontal)
                Spacer(Modifier.height(spacingS))
                SeasonRail(
                    seasons = detail.seasons,
                    selectedSeasonNumber = state.selectedSeasonNumber,
                    onSelectSeason = onSelectSeason,
                    contentPadding = PaddingValues(start = startInset + spacingL, end = endInset + spacingL),
                )
            }

            state.overview?.let { overview ->
                Spacer(Modifier.height(spacingL))
                SectionTitle("简介", modifier = horizontal)
                Spacer(Modifier.height(spacingXS))
                Text(
                    text = overview,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = horizontal,
                )
            }

            Spacer(Modifier.height(bottomInset + 24.dp))
        }
    }
}

@Composable
private fun DetailsHeroBackdrop(
    detail: MediaDetail,
    modifier: Modifier = Modifier,
) {
    val backdropUrl = detail.images.firstOrNull { it.kind == MediaImageKind.Backdrop }?.url
        ?: detail.images.firstOrNull { it.kind == MediaImageKind.Thumbnail }?.url
        ?: detail.images.firstOrNull { it.kind == MediaImageKind.Primary }?.url
    // Logo 仅取 series/movie 级（即 detail.images），季/集级图片不参与 Logo 渲染。
    val logoUrl = detail.images.firstOrNull { it.kind == MediaImageKind.Logo }?.url

    Box(modifier = modifier) {
        if (backdropUrl != null) {
            AsyncMediaImage(
                url = backdropUrl,
                contentDescription = detail.title,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
        }

        val gradientColor = MaterialTheme.colorScheme.background
        Box(
            modifier = Modifier.fillMaxSize().drawWithCache {
                val brush = Brush.verticalGradient(
                    colors = listOf(Color.Transparent, gradientColor.copy(alpha = 0.6f), gradientColor),
                    startY = size.height * 0.35f,
                    endY = size.height,
                )
                onDrawBehind { drawRect(brush) }
            },
        )

        // 媒体名居中偏下：有 Logo 图片显示 Logo，否则纯文本标题。
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(horizontal = spacingL, vertical = spacingL),
            contentAlignment = Alignment.Center,
        ) {
            if (logoUrl != null) {
                AsyncMediaImage(
                    url = logoUrl,
                    contentDescription = detail.title,
                    modifier = Modifier.widthIn(max = 320.dp).height(96.dp),
                    contentScale = ContentScale.Fit,
                )
            } else {
                Text(
                    text = detail.title,
                    style = MaterialTheme.typography.headlineMedium,
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GenreRow(genres: List<String>, modifier: Modifier = Modifier) {
    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(spacingS),
        verticalArrangement = Arrangement.spacedBy(spacingXS),
    ) {
        genres.forEach { genre ->
            AssistChip(onClick = {}, label = { Text(genre) })
        }
    }
}

@Composable
private fun ActionRow(
    state: DetailsUiState.Content,
    onPlay: (MediaRef, Boolean) -> Unit,
    onSelectAudioTrack: (String?) -> Unit,
    onSelectSubtitleTrack: (String?) -> Unit,
    onSelectVideoTrack: (String?) -> Unit,
    onToggleFavorite: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tracks = state.tracks
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(spacingS),
    ) {
        PlayButton(
            button = state.playbackButton,
            onClick = { state.playbackTargetRef?.let { onPlay(it, true) } },
        )

        VerticalDivider(modifier = Modifier.height(32.dp))

        if (tracks != null) {
            // 视频轨选择器仅当视频轨 >1 时显示。
            if (tracks.video.size > 1) {
                TrackSelector(
                    label = "画质",
                    options = tracks.video.map { TrackOption(it.id, it.displayName ?: it.id) },
                    selectedId = state.selectedTracks.videoTrackId,
                    includeOff = false,
                    onSelect = onSelectVideoTrack,
                )
            }
            // 音轨选择器始终显示。
            TrackSelector(
                label = "音轨",
                options = tracks.audio.map { TrackOption(it.id, it.displayName ?: it.language ?: it.id) },
                selectedId = state.selectedTracks.audioTrackId,
                includeOff = false,
                onSelect = onSelectAudioTrack,
            )
            // 字幕轨选择器始终显示（含“关闭”）。
            TrackSelector(
                label = "字幕",
                options = tracks.subtitles.map { TrackOption(it.id, it.displayName ?: it.language ?: it.id) },
                selectedId = state.selectedTracks.subtitleTrackId,
                includeOff = true,
                onSelect = onSelectSubtitleTrack,
            )
        }

        Spacer(Modifier.width(spacingS))
        YanamixIconButton(
            onClick = onToggleFavorite,
            contentDescription = if (state.detail.isFavorite) "已收藏" else "收藏",
        ) {
            Text(text = if (state.detail.isFavorite) "♥" else "♡", style = MaterialTheme.typography.titleLarge)
        }
    }
}

@Composable
private fun PlayButton(
    button: PlaybackButtonState,
    onClick: () -> Unit,
) {
    Box {
        // 进度填充背景：按 position/duration 百分比，duration 缺失则不填。
        button.progressFraction?.let { fraction ->
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .clip(RoundedCornerShape(cornerRadiusM))
                    .fillMaxWidth(fraction)
                    .background(MaterialTheme.colorScheme.primaryContainer),
            )
        }
        YanamixButton(
            text = button.text,
            onClick = onClick,
            enabled = button.enabled,
        )
    }
}

private data class TrackOption(val id: String, val label: String)

@Composable
private fun TrackSelector(
    label: String,
    options: List<TrackOption>,
    selectedId: String?,
    includeOff: Boolean,
    onSelect: (String?) -> Unit,
) {
    if (options.isEmpty() && !includeOff) return
    val selectedLabel = options.firstOrNull { it.id == selectedId }?.label
        ?: if (includeOff && selectedId == null) "关闭" else "默认"
    var expanded by remember { mutableStateOf(false) }
    Box {
        AssistChip(
            onClick = { expanded = true },
            label = { Text("$label：$selectedLabel", maxLines = 1, overflow = TextOverflow.Ellipsis) },
        )
        YanamixDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
        ) {
            if (includeOff) {
                YanamixDropdownMenuItem(
                    text = "关闭",
                    onClick = {
                        expanded = false
                        onSelect(null)
                    },
                )
            }
            options.forEach { option ->
                YanamixDropdownMenuItem(
                    text = option.label,
                    onClick = {
                        expanded = false
                        onSelect(option.id)
                    },
                )
            }
        }
    }
}

@Composable
private fun EpisodeRail(
    episodes: List<EpisodeSummary>,
    onPlay: (me.paxton.yanamix.domain.id.MediaId) -> Unit,
    contentPadding: PaddingValues,
) {
    LazyRow(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = contentPadding,
        horizontalArrangement = Arrangement.spacedBy(spacingM),
    ) {
        items(episodes, key = { it.id.value }) { episode ->
            EpisodeCard(episode = episode, onClick = { onPlay(episode.id) })
        }
    }
}

@Composable
private fun EpisodeCard(
    episode: EpisodeSummary,
    onClick: () -> Unit,
) {
    val thumbUrl = episode.images.firstOrNull { it.kind == MediaImageKind.Primary }?.url
    Column(
        modifier = Modifier
            .width(200.dp)
            .clip(RoundedCornerShape(cornerRadiusM))
            .clickable(onClick = onClick),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(112.dp)
                .clip(RoundedCornerShape(cornerRadiusM))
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
            // InProgress：进度条 + 剩余时间。
            val state = episode.watchedState
            if (state?.status == WatchStatus.InProgress) {
                state.progressFraction()?.let { fraction ->
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .fillMaxWidth(fraction)
                            .height(3.dp)
                            .background(MaterialTheme.colorScheme.primary),
                    )
                }
            } else if (state?.status == WatchStatus.Watched) {
                Text(
                    text = "已播放",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(spacingXS)
                        .background(Color.Black.copy(alpha = 0.5f), RoundedCornerShape(cornerRadiusM))
                        .padding(horizontal = spacingXS),
                )
            }
        }
        Text(
            text = episode.episodeTitle(),
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = spacingXS),
        )
        val subtitle = buildList {
            episode.runtime?.let { add(it.formatClock()) }
            episode.remainingLabel()?.let { add(it) }
        }
        if (subtitle.isNotEmpty()) {
            Text(
                text = subtitle.joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun SeasonRail(
    seasons: List<SeasonSummary>,
    selectedSeasonNumber: Int?,
    onSelectSeason: (Int?) -> Unit,
    contentPadding: PaddingValues,
) {
    LazyRow(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = contentPadding,
        horizontalArrangement = Arrangement.spacedBy(spacingM),
    ) {
        items(seasons, key = { it.id.value }) { season ->
            SeasonCard(
                season = season,
                selected = season.seasonNumber == selectedSeasonNumber,
                onClick = { onSelectSeason(season.seasonNumber) },
            )
        }
    }
}

@Composable
private fun SeasonCard(
    season: SeasonSummary,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val posterUrl = season.images.firstOrNull { it.kind == MediaImageKind.Primary }?.url
    val borderColor = if (selected) MaterialTheme.colorScheme.primary else Color.Transparent
    Column(modifier = Modifier.width(120.dp).clickable(onClick = onClick)) {
        Box(
            modifier = Modifier
                .width(120.dp)
                .height(180.dp)
                .clip(RoundedCornerShape(cornerRadiusM))
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .drawWithCache {
                    onDrawWithContent {
                        drawContent()
                        if (selected) {
                            drawRect(
                                color = borderColor,
                                style = androidx.compose.ui.graphics.drawscope.Stroke(width = 6f),
                            )
                        }
                    }
                },
        ) {
            if (posterUrl != null) {
                AsyncMediaImage(
                    url = posterUrl,
                    contentDescription = season.title,
                    modifier = Modifier.matchParentSize(),
                    contentScale = ContentScale.Crop,
                )
            }
        }
        Text(
            text = season.title,
            style = MaterialTheme.typography.bodyMedium,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = spacingXS),
        )
    }
}

@Composable
private fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(text = text, style = MaterialTheme.typography.titleMedium, modifier = modifier)
}

private fun EpisodeSummary.episodeTitle(): String {
    val number = episodeNumber?.let { "$it. " }.orEmpty()
    return "$number$title"
}

private fun EpisodeSummary.remainingLabel(): String? {
    val state = watchedState ?: return null
    if (state.status != WatchStatus.InProgress) return null
    val pos = state.position ?: return null
    val duration = pos.duration ?: return null
    val remaining = duration - pos.position
    if (remaining <= Duration.ZERO) return null
    return "剩 ${remaining.formatClock()}"
}

private fun me.paxton.yanamix.domain.playback.WatchedState.progressFraction(): Float? {
    val pos = position ?: return null
    val duration = pos.duration ?: return null
    if (duration.inWholeMilliseconds <= 0) return null
    return (pos.position.inWholeMilliseconds.toFloat() / duration.inWholeMilliseconds.toFloat())
        .coerceIn(0f, 1f)
}

private fun formatRating(value: Double): String {
    val rounded = (value * 10).toLong() / 10.0
    return rounded.toString()
}

private fun Duration.formatClock(): String {
    val totalSeconds = inWholeSeconds
    val h = totalSeconds / 3600
    val m = (totalSeconds % 3600) / 60
    val s = totalSeconds % 60
    return if (h > 0) "${h}:${m.toString().padStart(2, '0')}:${s.toString().padStart(2, '0')}"
    else "${m}:${s.toString().padStart(2, '0')}"
}
