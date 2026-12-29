package me.paxton.yanamix.danmaku.ui

import me.paxton.yanamix.danmaku.api.Danmaku
import me.paxton.yanamix.danmaku.api.DanmakuLocation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * R9（过期扫描热路径）：[DanmakuHostState.collectExpiredDanmaku] 的**实现代价**契约。
 *
 * - 无过期项时返回 null（`expireOldDanmaku` 据此直接返回）：稳定帧不建集合、不做列表写；
 * - 返回值必须是 `Set`：`SnapshotStateList.removeAll(Collection)` 的批量删除对**实参**逐项 `contains`，
 *   `List` 会让成员查询退化为 O(过期数)、整轮 O(可见数 × 过期数)，`Set` 才是 O(1)；
 * - 成员判定按**身份**（[ActiveDanmaku] 无 equals/hashCode）：字段完全相同的两条仍各自被收集，不合并。
 *
 * 本文件只断言这些结构/结果性质，**不测帧耗时**，因此不声称顿挫改善。过期判据本身与回收结果/顺序/通知数
 * 由既有的 DanmakuHostStateBatchExpiryTest 与 DanmakuHostStateTest 守护（未改）。
 *
 * `collectExpiredDanmaku` 由 R9 引入，故在引入前的基线上本文件只能编译失败（编译红不计行为红）；本步是纯
 * 内部代价收敛，结果与改前逐一相同，没有可造的行为红。
 */
class DanmakuExpiryHotPathTest {

    private fun top(id: String) = Danmaku(
        id = id, providerId = "r9", playTimeMs = 0L,
        color = 0xFFFFFF, text = id, location = DanmakuLocation.TOP,
    )

    private fun active(danmaku: Danmaku, track: Int = 0, entryTimeMs: Long = 0L) =
        ActiveDanmaku(danmaku = danmaku, track = track, entryTimeMs = entryTimeMs)

    private fun state(): DanmakuHostState = DanmakuHostState(DanmakuMotionMode.BOTH).apply {
        setWidthMeasurer { text -> text.length * 12f }
        setHostSize(1920f, 1080f, 1f)
    }

    @Test
    fun noExpiredItem_returnsNull_andEmptyVisibleListAlsoReturnsNull() {
        val state = state()
        assertNull(state.collectExpiredDanmaku(0.0), "空可见集合不建集合")

        state.visibleDanmaku.add(active(top("a"), entryTimeMs = 5_000L))
        assertNull(state.collectExpiredDanmaku(6_000.0), "无过期项时不应建立待移除集合")
    }

    @Test
    fun expiredCollection_isASet_soBatchRemovalMembershipIsConstantTime() {
        val state = state()
        state.visibleDanmaku.add(active(top("a"), entryTimeMs = 0L))
        val expired = state.collectExpiredDanmaku(6_000.0)
        assertTrue(expired != null && expired is Set<*>, "批量删除的实参必须是 Set，否则成员查询退化为 O(过期数)")
        assertEquals(1, expired.size)
    }

    @Test
    fun expiredCollection_isIdentityBased_fieldIdenticalItemsAreNotCollapsed() {
        val state = state()
        val danmaku = top("same")
        // 字段完全相同的两条（同一 Danmaku、同轨、同入场时间）：按身份应是两个成员。
        val first = active(danmaku)
        val second = active(danmaku)
        state.visibleDanmaku.add(first)
        state.visibleDanmaku.add(second)

        val expired = state.collectExpiredDanmaku(6_000.0)
        assertEquals(2, expired?.size, "身份语义下两条字段相同的条目都应被收集")
        assertTrue(expired!!.contains(first) && expired.contains(second))
    }

    @Test
    fun partiallyExpired_collectsExactlyTheExpiredIdentities() {
        val state = state()
        val expiredItem = active(top("old"), entryTimeMs = 0L)
        val survivor = active(top("fresh"), entryTimeMs = 5_000L)
        state.visibleDanmaku.add(expiredItem)
        state.visibleDanmaku.add(survivor)

        // dwell = 5000：pos 6000 时 entryTime 0 已过端点（半开），entryTime 5000 未过。
        val expired = state.collectExpiredDanmaku(6_000.0)
        assertEquals(1, expired?.size)
        assertTrue(expired!!.contains(expiredItem))
        assertTrue(!expired.contains(survivor), "未过寿命端点的条目不应出现在待移除集合里")
    }
}
