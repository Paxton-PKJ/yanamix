package me.paxton.yanamix.feature.library

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.media.MediaImageKind
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.ui.foundation.component.MediaPoster
import me.paxton.yanamix.ui.foundation.component.SectionHeader
import me.paxton.yanamix.ui.foundation.component.YanamixActionSurface
import me.paxton.yanamix.ui.foundation.component.YanamixIconButton
import me.paxton.yanamix.ui.foundation.component.YanamixList
import me.paxton.yanamix.ui.foundation.component.YanamixMediaRail
import me.paxton.yanamix.ui.foundation.image.AsyncMediaImage
import me.paxton.yanamix.ui.foundation.state.EmptyState
import me.paxton.yanamix.ui.foundation.state.ErrorState
import me.paxton.yanamix.ui.foundation.state.LoadingState
import me.paxton.yanamix.ui.foundation.theme.spacingL
import me.paxton.yanamix.ui.foundation.theme.spacingS

@Composable
fun LibraryScreen(
    state: LibraryUiState,
    onRetry: () -> Unit,
    onMediaClick: (MediaRef) -> Unit,
) {
    when (state) {
        is LibraryUiState.Loading -> LoadingState(message = "正在加载媒体库…")
        is LibraryUiState.Error -> ErrorState(message = state.message, onRetry = onRetry)
        is LibraryUiState.Empty -> EmptyState(message = "媒体库为空")
        is LibraryUiState.Content -> LibraryContent(
            latestItems = state.latestItems,
            sections = state.sections,
            onMediaClick = onMediaClick,
        )
    }
}

@Composable
private fun LibraryContent(
    latestItems: List<MediaItem>,
    sections: List<LibrarySection>,
    onMediaClick: (MediaRef) -> Unit,
) {
    YanamixList {
        item {
            Text(
                text = "媒体库",
                style = MaterialTheme.typography.headlineMedium,
                modifier = Modifier.padding(horizontal = spacingL, vertical = 12.dp),
            )
        }

        if (latestItems.isNotEmpty()) {
            item {
                RecommendationCarousel(
                    items = latestItems,
                    onMediaClick = onMediaClick,
                )
            }
        }

        sections.forEach { section ->
            item {
                SectionHeader(
                    title = section.library.name,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            item {
                MediaRow(
                    items = section.items,
                    onMediaClick = onMediaClick,
                )
            }
        }
    }
}

@Composable
private fun RecommendationCarousel(
    items: List<MediaItem>,
    onMediaClick: (MediaRef) -> Unit,
) {
    val listState = rememberLazyListState()
    val interactionSource = remember { MutableInteractionSource() }
    val isHovered by interactionSource.collectIsHoveredAsState()

    val canScrollBack by remember {
        derivedStateOf { listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0 }
    }
    val canScrollForward by remember {
        derivedStateOf {
            val lastItem = listState.layoutInfo.visibleItemsInfo.lastOrNull() ?: return@derivedStateOf true
            lastItem.index < items.lastIndex
        }
    }
    val scope = rememberCoroutineScope()

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = spacingS),
        contentAlignment = Alignment.Center,
    ) {
        // Background carousel with backdrop images
        LazyRow(
            state = listState,
            modifier = Modifier
                .fillMaxWidth()
                .height(220.dp),
            contentPadding = PaddingValues(horizontal = spacingL),
            horizontalArrangement = Arrangement.spacedBy(spacingS),
        ) {
            items(items.size, key = { items[it].ref.mediaId.value }) { index ->
                val media = items[index]
                RecommendationCard(
                    media = media,
                    onClick = { onMediaClick(media.ref) },
                )
            }
        }

        // Left arrow — visible only on hover and when can scroll back
        AnimatedVisibility(
            visible = isHovered && canScrollBack,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.CenterStart),
        ) {
            CarouselArrowButton(
                direction = CarouselDirection.LEFT,
                onClick = {
                    val targetIndex = (listState.firstVisibleItemIndex - 1).coerceAtLeast(0)
                    scope.launch { listState.animateScrollToItem(targetIndex) }
                },
            )
        }

        // Right arrow — visible only on hover and when can scroll forward
        AnimatedVisibility(
            visible = isHovered && canScrollForward,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.CenterEnd),
        ) {
            CarouselArrowButton(
                direction = CarouselDirection.RIGHT,
                onClick = {
                    val targetIndex = (listState.firstVisibleItemIndex + 1).coerceAtMost(items.lastIndex)
                    scope.launch { listState.animateScrollToItem(targetIndex) }
                },
            )
        }
    }
}

@Composable
private fun RecommendationCard(
    media: MediaItem,
    onClick: () -> Unit,
) {
    val backdropUrl = media.images
        .firstOrNull { it.kind == MediaImageKind.Backdrop }
        ?.url
        ?: media.images.firstOrNull()?.url

    YanamixActionSurface(
        onClick = onClick,
        contentDescription = media.title,
        color = MaterialTheme.colorScheme.surface,
        contentPadding = PaddingValues(0.dp),
    ) {
        Box(
            modifier = Modifier
                .width(320.dp)
                .height(200.dp)
                .clip(MaterialTheme.shapes.medium),
        ) {
            if (backdropUrl != null) {
                AsyncMediaImage(
                    url = backdropUrl,
                    contentDescription = media.title,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                )
            }

            // Gradient overlay at the bottom for text readability
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                Color.Transparent,
                                Color.Black.copy(alpha = 0.7f),
                            ),
                            startY = 0.3f,
                        ),
                    ),
            )

            // Title and type label
            Text(
                text = media.title,
                style = MaterialTheme.typography.titleMedium,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(spacingS),
            )
        }
    }
}

private enum class CarouselDirection { LEFT, RIGHT }

@Composable
private fun CarouselArrowButton(
    direction: CarouselDirection,
    onClick: () -> Unit,
) {
    val icon = when (direction) {
        CarouselDirection.LEFT -> Icons.Filled.ChevronLeft
        CarouselDirection.RIGHT -> Icons.Filled.ChevronRight
    }
    val contentDesc = when (direction) {
        CarouselDirection.LEFT -> "上一页"
        CarouselDirection.RIGHT -> "下一页"
    }

    Box(
        modifier = Modifier
            .padding(horizontal = spacingS)
            .clip(CircleShape)
            .background(Color.Black.copy(alpha = 0.5f)),
    ) {
        YanamixIconButton(
            onClick = onClick,
            contentDescription = contentDesc,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = Color.White,
            )
        }
    }
}

@Composable
private fun MediaRow(
    items: List<MediaItem>,
    onMediaClick: (MediaRef) -> Unit,
) {
    if (items.isEmpty()) {
        Text(
            text = "此媒体库中没有内容",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = spacingL, vertical = 8.dp),
        )
        return
    }

    YanamixMediaRail(
        horizontalArrangement = Arrangement.spacedBy(spacingS),
    ) {
        items(items.size, key = { items[it].ref.mediaId.value }) { index ->
            val media = items[index]
            YanamixActionSurface(
                onClick = { onMediaClick(media.ref) },
                contentDescription = media.title,
                color = MaterialTheme.colorScheme.surface,
                contentPadding = PaddingValues(0.dp),
            ) {
                MediaPoster(
                    images = media.images,
                    title = media.title,
                    subtitle = media.type.name,
                )
            }
        }
    }
}
