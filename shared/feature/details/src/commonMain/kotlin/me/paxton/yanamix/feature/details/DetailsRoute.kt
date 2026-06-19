package me.paxton.yanamix.feature.details

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.unit.dp
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.repository.MediaRepository

@Composable
fun DetailsRoute(
    mediaRef: MediaRef,
    mediaRepo: MediaRepository,
    onPlay: (MediaRef, Boolean) -> Unit,
    onBack: () -> Unit,
    contentPadding: PaddingValues = PaddingValues(0.dp),
) {
    val scope = rememberCoroutineScope()
    val holder = remember(mediaRef) {
        DetailsStateHolder(mediaRepo, mediaRef, scope)
    }
    val state by holder.state.collectAsState()

    DetailsScreen(
        state = state,
        onRetry = { holder.retry() },
        onPlay = onPlay,
        onToggleFavorite = { holder.toggleFavorite() },
        onClearFavoriteError = { holder.clearFavoriteError() },
        onBack = onBack,
        contentPadding = contentPadding,
    )
}
