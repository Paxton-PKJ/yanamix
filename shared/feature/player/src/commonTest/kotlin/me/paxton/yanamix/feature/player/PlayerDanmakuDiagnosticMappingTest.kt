package me.paxton.yanamix.feature.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import me.paxton.yanamix.danmaku.ui.DanmakuHostState
import me.paxton.yanamix.danmaku.ui.DanmakuPlaybackDiagnosticEvent
import me.paxton.yanamix.danmaku.ui.DanmakuTimelineSink
import me.paxton.yanamix.videoplayer.api.PlaybackSpeed
import me.paxton.yanamix.videoplayer.api.PlayerBufferingState
import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerState

/**
 * 临时诊断的**接线回归**：直接调用 feature 的 production 记录入口 [recordPlaybackBoundary]（真实
 * [DanmakuHostState]），并核对各 [PlayerEvent] 的映射、序、以及 position/speed 的**缺失位**。
 *
 * 边界：只证明「到达 feature 消费者之后」的映射/广播，**不**覆盖真实后端（mpv/MediaMP）native 事件顺序；
 * 真实 backend 的发射时刻由运行采样体现，此处不臆造。
 */
class PlayerDanmakuDiagnosticMappingTest {

    private class RecordingSink : DanmakuTimelineSink {
        val calls = mutableListOf<Triple<DanmakuPlaybackDiagnosticEvent, Long?, Float?>>()
        override fun recordPlaybackDiagnostic(
            event: DanmakuPlaybackDiagnosticEvent,
            positionMs: Long?,
            speed: Float?,
        ) {
            calls += Triple(event, positionMs, speed)
        }
    }

    @Test
    fun stateChangedMapsEachPlayerStateToItsOwnFiniteEvent() {
        val expected = mapOf(
            PlayerState.Idle to DanmakuPlaybackDiagnosticEvent.StateIdle,
            PlayerState.Loading to DanmakuPlaybackDiagnosticEvent.StateLoading,
            PlayerState.Ready to DanmakuPlaybackDiagnosticEvent.StateReady,
            PlayerState.Buffering to DanmakuPlaybackDiagnosticEvent.StateBuffering,
            PlayerState.Playing to DanmakuPlaybackDiagnosticEvent.StatePlaying,
            PlayerState.Paused to DanmakuPlaybackDiagnosticEvent.StatePaused,
            PlayerState.Stopped to DanmakuPlaybackDiagnosticEvent.StateStopped,
            PlayerState.Completed to DanmakuPlaybackDiagnosticEvent.StateCompleted,
            PlayerState.Error to DanmakuPlaybackDiagnosticEvent.StateError,
            PlayerState.Released to DanmakuPlaybackDiagnosticEvent.StateReleased,
        )
        for ((state, event) in expected) {
            assertEquals(
                event,
                PlayerEvent.StateChanged(from = PlayerState.Idle, to = state).toDanmakuPlaybackDiagnosticEvent(),
                "StateChanged($state)",
            )
        }
        assertEquals(10, expected.size, "覆盖全部 PlayerState 取值")
    }

    @Test
    fun lowFrequencyBoundariesMap_distinguishingBufferingEdges() {
        assertEquals(
            DanmakuPlaybackDiagnosticEvent.FirstFrameRendered,
            PlayerEvent.FirstFrameRendered().toDanmakuPlaybackDiagnosticEvent(),
        )
        assertEquals(
            DanmakuPlaybackDiagnosticEvent.BufferingStarted,
            PlayerEvent.BufferingChanged(PlayerBufferingState(isBuffering = true)).toDanmakuPlaybackDiagnosticEvent(),
        )
        assertEquals(
            DanmakuPlaybackDiagnosticEvent.BufferingEnded,
            PlayerEvent.BufferingChanged(PlayerBufferingState(isBuffering = false)).toDanmakuPlaybackDiagnosticEvent(),
        )
        assertEquals(
            DanmakuPlaybackDiagnosticEvent.SeekCompleted,
            PlayerEvent.SeekCompleted(PlayerPosition(42.seconds)).toDanmakuPlaybackDiagnosticEvent(),
        )
        assertEquals(
            DanmakuPlaybackDiagnosticEvent.SpeedChanged,
            PlayerEvent.SpeedChanged(PlaybackSpeed(1.5f)).toDanmakuPlaybackDiagnosticEvent(),
        )
    }

    @Test
    fun highFrequencyAndUnrelatedEvents_areNotRecorded() {
        assertNull(PlayerEvent.PositionChanged(PlayerPosition(12.seconds)).toDanmakuPlaybackDiagnosticEvent())
        assertNull(PlayerEvent.PauseCheckpoint(PlayerPosition(12.seconds)).toDanmakuPlaybackDiagnosticEvent())
        assertNull(PlayerEvent.PlaybackCompleted().toDanmakuPlaybackDiagnosticEvent())
        assertNull(PlayerEvent.SourceChanged(sourceId = "s").toDanmakuPlaybackDiagnosticEvent())
    }

    @Test
    fun productionEntry_broadcastsMappedEventWithExplicitPositionAndSpeedOnly() {
        val state = DanmakuHostState()
        val sink = RecordingSink()
        state.attachDiagnosticSink(sink)

        state.recordPlaybackBoundary(PlayerEvent.StateChanged(PlayerState.Ready, PlayerState.Loading))
        state.recordPlaybackBoundary(PlayerEvent.PositionChanged(PlayerPosition(12.seconds))) // 高频：不记录
        state.recordPlaybackBoundary(PlayerEvent.FirstFrameRendered())
        state.recordPlaybackBoundary(PlayerEvent.BufferingChanged(PlayerBufferingState(isBuffering = true)))
        state.recordPlaybackBoundary(PlayerEvent.SeekCompleted(PlayerPosition(42.seconds + 123.milliseconds)))
        state.recordPlaybackBoundary(PlayerEvent.SpeedChanged(PlaybackSpeed(2f)))
        state.recordPlaybackBoundary(PlayerEvent.BufferingChanged(PlayerBufferingState(isBuffering = false)))

        assertEquals(
            listOf(
                DanmakuPlaybackDiagnosticEvent.StateLoading,
                DanmakuPlaybackDiagnosticEvent.FirstFrameRendered,
                DanmakuPlaybackDiagnosticEvent.BufferingStarted,
                DanmakuPlaybackDiagnosticEvent.SeekCompleted,
                DanmakuPlaybackDiagnosticEvent.SpeedChanged,
                DanmakuPlaybackDiagnosticEvent.BufferingEnded,
            ),
            sink.calls.map { it.first },
            "PositionChanged 不占用时间线；其余边界保序",
        )
        assertTrue(sink.calls[0].second == null && sink.calls[0].third == null, "state 事件不臆造位置/倍速")
        assertEquals(42_123L, sink.calls[3].second, "SeekCompleted 带上事件自身的位置")
        assertNull(sink.calls[3].third)
        assertNull(sink.calls[4].second)
        assertEquals(2f, sink.calls[4].third, "SpeedChanged 带上事件自身的倍速")
    }
}
