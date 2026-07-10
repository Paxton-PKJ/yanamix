package me.paxton.yanamix.feature.librarybrowser

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.unit.dp
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.media.GenreRef

@Composable
fun LibraryBrowserRoute(
    holder: LibraryBrowserStateHolder,
    onMediaClick: (MediaRef) -> Unit,
    onGenreClick: (GenreRef) -> Unit,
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
        onGenreClick = onGenreClick,
        onFolderClick = onFolderClick,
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
        contentPadding = contentPadding,
    )
}
