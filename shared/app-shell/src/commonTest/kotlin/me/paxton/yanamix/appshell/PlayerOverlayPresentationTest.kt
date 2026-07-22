package me.paxton.yanamix.appshell

import androidx.compose.ui.graphics.Color
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import me.paxton.yanamix.appshell.route.AppRoute
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId

class PlayerOverlayPresentationTest {
    private val pageColor = Color(0xFF202124)
    private val playerRoute = AppRoute.Player(
        mediaRef = MediaRef(ServerId("server"), MediaId("media")),
    )

    @Test
    fun activeWindowedPlayerCoversUnderlyingDetailsWithPageColor() {
        assertEquals(
            pageColor,
            playerOverlayContainerColor(
                fullscreenActive = false,
                playerContentPresent = true,
                pageColor = pageColor,
            ),
        )
    }

    @Test
    fun composeCanvasExitKeepsRouteSnapshotUntilAnimationCompletes() {
        val state = PlayerExitPresentationState()

        state.beginExit(playerRoute, retainPlayerContent = true)

        assertEquals(playerRoute, state.presentedRoute(activeRoute = null))
        state.finishExit()
        assertNull(state.presentedRoute(activeRoute = null))
    }

    @Test
    fun nativeChildWindowExitDoesNotRetainRouteSnapshot() {
        val state = PlayerExitPresentationState()

        state.beginExit(playerRoute, retainPlayerContent = false)

        assertNull(state.presentedRoute(activeRoute = null))
    }

    @Test
    fun retainedComposeCanvasExitKeepsPagePresentationBehindPlayer() {
        assertEquals(
            pageColor,
            playerOverlayContainerColor(
                fullscreenActive = false,
                playerContentPresent = true,
                pageColor = pageColor,
            ),
        )
    }

    @Test
    fun nativeChildWindowExitUsesVisibleBlackSlideBlock() {
        assertEquals(
            Color.Black,
            playerOverlayContainerColor(
                fullscreenActive = false,
                playerContentPresent = false,
                pageColor = pageColor,
            ),
        )
    }

    @Test
    fun fullscreenPlayerLeavesItsVideoCanvasUncovered() {
        assertNull(
            playerOverlayContainerColor(
                fullscreenActive = true,
                playerContentPresent = true,
                pageColor = pageColor,
            ),
        )
    }
}
