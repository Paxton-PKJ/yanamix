package me.paxton.yanamix.feature.library

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class LibraryRecommendationPagerDragTest {
    @Test
    fun smallRightDragMovesCurrentAndPreviousPagesImmediately() {
        val offsets = recommendationPagerPageOffsets(
            dragOffsetPx = 24f,
            pageWidthPx = 320f,
        )

        assertEquals(24f, offsets.currentOffsetPx)
        assertEquals(-296f, offsets.previousOffsetPx)
        assertNull(offsets.nextOffsetPx)
    }

    @Test
    fun smallLeftDragMovesCurrentAndNextPagesImmediately() {
        val offsets = recommendationPagerPageOffsets(
            dragOffsetPx = -24f,
            pageWidthPx = 320f,
        )

        assertEquals(-24f, offsets.currentOffsetPx)
        assertNull(offsets.previousOffsetPx)
        assertEquals(296f, offsets.nextOffsetPx)
    }

    @Test
    fun wholePageDragAdvancesIndexAndKeepsFollowingRemainder() {
        val step = recommendationPagerStepDrag(
            dragOffsetPx = -260f,
            dragAmountPx = -90f,
            pageWidthPx = 320f,
        )

        assertEquals(1, step.indexDelta)
        assertEquals(-30f, step.dragOffsetPx)
    }

    @Test
    fun settleTargetUsesExistingThresholdAndViewportWidth() {
        assertEquals(
            -320f,
            recommendationPagerSettleTargetOffset(
                dragOffsetPx = -80f,
                dragThresholdPx = 60f,
                pageWidthPx = 320f,
            ),
        )
        assertEquals(
            0f,
            recommendationPagerSettleTargetOffset(
                dragOffsetPx = -40f,
                dragThresholdPx = 60f,
                pageWidthPx = 320f,
            ),
        )
    }

    @Test
    fun nextImageLoadIndexStartsAfterLoadedPageAndStopsBeforeLoopingToCurrent() {
        assertEquals(
            1,
            recommendationNextImageLoadIndex(
                loadedIndex = 0,
                currentIndex = 0,
                itemCount = 4,
            ),
        )
        assertEquals(
            3,
            recommendationNextImageLoadIndex(
                loadedIndex = 2,
                currentIndex = 0,
                itemCount = 4,
            ),
        )
        assertNull(
            recommendationNextImageLoadIndex(
                loadedIndex = 3,
                currentIndex = 0,
                itemCount = 4,
            ),
        )
    }

    @Test
    fun nextImageLoadIndexWrapsWhenCurrentPageIsNotFirst() {
        assertEquals(
            0,
            recommendationNextImageLoadIndex(
                loadedIndex = 3,
                currentIndex = 2,
                itemCount = 4,
            ),
        )
        assertNull(
            recommendationNextImageLoadIndex(
                loadedIndex = 1,
                currentIndex = 2,
                itemCount = 4,
            ),
        )
    }
}
