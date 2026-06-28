package me.paxton.yanamix.videoplayer.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import kotlinx.coroutines.launch
import kotlin.time.Duration
import me.paxton.yanamix.ui.foundation.state.EmptyState
import me.paxton.yanamix.ui.foundation.state.ErrorState
import me.paxton.yanamix.videoplayer.api.MediaPlayer
import me.paxton.yanamix.videoplayer.api.PlayerBufferingState
import me.paxton.yanamix.videoplayer.api.PlayerError
import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerResult
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.SelectedTrackState

/**
 * 平台特定的播放器 Surface 内容实现
 *
 * - Android 端：使用 Box { SurfaceView + PlayerOverlayContent } 叠加布局
 * - 桌面端：mpv child window 留在应用页面区域，控制层用透明 overlay 叠加并跟随页面 bounds
 */
@Composable
internal expect fun PlatformPlayerSurfaceContent(
    player: MediaPlayer,
    media: PlayerMedia,
    state: PlayerState,
    position: PlayerPosition,
    buffering: PlayerBufferingState,
    tracks: PlayerTracks,
    selected: SelectedTrackState,
    commandError: PlayerError?,
    hasRenderedFirstFrame: Boolean,
    onSurfaceError: (PlayerError) -> Unit,
    onExit: () -> Unit,
    onPlayPause: () -> Unit,
    onSeek: (Duration) -> Unit,
    onStop: () -> Unit,
    onVideoSelected: (me.paxton.yanamix.videoplayer.api.PlayerVideoTrack) -> Unit,
    onAudioSelected: (me.paxton.yanamix.videoplayer.api.PlayerAudioTrack) -> Unit,
    onSubtitleSelected: (me.paxton.yanamix.videoplayer.api.PlayerSubtitleTrack?) -> Unit,
    onSourceSelected: (me.paxton.yanamix.videoplayer.api.PlayerMediaSource) -> Unit,
    onToggleStats: (() -> Unit)?,
    isFullscreen: Boolean,
    onToggleFullscreen: (() -> Unit)?,
    logoUrl: String?,
)

@Composable
fun VideoPlayerUi(
    player: MediaPlayer,
    media: PlayerMedia?,
    onExit: () -> Unit,
    modifier: Modifier = Modifier,
    isFullscreen: Boolean = false,
    onToggleFullscreen: (() -> Unit)? = null,
) {
    val playerState by player.state.collectAsState()
    val coroutineScope = rememberCoroutineScope()
    val initialDuration = media?.duration
    val initialSources = media?.sources.orEmpty()
    val initialTracks = remember(media) { media?.tracks ?: PlayerTracks() }

    var position by remember(media) { mutableStateOf(PlayerPosition(Duration.ZERO, initialDuration)) }
    var buffering by remember { mutableStateOf(PlayerBufferingState(isBuffering = false)) }
    var tracks by remember(media) { mutableStateOf(initialTracks) }
    var selected by remember(media) {
        mutableStateOf(
            initialSources.firstOrNull()?.selectedTracks
                ?: SelectedTrackState(sourceId = initialSources.firstOrNull()?.id),
        )
    }
    var playerError by remember { mutableStateOf<PlayerError?>(null) }
    var commandError by remember { mutableStateOf<PlayerError?>(null) }
    // True once the backend reports its first rendered frame for the current media. Distinct from the
    // Playing state (mpv reports Playing at file-loaded, before its video output is configured). The
    // desktop fullscreen overlay masks mpv's stale embedded-size swapchain until this flips true.
    var hasRenderedFirstFrame by remember(media) { mutableStateOf(false) }

    LaunchedEffect(player) {
        var surfaceAutoplayStarted = false
        player.events.collect { event ->
            when (event) {
                is PlayerEvent.PositionChanged -> position = position.withRetainedDuration(event.position)
                is PlayerEvent.BufferingChanged -> buffering = event.buffering
                is PlayerEvent.TracksChanged -> {
                    tracks = event.tracks
                    selected = event.selected
                }
                is PlayerEvent.SourceChanged -> selected = selected.copy(sourceId = event.sourceId)
                is PlayerEvent.SeekCompleted -> position = position.withRetainedDuration(event.position)
                is PlayerEvent.PauseCheckpoint -> position = position.withRetainedDuration(event.position)
                is PlayerEvent.ErrorOccurred -> playerError = event.error
                PlayerEvent.PlaybackCompleted -> commandError = null
                PlayerEvent.FirstFrameRendered -> hasRenderedFirstFrame = true
                is PlayerEvent.StateChanged -> {
                    // A new load restarts the render lifecycle; re-arm the first-frame gate so the
                    // fullscreen mask covers the next load's stale swapchain until its first frame.
                    if (event.to == PlayerState.Loading) hasRenderedFirstFrame = false
                }
                is PlayerEvent.SurfaceChanged -> {
                    if (event.handle != null && !surfaceAutoplayStarted && player.state.value != PlayerState.Playing) {
                        surfaceAutoplayStarted = true
                        when (val result = player.play()) {
                            is PlayerResult.Success -> commandError = null
                            is PlayerResult.Failure -> commandError = result.error
                        }
                    }
                }
            }
        }
    }

    fun runCommand(command: suspend MediaPlayer.() -> PlayerResult<Unit>) {
        coroutineScope.launch {
            when (val result = player.command()) {
                is PlayerResult.Success -> commandError = null
                is PlayerResult.Failure -> commandError = result.error
            }
        }
    }

    Surface(
        modifier = modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
    ) {
        when {
            media == null -> EmptyState(message = "未准备播放媒体")
            playerState == PlayerState.Error -> ErrorState(
                message = playerError?.message ?: commandError?.message ?: "播放器发生错误",
            )
            else -> PlatformPlayerSurfaceContent(
                player = player,
                media = media,
                state = playerState,
                position = position,
                buffering = buffering,
                tracks = tracks,
                selected = selected,
                commandError = commandError,
                hasRenderedFirstFrame = hasRenderedFirstFrame,
                onSurfaceError = { error ->
                    playerError = error
                    commandError = error
                },
                onExit = onExit,
                onPlayPause = {
                    if (playerState == PlayerState.Playing) {
                        runCommand { pause() }
                    } else {
                        runCommand { play() }
                    }
                },
                onSeek = { seekPosition ->
                    runCommand { seek(PlayerPosition(seekPosition, position.duration)) }
                },
                onStop = { runCommand { stop() } },
                onVideoSelected = { track -> runCommand { selectVideoTrack(track.id) } },
                onAudioSelected = { track -> runCommand { selectAudioTrack(track.id) } },
                onSubtitleSelected = { track -> runCommand { selectSubtitleTrack(track?.id) } },
                onSourceSelected = { source -> runCommand { selectSource(source.id) } },
                onToggleStats = if (player.capabilities.supportsStatsOverlay) {
                    { runCommand { toggleStatsOverlay() } }
                } else {
                    null
                },
                isFullscreen = isFullscreen,
                onToggleFullscreen = onToggleFullscreen,
                logoUrl = media.logoUrl,
            )
        }
    }
}

// Keeps a once-known total duration when a later position event reports a null one. mpv emits
// `time-pos` updates before (and during buffering/seek, around) the `duration` property settling, so a
// raw assignment would blank the timeline's end time and disable the slider. Buffering must not strip
// already-resolved overlay state, so the previous non-null duration is retained.
private fun PlayerPosition.withRetainedDuration(next: PlayerPosition): PlayerPosition =
    if (next.duration == null && duration != null) next.copy(duration = duration) else next
