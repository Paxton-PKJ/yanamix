package me.paxton.yanamix.feature.player

import kotlin.test.Test
import kotlin.test.assertEquals
import me.paxton.yanamix.videoplayer.ui.PlayerDanmakuIconState

class PlayerDanmakuIconStateTest {
    @Test
    fun disabledAlwaysUsesDisabledState() {
        assertEquals(
            PlayerDanmakuIconState.Disabled,
            resolvePlayerDanmakuIconState(enabled = false, currentDanmakuCount = 123),
        )
    }

    @Test
    fun enabledWithoutMatchUsesUnmatchedState() {
        assertEquals(
            PlayerDanmakuIconState.EnabledUnmatched,
            resolvePlayerDanmakuIconState(enabled = true, currentDanmakuCount = null),
        )
    }

    @Test
    fun enabledSuccessfulMatchUsesMatchedStateIncludingZeroResults() {
        assertEquals(
            PlayerDanmakuIconState.EnabledMatched,
            resolvePlayerDanmakuIconState(enabled = true, currentDanmakuCount = 0),
        )
        assertEquals(
            PlayerDanmakuIconState.EnabledMatched,
            resolvePlayerDanmakuIconState(enabled = true, currentDanmakuCount = 123),
        )
    }
}
