package me.paxton.yanamix.videoplayer.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeDown
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.QueryStats
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import me.paxton.yanamix.ui.adaptive.InputProfile
import me.paxton.yanamix.ui.adaptive.LocalInputProfile
import me.paxton.yanamix.ui.foundation.accessibility.StatusLiveRegionRole
import me.paxton.yanamix.ui.foundation.accessibility.statusLiveRegion
import me.paxton.yanamix.ui.foundation.component.AppSnackbarSeverity
import me.paxton.yanamix.ui.foundation.component.PlayerFeedbackBanner
import me.paxton.yanamix.ui.foundation.i18n.presentPlayerError
import me.paxton.yanamix.ui.foundation.theme.spacingL
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.ui.mediaselect.MediaVersionNameContext
import me.paxton.yanamix.videoplayer.api.CachedRange
import me.paxton.yanamix.videoplayer.api.PlayerAudioTrack
import me.paxton.yanamix.videoplayer.api.PlayerEpisodeContext
import me.paxton.yanamix.videoplayer.api.PlayerError
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.api.PlayerSubtitleTrack
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.PlayerVideoTrack
import me.paxton.yanamix.videoplayer.api.PlayerVolumeMaxPercent
import me.paxton.yanamix.videoplayer.api.PlayerVolumeMinPercent
import me.paxton.yanamix.videoplayer.api.PlayerVolumeState
import me.paxton.yanamix.videoplayer.api.SelectedTrackState
import me.paxton.yanamix.videoplayer.api.VideoEnhancementMode

internal val PlayerSeekStep: Duration = 10.seconds

// 仅用于测试观测按键是否绕过根层 onPreviewKeyEvent 真正到达时间轴子控件，生产环境默认为 null（零开销）。
internal val LocalTimelineKeyEventObserver = staticCompositionLocalOf<((KeyEvent) -> Unit)?> { null }

internal const val PlayerCommandErrorLiveRegionTag = "player-command-error-live-region"

internal fun clampedSeekTarget(position: PlayerPosition, delta: Duration): Duration? {
    val duration = position.duration ?: return null
    if (duration <= Duration.ZERO) return null
    return (position.position + delta).coerceIn(Duration.ZERO, duration)
}

private enum class PlayerOptionMenu {
    Source,
    Video,
    Audio,
    Subtitle,
    VideoEnhancement,
    Danmaku,
    EpisodeSelection,
    Volume,
    Brightness,
}

@Composable
internal fun PlayerOverlayControls(
    state: PlayerState,
    positionProvider: () -> PlayerPosition,
    // 本地可直接 Seek 的缓存区间（进度条缓存段）。来自后端的 BufferingChanged 事件，与 position
    // 是两条独立的事件流——位置事件不携带缓存信息，两者不可互相替代。
    cachedRanges: List<CachedRange>?,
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
    @Suppress("UNUSED_PARAMETER") errorColor: Color = MaterialTheme.colorScheme.error,
    onDismissCommandError: () -> Unit = {},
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
    episodeContext: PlayerEpisodeContext? = null,
    versionNameContext: MediaVersionNameContext = MediaVersionNameContext(),
    onPlayEpisode: ((String) -> Unit)? = null,
    danmakuPanelContent: (@Composable () -> Unit)? = null,
    danmakuIconState: PlayerDanmakuIconState = PlayerDanmakuIconState.EnabledUnmatched,
    videoEnhancementMode: VideoEnhancementMode? = null,
    onVideoEnhancementModeSelected: ((VideoEnhancementMode) -> Unit)? = null,
    // 进度条悬停预览：取图入口 + 缩略图开关。时间提示不受该开关控制、恒显示。
    seekPreviewImageUrl: (suspend (Duration) -> String?)? = null,
    showSeekPreviewThumbnails: Boolean = false,
    // 桌面指针档位专用音量与静音控件（由 PlayerVolumeSupport 能力门控；Android/TV 与不支持后端为 null）。
    desktopVolumeState: PlayerVolumeState? = null,
    onDesktopVolumeChange: ((Int) -> Unit)? = null,
    onDesktopMuteToggle: (() -> Unit)? = null,
    onVolumeDraggingChange: (Boolean) -> Unit = {},
    volumeFraction: Float? = null,
    onVolumeChange: ((Float) -> Unit)? = null,
    brightnessFraction: Float? = null,
    onBrightnessChange: ((Float) -> Unit)? = null,
    playPauseFocusRequester: FocusRequester? = null,
    menuDismissSignal: Int = 0,
    onFocusActivity: () -> Unit = {},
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
        val timelineKeyObserver = LocalTimelineKeyEventObserver.current
        if (timelineKeyObserver != null) {
            Box(
                modifier = Modifier.onPreviewKeyEvent { event ->
                    timelineKeyObserver(event)
                    false
                },
            ) {
                TimelineControl(
                    positionProvider = positionProvider,
                    cachedRanges = cachedRanges,
                    onSeek = onSeek,
                    contentColor = contentColor,
                    seekPreviewImageUrl = seekPreviewImageUrl,
                    showSeekPreviewThumbnails = showSeekPreviewThumbnails,
                    onInteraction = onFocusActivity,
                )
            }
        } else {
            TimelineControl(
                positionProvider = positionProvider,
                cachedRanges = cachedRanges,
                onSeek = onSeek,
                contentColor = contentColor,
                seekPreviewImageUrl = seekPreviewImageUrl,
                showSeekPreviewThumbnails = showSeekPreviewThumbnails,
                onInteraction = onFocusActivity,
            )
        }
        Box(
            modifier = Modifier
                .testTag(PlayerCommandErrorLiveRegionTag)
                .statusLiveRegion(StatusLiveRegionRole.Status, mergeDescendants = true),
        ) {
            if (commandError != null) {
                Column {
                    Spacer(modifier = Modifier.height(spacingS))
                    PlayerFeedbackBanner(
                        text = presentPlayerError(commandError),
                        severity = AppSnackbarSeverity.Error,
                        onDismiss = onDismissCommandError,
                        includeLiveRegion = false,
                    )
                }
            }
        }
        Spacer(modifier = Modifier.height(spacingM))
        PlayerControlRow(
            state = state,
            positionProvider = positionProvider,
            inputProfile = inputProfile,
            tracks = tracks,
            selected = selected,
            sources = sources,
            strings = strings,
            contentColor = contentColor,
            onPlayPause = onPlayPause,
            onSeek = onSeek,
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
            episodeContext = episodeContext,
            versionNameContext = versionNameContext,
            onPlayEpisode = onPlayEpisode,
            danmakuPanelContent = danmakuPanelContent,
            danmakuIconState = danmakuIconState,
            desktopVolumeState = desktopVolumeState,
            onDesktopVolumeChange = onDesktopVolumeChange,
            onDesktopMuteToggle = onDesktopMuteToggle,
            onVolumeDraggingChange = onVolumeDraggingChange,
            volumeFraction = volumeFraction,
            onVolumeChange = onVolumeChange,
            brightnessFraction = brightnessFraction,
            onBrightnessChange = onBrightnessChange,
            videoEnhancementMode = videoEnhancementMode,
            onVideoEnhancementModeSelected = onVideoEnhancementModeSelected,
            playPauseFocusRequester = playPauseFocusRequester,
            menuDismissSignal = menuDismissSignal,
            onFocusActivity = onFocusActivity,
        )
    }
}

@Composable
private fun PlayerControlRow(
    state: PlayerState,
    positionProvider: () -> PlayerPosition,
    inputProfile: InputProfile,
    tracks: PlayerTracks,
    selected: SelectedTrackState,
    sources: List<PlayerMediaSource>,
    strings: PlayerOverlayStrings,
    contentColor: Color,
    onPlayPause: () -> Unit,
    onSeek: (Duration) -> Unit,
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
    episodeContext: PlayerEpisodeContext? = null,
    versionNameContext: MediaVersionNameContext = MediaVersionNameContext(),
    onPlayEpisode: ((String) -> Unit)? = null,
    danmakuPanelContent: (@Composable () -> Unit)? = null,
    danmakuIconState: PlayerDanmakuIconState = PlayerDanmakuIconState.EnabledUnmatched,
    desktopVolumeState: PlayerVolumeState? = null,
    onDesktopVolumeChange: ((Int) -> Unit)? = null,
    onDesktopMuteToggle: (() -> Unit)? = null,
    onVolumeDraggingChange: (Boolean) -> Unit = {},
    volumeFraction: Float? = null,
    onVolumeChange: ((Float) -> Unit)? = null,
    brightnessFraction: Float? = null,
    onBrightnessChange: ((Float) -> Unit)? = null,
    videoEnhancementMode: VideoEnhancementMode? = null,
    onVideoEnhancementModeSelected: ((VideoEnhancementMode) -> Unit)? = null,
    playPauseFocusRequester: FocusRequester? = null,
    menuDismissSignal: Int = 0,
    onFocusActivity: () -> Unit = {},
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
    LaunchedEffect(menuDismissSignal) {
        if (menuDismissSignal > 0 && expandedMenu != null) {
            expandedMenu = null
            onMenuExpandedChange(false)
        }
    }
    val focusActivityModifier = Modifier.onFocusChanged { focusState ->
        if (focusState.isFocused) {
            onFocusActivity()
        }
    }

    val showDesktopVolumeControl =
        inputProfile == InputProfile.Pointer &&
            desktopVolumeState != null &&
            onDesktopVolumeChange != null &&
            onDesktopMuteToggle != null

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
                    modifier = focusActivityModifier,
                    enabled = onPlayPrevious != null,
                    onClick = { onPlayPrevious?.invoke() },
                )
            }
            PlayerPositionReadScope(positionProvider) { position ->
                val target = clampedSeekTarget(position, -PlayerSeekStep)
                PlayerIconButton(
                    icon = Icons.Filled.Replay10,
                    label = strings.skipBackward,
                    contentColor = contentColor,
                    modifier = focusActivityModifier,
                    enabled = state != PlayerState.Released && target != null,
                    onClick = { clampedSeekTarget(positionProvider(), -PlayerSeekStep)?.let(onSeek) },
                )
            }
            val showsPauseAction = playerShowsPauseAction(state)
            PlayerIconButton(
                icon = if (showsPauseAction) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                label = if (showsPauseAction) strings.pause else strings.play,
                contentColor = contentColor,
                modifier = Modifier
                    .then(
                        if (playPauseFocusRequester != null) {
                            Modifier.focusRequester(playPauseFocusRequester)
                        } else {
                            Modifier
                        },
                    )
                    .then(focusActivityModifier),
                enabled = state != PlayerState.Released,
                onClick = onPlayPause,
            )
            PlayerPositionReadScope(positionProvider) { position ->
                val target = clampedSeekTarget(position, PlayerSeekStep)
                PlayerIconButton(
                    icon = Icons.Filled.Forward10,
                    label = strings.skipForward,
                    contentColor = contentColor,
                    modifier = focusActivityModifier,
                    enabled = state != PlayerState.Released && target != null,
                    onClick = { clampedSeekTarget(positionProvider(), PlayerSeekStep)?.let(onSeek) },
                )
            }
            if (showEpisodeNavigation) {
                PlayerIconButton(
                    icon = Icons.Filled.SkipNext,
                    label = strings.nextEpisode,
                    contentColor = contentColor,
                    modifier = focusActivityModifier,
                    enabled = onPlayNext != null,
                    onClick = { onPlayNext?.invoke() },
                )
            }
            if (showDesktopVolumeControl) {
                DesktopVolumeControl(
                    volumeState = desktopVolumeState,
                    strings = strings,
                    contentColor = contentColor,
                    enabled = state != PlayerState.Released,
                    onVolumeChange = onDesktopVolumeChange,
                    onMuteToggle = onDesktopMuteToggle,
                    onDraggingChange = onVolumeDraggingChange,
                    buttonModifier = focusActivityModifier,
                )
            }
        }
        Spacer(modifier = Modifier.weight(1f))
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(spacingS),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // 桌面指针档位已渲染内联音量与静音控件时，隐藏右侧弹出音量入口，避免同一桌面后端出现两个音量入口。
            if (!showDesktopVolumeControl && volumeFraction != null && onVolumeChange != null) {
                VolumeAdjustMenu(
                    volumeFraction = volumeFraction,
                    onVolumeChange = onVolumeChange,
                    strings = strings,
                    contentColor = contentColor,
                    expanded = expandedMenu == PlayerOptionMenu.Volume,
                    onExpandedChange = { expanded -> setExpandedMenu(PlayerOptionMenu.Volume, expanded) },
                    overlayViewportSize = overlayViewportSize,
                )
            }
            if (brightnessFraction != null && onBrightnessChange != null) {
                BrightnessAdjustMenu(
                    brightnessFraction = brightnessFraction,
                    onBrightnessChange = onBrightnessChange,
                    strings = strings,
                    contentColor = contentColor,
                    expanded = expandedMenu == PlayerOptionMenu.Brightness,
                    onExpandedChange = { expanded -> setExpandedMenu(PlayerOptionMenu.Brightness, expanded) },
                    overlayViewportSize = overlayViewportSize,
                )
            }
            if (sources.size > 1) {
                SourceMenu(
                    sources = sources,
                    selected = selected,
                    versionNameContext = versionNameContext,
                    strings = strings,
                    contentColor = contentColor,
                    expanded = expandedMenu == PlayerOptionMenu.Source,
                    onSourceSelected = onSourceSelected,
                    onExpandedChange = { expanded -> setExpandedMenu(PlayerOptionMenu.Source, expanded) },
                    overlayViewportSize = overlayViewportSize,
                )
            }
            // 视频轨入口仅在**单个文件真的含多条视频轨**时出现。Emby 的一个「版本」（MediaSource）
            // 通常只有一条视频轨，此时该菜单是只有一个选项的死入口——版本之间的画质差异由上面的
            // 「版本」菜单表达，两者职责不同：版本＝换文件，视频轨＝同一文件内换流。
            if (tracks.video.size > 1) {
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
            if (videoEnhancementMode != null && onVideoEnhancementModeSelected != null) {
                VideoEnhancementMenu(
                    selectedMode = videoEnhancementMode,
                    contentColor = contentColor,
                    expanded = expandedMenu == PlayerOptionMenu.VideoEnhancement,
                    enabled = state != PlayerState.Released,
                    onModeSelected = onVideoEnhancementModeSelected,
                    onExpandedChange = { expanded -> setExpandedMenu(PlayerOptionMenu.VideoEnhancement, expanded) },
                    overlayViewportSize = overlayViewportSize,
                )
            }
            if (danmakuPanelContent != null) {
                DanmakuPanelButton(
                    iconState = danmakuIconState,
                    contentColor = contentColor,
                    expanded = expandedMenu == PlayerOptionMenu.Danmaku,
                    onExpandedChange = { expanded -> setExpandedMenu(PlayerOptionMenu.Danmaku, expanded) },
                    overlayViewportSize = overlayViewportSize,
                    panelContent = danmakuPanelContent,
                )
            }
            // 选集入口：仅剧集（episodeContext 非空）显示；点开右侧抽屉。与其余菜单/面板共用 expandedMenu
            // 互斥，一次只开一个。切集回调缺失（onPlayEpisode==null）时无法切集，不显示入口。
            if (episodeContext != null && onPlayEpisode != null) {
                EpisodeSelectionButton(
                    episodeContext = episodeContext,
                    strings = strings,
                    contentColor = contentColor,
                    expanded = expandedMenu == PlayerOptionMenu.EpisodeSelection,
                    onExpandedChange = { expanded -> setExpandedMenu(PlayerOptionMenu.EpisodeSelection, expanded) },
                    overlayViewportSize = overlayViewportSize,
                    onPlayEpisode = onPlayEpisode,
                )
            }
            // 截图入口与锁入口已移到播放器**右侧中部**的两个独立圆角矩形按钮（见 PlayerOverlayContent 顶层
            // Box 的 CenterEnd 列）；底栏不再重复呈现。
            if (onToggleStats != null) {
                PlayerIconButton(
                    icon = Icons.Filled.QueryStats,
                    label = strings.statsOverlay,
                    contentColor = contentColor,
                    modifier = focusActivityModifier,
                    onClick = onToggleStats,
                )
            }
            if (onToggleFullscreen != null) {
                PlayerIconButton(
                    icon = if (isFullscreen) Icons.Filled.FullscreenExit else Icons.Filled.Fullscreen,
                    label = if (isFullscreen) strings.exitFullscreen else strings.fullscreen,
                    contentColor = contentColor,
                    modifier = focusActivityModifier,
                    onClick = onToggleFullscreen,
                )
            }
        }
    }
}

@Composable
private fun DesktopVolumeControl(
    volumeState: PlayerVolumeState,
    strings: PlayerOverlayStrings,
    contentColor: Color,
    enabled: Boolean,
    onVolumeChange: (Int) -> Unit,
    onMuteToggle: () -> Unit,
    onDraggingChange: (Boolean) -> Unit,
    buttonModifier: Modifier = Modifier,
) {
    var draggingValue by remember { mutableStateOf<Float?>(null) }
    DisposableEffect(Unit) {
        onDispose {
            if (draggingValue != null) {
                draggingValue = null
                onDraggingChange(false)
            }
        }
    }

    val effectivePercent = (draggingValue?.roundToInt() ?: volumeState.volumePercent)
        .coerceIn(PlayerVolumeMinPercent, PlayerVolumeMaxPercent)
    val sliderValue = if (volumeState.isMuted && draggingValue == null) 0f else effectivePercent.toFloat()
    val volumeIcon = when {
        volumeState.isMuted || effectivePercent == 0 -> Icons.AutoMirrored.Filled.VolumeOff
        effectivePercent < 50 -> Icons.AutoMirrored.Filled.VolumeDown
        else -> Icons.AutoMirrored.Filled.VolumeUp
    }
    val muteLabel = if (volumeState.isMuted) strings.unmuteVolume else strings.muteVolume

    Row(
        horizontalArrangement = Arrangement.spacedBy(spacingS),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PlayerIconButton(
            icon = volumeIcon,
            label = muteLabel,
            contentColor = contentColor,
            modifier = buttonModifier,
            enabled = enabled,
            onClick = onMuteToggle,
        )
        Slider(
            value = sliderValue,
            onValueChange = { raw ->
                val clamped = raw.coerceIn(
                    PlayerVolumeMinPercent.toFloat(),
                    PlayerVolumeMaxPercent.toFloat(),
                )
                if (draggingValue == null) {
                    onDraggingChange(true)
                }
                draggingValue = clamped
                onVolumeChange(clamped.roundToInt())
            },
            onValueChangeFinished = {
                draggingValue = null
                onDraggingChange(false)
            },
            valueRange = PlayerVolumeMinPercent.toFloat()..PlayerVolumeMaxPercent.toFloat(),
            enabled = enabled,
            colors = SliderDefaults.colors(
                thumbColor = contentColor,
                activeTrackColor = contentColor,
                inactiveTrackColor = contentColor.copy(alpha = 0.3f),
            ),
            modifier = Modifier
                .width(DesktopVolumeSliderWidth)
                .semantics { contentDescription = strings.volume },
        )
    }
}

private val DesktopVolumeSliderWidth = 96.dp
