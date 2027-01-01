package me.paxton.yanamix.videoplayer.ui

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import me.paxton.yanamix.videoplayer.api.PlayerPosition

/**
 * 遥控器/媒体键步进跳转的固定步长。
 * 供 [PlayerKeyAction.StepSeek]（快退/快进媒体键）与 [TimelineControl] 方向键（左/右）共用，
 * 保证播放器内所有离散步进寻址的节奏一致、可预期。
 */
internal val PlayerKeySeekStep: Duration = 10.seconds

/**
 * 播放器共享按键语义动作（commonMain）。
 *
 * 将 Compose Multiplatform 的 [KeyEvent] 归一为平台无关的播放器语义，供 Android TV 遥控器
 * 及后续桌面键盘快捷键共用同一套分发契约。
 */
internal sealed interface PlayerKeyAction {
    data object WakeOverlay : PlayerKeyAction
    data object TogglePlayPause : PlayerKeyAction
    data object Play : PlayerKeyAction
    data object Pause : PlayerKeyAction
    data object Stop : PlayerKeyAction
    data class StepSeek(val delta: Duration) : PlayerKeyAction
    data object NextEpisode : PlayerKeyAction
    data object PreviousEpisode : PlayerKeyAction
    data object DismissModal : PlayerKeyAction
}

/**
 * 将 Compose [KeyEvent] 映射为播放器语义动作。
 *
 * 带有 Alt / Ctrl / Meta 修饰键的组合一律不拦截（返回 null），避免吞掉系统或窗口级快捷键（如 Alt+F4）。
 */
internal fun mapPlayerKeyEventToAction(
    event: KeyEvent,
    overlayVisible: Boolean,
    hasOpenModal: Boolean,
): PlayerKeyAction? {
    if (event.isAltPressed || event.isCtrlPressed || event.isMetaPressed) {
        return null
    }
    return mapPlayerKeyToAction(
        key = event.key,
        overlayVisible = overlayVisible,
        hasOpenModal = hasOpenModal,
    )
}

/**
 * 纯按键映射函数：根据当前叠加层可见性与弹层/轮盘展开态，将 [Key] 解析为 [PlayerKeyAction]。
 */
internal fun mapPlayerKeyToAction(
    key: Key,
    overlayVisible: Boolean,
    hasOpenModal: Boolean,
): PlayerKeyAction? {
    if (hasOpenModal && (key == Key.Back || key == Key.Escape)) {
        return PlayerKeyAction.DismissModal
    }

    return when (key) {
        Key.MediaPlayPause,
        Key.HeadsetHook,
        -> PlayerKeyAction.TogglePlayPause

        Key.MediaPlay -> PlayerKeyAction.Play
        Key.MediaPause -> PlayerKeyAction.Pause
        Key.MediaStop -> PlayerKeyAction.Stop

        Key.MediaRewind,
        Key.MediaStepBackward,
        Key.MediaSkipBackward,
        -> PlayerKeyAction.StepSeek(-PlayerKeySeekStep)

        Key.MediaFastForward,
        Key.MediaStepForward,
        Key.MediaSkipForward,
        -> PlayerKeyAction.StepSeek(PlayerKeySeekStep)

        Key.MediaNext -> PlayerKeyAction.NextEpisode
        Key.MediaPrevious -> PlayerKeyAction.PreviousEpisode

        Key.Menu -> PlayerKeyAction.WakeOverlay

        Key.DirectionCenter,
        Key.DirectionUp,
        Key.DirectionDown,
        Key.DirectionLeft,
        Key.DirectionRight,
        Key.Enter,
        Key.NumPadEnter,
        -> if (!overlayVisible) PlayerKeyAction.WakeOverlay else null

        else -> null
    }
}

/**
 * 判断按键是否属于叠加层可见期间的导航/交互键，用于在焦点移动时刷新自动隐藏计时器而不消费事件。
 */
internal fun isOverlayNavigationKey(key: Key): Boolean = when (key) {
    Key.DirectionCenter,
    Key.DirectionUp,
    Key.DirectionDown,
    Key.DirectionLeft,
    Key.DirectionRight,
    Key.Enter,
    Key.NumPadEnter,
    Key.Tab,
    Key.Menu,
    -> true

    else -> false
}

/**
 * 计算步进 seek 的目标位置并安全夹紧到 `[0, duration]`（时长未知时仅夹紧到 `>= 0`）。
 */
internal fun computeStepSeekTarget(
    position: PlayerPosition,
    delta: Duration,
): Duration {
    val raw = position.position + delta
    val duration = position.duration
    return when {
        duration != null && duration > Duration.ZERO -> raw.coerceIn(Duration.ZERO, duration)
        else -> raw.coerceAtLeast(Duration.ZERO)
    }
}
