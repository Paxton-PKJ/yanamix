package me.paxton.yanamix.videoplayer.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DesktopPlayerOverlayGeometryTest {
    @Test
    fun contentBoundsIsUsableWhenPositive() {
        val bounds = PlayerContentBounds(
            leftPx = 80,
            topPx = 0,
            widthPx = 1200,
            heightPx = 900,
        )
        assertTrue(bounds.isUsable)
    }

    @Test
    fun contentBoundsIsNotUsableWhenZeroSize() {
        assertFalse(
            PlayerContentBounds(leftPx = 80, topPx = 0, widthPx = 0, heightPx = 900).isUsable,
        )
        assertFalse(
            PlayerContentBounds(leftPx = 80, topPx = 0, widthPx = 1200, heightPx = 0).isUsable,
        )
    }

    @Test
    fun ownerClientBoundsUseContentOffsetAndCurrentClientSize() {
        assertEquals(
            PlayerContentBounds(leftPx = 80, topPx = 0, widthPx = 1200, heightPx = 900),
            playerOverlayBoundsInOwnerClient(
                contentLeftPx = 80,
                contentTopPx = 0,
                ownerClientWidthPx = 1280,
                ownerClientHeightPx = 900,
            ),
        )
    }

    @Test
    fun ownerClientBoundsSupportCollapsedSidebarOffset() {
        assertEquals(
            PlayerContentBounds(leftPx = 24, topPx = 0, widthPx = 1256, heightPx = 900),
            playerOverlayBoundsInOwnerClient(
                contentLeftPx = 24,
                contentTopPx = 0,
                ownerClientWidthPx = 1280,
                ownerClientHeightPx = 900,
            ),
        )
    }

    @Test
    fun ownerClientBoundsAreNullWhenClientIsSmallerThanContentOffset() {
        assertEquals(
            null,
            playerOverlayBoundsInOwnerClient(
                contentLeftPx = 1280,
                contentTopPx = 0,
                ownerClientWidthPx = 1280,
                ownerClientHeightPx = 900,
            ),
        )
        assertEquals(
            null,
            playerOverlayBoundsInOwnerClient(
                contentLeftPx = 80,
                contentTopPx = 900,
                ownerClientWidthPx = 1280,
                ownerClientHeightPx = 900,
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
