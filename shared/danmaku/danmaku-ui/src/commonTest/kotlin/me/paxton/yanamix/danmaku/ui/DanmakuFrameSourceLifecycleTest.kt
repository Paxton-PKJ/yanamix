package me.paxton.yanamix.danmaku.ui

import androidx.compose.runtime.BroadcastFrameClock
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class DanmakuFrameSourceLifecycleTest {
    private class Pulses : DanmakuFrameSource {
        val values = Channel<Long>(Channel.UNLIMITED)
        override suspend fun withFrameNanos(onFrame: (Long) -> Unit) { onFrame(values.receive()) }
    }

    @Test
    fun defaultAdapterStillTicksInsideComposeFrameCallback() = runTest {
        val ui = BroadcastFrameClock()
        val state = DanmakuHostState().apply { setPaused(false); setAnchor(0L, 1_000_000_000L, 1f) }
        val job = launch(ui, start = CoroutineStart.UNDISPATCHED) { runDanmakuFrames(state, null, ComposeDanmakuFrameSource) }
        try {
            ui.sendFrame(1_008_333_333L)
            // Do not run the coroutine dispatcher first: this preserves the old
            // callback timing, rather than moving default ticks one UI task later.
            assertEquals(8.333333, state.precisePositionMs, 0.000001)
        } finally { job.cancelAndJoin() }
    }

    @Test
    fun pulseLoopKeepsPauseSeekSpeedAndRealElapsedGaps() = runTest {
        val pulses = Pulses()
        val state = DanmakuHostState().apply { setPaused(false); setAnchor(0L, 1_000_000_000L, 1f) }
        val job = launch(start = CoroutineStart.UNDISPATCHED) { runDanmakuFrames(state, null, pulses) }
        suspend fun pulse(time: Long) { pulses.values.send(time); runCurrent() }
        try {
            pulse(1_008_333_333L)
            state.setPaused(true)
            pulse(5_000_000_000L)
            assertEquals(8.333333, state.precisePositionMs, 0.000001)
            state.setPaused(false)
            pulse(8_000_000_000L)
            assertEquals(8.333333, state.precisePositionMs, 0.000001)
            state.seek(2000L)
            pulse(9_000_000_000L)
            assertEquals(2000.0, state.precisePositionMs, 0.000001)
            pulse(9_016_666_667L)
            assertEquals(2016.666667, state.precisePositionMs, 0.000001)
            state.updateSpeed(2f)
            pulse(10_000_000_000L)
            assertEquals(2016.666667, state.precisePositionMs, 0.000001)
            pulse(10_100_000_000L)
            assertEquals(2216.666667, state.precisePositionMs, 0.000001)
            job.cancelAndJoin()
            pulse(11_000_000_000L)
            assertEquals(2216.666667, state.precisePositionMs, 0.000001)
        } finally { job.cancelAndJoin() }
    }
}
