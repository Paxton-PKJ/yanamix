package me.paxton.yanamix.appshell

import androidx.compose.ui.graphics.Color
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PlayerOverlayPresentationTest {
    private val pageColor = Color(0xFF202124)

    @Test
    fun activeWindowedPlayerCoversUnderlyingDetailsWithPageColor() {
        assertEquals(
            pageColor,
            playerOverlayContainerColor(
                fullscreenActive = false,
                playerRoutePresent = true,
                pageColor = pageColor,
            ),
        )
    }

    @Test
    fun exitingPlayerUsesVisibleBlackSlideBlock() {
        assertEquals(
            Color.Black,
            playerOverlayContainerColor(
                fullscreenActive = false,
                playerRoutePresent = false,
                pageColor = pageColor,
            ),
        )
    }

    @Test
    fun fullscreenPlayerLeavesItsVideoCanvasUncovered() {
        assertNull(
            playerOverlayContainerColor(
                fullscreenActive = true,
                playerRoutePresent = true,
                pageColor = pageColor,
            ),
        )
    }
}
