package me.paxton.yanamix.feature.librarybrowser

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.unit.dp
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.media.GenreRef
import me.paxton.yanamix.domain.media.TagRef

@Composable
fun LibraryBrowserRoute(
    holder: LibraryBrowserStateHolder,
    onMediaClick: (MediaRef) -> Unit,
    onWatchHistoryClick: (MediaRef, MediaRef?) -> Unit,
    onGenreClick: (GenreRef) -> Unit,
    onTagClick: (TagRef) -> Unit,
    onFolderClick: (MediaRef, String) -> Unit,
    contentPadding: PaddingValues = PaddingValues(0.dp),
) {
    val state by holder.state.collectAsState()

    LibraryBrowserScreen(
        state = state,
        onTabSelected = { holder.selectTab(it) },
        onRetry = { holder.retry() },
        onRefresh = { holder.forceRefresh() },
        onMediaClick = onMediaClick,
        onWatchHistoryClick = onWatchHistoryClick,
        onGenreClick = onGenreClick,
        onTagClick = onTagClick,
        onFolderClick = onFolderClick,
        onDisplayStyleChange = holder::updateDisplayStyle,
        onFilterChange = holder::updateFilter,
        contentPadding = contentPadding,
    )
}

@Composable
fun MediaListRoute(
    holder: MediaListStateHolder,
    onMediaClick: (MediaRef) -> Unit,
    contentPadding: PaddingValues = PaddingValues(0.dp),
) {
    val state by holder.state.collectAsState()

    MediaListScreen(
        state = state,
        onRetry = { holder.retry() },
        onRefresh = { holder.forceRefresh() },
        onMediaClick = onMediaClick,
        onDisplayStyleChange = holder::updateDisplayStyle,
        onFilterChange = holder::updateFilter,
        contentPadding = contentPadding,
    )
}
