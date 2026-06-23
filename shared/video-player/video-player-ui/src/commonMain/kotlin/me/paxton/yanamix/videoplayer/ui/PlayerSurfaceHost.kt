package me.paxton.yanamix.videoplayer.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.withContext
import me.paxton.yanamix.videoplayer.api.MediaPlayer
import me.paxton.yanamix.videoplayer.api.PlayerError
import me.paxton.yanamix.videoplayer.api.PlayerResult
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceRequest

@Composable
internal expect fun PlayerSurfaceHost(
    player: MediaPlayer,
    onError: (PlayerError) -> Unit,
    modifier: Modifier = Modifier,
    onDesktopScreenBoundsChanged: (PlayerOverlayScreenBounds?) -> Unit = {},
)

@Composable
internal fun BindPlayerSurfaceRequest(
    player: MediaPlayer,
    request: PlayerSurfaceRequest?,
    onError: (PlayerError) -> Unit,
) {
    LaunchedEffect(player, request) {
        val activeRequest = request ?: return@LaunchedEffect
        val handle = when (val result = player.bindSurface(activeRequest)) {
            is PlayerResult.Success -> result.value
            is PlayerResult.Failure -> {
                onError(result.error)
                return@LaunchedEffect
            }
        }
        try {
            awaitCancellation()
        } finally {
            withContext(NonCancellable) {
                when (val result = player.unbindSurface(handle)) {
                    is PlayerResult.Success -> Unit
                    is PlayerResult.Failure -> onError(result.error)
                }
            }
        }
    }
}
