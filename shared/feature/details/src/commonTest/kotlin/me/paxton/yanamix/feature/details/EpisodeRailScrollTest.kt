package me.paxton.yanamix.feature.details

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class EpisodeRailScrollTest {
    @Test
    fun fullyVisibleItemIsNoneAndDoesNotScroll() {
        assertEquals(
            EpisodeRailJumpKind.None,
            episodeRailJumpKind(
                targetIndex = 12,
                lastIndex = 80,
                firstVisibleIndex = 10,
                lastVisibleIndex = 14,
                targetFullyVisible = true,
                alreadyAtStart = false,
                alreadyAtEnd = false,
            ),
        )
        assertEquals(
            0f,
            episodeRailScrollDeltaPx(
                index = 2,
                lastIndex = 9,
                itemOffset = 20,
                itemSize = 50,
                viewportStart = 0,
                viewportEnd = 200,
            ),
        )
    }

    @Test
    fun firstItemScrollsToViewportStartWhenClipped() {
        assertEquals(
            -20f,
            episodeRailScrollDeltaPx(
                index = 0,
                lastIndex = 9,
                itemOffset = -20,
                itemSize = 50,
                viewportStart = 0,
                viewportEnd = 200,
            ),
        )
    }

    @Test
    fun lastItemScrollsToViewportEndWhenClipped() {
        assertEquals(
            30f,
            episodeRailScrollDeltaPx(
                index = 9,
                lastIndex = 9,
                itemOffset = 180,
                itemSize = 50,
                viewportStart = 0,
                viewportEnd = 200,
            ),
        )
    }

    @Test
    fun clippedMiddleItemScrollsJustEnoughToFullyAppear() {
        assertEquals(
            -20f,
            episodeRailScrollDeltaPx(
                index = 3,
                lastIndex = 9,
                itemOffset = -20,
                itemSize = 50,
                viewportStart = 0,
                viewportEnd = 200,
            ),
        )
        assertEquals(
            30f,
            episodeRailScrollDeltaPx(
                index = 3,
                lastIndex = 9,
                itemOffset = 180,
                itemSize = 50,
                viewportStart = 0,
                viewportEnd = 200,
            ),
        )
    }

    @Test
    fun nearJumpCoversOneExtraViewportOfItems() {
        // 可见 10..14 共 5 张，近距为 5..19。
        assertTrue(episodeRailIsNearJump(5, firstVisibleIndex = 10, lastVisibleIndex = 14))
        assertTrue(episodeRailIsNearJump(14, firstVisibleIndex = 10, lastVisibleIndex = 14))
        assertTrue(episodeRailIsNearJump(19, firstVisibleIndex = 10, lastVisibleIndex = 14))
        assertFalse(episodeRailIsNearJump(4, firstVisibleIndex = 10, lastVisibleIndex = 14))
        assertFalse(episodeRailIsNearJump(20, firstVisibleIndex = 10, lastVisibleIndex = 14))
        assertEquals(
            EpisodeRailJumpKind.Near,
            episodeRailJumpKind(
                targetIndex = 16,
                lastIndex = 80,
                firstVisibleIndex = 10,
                lastVisibleIndex = 14,
                targetFullyVisible = false,
                alreadyAtStart = false,
                alreadyAtEnd = false,
            ),
        )
        assertEquals(
            EpisodeRailJumpKind.Far,
            episodeRailJumpKind(
                targetIndex = 40,
                lastIndex = 80,
                firstVisibleIndex = 10,
                lastVisibleIndex = 14,
                targetFullyVisible = false,
                alreadyAtStart = false,
                alreadyAtEnd = false,
            ),
        )
    }

    @Test
    fun farRemainingIsMostOfAViewportAndIndependentOfIndexGap() {
        val remaining800 = episodeRailFarRemainingPx(viewportSize = 800, itemSize = 200)
        assertEquals(640, remaining800)
        assertTrue(remaining800 >= (800 * 0.6f).toInt())
        assertTrue(remaining800 <= 800)
        // 3→30 与 3→100 共用同一视口行程。
        assertEquals(
            episodeRailFarRemainingPx(viewportSize = 800, itemSize = 200),
            episodeRailFarRemainingPx(viewportSize = 800, itemSize = 200),
        )
    }

    @Test
    fun farRemainingKeepsTargetFromBeingFullyVisibleAfterPrePosition() {
        val viewport = 800
        val item = 200
        val remaining = episodeRailFarRemainingPx(viewport, item)
        // 向前：目标起点在 remaining。完整可见当 remaining + item <= viewport。
        assertTrue(remaining + item > viewport)
    }

    @Test
    fun farPrePositionPlacesTargetOutsideOnTheEntrySide() {
        val remaining = episodeRailFarRemainingPx(viewportSize = 800, itemSize = 200)
        val forward = episodeRailFarPrePosition(
            targetIndex = 50,
            lastIndex = 80,
            goingForward = true,
            itemSize = 200,
            spacing = 12,
            viewportSize = 800,
        )
        assertEquals(50, forward.index)
        assertEquals(-remaining, forward.scrollOffset)

        val backward = episodeRailFarPrePosition(
            targetIndex = 2,
            lastIndex = 80,
            goingForward = false,
            itemSize = 200,
            spacing = 12,
            viewportSize = 800,
        )
        assertEquals(2, backward.index)
        assertEquals(remaining, backward.scrollOffset)
    }

    @Test
    fun farPrePositionForFirstAndLastLeavesAboutOneViewportToTheBoundary() {
        val remaining = episodeRailFarRemainingPx(viewportSize = 800, itemSize = 200)
        val first = episodeRailFarPrePosition(
            targetIndex = 0,
            lastIndex = 80,
            goingForward = false,
            itemSize = 200,
            spacing = 12,
            viewportSize = 800,
        )
        assertEquals(0, first.index)
        assertEquals(remaining, first.scrollOffset)

        val last = episodeRailFarPrePosition(
            targetIndex = 80,
            lastIndex = 80,
            goingForward = true,
            itemSize = 200,
            spacing = 12,
            viewportSize = 800,
        )
        // 末卡最终约在 offset 600，预留 640，约 1240/212 = 5 张卡之前贴起点。
        assertEquals(80 - 5, last.index)
        assertEquals(0, last.scrollOffset)
    }

    @Test
    fun farFinishUsesEstimatedOffsetWhenLastItemIsStillOffscreen() {
        val estimated = episodeRailEstimateItemOffsetPx(
            targetIndex = 80,
            referenceIndex = 75,
            referenceOffset = 0,
            itemSize = 200,
            spacing = 12,
        )
        assertEquals(5 * 212, estimated)
        val delta = episodeRailFinalAlignDeltaPx(
            index = 80,
            lastIndex = 80,
            itemOffset = estimated,
            itemSize = 200,
            viewportStart = 0,
            viewportEnd = 800,
            afterContentPadding = 0,
        )
        // 按估算 offset 滚到终点（1060+200=1260 → 800），不能只用预定 remaining。
        assertEquals(460f, delta)
        assertEquals(
            460f,
            episodeRailRemainingToEndPx(
                lastVisibleIndex = 75,
                lastVisibleOffset = 0,
                lastVisibleSize = 200,
                lastIndex = 80,
                spacing = 12,
                viewportEndOffset = 800,
                afterContentPadding = 0,
            ),
        )
    }

    @Test
    fun lastItemFullyVisibleButNotAtEndStillNeedsAlignment() {
        assertEquals(
            EpisodeRailJumpKind.Near,
            episodeRailJumpKind(
                targetIndex = 20,
                lastIndex = 20,
                firstVisibleIndex = 16,
                lastVisibleIndex = 20,
                targetFullyVisible = true,
                alreadyAtStart = false,
                alreadyAtEnd = false,
            ),
        )
        assertEquals(
            120f,
            episodeRailFinalAlignDeltaPx(
                index = 20,
                lastIndex = 20,
                itemOffset = 700,
                itemSize = 220,
                viewportStart = 0,
                viewportEnd = 800,
                afterContentPadding = 0,
            ),
        )
    }

    @Test
    fun lastItemRemainingMatchesComposeCanScrollForwardAgainstMainAxisAvailable() {
        // Compose 1.11 LazyRow：视口宽 800，start/end padding 各 16。
        // mainAxisAvailableSize = 800 - 16 - 16 = 768
        // viewportStartOffset = -16
        // viewportEndOffset = 768 + 16 = 784
        // canScrollForward 当 last.offset + last.size > 768
        // remaining = 700 + 220 - 768 = 152
        // 若误用 viewportSize.width（800），会少滚 beforePadding（16px），末卡仍露出一点。
        assertEquals(
            152f,
            episodeRailFinalAlignDeltaPx(
                index = 20,
                lastIndex = 20,
                itemOffset = 700,
                itemSize = 220,
                viewportStart = -16,
                viewportEnd = 784,
                afterContentPadding = 16,
            ),
        )
        assertEquals(
            152f,
            episodeRailRemainingToEndPx(
                lastVisibleIndex = 20,
                lastVisibleOffset = 700,
                lastVisibleSize = 220,
                lastIndex = 20,
                spacing = 12,
                viewportEndOffset = 784,
                afterContentPadding = 16,
            ),
        )
        // 末卡还在视口外：从最后一张可见卡外推，同样要对 mainAxisAvailable 而不是视口宽。
        assertEquals(
            508f,
            episodeRailRemainingToEndPx(
                lastVisibleIndex = 78,
                lastVisibleOffset = 652,
                lastVisibleSize = 200,
                lastIndex = 80,
                spacing = 12,
                viewportEndOffset = 784,
                afterContentPadding = 16,
            ),
        )
    }

    @Test
    fun farFinishDeltaIsNotSkippedWhenTargetPeeksIntoTheViewport() {
        val remaining = episodeRailFarRemainingPx(viewportSize = 800, itemSize = 200)
        assertEquals(
            remaining.toFloat(),
            episodeRailFinalAlignDeltaPx(
                index = 50,
                lastIndex = 80,
                itemOffset = remaining,
                itemSize = 200,
                viewportStart = 0,
                viewportEnd = 800,
            ),
        )
    }
}
