package me.paxton.yanamix.feature.library

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.unit.dp
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.media.LibrarySummary

@Composable
fun LibraryRoute(
    holder: LibraryStateHolder,
    onMediaClick: (MediaRef) -> Unit,
    onWatchHistoryClick: (MediaRef, MediaRef?) -> Unit,
    onLibraryClick: (LibrarySummary) -> Unit,
    contentPadding: PaddingValues = PaddingValues(0.dp),
) {
    val state by holder.state.collectAsState()

    LibraryScreen(
        state = state,
        onRetry = { holder.retry() },
        onMediaClick = onMediaClick,
        onWatchHistoryClick = onWatchHistoryClick,
        onLibraryClick = onLibraryClick,
        contentPadding = contentPadding,
    )
}
