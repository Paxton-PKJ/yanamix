package me.paxton.yanamix.feature.player

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import me.paxton.yanamix.videoplayer.api.PlayerState

class PlayerSessionErrorGuardTest {
    @Test
    fun playerCreationEpochRejectsSupersededAttempt() {
        val guard = PlayerSessionErrorGuard()
        val first = guard.beginPlayerCreation()
        assertTrue(guard.isCurrentPlayerCreation(first))

        val second = guard.beginPlayerCreation()
        assertFalse(guard.isCurrentPlayerCreation(first))
        assertTrue(guard.isCurrentPlayerCreation(second))
    }

    @Test
    fun playbackErrorRejectedUntilSessionIsActiveAndPlayerStateIsError() {
        val guard = PlayerSessionErrorGuard()
        val bridge1 = Any()
        val bridge2 = Any()

        // Idle: reject
        assertFalse(guard.shouldAcceptPlaybackError(bridge1, PlayerState.Error))

        // Preparing: reject
        val epoch1 = guard.beginMediaSession()
        assertFalse(guard.shouldAcceptPlaybackError(bridge1, PlayerState.Error))

        // Loading: reject (load failure is surfaced directly by load()'s return/exception path)
        assertTrue(guard.markSessionLoading(epoch1, bridge1))
        assertFalse(guard.shouldAcceptPlaybackError(bridge1, PlayerState.Error))

        // Active: accept only for matching bridge AND PlayerState.Error
        assertTrue(guard.markSessionActive(epoch1, bridge1))
        assertTrue(guard.shouldAcceptPlaybackError(bridge1, PlayerState.Error))
        assertFalse(guard.shouldAcceptPlaybackError(bridge1, PlayerState.Playing))
        assertFalse(guard.shouldAcceptPlaybackError(bridge1, PlayerState.Ready))
        assertFalse(guard.shouldAcceptPlaybackError(bridge1, PlayerState.Loading))
        assertFalse(guard.shouldAcceptPlaybackError(bridge1, PlayerState.Stopped))
        assertFalse(guard.shouldAcceptPlaybackError(bridge2, PlayerState.Error))
        assertFalse(guard.shouldAcceptPlaybackError(null, PlayerState.Error))
    }

    @Test
    fun supersededSessionCannotMutatePhaseOrAcceptErrors() {
        val guard = PlayerSessionErrorGuard()
        val bridge1 = Any()
        val bridge2 = Any()

        val epoch1 = guard.beginMediaSession()
        assertTrue(guard.markSessionLoading(epoch1, bridge1))
        assertTrue(guard.markSessionActive(epoch1, bridge1))

        // Episode switch starts epoch2
        val epoch2 = guard.beginMediaSession()
        assertFalse(guard.isCurrentMediaSession(epoch1))
        assertTrue(guard.isCurrentMediaSession(epoch2))

        // Stale epoch1 transitions are rejected
        assertFalse(guard.markSessionLoading(epoch1, bridge1))
        assertFalse(guard.markSessionActive(epoch1, bridge1))
        assertFalse(guard.markSessionFailed(epoch1))
        assertFalse(guard.shouldAcceptPlaybackError(bridge1, PlayerState.Error))
        assertFalse(guard.shouldAcceptBridgeFailure(bridge1))

        // New epoch2 completes normally
        assertTrue(guard.markSessionLoading(epoch2, bridge2))
        assertTrue(guard.shouldAcceptBridgeFailure(bridge2))
        assertFalse(guard.shouldAcceptBridgeFailure(bridge1))
        assertTrue(guard.markSessionActive(epoch2, bridge2))
        assertTrue(guard.shouldAcceptPlaybackError(bridge2, PlayerState.Error))
        assertTrue(guard.shouldAcceptBridgeFailure(bridge2))
    }

    @Test
    fun invalidateMediaSessionImmediatelyBlocksStalePlaybackAndBridgeErrors() {
        val guard = PlayerSessionErrorGuard()
        val bridge = Any()

        val epoch = guard.beginMediaSession()
        assertTrue(guard.markSessionLoading(epoch, bridge))
        assertTrue(guard.markSessionActive(epoch, bridge))
        assertTrue(guard.shouldAcceptPlaybackError(bridge, PlayerState.Error))
        assertTrue(guard.shouldAcceptBridgeFailure(bridge))

        guard.invalidateMediaSession()
        assertFalse(guard.isCurrentMediaSession(epoch))
        assertFalse(guard.shouldAcceptPlaybackError(bridge, PlayerState.Error))
        assertFalse(guard.shouldAcceptBridgeFailure(bridge))
    }
}
