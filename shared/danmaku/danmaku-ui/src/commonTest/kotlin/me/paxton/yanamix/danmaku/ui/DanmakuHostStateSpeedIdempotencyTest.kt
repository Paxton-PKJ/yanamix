package me.paxton.yanamix.danmaku.ui

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * R1：同倍率播放速度更新幂等。
 *
 * [DanmakuHostState.updateSpeed] 在当前倍速与传入倍率相同时立即返回，**不改**运动锚点、**不**置重锚位：
 * 同一串帧里重复到达的 `SpeedChanged(rate == 当前倍速)` 不再让下一帧原地冻结。真正的倍速变化仍沿用既有
 * 锚点语义（在当前精确位置重锚，随后首个 tick 建新 wall anchor、位置保持，再按新倍率推进）。
 *
 * 这些断言只证明离线状态行为；不证明真实 `SpeedChanged` 事件到达节奏、后端事件顺序或用户观感。
 */
class DanmakuHostStateSpeedIdempotencyTest {

    private fun state(): DanmakuHostState = DanmakuHostState(DanmakuMotionMode.BOTH).apply {
        setWidthMeasurer { 120f }
        setHostSize(1920f, 1080f, 1f)
    }

    @Test
    fun repeatedSameRate_keepsAdvancingEveryFrame() {
        val state = state()
        state.setPaused(false)
        state.setAnchor(0L, 1_000_000_000L, 1f)
        val base = 1_000_000_000L
        // 连续多帧，每帧之前都重复到达一次「与当前倍速相同的 SpeedChanged」。
        for (frame in 1..5) {
            state.updateSpeed(1f) // 与当前倍速相同 → 幂等，不得冻结本帧
            state.tick(base + frame * 16_000_000L)
            assertEquals(
                (frame * 16L).toDouble(),
                state.motionPosMs,
                1e-6,
                "frame=$frame：重复同倍率更新后本帧仍应推进到 ${frame * 16}ms",
            )
        }
    }

    @Test
    fun realSpeedChange_reanchorsThenAdvancesAtNewRate() {
        val state = state()
        state.setPaused(false)
        state.setAnchor(0L, 1_000_000_000L, 1f)
        val base = 1_000_000_000L
        state.tick(base + 100_000_000L) // pos = 100
        assertEquals(100.0, state.motionPosMs, 1e-6)

        state.updateSpeed(2f) // 真实变速：在当前精确位置重锚
        state.tick(base + 150_000_000L) // 重锚后首个 tick 建新 wall anchor，位置保持
        assertEquals(100.0, state.motionPosMs, 1e-6)

        state.tick(base + 250_000_000L) // +100ms × 新倍率 2 = +200ms
        assertEquals(300.0, state.motionPosMs, 1e-6)
    }

    @Test
    fun pauseAndResume_stillReanchorAndAdvance() {
        val state = state()
        state.setPaused(false)
        state.setAnchor(0L, 1_000_000_000L, 1f)
        val base = 1_000_000_000L
        state.tick(base + 100_000_000L) // pos = 100

        state.setPaused(true)
        state.updateSpeed(1f) // 暂停期间重复同倍率更新不应破坏后续恢复语义
        state.tick(base + 5_000_000_000L) // 暂停：时钟冻结不推进
        assertEquals(100.0, state.motionPosMs, 1e-6)

        state.setPaused(false) // 恢复：从冻结位置重锚
        state.tick(base + 5_200_000_000L) // 恢复首 tick 建锚，位置保持
        assertEquals(100.0, state.motionPosMs, 1e-6)
        state.tick(base + 5_300_000_000L) // +100ms
        assertEquals(200.0, state.motionPosMs, 1e-6)
    }
}
