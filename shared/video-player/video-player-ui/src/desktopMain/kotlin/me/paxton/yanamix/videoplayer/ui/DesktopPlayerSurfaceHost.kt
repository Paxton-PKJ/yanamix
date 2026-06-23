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
import java.awt.BorderLayout
import java.awt.Canvas
import java.awt.EventQueue
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.HierarchyEvent
import javax.swing.JPanel
import me.paxton.yanamix.videoplayer.api.DesktopChildWindowPlayerSurface
import me.paxton.yanamix.videoplayer.api.MediaPlayer
import me.paxton.yanamix.videoplayer.api.PlayerError
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceRequest

@Composable
internal actual fun PlayerSurfaceHost(
    player: MediaPlayer,
    onError: (PlayerError) -> Unit,
    modifier: Modifier,
) {
    var surfaceRequest by remember { mutableStateOf<PlayerSurfaceRequest?>(null) }
    val childWindow = remember { ComposeDesktopChildWindow() }
    val surface = remember(childWindow) { DesktopChildWindowPlayerSurface(childWindow) }

    SwingPanel(
        factory = {
            DesktopSurfacePanel(
                childWindow = childWindow,
                surface = surface,
                onSurfaceRequestChanged = { surfaceRequest = it },
            )
        },
        modifier = modifier.background(Color.Black),
    )

    DisposableEffect(childWindow) {
        onDispose {
            surfaceRequest = null
        }
    }

    BindPlayerSurfaceRequest(
        player = player,
        request = surfaceRequest,
        onError = onError,
    )
}

private class DesktopSurfacePanel(
    private val childWindow: ComposeDesktopChildWindow,
    private val surface: DesktopChildWindowPlayerSurface,
    private val onSurfaceRequestChanged: (PlayerSurfaceRequest?) -> Unit,
) : JPanel() {
    init {
        layout = BorderLayout()
        background = java.awt.Color.BLACK
        add(childWindow, BorderLayout.CENTER)
        childWindow.addComponentListener(
            object : ComponentAdapter() {
                override fun componentShown(e: ComponentEvent) {
                    publishSurface()
                }

                override fun componentResized(e: ComponentEvent) {
                    publishSurface()
                }
            },
        )
        childWindow.addHierarchyListener { event ->
            if ((event.changeFlags and HierarchyEvent.SHOWING_CHANGED.toLong()) != 0L) {
                publishSurface()
            }
        }
    }

    override fun addNotify() {
        super.addNotify()
        EventQueue.invokeLater { publishSurface() }
    }

    override fun removeNotify() {
        onSurfaceRequestChanged(null)
        super.removeNotify()
    }

    private fun publishSurface() {
        if (
            !childWindow.isDisplayable ||
            !childWindow.isShowing ||
            childWindow.width <= 0 ||
            childWindow.height <= 0
        ) {
            onSurfaceRequestChanged(null)
            return
        }
        onSurfaceRequestChanged(
            PlayerSurfaceRequest(
                surface = surface,
            ),
        )
    }
}

private class ComposeDesktopChildWindow : Canvas() {
    init {
        background = java.awt.Color.BLACK
    }
}
