package me.paxton.yanamix.feature.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.ui.foundation.component.MediaPoster
import me.paxton.yanamix.ui.foundation.component.SectionHeader
import me.paxton.yanamix.ui.foundation.component.YanamixActionSurface
import me.paxton.yanamix.ui.foundation.component.YanamixList
import me.paxton.yanamix.ui.foundation.component.YanamixMediaRail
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
            sections = state.sections,
            onMediaClick = onMediaClick,
        )
    }
}

@Composable
private fun LibraryContent(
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
