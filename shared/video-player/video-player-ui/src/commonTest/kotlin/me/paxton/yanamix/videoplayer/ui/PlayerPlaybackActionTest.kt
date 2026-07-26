package me.paxton.yanamix.videoplayer.ui

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import me.paxton.yanamix.videoplayer.api.PlayerState

class PlayerPlaybackActionTest {
    @Test
    fun onlyPlayingShowsPauseAction() {
        assertTrue(playerShowsPauseAction(PlayerState.Playing))
        PlayerState.entries.filterNot { it == PlayerState.Playing }.forEach { state ->
            assertFalse(playerShowsPauseAction(state), "expected play action for $state")
        }
    }
}
