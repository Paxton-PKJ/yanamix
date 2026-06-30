package me.paxton.yanamix.feature.library

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.server.ServerProfile

@Composable
fun LibraryRoute(
    holder: LibraryStateHolder,
    server: ServerProfile,
    topStartInset: Dp = 0.dp,
    topAnchor: Dp = 0.dp,
    onMediaClick: (MediaRef) -> Unit,
    onWatchHistoryClick: (MediaRef, MediaRef?) -> Unit,
    onLibraryClick: (LibrarySummary) -> Unit,
    contentPadding: PaddingValues = PaddingValues(0.dp),
) {
    val state by holder.state.collectAsState()

    LibraryScreen(
        state = state,
        server = server,
        topStartInset = topStartInset,
        topAnchor = topAnchor,
        onRetry = { holder.retry() },
        onMediaClick = onMediaClick,
        onWatchHistoryClick = onWatchHistoryClick,
        onLibraryClick = onLibraryClick,
        contentPadding = contentPadding,
    )
}
