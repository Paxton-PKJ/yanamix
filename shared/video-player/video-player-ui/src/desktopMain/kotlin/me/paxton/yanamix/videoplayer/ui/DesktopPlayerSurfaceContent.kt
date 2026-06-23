package me.paxton.yanamix.videoplayer.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import kotlin.time.Duration
import me.paxton.yanamix.ui.foundation.theme.spacingL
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

        // 内联 fallback 控件条：保持桌面可操作性，但不再展示完整媒体选择面板。
        PlayerOverlayControls(
            state = state,
            position = position,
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
            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            errorColor = MaterialTheme.colorScheme.error,
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .padding(spacingL),
        )
    }
}
