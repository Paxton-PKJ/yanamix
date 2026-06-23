package me.paxton.yanamix.videoplayer.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DesktopPlayerOverlayGeometryTest {
    @Test
    fun latestUsableOverlayBoundsKeepsSurfaceHwndSnapshot() {
        val bounds = PlayerOverlayScreenBounds(
            x = 120,
            y = 180,
            width = 1200,
            height = 900,
            sourceHwnd = 42L,
        )

        assertEquals(bounds, latestUsableOverlayBounds(bounds))
    }

    @Test
    fun unusableOverlayBoundsAreRejected() {
        assertNull(
            latestUsableOverlayBounds(
                PlayerOverlayScreenBounds(
                    x = 120,
                    y = 180,
                    width = 0,
                    height = 900,
                    sourceHwnd = 42L,
                ),
            ),
        )
        assertNull(
            latestUsableOverlayBounds(
                PlayerOverlayScreenBounds(
                    x = 120,
                    y = 180,
                    width = 1200,
                    height = 900,
                    sourceHwnd = 0L,
                ),
            ),
        )
    }

    @Test
    fun overlayMiddleAreaIsTransparentToOwnerWindow() {
        assertEquals(
            PlayerOverlayHitResult.Transparent,
            hitPlayerOverlayChrome(
                y = 300,
                height = 900,
                topBannerHeightPx = 80,
                bottomControlBarHeightPx = 200,
            ),
        )
    }

    @Test
    fun overlayControlAreasRemainClientHitTargets() {
        assertEquals(
            PlayerOverlayHitResult.Client,
            hitPlayerOverlayChrome(
                y = 60,
                height = 900,
                topBannerHeightPx = 80,
                bottomControlBarHeightPx = 200,
            ),
        )
        assertEquals(
            PlayerOverlayHitResult.Client,
            hitPlayerOverlayChrome(
                y = 760,
                height = 900,
                topBannerHeightPx = 80,
                bottomControlBarHeightPx = 200,
            ),
        )
    }
}
