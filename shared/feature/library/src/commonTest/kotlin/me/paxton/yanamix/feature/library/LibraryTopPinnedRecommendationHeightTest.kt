package me.paxton.yanamix.feature.library

import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 媒体库顶停推荐区高度：
 * 大窗 fill；触底后推荐粘住 absoluteMin，随缩窗逐渐顶出下方内容；
 * 禁止触底时推荐铺满视口。
 */
class LibraryTopPinnedRecommendationHeightTest {

    @Test
    fun largeViewport_fillsMinusCategoryReserve_floorInactive() {
        val viewport = 900.dp
        val height = libraryTopPinnedRecommendationHeight(
            viewportHeight = viewport,
            categoryReserve = LibraryCategoryViewportReserve,
        )
        assertEquals(viewport - LibraryCategoryViewportReserve, height)
        assertEquals(viewport, height + LibraryCategoryViewportReserve)
        assertFalse(libraryRecommendationFloorActive(viewport, LibraryCategoryViewportReserve))
        assertTrue(viewport >= LibraryRecommendationFloorStartViewport)
    }

    @Test
    fun noCategoryReserve_fillsEntireViewport() {
        val viewport = 720.dp
        val height = libraryTopPinnedRecommendationHeight(
            viewportHeight = viewport,
            categoryReserve = 0.dp,
        )
        assertEquals(viewport, height)
    }

    @Test
    fun desktopMinWindow_mustBeFloorActive_stickyMinNotFullBleed() {
        assertTrue(
            libraryRecommendationFloorActive(
                LibraryDesktopMinWindowHeight,
                LibraryCategoryViewportReserve,
            ),
            "桌面最小窗高必须触底",
        )
        val height = libraryTopPinnedRecommendationHeight(
            viewportHeight = LibraryDesktopMinWindowHeight,
            categoryReserve = LibraryCategoryViewportReserve,
        )
        val fill = LibraryDesktopMinWindowHeight - LibraryCategoryViewportReserve
        assertTrue(height > fill, "触底时推荐应高于 fill，逐渐顶出分类")
        // 粘住 absoluteMin（被视口封顶），禁止等于整窗满屏跳变语义下的「仅为藏标题」
        assertEquals(
            LibraryRecommendationAbsoluteMinHeight.coerceAtMost(LibraryDesktopMinWindowHeight),
            height,
        )
        // 若 absoluteMin < minWindow，触底后底部仍可有剩余——那是逐渐移出过程，不是满屏推荐
        if (LibraryRecommendationAbsoluteMinHeight < LibraryDesktopMinWindowHeight) {
            assertTrue(height < LibraryDesktopMinWindowHeight)
        }
    }

    @Test
    fun desktopMinContentEstimate_mustBeFloorActive() {
        assertTrue(
            libraryRecommendationFloorActive(
                LibraryDesktopMinContentHeightEstimate,
                LibraryCategoryViewportReserve,
            ),
            "桌面最小内容区必须触底",
        )
        val height = libraryTopPinnedRecommendationHeight(
            viewportHeight = LibraryDesktopMinContentHeightEstimate,
            categoryReserve = LibraryCategoryViewportReserve,
        )
        assertEquals(
            LibraryRecommendationAbsoluteMinHeight.coerceAtMost(LibraryDesktopMinContentHeightEstimate),
            height,
        )
    }

    @Test
    fun floorStartsBeforeMinWindow_withVisibleHeadroom() {
        assertEquals(
            LibraryDesktopMinWindowHeight + LibraryRecommendationFloorHeadroom,
            LibraryRecommendationFloorStartViewport,
        )
        assertTrue(
            LibraryRecommendationFloorHeadroom >= LibraryCategoryViewportReserve,
            "提前量应 ≥ 分类预留，最小窗时才能靠逐渐触底顶完半截标题",
        )
        assertTrue(LibraryRecommendationFloorStartViewport > LibraryDesktopMinWindowHeight)

        val above = LibraryRecommendationFloorStartViewport + 1.dp
        assertFalse(libraryRecommendationFloorActive(above, LibraryCategoryViewportReserve))
        assertEquals(
            above - LibraryCategoryViewportReserve,
            libraryTopPinnedRecommendationHeight(above, LibraryCategoryViewportReserve),
        )

        val justBelow = LibraryRecommendationFloorStartViewport - 1.dp
        assertTrue(libraryRecommendationFloorActive(justBelow, LibraryCategoryViewportReserve))
        // 触底粘住 absoluteMin，不是铺满 justBelow
        assertEquals(
            LibraryRecommendationAbsoluteMinHeight.coerceAtMost(justBelow),
            libraryTopPinnedRecommendationHeight(justBelow, LibraryCategoryViewportReserve),
        )
        assertTrue(
            libraryTopPinnedRecommendationHeight(justBelow, LibraryCategoryViewportReserve) < justBelow ||
                LibraryRecommendationAbsoluteMinHeight >= justBelow,
            "触底不得用推荐铺满视口来藏标题（除非 absoluteMin 已 ≥ 视口）",
        )
    }

    @Test
    fun absoluteMin_exceedsFillAtMinWindow() {
        val fillAtMin = LibraryDesktopMinWindowHeight - LibraryCategoryViewportReserve
        assertTrue(
            LibraryRecommendationAbsoluteMinHeight > fillAtMin,
            "absoluteMin 必须 > 最小窗 fill，否则最小高度不会触底",
        )
    }

    @Test
    fun midFloorZone_recommendationSticksWhileViewportShrinks() {
        // 触底区内缩窗：推荐粘住同一 absoluteMin，下方内容逐渐被顶出（不是推荐跟着视口满铺变矮）。
        val taller = LibraryDesktopMinWindowHeight + LibraryRecommendationFloorHeadroom / 2
        val shorter = LibraryDesktopMinWindowHeight + 20.dp
        assertTrue(libraryRecommendationFloorActive(taller, LibraryCategoryViewportReserve))
        assertTrue(libraryRecommendationFloorActive(shorter, LibraryCategoryViewportReserve))
        val hTaller = libraryTopPinnedRecommendationHeight(taller, LibraryCategoryViewportReserve)
        val hShorter = libraryTopPinnedRecommendationHeight(shorter, LibraryCategoryViewportReserve)
        assertEquals(LibraryRecommendationAbsoluteMinHeight, hTaller)
        assertEquals(LibraryRecommendationAbsoluteMinHeight, hShorter)
        assertEquals(hTaller, hShorter)
        // 视口变了，推荐高度不变 → 底部露出量 = viewport - absoluteMin 随缩窗减小（逐渐移出）
        assertTrue(taller - hTaller > shorter - hShorter)
    }

    @Test
    fun floorDoesNotJumpToFullViewportBleed() {
        // 回归：触底实现禁止 return viewportHeight 满屏（错误逻辑）。
        val viewport = LibraryDesktopMinWindowHeight + 40.dp
        assertTrue(libraryRecommendationFloorActive(viewport, LibraryCategoryViewportReserve))
        val height = libraryTopPinnedRecommendationHeight(viewport, LibraryCategoryViewportReserve)
        assertEquals(LibraryRecommendationAbsoluteMinHeight.coerceAtMost(viewport), height)
        assertTrue(
            height < viewport || LibraryRecommendationAbsoluteMinHeight >= viewport,
            "触底区应粘住 absoluteMin，靠缩窗逐渐顶出下方内容，而非推荐铺满视口",
        )
    }

    @Test
    fun minWindow_gradualFloorClearsCategoryReserveBand() {
        // headroom ≥ reserve 时：最小窗上 absoluteMin ≥ minWindow − 0 量级，
        // 底部不再只挂半截标题（仍是粘住+缩窗，不是满屏推荐）。
        val height = libraryTopPinnedRecommendationHeight(
            viewportHeight = LibraryDesktopMinWindowHeight,
            categoryReserve = LibraryCategoryViewportReserve,
        )
        val bottomGap = LibraryDesktopMinWindowHeight - height
        assertTrue(
            bottomGap <= 0.dp,
            "最小窗触底后底部间隙应 ≤0（分类预留带已逐渐顶尽），实际 gap=$bottomGap",
        )
    }

    @Test
    fun veryShortViewport_neverExceedsViewportItself() {
        val viewport = 200.dp
        val height = libraryTopPinnedRecommendationHeight(
            viewportHeight = viewport,
            categoryReserve = LibraryCategoryViewportReserve,
        )
        assertEquals(viewport, height)
    }

    @Test
    fun nonPositiveViewport_returnsAbsoluteMin() {
        assertEquals(
            LibraryRecommendationAbsoluteMinHeight,
            libraryTopPinnedRecommendationHeight(
                viewportHeight = 0.dp,
                categoryReserve = LibraryCategoryViewportReserve,
            ),
        )
    }

    @Test
    fun categoryReserveIsLayoutEstimate_notBoundToRailMeasure() {
        assertTrue(LibraryCategoryViewportReserve > 0.dp)
        val withReserve = libraryTopPinnedRecommendationHeight(900.dp, LibraryCategoryViewportReserve)
        val without = libraryTopPinnedRecommendationHeight(900.dp, 0.dp)
        assertTrue(without > withReserve)
        assertEquals(900.dp, without)
    }
}
