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
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.WinDef
import java.awt.BorderLayout
import java.awt.Canvas
import java.awt.Component
import java.awt.EventQueue
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.HierarchyEvent
import javax.swing.JPanel
import me.paxton.yanamix.videoplayer.api.DesktopChildWindowPlayerSurface
import me.paxton.yanamix.videoplayer.api.MediaPlayer
import me.paxton.yanamix.videoplayer.api.PlayerError
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceRequest
import me.paxton.yanamix.videoplayer.ui.platform.User32Ext

@Composable
internal actual fun PlayerSurfaceHost(
    player: MediaPlayer,
    onError: (PlayerError) -> Unit,
    modifier: Modifier,
    onDesktopScreenBoundsChanged: (PlayerOverlayScreenBounds?) -> Unit,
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
                onScreenBoundsChanged = onDesktopScreenBoundsChanged,
            )
        },
        modifier = modifier.background(Color.Black),
    )

    DisposableEffect(childWindow) {
        onDispose {
            surfaceRequest = null
            onDesktopScreenBoundsChanged(null)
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
    private val onScreenBoundsChanged: (PlayerOverlayScreenBounds?) -> Unit,
) : JPanel() {
    init {
        layout = BorderLayout()
        background = java.awt.Color.BLACK
        add(childWindow, BorderLayout.CENTER)
        addComponentListener(
            object : ComponentAdapter() {
                override fun componentMoved(e: ComponentEvent) {
                    publishSurface()
                }

                override fun componentResized(e: ComponentEvent) {
                    publishSurface()
                }
            },
        )
        childWindow.addComponentListener(
            object : ComponentAdapter() {
                override fun componentMoved(e: ComponentEvent) {
                    publishSurface()
                }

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
        onScreenBoundsChanged(null)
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
            onScreenBoundsChanged(null)
            return
        }
        onSurfaceRequestChanged(
            PlayerSurfaceRequest(
                surface = surface,
            ),
        )
        onScreenBoundsChanged(childWindow.currentScreenBounds())
    }
}

private fun Component.currentScreenBounds(): PlayerOverlayScreenBounds? {
    if (!isDisplayable || !isShowing || width <= 0 || height <= 0) return null
    val hwndValue = Pointer.nativeValue(Native.getComponentPointer(this))
    if (hwndValue == 0L) return null
    val rect = WinDef.RECT()
    val hwnd = WinDef.HWND(Pointer(hwndValue))
    if (!User32Ext.INSTANCE.GetWindowRect(hwnd, rect)) return null
    return PlayerOverlayScreenBounds(
        x = rect.left,
        y = rect.top,
        width = rect.right - rect.left,
        height = rect.bottom - rect.top,
        sourceHwnd = hwndValue,
    )
}

private class ComposeDesktopChildWindow : Canvas() {
    init {
        background = java.awt.Color.BLACK
    }
}
