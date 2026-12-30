package me.paxton.yanamix.videoplayer.backend.mediamp

import android.view.ViewGroup
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import me.paxton.yanamix.videoplayer.api.MediaPlayer
import org.openani.mediamp.exoplayer.compose.ExoPlayerMediampPlayerSurface

/** The application injects this surface; video-player-ui never sees the upstream player. */
@Composable
fun MediampVideoSurface(player: MediaPlayer, modifier: Modifier) {
    val adapter = checkNotNull(player as? AndroidMediampMediaPlayer) {
        "Android MediampVideoSurface requires AndroidMediampMediaPlayer."
    }
    ExoPlayerMediampPlayerSurface(adapter.delegate, modifier) {
        // Compose controls own touch gestures and TV DPAD focus; PlayerView only presents media.
        isFocusable = false
        isFocusableInTouchMode = false
        descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
    }
}
