package me.paxton.yanamix.feature.player

import androidx.compose.runtime.staticCompositionLocalOf
import kotlin.time.Duration
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import me.paxton.yanamix.videoplayer.api.MediaPlayer
import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerResult
import me.paxton.yanamix.videoplayer.api.PlayerState

/**
 * 诊断采集专用的自动播放场景。仅由桌面统一采集在显式参数下提供；普通启动为 null，播放路由行为不变。
 *
 * 场景打开 [mediaId]（当前活动服务器）并全屏，首帧后暂停，等待弹幕装载完成，然后依次播放 [segments]：
 * 每段从 [start] 播到 [end]，段内弹幕层按 [Segment.danmakuVisible] 挂载或卸载。弹幕层可见性只作用于本次
 * 会话的 Host 挂载，不写用户配置；隐藏段不会触发装载协调器的关/开，与用户关闭总开关的路径不同。
 */
interface PlayerDiagnosticScenario {
    val mediaId: String
    val start: Duration
    val end: Duration
    val segments: List<Segment>
    /** 对照条件：本次会话的弹幕 Host 不画描边（不写用户配置）。 */
    val danmakuStrokeOff: Boolean get() = false

    /** [strokeOff] 非空时本段覆盖 [danmakuStrokeOff]；同一会话内逐段交替可抵消段间漂移。 */
    data class Segment(val index: Int, val danmakuVisible: Boolean, val strokeOff: Boolean? = null)

    /** 每一步的诊断标记，桌面写入 JFR；不得阻塞。 */
    fun mark(step: String, segment: Int, danmakuVisible: Boolean, position: Duration?)

    /** 场景结束（成功或失败）；[failure] 非空即失败原因。之后播放路由按普通退出离开。 */
    fun finished(failure: String?)

    /** 播放路由已释放其播放器（会话关闭与 release 已执行），宿主可据此关闭应用。 */
    fun playerReleased()
}

val LocalPlayerDiagnosticScenario = staticCompositionLocalOf<PlayerDiagnosticScenario?> { null }

/** 场景驱动需要的弹幕状态读数；由播放路由从既有面板状态提供。 */
internal class ScenarioDanmakuReadiness(
    val enabled: () -> Boolean,
    val loadedCount: () -> Int?,
    val loadFailure: () -> String?,
)

/**
 * 按 [scenario] 驱动 [player]。所有等待都以播放器或弹幕的实际事件为条件，不设超时；场景失败即停止并报告。
 * [setDanmakuVisible] 在 UI 线程更新弹幕层挂载，[awaitFrames] 等待其后的组合帧生效。
 */
internal suspend fun runPlayerDiagnosticScenario(
    scenario: PlayerDiagnosticScenario,
    player: MediaPlayer,
    danmaku: ScenarioDanmakuReadiness,
    awaitDanmakuReady: suspend () -> Unit,
    setDanmakuVisible: (Boolean) -> Unit,
    awaitFrames: suspend () -> Unit,
    setStrokeOff: (Boolean) -> Unit = {},
): String? = coroutineScope {
    val events = Channel<PlayerEvent>(Channel.UNLIMITED)
    // 订阅先于任何命令；replay 中本次装载已发出的首帧/位置事件也作为首帧依据。
    val collector = launch { player.events.collect { events.send(it) } }
    try {
        suspend fun awaitEvent(predicate: (PlayerEvent) -> Boolean): PlayerEvent {
            while (true) {
                val event = events.receive()
                when (event) {
                    is PlayerEvent.ErrorOccurred -> throw ScenarioFailure("player error: ${event.error}")
                    is PlayerEvent.PlaybackCompleted -> throw ScenarioFailure("playback completed before the scenario ended")
                    else -> if (predicate(event)) return event
                }
            }
        }
        fun drain() { while (events.tryReceive().isSuccess) Unit }
        fun PlayerResult<Unit>.require(command: String) {
            if (this is PlayerResult.Failure) throw ScenarioFailure("$command failed: $error")
        }

        awaitEvent { it is PlayerEvent.FirstFrameRendered || it is PlayerEvent.PositionChanged }
        // 播放界面在 surface 就绪后自动起播一次；等它进入 Playing 再暂停，避免暂停被随后的自动起播覆盖。
        player.state.first { it == PlayerState.Playing }
        player.pause().require("pause")
        scenario.mark("first_frame_paused", -1, true, null)
        if (!danmaku.enabled()) throw ScenarioFailure("danmaku is disabled in the user's settings")
        awaitDanmakuReady()
        danmaku.loadFailure()?.let { throw ScenarioFailure("danmaku load failed: $it") }
        val count = danmaku.loadedCount() ?: throw ScenarioFailure("danmaku readiness ended without a loaded count")
        if (count <= 0) throw ScenarioFailure("danmaku matched with 0 items")
        scenario.mark("danmaku_loaded:$count", -1, true, null)

        for (segment in scenario.segments) {
            val strokeOff = segment.strokeOff ?: scenario.danmakuStrokeOff
            val condition = if (strokeOff) ":nostroke" else ""
            setStrokeOff(strokeOff)
            setDanmakuVisible(segment.danmakuVisible)
            awaitFrames()
            drain()
            player.seek(PlayerPosition(scenario.start, null)).require("seek")
            val seek = awaitEvent { it is PlayerEvent.SeekCompleted } as PlayerEvent.SeekCompleted
            // 弹幕层的 seek 回补由既有 SeekCompleted 消费者完成；再等组合帧使 Host 以回补后的状态进入首帧。
            awaitFrames()
            scenario.mark("segment_ready$condition", segment.index, segment.danmakuVisible, seek.position.position)
            drain()
            player.play().require("play")
            scenario.mark("segment_play$condition", segment.index, segment.danmakuVisible, scenario.start)
            val reached = awaitEvent { it is PlayerEvent.PositionChanged && it.position.position >= scenario.end } as PlayerEvent.PositionChanged
            player.pause().require("pause")
            scenario.mark("segment_end$condition", segment.index, segment.danmakuVisible, reached.position.position)
        }
        setDanmakuVisible(true)
        setStrokeOff(scenario.danmakuStrokeOff)
        scenario.mark("scenario_completed", -1, true, null)
        null
    } catch (failure: ScenarioFailure) {
        scenario.mark("scenario_failed", -1, true, null)
        failure.message
    } finally {
        collector.cancel()
    }
}

internal class ScenarioFailure(message: String) : Exception(message)
