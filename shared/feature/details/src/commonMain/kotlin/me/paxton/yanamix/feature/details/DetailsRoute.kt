package me.paxton.yanamix.feature.details

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.unit.dp
import me.paxton.yanamix.data.playback.PlaybackUseCase
import me.paxton.yanamix.data.playback.ResolvePlaybackTargetUseCase
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.domain.repository.TrackSelectionRepository

@Composable
fun DetailsRoute(
    mediaRef: MediaRef,
    playbackTargetRef: MediaRef? = null,
    mediaRepo: MediaRepository,
    playbackUseCase: PlaybackUseCase,
    resolvePlaybackTargetUseCase: ResolvePlaybackTargetUseCase,
    trackSelectionRepository: TrackSelectionRepository,
    onPlay: (MediaRef, Boolean) -> Unit,
    onPersonClick: (PersonRef) -> Unit,
    onBack: () -> Unit,
    contentPadding: PaddingValues = PaddingValues(0.dp),
) {
    val scope = rememberCoroutineScope()
    val holder = remember(mediaRef, playbackTargetRef) {
        DetailsStateHolder(
            mediaRepo = mediaRepo,
            playbackUseCase = playbackUseCase,
            resolvePlaybackTargetUseCase = resolvePlaybackTargetUseCase,
            trackSelectionRepository = trackSelectionRepository,
            ref = mediaRef,
            requestedPlaybackTargetRef = playbackTargetRef,
            scope = scope,
        )
    }
    val state by holder.state.collectAsState()

    DetailsScreen(
        state = state,
        onRetry = { holder.retry() },
        onPlay = onPlay,
        onPersonClick = onPersonClick,
        onSelectSeason = { holder.selectSeason(it) },
        onSelectAudioTrack = { holder.selectAudioTrack(it) },
        onSelectSubtitleTrack = { holder.selectSubtitleTrack(it) },
        onSelectSource = { holder.selectSource(it) },
        onToggleFavorite = { holder.toggleFavorite() },
        onClearFavoriteError = { holder.clearFavoriteError() },
        onBack = onBack,
        contentPadding = contentPadding,
    )
}
