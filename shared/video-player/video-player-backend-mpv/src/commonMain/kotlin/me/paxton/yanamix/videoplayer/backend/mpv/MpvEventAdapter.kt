package me.paxton.yanamix.videoplayer.backend.mpv

import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.api.TrackChangeOrigin

/**
 * Maps one native mpv callback/property (already emitted as [MpvEngineEvent]) to the public
 * [PlayerEvent]s it produces, given the player's current public state.
 *
 * The adapter is stateless: [MpvMediaPlayer] owns the single engine collector and calls [map] under
 * its state lock, so each engine event is interpreted exactly once and `StateChanged.from` is always
 * the state actually published (see docs/architecture/player-backends.md「mpv 公共层事件模型」).
 */
internal class MpvEventAdapter(
    private val errorMapper: MpvErrorMapper = MpvErrorMapper(),
) {
    fun map(event: MpvEngineEvent, currentState: PlayerState): List<PlayerEvent> = buildList {
        var state = currentState
        fun moveTo(next: PlayerState) {
            if (state != next) {
                add(PlayerEvent.StateChanged(state, next))
                state = next
            }
        }

        when (event) {
            is MpvEngineEvent.Player -> add(event.event)
            is MpvEngineEvent.State -> moveTo(event.state)
            is MpvEngineEvent.Position -> add(PlayerEvent.PositionChanged(event.position))
            is MpvEngineEvent.Buffering -> add(PlayerEvent.BufferingChanged(event.buffering))
            is MpvEngineEvent.Tracks -> {
                // Engine-sourced track events are mpv's own observation/auto-selection (System
                // origin). The engine builds them from the load request, so tracks and selection
                // already carry datasource ids (see ADR-0023) — emit straight through.
                add(
                    PlayerEvent.TracksChanged(
                        tracks = event.tracks,
                        selected = event.selected,
                        origin = TrackChangeOrigin.System,
                    ),
                )
            }
            is MpvEngineEvent.Source -> add(PlayerEvent.SourceChanged(event.sourceId))
            is MpvEngineEvent.Speed -> add(PlayerEvent.SpeedChanged(event.speed))
            is MpvEngineEvent.SeekCompleted -> {
                add(PlayerEvent.PositionChanged(event.position))
                add(PlayerEvent.SeekCompleted(event.position))
            }
            is MpvEngineEvent.EndFile -> {
                if (event.position != null) {
                    add(PlayerEvent.PositionChanged(event.position))
                }
                when (event.reason) {
                    MpvEndFileReason.Completed -> {
                        moveTo(PlayerState.Completed)
                        add(PlayerEvent.PlaybackCompleted)
                    }
                    MpvEndFileReason.Stopped -> moveTo(PlayerState.Stopped)
                    MpvEndFileReason.Error -> {
                        moveTo(PlayerState.Error)
                        event.failure?.let { failure ->
                            add(PlayerEvent.ErrorOccurred(errorMapper.map(failure)))
                        }
                    }
                }
            }
            is MpvEngineEvent.Error -> {
                val error = errorMapper.map(event.failure)
                if (event.failure.operation.isActionLevel()) {
                    // 动作级失败（file-loaded 时外挂字幕 / 待执行 seek / 初始选轨被拒）：视频仍在播放，不改公共状态。
                    add(PlayerEvent.ActionFailed(error))
                } else {
                    moveTo(PlayerState.Error)
                    add(PlayerEvent.ErrorOccurred(error))
                }
            }
        }
    }
}

/**
 * 动作级操作：失败只影响该动作本身，播放继续。与 [MpvMediaPlayer] 同步命令的局部失败同一集合；
 * 装载、换源、播放控制、surface、初始化与释放仍为致命失败。
 */
internal fun MpvEngineOperation.isActionLevel(): Boolean = when (this) {
    MpvEngineOperation.Seek,
    MpvEngineOperation.SelectAudioTrack,
    MpvEngineOperation.SelectSubtitleTrack,
    MpvEngineOperation.SelectVideoTrack,
    MpvEngineOperation.SetPlaybackSpeed,
    MpvEngineOperation.ToggleStatsOverlay,
    -> true
    MpvEngineOperation.Initialize,
    MpvEngineOperation.Load,
    MpvEngineOperation.Play,
    MpvEngineOperation.Pause,
    MpvEngineOperation.Stop,
    MpvEngineOperation.SelectSource,
    MpvEngineOperation.BindSurface,
    MpvEngineOperation.UnbindSurface,
    MpvEngineOperation.Release,
    -> false
}
