package me.paxton.yanamix.danmaku.ui

import me.paxton.yanamix.danmaku.api.Danmaku
import me.paxton.yanamix.danmaku.api.DanmakuConfig
import me.paxton.yanamix.danmaku.api.DanmakuLocation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DanmakuHostStateTest {

    private fun createState(): DanmakuHostState {
        val state = DanmakuHostState()
        // 注入确定性宽度测量器（每字符 12px @ BASE_FONT_SIZE），让几何/过期可断言。
        state.setWidthMeasurer { text -> text.length * 12f }
        state.setHostSize(1920f, 1080f)
        return state
    }

    private fun danmaku(
        id: String = "d1",
        playTimeMs: Long = 1000L,
        text: String = "hello",
        location: DanmakuLocation = DanmakuLocation.ROLLING,
    ) = Danmaku(
        id = id,
        providerId = "test",
        playTimeMs = playTimeMs,
        color = 0xFFFFFF,
        text = text,
        location = location,
    )

    @Test
    fun tick_advances_estimatedPosition() {
        val state = createState()
        state.setPaused(false)

        val startNanos = 1_000_000_000L
        state.tick(startNanos)
        assertEquals(0L, state.estimatedPositionMs)

        val laterNanos = startNanos + 500_000_000L // +500ms
        state.tick(laterNanos)
        assertEquals(500L, state.estimatedPositionMs)
    }

    @Test
    fun tick_does_nothing_when_paused() {
        val state = createState()
        state.tick(1_000_000_000L)
        assertEquals(0L, state.estimatedPositionMs)

        state.tick(2_000_000_000L)
        assertEquals(0L, state.estimatedPositionMs)
    }

    @Test
    fun setPaused_freezes_position() {
        val state = createState()
        state.setPaused(false)

        val t0 = 1_000_000_000L
        state.tick(t0)
        state.tick(t0 + 300_000_000L)
        assertEquals(300L, state.estimatedPositionMs)

        state.setPaused(true)
        state.tick(t0 + 1_000_000_000L)
        assertEquals(300L, state.estimatedPositionMs)
    }

    @Test
    fun setPaused_resume_continues_from_frozen_position() {
        val state = createState()
        state.setPaused(false)

        val t0 = 1_000_000_000L
        state.tick(t0)
        state.tick(t0 + 200_000_000L)
        state.setPaused(true)

        state.setPaused(false)
        val resumeT = t0 + 5_000_000_000L
        state.tick(resumeT)
        assertEquals(200L, state.estimatedPositionMs)

        state.tick(resumeT + 100_000_000L)
        assertEquals(300L, state.estimatedPositionMs)
    }

    @Test
    fun setAnchor_updates_position_immediately() {
        val state = createState()
        state.setAnchor(positionMs = 5000L, wallNanos = 10_000_000_000L, speed = 1.0f)
        assertEquals(5000L, state.estimatedPositionMs)
    }

    @Test
    fun updateSpeed_affects_subsequent_ticks() {
        val state = createState()
        state.setPaused(false)

        val t0 = 1_000_000_000L
        state.tick(t0)
        state.tick(t0 + 100_000_000L)
        assertEquals(100L, state.estimatedPositionMs)

        state.updateSpeed(2.0f)
        state.tick(t0 + 200_000_000L)
        assertEquals(100L, state.estimatedPositionMs)

        state.tick(t0 + 400_000_000L)
        assertEquals(500L, state.estimatedPositionMs)
    }

    @Test
    fun repopulate_resets_visible_and_index() {
        val state = createState()
        state.setPaused(false)

        val list = listOf(
            danmaku(id = "a", playTimeMs = 500L),
            danmaku(id = "b", playTimeMs = 1000L),
            danmaku(id = "c", playTimeMs = 2000L),
        )
        state.repopulate(list, currentPositionMs = 1000L)
        assertEquals(1000L, state.estimatedPositionMs)
        assertTrue(state.visibleDanmaku.isEmpty())
    }

    @Test
    fun repopulate_then_tick_emits_danmaku_in_window() {
        val state = createState()
        state.setPaused(false)

        val list = listOf(
            danmaku(id = "a", playTimeMs = 1000L),
            danmaku(id = "b", playTimeMs = 1020L),
            danmaku(id = "c", playTimeMs = 8000L),
        )
        state.repopulate(list, currentPositionMs = 990L)

        val t0 = 1_000_000_000L
        state.tick(t0) // pos = 990
        // pos = 3000：覆盖 a/b 的错峰窗口上限（playTime+1000），但仍远低于 c 的下限（8000-1000）。
        // 错峰后 a/b 发射顺序可能互换（按有效入场时间排序），故只断言集合而非顺序。
        state.tick(t0 + 2_010_000_000L)

        assertEquals(2, state.visibleDanmaku.size)
        val ids = state.visibleDanmaku.map { it.danmaku.id }.toSet()
        assertEquals(setOf("a", "b"), ids)
    }

    @Test
    fun rolling_danmaku_entersOnDifferentTracks() {
        // 两条相近时间的滚动弹幕应分到不同轨道（不重叠堆叠）。用相同 playTime + 内容仅差异使错峰不同，
        // 并 tick 到远超错峰窗口（playTime+1s）确保两条都已发射。
        val state = createState()
        state.setPaused(false)
        val list = listOf(
            danmaku(id = "a", playTimeMs = 5000L, text = "aaaaaaaa"),
            danmaku(id = "b", playTimeMs = 5000L, text = "bbbbbbbb"),
        )
        state.repopulate(list, currentPositionMs = 3990L)
        val t0 = 1_000_000_000L
        state.tick(t0)
        state.tick(t0 + 3_000_000_000L) // pos 远超 playTime+错峰上限，两条都入场
        assertEquals(2, state.visibleDanmaku.size)
        val tracks = state.visibleDanmaku.map { it.track }.toSet()
        assertEquals(2, tracks.size, "two rolling danmaku must use different tracks")
    }

    @Test
    fun rolling_entryTime_followsPlayTime_notEmitMoment() {
        // 入场时间应以 playTime（+offset=0）为基准（而非「发射当下的位置」），确保按时间均匀进场。
        // ROLLING 叠加确定性错峰偏移 [-1000,1000)（打散齐头并排），故入场时间落在 [playTime-1000, playTime+1000)。
        val state = createState()
        state.setPaused(false)
        val list = listOf(danmaku(id = "a", playTimeMs = 5000L))
        state.repopulate(list, currentPositionMs = 3990L)
        val t0 = 1_000_000_000L
        state.tick(t0)
        state.tick(t0 + 3_000_000_000L) // pos 远超 playTime+错峰上限，确保已入场
        assertEquals(1, state.visibleDanmaku.size)
        val entry = state.visibleDanmaku[0].entryTimeMs
        assertTrue(entry in 4000L until 6000L, "entryTime $entry 应在 [4000,6000) 内（playTime ± 错峰偏移）")
    }

    @Test
    fun offset_shiftsEntryTime() {
        // 正偏移把弹幕推后出现：playTime=5000 + offset=2000 → 有效入场基准 7000，叠加错峰 [-1000,1000)。
        val state = createState()
        state.updateConfig(DanmakuConfig(globalOffsetMs = 2000L))
        state.setPaused(false)
        val list = listOf(danmaku(id = "a", playTimeMs = 5000L))
        state.repopulate(list, currentPositionMs = 5990L)
        val t0 = 1_000_000_000L
        state.tick(t0)
        state.tick(t0 + 3_000_000_000L) // pos 覆盖 7000 + 错峰上限
        assertEquals(1, state.visibleDanmaku.size)
        val entry = state.visibleDanmaku[0].entryTimeMs
        assertTrue(entry in 6000L until 8000L, "entryTime $entry 应在 [6000,8000) 内（playTime+offset ± 错峰偏移）")
    }

    @Test
    fun rolling_sameTimestampBatch_isStaggered_notHeadAligned() {
        // 一批同 playTimeMs 的滚动弹幕入场时间不应全相同（否则 elapsed 相同→x 相同→齐头并排）。
        // 确定性错峰给不同内容分散偏移，故它们的 entryTime 应出现多于一个不同值。
        val state = createState()
        state.setPaused(false)
        val list = (0 until 8).map { i ->
            danmaku(id = "d$i", playTimeMs = 5000L, text = "danmaku-content-$i")
        }
        state.repopulate(list, currentPositionMs = 3990L)
        val t0 = 1_000_000_000L
        state.tick(t0)
        state.tick(t0 + 3_000_000_000L) // 全部入场
        val entries = state.visibleDanmaku.map { it.entryTimeMs }.toSet()
        assertTrue(entries.size > 1, "同刻批次入场时间应被错峰打散，实际只有 ${entries.size} 个不同值")
        // 每条仍在 [playTime-1000, playTime+1000) 内。
        assertTrue(state.visibleDanmaku.all { it.entryTimeMs in 4000L until 6000L })
    }

    @Test
    fun fixed_expiry_removes_after_dwell() {
        val state = createState()
        state.updateConfig(DanmakuConfig(speed = 1.0f))
        state.setPaused(false)

        val list = listOf(
            danmaku(id = "a", playTimeMs = 100L, location = DanmakuLocation.TOP),
        )
        state.repopulate(list, currentPositionMs = 50L)

        val t0 = 1_000_000_000L
        state.tick(t0) // pos = 50
        state.tick(t0 + 100_000_000L) // pos = 150, emits "a"
        assertEquals(1, state.visibleDanmaku.size)

        // FIXED_DURATION_MS = 5000, dwell @ speed 1.0 = 5000ms; entry 150 → expires at 5150.
        state.tick(t0 + 5200_000_000L) // pos = 5250 > 5150
        assertEquals(0, state.visibleDanmaku.size)
    }

    @Test
    fun density_limit_caps_visible_count() {
        val state = createState()
        state.updateConfig(DanmakuConfig(densityLimit = 2))
        state.setPaused(false)

        val list = (1..10).map { i -> danmaku(id = "d$i", playTimeMs = 1000L + i) }
        state.repopulate(list, currentPositionMs = 990L)

        val t0 = 1_000_000_000L
        state.tick(t0)
        state.tick(t0 + 2_010_000_000L) // pos≈3000，覆盖错峰窗口，全部落入发射窗口后由密度上限截到 2

        assertTrue(state.visibleDanmaku.size <= 2)
    }

    @Test
    fun location_filter_respects_config() {
        val state = createState()
        state.updateConfig(DanmakuConfig(allowTop = false))
        state.setPaused(false)

        val list = listOf(
            danmaku(id = "top1", playTimeMs = 1000L, location = DanmakuLocation.TOP),
            danmaku(id = "roll1", playTimeMs = 1000L, location = DanmakuLocation.ROLLING),
        )
        state.repopulate(list, currentPositionMs = 990L)

        val t0 = 1_000_000_000L
        state.tick(t0)
        state.tick(t0 + 2_010_000_000L) // pos≈3000，覆盖 ROLLING 错峰窗口，确保 roll1 已入场

        assertEquals(1, state.visibleDanmaku.size)
        assertEquals("roll1", state.visibleDanmaku[0].danmaku.id)
    }

    @Test
    fun updateConfig_relayoutsVisible_whenTypeDisabled() {
        // 即时关闭顶部弹幕：已显示的顶部弹幕应被重排移除（item 7 即时生效 + 重排）。
        val state = createState()
        state.setPaused(false)
        val list = listOf(
            danmaku(id = "top1", playTimeMs = 1000L, location = DanmakuLocation.TOP),
            danmaku(id = "roll1", playTimeMs = 1000L, location = DanmakuLocation.ROLLING),
        )
        state.repopulate(list, currentPositionMs = 990L)
        val t0 = 1_000_000_000L
        state.tick(t0)
        state.tick(t0 + 2_010_000_000L) // pos≈3000，覆盖 ROLLING 错峰窗口，两条都入场
        assertEquals(2, state.visibleDanmaku.size)

        state.updateConfig(DanmakuConfig(allowTop = false))
        assertEquals(1, state.visibleDanmaku.size)
        assertEquals("roll1", state.visibleDanmaku[0].danmaku.id)
    }
}
