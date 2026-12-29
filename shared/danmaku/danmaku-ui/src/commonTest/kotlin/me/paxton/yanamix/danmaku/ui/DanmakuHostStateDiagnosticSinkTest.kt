package me.paxton.yanamix.danmaku.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * [DanmakuHostState] 的**播放边界诊断 sink 注册表**回归（纯 common，不触碰桌面 JFR/文件）：
 * - 无 sink 时入口立即返回，**不**缓冲、**不**事后回放；
 * - 同一 State 可挂**多个** sink（不互相覆盖），广播保序；
 * - detach 只影响被摘除的那个；重复 attach 同一实例只记一次；
 * - position/speed 的 null（缺失）原样透传，不伪成 0。
 */
class DanmakuHostStateDiagnosticSinkTest {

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
    fun noSink_isANoOpAndIsNotReplayedWhenASinkAttachesLater() {
        val state = DanmakuHostState()
        // 未挂 sink：不得抛错、不得缓冲。
        state.recordPlaybackDiagnostic(DanmakuPlaybackDiagnosticEvent.StatePlaying, null, null)
        state.recordPlaybackDiagnostic(DanmakuPlaybackDiagnosticEvent.TraceClosed, null, null)

        val sink = RecordingSink()
        state.attachDiagnosticSink(sink)
        assertTrue(sink.calls.isEmpty(), "挂载前的记录不得事后回放到新 sink")
    }

    @Test
    fun multipleSinks_allReceiveEveryEventInOrder() {
        val state = DanmakuHostState()
        val a = RecordingSink()
        val b = RecordingSink()
        state.attachDiagnosticSink(a)
        state.attachDiagnosticSink(b)

        state.recordPlaybackDiagnostic(DanmakuPlaybackDiagnosticEvent.TraceOpened, null, null)
        state.recordPlaybackDiagnostic(DanmakuPlaybackDiagnosticEvent.StateLoading, null, null)
        state.recordPlaybackDiagnostic(DanmakuPlaybackDiagnosticEvent.StatePlaying, null, null)

        val expected = listOf(
            DanmakuPlaybackDiagnosticEvent.TraceOpened,
            DanmakuPlaybackDiagnosticEvent.StateLoading,
            DanmakuPlaybackDiagnosticEvent.StatePlaying,
        )
        assertEquals(expected, a.calls.map { it.first })
        assertEquals(expected, b.calls.map { it.first }, "同一 State 的多个 sink 互不覆盖")
    }

    @Test
    fun detachRemovesOnlyThatSink() {
        val state = DanmakuHostState()
        val a = RecordingSink()
        val b = RecordingSink()
        state.attachDiagnosticSink(a)
        state.attachDiagnosticSink(b)
        state.detachDiagnosticSink(a)

        state.recordPlaybackDiagnostic(DanmakuPlaybackDiagnosticEvent.StatePaused, null, null)

        assertTrue(a.calls.isEmpty())
        assertEquals(listOf(DanmakuPlaybackDiagnosticEvent.StatePaused), b.calls.map { it.first })
    }

    @Test
    fun duplicateAttachOfTheSameInstance_recordsOnce() {
        val state = DanmakuHostState()
        val sink = RecordingSink()
        state.attachDiagnosticSink(sink)
        state.attachDiagnosticSink(sink)

        state.recordPlaybackDiagnostic(DanmakuPlaybackDiagnosticEvent.StatePlaying, null, null)

        assertEquals(1, sink.calls.size, "同一实例重复挂载不得重复记录")
    }

    @Test
    fun nullPositionAndSpeed_arePassedThroughAsNull() {
        val state = DanmakuHostState()
        val sink = RecordingSink()
        state.attachDiagnosticSink(sink)

        state.recordPlaybackDiagnostic(DanmakuPlaybackDiagnosticEvent.SpeedChanged, null, 1.5f)
        state.recordPlaybackDiagnostic(DanmakuPlaybackDiagnosticEvent.SeekCompleted, 42_000L, null)
        state.recordPlaybackDiagnostic(DanmakuPlaybackDiagnosticEvent.StatePlaying, null, null)

        assertEquals(Triple(DanmakuPlaybackDiagnosticEvent.SpeedChanged, null, 1.5f), sink.calls[0])
        assertEquals(Triple(DanmakuPlaybackDiagnosticEvent.SeekCompleted, 42_000L, null), sink.calls[1])
        val third = sink.calls[2]
        assertNull(third.second)
        assertNull(third.third)
    }
}
