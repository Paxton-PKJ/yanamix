package me.paxton.yanamix.ui.foundation.component

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RailImagePreloadTest {

    @Test
    fun preloadIndexesExpandsBothSidesUpToMaxPerSide() {
        // 可见区间 3..5，未尝试任何项 -> 两侧各取最多 3 个。
        val indexes = railPreloadIndexes(
            itemCount = 20,
            visibleIndexes = listOf(3, 4, 5),
            attemptedIndexes = emptyList(),
            maxPerSide = 3,
        )
        // 左侧 2,1,0；右侧 6,7,8。
        assertEquals(listOf(2, 1, 0, 6, 7, 8), indexes)
    }

    @Test
    fun preloadIndexesSkipsAttemptedAndVisible() {
        // 2 与 6 已尝试结束，1 在可见区间 -> 左侧跳过 2 取 1,0；右侧跳过 6 取 7,8。
        val indexes = railPreloadIndexes(
            itemCount = 20,
            visibleIndexes = listOf(1, 2, 3, 4, 5),
            attemptedIndexes = listOf(2, 6),
            maxPerSide = 3,
        )
        // 左侧：0（2 attempted、1 visible）-> 只剩 0；右侧：7,8,9（6 attempted）。
        assertEquals(listOf(0, 7, 8, 9), indexes)
    }

    @Test
    fun preloadIndexesClampsAtBoundaries() {
        // 可见区间贴近左边界。
        val indexes = railPreloadIndexes(
            itemCount = 10,
            visibleIndexes = listOf(0, 1),
            attemptedIndexes = emptyList(),
            maxPerSide = 3,
        )
        // 左侧无；右侧 2,3,4。
        assertEquals(listOf(2, 3, 4), indexes)
    }

    @Test
    fun preloadIndexesReturnsEmptyWhenNothingVisible() {
        assertEquals(
            emptyList(),
            railPreloadIndexes(10, emptyList(), emptyList()),
        )
    }

    @Test
    fun preloadIndexesRespectsPreloadablePredicate() {
        // 仅偶数索引可预加载。
        val indexes = railPreloadIndexes(
            itemCount = 20,
            visibleIndexes = listOf(4, 5),
            attemptedIndexes = emptyList(),
            maxPerSide = 3,
            preloadable = { it % 2 == 0 },
        )
        // 左侧偶数：2,0；右侧偶数：6,8,10。
        assertEquals(listOf(2, 0, 6, 8, 10), indexes)
    }

    @Test
    fun isRailContentLoadedTrueWhenAllVisibleAttempted() {
        assertTrue(isRailContentLoaded(listOf(3, 4, 5), listOf(4, 3, 5, 9)))
    }

    @Test
    fun isRailContentLoadedFalseWhenSomeVisibleNotAttempted() {
        assertFalse(isRailContentLoaded(listOf(3, 4, 5), listOf(3, 5)))
    }

    @Test
    fun isRailContentLoadedFalseWhenNothingVisible() {
        assertFalse(isRailContentLoaded(emptyList(), listOf(1, 2)))
    }
}
