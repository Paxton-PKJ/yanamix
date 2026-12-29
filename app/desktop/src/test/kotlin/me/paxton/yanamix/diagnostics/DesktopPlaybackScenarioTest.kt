package me.paxton.yanamix.diagnostics

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.milliseconds

class DesktopPlaybackScenarioTest {
    @Test
    fun parsesTheCaptureSpecificationExactly() {
        val scenario = DesktopPlaybackScenario.parse("mediaId=215189;startMs=390000;endMs=540000;segments=on,off,on,off")
        assertEquals("215189", scenario.mediaId)
        assertEquals(390_000.milliseconds, scenario.start)
        assertEquals(540_000.milliseconds, scenario.end)
        assertEquals(listOf(true, false, true, false), scenario.danmakuVisibleSegments)
        assertEquals(false, scenario.danmakuStrokeOff)
        assertEquals(true, DesktopPlaybackScenario.parse("mediaId=1;startMs=0;endMs=10;segments=on;stroke=off").danmakuStrokeOff)
        val alternating = DesktopPlaybackScenario.parse("mediaId=1;startMs=0;endMs=10;segments=on-nostroke,on,off")
        assertEquals(listOf(true, true, false), alternating.danmakuVisibleSegments)
        assertEquals(listOf(true, null, null), alternating.segmentStrokeOff)
    }

    @Test
    fun rejectsMissingUnknownOrInvalidFields() {
        for (spec in listOf(
            "mediaId=1;startMs=0;endMs=10",
            "mediaId=1;startMs=0;endMs=10;segments=on;extra=1",
            "mediaId=1;startMs=10;endMs=10;segments=on",
            "mediaId=1;startMs=x;endMs=10;segments=on",
            "mediaId=1;startMs=0;endMs=10;segments=on,maybe",
            "mediaId=;startMs=0;endMs=10;segments=on",
            "mediaId=1;startMs=0;endMs=10;segments=on;stroke=thin",
        )) assertFailsWith<IllegalArgumentException>(spec) { DesktopPlaybackScenario.parse(spec) }
    }

    @Test
    fun appCloseWaitsForTheScenarioToFinish() {
        val scenario = DesktopPlaybackScenario.parse("mediaId=1;startMs=0;endMs=10;segments=on")
        var closed = 0
        scenario.closeApplication = { closed++ }
        scenario.playerReleased()
        java.awt.EventQueue.invokeAndWait { }
        assertEquals(0, closed, "A release before the scenario finished is not a scenario exit")
        try {
            scenario.finished(null)
            scenario.playerReleased()
            java.awt.EventQueue.invokeAndWait { }
            assertEquals(1, closed)
            assertEquals("completed", System.getProperty(PLAYBACK_SCENARIO_RESULT))
        } finally {
            System.clearProperty(PLAYBACK_SCENARIO_RESULT)
        }
    }
}
