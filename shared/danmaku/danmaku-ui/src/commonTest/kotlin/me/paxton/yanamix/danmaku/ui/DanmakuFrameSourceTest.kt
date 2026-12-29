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
class DanmakuFrameSourceTest {
    private class Pulses : DanmakuFrameSource {
        val times = Channel<Long>(Channel.UNLIMITED)
        override suspend fun withFrameNanos(onFrame: (Long) -> Unit) { onFrame(times.receive()) }
    }

    @Test
    fun capturedJitterDoesNotReplaceWindowPulseTimeInTheHostLoop() = runTest {
        val ui = BroadcastFrameClock()
        val display = Pulses()
        val state = DanmakuHostState().apply {
            setHostSize(1920f, 1080f, 1f)
            setPaused(false)
            setAnchor(1000L, 1_000_000_000L, 1f)
        }
        val job = launch(ui, start = CoroutineStart.UNDISPATCHED) { runDanmakuFrames(state, null, display) }
        var produced = 1_000_000_000L
        var presented = produced
        try {
            display.times.send(presented); runCurrent(); ui.sendFrame(produced); runCurrent()
            val productionGaps = longArrayOf(6_159_700L, 12_130_200L, 7_952_500L)
            val displayGaps = longArrayOf(8_344_800L, 8_318_800L, 8_332_900L)
            for (i in productionGaps.indices) {
                produced += productionGaps[i]; presented += displayGaps[i]
                display.times.send(presented); runCurrent(); ui.sendFrame(produced); runCurrent()
                val expected = 1000.0 + (presented - 1_000_000_000L) / 1_000_000.0
                assertEquals(expected, state.precisePositionMs, 0.000001)
                assertEquals((320.0 * (expected - 1000.0) / 1000.0).toFloat(),
                    state.rollingTravelPx(1000L, state.motionPosMs, 320f), 0.00001f)
            }
        } finally { job.cancelAndJoin() }
    }
}
