package me.paxton.yanamix.danmaku.ui

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * R6：固定弹幕**可见区间 helper** 的边界契约。
 *
 * [DanmakuHostState.isFixedDanmakuVisible] / [DanmakuHostState.isFixedDanmakuExpired] 不是仅供测试的假逻辑：
 * 它们是生产路径实际调用的判据——[DanmakuHost] 的绘制入口用前者决定「尚未到 entry 不画」，[DanmakuHostState]
 * 的 [DanmakuHostState.tick] 过期回收用后者。半开区间 `[entry, entry+dwell)` 的端点由二者共享。
 *
 * 本文件验证 entry 前 / 恰 entry / 临近 end / 恰 end 四个边界。说明：该 helper 在 R6 同一步引入，故本文件随
 * 生产改动一起进入绿态（其红线无法构造——引用未引入的函数只会编译失败，编译红不作为行为红）；行为层的
 * 半开边界红绿由 `DanmakuFixedVisibilityBoundaryTest` 与更新后的既有用例承担。
 */
class DanmakuFixedVisibilityHelperTest {

    private fun state(): DanmakuHostState = DanmakuHostState(DanmakuMotionMode.BOTH).apply {
        setWidthMeasurer { 120f }
        setHostSize(1920f, 1080f, 1f)
    }

    @Test
    fun fixedVisibilityBoundary_isHalfOpen_entryToEntryPlusDwell() {
        val s = state() // speed 1 → dwell = 5000
        val entry = 1000L

        // entry 前：不在可见区间、也未过期（只是「尚未到入场点」）。
        assertFalse(s.isFixedDanmakuVisible(entry, 999.999), "entry 前不可绘制")
        assertFalse(s.isFixedDanmakuExpired(entry, 999.999), "entry 前尚未过期")

        // 恰 entry：进入可见区间。
        assertTrue(s.isFixedDanmakuVisible(entry, 1000.0), "恰 entry 进入可见区间")
        assertFalse(s.isFixedDanmakuExpired(entry, 1000.0), "恰 entry 未过期")

        // 临近 end（dwell 前 0.001ms）：仍在可见区间。
        assertTrue(s.isFixedDanmakuVisible(entry, 5999.999), "dwell 前 0.001ms 仍可见")
        assertFalse(s.isFixedDanmakuExpired(entry, 5999.999), "dwell 前 0.001ms 未过期")

        // 恰 end：半开端点 → 不可绘制且已过期。
        assertFalse(s.isFixedDanmakuVisible(entry, 6000.0), "恰 dwell 离开可见区间（半开端点）")
        assertTrue(s.isFixedDanmakuExpired(entry, 6000.0), "恰 dwell 即过期")

        // 越过 end。
        assertFalse(s.isFixedDanmakuVisible(entry, 6000.001))
        assertTrue(s.isFixedDanmakuExpired(entry, 6000.001))
    }

    @Test
    fun fixedVisibilityBoundary_endpointFollowsSpeedScaledDwell() {
        // dwell = FIXED_DURATION_MS / speed：减速后端点外推，两 helper 用同一口径判定。
        val s = state()
        s.updateConfig(s.config.copy(speed = 0.5f)) // dwell = 10000
        val entry = 0L
        assertTrue(s.isFixedDanmakuVisible(entry, 9999.999))
        assertFalse(s.isFixedDanmakuExpired(entry, 9999.999))
        assertFalse(s.isFixedDanmakuVisible(entry, 10000.0))
        assertTrue(s.isFixedDanmakuExpired(entry, 10000.0))
    }
}
