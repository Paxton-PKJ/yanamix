package me.paxton.yanamix.videoplayer.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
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
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.delay
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import me.paxton.yanamix.ui.adaptive.InputProfile
import me.paxton.yanamix.ui.adaptive.LocalInputProfile
import me.paxton.yanamix.ui.foundation.component.YanamixButton
import me.paxton.yanamix.ui.foundation.theme.spacingL
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.ui.mediaselect.MediaSelectSheet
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
 * - 底部对齐：半透明渐变背景条 + TimelineControl + ControlRow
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
    onStop: () -> Unit,
    onExit: () -> Unit,
    onVideoSelected: (PlayerVideoTrack) -> Unit,
    onAudioSelected: (PlayerAudioTrack) -> Unit,
    onSubtitleSelected: (PlayerSubtitleTrack?) -> Unit,
    onSourceSelected: (PlayerMediaSource) -> Unit,
    modifier: Modifier = Modifier,
) {
    val inputProfile = LocalInputProfile.current

    // 控件可见性状态管理
    var visibilityState by remember { mutableStateOf(OverlayVisibilityState.Visible) }
    var interactionVersion by remember { mutableIntStateOf(0) }

    // 自动隐藏只影响控件可见性，不作为业务超时或失败判定；固定时长来自视频播放器控制层的交互预期。
    LaunchedEffect(interactionVersion, state) {
        // 只有在播放中时才自动隐藏控件
        if (state == PlayerState.Playing) {
            visibilityState = OverlayVisibilityState.Visible
            delay(OverlayAutoHideDelay)
            visibilityState = OverlayVisibilityState.FadingOut
            delay(OverlayFadeDuration)
            if (visibilityState == OverlayVisibilityState.FadingOut) {
                visibilityState = OverlayVisibilityState.Hidden
            }
        } else {
            // 非播放状态时始终显示控件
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
        label = "overlayAlpha"
    )

    // 用户交互处理
    fun onUserInteraction() {
        interactionVersion += 1
        if (visibilityState == OverlayVisibilityState.Hidden ||
            visibilityState == OverlayVisibilityState.FadingOut) {
            visibilityState = OverlayVisibilityState.Visible
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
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
    ) {
        // 顶部居中：播放状态 Banner（始终显示，不受自动隐藏影响）
        PlaybackStateBanner(
            state = state,
            buffering = buffering,
            modifier = Modifier.align(Alignment.Center),
        )

        // 底部对齐：控件条（可自动隐藏）
        if (visibilityState != OverlayVisibilityState.Hidden) {
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(
                        brush = Brush.verticalGradient(
                            colors = listOf(
                                Color.Transparent,
                                Color.Black.copy(alpha = 0.7f * overlayAlpha),
                            ),
                        ),
                    )
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = spacingL, vertical = spacingM),
            ) {
                TimelineControl(
                    position = position,
                    onSeek = { seekPos ->
                        onUserInteraction()
                        onSeek(seekPos)
                    },
                    alpha = overlayAlpha,
                )
                Spacer(modifier = Modifier.height(spacingM))
                ControlRow(
                    state = state,
                    inputProfile = inputProfile,
                    onPlayPause = {
                        onUserInteraction()
                        onPlayPause()
                    },
                    onStop = {
                        onUserInteraction()
                        onStop()
                    },
                    onExit = {
                        onUserInteraction()
                        onExit()
                    },
                    alpha = overlayAlpha,
                )
                if (commandError != null) {
                    Spacer(modifier = Modifier.height(spacingS))
                    Text(
                        text = commandError.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White.copy(alpha = overlayAlpha),
                    )
                }
                if (tracks.hasAnyTrack() || sources.size > 1) {
                    Spacer(modifier = Modifier.height(spacingM))
                    HorizontalDivider(color = Color.White.copy(alpha = 0.24f * overlayAlpha))
                    Spacer(modifier = Modifier.height(spacingS))
                    MediaSelectSheet(
                        tracks = tracks,
                        selected = selected,
                        sources = sources,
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
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

private fun PlayerTracks.hasAnyTrack(): Boolean = video.isNotEmpty() || audio.isNotEmpty() || subtitles.isNotEmpty()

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
                CircularProgressIndicator(color = Color.White)
                Spacer(modifier = Modifier.height(spacingM))
                Text("正在缓冲", color = Color.White)
            }
            state == PlayerState.Playing -> Text(
                text = "播放中",
                style = MaterialTheme.typography.headlineMedium,
                color = Color.White,
            )
            state == PlayerState.Paused -> Text(
                text = "已暂停",
                style = MaterialTheme.typography.headlineMedium,
                color = Color.White,
            )
            state == PlayerState.Completed -> Text(
                text = "播放完成",
                style = MaterialTheme.typography.headlineMedium,
                color = Color.White,
            )
            state == PlayerState.Ready -> Text(
                text = "准备就绪",
                style = MaterialTheme.typography.headlineMedium,
                color = Color.White,
            )
            state == PlayerState.Stopped -> Text(
                text = "已停止",
                style = MaterialTheme.typography.headlineMedium,
                color = Color.White,
            )
            else -> Text(
                text = state.name,
                style = MaterialTheme.typography.headlineMedium,
                color = Color.White,
            )
        }
    }
}

@Composable
private fun TimelineControl(
    position: PlayerPosition,
    onSeek: (Duration) -> Unit,
    alpha: Float = 1f,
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
                color = Color.White.copy(alpha = alpha),
            )
            Text(
                text = duration?.formatClock() ?: "--:--",
                style = MaterialTheme.typography.bodySmall,
                color = Color.White.copy(alpha = alpha),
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
    alpha: Float = 1f,
) {
    val arrangement = when (inputProfile) {
        InputProfile.Touch -> Arrangement.spacedBy(spacingS)
        InputProfile.Pointer -> Arrangement.spacedBy(spacingM)
        InputProfile.Remote -> Arrangement.spacedBy(spacingL)
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .alpha(alpha),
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
