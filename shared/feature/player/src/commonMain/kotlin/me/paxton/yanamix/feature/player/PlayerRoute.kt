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
import me.paxton.yanamix.ui.foundation.theme.DarkColorScheme
import me.paxton.yanamix.ui.foundation.theme.YanamixTheme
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
    // startPosition：非空时从该位置起播（章节点播），优先于服务端续播位置；null 时沿用原续播逻辑。
    startPosition: kotlin.time.Duration? = null,
) {
    var prepared by remember { mutableStateOf<PreparedPlayback?>(null) }
    var player by remember { mutableStateOf<MediaPlayer?>(null) }
    var eventBridge by remember { mutableStateOf<PlayerPlaybackEventBridge?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val coroutineScope = rememberCoroutineScope()

    LaunchedEffect(mediaRef, resume, startPosition) {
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
                        // 章节点播：startPosition 非空时优先从该位置起播，覆盖服务端续播位置；
                        // null 时沿用 prepare 返回的 resumePosition（原续播逻辑，不改动）。
                        val targetSeekPosition = startPosition ?: pb.resumePosition?.position
                        val seekFailure = targetSeekPosition?.let { seekPosition ->
                            when (val seekResult = p.seek(PlayerPosition(seekPosition, pb.media.duration))) {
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

    // 播放页强制深色（沉浸式），不受全局主题模式 / 场景动态主题影响，退出播放页自然恢复外层主题。
    // 见 ADR-0031 §4.1。
    YanamixTheme(colorScheme = DarkColorScheme) {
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
                )
            }
            else -> LoadingState(message = "正在准备播放…")
        }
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
