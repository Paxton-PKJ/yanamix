package me.paxton.yanamix.videoplayer.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.IntRect
import java.awt.KeyboardFocusManager
import java.awt.Window
import kotlin.math.roundToInt
import kotlin.time.Duration
import me.paxton.yanamix.videoplayer.api.MediaPlayer
import me.paxton.yanamix.videoplayer.api.PlayerBufferingState
import me.paxton.yanamix.videoplayer.api.PlayerError
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.SelectedTrackState

/**
 * 桌面端播放器 Surface 内容。
 *
 * mpv `--wid` 绑定应用页面区域内的 AWT child window；播放器控制组件仍使用透明
 * overlay 叠加在视频上，但 overlay bounds 只跟随本页面区域，不再覆盖整个应用客户区。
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
    var playerBoundsInWindow by remember { mutableStateOf<IntRect?>(null) }

    LaunchedEffect(Unit) {
        ownerWindow = findDesktopOwnerWindow()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
            .onGloballyPositioned { coordinates ->
                val bounds = coordinates.boundsInWindow()
                playerBoundsInWindow = IntRect(
                    left = bounds.left.roundToInt(),
                    top = bounds.top.roundToInt(),
                    right = bounds.right.roundToInt(),
                    bottom = bounds.bottom.roundToInt(),
                )
            },
    ) {
        PlayerSurfaceHost(
            player = player,
            onError = onSurfaceError,
            modifier = Modifier.fillMaxSize(),
        )

        if (ownerWindow == null) {
            PlaybackStateBanner(
                state = state,
                buffering = buffering,
                modifier = Modifier.align(Alignment.Center),
            )
        }

        val activeOwnerWindow = ownerWindow
        val activeBounds = playerBoundsInWindow
        if (activeOwnerWindow != null && activeBounds != null && activeBounds.width > 0 && activeBounds.height > 0) {
            DesktopPlayerOverlayWindow(
                ownerWindow = activeOwnerWindow,
                playerBoundsInWindow = activeBounds,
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
        }
    }
}

private fun findDesktopOwnerWindow(): Window? {
    val activeWindow = KeyboardFocusManager.getCurrentKeyboardFocusManager().activeWindow
    if (activeWindow?.isShowing == true && activeWindow.owner == null) return activeWindow
    return Window.getWindows()
        .firstOrNull { it.isShowing && it.owner == null }
}
