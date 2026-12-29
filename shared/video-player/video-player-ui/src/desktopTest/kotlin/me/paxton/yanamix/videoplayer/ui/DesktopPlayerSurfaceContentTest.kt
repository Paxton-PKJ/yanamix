package me.paxton.yanamix.videoplayer.ui

import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import me.paxton.yanamix.videoplayer.api.PlayerBufferingState

class DesktopPlayerSurfaceContentTest {
    @Test
    fun composeCanvasMasksOnlyUntilCurrentMediaFirstFrame() {
        assertTrue(shouldMaskComposeCanvasFrame(hasRenderedFirstFrame = false))
        assertFalse(shouldMaskComposeCanvasFrame(hasRenderedFirstFrame = true))
    }

    @Test
    fun composeCanvasShowsLoadingBannerUntilCurrentMediaFirstFrame() {
        val idleBuffering = PlayerBufferingState(isBuffering = false)

        assertTrue(composeCanvasBufferingState(idleBuffering, hasRenderedFirstFrame = false).isBuffering)
        assertFalse(composeCanvasBufferingState(idleBuffering, hasRenderedFirstFrame = true).isBuffering)
    }

    @Test
    fun overlayMenuPositionUsesViewportHeightInsteadOfPreallocatedCanvas() {
        val anchorBounds = IntRect(
            offset = IntOffset(x = 960, y = 740),
            size = IntSize(width = 48, height = 48),
        )

        assertEquals(
            40,
            playerOverlayMenuVerticalPosition(
                anchorBounds = anchorBounds,
                visibleWindowHeight = 800,
                menuHeight = 760,
            ),
        )

        assertEquals(
            680,
            playerOverlayMenuVerticalPosition(
                anchorBounds = anchorBounds,
                visibleWindowHeight = 1440,
                menuHeight = 760,
            ),
        )
    }

    @Test
    fun overlayMenuPositionStaysInsideViewportWidth() {
        val anchorBounds = IntRect(
            offset = IntOffset(x = 1150, y = 740),
            size = IntSize(width = 48, height = 48),
        )

        assertEquals(
            900,
            playerOverlayMenuHorizontalPosition(
                anchorBounds = anchorBounds,
                visibleWindowWidth = 1200,
                menuWidth = 300,
                layoutDirection = LayoutDirection.Ltr,
            ),
        )
    }

    @Test
    fun overlayMenuPositionUsesEmbeddedViewportOrigin() {
        val origin = IntOffset(x = 80, y = 64)
        val anchorBounds = IntRect(
            offset = IntOffset(x = 1230, y = 804),
            size = IntSize(width = 48, height = 48),
        )

        assertEquals(
            980,
            playerOverlayMenuHorizontalPosition(
                anchorBounds = anchorBounds,
                visibleWindowWidth = 1200,
                menuWidth = 300,
                layoutDirection = LayoutDirection.Ltr,
                visibleWindowLeft = origin.x,
            ),
        )
        assertEquals(
            104,
            playerOverlayMenuVerticalPosition(
                anchorBounds = anchorBounds,
                visibleWindowHeight = 800,
                menuHeight = 760,
                visibleWindowTop = origin.y,
            ),
        )
    }

    @Test
    fun fullViewportPopupUsesOriginOnlyAfterViewportIsMeasured() {
        val origin = IntOffset(x = 80, y = 64)

        assertEquals(
            origin,
            playerOverlayViewportOrigin(
                windowOrigin = origin,
                overlayViewportSize = IntSize(width = 1200, height = 800),
            ),
        )
        assertEquals(
            IntOffset.Zero,
            playerOverlayViewportOrigin(
                windowOrigin = origin,
                overlayViewportSize = IntSize.Zero,
            ),
        )
    }
}
