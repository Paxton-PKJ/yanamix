package me.paxton.yanamix.danmaku.ui

import kotlin.test.Test
import kotlin.test.assertFalse

/**
 * [DanmakuFrameTrace] 新增检查点成员的**默认契约**回归：任何未覆盖实现（含 Android 无入口与替身）默认
 * `checkpointsEnabled=false` 且 `recordCheckpoint` 为**无操作**、不抛错。故 [DanmakuHost] 的 plain 条件在默认实现上
 * 恒不进入——不读线程 CPU、不读新时钟、不分配检查点缓冲。
 */
class DanmakuFrameTraceCheckpointDefaultsTest {

    /** 只实现既有抽象成员的最小替身；**不**覆盖检查点成员，以验证接口默认值。 */
    private class MinimalTrace : DanmakuFrameTrace {
        var nowCalls = 0
        override fun nowNanos(): Long = (nowCalls++).toLong()
        override fun onWidthMeasure() {}
        override fun onLayoutMiss() {}
        override fun onLayoutClear() {}
        override fun recordPlaybackDiagnostic(event: DanmakuPlaybackDiagnosticEvent, positionMs: Long?, speed: Float?) {}
        override fun recordTick(
            frameTimeNanos: Long, arrivalNanos: Long, startNanos: Long, endNanos: Long, paused: Boolean,
            motionPosMs: Double, playbackSpeed: Float, danmakuSpeed: Float, visibleCount: Int, hostWidth: Float,
            hostHeight: Float, canvasWidth: Float, canvasHeight: Float, density: Float, fontScale: Float,
            strokeWidth: Float, displayAreaRatio: Float, globalOffsetMs: Long, anchorResetPending: Boolean,
        ) {}
        override fun recordDraw(
            arrivalNanos: Long, startNanos: Long, endNanos: Long, paused: Boolean, motionPosMs: Double,
            playbackSpeed: Float, danmakuSpeed: Float, visibleCount: Int, hostWidth: Float, hostHeight: Float,
            canvasWidth: Float, canvasHeight: Float, density: Float, fontScale: Float, strokeWidth: Float,
            displayAreaRatio: Float, globalOffsetMs: Long, repEntryTimeMs: Long, repTrack: Int, repXP: Double,
            repXPhysical: Float,
        ) {}
        override fun close() {}
    }

    @Test
    fun defaultEnabledIsFalse_andRecordCheckpointIsNoOp() {
        val trace = MinimalTrace()
        assertFalse(trace.checkpointsEnabled, "默认实现必须关闭检查点")
        // 默认无操作：调用不得抛错、不得读时钟（nowCalls 保持 0）。
        for (kind in DanmakuCheckpointKind.entries) {
            trace.recordCheckpoint(kind)
        }
        assertFalse(trace.checkpointsEnabled)
        kotlin.test.assertEquals(0, trace.nowCalls, "默认 recordCheckpoint 不得读取探针时钟")
    }
}
