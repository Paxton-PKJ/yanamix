package me.paxton.yanamix.videoplayer.ui

import androidx.compose.foundation.background
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.SwingPanel
import androidx.compose.ui.graphics.Color
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import javax.swing.JPanel
import me.paxton.yanamix.videoplayer.api.DesktopOpenGlPlayerSurface
import me.paxton.yanamix.videoplayer.api.DesktopOpenGlRenderTarget
import me.paxton.yanamix.videoplayer.api.MediaPlayer
import me.paxton.yanamix.videoplayer.api.PlayerError
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceRequest
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceSize

@Composable
internal actual fun PlayerSurfaceHost(
    player: MediaPlayer,
    onError: (PlayerError) -> Unit,
    modifier: Modifier,
) {
    var surfaceRequest by remember { mutableStateOf<PlayerSurfaceRequest?>(null) }
    val renderTarget = remember { ComposeDesktopOpenGlRenderTarget() }
    val surface = remember(renderTarget) { DesktopOpenGlPlayerSurface(renderTarget) }

    DisposableEffect(renderTarget) {
        onDispose {
            renderTarget.close()
        }
    }

    SwingPanel(
        factory = {
            DesktopSurfacePanel(
                renderTarget = renderTarget,
                surface = surface,
                onSurfaceRequestChanged = { surfaceRequest = it },
            )
        },
        modifier = modifier.background(Color.Black),
    )

    BindPlayerSurfaceRequest(
        player = player,
        request = surfaceRequest,
        onError = onError,
    )
}

private class DesktopSurfacePanel(
    private val renderTarget: ComposeDesktopOpenGlRenderTarget,
    private val surface: DesktopOpenGlPlayerSurface,
    private val onSurfaceRequestChanged: (PlayerSurfaceRequest?) -> Unit,
) : JPanel() {
    init {
        background = java.awt.Color.BLACK
        addComponentListener(
            object : ComponentAdapter() {
                override fun componentResized(e: ComponentEvent) {
                    publishSurface()
                }
            },
        )
    }

    override fun addNotify() {
        super.addNotify()
        publishSurface()
    }

    override fun removeNotify() {
        onSurfaceRequestChanged(null)
        super.removeNotify()
    }

    private fun publishSurface() {
        if (width <= 0 || height <= 0) {
            onSurfaceRequestChanged(null)
            return
        }
        val currentSize = PlayerSurfaceSize(width = width, height = height)
        renderTarget.updateSize(currentSize)
        onSurfaceRequestChanged(
            PlayerSurfaceRequest(
                surface = surface,
                preferredSize = currentSize,
            ),
        )
    }
}

private class ComposeDesktopOpenGlRenderTarget : DesktopOpenGlRenderTarget {
    override val id: String = "desktop-gl-${nextId.incrementAndGet()}"
    @Volatile
    private var currentSize: PlayerSurfaceSize? = null
    private val renderExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "yanamix-video-render-$id").apply {
            isDaemon = true
        }
    }

    override val size: PlayerSurfaceSize?
        get() = currentSize

    override fun dispatchOnRenderThread(block: () -> Unit) {
        renderExecutor.execute(block)
    }

    fun updateSize(size: PlayerSurfaceSize) {
        currentSize = size
    }

    fun close() {
        renderExecutor.shutdown()
    }

    private companion object {
        val nextId = AtomicLong(0)
    }
}
