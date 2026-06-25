package me.paxton.yanamix.videoplayer.ui

import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import me.paxton.yanamix.videoplayer.ui.platform.User32Ext
import me.paxton.yanamix.videoplayer.ui.platform.shouldKeepOverlayHiddenForShortcutBypass
import me.paxton.yanamix.videoplayer.ui.platform.shouldBypassOverlayHitTestForShortcutModifier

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
    fun largestMonitorWorkAreaUsesSingleLargestArea() {
        assertEquals(
            PlayerOverlayPreallocatedSize(widthPx = 2560, heightPx = 1440),
            largestMonitorWorkAreaSize(
                listOf(
                    PlayerOverlayWorkArea(leftPx = 0, topPx = 0, widthPx = 1920, heightPx = 1080),
                    PlayerOverlayWorkArea(leftPx = 1920, topPx = 0, widthPx = 2560, heightPx = 1440),
                    PlayerOverlayWorkArea(leftPx = -1080, topPx = 0, widthPx = 1080, heightPx = 1920),
                ),
            ),
        )
    }

    @Test
    fun preallocatedSizeFallsBackTo2kWhenNoWorkAreaIsUsable() {
        assertEquals(
            PlayerOverlayPreallocatedSizeResult(
                size = PlayerOverlayPreallocatedSize(
                    widthPx = FALLBACK_PREALLOCATED_OVERLAY_WIDTH_PX,
                    heightPx = FALLBACK_PREALLOCATED_OVERLAY_HEIGHT_PX,
                ),
                source = PlayerOverlayPreallocatedSizeSource.Fallback2k,
            ),
            preallocatedOverlaySizeOrFallback(
                listOf(
                    PlayerOverlayWorkArea(leftPx = 0, topPx = 0, widthPx = 0, heightPx = 1080),
                    PlayerOverlayWorkArea(leftPx = 0, topPx = 0, widthPx = 1920, heightPx = 0),
                ),
            ),
        )
    }

    @Test
    fun preallocatedBoundsKeepViewportAnchorAndPreallocatedSize() {
        assertEquals(
            PlayerContentBounds(leftPx = 80, topPx = 12, widthPx = 2560, heightPx = 1440),
            playerOverlayPreallocatedBounds(
                viewportBounds = PlayerContentBounds(leftPx = 80, topPx = 12, widthPx = 1200, heightPx = 800),
                preallocatedSize = PlayerOverlayPreallocatedSize(widthPx = 2560, heightPx = 1440),
            ),
        )
    }

    @Test
    fun preallocatedBoundsDoNotChangeWhenViewportSizeChanges() {
        val preallocatedSize = PlayerOverlayPreallocatedSize(widthPx = 2560, heightPx = 1440)
        assertEquals(
            PlayerContentBounds(leftPx = 80, topPx = 0, widthPx = 2560, heightPx = 1440),
            playerOverlayPreallocatedBounds(
                viewportBounds = PlayerContentBounds(leftPx = 80, topPx = 0, widthPx = 1000, heightPx = 600),
                preallocatedSize = preallocatedSize,
            ),
        )
        assertEquals(
            PlayerContentBounds(leftPx = 80, topPx = 0, widthPx = 2560, heightPx = 1440),
            playerOverlayPreallocatedBounds(
                viewportBounds = PlayerContentBounds(leftPx = 80, topPx = 0, widthPx = 1800, heightPx = 1000),
                preallocatedSize = preallocatedSize,
            ),
        )
    }

    @Test
    fun overlayWindowRegionUsesViewportInsteadOfPreallocatedCanvas() {
        val viewportBounds = PlayerContentBounds(leftPx = 80, topPx = 12, widthPx = 1200, heightPx = 800)
        assertEquals(
            PlayerContentBounds(leftPx = 80, topPx = 12, widthPx = 2560, heightPx = 1440),
            playerOverlayPreallocatedBounds(
                viewportBounds = viewportBounds,
                preallocatedSize = PlayerOverlayPreallocatedSize(widthPx = 2560, heightPx = 1440),
            ),
        )
        assertEquals(
            PlayerOverlayWindowRegion(leftPx = 0, topPx = 0, rightPx = 1200, bottomPx = 800),
            playerOverlayWindowRegion(viewportBounds),
        )
    }

    @Test
    fun overlayWindowRegionExcludesOwnerResizeBorders() {
        assertEquals(
            PlayerOverlayWindowRegion(leftPx = 8, topPx = 6, rightPx = 1192, bottomPx = 894),
            playerOverlayWindowRegion(
                viewportBounds = PlayerContentBounds(leftPx = 0, topPx = 0, widthPx = 1200, heightPx = 900),
                ownerClientSize = PlayerOverlayOwnerClientSize(widthPx = 1200, heightPx = 900),
                resizeBorder = PlayerOverlayResizeBorder(widthPx = 8, heightPx = 6),
            ),
        )
    }

    @Test
    fun overlayWindowRegionExcludesOnlyTouchedOwnerResizeBorders() {
        assertEquals(
            PlayerOverlayWindowRegion(leftPx = 0, topPx = 6, rightPx = 1192, bottomPx = 894),
            playerOverlayWindowRegion(
                viewportBounds = PlayerContentBounds(leftPx = 80, topPx = 0, widthPx = 1200, heightPx = 900),
                ownerClientSize = PlayerOverlayOwnerClientSize(widthPx = 1280, heightPx = 900),
                resizeBorder = PlayerOverlayResizeBorder(widthPx = 8, heightPx = 6),
            ),
        )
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

    @Test
    fun overlayViewportOutsideAreaIsTransparent() {
        assertEquals(
            PlayerOverlayHitResult.Transparent,
            hitPlayerOverlayViewportChrome(
                x = 1300,
                y = 760,
                viewportWidthPx = 1200,
                viewportHeightPx = 900,
                topBannerHeightPx = 80,
                bottomControlBarHeightPx = 200,
            ),
        )
        assertEquals(
            PlayerOverlayHitResult.Transparent,
            hitPlayerOverlayViewportChrome(
                x = 400,
                y = 940,
                viewportWidthPx = 1200,
                viewportHeightPx = 900,
                topBannerHeightPx = 80,
                bottomControlBarHeightPx = 200,
            ),
        )
    }

    @Test
    fun overlayViewportControlAreasRemainClientHitTargets() {
        assertEquals(
            PlayerOverlayHitResult.Client,
            hitPlayerOverlayViewportChrome(
                x = 400,
                y = 60,
                viewportWidthPx = 1200,
                viewportHeightPx = 900,
                topBannerHeightPx = 80,
                bottomControlBarHeightPx = 200,
            ),
        )
        assertEquals(
            PlayerOverlayHitResult.Client,
            hitPlayerOverlayViewportChrome(
                x = 400,
                y = 760,
                viewportWidthPx = 1200,
                viewportHeightPx = 900,
                topBannerHeightPx = 80,
                bottomControlBarHeightPx = 200,
            ),
        )
    }

    @Test
    fun shortcutModifierPassthroughIsActiveForCommonStartKeys() {
        val modifierKeys = listOf(
            User32Ext.VK_SHIFT,
            User32Ext.VK_CONTROL,
            User32Ext.VK_MENU,
            User32Ext.VK_LSHIFT,
            User32Ext.VK_RSHIFT,
            User32Ext.VK_LCONTROL,
            User32Ext.VK_RCONTROL,
            User32Ext.VK_LMENU,
            User32Ext.VK_RMENU,
            User32Ext.VK_LWIN,
            User32Ext.VK_RWIN,
        )

        for (pressedKey in modifierKeys) {
            assertTrue(
                shouldBypassOverlayHitTestForShortcutModifier { virtualKey -> virtualKey == pressedKey },
                "Expected shortcut passthrough for virtual key $pressedKey",
            )
        }
    }

    @Test
    fun shortcutModifierPassthroughIsInactiveWhenNoCommonStartKeyIsPressed() {
        assertFalse(
            shouldBypassOverlayHitTestForShortcutModifier { virtualKey ->
                virtualKey == User32Ext.VK_RETURN
            },
        )
    }

    @Test
    fun shortcutBypassKeepsOverlayHiddenUntilMouseButtonIsReleased() {
        assertTrue(
            shouldKeepOverlayHiddenForShortcutBypass(
                modifierDown = true,
                pointerButtonDown = false,
                hiddenForShortcutBypass = false,
            ),
        )
        assertTrue(
            shouldKeepOverlayHiddenForShortcutBypass(
                modifierDown = false,
                pointerButtonDown = true,
                hiddenForShortcutBypass = true,
            ),
        )
        assertFalse(
            shouldKeepOverlayHiddenForShortcutBypass(
                modifierDown = false,
                pointerButtonDown = false,
                hiddenForShortcutBypass = true,
            ),
        )
        assertFalse(
            shouldKeepOverlayHiddenForShortcutBypass(
                modifierDown = false,
                pointerButtonDown = true,
                hiddenForShortcutBypass = false,
            ),
        )
    }
}
