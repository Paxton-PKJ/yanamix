package me.paxton.yanamix.window

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.WindowState
import java.awt.EventQueue
import java.awt.Frame
import java.awt.GraphicsEnvironment
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import org.junit.Assume.assumeFalse

class LinuxComposeFullscreenHostTest {
    @Test
    fun linuxHostRestoresFloatingPlacementPositionAndSizeCleanly() {
        assumeFalse(GraphicsEnvironment.isHeadless())
        onEdt {
            val frame = Frame("Linux fullscreen floating test").apply {
                setBounds(120, 140, 800, 600)
            }
            try {
                val windowState = WindowState(
                    placement = WindowPlacement.Floating,
                    position = WindowPosition(120.dp, 140.dp),
                    size = DpSize(800.dp, 600.dp),
                )
                val host = composeFullscreenWindowHost(
                    window = frame,
                    windowState = windowState,
                    osName = "Linux",
                )
                assertIs<LinuxComposeFullscreenWindowHost>(host)

                val controller = WindowsComposeFullscreenController(host)
                controller.apply(true)
                assertTrue(controller.isFullscreen)
                assertEquals(WindowPlacement.Fullscreen, windowState.placement)

                controller.apply(false)
                assertFalse(controller.isFullscreen)
                assertEquals(WindowPlacement.Floating, windowState.placement)
                assertEquals(WindowPosition(120.dp, 140.dp), windowState.position)
                assertEquals(DpSize(800.dp, 600.dp), windowState.size)
            } finally {
                frame.dispose()
            }
        }
    }

    @Test
    fun linuxHostRestoresMaximizedPlacementCleanly() {
        assumeFalse(GraphicsEnvironment.isHeadless())
        onEdt {
            val frame = Frame("Linux fullscreen maximized test").apply {
                setBounds(80, 90, 960, 640)
            }
            try {
                val windowState = WindowState(
                    placement = WindowPlacement.Maximized,
                    position = WindowPosition(80.dp, 90.dp),
                    size = DpSize(960.dp, 640.dp),
                )
                val controller = WindowsComposeFullscreenController(
                    LinuxComposeFullscreenWindowHost(frame, windowState),
                )
                controller.apply(true)
                assertTrue(controller.isFullscreen)
                assertEquals(WindowPlacement.Fullscreen, windowState.placement)

                controller.apply(false)
                assertFalse(controller.isFullscreen)
                assertEquals(WindowPlacement.Maximized, windowState.placement)
            } finally {
                frame.dispose()
            }
        }
    }

    private fun onEdt(block: () -> Unit) {
        if (EventQueue.isDispatchThread()) block() else EventQueue.invokeAndWait(block)
    }
}
