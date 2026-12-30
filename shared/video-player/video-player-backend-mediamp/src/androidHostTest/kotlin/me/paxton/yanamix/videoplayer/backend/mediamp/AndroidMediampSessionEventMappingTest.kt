package me.paxton.yanamix.videoplayer.backend.mediamp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.time.Duration.Companion.seconds
import me.paxton.yanamix.videoplayer.api.PlayerError
import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerState

class AndroidMediampSessionEventMappingTest {
    @Test
    fun capturedOriginEpochSurvivesStopInvalidationAndNextSessionBeginWithoutBackfill() {
        val epochGate = AndroidMediampMediaPlayerEpoch()

        // Session A starts with epoch 1
        val epochA = epochGate.begin()
        assertEquals(epochA, epochGate.current)

        // Capture originEpoch at event production sites (old error, load failure, completion, stop)
        val oldPlaybackError = MediampSessionEventMapper.playbackErrorEvents(
            originEpoch = epochA,
            from = PlayerState.Playing,
            error = PlayerError.PlaybackFailed("session A codec error"),
        )
        val oldLoadFailure = MediampSessionEventMapper.loadFailureEvents(
            originEpoch = epochA,
            from = PlayerState.Loading,
            error = PlayerError.MediaLoadFailed("session A load failed"),
        )
        val oldCompletion = MediampSessionEventMapper.completionEvents(
            originEpoch = epochA,
            from = PlayerState.Playing,
        )
        val oldStop = MediampSessionEventMapper.stopTransition(
            originEpoch = epochA,
            from = PlayerState.Playing,
        )

        // Stop invalidates A, then B begins with a strictly newer epoch
        epochGate.invalidate()
        assertEquals(null, epochGate.current)

        val epochB = epochGate.begin()
        assertEquals(epochB, epochGate.current)
        assertNotEquals(epochA, epochB)

        val newSessionEvents = listOf(
            MediampSessionEventMapper.stateChanged(epochB, from = PlayerState.Loading, to = PlayerState.Playing),
            MediampSessionEventMapper.positionChanged(epochB, PlayerPosition(5.seconds, 30.seconds)),
        ) + MediampSessionEventMapper.completionEvents(epochB, from = PlayerState.Playing)

        // All buffered Session A events retain epochA (never null and never backfilled with epochB)
        (oldPlaybackError + oldLoadFailure + oldCompletion + oldStop).forEach { event ->
            assertEquals(epochA, event.sessionEpoch)
        }

        // All Session B events carry epochB
        newSessionEvents.forEach { event ->
            assertEquals(epochB, event.sessionEpoch)
        }
        assertEquals(PlayerEvent.PlaybackCompleted(sessionEpoch = epochB), newSessionEvents.last())
    }
}
