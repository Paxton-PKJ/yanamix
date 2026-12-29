package me.paxton.yanamix.danmaku.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * [DanmakuFrameTraceBuffer] 的纯逻辑回归：追加顺序/条数、primitive 各列取值、CSV 表头与列对应、两速度分别记录、
 * 累计计数器随记录写入、`tick` 的匿名代表列默认值、`anchor_reset_pending` 往返、`buffer_grew` 仅在扩容追加置 1、
 * 容量增长不丢记录。
 *
 * 边界：只证明**缓冲与序列化格式**（无平台 IO、无窗口、无采样）；不证明探针如何接到 tick/draw 或真实运行
 * 时间线（那在 desktopTest 的导出用例与真实运行中另证）。全部为合成数值，不声称复现真实 jank。
 */
class DanmakuFrameTraceBufferTest {

    private fun rows(csv: String): List<List<String>> =
        csv.lineSequence()
            .filter { it.isNotBlank() && !it.startsWith("#") }
            .drop(1) // 表头
            .map { line -> line.split(',') }
            .toList()

    /** 合成一条 tick 记录（默认字段可被具名覆盖）。 */
    private fun DanmakuFrameTraceBuffer.appendSyntheticTick(
        tickSequence: Long = 1L,
        frameTimeNanos: Long = 100L,
        arrivalNanos: Long = 10L,
        startNanos: Long = 11L,
        endNanos: Long = 12L,
        paused: Boolean = false,
        motionPosMs: Double = 16.666667,
        playbackSpeed: Float = 1f,
        danmakuSpeed: Float = 1f,
        visibleCount: Int = 0,
        anchorResetPending: Boolean = false,
        measureCalls: Long = 0L,
        layoutMiss: Long = 0L,
        layoutClear: Long = 0L,
    ) = append(
        eventIsDraw = false, tickSequence = tickSequence, frameTimeNanos = frameTimeNanos,
        arrivalNanos = arrivalNanos, startNanos = startNanos, endNanos = endNanos, paused = paused,
        motionPosMs = motionPosMs, playbackSpeed = playbackSpeed, danmakuSpeed = danmakuSpeed,
        visibleCount = visibleCount, hostWidth = 0f, hostHeight = 0f, canvasWidth = 0f, canvasHeight = 0f,
        density = 1f, fontScale = 1f, strokeWidth = 2f, displayAreaRatio = 1f, globalOffsetMs = 0L,
        anchorResetPending = anchorResetPending,
        measureCalls = measureCalls, layoutMiss = layoutMiss, layoutClear = layoutClear,
        repEntryTimeMs = 0L, repTrack = -1, repXP = 0.0, repXPhysical = 0f,
    )

    @Test
    fun preservesOrderCountAndColumnValues() {
        val buffer = DanmakuFrameTraceBuffer()
        buffer.appendSyntheticTick(tickSequence = 1L, motionPosMs = 16.666667)
        buffer.append(
            eventIsDraw = true, tickSequence = 1L, frameTimeNanos = 100L, arrivalNanos = 13L,
            startNanos = 14L, endNanos = 20L, paused = true, motionPosMs = 16.666667,
            playbackSpeed = 1.5f, danmakuSpeed = 2f, visibleCount = 5,
            hostWidth = 1920f, hostHeight = 1080f, canvasWidth = 2560f, canvasHeight = 1440f,
            density = 2f, fontScale = 1.25f, strokeWidth = 3f, displayAreaRatio = 0.8f, globalOffsetMs = -500L,
            anchorResetPending = true,
            measureCalls = 7L, layoutMiss = 4L, layoutClear = 1L,
            repEntryTimeMs = 1234L, repTrack = 5, repXP = 1800.5, repXPhysical = 3601f,
        )
        assertEquals(2, buffer.rowCount)

        val sb = StringBuilder()
        buffer.appendCsv(sb, sessionId = "sess-abc", modeName = "BOTH")
        val csv = sb.toString()
        assertTrue(csv.startsWith("#"), "CSV 应以注释头开始")
        val r = rows(csv)
        assertEquals(2, r.size, "应按入缓冲顺序保留全部记录")

        val tick = r[0]
        val draw = r[1]
        assertEquals("tick", tick[0])
        assertEquals("draw", draw[0])
        assertEquals("sess-abc", tick[1])
        assertEquals("BOTH", tick[2])
        assertEquals("1", tick[3]) // tick_seq
        assertEquals("100", tick[4]) // frame_time_ns（原始）
        assertEquals("10", tick[5]); assertEquals("11", tick[6]); assertEquals("12", tick[7]) // 单调 arrival/start/end
        assertEquals("0", tick[8]) // paused
        assertEquals("16.666667", tick[9]) // motion_pos_ms 精确 Double 原值
        assertEquals("1.0", tick[10]); assertEquals("1.0", tick[11]) // 两速度（tick：1.0/1.0）
        assertEquals("-1", tick[26]) // tick 的匿名代表：无
        assertEquals("13", draw[5]); assertEquals("14", draw[6]); assertEquals("20", draw[7])
        assertEquals("1", draw[8]) // draw paused=true
        assertEquals("1.5", draw[10]); assertEquals("2.0", draw[11]) // 播放倍速 vs 弹幕速度分别记录
        assertEquals("5", draw[12]) // visible_count
        assertEquals("1920.0", draw[13]); assertEquals("1080.0", draw[14]) // host 尺寸
        assertEquals("2560.0", draw[15]); assertEquals("1440.0", draw[16]) // 画布尺寸
        assertEquals("2.0", draw[17]); assertEquals("1.25", draw[18]); assertEquals("3.0", draw[19])
        assertEquals("0.8", draw[20]); assertEquals("-500", draw[21]) // density/fontScale/stroke/displayArea/offset
        assertEquals("7", draw[22]); assertEquals("4", draw[23]); assertEquals("1", draw[24]) // 累计计数器
        assertEquals("1234", draw[25]); assertEquals("5", draw[26]) // 匿名代表 entry/track
        assertEquals("1800.5", draw[27]); assertEquals("3601.0", draw[28]) // xP / xPhysical
        assertEquals("0", tick[29]); assertEquals("0", tick[30]) // anchor_reset_pending=false；首条不扩容
        assertEquals("1", draw[29]); assertEquals("0", draw[30]) // draw 的 anchor_reset_pending=true；默认容量仍不扩容
    }

    @Test
    fun bufferGrew_flaggedOnlyOnReallocatingAppend() {
        val buffer = DanmakuFrameTraceBuffer(initialCapacity = 2)
        for (i in 0 until 5) buffer.appendSyntheticTick(tickSequence = (i + 1).toLong())
        val r = rows(run {
            val sb = StringBuilder()
            buffer.appendCsv(sb, sessionId = "s", modeName = "BOTH")
            sb.toString()
        })
        assertEquals(5, r.size)
        assertEquals("0", r[0][30]); assertEquals("0", r[1][30]) // 容量(2)内：不扩容
        assertEquals("1", r[2][30]) // 第 3 条触发 2→16 扩容
        assertEquals("0", r[3][30]); assertEquals("0", r[4][30]) // 扩后容量内：不扩容
    }

    @Test
    fun anchorResetPending_roundTripsTrueAndFalse() {
        val buffer = DanmakuFrameTraceBuffer()
        buffer.appendSyntheticTick(tickSequence = 1L, anchorResetPending = true)
        buffer.appendSyntheticTick(tickSequence = 2L, anchorResetPending = false)
        val r = rows(run {
            val sb = StringBuilder()
            buffer.appendCsv(sb, sessionId = "s", modeName = "CLOCK")
            sb.toString()
        })
        assertEquals("1", r[0][29])
        assertEquals("0", r[1][29])
    }

    @Test
    fun countersGrowth_beyondInitialCapacity_keepsAllRows() {
        val buffer = DanmakuFrameTraceBuffer(initialCapacity = 2)
        for (i in 0 until 300) {
            buffer.appendSyntheticTick(tickSequence = (i + 1).toLong(), measureCalls = i.toLong())
        }
        assertEquals(300, buffer.rowCount)
        val sb = StringBuilder()
        buffer.appendCsv(sb, sessionId = "s", modeName = "CLOCK")
        val r = rows(sb.toString())
        assertEquals(300, r.size, "容量增长不得丢记录")
        assertEquals("1", r.first()[3])
        assertEquals("300", r.last()[3])
        assertEquals("299", r.last()[22]) // 最后一条的累计 measure_calls
    }

    @Test
    fun headerAndComments_describeClockScopeAndPrivacy() {
        val sb = StringBuilder()
        DanmakuFrameTraceBuffer().appendCsv(sb, sessionId = "s", modeName = "BASELINE")
        val csv = sb.toString()
        assertTrue(csv.contains("event,session_id,mode,"), "含表头")
        assertTrue(csv.contains("NOT GPU present"), "声明非 GPU present/帧率")
        assertTrue(csv.contains("DIFFERENT clock basis"), "声明 frame_time 与探针时钟不同基准")
        assertTrue(csv.contains("no danmaku text"), "声明不含文本/id/URI")
        assertTrue(csv.contains("anchor_reset_pending,buffer_grew"), "表头含新增 raw 列")
        assertTrue(csv.contains("buffer_grew: 1 if THIS append"), "声明 buffer_grew 语义（本次追加是否扩容）")
        assertTrue(csv.contains("only PENDING"), "声明暂停时 anchor_reset_pending 只是 pending")
    }
}
