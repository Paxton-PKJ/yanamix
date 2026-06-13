package me.paxton.yanamix.videoplayer.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import kotlinx.coroutines.launch
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import me.paxton.yanamix.ui.adaptive.InputProfile
import me.paxton.yanamix.ui.adaptive.LocalInputProfile
import me.paxton.yanamix.ui.foundation.component.YanamixButton
import me.paxton.yanamix.ui.foundation.state.EmptyState
import me.paxton.yanamix.ui.foundation.state.ErrorState
import me.paxton.yanamix.ui.foundation.state.LoadingState
import me.paxton.yanamix.ui.foundation.theme.spacingL
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.ui.mediaselect.MediaSelectSheet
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

@Composable
fun VideoPlayerUi(
    player: MediaPlayer,
    media: PlayerMedia?,
    onExit: () -> Unit,
    modifier: Modifier = Modifier,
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

    LaunchedEffect(player) {
        var surfaceAutoplayStarted = false
        player.events.collect { event ->
            when (event) {
                is PlayerEvent.PositionChanged -> position = event.position
                is PlayerEvent.BufferingChanged -> buffering = event.buffering
                is PlayerEvent.TracksChanged -> {
                    tracks = event.tracks
                    selected = event.selected
                }
                is PlayerEvent.SourceChanged -> selected = selected.copy(sourceId = event.sourceId)
                is PlayerEvent.SeekCompleted -> position = event.position
                is PlayerEvent.PauseCheckpoint -> position = event.position
                is PlayerEvent.ErrorOccurred -> playerError = event.error
                PlayerEvent.PlaybackCompleted -> commandError = null
                is PlayerEvent.StateChanged,
                -> Unit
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
            playerState == PlayerState.Loading -> LoadingState(message = "正在准备播放")
            playerState == PlayerState.Error -> ErrorState(
                message = playerError?.message ?: commandError?.message ?: "播放器发生错误",
            )
            else -> PlayerSurfaceContent(
                player = player,
                media = media,
                state = playerState,
                position = position,
                buffering = buffering,
                tracks = tracks,
                selected = selected,
                commandError = commandError,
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
            )
        }
    }
}

@Composable
private fun PlayerSurfaceContent(
    player: MediaPlayer,
    media: PlayerMedia,
    state: PlayerState,
    position: PlayerPosition,
    buffering: PlayerBufferingState,
    tracks: PlayerTracks,
    selected: SelectedTrackState,
    commandError: PlayerError?,
    onSurfaceError: (PlayerError) -> Unit,
    onExit: () -> Unit,
    onPlayPause: () -> Unit,
    onSeek: (Duration) -> Unit,
    onStop: () -> Unit,
    onVideoSelected: (me.paxton.yanamix.videoplayer.api.PlayerVideoTrack) -> Unit,
    onAudioSelected: (me.paxton.yanamix.videoplayer.api.PlayerAudioTrack) -> Unit,
    onSubtitleSelected: (me.paxton.yanamix.videoplayer.api.PlayerSubtitleTrack?) -> Unit,
    onSourceSelected: (me.paxton.yanamix.videoplayer.api.PlayerMediaSource) -> Unit,
) {
    val inputProfile = LocalInputProfile.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface),
    ) {
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface),
        ) {
            PlayerSurfaceHost(
                player = player,
                onError = onSurfaceError,
                modifier = Modifier.fillMaxSize(),
            )

            PlaybackStateBanner(
                state = state,
                buffering = buffering,
                modifier = Modifier.align(Alignment.Center),
            )
        }
        Column(
            modifier = Modifier
                .weight(0.45f)
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .verticalScroll(rememberScrollState())
                .padding(spacingL),
        ) {
            Text(
                text = media.title ?: media.id,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(spacingM))
            TimelineControl(
                position = position,
                onSeek = onSeek,
            )
            Spacer(modifier = Modifier.height(spacingM))
            ControlRow(
                state = state,
                inputProfile = inputProfile,
                onPlayPause = onPlayPause,
                onStop = onStop,
                onExit = onExit,
            )
            if (commandError != null) {
                Spacer(modifier = Modifier.height(spacingS))
                Text(
                    text = commandError.message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            Spacer(modifier = Modifier.height(spacingM))
            HorizontalDivider()
            Spacer(modifier = Modifier.height(spacingS))
            MediaSelectSheet(
                tracks = tracks,
                selected = selected,
                sources = media.sources,
                onVideoSelected = onVideoSelected,
                onAudioSelected = onAudioSelected,
                onSubtitleSelected = onSubtitleSelected,
                onSourceSelected = onSourceSelected,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun PlaybackStateBanner(
    state: PlayerState,
    buffering: PlayerBufferingState,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.padding(spacingL),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        when {
            buffering.isBuffering || state == PlayerState.Buffering -> {
                CircularProgressIndicator()
                Spacer(modifier = Modifier.height(spacingM))
                Text("正在缓冲", color = MaterialTheme.colorScheme.onSurface)
            }
            state == PlayerState.Playing -> Text(
                text = "播放中",
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            state == PlayerState.Paused -> Text(
                text = "已暂停",
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            state == PlayerState.Completed -> Text(
                text = "播放完成",
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            state == PlayerState.Ready -> Text(
                text = "准备就绪",
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            state == PlayerState.Stopped -> Text(
                text = "已停止",
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            else -> Text(
                text = state.name,
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

@Composable
private fun TimelineControl(
    position: PlayerPosition,
    onSeek: (Duration) -> Unit,
) {
    val duration = position.duration
    val positionMillis = position.position.inWholeMilliseconds
    val durationMillis = duration?.inWholeMilliseconds ?: 0L
    var sliderValue by remember(positionMillis) { mutableFloatStateOf(positionMillis.toFloat()) }

    Column {
        Slider(
            value = sliderValue,
            onValueChange = { sliderValue = it },
            onValueChangeFinished = { onSeek(sliderValue.toLong().milliseconds) },
            valueRange = 0f..durationMillis.coerceAtLeast(0L).toFloat(),
            enabled = durationMillis > 0,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = position.position.formatClock(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = duration?.formatClock() ?: "--:--",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ControlRow(
    state: PlayerState,
    inputProfile: InputProfile,
    onPlayPause: () -> Unit,
    onStop: () -> Unit,
    onExit: () -> Unit,
) {
    val arrangement = when (inputProfile) {
        InputProfile.Touch -> Arrangement.spacedBy(spacingS)
        InputProfile.Pointer -> Arrangement.spacedBy(spacingM)
        InputProfile.Remote -> Arrangement.spacedBy(spacingL)
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = arrangement,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        YanamixButton(
            text = if (state == PlayerState.Playing) "暂停" else "播放",
            onClick = onPlayPause,
            enabled = state != PlayerState.Released,
            modifier = Modifier.weight(1f),
        )
        YanamixButton(
            text = "停止",
            onClick = onStop,
            enabled = state != PlayerState.Idle && state != PlayerState.Released,
            modifier = Modifier.weight(1f),
        )
        Spacer(modifier = Modifier.width(spacingS))
        YanamixButton(
            text = "退出",
            onClick = onExit,
            modifier = Modifier.weight(1f),
        )
    }
}

private fun Duration.formatClock(): String {
    val totalSeconds = inWholeSeconds
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    return if (hours > 0) {
        "$hours:${minutes.twoDigits()}:${seconds.twoDigits()}"
    } else {
        "${minutes.twoDigits()}:${seconds.twoDigits()}"
    }
}

private fun Long.twoDigits(): String = if (this < 10) "0$this" else toString()
