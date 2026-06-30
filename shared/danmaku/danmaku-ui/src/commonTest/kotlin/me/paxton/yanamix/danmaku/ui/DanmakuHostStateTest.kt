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
            danmaku(id = "c", playTimeMs = 5000L),
        )
        state.repopulate(list, currentPositionMs = 990L)

        val t0 = 1_000_000_000L
        state.tick(t0) // pos = 990
        state.tick(t0 + 40_000_000L) // pos = 1030 → a(1000) and b(1020) emitted, c(5000) not yet

        assertEquals(2, state.visibleDanmaku.size)
        assertEquals("a", state.visibleDanmaku[0].danmaku.id)
        assertEquals("b", state.visibleDanmaku[1].danmaku.id)
    }

    @Test
    fun rolling_danmaku_entersOnDifferentTracks() {
        // 两条相近时间的滚动弹幕应分到不同轨道（不重叠堆叠）。
        val state = createState()
        state.setPaused(false)
        val list = listOf(
            danmaku(id = "a", playTimeMs = 1000L, text = "aaaaaaaa"),
            danmaku(id = "b", playTimeMs = 1010L, text = "bbbbbbbb"),
        )
        state.repopulate(list, currentPositionMs = 990L)
        val t0 = 1_000_000_000L
        state.tick(t0)
        state.tick(t0 + 30_000_000L) // pos = 1020
        assertEquals(2, state.visibleDanmaku.size)
        val tracks = state.visibleDanmaku.map { it.track }.toSet()
        assertEquals(2, tracks.size, "two near-simultaneous rolling danmaku must use different tracks")
    }

    @Test
    fun rolling_entryTime_followsPlayTime_notEmitMoment() {
        // 入场时间应等于 playTime（+offset=0），而非「发射当下的位置」，确保按时间均匀进场。
        val state = createState()
        state.setPaused(false)
        val list = listOf(danmaku(id = "a", playTimeMs = 1000L))
        state.repopulate(list, currentPositionMs = 990L)
        val t0 = 1_000_000_000L
        state.tick(t0)
        state.tick(t0 + 30_000_000L) // pos = 1020, but entry should be pinned at 1000
        assertEquals(1, state.visibleDanmaku.size)
        assertEquals(1000L, state.visibleDanmaku[0].entryTimeMs)
    }

    @Test
    fun offset_shiftsEntryTime() {
        // 正偏移把弹幕推后出现：playTime=1000 + offset=2000 → 有效入场 3000。
        val state = createState()
        state.updateConfig(DanmakuConfig(globalOffsetMs = 2000L))
        state.setPaused(false)
        val list = listOf(danmaku(id = "a", playTimeMs = 1000L))
        state.repopulate(list, currentPositionMs = 2990L)
        val t0 = 1_000_000_000L
        state.tick(t0) // pos = 2990
        state.tick(t0 + 30_000_000L) // pos = 3020 → effective entry 3000 reached
        assertEquals(1, state.visibleDanmaku.size)
        assertEquals(3000L, state.visibleDanmaku[0].entryTimeMs)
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
        state.tick(t0 + 60_000_000L) // pos = 1050, all 10 in window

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
        state.tick(t0 + 30_000_000L) // pos=1020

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
        state.tick(t0 + 30_000_000L)
        assertEquals(2, state.visibleDanmaku.size)

        state.updateConfig(DanmakuConfig(allowTop = false))
        assertEquals(1, state.visibleDanmaku.size)
        assertEquals("roll1", state.visibleDanmaku[0].danmaku.id)
    }
}
