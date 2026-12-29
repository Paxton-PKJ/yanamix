package me.paxton.yanamix.danmaku.ui

import me.paxton.yanamix.danmaku.api.Danmaku
import me.paxton.yanamix.danmaku.api.DanmakuConfig
import me.paxton.yanamix.danmaku.api.DanmakuLocation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * 弹幕运动模式**临时诊断开关**的离线回归：模式解析边界（默认/显式/非法不静默）、无参构造默认、
 * mode→(精确时钟, 预检) 两轴映射，以及两轴各自可被观测区分。这些只证明状态/算法层的模式选择与切换，
 * **不**证明真实 Canvas/GPU 呈现、真实事件顺序或用户同场景观感（见 work manual-validation.md）。
 */
class DanmakuMotionModeDiagnosticsTest {

    private fun danmaku(
        id: String,
        playTimeMs: Long,
        text: String = "t-$id",
        location: DanmakuLocation = DanmakuLocation.ROLLING,
    ) = Danmaku(
        id = id,
        providerId = "test",
        playTimeMs = playTimeMs,
        color = 0xFFFFFF,
        text = text,
        location = location,
    )

    // ---- 解析：默认 / 显式 / 非法不静默 ----

    @Test
    fun parse_null_defaultsToBoth() {
        // 只有 null（未设置属性）代表「未设置」，才走生产默认 both。
        assertEquals(DanmakuMotionMode.BOTH, parseDanmakuMotionMode(null))
        assertEquals(DEFAULT_DANMAKU_MOTION_MODE, DanmakuMotionMode.BOTH)
    }

    @Test
    fun parse_explicitTokens_mapToModes() {
        assertEquals(DanmakuMotionMode.BASELINE, parseDanmakuMotionMode("baseline"))
        assertEquals(DanmakuMotionMode.CLOCK, parseDanmakuMotionMode("clock"))
        assertEquals(DanmakuMotionMode.PREFLIGHT, parseDanmakuMotionMode("preflight"))
        assertEquals(DanmakuMotionMode.BOTH, parseDanmakuMotionMode("both"))
        // 大小写/首尾空白归一，仍非静默回退。
        assertEquals(DanmakuMotionMode.BASELINE, parseDanmakuMotionMode("  Baseline "))
    }

    @Test
    fun parse_invalidTokenOrBlank_throws_explicitly() {
        val error = assertFailsWith<IllegalArgumentException> { parseDanmakuMotionMode("baselnie") }
        assertTrue(error.message!!.contains("baselnie"), "错误信息应回显非法值：${error.message}")
        assertTrue(error.message!!.contains("baseline"), "错误信息应列出合法值：${error.message}")
        assertFailsWith<IllegalArgumentException> { parseDanmakuMotionMode("true") }
        assertFailsWith<IllegalArgumentException> { parseDanmakuMotionMode("0") }
        // 空/全空白是被显式设置的非法值——不是「未设置」，不静默默认 both（只有 null 代表未设置）。
        assertFailsWith<IllegalArgumentException> { parseDanmakuMotionMode("") }
        assertFailsWith<IllegalArgumentException> { parseDanmakuMotionMode("   ") }
    }

    @Test
    fun mode_flags_mapTwoAxes() {
        assertEquals(false to false, DanmakuMotionMode.BASELINE.let { it.preciseClock to it.preflight })
        assertEquals(true to false, DanmakuMotionMode.CLOCK.let { it.preciseClock to it.preflight })
        assertEquals(false to true, DanmakuMotionMode.PREFLIGHT.let { it.preciseClock to it.preflight })
        assertEquals(true to true, DanmakuMotionMode.BOTH.let { it.preciseClock to it.preflight })
    }

    @Test
    fun noArgConstructor_defaultsToBoth() {
        // 无平台属性时（commonTest 无该属性）无参构造解析为默认 BOTH：现有 64 测试/生产默认行为不变。
        assertEquals(DanmakuMotionMode.BOTH, DanmakuHostState().motionMode)
    }

    // ---- 时钟轴：精确 vs legacy 整毫秒，可被观测区分 ----

    private fun tickOnce(mode: DanmakuMotionMode): DanmakuHostState {
        val state = DanmakuHostState(mode)
        state.setPaused(false)
        state.setAnchor(0L, 1_000_000_000L, 1f)
        state.tick(1_016_666_667L) // 16.666667ms
        return state
    }

    @Test
    fun preciseModes_keepSubMillisecondClock() {
        for (mode in listOf(DanmakuMotionMode.CLOCK, DanmakuMotionMode.BOTH)) {
            val state = tickOnce(mode)
            assertEquals(16.666667, state.precisePositionMs, 0.000001, "mode=$mode 精确时钟应保留小数")
            assertEquals(16L, state.estimatedPositionMs, "mode=$mode 兼容 Long 边界向下取整")
        }
    }

    @Test
    fun legacyModes_useIntegerClock_andLeavePreciseBackingFrozen() {
        for (mode in listOf(DanmakuMotionMode.BASELINE, DanmakuMotionMode.PREFLIGHT)) {
            val state = tickOnce(mode)
            // legacy 整毫秒时钟：16.666667ms 整毫秒除以并乘倍速后取整 → 16ms（复刻 b4）。
            assertEquals(16L, state.estimatedPositionMs, "mode=$mode legacy 整毫秒时钟")
            assertEquals(16L, state.currentPositionMs)
            // 精确 backing 在本模式下冻结（从 0 起未写），证明只运行所选一份时钟，无并行第二权威。
            assertEquals(0.0, state.precisePositionMs, 0.0, "mode=$mode 精确 backing 应冻结未写")
        }
    }

    @Test
    fun threeFrames_legacyQuantizesWhilPreciseDoesNot() {
        // 三帧各自从同一锚点算「累计时间」（并非逐帧累加）：legacy 整毫秒取整 → 16/33/50；
        // 精确 → 16.666667/33.333334/50.000001。
        val precise = DanmakuHostState(DanmakuMotionMode.BOTH)
        val legacy = DanmakuHostState(DanmakuMotionMode.BASELINE)
        for (state in listOf(precise, legacy)) {
            state.setPaused(false)
            state.setAnchor(0L, 1_000_000_000L, 1f)
        }
        val base = 1_000_000_000L
        precise.tick(base + 16_666_667L)
        legacy.tick(base + 16_666_667L)
        precise.tick(base + 33_333_334L)
        legacy.tick(base + 33_333_334L)
        precise.tick(base + 50_000_001L)
        legacy.tick(base + 50_000_001L)
        assertEquals(50.000001, precise.precisePositionMs, 0.000001)
        assertEquals(50L, precise.estimatedPositionMs)
        assertEquals(50L, legacy.estimatedPositionMs)
        // 第一帧即可区分两模式（16 vs 16.666667）。
        val firstPrecise = DanmakuHostState(DanmakuMotionMode.CLOCK).also {
            it.setPaused(false); it.setAnchor(0L, 1_000_000_000L, 1f); it.tick(base + 16_666_667L)
        }
        assertEquals(16.666667, firstPrecise.precisePositionMs, 0.000001)
    }

    @Test
    fun legacyMode_pauseResumeAndSpeedChange_trackIntegerClockLikeB4() {
        // 暂停冻结、恢复重锚、改速在当前整毫秒位置重锚 —— legacy 分支沿用 b4 整毫秒口径。
        val state = DanmakuHostState(DanmakuMotionMode.BASELINE)
        state.setPaused(false)
        state.setAnchor(0L, 1_000_000_000L, 1f)
        val base = 1_000_000_000L
        state.tick(base + 16_666_667L)
        assertEquals(16L, state.estimatedPositionMs)
        state.setPaused(true)
        state.tick(base + 5_000_000_000L)
        assertEquals(16L, state.estimatedPositionMs, "暂停期间冻结")
        state.setPaused(false)
        state.tick(base + 6_000_000_000L) // 恢复重锚，首 tick 保持
        assertEquals(16L, state.estimatedPositionMs)
        state.updateSpeed(2f)
        state.tick(base + 6_500_000_000L) // 改速重锚，首 tick 保持
        assertEquals(16L, state.estimatedPositionMs)
        state.tick(base + 7_000_000_000L) // +500ms × 2 = +1000ms
        assertEquals(1016L, state.estimatedPositionMs)
    }

    @Test
    fun legacyMode_playingPositionSample_doesNotMoveIntegerClock() {
        val state = DanmakuHostState(DanmakuMotionMode.BASELINE)
        state.setPaused(false)
        state.setAnchor(0L, 1_000_000_000L, 1f)
        val base = 1_000_000_000L
        state.tick(base + 16_666_667L)
        state.syncPosition(5L, 1f)
        state.syncPosition(999L, 1f)
        assertEquals(16L, state.estimatedPositionMs, "播放中普通位置样本不覆盖时钟")
        state.tick(base + 33_333_334L)
        assertEquals(33L, state.estimatedPositionMs)
    }

    @Test
    fun legacyMode_frozenClock_adoptsLongSample() {
        val state = DanmakuHostState(DanmakuMotionMode.PREFLIGHT)
        state.syncPosition(5000L, 1f) // 冻结期（初始 paused）采用样本
        assertEquals(5000L, state.estimatedPositionMs)
        state.setPaused(false)
        state.tick(1_000_000_000L)
        state.tick(1_016_666_667L)
        assertEquals(5016L, state.estimatedPositionMs)
    }

    // ---- 预检轴：测量次数在饱和场景可被观测区分 ----

    private fun saturatedMeasurementCount(mode: DanmakuMotionMode): Pair<Int, List<String>> {
        val state = DanmakuHostState(mode)
        state.setHostSize(1920f, 28f, 1f) // 仅 1 条轨道
        var measurements = 0
        state.setWidthMeasurer { measurements++; 100f }
        state.repopulate(
            listOf(
                danmaku(id = "a", playTimeMs = 0L, text = "first", location = DanmakuLocation.TOP),
                danmaku(id = "b", playTimeMs = 0L, text = "second", location = DanmakuLocation.TOP),
            ),
            currentPositionMs = 0L,
        )
        state.setPaused(false)
        state.tick(1_000_000_000L)
        return measurements to state.visibleDanmaku.map { it.danmaku.id }
    }

    @Test
    fun preflightAxis_reducesRejectedTextMeasurement_acrossModes() {
        val baseline = saturatedMeasurementCount(DanmakuMotionMode.BASELINE)
        val clock = saturatedMeasurementCount(DanmakuMotionMode.CLOCK)
        val preflight = saturatedMeasurementCount(DanmakuMotionMode.PREFLIGHT)
        val both = saturatedMeasurementCount(DanmakuMotionMode.BOTH)
        // 无预检模式保留旧次数（a 与 b 都被测宽）；有预检模式只测 a。
        assertEquals(2, baseline.first, "BASELINE 无预检，保留 b4 旧测量次数")
        assertEquals(2, clock.first, "CLOCK 无预检，保留 b4 旧测量次数")
        assertEquals(1, preflight.first, "PREFLIGHT 减少被拒条目 b 的测宽")
        assertEquals(1, both.first, "BOTH 减少被拒条目 b 的测宽")
        // 语义保持：四模式可见集合一致（预检只省测量，不改变显示）。
        for (r in listOf(baseline, clock, preflight, both)) {
            assertEquals(listOf("a"), r.second)
        }
    }

    // ---- 密集保持性：id/轨道/入场时间在四模式下一致（整数帧，无 <1ms 边界抖动） ----

    private data class DenseRow(val id: String, val track: Int, val entryTimeMs: Long)

    private fun denseRows(mode: DanmakuMotionMode): List<DenseRow> {
        val state = DanmakuHostState(mode)
        state.setWidthMeasurer { text -> text.length * 12f }
        state.setHostSize(1920f, 1080f, 1f)
        state.updateConfig(DanmakuConfig(densityLimit = 0))
        val list = (0 until 120).map { index ->
            danmaku(
                id = "d$index",
                playTimeMs = 1000L + index * 20L,
                text = "dense-$index",
                location = if (index % 3 == 0) DanmakuLocation.TOP else DanmakuLocation.ROLLING,
            )
        }
        state.repopulate(list, currentPositionMs = 990L)
        state.setPaused(false)
        val t0 = 1_000_000_000L
        state.tick(t0)
        // 整数毫秒帧：legacy 与精确位置在本帧都恰为 3500，发射决策不因 <1ms 抖动分叉。
        state.tick(t0 + 3_500_000_000L)
        return state.visibleDanmaku.map { DenseRow(it.danmaku.id, it.track, it.entryTimeMs) }
    }

    @Test
    fun denseScenario_visibleIdTrackEntryTime_preservedAcrossAllModes() {
        val baseline = denseRows(DanmakuMotionMode.BASELINE)
        assertTrue(baseline.isNotEmpty(), "密集场景应有可见弹幕")
        for (mode in listOf(DanmakuMotionMode.CLOCK, DanmakuMotionMode.PREFLIGHT, DanmakuMotionMode.BOTH)) {
            assertEquals(baseline, denseRows(mode), "mode=$mode 的可见 id/轨道/入场时间应与 baseline 一致")
        }
    }
}
