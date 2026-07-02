package me.paxton.yanamix.videoplayer.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.QueryStats
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import kotlinx.coroutines.delay
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import me.paxton.yanamix.ui.adaptive.InputProfile
import me.paxton.yanamix.ui.adaptive.LocalInputProfile
import me.paxton.yanamix.ui.foundation.component.YanamixDropdownMenuItem
import me.paxton.yanamix.ui.foundation.component.YanamixIconButton
import me.paxton.yanamix.ui.foundation.i18n.localizedAppText
import me.paxton.yanamix.ui.foundation.image.AsyncLogoImage
import me.paxton.yanamix.ui.foundation.theme.spacingL
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.ui.mediaselect.subtitleLanguageCodeSummary
import me.paxton.yanamix.ui.mediaselect.trackLanguageCodeSummary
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

private val OverlayAutoHideDelay = 3.seconds
private val OverlayFadeDuration = 300.milliseconds
private val PlayerIconButtonSize = 48.dp
private val PlayerMenuMinWidth = 220.dp
private val PlayerMenuVerticalPadding = 8.dp

// 弹幕面板 Popup 退场保活时长（毫秒）。整体面板本身几乎不做视觉动画（进出交给内部各项的
// 横向弹性错峰），此值只保证 Popup 存活到最后一项退场结束再卸载，取值需 ≥ 最慢一项的
// 退场总时长（错峰延迟 + spring 稳定时间）。面板项现为 6 项（标题 + 5 张卡），收起时 index 0
// 的标题最后退场，错峰延迟 (6-1-0)×55=275ms，故此值随项数增加从 700 上调到 760 以覆盖。
private const val PANEL_HOLD_MS = 760

// 弹幕面板展开目标，供内部各分组卡片读取以决定横向弹入/弹出方向与错峰顺序。
// true=面板展开中（卡片弹入），false=面板收起中（卡片弹出）。默认 true 便于独立预览。
// public：面板内容由 feature:player 的 DanmakuControlPanel 提供，需跨模块读取该目标。
val LocalPanelExpandTarget = staticCompositionLocalOf { true }

// overlay 可见视口尺寸，供弹幕面板内的居中弹窗（手动选集）在可见播放区正中定位。
// 桌面端 overlay HWND 可能大于真实视口，直接居中会偏移到被裁剪的预分配画布里，故下发实测视口。
// public：面板内容由 feature:player 提供，需跨模块读取。默认 Zero，取不到时由弹窗回退到窗口居中。
val LocalOverlayViewportSize = staticCompositionLocalOf { IntSize.Zero }

// Overlay top-left logo bounds. The logo keeps its aspect ratio via ContentScale.Fit inside a
// maxHeight × maxWidth allowance box: Fit maximizes the image within that box, so a WIDE logo hits the
// width cap (and stays short), a TALL logo hits the height cap (and stays narrow), a square one fits
// both. Height was previously capped at 40dp for exit-button alignment, but that squeezed a vertical
// logo into a thin sliver (40dp tall → proportionally tiny width). The height cap is raised to 96dp so
// a tall logo has real vertical room; wide logos are unaffected (still limited by the 200dp width).
private val PlayerLogoMaxHeight = 96.dp
private val PlayerLogoMaxWidth = 200.dp

private enum class PlayerOptionMenu {
    Source,
    Video,
    Audio,
    Subtitle,
    Danmaku,
}

/**
 * 控件叠加层可见性状态
 */
enum class OverlayVisibilityState {
    Visible,    // 完全可见
    FadingOut,  // 淡出动画中
    Hidden,     // 完全隐藏
}

/**
 * 播放器叠加控件内容（commonMain 共享）
 *
 * 设计为全屏 Box 布局：
 * - 顶部居中：PlaybackStateBanner
 * - 底部对齐：半透明渐变背景条 + TimelineControl + 图标控制条
 *
 * 自动隐藏逻辑：
 * - 初始状态：Visible
 * - 3秒无操作 → FadingOut → 动画完成 → Hidden
 * - 鼠标移动/点击 → Visible + 重置计时器
 *
 * 职责：
 * - 只依赖 commonMain 可用的 Local（LocalInputProfile 等）
 * - 不直接持有 MediaPlayer 实例（由调用者传递 state/position）
 * - 提供纯 UI 展示和回调接口
 *
 * 使用场景：
 * - 桌面端：透明 overlay 窗口渲染此内容
 * - Android 端：Box 中 SurfaceView 之上渲染此内容
 */
@Composable
fun PlayerOverlayContent(
    state: PlayerState,
    position: PlayerPosition,
    buffering: PlayerBufferingState,
    tracks: PlayerTracks,
    selected: SelectedTrackState,
    sources: List<PlayerMediaSource>,
    commandError: PlayerError?,
    onPlayPause: () -> Unit,
    onSeek: (Duration) -> Unit,
    // Stop button removed from the overlay; the command chain is kept so callers (and a future
    // keyboard/remote Stop binding) still reach MediaPlayer.stop without re-threading every layer.
    @Suppress("UNUSED_PARAMETER") onStop: () -> Unit,
    onExit: () -> Unit,
    onVideoSelected: (PlayerVideoTrack) -> Unit,
    onAudioSelected: (PlayerAudioTrack) -> Unit,
    onSubtitleSelected: (PlayerSubtitleTrack?) -> Unit,
    onSourceSelected: (PlayerMediaSource) -> Unit,
    onToggleStats: (() -> Unit)? = null,
    isFullscreen: Boolean = false,
    onToggleFullscreen: (() -> Unit)? = null,
    logoUrl: String? = null,
    // Episode caption shown above the timeline (e.g. "S01E02 · Title"); null hides it.
    episodeLabel: String? = null,
    // Whether the prev/next episode button pair is shown at all. True only for a series episode with a
    // sibling list; a movie hides the pair. When shown, a null command greys the button out (the user
    // is at the first/last episode) rather than removing it.
    showEpisodeNavigation: Boolean = false,
    onPlayPrevious: (() -> Unit)? = null,
    onPlayNext: (() -> Unit)? = null,
    danmakuPanelContent: (@Composable () -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val strings = playerOverlayStrings()
    val inputProfile = LocalInputProfile.current

    // 控件可见性状态管理
    var visibilityState by remember { mutableStateOf(OverlayVisibilityState.Visible) }
    var interactionVersion by remember { mutableIntStateOf(0) }
    var menuExpanded by remember { mutableStateOf(false) }
    var overlayViewportSize by remember { mutableStateOf(IntSize.Zero) }

    // 自动隐藏只影响控件可见性，不作为业务超时或失败判定；固定时长来自视频播放器控制层的交互预期。
    LaunchedEffect(interactionVersion, state, menuExpanded) {
        // 只有在播放中且没有弹出菜单时才自动隐藏控件
        if (state == PlayerState.Playing && !menuExpanded) {
            visibilityState = OverlayVisibilityState.Visible
            delay(OverlayAutoHideDelay)
            visibilityState = OverlayVisibilityState.FadingOut
            delay(OverlayFadeDuration)
            if (visibilityState == OverlayVisibilityState.FadingOut) {
                visibilityState = OverlayVisibilityState.Hidden
            }
        } else {
            // 非播放状态或菜单展开时始终显示控件
            visibilityState = OverlayVisibilityState.Visible
        }
    }

    // 计算控件透明度
    val targetAlpha = when (visibilityState) {
        OverlayVisibilityState.Visible -> 1f
        OverlayVisibilityState.FadingOut -> 0f
        OverlayVisibilityState.Hidden -> 0f
    }
    val overlayAlpha by animateFloatAsState(
        targetValue = targetAlpha,
        animationSpec = tween(durationMillis = OverlayFadeDuration.inWholeMilliseconds.toInt()),
        label = "overlayAlpha",
    )

    // 用户交互处理
    fun onUserInteraction() {
        interactionVersion += 1
        if (visibilityState == OverlayVisibilityState.Hidden ||
            visibilityState == OverlayVisibilityState.FadingOut
        ) {
            visibilityState = OverlayVisibilityState.Visible
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .onSizeChanged { overlayViewportSize = it }
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        when (event.type) {
                            PointerEventType.Move,
                            PointerEventType.Press,
                            -> onUserInteraction()
                        }
                    }
                }
            }
            // 双击切换全屏：仅指针环境（桌面）生效；触摸/遥控不绑定双击手势。
            .then(
                if (inputProfile == InputProfile.Pointer && onToggleFullscreen != null) {
                    Modifier.pointerInput(onToggleFullscreen) {
                        detectTapGestures(
                            onDoubleTap = {
                                onUserInteraction()
                                onToggleFullscreen()
                            },
                        )
                    }
                } else {
                    Modifier
                },
            ),
    ) {
        // 顶部居中：缓冲/加载转圈（仅缓冲或加载时显示，自身门控，不受控件自动隐藏影响）
        PlaybackStateBanner(
            state = state,
            buffering = buffering,
            strings = strings,
            contentColor = Color.White,
            modifier = Modifier.align(Alignment.Center),
        )

        // 顶部状态栏（可自动隐藏，跟随控件淡出）：全屏时左上角显示退出按钮，logo 任意状态/平台都显示。
        if (visibilityState != OverlayVisibilityState.Hidden) {
            PlayerOverlayTopBar(
                showExit = isFullscreen,
                logoUrl = logoUrl,
                contentColor = Color.White,
                strings = strings,
                alpha = overlayAlpha,
                onExit = {
                    onUserInteraction()
                    onExit()
                },
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .fillMaxWidth()
                    .background(
                        brush = Brush.verticalGradient(
                            colors = listOf(
                                Color.Black.copy(alpha = 0.55f * overlayAlpha),
                                Color.Transparent,
                            ),
                        ),
                    )
                    .padding(horizontal = spacingL, vertical = spacingM),
            )
        }

        // 底部对齐：控件条（可自动隐藏）
        if (visibilityState != OverlayVisibilityState.Hidden) {
            PlayerOverlayControls(
                state = state,
                position = position,
                tracks = tracks,
                selected = selected,
                sources = sources,
                commandError = commandError,
                onPlayPause = {
                    onUserInteraction()
                    onPlayPause()
                },
                onSeek = { seekPos ->
                    onUserInteraction()
                    onSeek(seekPos)
                },
                onVideoSelected = {
                    onUserInteraction()
                    onVideoSelected(it)
                },
                onAudioSelected = {
                    onUserInteraction()
                    onAudioSelected(it)
                },
                onSubtitleSelected = {
                    onUserInteraction()
                    onSubtitleSelected(it)
                },
                onSourceSelected = {
                    onUserInteraction()
                    onSourceSelected(it)
                },
                onToggleStats = onToggleStats?.let { toggle ->
                    {
                        onUserInteraction()
                        toggle()
                    }
                },
                isFullscreen = isFullscreen,
                onToggleFullscreen = onToggleFullscreen?.let { toggle ->
                    {
                        onUserInteraction()
                        toggle()
                    }
                },
                onMenuExpandedChange = { expanded ->
                    menuExpanded = expanded
                    onUserInteraction()
                },
                episodeLabel = episodeLabel,
                showEpisodeNavigation = showEpisodeNavigation,
                onPlayPrevious = onPlayPrevious?.let { play ->
                    {
                        onUserInteraction()
                        play()
                    }
                },
                onPlayNext = onPlayNext?.let { play ->
                    {
                        onUserInteraction()
                        play()
                    }
                },
                danmakuPanelContent = danmakuPanelContent,
                strings = strings,
                contentColor = Color.White,
                errorColor = MaterialTheme.colorScheme.error,
                alpha = overlayAlpha,
                overlayViewportSize = overlayViewportSize,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(
                        brush = Brush.verticalGradient(
                            colors = listOf(
                                Color.Transparent,
                                Color.Black.copy(alpha = 0.72f * overlayAlpha),
                            ),
                        ),
                    )
                    .padding(horizontal = spacingL, vertical = spacingM),
            )
        }
    }
}

@Composable
internal fun PlayerOverlayControls(
    state: PlayerState,
    position: PlayerPosition,
    tracks: PlayerTracks,
    selected: SelectedTrackState,
    sources: List<PlayerMediaSource>,
    commandError: PlayerError?,
    onPlayPause: () -> Unit,
    onSeek: (Duration) -> Unit,
    onVideoSelected: (PlayerVideoTrack) -> Unit,
    onAudioSelected: (PlayerAudioTrack) -> Unit,
    onSubtitleSelected: (PlayerSubtitleTrack?) -> Unit,
    onSourceSelected: (PlayerMediaSource) -> Unit,
    modifier: Modifier = Modifier,
    strings: PlayerOverlayStrings = playerOverlayStrings(),
    contentColor: Color = MaterialTheme.colorScheme.onSurface,
    errorColor: Color = MaterialTheme.colorScheme.error,
    alpha: Float = 1f,
    overlayViewportSize: IntSize = IntSize.Zero,
    onToggleStats: (() -> Unit)? = null,
    isFullscreen: Boolean = false,
    onToggleFullscreen: (() -> Unit)? = null,
    onMenuExpandedChange: (Boolean) -> Unit = {},
    episodeLabel: String? = null,
    showEpisodeNavigation: Boolean = false,
    onPlayPrevious: (() -> Unit)? = null,
    onPlayNext: (() -> Unit)? = null,
    danmakuPanelContent: (@Composable () -> Unit)? = null,
) {
    val inputProfile = LocalInputProfile.current

    Column(
        modifier = modifier.alpha(alpha),
    ) {
        if (episodeLabel != null) {
            Text(
                text = episodeLabel,
                style = MaterialTheme.typography.titleSmall,
                color = contentColor,
                modifier = Modifier.padding(start = spacingS, bottom = spacingS),
            )
        }
        TimelineControl(
            position = position,
            onSeek = onSeek,
            contentColor = contentColor,
        )
        if (commandError != null) {
            Spacer(modifier = Modifier.height(spacingS))
            Text(
                text = commandError.message,
                style = MaterialTheme.typography.bodySmall,
                color = errorColor,
            )
        }
        Spacer(modifier = Modifier.height(spacingM))
        PlayerControlRow(
            state = state,
            inputProfile = inputProfile,
            tracks = tracks,
            selected = selected,
            sources = sources,
            strings = strings,
            contentColor = contentColor,
            onPlayPause = onPlayPause,
            onVideoSelected = onVideoSelected,
            onAudioSelected = onAudioSelected,
            onSubtitleSelected = onSubtitleSelected,
            onSourceSelected = onSourceSelected,
            onToggleStats = onToggleStats,
            isFullscreen = isFullscreen,
            onToggleFullscreen = onToggleFullscreen,
            onMenuExpandedChange = onMenuExpandedChange,
            overlayViewportSize = overlayViewportSize,
            showEpisodeNavigation = showEpisodeNavigation,
            onPlayPrevious = onPlayPrevious,
            onPlayNext = onPlayNext,
            danmakuPanelContent = danmakuPanelContent,
        )
    }
}

/**
 * 顶部状态栏（跟随控件自动隐藏淡出）。
 *
 * - 退出按钮：仅全屏时显示（窗口化时主窗口导航骨架已提供返回入口）。
 * - logo：任意平台、任意 overlay 状态都显示（窗口/全屏均显示），但跟控件一起淡出；尺寸限高 + 限宽保比例。
 */
@Composable
internal fun PlayerOverlayTopBar(
    showExit: Boolean,
    logoUrl: String?,
    contentColor: Color,
    strings: PlayerOverlayStrings,
    alpha: Float,
    onExit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.alpha(alpha),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(spacingM),
    ) {
        if (showExit) {
            PlayerIconButton(
                icon = Icons.AutoMirrored.Filled.ArrowBack,
                label = strings.exit,
                contentColor = contentColor,
                onClick = onExit,
            )
        }
        if (logoUrl != null) {
            AsyncLogoImage(
                url = logoUrl,
                contentDescription = strings.logo,
                alignment = Alignment.CenterStart,
                modifier = Modifier
                    .heightIn(max = PlayerLogoMaxHeight)
                    .widthIn(max = PlayerLogoMaxWidth),
            )
        }
    }
}

@Composable
internal fun PlaybackStateBanner(
    state: PlayerState,
    buffering: PlayerBufferingState,
    modifier: Modifier = Modifier,
    strings: PlayerOverlayStrings = playerOverlayStrings(),
    contentColor: Color = MaterialTheme.colorScheme.onSurface,
) {
    // Only the buffering spinner remains centered; play/pause/stop/ready/completed text states were
    // removed so the center stays clear during normal playback (their meaning is conveyed by the
    // overlay controls and timeline instead). Loading is treated as buffering so the spinner covers
    // the surface-mounted-but-not-yet-playing window (VideoPlayerUi no longer shows a full-screen
    // loading page).
    val isLoadingOrBuffering = buffering.isBuffering ||
        state == PlayerState.Buffering ||
        state == PlayerState.Loading
    if (!isLoadingOrBuffering) return
    Column(
        modifier = modifier.padding(spacingL),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        CircularProgressIndicator(color = contentColor)
        Spacer(modifier = Modifier.height(spacingM))
        Text(strings.buffering, color = contentColor)
    }
}

@Composable
private fun TimelineControl(
    position: PlayerPosition,
    onSeek: (Duration) -> Unit,
    contentColor: Color,
) {
    val duration = position.duration
    val positionMillis = position.position.inWholeMilliseconds
    val durationMillis = duration?.inWholeMilliseconds ?: 0L
    // While the user drags, incoming position events must not snap the thumb back. `dragging` gates the
    // sync so the thumb follows the finger; on release the latest dragged value is sent as one absolute
    // exact seek (mpv natively cancels any in-flight seek and jumps to it). The slider stays enabled
    // whenever a duration is known — buffering never disables it.
    var dragging by remember { mutableStateOf(false) }
    var sliderValue by remember { mutableFloatStateOf(positionMillis.toFloat()) }
    if (!dragging) {
        LaunchedEffect(positionMillis) { sliderValue = positionMillis.toFloat() }
    }

    Column {
        Slider(
            value = sliderValue,
            onValueChange = {
                dragging = true
                sliderValue = it
            },
            onValueChangeFinished = {
                dragging = false
                onSeek(sliderValue.toLong().milliseconds)
            },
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
                color = contentColor,
            )
            Text(
                text = duration?.formatClock() ?: "--:--",
                style = MaterialTheme.typography.bodySmall,
                color = contentColor,
            )
        }
    }
}

@Composable
private fun PlayerControlRow(
    state: PlayerState,
    inputProfile: InputProfile,
    tracks: PlayerTracks,
    selected: SelectedTrackState,
    sources: List<PlayerMediaSource>,
    strings: PlayerOverlayStrings,
    contentColor: Color,
    onPlayPause: () -> Unit,
    onVideoSelected: (PlayerVideoTrack) -> Unit,
    onAudioSelected: (PlayerAudioTrack) -> Unit,
    onSubtitleSelected: (PlayerSubtitleTrack?) -> Unit,
    onSourceSelected: (PlayerMediaSource) -> Unit,
    onMenuExpandedChange: (Boolean) -> Unit,
    overlayViewportSize: IntSize,
    onToggleStats: (() -> Unit)? = null,
    isFullscreen: Boolean = false,
    onToggleFullscreen: (() -> Unit)? = null,
    showEpisodeNavigation: Boolean = false,
    onPlayPrevious: (() -> Unit)? = null,
    onPlayNext: (() -> Unit)? = null,
    danmakuPanelContent: (@Composable () -> Unit)? = null,
) {
    val arrangement = when (inputProfile) {
        InputProfile.Touch -> Arrangement.spacedBy(spacingS)
        InputProfile.Pointer -> Arrangement.spacedBy(spacingM)
        InputProfile.Remote -> Arrangement.spacedBy(spacingL)
    }
    var expandedMenu by remember { mutableStateOf<PlayerOptionMenu?>(null) }
    fun setExpandedMenu(menu: PlayerOptionMenu, expanded: Boolean) {
        expandedMenu = if (expanded) menu else null
        onMenuExpandedChange(expandedMenu != null)
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            horizontalArrangement = arrangement,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (showEpisodeNavigation) {
                PlayerIconButton(
                    icon = Icons.Filled.SkipPrevious,
                    label = strings.previousEpisode,
                    contentColor = contentColor,
                    enabled = onPlayPrevious != null,
                    onClick = { onPlayPrevious?.invoke() },
                )
            }
            PlayerIconButton(
                icon = if (state == PlayerState.Playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                label = if (state == PlayerState.Playing) strings.pause else strings.play,
                contentColor = contentColor,
                enabled = state != PlayerState.Released,
                onClick = onPlayPause,
            )
            if (showEpisodeNavigation) {
                PlayerIconButton(
                    icon = Icons.Filled.SkipNext,
                    label = strings.nextEpisode,
                    contentColor = contentColor,
                    enabled = onPlayNext != null,
                    onClick = { onPlayNext?.invoke() },
                )
            }
        }
        Spacer(modifier = Modifier.weight(1f))
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(spacingS),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (sources.size > 1) {
                SourceMenu(
                    sources = sources,
                    selected = selected,
                    strings = strings,
                    contentColor = contentColor,
                    expanded = expandedMenu == PlayerOptionMenu.Source,
                    onSourceSelected = onSourceSelected,
                    onExpandedChange = { expanded -> setExpandedMenu(PlayerOptionMenu.Source, expanded) },
                    overlayViewportSize = overlayViewportSize,
                )
            }
            if (tracks.video.isNotEmpty()) {
                VideoTrackMenu(
                    tracks = tracks.video,
                    selected = selected,
                    strings = strings,
                    contentColor = contentColor,
                    expanded = expandedMenu == PlayerOptionMenu.Video,
                    onVideoSelected = onVideoSelected,
                    onExpandedChange = { expanded -> setExpandedMenu(PlayerOptionMenu.Video, expanded) },
                    overlayViewportSize = overlayViewportSize,
                )
            }
            if (tracks.audio.isNotEmpty()) {
                AudioTrackMenu(
                    tracks = tracks.audio,
                    selected = selected,
                    strings = strings,
                    contentColor = contentColor,
                    expanded = expandedMenu == PlayerOptionMenu.Audio,
                    onAudioSelected = onAudioSelected,
                    onExpandedChange = { expanded -> setExpandedMenu(PlayerOptionMenu.Audio, expanded) },
                    overlayViewportSize = overlayViewportSize,
                )
            }
            if (tracks.subtitles.isNotEmpty()) {
                SubtitleTrackMenu(
                    tracks = tracks.subtitles,
                    selected = selected,
                    strings = strings,
                    contentColor = contentColor,
                    expanded = expandedMenu == PlayerOptionMenu.Subtitle,
                    onSubtitleSelected = onSubtitleSelected,
                    onExpandedChange = { expanded -> setExpandedMenu(PlayerOptionMenu.Subtitle, expanded) },
                    overlayViewportSize = overlayViewportSize,
                )
            }
            if (danmakuPanelContent != null) {
                DanmakuPanelButton(
                    contentColor = contentColor,
                    expanded = expandedMenu == PlayerOptionMenu.Danmaku,
                    onExpandedChange = { expanded -> setExpandedMenu(PlayerOptionMenu.Danmaku, expanded) },
                    overlayViewportSize = overlayViewportSize,
                    panelContent = danmakuPanelContent,
                )
            }
            if (onToggleStats != null) {
                PlayerIconButton(
                    icon = Icons.Filled.QueryStats,
                    label = strings.statsOverlay,
                    contentColor = contentColor,
                    onClick = onToggleStats,
                )
            }
            if (onToggleFullscreen != null) {
                PlayerIconButton(
                    icon = if (isFullscreen) Icons.Filled.FullscreenExit else Icons.Filled.Fullscreen,
                    label = if (isFullscreen) strings.exitFullscreen else strings.fullscreen,
                    contentColor = contentColor,
                    onClick = onToggleFullscreen,
                )
            }
        }
    }
}

@Composable
private fun SourceMenu(
    sources: List<PlayerMediaSource>,
    selected: SelectedTrackState,
    strings: PlayerOverlayStrings,
    contentColor: Color,
    expanded: Boolean,
    onSourceSelected: (PlayerMediaSource) -> Unit,
    onExpandedChange: (Boolean) -> Unit,
    overlayViewportSize: IntSize,
) {
    PlayerOptionIconMenu(
        icon = Icons.Filled.HighQuality,
        label = strings.source,
        contentColor = contentColor,
        expanded = expanded,
        overlayViewportSize = overlayViewportSize,
        onExpandedChange = onExpandedChange,
    ) { closeMenu ->
        sources.forEach { source ->
            PlayerMenuItem(
                text = sourceDisplayLabel(source),
                selected = selected.sourceId == source.id,
                onClick = {
                    closeMenu()
                    onSourceSelected(source)
                },
            )
        }
    }
}

@Composable
private fun VideoTrackMenu(
    tracks: List<PlayerVideoTrack>,
    selected: SelectedTrackState,
    strings: PlayerOverlayStrings,
    contentColor: Color,
    expanded: Boolean,
    onVideoSelected: (PlayerVideoTrack) -> Unit,
    onExpandedChange: (Boolean) -> Unit,
    overlayViewportSize: IntSize,
) {
    PlayerOptionIconMenu(
        icon = Icons.Filled.Movie,
        label = strings.videoTrack,
        contentColor = contentColor,
        expanded = expanded,
        overlayViewportSize = overlayViewportSize,
        onExpandedChange = onExpandedChange,
    ) { closeMenu ->
        tracks.forEach { track ->
            PlayerMenuItem(
                text = videoTrackDisplayLabel(track),
                selected = selected.videoTrackId == track.id ||
                    (selected.videoTrackId == null && tracks.size == 1),
                onClick = {
                    closeMenu()
                    onVideoSelected(track)
                },
            )
        }
    }
}

@Composable
private fun AudioTrackMenu(
    tracks: List<PlayerAudioTrack>,
    selected: SelectedTrackState,
    strings: PlayerOverlayStrings,
    contentColor: Color,
    expanded: Boolean,
    onAudioSelected: (PlayerAudioTrack) -> Unit,
    onExpandedChange: (Boolean) -> Unit,
    overlayViewportSize: IntSize,
) {
    PlayerOptionIconMenu(
        icon = Icons.AutoMirrored.Filled.VolumeUp,
        label = strings.audioTrack,
        contentColor = contentColor,
        expanded = expanded,
        overlayViewportSize = overlayViewportSize,
        onExpandedChange = onExpandedChange,
    ) { closeMenu ->
        tracks.forEach { track ->
            PlayerMenuItem(
                text = audioTrackDisplayLabel(track),
                subtitle = trackLanguageCodeSummary(track.language, track.displayName),
                selected = selected.audioTrackId == track.id,
                onClick = {
                    closeMenu()
                    onAudioSelected(track)
                },
            )
        }
    }
}

@Composable
private fun SubtitleTrackMenu(
    tracks: List<PlayerSubtitleTrack>,
    selected: SelectedTrackState,
    strings: PlayerOverlayStrings,
    contentColor: Color,
    expanded: Boolean,
    onSubtitleSelected: (PlayerSubtitleTrack?) -> Unit,
    onExpandedChange: (Boolean) -> Unit,
    overlayViewportSize: IntSize,
) {
    PlayerOptionIconMenu(
        icon = Icons.Filled.Subtitles,
        label = strings.subtitleTrack,
        contentColor = contentColor,
        expanded = expanded,
        overlayViewportSize = overlayViewportSize,
        onExpandedChange = onExpandedChange,
    ) { closeMenu ->
        PlayerMenuItem(
            text = strings.subtitlesOff,
            selected = selected.subtitleTrackId == null,
            onClick = {
                closeMenu()
                onSubtitleSelected(null)
            },
        )
        tracks.forEach { track ->
            PlayerMenuItem(
                text = subtitleTrackDisplayLabel(track),
                subtitle = subtitleLanguageCodeSummary(track.language, track.title ?: track.displayName),
                selected = selected.subtitleTrackId == track.id,
                onClick = {
                    closeMenu()
                    onSubtitleSelected(track)
                },
            )
        }
    }
}

@Composable
private fun DanmakuPanelButton(
    contentColor: Color,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    overlayViewportSize: IntSize,
    panelContent: @Composable () -> Unit,
) {
    Box {
        PlayerIconButton(
            icon = Icons.AutoMirrored.Filled.Chat,
            label = localizedAppText(simplifiedChinese = "弹幕", english = "Danmaku"),
            contentColor = contentColor,
            onClick = { onExpandedChange(!expanded) },
        )
        PlayerOverlayDropdownMenu(
            expanded = expanded,
            onDismissRequest = { onExpandedChange(false) },
            overlayViewportSize = overlayViewportSize,
            modifier = Modifier.widthIn(min = PlayerMenuMinWidth, max = 360.dp),
            useIntrinsicWidth = false,
            // 弹幕面板自带分组半透卡片，宿主容器透明让视频从卡片间隙透出（悬浮分组观感）。
            transparentContainer = true,
        ) {
            panelContent()
        }
    }
}

@Composable
private fun PlayerOptionIconMenu(
    icon: ImageVector,
    label: String,
    contentColor: Color,
    expanded: Boolean,
    overlayViewportSize: IntSize,
    onExpandedChange: (Boolean) -> Unit,
    menuContent: @Composable ColumnScope.(closeMenu: () -> Unit) -> Unit,
) {
    fun setExpanded(value: Boolean) {
        onExpandedChange(value)
    }
    Box {
        PlayerIconButton(
            icon = icon,
            label = label,
            contentColor = contentColor,
            onClick = { setExpanded(!expanded) },
        )
        PlayerOverlayDropdownMenu(
            expanded = expanded,
            onDismissRequest = { setExpanded(false) },
            overlayViewportSize = overlayViewportSize,
            modifier = Modifier.widthIn(min = PlayerMenuMinWidth),
        ) {
            menuContent { setExpanded(false) }
        }
    }
}

@Composable
private fun PlayerOverlayDropdownMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    overlayViewportSize: IntSize,
    modifier: Modifier = Modifier,
    // 短菜单用 IntrinsicSize.Max 让列宽贴合最宽项；弹幕面板含 TabRow 等 SubcomposeLayout
    // （不支持 intrinsic 测量），必须传 false 改用固定宽度，否则 IntrinsicSize.Max 查询子内容
    // intrinsic 时崩溃。
    useIntrinsicWidth: Boolean = true,
    // 内容自带分组半透卡片时置 true：宿主容器不再画不透明背景/阴影/内边距，让内容分组直接悬浮，
    // 视频从卡片间隙透出。默认 false 保持普通下拉菜单的单块不透明容器。
    transparentContainer: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    // 透明容器（弹幕面板）需要退场动画：用 MutableTransitionState 让 Popup 存活到退场结束，
    // expanded 变 false 后先播退场再卸载；普通菜单仍走硬切换 `!expanded return`，不引入动画开销。
    // 面板整体动画只负责"保活 Popup + 极轻淡入淡出"，真正的横向弹性错峰交给内部各分组卡片
    // （见 DanmakuControlPanel.GroupCard）：卡片经 LocalPanelExpandTarget 读到展开目标，各自做
    // 横向 spring 滑入/滑出，进出用相反的错峰顺序。整体 exit 时长（PANEL_HOLD_MS）取够大以覆盖
    // 最后一张卡的退场，避免 Popup 在卡片动画播完前被卸载。
    if (transparentContainer) {
        val transitionState = remember { MutableTransitionState(false) }
        transitionState.targetState = expanded
        // 目标与当前都为 false 时（退场动画已结束）才真正卸载 Popup。
        if (!transitionState.targetState && !transitionState.currentState) return

        PlayerOverlayMenuPopup(
            onDismissRequest = onDismissRequest,
            overlayViewportSize = overlayViewportSize,
        ) {
            val widthModifier = if (useIntrinsicWidth) Modifier.width(IntrinsicSize.Max) else Modifier.fillMaxWidth()
            AnimatedVisibility(
                visibleState = transitionState,
                enter = fadeIn(tween(1)),
                exit = fadeOut(tween(PANEL_HOLD_MS)),
            ) {
                CompositionLocalProvider(
                    LocalPanelExpandTarget provides transitionState.targetState,
                    LocalOverlayViewportSize provides overlayViewportSize,
                ) {
                    Box(modifier = modifier) {
                        DropdownScrollColumn(
                            widthModifier = widthModifier,
                            viewportHeightLimit = viewportHeightLimit(overlayViewportSize),
                            applyVerticalPadding = false,
                            content = content,
                        )
                    }
                }
            }
        }
        return
    }

    if (!expanded) return

    PlayerOverlayMenuPopup(
        onDismissRequest = onDismissRequest,
        overlayViewportSize = overlayViewportSize,
    ) {
        val widthModifier = if (useIntrinsicWidth) Modifier.width(IntrinsicSize.Max) else Modifier.fillMaxWidth()
        Surface(
            modifier = modifier,
            shape = MenuDefaults.shape,
            color = MenuDefaults.containerColor,
            tonalElevation = MenuDefaults.TonalElevation,
            shadowElevation = MenuDefaults.ShadowElevation,
        ) {
            DropdownScrollColumn(
                widthModifier = widthModifier,
                viewportHeightLimit = viewportHeightLimit(overlayViewportSize),
                applyVerticalPadding = true,
                content = content,
            )
        }
    }
}

@Composable
private fun viewportHeightLimit(overlayViewportSize: IntSize): androidx.compose.ui.unit.Dp? {
    val density = LocalDensity.current
    // The Windows overlay HWND can be larger than the real viewport; once measured, cap only the
    // popup container to the viewport so menu items scroll inside the visible player area instead
    // of being placed into the clipped preallocated canvas.
    return overlayViewportSize.height
        .takeIf { it > 0 }
        ?.let { heightPx -> with(density) { heightPx.toDp() } }
}

@Composable
private fun PlayerOverlayMenuPopup(
    onDismissRequest: () -> Unit,
    overlayViewportSize: IntSize,
    content: @Composable () -> Unit,
) {
    val positionProvider = remember(overlayViewportSize) {
        PlayerOverlayMenuPositionProvider(overlayViewportSize)
    }
    Popup(
        popupPositionProvider = positionProvider,
        onDismissRequest = onDismissRequest,
        properties = PopupProperties(focusable = true),
        content = content,
    )
}

@Composable
private fun DropdownScrollColumn(
    widthModifier: Modifier,
    viewportHeightLimit: androidx.compose.ui.unit.Dp?,
    applyVerticalPadding: Boolean,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = widthModifier
            .then(
                if (viewportHeightLimit != null) Modifier.heightIn(max = viewportHeightLimit) else Modifier,
            )
            .verticalScroll(rememberScrollState())
            .then(
                if (applyVerticalPadding) Modifier.padding(vertical = PlayerMenuVerticalPadding) else Modifier,
            ),
        content = content,
    )
}

private class PlayerOverlayMenuPositionProvider(
    private val overlayViewportSize: IntSize,
) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val visibleWindowSize = overlayViewportSize.takeIf { it.width > 0 && it.height > 0 } ?: windowSize
        val x = playerOverlayMenuHorizontalPosition(
            anchorBounds = anchorBounds,
            visibleWindowWidth = visibleWindowSize.width,
            menuWidth = popupContentSize.width,
            layoutDirection = layoutDirection,
        )
        val y = playerOverlayMenuVerticalPosition(
            anchorBounds = anchorBounds,
            visibleWindowHeight = visibleWindowSize.height,
            menuHeight = popupContentSize.height,
        )
        return IntOffset(x, y)
    }
}

internal fun playerOverlayMenuHorizontalPosition(
    anchorBounds: IntRect,
    visibleWindowWidth: Int,
    menuWidth: Int,
    layoutDirection: LayoutDirection,
): Int {
    if (visibleWindowWidth <= 0) return anchorBounds.left
    val preferred = if (layoutDirection == LayoutDirection.Ltr) {
        anchorBounds.left
    } else {
        anchorBounds.right - menuWidth
    }
    return preferred.coerceIn(0, (visibleWindowWidth - menuWidth).coerceAtLeast(0))
}

internal fun playerOverlayMenuVerticalPosition(
    anchorBounds: IntRect,
    visibleWindowHeight: Int,
    menuHeight: Int,
): Int {
    if (visibleWindowHeight <= 0) return anchorBounds.top - menuHeight
    val above = anchorBounds.top - menuHeight
    val below = anchorBounds.bottom
    val maxTop = (visibleWindowHeight - menuHeight).coerceAtLeast(0)
    return if (above >= 0) {
        above
    } else {
        below.coerceIn(0, maxTop)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlayerIconButton(
    icon: ImageVector,
    label: String,
    contentColor: Color,
    onClick: () -> Unit,
    enabled: Boolean = true,
) {
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
        tooltip = {
            PlainTooltip {
                Text(label)
            }
        },
        state = rememberTooltipState(),
    ) {
        YanamixIconButton(
            onClick = onClick,
            contentDescription = label,
            enabled = enabled,
            modifier = Modifier.size(PlayerIconButtonSize),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (enabled) contentColor else contentColor.copy(alpha = 0.38f),
            )
        }
    }
}

@Composable
private fun PlayerMenuItem(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    subtitle: String? = null,
) {
    YanamixDropdownMenuItem(
        text = text,
        subtitle = subtitle,
        onClick = onClick,
        textColor = if (selected) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.onSurface
        },
    )
}

private fun sourceDisplayLabel(source: PlayerMediaSource): String =
    source.container?.uppercase() ?: source.mimeType ?: source.id

private fun videoTrackDisplayLabel(track: PlayerVideoTrack): String =
    track.displayName ?: track.title ?: track.resolutionLabel() ?: track.language ?: track.id

private fun audioTrackDisplayLabel(track: PlayerAudioTrack): String =
    track.displayName ?: track.id

private fun subtitleTrackDisplayLabel(track: PlayerSubtitleTrack): String =
    track.displayName ?: track.title ?: track.language ?: track.id

private fun PlayerVideoTrack.resolutionLabel(): String? = when {
    width != null && height != null -> "${width}x${height}"
    height != null -> "${height}p"
    else -> null
}

internal data class PlayerOverlayStrings(
    val play: String,
    val pause: String,
    val stop: String,
    val exit: String,
    val logo: String,
    val videoTrack: String,
    val audioTrack: String,
    val subtitleTrack: String,
    val source: String,
    val subtitlesOff: String,
    val statsOverlay: String,
    val fullscreen: String,
    val exitFullscreen: String,
    val buffering: String,
    val previousEpisode: String,
    val nextEpisode: String,
)

private fun playerOverlayStrings(): PlayerOverlayStrings = PlayerOverlayStrings(
    play = localizedAppText(simplifiedChinese = "播放", english = "Play"),
    pause = localizedAppText(simplifiedChinese = "暂停", english = "Pause"),
    stop = localizedAppText(simplifiedChinese = "停止", english = "Stop"),
    exit = localizedAppText(simplifiedChinese = "退出播放", english = "Exit player"),
    logo = localizedAppText(simplifiedChinese = "节目标志", english = "Title logo"),
    videoTrack = localizedAppText(simplifiedChinese = "视频轨", english = "Video track"),
    audioTrack = localizedAppText(simplifiedChinese = "音轨", english = "Audio track"),
    subtitleTrack = localizedAppText(simplifiedChinese = "字幕", english = "Subtitles"),
    source = localizedAppText(simplifiedChinese = "清晰度", english = "Quality"),
    subtitlesOff = localizedAppText(simplifiedChinese = "关闭字幕", english = "Subtitles off"),
    statsOverlay = localizedAppText(simplifiedChinese = "播放统计数据", english = "Playback stats"),
    fullscreen = localizedAppText(simplifiedChinese = "全屏", english = "Fullscreen"),
    exitFullscreen = localizedAppText(simplifiedChinese = "退出全屏", english = "Exit fullscreen"),
    buffering = localizedAppText(simplifiedChinese = "正在缓冲", english = "Buffering"),
    previousEpisode = localizedAppText(simplifiedChinese = "上一集", english = "Previous episode"),
    nextEpisode = localizedAppText(simplifiedChinese = "下一集", english = "Next episode"),
)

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
