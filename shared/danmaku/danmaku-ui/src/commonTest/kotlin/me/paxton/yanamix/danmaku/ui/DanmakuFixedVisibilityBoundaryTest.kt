package me.paxton.yanamix.danmaku.ui

import me.paxton.yanamix.danmaku.api.Danmaku
import me.paxton.yanamix.danmaku.api.DanmakuLocation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * R6：固定弹幕（TOP/BOTTOM）的**寿命/可见门限统一为半开区间** `[entry, entry+dwell)`。
 *
 * 本步把固定弹幕的回收端点由历史的严格 `> dwell` 改为 `>= dwell`（恰 dwell 即回收），与 [TrackAllocator]
 * 的 `entry >= tail` 可复用判据一致：恰 end 回收后，轨道与密度名额同帧即可被新条使用。绘制侧同样以
 * `[entry, entry+dwell)` 判定（见 [DanmakuHostState.isFixedDanmakuVisible]，其边界由
 * `DanmakuFixedVisibilityHelperTest` 覆盖），使「已发射但尚未到 entry」的固定弹幕（[DanmakuHostState] 的
 * EMIT_LOOK_AHEAD_MS 前视把它们提前 50ms 投入可见集合）不提前显示。**发射预订集合本步不变**；滚动弹幕仍按
 * `x + 真实宽度 < 0` 回收，不受本步影响。
 *
 * 断言只证明离线状态行为，不证明真实帧节奏、Canvas 绘制或用户观感；真实图形测试不在本轮运行范围内。
 * 本 R6 有意取代 R3 保留的历史严格 `>dwell` 比较：R3 的历史 XML 保留不改，边界断言在 R6 更新。
 */
class DanmakuFixedVisibilityBoundaryTest {

    private fun top(id: String, time: Long) = Danmaku(
        id = id, providerId = "r6", playTimeMs = time,
        color = 0xFFFFFF, text = id, location = DanmakuLocation.TOP,
    )

    private fun rolling(id: String, time: Long, text: String = id) = Danmaku(
        id = id, providerId = "r6", playTimeMs = time,
        color = 0xFFFFFF, text = text, location = DanmakuLocation.ROLLING,
    )

    private fun state(): DanmakuHostState = DanmakuHostState(DanmakuMotionMode.BOTH).apply {
        setWidthMeasurer { 120f }
        setHostSize(1920f, 1080f, 1f)
    }

    private fun DanmakuHostState.at(ms: Long) = tick(1_000_000_000L + ms * 1_000_000L)

    private fun DanmakuHostState.ids(): List<String> = visibleDanmaku.map { it.danmaku.id }

    @Test
    fun fixedItem_isRecycledExactlyAtDwell_halfOpen() {
        val s = state()
        s.setPaused(false)
        s.repopulate(listOf(top("a", 1000L)), 0L)
        s.at(0) // 锚定帧
        s.at(990) // pos=990：前视窗口末端 1040 ≥ entry 1000 → 发射 a（entry=1000，dwell@speed1=5000）
        assertEquals(listOf("a"), s.ids())

        s.at(5999) // pos=5999：elapsed=4999 < dwell → 半开可见区间内，仍保留
        assertEquals(listOf("a"), s.ids(), "dwell 之前固定弹幕仍在可见区间")

        s.at(6000) // pos=6000：elapsed 恰 5000 → 半开区间端点，回收（取代历史严格 >dwell）
        assertTrue(s.visibleDanmaku.isEmpty(), "恰 dwell 应回收（半开区间 [entry, entry+dwell)）")
    }

    @Test
    fun lookAheadStillEmitsFixedItemAheadOfEntry() {
        // 发射预订集合本步不变：固定弹幕仍可被 EMIT_LOOK_AHEAD_MS 前视提前投入可见集合（尚未到 entry）。
        val s = state()
        s.setPaused(false)
        s.repopulate(listOf(top("a", 1000L)), 0L)
        s.at(0)
        s.at(990) // pos=990 < entry 1000，但前视窗口末端 1040 ≥ entry → 已发射
        assertEquals(listOf("a"), s.ids(), "前视仍提前发射固定弹幕")
        assertEquals(1000L, s.visibleDanmaku.single().entryTimeMs)
    }

    @Test
    fun rollingExpiryRemainsStrictWidthBoundary() {
        // 滚动弹幕末端仍按真实宽度 `x + measuredWidth < 0` 回收，未被本步的半开区间改动波及。
        val s = state()
        s.setPaused(false)
        s.repopulate(listOf(rolling("r", 5000L, "abcdefghij")), 0L) // 宽 10×12=120
        s.at(0)
        s.at(7000) // 已发射
        assertEquals(1, s.visibleDanmaku.size)
        val entry = s.visibleDanmaku.single().entryTimeMs
        // pxPerSec=240、width=120 → x+width==0 于 elapsed=(1920+120)/240×1000=8500；恰边界不回收（严格 <0）。
        s.at(entry + 8500L)
        assertEquals(1, s.visibleDanmaku.size, "x+width==0 恰边界仍不回收（严格 <0）")
        s.at(entry + 8501L)
        assertTrue(s.visibleDanmaku.isEmpty(), "越过 1ms 后整条离屏 → 回收")
    }
}
