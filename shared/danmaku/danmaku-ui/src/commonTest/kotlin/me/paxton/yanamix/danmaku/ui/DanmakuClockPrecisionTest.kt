package me.paxton.yanamix.danmaku.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DanmakuClockPrecisionTest {

    @Test
    fun fractionalElapsedMillisPreservesVsyncFraction() {
        val elapsed = fractionalElapsedMillis(16_666_667L, 1.0f)

        assertEquals(16.666667, elapsed, 0.000001)
        assertTrue(elapsed != elapsed.toLong().toDouble())
    }

    @Test
    fun fractionalElapsedMillisAppliesPlaybackSpeedAfterConversion() {
        val elapsed = fractionalElapsedMillis(16_666_667L, 1.5f)

        assertEquals(25.0000005, elapsed, 0.000001)
    }
}
