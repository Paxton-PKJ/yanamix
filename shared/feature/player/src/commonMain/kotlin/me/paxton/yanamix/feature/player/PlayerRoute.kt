package me.paxton.yanamix.feature.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.paxton.yanamix.data.playback.PlaybackPrepareRequest
import me.paxton.yanamix.data.playback.PlaybackUseCase
import me.paxton.yanamix.data.playback.PreparedPlayback
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.repository.TrackSelectionRepository
import me.paxton.yanamix.ui.foundation.state.ErrorState
import me.paxton.yanamix.ui.foundation.state.LoadingState
import me.paxton.yanamix.videoplayer.api.MediaPlayer
import me.paxton.yanamix.videoplayer.api.MediaPlayerFactory
import me.paxton.yanamix.videoplayer.api.PlayerError
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerResult
import me.paxton.yanamix.videoplayer.ui.VideoPlayerUi

@Composable
fun PlayerRoute(
    mediaRef: MediaRef,
    resume: Boolean,
    playbackUseCase: PlaybackUseCase,
    playerFactory: MediaPlayerFactory,
    trackSelectionRepository: TrackSelectionRepository,
    onExit: () -> Unit,
    isFullscreen: Boolean = false,
    onToggleFullscreen: (() -> Unit)? = null,
) {
    var prepared by remember { mutableStateOf<PreparedPlayback?>(null) }
    var player by remember { mutableStateOf<MediaPlayer?>(null) }
    var eventBridge by remember { mutableStateOf<PlayerPlaybackEventBridge?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val coroutineScope = rememberCoroutineScope()

    LaunchedEffect(mediaRef, resume) {
        prepared = null
        player = null
        eventBridge = null
        error = null
        when (val result = playbackUseCase.prepare(PlaybackPrepareRequest(mediaRef, resume))) {
            is DomainResult.Success -> {
                val pb = result.value
                val p = playerFactory.createPlayer()
                when (val loadResult = p.load(pb.media)) {
                    is PlayerResult.Success -> {
                        val seekFailure = pb.resumePosition?.let { resumePosition ->
                            when (val seekResult = p.seek(PlayerPosition(resumePosition.position, pb.media.duration))) {
                                is PlayerResult.Success -> null
                                is PlayerResult.Failure -> seekResult.error.displayMessage()
                            }
                        }
                        if (seekFailure != null) {
                            playbackUseCase.close(pb.session)
                            p.release()
                            error = seekFailure
                        } else {
                            prepared = pb
                            player = p
                        }
                    }
                    is PlayerResult.Failure -> {
                        playbackUseCase.close(pb.session)
                        p.release()
                        error = loadResult.error.displayMessage()
                    }
                }
            }
            is DomainResult.Failure -> {
                error = result.error.message
            }
        }
    }

    LaunchedEffect(player, prepared) {
        val activePlayer = player ?: return@LaunchedEffect
        val activePrepared = prepared ?: return@LaunchedEffect
        val bridge = PlayerPlaybackEventBridge(
            playbackUseCase = playbackUseCase,
            session = activePrepared.session,
            ref = mediaRef,
            trackSelectionRepository = trackSelectionRepository,
            initialPosition = activePrepared.resumePosition?.position ?: kotlin.time.Duration.ZERO,
        )
        eventBridge = bridge
        try {
            activePlayer.events.collect { event ->
                when (val result = bridge.onEvent(event)) {
                    is DomainResult.Success -> Unit
                    is DomainResult.Failure -> error = result.error.message
                }
            }
        } finally {
            withContext(NonCancellable) {
                bridge.close()
                activePlayer.release()
            }
            if (eventBridge == bridge) eventBridge = null
        }
    }

    fun exitPlayer() {
        coroutineScope.launch {
            eventBridge?.close()
            onExit()
        }
    }

    when {
        error != null -> ErrorState(
            message = error!!,
            onRetry = { exitPlayer() },
        )
        player != null && prepared != null -> {
            VideoPlayerUi(
                player = player!!,
                media = prepared!!.media,
                onExit = { exitPlayer() },
                isFullscreen = isFullscreen,
                onToggleFullscreen = onToggleFullscreen,
            )
        }
        else -> LoadingState(message = "正在准备播放…")
    }
}

private fun PlayerError.displayMessage(): String {
    val cause = when (this) {
        is PlayerError.BackendFailure -> cause
        is PlayerError.MediaLoadFailed -> cause
        is PlayerError.PlaybackFailed -> cause
        is PlayerError.SurfaceBindingFailed -> cause
        is PlayerError.InvalidState,
        is PlayerError.UnsupportedOperation,
        -> null
    }
    return if (cause.isNullOrBlank()) message else "$message\n$cause"
}
