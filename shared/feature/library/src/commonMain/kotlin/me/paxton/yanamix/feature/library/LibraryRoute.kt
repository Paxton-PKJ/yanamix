package me.paxton.yanamix.feature.library

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import me.paxton.yanamix.domain.id.MediaRef

@Composable
fun LibraryRoute(
    holder: LibraryStateHolder,
    onMediaClick: (MediaRef) -> Unit,
) {
    val state by holder.state.collectAsState()

    LibraryScreen(
        state = state,
        onRetry = { holder.retry() },
        onMediaClick = onMediaClick,
    )
}
