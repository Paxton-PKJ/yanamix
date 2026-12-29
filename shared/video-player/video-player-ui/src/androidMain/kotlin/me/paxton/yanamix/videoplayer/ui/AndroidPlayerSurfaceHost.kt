package me.paxton.yanamix.videoplayer.ui

import android.content.Context
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.viewinterop.AndroidView
import me.paxton.yanamix.videoplayer.api.AndroidPlayerSurface
import me.paxton.yanamix.videoplayer.api.MediaPlayer
import me.paxton.yanamix.videoplayer.api.PlayerError
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceRequest
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceSize

/**
 * Android 端播放器 Surface 承载组件
 *
 * 使用 SurfaceView 作为 mpv 渲染目标。
 * SurfaceView 在 Compose 中自然支持上层叠加，因此 Compose 内容可以直接渲染在 SurfaceView 之上。
 */
@Composable
internal actual fun PlayerSurfaceHost(
    player: MediaPlayer,
    onError: (PlayerError) -> Unit,
    modifier: Modifier,
) {
    var surfaceRequest by remember { mutableStateOf<PlayerSurfaceRequest?>(null) }
    val currentError by rememberUpdatedState(onError)

    Box(modifier = modifier.background(Color.Black)) {
        AndroidView(
            factory = { context ->
                PlayerSurfaceView(context, { currentError(it) }) { surfaceRequest = it }
            },
            modifier = Modifier.fillMaxSize(),
        )
    }

    BindPlayerSurfaceRequest(
        player = player,
        request = surfaceRequest,
        onError = onError,
    )
}

private class PlayerSurfaceView(
    context: Context,
    private val onError: (PlayerError) -> Unit,
    private val onSurfaceRequestChanged: (PlayerSurfaceRequest?) -> Unit,
) : SurfaceView(context),
    SurfaceHolder.Callback {
    init {
        holder.addCallback(this)
    }

    private var currentSurface: AndroidPlayerSurface? = null

    override fun surfaceCreated(holder: SurfaceHolder) {
        currentSurface = AndroidPlayerSurface(holder.surface)
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        if (width <= 0 || height <= 0) {
            onSurfaceRequestChanged(null)
            return
        }
        val surface = currentSurface ?: return
        onSurfaceRequestChanged(PlayerSurfaceRequest(surface, PlayerSurfaceSize(width, height)))
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        val surface = currentSurface
        currentSurface = null
        val failure = surface?.notifyDestroyed()
        onSurfaceRequestChanged(null)
        if (failure != null) onError(failure)
    }
}
