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
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import me.paxton.yanamix.ui.adaptive.InputProfile
import me.paxton.yanamix.ui.adaptive.LocalInputProfile
import me.paxton.yanamix.ui.foundation.component.YanamixButton
import me.paxton.yanamix.ui.foundation.theme.spacingL
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.videoplayer.api.PlayerBufferingState
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerState

/**
 * 播放器叠加控件内容（commonMain 共享）
 *
 * 设计为全屏 Box 布局：
 * - 顶部居中：PlaybackStateBanner
 * - 底部对齐：半透明渐变背景条 + TimelineControl + ControlRow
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
    onPlayPause: () -> Unit,
    onSeek: (Duration) -> Unit,
    onStop: () -> Unit,
    onExit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val inputProfile = LocalInputProfile.current

    Box(modifier = modifier.fillMaxSize()) {
        // 顶部居中：播放状态 Banner
        PlaybackStateBanner(
            state = state,
            buffering = buffering,
            modifier = Modifier.align(Alignment.Center),
        )

        // 底部对齐：控件条（半透明渐变背景）
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            Color.Transparent,
                            Color.Black.copy(alpha = 0.7f),
                        ),
                    ),
                )
                .padding(horizontal = spacingL, vertical = spacingM),
        ) {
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
                color = Color.White,
            )
            Text(
                text = duration?.formatClock() ?: "--:--",
                style = MaterialTheme.typography.bodySmall,
                color = Color.White,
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
