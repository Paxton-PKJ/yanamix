package me.paxton.yanamix.danmaku.ui

import me.paxton.yanamix.danmaku.api.Danmaku
import me.paxton.yanamix.danmaku.api.DanmakuLocation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * R3：先回收过期、再发射（密度不再被上一帧已过期的条目占用）。
 *
 * [DanmakuHostState.tick] 在**本帧发射之前**先调用 [DanmakuHostState.expireOldDanmaku]，使发射的密度判定
 * 读取的是「本帧回收后」的可见集合：tick 先发射后回收时，尚未清理的 `visibleDanmaku.size` 会把已过期条目
 * 计入密度上限，使新弹幕被拒且单调游标照常前进 → 永久漏发（见 implementation-audit.md A1）。
 *
 * 本步只调整 `tick` 内「回收 → 发射」的先后；`EMIT_LOOK_AHEAD_MS` 前视与单调游标语义均**保持不变**。
 * 断言只证明离线状态行为，不证明真实帧节奏或用户观感。
 *
 * 后续 R6 把固定弹幕的寿命门限改为半开区间 `[entry, entry+dwell)`（恰 dwell 即回收），**有意取代**本文件
 * 原先断言的严格 `>dwell` 边界；对应用例已随之重命名/更新（历史 R3 的 XML 保留不改）。
 */
class DanmakuHostStateDensityExpiryOrderTest {

    private fun top(id: String, time: Long) = Danmaku(
        id = id, providerId = "r3", playTimeMs = time,
        color = 0xFFFFFF, text = id, location = DanmakuLocation.TOP,
    )

    private fun rolling(id: String, time: Long) = Danmaku(
        id = id, providerId = "r3", playTimeMs = time,
        color = 0xFFFFFF, text = id, location = DanmakuLocation.ROLLING,
    )

    private fun state(): DanmakuHostState = DanmakuHostState(DanmakuMotionMode.BOTH).apply {
        setWidthMeasurer { 120f }
        setHostSize(1920f, 1080f, 1f)
    }

    private fun DanmakuHostState.at(ms: Long) = tick(1_000_000_000L + ms * 1_000_000L)

    private fun DanmakuHostState.ids(): List<String> = visibleDanmaku.map { it.danmaku.id }

    @Test
    fun expiredFixedItem_doesNotBlockNewItem_atDensityLimit() {
        val s = state().apply { updateConfig(config.copy(densityLimit = 1)) }
        s.repopulate(listOf(top("old", 0L), top("new", 5100L)), 0L)
        s.setPaused(false)
        s.at(0) // 发射 old
        assertEquals(listOf("old"), s.ids())

        // pos=5100：old 已过期（5100>5000），new 进入窗口（≤5150）。发射前先回收 → old 不占密度名额。
        s.at(5100)
        assertEquals(listOf("new"), s.ids(), "已过期的 old 不应再占用 densityLimit 名额而使 new 漏发")
    }

    @Test
    fun expiredRollingItem_doesNotBlockNewItem_atDensityLimit() {
        val s = state().apply { updateConfig(config.copy(densityLimit = 1)) }
        // old 入场时间落在 [1000,3000)（playTime 2000 ± 错峰），在 pos=3000 发射；滚动整条离屏需 ~8500ms，
        // 故在 pos=26500 早已回收。
        s.repopulate(listOf(rolling("old", 2000L), rolling("new", 25000L)), 0L)
        s.setPaused(false)
        s.at(0) // 锚定帧：建立 wall anchor（本帧位置=复锚位置 0）
        s.at(3000) // 发射 old
        assertEquals(listOf("old"), s.ids())

        // pos=26500：old 早已整条滚出左边缘；new 已进入发射窗口。回收先行使 new 不被漏发。
        s.at(26500)
        assertEquals(listOf("new"), s.ids(), "已过期的滚动 old 不应再占用 densityLimit 名额而使 new 漏发")
    }

    @Test
    fun exactDwellBoundary_isHalfOpen_oldIsRecycledAtDwell() {
        // R6 有意取代 R3 保留的历史严格 >dwell：固定弹幕回收/可见门限统一为半开区间 [entry, entry+dwell)。
        // R3 的历史 XML 保留不改；本边界断言的语义在 R6 更新（原用例名 exactDwellBoundary_isStrict_...）。
        // later 的 entry 取 6000：其前视窗口（pos ∈ [5950,6020)）不与恰 dwell 的 5000 帧重叠，从而隔离「恰 dwell
        // 回收」这一点，不让 look-ahead + 密度上限提前消费游标（那属 R3 的单调游标语义，非本步目标）。
        val s = state().apply { updateConfig(config.copy(densityLimit = 1)) }
        s.repopulate(listOf(top("old", 0L), top("later", 6000L)), 0L)
        s.setPaused(false)
        s.at(0) // 发射 old
        assertEquals(listOf("old"), s.ids())

        // pos=4900：old 停留 4900ms < dwell(5000) → 仍在半开可见区间（later 窗口末端 4950 < 6000，未被考虑）。
        s.at(4900)
        assertEquals(listOf("old"), s.ids(), "dwell 之前固定弹幕仍在可见区间")

        // pos=5000：恰 dwell → 半开区间端点回收（历史严格 >dwell 下此刻仍保留）。later 尚未到入场点，故可见为空。
        s.at(5000)
        assertTrue(s.visibleDanmaku.isEmpty(), "恰 dwell 应回收（半开区间端点）")

        // pos=5950：later 进入前视窗口末端 6000 → 回收后轨道/密度名额立即可用。
        s.at(5950)
        assertEquals(listOf("later"), s.ids(), "恰 dwell 回收后，轨道与密度名额立即可用")
    }

    @Test
    fun lookAheadWindow_stillEmitsAheadOfEntry() {
        val s = state()
        s.repopulate(listOf(top("a", 1000L)), 0L)
        s.setPaused(false)
        s.at(0) // 窗口末端 50 < 入场 1000 → 未发射
        assertTrue(s.visibleDanmaku.isEmpty())
        s.at(950) // 窗口末端 1000 ≥ 入场 1000 → 在 EMIT_LOOK_AHEAD_MS 前视内发射
        assertEquals(listOf("a"), s.ids(), "look-ahead 前视语义保持不变")
    }

    @Test
    fun underAndDisabledDensity_doNotRejectByCount() {
        // 未满：densityLimit 大于当前数量 → 不因计数拒绝。
        val under = state().apply { updateConfig(config.copy(densityLimit = 5)) }
        under.repopulate((0 until 3).map { top("u$it", 0L) }, 0L)
        under.setPaused(false)
        under.at(0)
        assertEquals(3, under.visibleDanmaku.size, "未满密度上限不应拒绝")

        // 禁用：densityLimit = 0（默认）→ 不因计数拒绝。
        val disabled = state()
        disabled.repopulate((0 until 3).map { top("d$it", 0L) }, 0L)
        disabled.setPaused(false)
        disabled.at(0)
        assertEquals(3, disabled.visibleDanmaku.size, "densityLimit=0 不应按计数拒绝")
    }
}
