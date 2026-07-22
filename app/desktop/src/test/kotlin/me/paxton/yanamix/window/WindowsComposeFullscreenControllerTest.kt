package me.paxton.yanamix.window

import java.awt.EventQueue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import me.paxton.yanamix.shouldRenderMediampVideoSurface

class WindowsComposeFullscreenControllerTest {
    @Test
    fun leavingFullscreenRestoresTheExactPreFullscreenPlacement() = onEdt {
        val maximized = restoreState(showCommand = Win32.SW_SHOWMAXIMIZED)
        val host = RecordingFullscreenHost(maximized)
        val controller = WindowsComposeFullscreenController(host)

        controller.apply(true)
        controller.apply(false)

        assertEquals(listOf(maximized), host.restored)
        assertFalse(controller.isFullscreen)
    }

    @Test
    fun repeatedRequestsDoNotOverwriteTheOriginalRestoreState() = onEdt {
        val floating = restoreState(showCommand = Win32.SW_SHOWNORMAL)
        val host = RecordingFullscreenHost(floating)
        val controller = WindowsComposeFullscreenController(host)

        controller.apply(true)
        controller.apply(true)
        controller.apply(false)
        controller.apply(false)

        assertEquals(1, host.enterCount)
        assertEquals(listOf(floating), host.restored)
        assertFalse(controller.isFullscreen)
    }

    @Test
    fun successfulEnterPublishesFullscreenState() = onEdt {
        val controller = WindowsComposeFullscreenController(
            RecordingFullscreenHost(restoreState(showCommand = Win32.SW_SHOWNORMAL)),
        )

        controller.apply(true)

        assertTrue(controller.isFullscreen)
    }

    @Test
    fun interactiveResizeSuspendsOnlyTheMediampGpuSurface() {
        assertFalse(shouldRenderMediampVideoSurface(interactiveWindowResize = true))
        assertTrue(shouldRenderMediampVideoSurface(interactiveWindowResize = false))
    }

    private fun restoreState(showCommand: Int): ComposeFullscreenRestoreState =
        ComposeFullscreenRestoreState(
            style = 0x1234,
            placement = ComposeWindowPlacementSnapshot(
                flags = 0,
                showCommand = showCommand,
                minimumPosition = ComposeWindowPoint(-1, -1),
                maximumPosition = ComposeWindowPoint(10, 20),
                normalBounds = ComposeWindowRect(100, 200, 900, 700),
            ),
        )

    private fun onEdt(block: () -> Unit) {
        if (EventQueue.isDispatchThread()) block() else EventQueue.invokeAndWait(block)
    }

    private class RecordingFullscreenHost(
        private val state: ComposeFullscreenRestoreState,
    ) : ComposeFullscreenWindowHost {
        var enterCount: Int = 0
        val restored = mutableListOf<ComposeFullscreenRestoreState>()

        override fun enterFullscreen(): ComposeFullscreenRestoreState {
            enterCount += 1
            return state
        }

        override fun restore(state: ComposeFullscreenRestoreState) {
            restored += state
        }
    }
}
