package me.paxton.yanamix.feature.player

import me.paxton.yanamix.danmaku.ui.DanmakuHostState
import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.PlayerState

/** 播放事件的时钟接线。最新位置样本仅供 Host 卸载后重开校时，普通播放仍由 Host 帧时钟推进。 */
internal class PlayerDanmakuPlaybackClock(private val host: DanmakuHostState) {
    var latestPositionMs: Long = host.currentPositionMs
        private set
    private var wantsPlay = false
    private var firstFrameRendered = false
    private var buffering = false
    private var speed = 1f

    private fun applyClock() = host.setPaused(!(wantsPlay && firstFrameRendered && !buffering))

    fun onEvent(event: PlayerEvent, onLoading: () -> Unit) {
        host.recordPlaybackBoundary(event)
        when (event) {
            is PlayerEvent.PositionChanged -> {
                latestPositionMs = event.position.position.inWholeMilliseconds
                host.syncPosition(latestPositionMs, speed)
            }
            is PlayerEvent.FirstFrameRendered -> {
                firstFrameRendered = true
                applyClock()
            }
            is PlayerEvent.BufferingChanged -> {
                buffering = event.buffering.isBuffering
                applyClock()
            }
            is PlayerEvent.StateChanged -> when (event.to) {
                PlayerState.Playing -> {
                    wantsPlay = true
                    applyClock()
                }
                PlayerState.Paused -> {
                    wantsPlay = false
                    applyClock()
                }
                PlayerState.Loading -> {
                    wantsPlay = false
                    firstFrameRendered = false
                    buffering = false
                    latestPositionMs = 0L
                    host.setPaused(true)
                    onLoading()
                }
                else -> Unit
            }
            is PlayerEvent.SeekCompleted -> {
                latestPositionMs = event.position.position.inWholeMilliseconds
                host.seek(latestPositionMs)
            }
            is PlayerEvent.SpeedChanged -> {
                speed = event.speed.rate
                host.updateSpeed(speed)
            }
            else -> Unit
        }
    }
}
