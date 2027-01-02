package me.paxton.yanamix.videoplayer.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import kotlin.time.Duration
import me.paxton.yanamix.videoplayer.api.MediaPlayer
import me.paxton.yanamix.videoplayer.api.PlaybackSpeed
import me.paxton.yanamix.videoplayer.api.PlayerBufferingState
import me.paxton.yanamix.videoplayer.api.PlayerError
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.PlayerVolumeState
import me.paxton.yanamix.videoplayer.api.SelectedTrackState
import me.paxton.yanamix.videoplayer.api.VideoEnhancementMode

/**
 * Android 端播放器 Surface 内容 — 叠加布局
 *
 * 布局结构：
 * ```
 * Box {
 *     videoSurface                    ← 注入的后端 surface
 *     PlayerOverlayContent            ← 控件叠加在视频之上
 * }
 * ```
 *
 * Android 的 SurfaceView 自然支持 Compose 上层叠加，无需额外窗口。
 *
 * `positionProvider` 是位置读取的**唯一**入口（见 [PlayerPositionReadScope]）：它原样转给控制层，
 * 让位置读取落在控制层自己的组合作用域里，减少位置值变化对承载调用点父 scope 的失效，不保证叶子执行 / 绘制成本。
 */
@Composable
internal actual fun PlatformPlayerSurfaceContent(
    player: MediaPlayer,
    media: PlayerMedia,
    state: PlayerState,
    positionProvider: () -> PlayerPosition,
    buffering: PlayerBufferingState,
    tracks: PlayerTracks,
    selected: SelectedTrackState,
    commandError: PlayerError?,
    onDismissCommandError: () -> Unit,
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
    danmakuIconState: PlayerDanmakuIconState,
    interactionOptions: PlayerOverlayInteractionOptions,
    seekPreviewImageUrl: (suspend (Duration) -> String?)?,
    speedBoost: PlayerSpeedBoostController?,
    batteryPercent: Int?,
    currentSpeed: PlaybackSpeed,
    onSpeedSelected: ((Float) -> Unit)?,
    onScreenshot: (() -> Unit)?,
    screenshotEnabled: Boolean,
    pageLock: PlayerPageLockState,
    onRequestLock: (() -> Unit)?,
    // 桌面端音量控件能力参数：Android/TV 沿用系统音量流与触摸手势，不渲染桌面音量条。
    @Suppress("UNUSED_PARAMETER") desktopVolumeState: PlayerVolumeState?,
    @Suppress("UNUSED_PARAMETER") onDesktopVolumeChange: ((Int) -> Unit)?,
    @Suppress("UNUSED_PARAMETER") onDesktopMuteToggle: (() -> Unit)?,
    videoEnhancementMode: VideoEnhancementMode?,
    onVideoEnhancementModeSelected: ((VideoEnhancementMode) -> Unit)?,
    videoSurface: (@Composable (MediaPlayer, Modifier) -> Unit)?,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        // 移动端手势的平台副作用：窗口亮度 / 系统音量（各返回「归一化值 + 提交回调」，见 ADR-0037）。
        // 能力缺席时值为 null，commonMain 据此不启用对应竖向手势。
        val (brightnessFraction, onBrightnessChange) = rememberWindowBrightnessController()
        val (volumeFraction, onVolumeChange) = rememberSystemVolumeController()
        val effectiveAutoHideTimeout = rememberAndroidEffectiveAutoHideTimeout(interactionOptions.autoHideTimeout)
        val effectiveInteractionOptions = if (effectiveAutoHideTimeout == interactionOptions.autoHideTimeout) {
            interactionOptions
        } else {
            interactionOptions.copy(autoHideTimeout = effectiveAutoHideTimeout)
        }

        if (videoSurface != null) {
            // MediaMP owns its PlayerView/SurfaceView. Mount it even before the first frame.
            videoSurface(player, Modifier.fillMaxSize())
        } else {
            LaunchedEffect(player) {
                onSurfaceError(
                    PlayerError.UnsupportedOperation(
                        androidMissingVideoSurfaceErrorMessage(),
                    ),
                )
            }
        }

        // Keep the video component mounted under the mask during initial load and episode changes.
        if (!hasRenderedFirstFrame) {
            Box(Modifier.fillMaxSize().background(Color.Black))
        }

        // 弹幕层：视频之上、控件之下。锁定保留绘制及挂载，不改变用户的弹幕开关。
        danmakuContent?.let { content ->
            Box(Modifier.fillMaxSize()) { content() }
        }

        // 控件叠加在视频之上。位置以 provider 原样交给控制层：读取只发生在其控件条可见时的独立作用域内，
        // 位置事件不重跑本调用点与控制层函数体；不保证上面的 SurfaceView / 弹幕层这些兄弟叶子的执行 / 绘制成本。
        PlayerOverlayContent(
            state = state,
            positionProvider = positionProvider,
            buffering = if (hasRenderedFirstFrame) buffering else buffering.copy(isBuffering = true),
            tracks = tracks,
            selected = selected,
            sources = media.sources,
            commandError = commandError,
            onDismissCommandError = onDismissCommandError,
            onPlayPause = onPlayPause,
            onSeek = onSeek,
            onStop = onStop,
            onExit = onExit,
            onVideoSelected = onVideoSelected,
            onAudioSelected = onAudioSelected,
            onSubtitleSelected = onSubtitleSelected,
            onSourceSelected = onSourceSelected,
            onToggleStats = onToggleStats,
            isFullscreen = isFullscreen,
            onToggleFullscreen = onToggleFullscreen,
            logoUrl = logoUrl,
            episodeLabel = episodeLabel,
            showEpisodeNavigation = showEpisodeNavigation,
            onPlayPrevious = onPlayPrevious,
            onPlayNext = onPlayNext,
            episodeContext = episodeContext,
            mediaTitle = media.title,
            onPlayEpisode = onPlayEpisode,
            danmakuPanelContent = danmakuPanelContent,
            danmakuIconState = danmakuIconState,
            interactionOptions = effectiveInteractionOptions,
            seekPreviewImageUrl = seekPreviewImageUrl,
            speedBoost = speedBoost,
            batteryPercent = batteryPercent,
            currentSpeed = currentSpeed,
            onSpeedSelected = onSpeedSelected,
            onScreenshot = onScreenshot,
            screenshotEnabled = screenshotEnabled,
            pageLock = pageLock,
            onRequestLock = onRequestLock,
            videoEnhancementMode = videoEnhancementMode,
            onVideoEnhancementModeSelected = onVideoEnhancementModeSelected,
            brightnessFraction = brightnessFraction,
            onBrightnessChange = onBrightnessChange,
            volumeFraction = volumeFraction,
            onVolumeChange = onVolumeChange,
            modifier = Modifier.fillMaxSize(),
        )
    }
}
