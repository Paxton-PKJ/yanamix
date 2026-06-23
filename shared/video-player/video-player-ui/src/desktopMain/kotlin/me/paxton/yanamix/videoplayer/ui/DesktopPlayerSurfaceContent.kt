package me.paxton.yanamix.videoplayer.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.ComposeWindow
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
 * 桌面端播放器 Surface 内容 — 全屏 Canvas + 透明 overlay 窗口
 *
 * 布局结构：
 * - 主窗口：全屏 Canvas（mpv 渲染目标）
 * - 透明 overlay 窗口：PlayerOverlayContent 叠加在主窗口之上
 *
 * 设计原理：
 * - mpv Canvas 是独立 HWND，Compose 无法通过 z-order 直接叠加
 * - 创建透明 owned Compose 窗口，建立 owned 关系，确保 z-order 正确
 * - Overlay 窗口通过 WS_EX_NOACTIVATE 不抢焦点
 * - 通过 WM_NCHITTEST 实现视频区域鼠标穿透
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
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface),
    ) {
        // Canvas 全屏作为 mpv 渲染目标
        PlayerSurfaceHost(
            player = player,
            onError = onSurfaceError,
            modifier = Modifier.fillMaxSize(),
        )
    }

    // 透明 overlay 窗口（叠加在主窗口之上）
    // TODO: Step 3 继续
    // 1. 获取主窗口的 java.awt.Window 引用
    // 2. 根据播放状态创建/销毁 DesktopPlayerOverlayWindow
    // 3. 实现主窗口 WndProc 子类化，同步 overlay 位置
    //
    // 当前 Step 3 的核心组件已创建：
    // - DesktopPlayerOverlayWindow.kt (overlay 窗口管理)
    // - User32Ext.kt (Win32 API 封装)
    // - OverlayWindowSync (同步管理器)
    //
    // 等待集成到实际播放流程中
}
