package me.paxton.yanamix.videoplayer.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MusicNote
import kotlin.test.Test
import kotlin.test.assertSame
import me.paxton.yanamix.ui.foundation.icon.MingCuteIcons

class PlayerOverlayIconTest {
    @Test
    fun audioTrackControlUsesMusicNote() {
        assertSame(Icons.Filled.MusicNote, PlayerAudioTrackIcon)
    }

    @Test
    fun danmakuControlUsesTheRequestedFilledIconForEveryState() {
        assertSame(
            MingCuteIcons.DanmakuOffFill,
            playerDanmakuIcon(PlayerDanmakuIconState.Disabled),
        )
        assertSame(
            MingCuteIcons.DanmakuFill,
            playerDanmakuIcon(PlayerDanmakuIconState.EnabledUnmatched),
        )
        assertSame(
            MingCuteIcons.DanmakuOnFill,
            playerDanmakuIcon(PlayerDanmakuIconState.EnabledMatched),
        )
    }
}
