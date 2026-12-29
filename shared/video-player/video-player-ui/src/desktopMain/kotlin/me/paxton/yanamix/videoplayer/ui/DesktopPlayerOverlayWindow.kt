package me.paxton.yanamix.videoplayer.ui

import kotlin.time.Duration
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.WindowState
import com.sun.jna.Native
import com.sun.jna.platform.win32.WinDef
import javax.swing.JFrame
import me.paxton.yanamix.videoplayer.api.PlaybackSpeed
import me.paxton.yanamix.videoplayer.api.PlayerAudioTrack
import me.paxton.yanamix.videoplayer.api.PlayerBufferingState
import me.paxton.yanamix.videoplayer.api.PlayerError
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.api.PlayerSubtitleTrack
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.PlayerVideoTrack
import me.paxton.yanamix.videoplayer.api.SelectedTrackState
import me.paxton.yanamix.videoplayer.ui.platform.User32Ext

internal class OverlayWindowHandlesRef {
    var overlayHwnd: WinDef.HWND? by mutableStateOf(null)
        private set
    var overlayOriginalOwner: WinDef.HWND? by mutableStateOf(null)
        private set
    var onSyncDisable: (() -> Unit)? by mutableStateOf(null)
        private set
    var onSyncEnable: (() -> Unit)? by mutableStateOf(null)
        private set

    internal fun set(
        overlayHwnd: WinDef.HWND,
        overlayOriginalOwner: WinDef.HWND,
        onSyncDisable: () -> Unit,
        onSyncEnable: () -> Unit,
    ) {
        this.overlayHwnd = overlayHwnd
        this.overlayOriginalOwner = overlayOriginalOwner
        this.onSyncDisable = onSyncDisable
        this.onSyncEnable = onSyncEnable
    }

    internal fun clear() {
        overlayHwnd = null
        overlayOriginalOwner = null
        onSyncDisable = null
        onSyncEnable = null
    }
}

@Composable
internal fun DesktopPlayerOverlayWindow(
    ownerWindow: java.awt.Window,
    contentBounds: PlayerContentBounds,
    state: PlayerState,
    position: PlayerPosition,
    buffering: PlayerBufferingState,
    tracks: PlayerTracks,
    selected: SelectedTrackState,
    sources: List<PlayerMediaSource>,
    commandError: PlayerError?,
    hasRenderedFirstFrame: Boolean,
    onPlayPause: () -> Unit,
    onSeek: (kotlin.time.Duration) -> Unit,
    onStop: () -> Unit,
    onExit: () -> Unit,
    onVideoSelected: (PlayerVideoTrack) -> Unit,
    onAudioSelected: (PlayerAudioTrack) -> Unit,
    onSubtitleSelected: (PlayerSubtitleTrack?) -> Unit,
    onSourceSelected: (PlayerMediaSource) -> Unit,
    onToggleStats: (() -> Unit)?,
    isFullscreen: Boolean,
    onToggleFullscreen: (() -> Unit)?,
    logoUrl: String?,
    episodeLabel: String?,
    showEpisodeNavigation: Boolean,
    onPlayPrevious: (() -> Unit)?,
    onPlayNext: (() -> Unit)?,
    episodeContext: me.paxton.yanamix.videoplayer.api.PlayerEpisodeContext? = null,
    mediaTitle: String? = null,
    onPlayEpisode: ((String) -> Unit)? = null,
    danmakuContent: (@Composable () -> Unit)? = null,
    danmakuPanelContent: (@Composable () -> Unit)? = null,
    danmakuIconState: PlayerDanmakuIconState = PlayerDanmakuIconState.EnabledUnmatched,
    interactionOptions: PlayerOverlayInteractionOptions = PlayerOverlayInteractionOptions(),
    seekPreviewImageUrl: (suspend (Duration) -> String?)? = null,
    currentSpeed: PlaybackSpeed = PlaybackSpeed.Normal,
    onSpeedSelected: ((Float) -> Unit)? = null,
    onScreenshot: (() -> Unit)? = null,
    screenshotEnabled: Boolean = true,
    // 页面会话锁态与锁入口（见 PlayerOverlayContent）；必填锁态。
    pageLock: PlayerPageLockState,
    onRequestLock: (() -> Unit)? = null,
    overlayHandlesRef: OverlayWindowHandlesRef? = null,
) {
    // child window 路径保持本层收值；转成稳定 provider 交给控制层，读取仍落在控制层的可见控件条作用域内。
    val positionState = rememberUpdatedState(position)
    val positionProvider: () -> PlayerPosition = remember { { positionState.value } }
    val overlayWindowState = remember {
        WindowState(
            position = WindowPosition.PlatformDefault,
            width = 800.dp,
            height = 600.dp,
        )
    }
    var installation by remember { mutableStateOf<PlayerOverlayWindowInstallation?>(null) }
    var rebuildToken by remember { mutableIntStateOf(0) }
    val probeSession = if (PROBE_ENABLED) {
        remember { PlayerOverlayProbeSession() }
    } else {
        null
    }

    DisposableEffect(installation, contentBounds) {
        installation?.syncBounds(contentBounds)
        onDispose { }
    }

    // Reveal the overlay only after its fullscreen content has laid out. enter() positions the
    // overlay HWND fullscreen-sized but hidden (and disables sync), because the overlay content
    // Box only switches to fillMaxSize once the async isFullscreen state recomposes. Showing it
    // before that would flash embedded-size controls at the top-left for a frame. withFrameNanos
    // returns after Compose has laid out the new (fullscreen) content for the upcoming frame, so
    // by the time we ShowWindow the controls already occupy the full monitor.
    LaunchedEffect(isFullscreen, installation) {
        if (isFullscreen && installation != null) {
            val overlayHwnd = overlayHandlesRef?.overlayHwnd
            if (overlayHwnd != null) {
                withFrameNanos { }
                User32Ext.INSTANCE.ShowWindow(overlayHwnd, User32Ext.SW_SHOWNOACTIVATE)
            }
        }
    }

    Window(
        onCloseRequest = { /* Overlay follows the player page lifecycle. */ },
        transparent = true,
        undecorated = true,
        resizable = false,
        state = overlayWindowState,
        title = "Player Overlay",
    ) {
        DisposableEffect(ownerWindow, rebuildToken) {
            val overlayFrame = window as? JFrame
            val ownerHwnd = WinDef.HWND(Native.getWindowPointer(ownerWindow))
            val overlayHwnd = overlayFrame?.let { WinDef.HWND(Native.getWindowPointer(it)) }
            val inst = if (overlayFrame != null && overlayHwnd != null) {
                setupOverlayWindow(
                    ownerHwnd = ownerHwnd,
                    overlayHwnd = overlayHwnd,
                    overlayFrame = overlayFrame,
                    initialBounds = contentBounds,
                    probeSession = probeSession,
                    requestRebuild = { rebuildToken += 1 },
                )
            } else {
                null
            }
            installation = inst
            if (inst != null && overlayHwnd != null) {
                overlayHandlesRef?.set(
                    overlayHwnd = overlayHwnd,
                    overlayOriginalOwner = ownerHwnd,
                    onSyncDisable = { inst.disableSync() },
                    onSyncEnable = { inst.enableSync() },
                )
            }

            onDispose {
                overlayHandlesRef?.clear()
                installation?.close()
                installation = null
            }
        }

        val overlayContent: @Composable () -> Unit = {
            DesktopPlayerOverlayViewport(contentBounds, isFullscreen, hasRenderedFirstFrame) {
                // 弹幕层在锁定时继续绘制，控制器与时钟保持挂载。
                danmakuContent?.let { content ->
                    Box(Modifier.fillMaxSize()) { content() }
                }
                PlayerOverlayContent(
                    state = state,
                    positionProvider = positionProvider,
                    buffering = buffering,
                    tracks = tracks,
                    selected = selected,
                    sources = sources,
                    commandError = commandError,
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
                    mediaTitle = mediaTitle,
                    onPlayEpisode = onPlayEpisode,
                    danmakuPanelContent = danmakuPanelContent,
                    danmakuIconState = danmakuIconState,
                    interactionOptions = interactionOptions,
                    seekPreviewImageUrl = seekPreviewImageUrl,
                    currentSpeed = currentSpeed,
                    onSpeedSelected = onSpeedSelected,
                    onScreenshot = onScreenshot,
                    screenshotEnabled = screenshotEnabled,
                    pageLock = pageLock,
                    onRequestLock = onRequestLock,
                )
            }
        }
        if (probeSession != null) {
            PlayerOverlayProbeRoot(
                probeSession = probeSession,
                content = overlayContent,
            )
        } else {
            overlayContent()
        }
    }
}

@Composable
private fun DesktopPlayerOverlayViewport(
    bounds: PlayerContentBounds,
    isFullscreen: Boolean,
    hasRenderedFirstFrame: Boolean,
    content: @Composable () -> Unit,
) {
    if (!isFullscreen && !bounds.isUsable) return
    val density = LocalDensity.current
    Box(
        modifier = (if (isFullscreen) {
            Modifier.fillMaxSize()
        } else {
            Modifier
                .width(with(density) { bounds.widthPx.toDp() })
                .height(with(density) { bounds.heightPx.toDp() })
        }).maskUntilFirstFrame(hasRenderedFirstFrame),
    ) {
        content()
    }
}

/**
 * Opaque-black the overlay viewport until the backend reports the first rendered frame, then go fully
 * transparent so the video shows. Covers two same-root symptoms:
 *
 * - **Fullscreen enter**: mpv's `--wid` d3d11 swapchain is still sized to the embedded bind size and
 *   renders that stale box into the top-left of the fullscreen canvas — invisible to every Win32 API
 *   and composited above the canvas GDI, so no window resize or GDI repaint can cover it.
 * - **Windowed start**: mpv (desktop `force-window=no`) paints nothing to the `--wid` canvas for the
 *   ~1-2s load window, so Windows shows the window-class default white brush. A `WM_ERASEBKGND` black
 *   fill fires only once (early, before the canvas reaches final geometry) and cannot cover the whole
 *   load window — proven by diagnostics. The overlay is the one layer continuously composited above the
 *   canvas, so masking here is the reliable cover for both cases.
 *
 * Keyed on the first-frame signal, NOT the player state: mpv reports Playing at file-loaded — before
 * its video output is reconfigured — so a state-based gate would lift the mask while the stale/white
 * surface is still on screen.
 */
private fun Modifier.maskUntilFirstFrame(
    hasRenderedFirstFrame: Boolean,
): Modifier = if (!hasRenderedFirstFrame) {
    background(Color.Black)
} else {
    this
}
