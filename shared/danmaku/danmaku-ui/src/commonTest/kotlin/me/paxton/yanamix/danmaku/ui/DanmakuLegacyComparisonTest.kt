package me.paxton.yanamix.danmaku.ui

import me.paxton.yanamix.danmaku.api.Danmaku
import me.paxton.yanamix.danmaku.api.DanmakuLocation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 当前 production `DanmakuHostState` 的 **legacy 模式**（preciseClock=false：BASELINE/PREFLIGHT）与
 * `b4faf669` 参考实现 [LegacyDanmakuHostStateB4] 的行为对照：在相同弹幕数据与多帧/暂停/改速/位置样本/
 * notice 事件序列下，断言整数时钟位置、可见 ID、轨道、入场时间逐条一致（预检模式额外不改变显示语义，
 * 只减少被拒条目测宽）。
 *
 * 边界：只证明**状态/算法层**在 legacy 模式与修复前旧实现等价；**不**证明真实 Canvas/GPU 呈现、真实帧节奏、
 * 真实事件顺序或用户同场景观感（那些需用户运行应用，见 work manual-validation.md）。本对照也**不**能声称
 * 复现真实 jank 或帧预算，只用于确认「模式开关忠实地还原了两套算法口径」。
 *
 * 等价范围边界：legacy 模式下 production 内部以 `motionPosMs: Double`（= 整毫秒 `legacyPositionMs.toDouble()`）
 * 参与几何，`rollingTravelPx` 的 legacy 分支再 `.toLong()` 还原——对整数毫秒值 Double 精确表示可逆，故
 * **在本 fixture / 实际媒体时间范围内**与原 `Long` 口径逐位相同。这**不等于**对 `Long` 全域都同构：整数毫秒
 * 一旦超过 2^53 便超出 Double 精确整数范围，但真实媒体时长远不至此，本对照不据此扩大声明、也不为此改数值算法。
 */
class DanmakuLegacyComparisonTest {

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

    private data class VisibleRow(val id: String, val track: Int, val entryTimeMs: Long)

    private data class HostSnapshot(
        val estimated: Long,
        val current: Long,
        val notice: String?,
        val noticeEntry: Long,
        val visible: List<VisibleRow>,
        val measurements: Int,
    ) {
        /**
         * 快照的**显示语义**（时钟位置 / 可见 id·轨道·入场时间 / notice 文本与入场时间）。
         *
         * 测宽次数**不在**其中：R7 起 production 按真实寿命（滚动实测宽 / 固定 dwell）判定「已过去的历史候选」
         * 是否仍在途，因此会测量某些 `b4` 用固定「两倍屏宽」回看窗口直接丢弃、从不测量的过去候选。该分歧由
         * [assertMeasurementDivergenceMatchesFixture] 单独显式断言，不混进显示语义的逐字段对照。
         */
        fun semantics(): List<Any?> = listOf(estimated, current, notice, noticeEntry, visible)
    }

    /**
     * 逐快照对照显示语义（不含测宽次数）。R7 之后测宽口径本身与 b4 有意分歧，见 [HostSnapshot.semantics] 与
     * [assertMeasurementDivergenceMatchesFixture]。
     */
    private fun assertDisplaySemanticsMatch(legacy: List<HostSnapshot>, production: List<HostSnapshot>) {
        assertEquals(legacy.size, production.size)
        for (index in legacy.indices) {
            assertEquals(
                legacy[index].semantics(),
                production[index].semantics(),
                "snapshot[$index] production 应与 b4 旧实现逐字段一致（时钟位置/可见集合/轨道/入场时间/notice）",
            )
        }
    }

    /**
     * R7 之后的**测宽次数分歧**，按 fixture 精确计数（不用放宽的上界）。
     *
     * 本场景的分歧量为 1 条：最后一张快照（pos 63000）里 `r3`（playTime 9000，滚动）早已按真实宽度整条离屏，
     * production 会在排除它之前测宽一次；b4 仍按固定窗口（`pos − 24000`）在测宽**之前**丢弃它，故不会测。
     * 其余条目两边测宽口径一致（含 notice 文本的一次测量）。数量若有变化必须显式复核并说明原因。
     */
    private fun assertMeasurementDivergenceMatchesFixture(legacy: List<HostSnapshot>, production: List<HostSnapshot>) {
        assertEquals(
            legacy.last().measurements + 1,
            production.last().measurements,
            "本 fixture 相对 b4 的测宽分歧量应为 1 条（最后一张快照里被判过期的过去滚动候选 r3）",
        )
    }

    /** 把两套实现（production legacy 模式 / b4 fixture）收敛到同一调用面，供同一事件序列驱动。 */
    private interface HostProbe {
        fun setHostSize(width: Float, height: Float, density: Float)
        fun setWidthMeasurer(width: Float)
        fun repopulate(list: List<Danmaku>, currentPositionMs: Long)
        fun setPaused(paused: Boolean)
        fun setAnchor(positionMs: Long, wallNanos: Long, speed: Float)
        fun tick(frameTimeNanos: Long)
        fun updateSpeed(rate: Float)
        fun syncPosition(positionMs: Long, speed: Float)
        fun showNotice(text: String)
        fun snapshot(): HostSnapshot
    }

    private class ProductionProbe(mode: DanmakuMotionMode) : HostProbe {
        private val state = DanmakuHostState(mode)
        private var measurements = 0
        override fun setHostSize(width: Float, height: Float, density: Float) =
            state.setHostSize(width, height, density)
        override fun setWidthMeasurer(width: Float) {
            state.setWidthMeasurer { measurements++; width }
        }
        override fun repopulate(list: List<Danmaku>, currentPositionMs: Long) =
            state.repopulate(list, currentPositionMs)
        override fun setPaused(paused: Boolean) = state.setPaused(paused)
        override fun setAnchor(positionMs: Long, wallNanos: Long, speed: Float) =
            state.setAnchor(positionMs, wallNanos, speed)
        override fun tick(frameTimeNanos: Long) = state.tick(frameTimeNanos)
        override fun updateSpeed(rate: Float) = state.updateSpeed(rate)
        override fun syncPosition(positionMs: Long, speed: Float) = state.syncPosition(positionMs, speed)
        override fun showNotice(text: String) = state.showNotice(text)
        override fun snapshot(): HostSnapshot = HostSnapshot(
            estimated = state.estimatedPositionMs,
            current = state.currentPositionMs,
            notice = state.notice,
            noticeEntry = state.noticeEntryTimeMs,
            visible = state.visibleDanmaku.map { VisibleRow(it.danmaku.id, it.track, it.entryTimeMs) },
            measurements = measurements,
        )
    }

    private class LegacyProbe : HostProbe {
        private val state = LegacyDanmakuHostStateB4()
        private var measurements = 0
        override fun setHostSize(width: Float, height: Float, density: Float) =
            state.setHostSize(width, height, density)
        override fun setWidthMeasurer(width: Float) {
            state.setWidthMeasurer { measurements++; width }
        }
        override fun repopulate(list: List<Danmaku>, currentPositionMs: Long) =
            state.repopulate(list, currentPositionMs)
        override fun setPaused(paused: Boolean) = state.setPaused(paused)
        override fun setAnchor(positionMs: Long, wallNanos: Long, speed: Float) =
            state.setAnchor(positionMs, wallNanos, speed)
        override fun tick(frameTimeNanos: Long) = state.tick(frameTimeNanos)
        override fun updateSpeed(rate: Float) = state.updateSpeed(rate)
        override fun syncPosition(positionMs: Long, speed: Float) = state.syncPosition(positionMs, speed)
        override fun showNotice(text: String) = state.showNotice(text)
        override fun snapshot(): HostSnapshot = HostSnapshot(
            estimated = state.estimatedPositionMs,
            current = state.currentPositionMs,
            notice = state.notice,
            noticeEntry = state.noticeEntryTimeMs,
            visible = state.visibleDanmaku.map { VisibleRow(it.danmaku.id, it.track, it.entryTimeMs) },
            measurements = measurements,
        )
    }

    private fun scenarioDanmaku(): List<Danmaku> = listOf(
        danmaku("r1", 5000L, "rolling-one", DanmakuLocation.ROLLING),
        danmaku("r2", 5100L, "rolling-two", DanmakuLocation.ROLLING),
        danmaku("t1", 5200L, "top-one", DanmakuLocation.TOP),
        danmaku("b1", 5300L, "bottom-one", DanmakuLocation.BOTTOM),
        danmaku("r3", 9000L, "rolling-three", DanmakuLocation.ROLLING),
        danmaku("t2", 30000L, "top-two", DanmakuLocation.TOP),
    )

    /**
     * 在 [probe] 上执行同一事件序列，逐阶段快照：多帧（含非整毫秒帧，暴露整毫秒量化）、暂停冻结、
     * 冻结期位置样本、恢复、改速重锚、notice 入场、远端回收。
     */
    private fun runScenario(probe: HostProbe): List<HostSnapshot> {
        val snaps = ArrayList<HostSnapshot>()
        probe.setHostSize(1920f, 1080f, 1f)
        probe.setWidthMeasurer(120f)
        probe.repopulate(scenarioDanmaku(), currentPositionMs = 3990L)
        probe.setPaused(false)
        val t0 = 1_000_000_000L
        // 多帧推进：相对 t0 的累计时刻为 ~0s / 1.0167s / 2.0333s / 3.0500s（含小数毫秒的**跨秒**推进，
        // 不是连续 16.666667ms 单帧）。这些输入有意跨秒覆盖多条 < 时间窗的发射；legacy 整毫秒取整，
        // b4 与 production-legacy 都应一致。
        probe.tick(t0); snaps += probe.snapshot()
        probe.tick(t0 + 1_016_666_667L); snaps += probe.snapshot()
        probe.tick(t0 + 2_033_333_334L); snaps += probe.snapshot()
        probe.tick(t0 + 3_050_000_001L); snaps += probe.snapshot()
        // 暂停冻结
        probe.setPaused(true)
        probe.tick(t0 + 9_000_000_000L); snaps += probe.snapshot()
        // 冻结期普通位置样本（paused 时才采用的 Long 边界）
        probe.syncPosition(positionMs = 4000L, speed = 1f); snaps += probe.snapshot()
        // 恢复：首 tick 从冻结位置重锚
        probe.setPaused(false)
        probe.tick(t0 + 10_000_000_000L); snaps += probe.snapshot()
        // 改速：在当前时钟位置重锚，首 tick 保持，其后按新倍率推进
        probe.updateSpeed(2f)
        probe.tick(t0 + 10_500_000_000L); snaps += probe.snapshot()
        probe.tick(t0 + 11_000_000_000L); snaps += probe.snapshot()
        // notice：入场时间 = 最早未来条目入场时间 − NOTICE_LEAD_MS
        probe.showNotice("已装载 6 条弹幕"); snaps += probe.snapshot()
        probe.tick(t0 + 11_500_000_000L); snaps += probe.snapshot()
        // 远端帧：普通弹幕与 notice 应整条离屏后回收
        probe.tick(t0 + 40_000_000_000L); snaps += probe.snapshot()
        return snaps
    }

    @Test
    fun baselineMode_matchesB4Legacy_onFullScenario() {
        val production = runScenario(ProductionProbe(DanmakuMotionMode.BASELINE))
        val legacy = runScenario(LegacyProbe())
        assertDisplaySemanticsMatch(legacy, production)
        assertMeasurementDivergenceMatchesFixture(legacy, production)
        // 场景确实产生了可见弹幕与 notice（避免在空序列上「刚好相等」）。
        assertTrue(legacy.any { it.visible.isNotEmpty() }, "对照场景应至少在一帧有可见弹幕")
        assertTrue(legacy.any { it.notice != null }, "对照场景应至少在一帧有 notice")
    }

    /**
     * 预检模式与 b4 的**显示语义**对照。测宽次数不再作为本条场景的保真字段：R7 之后 production 会测量某些
     * b4 用固定窗口直接丢弃的过去候选（见 [assertMeasurementDivergenceMatchesFixture]），故「预检测宽 ≤ b4」
     * 在本场景不再成立；预检减少被拒条目测宽的可验证证据在无过去候选的饱和场景里
     * （[preflightMode_saturated_reducesMeasurements_butKeepsVisibilityVsB4]）。
     */
    @Test
    fun preflightMode_matchesB4Legacy_onSemantics_preservingMeasurementsUpperBound() {
        val production = runScenario(ProductionProbe(DanmakuMotionMode.PREFLIGHT))
        val legacy = runScenario(LegacyProbe())
        assertDisplaySemanticsMatch(legacy, production)
        assertMeasurementDivergenceMatchesFixture(legacy, production)
    }

    // ---- 饱和场景：预检减少被拒条目测宽，但显示语义与 b4 一致 ----

    private fun saturated(probe: HostProbe): Pair<Int, List<VisibleRow>> {
        probe.setHostSize(1920f, 28f, 1f) // 仅 1 条轨道
        probe.setWidthMeasurer(5000f)
        probe.repopulate(
            listOf(
                danmaku("a", 2000L, "sat-a", DanmakuLocation.TOP),
                danmaku("b", 5000L, "sat-b", DanmakuLocation.TOP),
                danmaku("c", 30000L, "sat-c", DanmakuLocation.TOP),
            ),
            currentPositionMs = 0L,
        )
        probe.setPaused(false)
        probe.setAnchor(0L, 1_000_000_000L, 1f)
        probe.tick(7_900_000_000L) // pos 6900：窗口内只有 a(2000)/b(5000)，c(30000) 尚未进窗；a 入场、b 被拒
        // 用 pos 6900（而非 7000）：a(entry 2000) 的 elapsed 4999 < dwell 5000，避开 R6 改成的半开端点
        // [entry, entry+dwell)，使 production 与 b4 在**非边界**帧上逐字段对照（R6 有意在恰 dwell 处与 b4 分歧）。
        val snap = probe.snapshot()
        return snap.measurements to snap.visible
    }

    @Test
    fun preflightMode_saturated_reducesMeasurements_butKeepsVisibilityVsB4() {
        val legacy = saturated(LegacyProbe())
        val preflight = saturated(ProductionProbe(DanmakuMotionMode.PREFLIGHT))
        val baseline = saturated(ProductionProbe(DanmakuMotionMode.BASELINE))
        // 显示语义三方一致（a 占轨 0，b 被拒）。
        assertEquals(legacy.second, baseline.second, "BASELINE 可见语义应与 b4 一致")
        assertEquals(legacy.second, preflight.second, "PREFLIGHT 可见语义应与 b4 一致")
        assertEquals(listOf(VisibleRow("a", 0, 2000L)), legacy.second)
        // 测宽次数：pos 7000 时窗口内只有 a、b（c 远未进窗、循环在测它之前就 break）——b4 与 BASELINE
        // 各测 a、b，共两次（含被拒的 b）；预检模式省掉被拒条目 b 的一次测量。
        assertEquals(legacy.first, baseline.first, "BASELINE 无预检，测宽次数应与 b4 相同")
        assertTrue(
            preflight.first < legacy.first,
            "PREFLIGHT 测宽次数(${preflight.first})应少于 b4(${legacy.first})",
        )
    }
}
