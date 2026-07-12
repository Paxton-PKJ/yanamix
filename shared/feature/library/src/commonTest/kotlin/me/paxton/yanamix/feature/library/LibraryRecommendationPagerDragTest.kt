package me.paxton.yanamix.feature.library

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LibraryRecommendationPagerDragTest {
    @Test
    fun completedSettleAdvancesIndexAndClearsOffsetAsOnePosition() {
        assertEquals(
            RecommendationPagerPosition(currentIndex = 1, dragOffsetPx = 0f),
            recommendationPagerFinishedPosition(
                currentIndex = 0,
                targetOffsetPx = -320f,
                itemCount = 4,
            ),
        )
        assertEquals(
            RecommendationPagerPosition(currentIndex = 3, dragOffsetPx = 0f),
            recommendationPagerFinishedPosition(
                currentIndex = 0,
                targetOffsetPx = 320f,
                itemCount = 4,
            ),
        )
    }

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

    @Test
    fun dominantIndexStaysCurrentBelowHalfPage() {
        // 未测量（pageWidthPx<=0）/ 静止 / 拖动不足半屏：当前页仍为视觉主导页，取色不切换（delta=0）。
        assertEquals(0, recommendationPagerDominantIndexDelta(dragOffsetPx = 0f, pageWidthPx = 0f))
        assertEquals(0, recommendationPagerDominantIndexDelta(dragOffsetPx = 0f, pageWidthPx = 320f))
        assertEquals(0, recommendationPagerDominantIndexDelta(dragOffsetPx = -159f, pageWidthPx = 320f))
        assertEquals(0, recommendationPagerDominantIndexDelta(dragOffsetPx = 159f, pageWidthPx = 320f))
    }

    @Test
    fun dominantIndexSwitchesAtOrPastHalfPage() {
        // 滑过推荐区一半即换色（含手动拖动）：左滑达/过半→下一页主导(+1)，右滑达/过半→上一页主导(-1)。
        assertEquals(1, recommendationPagerDominantIndexDelta(dragOffsetPx = -160f, pageWidthPx = 320f))
        assertEquals(1, recommendationPagerDominantIndexDelta(dragOffsetPx = -220f, pageWidthPx = 320f))
        assertEquals(-1, recommendationPagerDominantIndexDelta(dragOffsetPx = 160f, pageWidthPx = 320f))
        assertEquals(-1, recommendationPagerDominantIndexDelta(dragOffsetPx = 220f, pageWidthPx = 320f))
    }
    @Test
    fun diskProbeStartsForEveryUnresolvedRecommendationWithoutWaitingForPreviousDecode() {
        assertEquals(
            listOf(1, 2, 3),
            recommendationDiskProbeIndexes(
                loadIndexes = listOf(0, 1, 2, 3),
                currentIndex = 0,
                diskProbeResults = mapOf(1 to null, 2 to null, 3 to null),
            ),
        )
        assertEquals(
            listOf(2, 3),
            recommendationDiskProbeIndexes(
                loadIndexes = listOf(0, 1, 2, 3),
                currentIndex = 0,
                diskProbeResults = mapOf(1 to true, 2 to null, 3 to null),
            ),
        )
    }

    @Test
    fun networkPreloadWaitsForDiskProbeThenAdvancesOnlyThroughMisses() {
        assertEquals(
            null,
            recommendationNetworkPreloadIndex(
                loadIndexes = listOf(0, 1, 2, 3),
                currentIndex = 0,
                attemptedIndexes = emptyList(),
                diskProbeResults = mapOf(1 to false, 2 to null, 3 to true),
            ),
        )
        assertEquals(
            1,
            recommendationNetworkPreloadIndex(
                loadIndexes = listOf(0, 1, 2, 3),
                currentIndex = 0,
                attemptedIndexes = listOf(3),
                diskProbeResults = mapOf(1 to false, 2 to false, 3 to true),
            ),
        )
        assertEquals(
            2,
            recommendationNetworkPreloadIndex(
                loadIndexes = listOf(0, 1, 2, 3),
                currentIndex = 0,
                attemptedIndexes = listOf(1, 3),
                diskProbeResults = mapOf(1 to false, 2 to false, 3 to true),
            ),
        )
    }

    @Test
    fun settlingPendingDestinationKeepsTheSameKeyedPageIdentity() {
        val beforeCommit = recommendationPagerVisiblePagePlacements(
            currentIndex = 0,
            itemCount = 4,
            offsets = recommendationPagerPageOffsets(dragOffsetPx = -320f, pageWidthPx = 320f),
        )
        val afterCommit = recommendationPagerVisiblePagePlacements(
            currentIndex = 1,
            itemCount = 4,
            offsets = recommendationPagerPageOffsets(dragOffsetPx = 0f, pageWidthPx = 320f),
        )

        assertEquals(0f, beforeCommit.single { it.index == 1 }.offsetPx)
        assertEquals(0f, afterCommit.single { it.index == 1 }.offsetPx)
    }

    @Test
    fun recommendationItemWaitsForPrimaryAndLogoBeforeAdvancing() {
        assertEquals(null, recommendationItemPreloadOutcome(primarySuccessful = true, logoSuccessful = null))
        assertEquals(null, recommendationItemPreloadOutcome(primarySuccessful = null, logoSuccessful = true))
        assertEquals(true, recommendationItemPreloadOutcome(primarySuccessful = true, logoSuccessful = true))
        assertEquals(false, recommendationItemPreloadOutcome(primarySuccessful = false, logoSuccessful = true))
        assertEquals(false, recommendationItemPreloadOutcome(primarySuccessful = true, logoSuccessful = false))
    }

    @Test
    fun visibleRecommendationResourcesRequireBothPrimaryAndLogoTerminalStates() {
        assertFalse(recommendationVisibleResourcesReady(primaryTerminal = false, logoTerminal = false))
        assertFalse(recommendationVisibleResourcesReady(primaryTerminal = true, logoTerminal = false))
        assertFalse(recommendationVisibleResourcesReady(primaryTerminal = false, logoTerminal = true))
        assertTrue(recommendationVisibleResourcesReady(primaryTerminal = true, logoTerminal = true))
    }
}
