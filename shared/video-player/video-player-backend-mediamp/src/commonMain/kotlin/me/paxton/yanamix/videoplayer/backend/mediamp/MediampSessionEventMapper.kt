package me.paxton.yanamix.videoplayer.backend.mediamp

import me.paxton.yanamix.videoplayer.api.PlayerBufferingState
import me.paxton.yanamix.videoplayer.api.PlayerError
import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.SelectedTrackState
import me.paxton.yanamix.videoplayer.api.TrackChangeOrigin

/**
 * Android / Desktop MediaMP 后端共享的**会话事件身份映射器**。
 *
 * 所有归属于具体装载/会话的事件（终态、进度、首帧、缓冲、源、选轨、异步动作失败与自动续播）都必须通过
 * 显式非空 [originEpoch]（在产生事件的原始 `load` / `Session` / 回调入口处捕获，早于任何 `invalidate()`
 * 或切集/换源）打标，绝不允许在会话切换或失效后用读取时的当前代际补标。
 *
 * 唯一落点分工：
 * - Android 端（PR #19 `AndroidMediampMediaPlayer`）：由 `AndroidMediampMediaPlayerEpoch` 分配并在
 *   `Session.epoch` 中捕获 `originEpoch`，覆写 `MediaPlayer.currentSessionEpoch` 并经本映射器发射事件；
 * - Desktop 端（PR #25 `DesktopMediampLoadEpoch` + PR #22 `DesktopMediampEventBus`）：由
 *   `DesktopMediampLoadEpoch.begin()` 分配并在 `startSessionObservers(epochId, ...)` / `executeLoad`
 *   中捕获 `originEpoch`，覆写 `MediaPlayer.currentSessionEpoch` 并经本映射器发射事件。
 */
internal object MediampSessionEventMapper {
    fun stateChanged(
        originEpoch: Long,
        from: PlayerState,
        to: PlayerState,
    ): PlayerEvent.StateChanged = PlayerEvent.StateChanged(
        from = from,
        to = to,
        sessionEpoch = originEpoch,
    )

    fun playbackCompleted(originEpoch: Long): PlayerEvent.PlaybackCompleted =
        PlayerEvent.PlaybackCompleted(sessionEpoch = originEpoch)

    fun firstFrameRendered(originEpoch: Long): PlayerEvent.FirstFrameRendered =
        PlayerEvent.FirstFrameRendered(sessionEpoch = originEpoch)

    fun sourceChanged(
        originEpoch: Long,
        sourceId: String,
    ): PlayerEvent.SourceChanged = PlayerEvent.SourceChanged(
        sourceId = sourceId,
        sessionEpoch = originEpoch,
    )

    fun bufferingChanged(
        originEpoch: Long,
        buffering: PlayerBufferingState,
    ): PlayerEvent.BufferingChanged = PlayerEvent.BufferingChanged(
        buffering = buffering,
        sessionEpoch = originEpoch,
    )

    fun actionFailed(
        originEpoch: Long,
        error: PlayerError,
    ): PlayerEvent.ActionFailed = PlayerEvent.ActionFailed(
        error = error,
        sessionEpoch = originEpoch,
    )

    fun errorOccurred(
        originEpoch: Long,
        error: PlayerError,
    ): PlayerEvent.ErrorOccurred = PlayerEvent.ErrorOccurred(
        error = error,
        sessionEpoch = originEpoch,
    )

    fun positionChanged(
        originEpoch: Long,
        position: PlayerPosition,
    ): PlayerEvent.PositionChanged = PlayerEvent.PositionChanged(
        position = position,
        sessionEpoch = originEpoch,
    )

    fun seekCompleted(
        originEpoch: Long,
        position: PlayerPosition,
    ): PlayerEvent.SeekCompleted = PlayerEvent.SeekCompleted(
        position = position,
        sessionEpoch = originEpoch,
    )

    fun pauseCheckpoint(
        originEpoch: Long,
        position: PlayerPosition,
    ): PlayerEvent.PauseCheckpoint = PlayerEvent.PauseCheckpoint(
        position = position,
        sessionEpoch = originEpoch,
    )

    fun tracksChanged(
        originEpoch: Long,
        tracks: PlayerTracks,
        selected: SelectedTrackState,
        origin: TrackChangeOrigin = TrackChangeOrigin.System,
    ): PlayerEvent.TracksChanged = PlayerEvent.TracksChanged(
        tracks = tracks,
        selected = selected,
        origin = origin,
        sessionEpoch = originEpoch,
    )

    /** 停止会话时在作废旧 epoch 前捕获 [originEpoch] 产生的 `Stopped` 状态事件。 */
    fun stopTransition(
        originEpoch: Long,
        from: PlayerState,
    ): PlayerEvent.StateChanged = stateChanged(
        originEpoch = originEpoch,
        from = from,
        to = PlayerState.Stopped,
    )

    /** 装载失败（`load` 失败 / 缺源 / 打开异常）时以该次装载自身的 [originEpoch] 产出错误事件对。 */
    fun loadFailureEvents(
        originEpoch: Long,
        from: PlayerState,
        error: PlayerError,
    ): List<PlayerEvent> = listOf(
        stateChanged(originEpoch = originEpoch, from = from, to = PlayerState.Error),
        errorOccurred(originEpoch = originEpoch, error = error),
    )

    /** 播放中途失败时以产生该回调的 [originEpoch] 产出错误事件对。 */
    fun playbackErrorEvents(
        originEpoch: Long,
        from: PlayerState,
        error: PlayerError,
    ): List<PlayerEvent> = listOf(
        stateChanged(originEpoch = originEpoch, from = from, to = PlayerState.Error),
        errorOccurred(originEpoch = originEpoch, error = error),
    )

    /** 自然播完（MediaEnded）时以产生该回调的 [originEpoch] 产出终态状态与完成事件对。 */
    fun completionEvents(
        originEpoch: Long,
        from: PlayerState,
    ): List<PlayerEvent> = listOf(
        stateChanged(originEpoch = originEpoch, from = from, to = PlayerState.Completed),
        playbackCompleted(originEpoch = originEpoch),
    )
}
