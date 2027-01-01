package me.paxton.yanamix.videoplayer.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import kotlin.time.Duration
import me.paxton.yanamix.videoplayer.api.MediaPlayer
import me.paxton.yanamix.videoplayer.api.PlayerBufferingState
import me.paxton.yanamix.videoplayer.api.PlayerError
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.PlayerVolumeState
import me.paxton.yanamix.videoplayer.api.PlaybackSpeed
import me.paxton.yanamix.videoplayer.api.SelectedTrackState
import me.paxton.yanamix.videoplayer.api.VideoEnhancementMode

/**
 * 桌面端播放器 Surface 内容：注入的视频画布、弹幕与控制层在主窗口同一 Box 内叠加。
 * 未注入画布的 Fake 装配保留 surface 标记绑定与同一控制层，不创建原生窗口。
 *
 * `positionProvider` 是位置读取的**唯一**入口（见 [PlayerPositionReadScope]）：原样转给控制层，
 * 让位置读取落在控制层自己的组合作用域里。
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
    // 倍速加速控制器：转发给 overlay 供单点切换按钮与键盘快捷键使用。
    speedBoost: PlayerSpeedBoostController?,
    // 电量百分比：桌面端未接入电量能力（其 actual 恒为 null），故接收即忽略，不向 overlay 转发。
    @Suppress("UNUSED_PARAMETER") batteryPercent: Int?,
    currentSpeed: PlaybackSpeed,
    onSpeedSelected: ((Float) -> Unit)?,
    onScreenshot: (() -> Unit)?,
    screenshotEnabled: Boolean,
    pageLock: PlayerPageLockState,
    onRequestLock: (() -> Unit)?,
    desktopVolumeState: PlayerVolumeState?,
    onDesktopVolumeChange: ((Int) -> Unit)?,
    onDesktopMuteToggle: (() -> Unit)?,
    videoEnhancementMode: VideoEnhancementMode?,
    onVideoEnhancementModeSelected: ((VideoEnhancementMode) -> Unit)?,
    videoSurface: (@Composable (MediaPlayer, Modifier) -> Unit)?,
) {
    // 视频绘制层默认启用；只在进入组合时读一次（remember，无 key），不随帧变化或写持久化设置。
    // 显式 false 保留为诊断对照，普通启动无需属性。默认策略见 docs/architecture/danmaku.md。
    // 非法显式值由 parseVideoDrawLayer 抛 IllegalArgumentException。见 VideoDrawLayerExperiment。
    val videoDrawLayerEnabled = remember { parseVideoDrawLayer(videoDrawLayerProperty()) }
    // 每次本 surface 进入组合时输出一行技术诊断（非逐帧）；保留原日志签名以兼容既有采集分析。
    LaunchedEffect(videoDrawLayerEnabled) {
        if (videoDrawLayerEnabled) {
            println("[Yanamix video] videoDrawLayer experiment active: strategy=Auto")
        }
    }
    androidx.compose.foundation.layout.BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        androidx.compose.runtime.LaunchedEffect(player, width, height) {
            (player as? me.paxton.yanamix.videoplayer.api.VideoEnhancementSupport)
                ?.setVideoEnhancementViewport(width, height)
        }
    }
    // 标记 surface：进入组合即绑定（宿主 autoplay 链依赖 SurfaceChanged），离开组合解绑。
    val surfaceRequest = remember(player) {
        me.paxton.yanamix.videoplayer.api.PlayerSurfaceRequest(
            surface = me.paxton.yanamix.videoplayer.api.DesktopComposeCanvasPlayerSurface(),
        )
    }
    BindPlayerSurfaceRequest(
        player = player,
        request = surfaceRequest,
        onError = onSurfaceError,
    )

    var overlayVisibilityState by remember { mutableStateOf(OverlayVisibilityState.Visible) }
    val effectiveOverlayVisibility = if (pageLock.isLocked) {
        pageLock.overlayVisibilityState
    } else {
        overlayVisibilityState
    }
    val hideCursor = shouldHideDesktopCursor(
        state = state,
        overlayVisibilityState = effectiveOverlayVisibility,
    )

    // 视频区域背景恒黑：与视频 letterbox 边一致（页面主题色只适合无视频的加载态，这里视频
    // 画布常驻，黑底避免视频比例与容器不同时露出主题色边条）。
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .desktopCursorHidden(hideCursor),
    ) {
        // 默认只对传入视频节点的 Modifier 追加独立绘制层，隔离该节点的 draw invalidation：
        // 不包裹整 Box，不把黑色 mask / 弹幕层 / 控件层纳入该 layer，不设 alpha / clip / RenderEffect / Offscreen，
        // 不改尺寸 / 缩放 / 图片采样 / 视频比例 / viewport / 绑定生命周期；现有 Box 背景与所有兄弟节点顺序原样。
        // 注意：CompositingStrategy.Auto 的实际合成方式由运行时决定，此边界不保证减少 GPU 工作，
        // 也不保证实际不产生离屏 GPU 分配；改善与否由用户在真实设备上对照确认。
        val videoNodeModifier = if (videoDrawLayerEnabled) {
            Modifier
                .fillMaxSize()
                .graphicsLayer { compositingStrategy = CompositingStrategy.Auto }
        } else {
            Modifier.fillMaxSize()
        }
        videoSurface?.invoke(player, videoNodeModifier)

        // MediaMP keeps the last shared texture alive while a new source is loading. Mask it until the
        // new epoch reports its first decoded frame, preventing the previous episode from remaining
        // frozen on screen during an in-place switch.
        if (shouldMaskComposeCanvasFrame(hasRenderedFirstFrame)) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black),
            )
        }

        // 弹幕层：视频之上、控件之下。锁定保留弹幕绘制与挂载，不改变用户的弹幕开关。
        danmakuContent?.let { content ->
            Box(Modifier.fillMaxSize()) { content() }
        }

        // 位置以 provider 原样交给控制层：读取只发生在其控件条可见时的独立作用域内，位置事件不重跑本调用点与控制层函数体。
        PlayerOverlayContent(
            state = state,
            positionProvider = positionProvider,
            buffering = composeCanvasBufferingState(buffering, hasRenderedFirstFrame),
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
            interactionOptions = interactionOptions,
            seekPreviewImageUrl = seekPreviewImageUrl,
            speedBoost = speedBoost,
            currentSpeed = currentSpeed,
            onSpeedSelected = onSpeedSelected,
            onScreenshot = onScreenshot,
            screenshotEnabled = screenshotEnabled,
            pageLock = pageLock,
            onRequestLock = onRequestLock,
            desktopVolumeState = desktopVolumeState,
            onDesktopVolumeChange = onDesktopVolumeChange,
            onDesktopMuteToggle = onDesktopMuteToggle,
            onVisibilityStateChange = { overlayVisibilityState = it },
            videoEnhancementMode = videoEnhancementMode,
            onVideoEnhancementModeSelected = onVideoEnhancementModeSelected,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

internal fun shouldMaskComposeCanvasFrame(hasRenderedFirstFrame: Boolean): Boolean = !hasRenderedFirstFrame

internal fun composeCanvasBufferingState(
    buffering: PlayerBufferingState,
    hasRenderedFirstFrame: Boolean,
): PlayerBufferingState = if (hasRenderedFirstFrame) {
    buffering
} else {
    buffering.copy(isBuffering = true)
}
