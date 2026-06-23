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
    onDesktopScreenBoundsChanged: (PlayerOverlayScreenBounds?) -> Unit,
) {
    var surfaceRequest by remember { mutableStateOf<PlayerSurfaceRequest?>(null) }

    Box(modifier = modifier.background(Color.Black)) {
        AndroidView(
            factory = { context ->
                PlayerSurfaceView(context) { surfaceRequest = it }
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
    private val onSurfaceRequestChanged: (PlayerSurfaceRequest?) -> Unit,
) : SurfaceView(context),
    SurfaceHolder.Callback {
    init {
        holder.addCallback(this)
    }

    override fun surfaceCreated(holder: SurfaceHolder) = Unit

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        if (width <= 0 || height <= 0) {
            onSurfaceRequestChanged(null)
            return
        }
        publish(holder, PlayerSurfaceSize(width = width, height = height))
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        onSurfaceRequestChanged(null)
    }

    private fun publish(
        holder: SurfaceHolder,
        size: PlayerSurfaceSize? = null,
    ) {
        onSurfaceRequestChanged(
            PlayerSurfaceRequest(
                surface = AndroidPlayerSurface(holder.surface),
                preferredSize = size,
            ),
        )
    }
}
