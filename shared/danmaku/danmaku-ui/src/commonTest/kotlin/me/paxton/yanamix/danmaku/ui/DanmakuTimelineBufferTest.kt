package me.paxton.yanamix.danmaku.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 时间线 sidecar 缓冲的**纯 common** 序列化回归：schema/表头、按入缓冲顺序、完整 UTC 纳秒、以及
 * position/speed 的**显式有值位**（缺失绝不伪成真实 0）。
 */
class DanmakuTimelineBufferTest {

    private fun dataLines(csv: String): List<String> =
        csv.split('\n').filter { it.isNotBlank() && !it.startsWith("#") }

    @Test
    fun appendCsv_writesHeaderAndRowsInOrder_withExplicitPresentFlags() {
        val buffer = DanmakuTimelineBuffer()
        buffer.append(
            markerSeq = 1, kindOrdinal = DanmakuPlaybackDiagnosticEvent.TraceOpened.ordinal,
            monoBeforeNs = 100, monoAfterNs = 130, utcEpochSecond = 1_700_000_000, utcNano = 123_456_789,
            tickSeq = 0, positionMs = null, speed = null,
        )
        buffer.append(
            markerSeq = 2, kindOrdinal = DanmakuPlaybackDiagnosticEvent.SeekCompleted.ordinal,
            monoBeforeNs = 300, monoAfterNs = 350, utcEpochSecond = 1_700_000_002, utcNano = 0,
            tickSeq = 9, positionMs = 42_000L, speed = null,
        )
        buffer.append(
            markerSeq = 3, kindOrdinal = DanmakuPlaybackDiagnosticEvent.SpeedChanged.ordinal,
            monoBeforeNs = 400, monoAfterNs = 460, utcEpochSecond = 1_700_000_003, utcNano = 999,
            tickSeq = 9, positionMs = null, speed = 1.5f,
        )
        assertEquals(3, buffer.rowCount)

        val sb = StringBuilder()
        buffer.appendCsv(sb, "session-uuid")
        val lines = dataLines(sb.toString())
        assertEquals(
            "session_id,marker_seq,kind,mono_before_ns,mono_after_ns,utc_epoch_second,utc_nano," +
                "tick_seq,position_ms,position_present,speed,speed_present",
            lines[0],
        )
        assertEquals(4, lines.size, "表头 + 3 行，无丢尾")
        // 缺失的位置/倍速：值为 0 但 present 位为 0；真实值则 present 位为 1。
        assertEquals("session-uuid,1,TraceOpened,100,130,1700000000,123456789,0,0,0,0.0,0", lines[1])
        assertEquals("session-uuid,2,SeekCompleted,300,350,1700000002,0,9,42000,1,0.0,0", lines[2])
        assertEquals("session-uuid,3,SpeedChanged,400,460,1700000003,999,9,0,0,1.5,1", lines[3])
    }

    @Test
    fun appendCsv_growsBeyondInitialCapacity_keepsEveryRow() {
        val buffer = DanmakuTimelineBuffer(initialCapacity = 2)
        repeat(50) { i ->
            buffer.append(
                markerSeq = (i + 1).toLong(), kindOrdinal = DanmakuPlaybackDiagnosticEvent.StatePlaying.ordinal,
                monoBeforeNs = i.toLong(), monoAfterNs = i.toLong() + 1, utcEpochSecond = 1_700_000_000,
                utcNano = i, tickSeq = i.toLong(), positionMs = null, speed = null,
            )
        }
        assertEquals(50, buffer.rowCount)
        val lines = dataLines(StringBuilder().also { buffer.appendCsv(it, "s") }.toString())
        assertEquals(51, lines.size)
        assertTrue(lines[50].startsWith("s,50,StatePlaying,"))
    }
}
