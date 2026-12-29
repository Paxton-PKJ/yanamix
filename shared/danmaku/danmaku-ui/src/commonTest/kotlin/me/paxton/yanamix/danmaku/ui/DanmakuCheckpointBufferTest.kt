package me.paxton.yanamix.danmaku.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * [DanmakuCheckpointBuffer] 的纯逻辑回归：追加顺序/条数、primitive 各列取值、`write_done_ns` 在 append 之后回填、
 * `buffer_grew` 仅在扩容追加置 1、容量增长不丢记录、`cpu_present/cpu_status` 往返、CSV 表头与列对应、注释声明
 * CPU 分辨率与隐私边界。全部为合成数值，不证明探针如何接到 tick/draw 或真实线程 CPU（另证）。
 */
class DanmakuCheckpointBufferTest {

    private fun rows(csv: String): List<List<String>> =
        csv.lineSequence()
            .filter { it.isNotBlank() && !it.startsWith("#") }
            .drop(1) // 表头
            .map { line -> line.split(',') }
            .toList()

    private fun csvOf(buffer: DanmakuCheckpointBuffer, sessionId: String = "sess-x"): String =
        StringBuilder().also { buffer.appendCsv(it, sessionId) }.toString()

    @Test
    fun preservesOrderCountAndColumnValues() {
        val buffer = DanmakuCheckpointBuffer()
        val r0 = buffer.append(
            kindOrdinal = DanmakuCheckpointKind.TickAfterRecord.ordinal, frameRow = 1, tickSeq = 1L,
            frameTimeNanos = 100L, monoBeforeNs = 10L, monoAfterNs = 11L, threadToken = 7,
            cpuTimeNs = 123456789L, cpuPresent = true, cpuStatus = CheckpointCpuStatus.VALID,
        )
        buffer.setWriteDone(r0, 12L)
        val r1 = buffer.append(
            kindOrdinal = DanmakuCheckpointKind.DrawBeforePrepare.ordinal, frameRow = 2, tickSeq = 1L,
            frameTimeNanos = 100L, monoBeforeNs = 50L, monoAfterNs = 51L, threadToken = 7,
            cpuTimeNs = 0L, cpuPresent = true, cpuStatus = CheckpointCpuStatus.VALID,
        )
        buffer.setWriteDone(r1, 52L)
        assertEquals(2, buffer.rowCount)

        val r = rows(csvOf(buffer))
        assertEquals(2, r.size, "按入缓冲顺序保留全部检查点")

        val a = r[0]
        assertEquals("sess-x", a[0])           // session_id
        assertEquals("1", a[1])                // checkpoint_seq 1-based
        assertEquals("TickAfterRecord", a[2])  // kind 名
        assertEquals("1", a[3])                // frame_row
        assertEquals("1", a[4])                // tick_seq
        assertEquals("100", a[5])              // frame_time_ns（原 Compose 时钟）
        assertEquals("10", a[6]); assertEquals("11", a[7])   // mono_before/after
        assertEquals("12", a[8])               // write_done（回填）
        assertEquals("7", a[9])                // thread_token
        assertEquals("123456789", a[10])       // cpu_time_ns
        assertEquals("1", a[11])               // cpu_present
        assertEquals("0", a[12])               // cpu_status=VALID
        assertEquals("0", a[13])               // buffer_grew（首条不扩容）

        val b = r[1]
        assertEquals("2", b[1])
        assertEquals("DrawBeforePrepare", b[2])
        assertEquals("2", b[3])                // 即将追加的 draw 行号
        assertEquals("0", b[10])               // 有效 0
        assertEquals("1", b[11])               // 但 present 仍为 1（真实 0 不是缺失）
        assertEquals("52", b[8])
    }

    @Test
    fun writeDoneReflectsTimeAfterAppend_notBeforeMonoAfter() {
        val buffer = DanmakuCheckpointBuffer()
        val row = buffer.append(
            kindOrdinal = DanmakuCheckpointKind.DrawAfterRecord.ordinal, frameRow = 9, tickSeq = 3L,
            frameTimeNanos = 5L, monoBeforeNs = 100L, monoAfterNs = 130L, threadToken = 1,
            cpuTimeNs = 4L, cpuPresent = true, cpuStatus = CheckpointCpuStatus.VALID,
        )
        buffer.setWriteDone(row, 999L) // write_done 在 append 之后采，可远大于 mono_after
        val r = rows(csvOf(buffer))
        assertEquals("130", r[0][7]) // mono_after 保持
        assertEquals("999", r[0][8]) // append/扩容窗口 = write_done - mono_after
    }

    @Test
    fun cpuUnavailable_isFlagged_notFakedAsZero() {
        val buffer = DanmakuCheckpointBuffer()
        buffer.append(
            kindOrdinal = DanmakuCheckpointKind.TickAfterRecord.ordinal, frameRow = 1, tickSeq = 1L,
            frameTimeNanos = 1L, monoBeforeNs = 1L, monoAfterNs = 1L, threadToken = 0,
            cpuTimeNs = 0L, cpuPresent = false, cpuStatus = CheckpointCpuStatus.UNAVAILABLE,
        ).let { buffer.setWriteDone(it, 1L) }
        buffer.append(
            kindOrdinal = DanmakuCheckpointKind.DrawAfterRecord.ordinal, frameRow = 2, tickSeq = 1L,
            frameTimeNanos = 1L, monoBeforeNs = 2L, monoAfterNs = 2L, threadToken = 0,
            cpuTimeNs = 0L, cpuPresent = false, cpuStatus = CheckpointCpuStatus.ERROR,
        ).let { buffer.setWriteDone(it, 2L) }
        val r = rows(csvOf(buffer))
        assertEquals("0", r[0][11]); assertEquals("1", r[0][12]) // present=0, status=Unavailable
        assertEquals("0", r[1][11]); assertEquals("2", r[1][12]) // present=0, status=Error
    }

    @Test
    fun bufferGrew_flaggedOnlyOnReallocatingAppend() {
        val buffer = DanmakuCheckpointBuffer(initialCapacity = 2)
        repeat(5) { i ->
            val row = buffer.append(
                kindOrdinal = 0, frameRow = i + 1, tickSeq = 1L, frameTimeNanos = 1L,
                monoBeforeNs = 1L, monoAfterNs = 1L, threadToken = 0, cpuTimeNs = 1L,
                cpuPresent = true, cpuStatus = CheckpointCpuStatus.VALID,
            )
            buffer.setWriteDone(row, 1L)
        }
        val r = rows(csvOf(buffer))
        assertEquals(5, r.size)
        assertEquals("0", r[0][13]); assertEquals("0", r[1][13]) // 容量(2)内不扩容
        assertEquals("1", r[2][13])                             // 第 3 条触发 2→16 扩容
        assertEquals("0", r[3][13]); assertEquals("0", r[4][13])
    }

    @Test
    fun capacityGrowth_beyondInitialCapacity_keepsAllRows() {
        val buffer = DanmakuCheckpointBuffer(initialCapacity = 2)
        for (i in 0 until 300) {
            val row = buffer.append(
                kindOrdinal = 1, frameRow = i + 1, tickSeq = i.toLong(), frameTimeNanos = i.toLong(),
                monoBeforeNs = i.toLong(), monoAfterNs = i.toLong() + 1, threadToken = i % 3,
                cpuTimeNs = i.toLong(), cpuPresent = true, cpuStatus = CheckpointCpuStatus.VALID,
            )
            buffer.setWriteDone(row, i.toLong() + 2)
        }
        assertEquals(300, buffer.rowCount)
        val r = rows(csvOf(buffer))
        assertEquals(300, r.size, "容量增长不得丢记录")
        assertEquals("1", r.first()[1]); assertEquals("300", r.last()[1]) // checkpoint_seq 严格递增到 300
        assertEquals("300", r.last()[3]) // 最后一条 frame_row
    }

    @Test
    fun headerAndComments_describeSchemaResolutionAndPrivacy() {
        val csv = csvOf(DanmakuCheckpointBuffer())
        assertTrue(
            csv.contains("session_id,checkpoint_seq,kind,frame_row,tick_seq,frame_time_ns,mono_before_ns"),
            "含表头",
        )
        assertTrue(csv.contains("15.625 ms"), "记录单次 CLI 观察到的 ~15.625 ms 增量台阶")
        assertTrue(
            csv.contains("NOT a fixed resolution") && csv.contains("does NOT prove the thread did no CPU"),
            "声明该台阶非固定分辨率/误差上界，且单点增量 0 不证明未跑 CPU",
        )
        assertTrue(csv.contains("NOT a Compose scene phase"), "声明非 scene phase / 非 GPU present")
        assertTrue(csv.contains("write_done - mono_after"), "声明 append+grow 窗口口径")
        assertTrue(csv.contains("no danmaku text"), "声明不含文本/id/URI/真实线程名")
        assertTrue(csv.contains("must NOT be read as 0"), "声明不可用值不得当 0")
    }
}
