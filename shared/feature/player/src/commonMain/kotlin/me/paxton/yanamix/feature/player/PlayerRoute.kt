package me.paxton.yanamix.feature.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import me.paxton.yanamix.data.playback.PlaybackPrepareRequest
import me.paxton.yanamix.data.playback.PlaybackUseCase
import me.paxton.yanamix.data.playback.PreparedPlayback
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.ui.foundation.state.ErrorState
import me.paxton.yanamix.ui.foundation.state.LoadingState
import me.paxton.yanamix.videoplayer.api.MediaPlayer
import me.paxton.yanamix.videoplayer.api.MediaPlayerFactory
import me.paxton.yanamix.videoplayer.api.PlayerResult
import me.paxton.yanamix.videoplayer.ui.VideoPlayerUi

@Composable
fun PlayerRoute(
    mediaRef: MediaRef,
    resume: Boolean,
    playbackUseCase: PlaybackUseCase,
    playerFactory: MediaPlayerFactory,
    onExit: () -> Unit,
) {
    var prepared by remember { mutableStateOf<PreparedPlayback?>(null) }
    var player by remember { mutableStateOf<MediaPlayer?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(mediaRef) {
        when (val result = playbackUseCase.prepare(PlaybackPrepareRequest(mediaRef, resume))) {
            is DomainResult.Success -> {
                val pb = result.value
                prepared = pb
                val p = playerFactory.createPlayer()
                when (p.load(pb.media)) {
                    is PlayerResult.Success -> { player = p }
                    is PlayerResult.Failure -> { error = "加载媒体失败" }
                }
            }
            is DomainResult.Failure -> {
                error = result.error.message
            }
        }
    }

    when {
        error != null -> ErrorState(
            message = error!!,
            onRetry = { onExit() },
        )
        player != null && prepared != null -> {
            VideoPlayerUi(
                player = player!!,
                media = prepared!!.media,
                onExit = onExit,
            )
        }
        else -> LoadingState(message = "正在准备播放…")
    }
}
