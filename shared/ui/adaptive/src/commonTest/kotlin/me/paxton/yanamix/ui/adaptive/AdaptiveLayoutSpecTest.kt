package me.paxton.yanamix.ui.adaptive

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AdaptiveLayoutSpecTest {
    @Test
    fun compactVeryNarrowPhoneUsesTighterMarginsAndCards() {
        val spec = AdaptiveLayoutSpec.from(
            windowWidth = 360.dp,
            windowHeight = 740.dp,
            windowSizeClass = WindowSizeClass.Compact,
            adaptiveLayoutSize = AdaptiveLayoutSize.Touch,
            isTv = false,
        )

        assertTrue(spec.isCompact)
        assertFalse(spec.isMultiColumn)
        assertFalse(spec.useTwoColumnDetailsHeader)
        assertEquals(12.dp, spec.pageHorizontalPadding)
        assertEquals(116.dp, spec.posterCardWidth)
        assertEquals(174.dp, spec.posterCardHeight)
        assertEquals(184.dp, spec.continueWatchingCardWidth)
        assertEquals(104.dp, spec.continueWatchingCardImageHeight)
        assertEquals(160.dp, spec.backdropCardMinWidth)
        assertEquals(260.dp, spec.bannerCardMinWidth)
        assertEquals(Dp.Unspecified, spec.readableContentMaxWidth)
        assertEquals(312.dp, spec.sideSheetWidth())
    }

    @Test
    fun mediumTabletUsesBalancedSpacingAndStandardCards() {
        val spec = AdaptiveLayoutSpec.from(
            windowWidth = 720.dp,
            windowHeight = 960.dp,
            windowSizeClass = WindowSizeClass.Medium,
            adaptiveLayoutSize = AdaptiveLayoutSize.Touch,
            isTv = false,
        )

        assertTrue(spec.isMedium)
        assertTrue(spec.isMultiColumn)
        assertFalse(spec.useTwoColumnDetailsHeader)
        assertEquals(20.dp, spec.pageHorizontalPadding)
        assertEquals(140.dp, spec.posterCardWidth)
        assertEquals(210.dp, spec.posterCardHeight)
        assertEquals(216.dp, spec.continueWatchingCardWidth)
        assertEquals(360.dp, spec.sideSheetWidth())
        assertEquals(480.dp, spec.dialogMaxWidth)
    }

    @Test
    fun expandedDesktopUsesLargerCardsAndTwoColumnDetailsHeader() {
        val spec = AdaptiveLayoutSpec.from(
            windowWidth = 1280.dp,
            windowHeight = 800.dp,
            windowSizeClass = WindowSizeClass.Expanded,
            adaptiveLayoutSize = AdaptiveLayoutSize.Pointer,
            isTv = false,
        )

        assertTrue(spec.isExpanded)
        assertTrue(spec.isMultiColumn)
        assertTrue(spec.useTwoColumnDetailsHeader)
        assertEquals(24.dp, spec.pageHorizontalPadding)
        assertEquals(152.dp, spec.posterCardWidth)
        assertEquals(228.dp, spec.posterCardHeight)
        assertEquals(240.dp, spec.continueWatchingCardWidth)
        assertEquals(720.dp, spec.readableContentMaxWidth)
        assertEquals(560.dp, spec.dialogMaxWidth)
        assertEquals(360.dp, spec.sideSheetWidth())
    }

    @Test
    fun tvTenFootModeUsesLargerCardsAndGenerousSpacing() {
        val spec = AdaptiveLayoutSpec.from(
            windowWidth = 1280.dp,
            windowHeight = 720.dp,
            windowSizeClass = WindowSizeClass.Expanded,
            adaptiveLayoutSize = AdaptiveLayoutSize.Remote,
            isTv = true,
        )

        assertTrue(spec.isTv)
        assertEquals(AdaptiveLayoutSize.Remote, spec.adaptiveLayoutSize)
        assertEquals(168.dp, spec.posterCardWidth)
        assertEquals(252.dp, spec.posterCardHeight)
        assertEquals(272.dp, spec.continueWatchingCardWidth)
        assertEquals(153.dp, spec.continueWatchingCardImageHeight)
        assertEquals(16.dp, spec.itemSpacing)
        assertEquals(28.dp, spec.sectionSpacing)
        assertEquals(840.dp, spec.readableContentMaxWidth)
    }

    @Test
    fun detailsHeroHeightClampsCleanlyForShortAndTallViewports() {
        val compact = AdaptiveLayoutSpec.from(
            windowWidth = 360.dp,
            windowHeight = 400.dp,
            windowSizeClass = WindowSizeClass.Compact,
        )
        assertEquals(220.dp, compact.detailsHeroHeight(400.dp))
        assertEquals(420.dp, compact.detailsHeroHeight(1200.dp))

        val expanded = AdaptiveLayoutSpec.from(
            windowWidth = 1280.dp,
            windowHeight = 800.dp,
            windowSizeClass = WindowSizeClass.Expanded,
        )
        assertEquals(440.dp, expanded.detailsHeroHeight(800.dp))
        assertEquals(540.dp, expanded.detailsHeroHeight(1400.dp))
    }

    @Test
    fun sideSheetWidthPreserves360dpOnNormalWindowsAndClampsOnNarrowScreens() {
        assertEquals(360.dp, AdaptiveLayoutSpec.resolveSideSheetWidth(800.dp))
        assertEquals(360.dp, AdaptiveLayoutSpec.resolveSideSheetWidth(420.dp))
        assertEquals(312.dp, AdaptiveLayoutSpec.resolveSideSheetWidth(360.dp))
        assertEquals(280.dp, AdaptiveLayoutSpec.resolveSideSheetWidth(320.dp))
    }
}
