package me.paxton.yanamix.feature.library

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.domain.server.ServerProfile

@Composable
fun LibraryRoute(
    mediaRepo: MediaRepository,
    activeServer: ServerProfile,
    onMediaClick: (MediaRef) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val holder = remember(mediaRepo, activeServer.id) {
        LibraryStateHolder(mediaRepo, activeServer.id, scope)
    }
    val state by holder.state.collectAsState()

    LibraryScreen(
        state = state,
        onRetry = { holder.retry() },
        onMediaClick = onMediaClick,
    )
}
