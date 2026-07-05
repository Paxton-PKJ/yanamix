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
import androidx.compose.runtime.rememberUpdatedState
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
    episodeLabel: String?,
    showEpisodeNavigation: Boolean,
    onPlayPrevious: (() -> Unit)?,
    onPlayNext: (() -> Unit)?,
    episodeContext: me.paxton.yanamix.videoplayer.api.PlayerEpisodeContext?,
    onPlayEpisode: ((String) -> Unit)?,
    danmakuContent: (@Composable () -> Unit)?,
    danmakuPanelContent: (@Composable () -> Unit)?,
)

@Composable
fun VideoPlayerUi(
    player: MediaPlayer,
    media: PlayerMedia?,
    onExit: () -> Unit,
    modifier: Modifier = Modifier,
    isFullscreen: Boolean = false,
    onToggleFullscreen: (() -> Unit)? = null,
    // Forces the buffering spinner on regardless of the player's own state. The host raises it during
    // an episode switch, where the old file is stopped and the new one not yet loaded — the player
    // would otherwise read Stopped and show nothing during the prepare() network window.
    loadingOverride: Boolean = false,
    onPlayEpisode: ((String) -> Unit)? = null,
    danmakuContent: (@Composable () -> Unit)? = null,
    danmakuPanelContent: (@Composable () -> Unit)? = null,
) {
    val playerState by player.state.collectAsState()
    val coroutineScope = rememberCoroutineScope()

    // 正在播放（含缓冲）时阻止系统休眠 / 锁屏 / 熄屏；暂停、停止、错误或离开播放器时释放。
    KeepScreenAwake(
        active = playerState == PlayerState.Playing || playerState == PlayerState.Buffering,
    )

    // Per-episode UI state is owned solely by the event collector below, NOT re-keyed on `media`.
    // The collector is a long-lived LaunchedEffect(player) that survives an in-place episode switch
    // (the player instance is reused). If these states were remember(media), the switch would hand the
    // composition fresh MutableState objects while the still-running collector kept writing the old
    // ones — freezing the progress bar, track selector, elapsed time and the fullscreen first-frame
    // gate at their reset values. Instead the collector resets them on StateChanged→Loading (mpv emits
    // it on every loadfile, in-place included) and refines them from the subsequent load events, all in
    // one ordered coroutine. `currentMedia` exposes the latest episode's baseline to that reset.
    val currentMedia by rememberUpdatedState(media)

    var position by remember { mutableStateOf(PlayerPosition(Duration.ZERO, media?.duration)) }
    var buffering by remember { mutableStateOf(PlayerBufferingState(isBuffering = false)) }
    var tracks by remember { mutableStateOf(media?.tracks ?: PlayerTracks()) }
    var selected by remember {
        mutableStateOf(
            media?.sources?.firstOrNull()?.selectedTracks
                ?: SelectedTrackState(sourceId = media?.sources?.firstOrNull()?.id),
        )
    }
    var playerError by remember { mutableStateOf<PlayerError?>(null) }
    var commandError by remember { mutableStateOf<PlayerError?>(null) }
    // True once the backend reports its first rendered frame for the current media. Distinct from the
    // Playing state (mpv reports Playing at file-loaded, before its video output is configured). The
    // desktop fullscreen overlay masks mpv's stale embedded-size swapchain until this flips true.
    var hasRenderedFirstFrame by remember { mutableStateOf(false) }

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
                    // A new load restarts the render lifecycle. Reset every per-episode state to the
                    // incoming episode's baseline so an in-place switch starts clean; the load's
                    // TracksChanged/Position/FirstFrameRendered events then refine these in order. Keyed
                    // on Loading because mpv emits it on every loadfile (in-place included), and the
                    // reset runs in this same collector coroutine, so it can never race the events it
                    // precedes.
                    if (event.to == PlayerState.Loading) {
                        val nextMedia = currentMedia
                        position = PlayerPosition(Duration.ZERO, nextMedia?.duration)
                        buffering = PlayerBufferingState(isBuffering = false)
                        tracks = nextMedia?.tracks ?: PlayerTracks()
                        selected = nextMedia?.sources?.firstOrNull()?.selectedTracks
                            ?: SelectedTrackState(sourceId = nextMedia?.sources?.firstOrNull()?.id)
                        hasRenderedFirstFrame = false
                        playerError = null
                    }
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
                is PlayerEvent.SpeedChanged -> Unit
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
                buffering = if (loadingOverride) buffering.copy(isBuffering = true) else buffering,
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
                episodeLabel = media.episodeLabel(),
                showEpisodeNavigation = media.episodeContext != null,
                onPlayPrevious = media.episodeContext?.previous?.let { previous ->
                    onPlayEpisode?.let { play -> { play(previous.id) } }
                },
                onPlayNext = media.episodeContext?.next?.let { next ->
                    onPlayEpisode?.let { play -> { play(next.id) } }
                },
                episodeContext = media.episodeContext,
                onPlayEpisode = onPlayEpisode,
                danmakuContent = danmakuContent,
                danmakuPanelContent = danmakuPanelContent,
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

// The overlay caption shown above the timeline. For a series episode it is "S01E02 · Title" (the
// SxxExx prefix is dropped when the numbers are unknown); for a movie it is the title alone. Null when
// neither an episode label nor a title is available.
internal fun PlayerMedia.episodeLabel(): String? {
    val current = episodeContext?.current
    if (current != null) {
        val code = episodeCode(current.seasonNumber, current.episodeNumber)
        return if (code != null) "$code · ${current.title}" else current.title
    }
    return title?.takeIf { it.isNotBlank() }
}

internal fun episodeCode(seasonNumber: Int?, episodeNumber: Int?): String? = when {
    seasonNumber != null && episodeNumber != null -> "S${seasonNumber.twoDigits()}E${episodeNumber.twoDigits()}"
    seasonNumber != null -> "S${seasonNumber.twoDigits()}"
    episodeNumber != null -> "E${episodeNumber.twoDigits()}"
    else -> null
}

private fun Int.twoDigits(): String = if (this in 0..9) "0$this" else toString()
