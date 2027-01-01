package me.paxton.yanamix.videoplayer.backend.mediamp

import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.videoplayer.api.PlayerBufferingState
import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerState

class AndroidMediampAudioAndExternalPauseTest {
    @Test
    fun audioConfigurationEnablesMediaUsageMovieContentFocusAndBecomingNoisy() {
        val config = androidMediampAudioConfiguration()

        assertEquals(C.USAGE_MEDIA, config.audioAttributes.usage)
        assertEquals(C.AUDIO_CONTENT_TYPE_MOVIE, config.audioAttributes.contentType)
        assertTrue(config.handleAudioFocus)
        assertTrue(config.handleAudioBecomingNoisy)
    }

    @Test
    fun configurePlayerBuilderAppliesAudioAttributesFocusAndBecomingNoisy() {
        var recordedAttributes: AudioAttributes? = null
        var recordedHandleAudioFocus: Boolean? = null
        var recordedHandleBecomingNoisy: Boolean? = null

        configureAndroidMediampExoPlayerBuilder(
            setAudioAttributes = { attributes, handleAudioFocus ->
                recordedAttributes = attributes
                recordedHandleAudioFocus = handleAudioFocus
            },
            setHandleAudioBecomingNoisy = { handleBecomingNoisy ->
                recordedHandleBecomingNoisy = handleBecomingNoisy
            },
        )

        val attributes = checkNotNull(recordedAttributes)
        assertEquals(C.USAGE_MEDIA, attributes.usage)
        assertEquals(C.AUDIO_CONTENT_TYPE_MOVIE, attributes.contentType)
        assertEquals(true, recordedHandleAudioFocus)
        assertEquals(true, recordedHandleBecomingNoisy)
    }

    @Test
    fun externalPauseWhilePlayingRequestsPositionBeforePausedStateSync() {
        val outcome = handleExternalPlayWhenReadyChanged(
            playWhenReady = false,
            isLoading = false,
            currentState = PlayerState.Playing,
        )

        assertFalse(outcome.desiredPlaying)
        assertTrue(outcome.shouldEmitPausePosition)
        assertTrue(outcome.shouldSyncState)
    }

    @Test
    fun externalPauseWhileBufferingRequestsPositionBeforePausedStateSync() {
        val outcome = handleExternalPlayWhenReadyChanged(
            playWhenReady = false,
            isLoading = false,
            currentState = PlayerState.Buffering,
        )

        assertFalse(outcome.desiredPlaying)
        assertTrue(outcome.shouldEmitPausePosition)
        assertTrue(outcome.shouldSyncState)
    }

    @Test
    fun externalPauseWhileAlreadyPausedDoesNotEmitDuplicatePosition() {
        val outcome = handleExternalPlayWhenReadyChanged(
            playWhenReady = false,
            isLoading = false,
            currentState = PlayerState.Paused,
        )

        assertFalse(outcome.desiredPlaying)
        assertFalse(outcome.shouldEmitPausePosition)
        assertTrue(outcome.shouldSyncState)
    }

    @Test
    fun externalPauseDuringLoadingClearsDesiredPlayingWithoutPrematurePauseEmission() {
        val outcome = handleExternalPlayWhenReadyChanged(
            playWhenReady = false,
            isLoading = true,
            currentState = PlayerState.Loading,
        )

        assertFalse(outcome.desiredPlaying)
        assertFalse(outcome.shouldEmitPausePosition)
        assertFalse(outcome.shouldSyncState)
    }

    @Test
    fun externalResumeRestoresDesiredPlayingWithoutPausePositionEmission() {
        val outcome = handleExternalPlayWhenReadyChanged(
            playWhenReady = true,
            isLoading = false,
            currentState = PlayerState.Paused,
        )

        assertTrue(outcome.desiredPlaying)
        assertFalse(outcome.shouldEmitPausePosition)
        assertFalse(outcome.shouldSyncState)
    }

    @Test
    fun stateTransitionHelperOnlyRequestsPositionWhenEnteringPaused() {
        assertTrue(shouldEmitPositionBeforeStateTransition(PlayerState.Playing, PlayerState.Paused))
        assertTrue(shouldEmitPositionBeforeStateTransition(PlayerState.Buffering, PlayerState.Paused))
        assertFalse(shouldEmitPositionBeforeStateTransition(PlayerState.Paused, PlayerState.Paused))
        assertFalse(shouldEmitPositionBeforeStateTransition(PlayerState.Paused, PlayerState.Playing))
        assertFalse(shouldEmitPositionBeforeStateTransition(PlayerState.Playing, PlayerState.Buffering))
    }

    @Test
    fun externalPauseEmitsPositionBeforePausedWhenEventArrivesBeforeStateUpdate() = runTest {
        val dispatcher = AndroidMediampEventDispatcher()
        val epoch = 1L
        dispatcher.beginSession(epoch)
        val collected = mutableListOf<PlayerEvent>()
        val collector = launch(start = CoroutineStart.UNDISPATCHED) {
            dispatcher.events.collect { collected.add(it) }
        }

        dispatcher.emitForSession(epoch, PlayerEvent.StateChanged(PlayerState.Loading, PlayerState.Playing))
        dispatcher.emitForSession(epoch, PlayerEvent.PositionChanged(PlayerPosition(10.seconds, 120.seconds)))
        dispatcher.emitForSession(epoch, PlayerEvent.BufferingChanged(PlayerBufferingState(isBuffering = false)))

        var state = PlayerState.Playing
        val exactOffset = PlayerPosition(42.seconds, 120.seconds)
        val outcome = handleExternalPlayWhenReadyChanged(
            playWhenReady = false,
            isLoading = false,
            currentState = state,
        )
        assertTrue(outcome.shouldEmitPausePosition)
        dispatcher.emitForSession(epoch, PlayerEvent.PositionChanged(exactOffset))
        if (outcome.shouldSyncState && state != PlayerState.Paused) {
            val previous = state
            state = PlayerState.Paused
            dispatcher.emitForSession(epoch, PlayerEvent.StateChanged(previous, PlayerState.Paused))
        }

        advanceUntilIdle()
        collector.cancel()

        val pauseIndex = collected.indexOfLast {
            it is PlayerEvent.StateChanged && it.to == PlayerState.Paused
        }
        assertTrue(pauseIndex > 0, "Expected StateChanged(-> Paused) after PositionChanged, got: $collected")
        val precedingPosition = collected.subList(0, pauseIndex).lastOrNull { it is PlayerEvent.PositionChanged }
        assertEquals(exactOffset, assertIs<PlayerEvent.PositionChanged>(precedingPosition).position)
    }

    @Test
    fun externalPauseEmitsPositionBeforePausedWhenStateUpdateArrivesBeforeEvent() = runTest {
        val dispatcher = AndroidMediampEventDispatcher()
        val epoch = 2L
        dispatcher.beginSession(epoch)
        val collected = mutableListOf<PlayerEvent>()
        val collector = launch(start = CoroutineStart.UNDISPATCHED) {
            dispatcher.events.collect { collected.add(it) }
        }

        dispatcher.emitForSession(epoch, PlayerEvent.StateChanged(PlayerState.Loading, PlayerState.Playing))
        dispatcher.emitForSession(epoch, PlayerEvent.PositionChanged(PlayerPosition(15.seconds, 120.seconds)))

        var state = PlayerState.Playing
        val exactOffset = PlayerPosition(58.seconds, 120.seconds)

        // Mirrors AbstractMediampPlayer.commit where delegate.state updates before delegate.events.
        if (shouldEmitPositionBeforeStateTransition(state, PlayerState.Paused)) {
            dispatcher.emitForSession(epoch, PlayerEvent.PositionChanged(exactOffset))
        }
        val previous = state
        state = PlayerState.Paused
        dispatcher.emitForSession(epoch, PlayerEvent.StateChanged(previous, PlayerState.Paused))

        // Subsequent ExternalPlayWhenReadyChanged(false) sees Paused and does not emit a duplicate position.
        val lateOutcome = handleExternalPlayWhenReadyChanged(
            playWhenReady = false,
            isLoading = false,
            currentState = state,
        )
        assertFalse(lateOutcome.desiredPlaying)
        assertFalse(lateOutcome.shouldEmitPausePosition)

        advanceUntilIdle()
        collector.cancel()

        val pauseIndex = collected.indexOfLast {
            it is PlayerEvent.StateChanged && it.to == PlayerState.Paused
        }
        assertTrue(pauseIndex > 0, "Expected StateChanged(-> Paused) after PositionChanged, got: $collected")
        val precedingPosition = collected.subList(0, pauseIndex).lastOrNull { it is PlayerEvent.PositionChanged }
        assertEquals(exactOffset, assertIs<PlayerEvent.PositionChanged>(precedingPosition).position)
        val positionsAfterPause = collected.subList(pauseIndex + 1, collected.size).filterIsInstance<PlayerEvent.PositionChanged>()
        assertTrue(positionsAfterPause.isEmpty(), "Expected no duplicate PositionChanged after Paused, got: $positionsAfterPause")
    }
}
