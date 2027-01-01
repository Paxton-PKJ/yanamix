package me.paxton.yanamix.videoplayer.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import me.paxton.yanamix.videoplayer.api.PlayerPosition

class PlayerOverlayAdjustMathTest {
    @Test
    fun clampedSeekTargetStepsAndClampsWithinDuration() {
        assertEquals(
            30.seconds,
            clampedSeekTarget(PlayerPosition(20.seconds, 100.seconds), PlayerSeekStep),
        )
        assertEquals(
            10.seconds,
            clampedSeekTarget(PlayerPosition(20.seconds, 100.seconds), -PlayerSeekStep),
        )
        assertEquals(
            Duration.ZERO,
            clampedSeekTarget(PlayerPosition(4.seconds, 100.seconds), -PlayerSeekStep),
        )
        assertEquals(
            100.seconds,
            clampedSeekTarget(PlayerPosition(96.seconds, 100.seconds), PlayerSeekStep),
        )
    }

    @Test
    fun clampedSeekTargetReturnsNullWhenDurationUnknownOrNonPositive() {
        assertNull(clampedSeekTarget(PlayerPosition(20.seconds, null), PlayerSeekStep))
        assertNull(clampedSeekTarget(PlayerPosition(20.seconds, Duration.ZERO), -PlayerSeekStep))
    }

    @Test
    fun stepLevelFractionStepsWithoutFloatDriftAndClamps() {
        assertEquals(0.6f, stepLevelFraction(0.5f, PlayerLevelStep))
        assertEquals(0.2f, stepLevelFraction(0.3f, -PlayerLevelStep))
        assertEquals(1.0f, stepLevelFraction(0.95f, PlayerLevelStep))
        assertEquals(0.0f, stepLevelFraction(0.05f, -PlayerLevelStep))
    }

    @Test
    fun stepPlaybackSpeedPercentStepsAcrossTicksAndRespectsBounds() {
        assertEquals(125, stepPlaybackSpeedPercent(100, direction = 1))
        assertEquals(75, stepPlaybackSpeedPercent(100, direction = -1))
        assertEquals(125, stepPlaybackSpeedPercent(110, direction = 1))
        assertEquals(100, stepPlaybackSpeedPercent(110, direction = -1))
        assertNull(stepPlaybackSpeedPercent(400, direction = 1))
        assertNull(stepPlaybackSpeedPercent(25, direction = -1))
    }
}
