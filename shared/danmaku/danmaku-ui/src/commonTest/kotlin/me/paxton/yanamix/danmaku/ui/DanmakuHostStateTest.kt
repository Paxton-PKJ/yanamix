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
        // default is paused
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
        state.tick(t0 + 300_000_000L) // +300ms
        assertEquals(300L, state.estimatedPositionMs)

        state.setPaused(true)
        state.tick(t0 + 1_000_000_000L) // +1s, but paused
        assertEquals(300L, state.estimatedPositionMs)
    }

    @Test
    fun setPaused_resume_continues_from_frozen_position() {
        val state = createState()
        state.setPaused(false)

        val t0 = 1_000_000_000L
        state.tick(t0)
        state.tick(t0 + 200_000_000L) // position = 200ms
        state.setPaused(true)

        state.setPaused(false)
        val resumeT = t0 + 5_000_000_000L
        state.tick(resumeT) // anchor reset happens here
        assertEquals(200L, state.estimatedPositionMs)

        state.tick(resumeT + 100_000_000L) // +100ms after resume
        assertEquals(300L, state.estimatedPositionMs)
    }

    @Test
    fun setAnchor_updates_position_immediately() {
        val state = createState()
        state.setAnchor(positionMs = 5000L, wallNanos = 10_000_000_000L, speed = 1.0f)
        assertEquals(5000L, state.estimatedPositionMs)
    }

    @Test
    fun setAnchor_allows_tick_to_continue_from_anchor() {
        val state = createState()
        val wallNanos = 10_000_000_000L
        state.setAnchor(positionMs = 5000L, wallNanos = wallNanos, speed = 1.0f)
        state.setPaused(false)

        state.tick(wallNanos) // anchor reset on first tick after resume
        assertEquals(5000L, state.estimatedPositionMs)

        state.tick(wallNanos + 200_000_000L) // +200ms
        assertEquals(5200L, state.estimatedPositionMs)
    }

    @Test
    fun updateSpeed_affects_subsequent_ticks() {
        val state = createState()
        state.setPaused(false)

        val t0 = 1_000_000_000L
        state.tick(t0) // anchor reset
        state.tick(t0 + 100_000_000L) // +100ms at 1x
        assertEquals(100L, state.estimatedPositionMs)

        state.updateSpeed(2.0f)
        state.tick(t0 + 200_000_000L) // anchor reset for new speed
        assertEquals(100L, state.estimatedPositionMs) // no change on reset tick

        state.tick(t0 + 400_000_000L) // +200ms wall at 2x speed
        assertEquals(500L, state.estimatedPositionMs) // 100 + 200*2 = 500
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
        state.tick(t0) // anchor reset, position = 990
        state.tick(t0 + 30_000_000L) // +30ms → position = 1020

        // "a" at 1000ms and "b" at 1020ms should be in emission window
        assertEquals(2, state.visibleDanmaku.size)
        assertEquals("a", state.visibleDanmaku[0].danmaku.id)
        assertEquals("b", state.visibleDanmaku[1].danmaku.id)
    }

    @Test
    fun expiry_removes_danmaku_past_duration() {
        val state = createState()
        state.updateConfig(DanmakuConfig(speed = 1.0f))
        state.setPaused(false)

        val list = listOf(
            danmaku(id = "a", playTimeMs = 100L, location = DanmakuLocation.TOP),
        )
        state.repopulate(list, currentPositionMs = 50L)

        val t0 = 1_000_000_000L
        state.tick(t0) // anchor reset, pos=50
        state.tick(t0 + 100_000_000L) // pos=150, emits "a"
        assertEquals(1, state.visibleDanmaku.size)

        // FIXED_DURATION_MS = 5000, config.speed = 1.0 → duration = 5000ms
        // "a" entered at pos=150, exits at 150+5000=5150
        state.tick(t0 + 5200_000_000L) // pos = 5250 > 5150
        assertEquals(0, state.visibleDanmaku.size)
    }

    @Test
    fun density_limit_caps_visible_count() {
        val state = createState()
        state.updateConfig(DanmakuConfig(densityLimit = 2))
        state.setPaused(false)

        val list = (1..10).map { i ->
            danmaku(id = "d$i", playTimeMs = 1000L + i)
        }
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
}
