package me.paxton.yanamix.danmaku.ui

import java.io.File
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import me.paxton.yanamix.danmaku.api.DanmakuDiagnosticLogLevel
import me.paxton.yanamix.danmaku.api.DanmakuDiagnosticLogger

/**
 * 桌面回调检查点 sidecar 的**工厂、关联与导出**回归（desktopTest，仅 JVM，**不**启动 GUI/native 媒体）：
 * - 检查点关闭（仅帧探针开启）→ 不创建检查点文件、零 CPU 查询；
 * - 检查点请求但缺帧探针目录 → 显式失败；非法值 → 显式失败；
 * - 开启时：三个 kind 与帧 CSV 行号/tick_seq 正确关联、initial/暂停边界单列、thread token 消歧、CPU 三态
 *   （有效 0 / 不可用 / 异常）不伪 0、close 后零查询/零追加、独立 UUID 文件不覆盖、扩容完整、帧/timeline
 *   header 与原 schema 兼容。
 *
 * 采样源与单调时钟为**注入的 typed 替身**（分别实现 [ThreadCpuTimeSource] / [NanoClock]），不启动应用、不碰正式 profile。
 */
class DanmakuCheckpointExportTest {

    private val traceKey = DANMAKU_TRACE_DIR_PROPERTY
    private val cpKey = DANMAKU_CHECKPOINTS_PROPERTY

    /** 脚本化 CPU 源：按序返回 [values]；值为 [THROW] 时抛异常；计数调用次数。 */
    private class FakeCpuSource(private val values: List<Long>) : ThreadCpuTimeSource {
        var calls = 0
            private set
        override fun readCpuTimeNs(): Long {
            val v = values[calls.coerceAtMost(values.size - 1)]
            calls++
            if (v == THROW) throw IllegalStateException("boom")
            return v
        }
        companion object { const val THROW = Long.MIN_VALUE }
    }

    /** 单调时钟替身（实现同一 typed [NanoClock] 接口）：每次调用返回递增整数，便于结构断言。 */
    private class FakeClock : NanoClock {
        private var t = 0L
        override fun readNanos(): Long = ++t
    }

    private inline fun withProps(traceDir: String?, checkpoints: String?, block: () -> Unit) {
        val prevTrace = System.getProperty(traceKey)
        val prevCp = System.getProperty(cpKey)
        try {
            if (traceDir == null) System.clearProperty(traceKey) else System.setProperty(traceKey, traceDir)
            if (checkpoints == null) System.clearProperty(cpKey) else System.setProperty(cpKey, checkpoints)
            block()
        } finally {
            if (prevTrace == null) System.clearProperty(traceKey) else System.setProperty(traceKey, prevTrace)
            if (prevCp == null) System.clearProperty(cpKey) else System.setProperty(cpKey, prevCp)
        }
    }

    private fun tempDir(prefix: String): File = Files.createTempDirectory(prefix).toFile()

    private fun dataRows(csv: File): List<List<String>> =
        csv.readLines().filter { it.isNotBlank() && !it.startsWith("#") }.drop(1).map { it.split(',') }

    private fun newTrace(
        dir: File,
        sessionId: String = "ck-session",
        checkpointsOn: Boolean = true,
        source: ThreadCpuTimeSource,
        clock: FakeClock = FakeClock(),
        logger: DanmakuDiagnosticLogger = DanmakuDiagnosticLogger.Noop,
    ): DesktopDanmakuFrameTrace =
        DesktopDanmakuFrameTrace(
            targetFile = File(dir, "danmaku-frame-trace-$sessionId.csv"),
            sessionId = sessionId,
            modeName = "BOTH",
            checkpointsOn = checkpointsOn,
            cpuTimeSource = source,
            nanoClock = clock,
            logger = logger,
        )

    private fun DesktopDanmakuFrameTrace.recordSyntheticTick(frameTimeNanos: Long = 100L, paused: Boolean = false) =
        recordTick(
            frameTimeNanos = frameTimeNanos, arrivalNanos = 10L, startNanos = 11L, endNanos = 12L,
            paused = paused, motionPosMs = 16.0, playbackSpeed = 1f, danmakuSpeed = 1f, visibleCount = 0,
            hostWidth = 0f, hostHeight = 0f, canvasWidth = 0f, canvasHeight = 0f, density = 1f, fontScale = 1f,
            strokeWidth = 2f, displayAreaRatio = 1f, globalOffsetMs = 0L, anchorResetPending = false,
        )

    private fun DesktopDanmakuFrameTrace.recordSyntheticDraw(arrivalNanos: Long = 13L) =
        recordDraw(
            arrivalNanos = arrivalNanos, startNanos = arrivalNanos + 1, endNanos = arrivalNanos + 2,
            paused = false, motionPosMs = 16.0, playbackSpeed = 1f, danmakuSpeed = 1f, visibleCount = 1,
            hostWidth = 100f, hostHeight = 100f, canvasWidth = 100f, canvasHeight = 100f, density = 1f,
            fontScale = 1f, strokeWidth = 0f, displayAreaRatio = 1f, globalOffsetMs = 0L,
            repEntryTimeMs = 0L, repTrack = -1, repXP = 0.0, repXPhysical = 0f,
        )

    // ---- 工厂：关闭 / 缺失 / 非法 ----

    @Test
    fun checkpointsOff_onlyTraceDir_exportsNoCheckpointFile_andZeroCpuQueries() {
        val dir = tempDir("yanamix-ck-off")
        // 直接构造：关闭但传入计数替身，证明「关闭时零 CPU 查询」。
        val source = FakeCpuSource(listOf(123L))
        val trace = newTrace(dir, checkpointsOn = false, source = source)
        assertFalse(trace.checkpointsEnabled)
        trace.recordSyntheticTick()
        trace.recordSyntheticDraw()
        for (kind in DanmakuCheckpointKind.entries) trace.recordCheckpoint(kind)
        assertEquals(0, source.calls, "检查点关闭时不得查询线程 CPU")
        assertEquals(0, trace.checkpointRowCount)
        trace.close()
        trace.exportThread!!.join(20_000)
        assertFalse(trace.checkpointsFile.exists(), "关闭时不得写出 checkpoints.csv")
        assertTrue(trace.targetFile.isFile, "帧 CSV 照常导出")
    }

    @Test
    fun checkpointsRequestedWithoutTraceDir_failsExplicitly() {
        withProps(traceDir = null, checkpoints = "true") {
            assertFailsWith<IllegalArgumentException> { openDanmakuFrameTrace("BOTH") }
        }
    }

    @Test
    fun illegalCheckpointsValue_failsExplicitly() {
        val dir = tempDir("yanamix-ck-illegal")
        withProps(traceDir = dir.absolutePath, checkpoints = "yes") {
            assertFailsWith<IllegalArgumentException> { openDanmakuFrameTrace("BOTH") }
        }
        withProps(traceDir = dir.absolutePath, checkpoints = "") {
            assertFailsWith<IllegalArgumentException> { openDanmakuFrameTrace("BOTH") }
        }
    }

    @Test
    fun checkpointsTrue_withTraceDir_enablesAndExportsRealCpuHeader() {
        val dir = tempDir("yanamix-ck-on")
        withProps(traceDir = dir.absolutePath, checkpoints = "true") {
            val trace = openDanmakuFrameTrace("BOTH")!! as DesktopDanmakuFrameTrace
            assertTrue(trace.checkpointsEnabled, "检查点属性为 true 且帧探针开启时应启用")
            trace.recordSyntheticTick()
            trace.recordCheckpoint(DanmakuCheckpointKind.TickAfterRecord)
            trace.close()
            trace.exportThread!!.join(20_000)
            assertFalse(trace.exportThread!!.isAlive)
        }
        val files = dir.listFiles { f -> f.name.endsWith(".checkpoints.csv") }!!.toList()
        assertEquals(1, files.size, "应导出一份 checkpoints.csv")
        val rows = dataRows(files.single())
        assertEquals(1, rows.size)
        assertEquals("TickAfterRecord", rows[0][2])
        // 真实 ThreadMXBean 读值：present=1、status=VALID，且为本次真实（非伪造）。
        assertEquals("1", rows[0][11]); assertEquals("0", rows[0][12])
        assertTrue(rows[0][10].toLong() > 0L, "真实 CPU 时间为正：${rows[0][10]}")
    }

    // ---- 关联：kind ↔ 帧行/tick_seq ----

    @Test
    fun kindsJoinToCorrectFrameRowsAndTickSeq() {
        val dir = tempDir("yanamix-ck-join")
        val trace = newTrace(dir, source = FakeCpuSource(listOf(100L, 200L, 300L)))
        trace.recordSyntheticTick(frameTimeNanos = 111L)                      // frame row 1 (tick, tickSeq 1)
        trace.recordCheckpoint(DanmakuCheckpointKind.TickAfterRecord)         // -> row 1, seq 1
        trace.recordCheckpoint(DanmakuCheckpointKind.DrawBeforePrepare)       // -> row 2 (about to append), seq 1
        trace.recordSyntheticDraw()                                           // frame row 2 (draw, tickSeq 1)
        trace.recordCheckpoint(DanmakuCheckpointKind.DrawAfterRecord)         // -> row 2, seq 1
        trace.close()
        trace.exportThread!!.join(20_000)

        val r = dataRows(trace.checkpointsFile)
        assertEquals(3, r.size)
        assertEquals(listOf("TickAfterRecord", "DrawBeforePrepare", "DrawAfterRecord"), r.map { it[2] })
        assertEquals(listOf("1", "2", "2"), r.map { it[3] }, "frame_row 关联正确")
        assertEquals(listOf("1", "1", "1"), r.map { it[4] }, "tick_seq 正确")
        assertEquals(listOf("1", "2", "3"), r.map { it[1] }, "checkpoint_seq 1-based 严格递增")
        // frame_time_ns 保留原 Compose 时钟：tick=111 被 draw 行复用（recordDraw 传 lastFrameTimeNanos）。
        assertEquals("111", r[0][5]); assertEquals("111", r[1][5]); assertEquals("111", r[2][5])
    }

    @Test
    fun initialDrawBeforeAnyTick_hasTickSeqZero_notFakedTick() {
        val dir = tempDir("yanamix-ck-initial")
        val trace = newTrace(dir, source = FakeCpuSource(listOf(5L)))
        // 还没有任何 tick：DrawBeforePrepare 是首条检查点，tick_seq 必须为 0（不冒 tick）。
        trace.recordCheckpoint(DanmakuCheckpointKind.DrawBeforePrepare)
        trace.close()
        trace.exportThread!!.join(20_000)
        val r = dataRows(trace.checkpointsFile)
        assertEquals(1, r.size)
        assertEquals("0", r[0][4], "无 tick 时 tick_seq=0")
        assertEquals("1", r[0][3], "即将追加的 draw 行 = 1")
    }

    @Test
    fun pausedTickWithoutDraw_yieldsLoneTickCheckpoint() {
        val dir = tempDir("yanamix-ck-paused")
        val trace = newTrace(dir, source = FakeCpuSource(listOf(0L)))
        trace.recordSyntheticTick(paused = true)
        trace.recordCheckpoint(DanmakuCheckpointKind.TickAfterRecord)
        // 暂停期无 draw：只有一条 tick 检查点，属正常，不应被当作错误。
        trace.close()
        trace.exportThread!!.join(20_000)
        val r = dataRows(trace.checkpointsFile)
        assertEquals(1, r.size)
        assertEquals("TickAfterRecord", r[0][2])
    }

    // ---- 线程 token 消歧 ----

    @Test
    fun threadToken_distinguishesThreads_butIsStableForSameThread() {
        val dir = tempDir("yanamix-ck-thread")
        val trace = newTrace(dir, source = FakeCpuSource(listOf(1L, 2L, 3L)))
        trace.recordCheckpoint(DanmakuCheckpointKind.TickAfterRecord)               // main/test thread
        val other = Thread { trace.recordCheckpoint(DanmakuCheckpointKind.TickAfterRecord) }
        other.start(); other.join()                                                 // 另一线程（顺序 join，非并发写）
        trace.recordCheckpoint(DanmakuCheckpointKind.TickAfterRecord)               // 先前的线程再次
        trace.close()
        trace.exportThread!!.join(20_000)
        val r = dataRows(trace.checkpointsFile)
        assertEquals(3, r.size)
        assertEquals(r[0][9], r[2][9], "同一线程对象 token 稳定")
        assertTrue(r[0][9] != r[1][9], "不同线程 token 应消歧：${r[0][9]} vs ${r[1][9]}")
    }

    // ---- CPU 三态 ----

    @Test
    fun cpuValidZeroVsUnavailableVsError_areDistinguished() {
        val dir = tempDir("yanamix-ck-cpu-tri")
        val trace = newTrace(
            dir,
            source = FakeCpuSource(listOf(0L, -1L, FakeCpuSource.THROW)),
        )
        trace.recordCheckpoint(DanmakuCheckpointKind.TickAfterRecord)   // valid 0
        trace.recordCheckpoint(DanmakuCheckpointKind.TickAfterRecord)   // unavailable (-1)
        trace.recordCheckpoint(DanmakuCheckpointKind.TickAfterRecord)   // error (throw)
        trace.close()
        trace.exportThread!!.join(20_000)
        val r = dataRows(trace.checkpointsFile)
        assertEquals("1", r[0][11]); assertEquals("0", r[0][12]); assertEquals("0", r[0][10]) // 有效 0
        assertEquals("0", r[1][11]); assertEquals("1", r[1][12]) // Unavailable，不是我 0
        assertEquals("0", r[2][11]); assertEquals("2", r[2][12]) // Error
    }

    // ---- close 后零查询/零追加 ----

    @Test
    fun afterClose_noMoreCpuQueriesOrAppends() {
        val dir = tempDir("yanamix-ck-after-close")
        val source = FakeCpuSource(listOf(1L, 2L, 3L))
        val trace = newTrace(dir, source = source)
        trace.recordCheckpoint(DanmakuCheckpointKind.TickAfterRecord)
        trace.close()
        trace.exportThread!!.join(20_000)
        val callsAtClose = source.calls
        val rowsAtClose = trace.checkpointRowCount
        assertEquals(1, callsAtClose)
        // close 之后晚到的检查点：不查询、不追加。
        for (kind in DanmakuCheckpointKind.entries) trace.recordCheckpoint(kind)
        assertEquals(callsAtClose, source.calls, "close 后不得再查询 CPU")
        assertEquals(rowsAtClose, trace.checkpointRowCount, "close 后不得再追加")
        assertEquals(1, dataRows(trace.checkpointsFile).size, "导出行不得被 close 后调用改动")
    }

    // ---- 不覆盖既有 capture ----

    @Test
    fun existingCheckpointsFile_isNeverOverwritten_exportFailsVisibly_frameStillExports() {
        val dir = tempDir("yanamix-ck-nooverwrite")
        data class LoggedEvent(
            val level: DanmakuDiagnosticLogLevel,
            val tag: String,
            val message: String,
            val cause: Throwable?,
        )
        val logged = CopyOnWriteArrayList<LoggedEvent>()
        val logger = DanmakuDiagnosticLogger { level, tag, message, cause ->
            logged += LoggedEvent(level, tag, message, cause)
        }
        val trace = newTrace(dir, source = FakeCpuSource(listOf(1L)), logger = logger)
        trace.checkpointsFile.writeText("PRESERVED-CHECKPOINT-BYTES")
        trace.recordCheckpoint(DanmakuCheckpointKind.TickAfterRecord)
        trace.close()
        trace.exportThread!!.join(20_000)
        assertFalse(trace.exportThread!!.isAlive)
        assertEquals("PRESERVED-CHECKPOINT-BYTES", trace.checkpointsFile.readText(), "既有字节不得被覆盖")
        val failureLog = logged.firstOrNull { entry ->
            entry.level == DanmakuDiagnosticLogLevel.Error &&
                entry.tag == "DanmakuFrameTrace" &&
                entry.message.contains("Checkpoint sidecar export failed")
        }
        assertNotNull(failureLog, "失败必须可见; logged=$logged")
        assertIs<FileAlreadyExistsException>(failureLog.cause, "冲突失败须附带文件已存在异常; cause=${failureLog.cause}")
        assertTrue(
            logged.none { it.message.contains("Checkpoint sidecar export complete") },
            "导出失败不得冒充成功; logged=$logged",
        )
        assertTrue(trace.targetFile.isFile, "帧 CSV 与检查点独立成败")
        assertTrue(trace.timelineFile.isFile, "timeline sidecar 与检查点独立成败")
    }

    // ---- 扩容完整 + header 兼容 + 4 件套 roundtrip ----

    @Test
    fun growthBeyondInitialCapacity_keepsAllRows_andHeadersCompatible() {
        val dir = tempDir("yanamix-ck-grow")
        val trace = newTrace(dir, source = FakeCpuSource(listOf(7L)))
        val n = 500
        repeat(n) {
            trace.recordSyntheticTick(frameTimeNanos = it.toLong())
            trace.recordCheckpoint(DanmakuCheckpointKind.TickAfterRecord)
        }
        trace.close()
        trace.exportThread!!.join(20_000)
        val ck = dataRows(trace.checkpointsFile)
        assertEquals(n, ck.size, "扩容不得丢检查点")
        assertEquals("1", ck.first()[1]); assertEquals(n.toString(), ck.last()[1])

        // 3 件套（帧 + timeline + checkpoint）同 UUID，且帧/timeline header 与既有 schema 逐字兼容。
        assertTrue(trace.targetFile.isFile && trace.timelineFile.isFile && trace.checkpointsFile.isFile)
        val id = trace.targetFile.name.removePrefix("danmaku-frame-trace-").removeSuffix(".csv")
        assertEquals("danmaku-frame-trace-$id.timeline.csv", trace.timelineFile.name)
        assertEquals("danmaku-frame-trace-$id.checkpoints.csv", trace.checkpointsFile.name)
        val frameHeader = trace.targetFile.readLines().first { it.startsWith("event,session_id") }
        assertEquals(
            "event,session_id,mode,tick_seq,frame_time_ns,arrival_ns,start_ns,end_ns,paused," +
                "motion_pos_ms,playback_speed,danmaku_speed,visible_count,host_w,host_h,canvas_w,canvas_h," +
                "density,font_scale,stroke_width,display_area,global_offset_ms," +
                "measure_calls,layout_miss,layout_clear,rep_entry_ms,rep_track,rep_x_p,rep_x_phys," +
                "anchor_reset_pending,buffer_grew",
            frameHeader,
            "帧 CSV 31 列 header 不变",
        )
        val timelineHeader = trace.timelineFile.readLines().first { it.startsWith("session_id,marker_seq") }
        assertEquals(
            "session_id,marker_seq,kind,mono_before_ns,mono_after_ns,utc_epoch_second,utc_nano," +
                "tick_seq,position_ms,position_present,speed,speed_present",
            timelineHeader,
            "timeline CSV 12 列 header 不变",
        )
        assertTrue(dir.listFiles()!!.none { it.name.endsWith(".part") }, "无 .part 残留")
    }

    @Test
    fun bufferGrewColumn_onlyOnReallocatingAppend() {
        val dir = tempDir("yanamix-ck-grew-col")
        val trace = newTrace(dir, source = FakeCpuSource(listOf(1L)))
        repeat(80) {
            trace.recordSyntheticTick(frameTimeNanos = it.toLong())
            trace.recordCheckpoint(DanmakuCheckpointKind.TickAfterRecord)
        }
        trace.close()
        trace.exportThread!!.join(20_000)
        val grew = dataRows(trace.checkpointsFile).count { it[13] == "1" }
        assertTrue(grew >= 1, "默认初始容量 64，80 条应至少触发一次扩容标记")
    }
}
