package me.paxton.yanamix.feature.details

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class DetailsEpisodeProgressLabelTest {

    @Test
    fun episodeProgressLabelsUseCumulativeMinutesAndSecondsFor59And60And100Minutes() {
        assertEquals(
            "59:00 / 100:00" to "41:00",
            episodeProgressLabels(position = 59.minutes, duration = 100.minutes),
        )
        assertEquals(
            "60:00 / 100:00" to "40:00",
            episodeProgressLabels(position = 60.minutes, duration = 100.minutes),
        )
        assertEquals(
            "75:00 / 100:00" to "25:00",
            episodeProgressLabels(position = 75.minutes, duration = 100.minutes),
        )
        assertEquals(
            "45:00 / 148:00" to "103:00",
            episodeProgressLabels(position = 45.minutes, duration = 148.minutes),
        )
        assertEquals(
            "01:05 / 60:00" to "58:55",
            episodeProgressLabels(position = 65.seconds, duration = 60.minutes),
        )
    }

    @Test
    fun episodeProgressLabelsClampNegativeRemainingAndReturnNullWhenMissing() {
        assertEquals(
            "105:00 / 100:00" to "00:00",
            episodeProgressLabels(position = 105.minutes, duration = 100.minutes),
        )
        assertEquals(null to null, episodeProgressLabels(position = null, duration = 60.minutes))
        assertEquals(null to null, episodeProgressLabels(position = 10.minutes, duration = null))
    }
}
