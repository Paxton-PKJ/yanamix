package me.paxton.yanamix.ui.foundation.component

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

class ModalOverlayAndSnackbarAndroidTest {

    @Test
    fun modalOverlayRegistryDismissesTopmostLayerBeforeLowerLayerOnEscape() {
        val registry = ModalOverlayRegistry()
        val drawerToken = Any()
        val sideSheetToken = Any()
        val events = mutableListOf<String>()

        registry.register(drawerToken, PortraitDrawerOverlayLayerPriority) {
            events += "drawer"
            registry.unregister(drawerToken)
        }
        registry.register(sideSheetToken, SideSheetOverlayLayerPriority) {
            events += "side-sheet"
            registry.unregister(sideSheetToken)
        }

        assertTrue(registry.hasActiveOverlay)
        assertTrue(registry.tryDismissTopmost())
        assertEquals(listOf("side-sheet"), events)
        assertTrue(registry.hasActiveOverlay)

        assertTrue(registry.tryDismissTopmost())
        assertEquals(listOf("side-sheet", "drawer"), events)
        assertFalse(registry.hasActiveOverlay)
        assertFalse(registry.tryDismissTopmost())
    }

    @Test
    fun snackbarManagerPausesDuringModalDialogOnAndroidTarget() = runTest {
        val manager = AppSnackbarManager()
        val token = Any()
        val message = AppSnackbarMessage(
            text = "Android background feedback",
            severity = AppSnackbarSeverity.Warning,
            dedupeKey = "android-bg",
        )

        manager.enterModalDialogScope(token)
        assertTrue(manager.show(message))
        assertNull(manager.tryNextMessage())

        manager.exitModalDialogScope(token)
        val delivered = manager.tryNextMessage()
        assertSame(message, delivered)
        manager.onFinished(delivered!!)
        assertNull(manager.tryNextMessage())
    }
}
