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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import me.paxton.yanamix.ui.adaptive.InputProfile
import me.paxton.yanamix.ui.adaptive.LocalInputProfile
import me.paxton.yanamix.ui.foundation.component.YanamixButton
import me.paxton.yanamix.ui.foundation.theme.spacingL
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.ui.mediaselect.MediaSelectSheet
import me.paxton.yanamix.videoplayer.api.MediaPlayer
import me.paxton.yanamix.videoplayer.api.PlayerBufferingState
import me.paxton.yanamix.videoplayer.api.PlayerError
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.SelectedTrackState
import java.awt.KeyboardFocusManager
import java.awt.Window

/**
 * 桌面端播放器 Surface 内容。
 *
 * 正常 desktop 播放路径使用独立透明 owned Compose 窗口承载控件，避免 Compose 内容被 AWT child
 * window / mpv `--wid` surface 遮挡。若暂时无法取得 owner window，保留内嵌分栏控件路径以保证播放页仍可操作；
 * 该路径不是静默成功，PLAN 与 fix report 会记录其触发条件和验证要求。
 */
@Composable
internal actual fun PlatformPlayerSurfaceContent(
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
    var ownerWindow by remember { mutableStateOf(findDesktopOwnerWindow()) }

    LaunchedEffect(Unit) {
        ownerWindow = findDesktopOwnerWindow()
    }

    val activeOwnerWindow = ownerWindow
    if (activeOwnerWindow != null) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.surface),
        ) {
            PlayerSurfaceHost(
                player = player,
                onError = onSurfaceError,
                modifier = Modifier.fillMaxSize(),
            )
        }
        DesktopPlayerOverlayWindow(
            ownerWindow = activeOwnerWindow,
            state = state,
            position = position,
            buffering = buffering,
            tracks = tracks,
            selected = selected,
            sources = media.sources,
            commandError = commandError,
            onPlayPause = onPlayPause,
            onSeek = onSeek,
            onStop = onStop,
            onExit = onExit,
            onVideoSelected = onVideoSelected,
            onAudioSelected = onAudioSelected,
            onSubtitleSelected = onSubtitleSelected,
            onSourceSelected = onSourceSelected,
        )
    } else {
        DesktopInlinePlayerSurfaceContent(
            player = player,
            media = media,
            state = state,
            position = position,
            buffering = buffering,
            tracks = tracks,
            selected = selected,
            commandError = commandError,
            onSurfaceError = onSurfaceError,
            onExit = onExit,
            onPlayPause = onPlayPause,
            onSeek = onSeek,
            onStop = onStop,
            onVideoSelected = onVideoSelected,
            onAudioSelected = onAudioSelected,
            onSubtitleSelected = onSubtitleSelected,
            onSourceSelected = onSourceSelected,
        )
    }
}

private fun findDesktopOwnerWindow(): Window? {
    val activeWindow = KeyboardFocusManager.getCurrentKeyboardFocusManager().activeWindow
    if (activeWindow?.isShowing == true && activeWindow.owner == null) return activeWindow
    return Window.getWindows()
        .firstOrNull { it.isShowing && it.owner == null }
}

@Composable
private fun DesktopInlinePlayerSurfaceContent(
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
        // 视频区域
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

        // 控件区域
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
