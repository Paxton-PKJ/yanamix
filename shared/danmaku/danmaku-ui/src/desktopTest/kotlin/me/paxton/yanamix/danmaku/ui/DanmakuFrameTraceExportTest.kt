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
import kotlin.test.assertNull
import kotlin.test.assertTrue
import me.paxton.yanamix.danmaku.api.DanmakuDiagnosticLogLevel
import me.paxton.yanamix.danmaku.api.DanmakuDiagnosticLogger

/**
 * 桌面原始帧探针的**导出与默认关闭**回归（desktopTest，仅 JVM）：
 * - 未设置属性 → 工厂返回 null（不创建探针），显式空白/非目录 → 显式抛错不静默回退；
 * - 开启后：合成记录 → `close()` → 后台导出**保留全部行、顺序、独立 UUID 文件名不覆盖、无 .part 残留、无丢尾**，
 *   且记录列（两速度、累计计数器、匿名代表、新增 `anchor_reset_pending`/`buffer_grew`）与输入一致；
 * - `close()` 幂等且只导出一次；**close 之后**晚到的计数/记录回调按「采样范围外」返回，**不改**已导出行/内容；
 * - 同名 `.part` 已存在时**显式失败、绝不覆盖**既有字节，且失败可经 [DanmakuDiagnosticLogger] 观察、不伪装成 complete。
 *
 * 边界：只证明桌面工厂 + 导出文件正确（临时目录、离线文件），**不**创建窗口/正式 profile，**不**采样真实 tick/draw、
 * **不**证明真实帧时间线或 jank（tick/draw 的接线由 commonMain 编译与后续真实运行体现）。等待后台写完成用
 * **join 导出线程**这一显式信号（不靠固定 sleep）；`awaitCsvFiles` 轮询仅为测试隔离，非产品超时。
 */
class DanmakuFrameTraceExportTest {

    private val key = DANMAKU_TRACE_DIR_PROPERTY

    private inline fun withProperty(value: String?, block: () -> Unit) {
        val previous = System.getProperty(key)
        try {
            if (value == null) System.clearProperty(key) else System.setProperty(key, value)
            block()
        } finally {
            if (previous == null) System.clearProperty(key) else System.setProperty(key, previous)
        }
    }

    // 只数**帧 CSV**：同一 session 还会导出 `<同名>.timeline.csv` 的校准 sidecar（见 DanmakuTimelineMarkerTest），
    // 它同属 `.csv` 后缀，若在这里一并计数会把一个 session 误当成两份 capture。
    private fun frameCsvFiles(dir: File): List<File> =
        dir.listFiles { f -> f.name.startsWith("danmaku-frame-trace-") && f.name.endsWith(".csv") && !f.name.endsWith(".timeline.csv") }
            ?.toList() ?: emptyList()

    private fun awaitCsvFiles(dir: File, count: Int): List<File> {
        val deadline = System.nanoTime() + 15_000_000_000L
        var last: List<File> = emptyList()
        while (System.nanoTime() < deadline) {
            last = frameCsvFiles(dir)
            if (last.size >= count) return last
            Thread.sleep(20)
        }
        throw AssertionError("expected >= $count trace csv in $dir but saw ${last.map { it.name }}")
    }

    private fun dataRows(csv: File): List<List<String>> =
        csv.readLines()
            .filter { it.isNotBlank() && !it.startsWith("#") }
            .drop(1) // 表头
            .map { it.split(',') }

    private fun DanmakuFrameTrace.recordSyntheticTick(
        frameTimeNanos: Long = 100L,
        motionPosMs: Double = 16.666667,
        anchorResetPending: Boolean = false,
    ) = recordTick(
        frameTimeNanos = frameTimeNanos, arrivalNanos = 10L, startNanos = 11L, endNanos = 12L,
        paused = false, motionPosMs = motionPosMs, playbackSpeed = 1f, danmakuSpeed = 1f, visibleCount = 0,
        hostWidth = 0f, hostHeight = 0f, canvasWidth = 0f, canvasHeight = 0f, density = 1f, fontScale = 1f,
        strokeWidth = 2f, displayAreaRatio = 1f, globalOffsetMs = 0L, anchorResetPending = anchorResetPending,
    )

    @Test
    fun unsetProperty_returnsNull_noProbe() {
        withProperty(null) {
            assertNull(openDanmakuFrameTrace("BOTH"), "未设置属性时不得创建探针")
        }
    }

    @Test
    fun blankProperty_failsExplicitly_noSilentFallback() {
        withProperty("") {
            assertFailsWith<IllegalArgumentException> { openDanmakuFrameTrace("BOTH") }
        }
        withProperty("   ") {
            assertFailsWith<IllegalArgumentException> { openDanmakuFrameTrace("BOTH") }
        }
    }

    @Test
    fun nonDirectoryProperty_failsExplicitly() {
        val file = Files.createTempFile("yanamix-trace-notdir", ".txt").toFile()
        try {
            withProperty(file.absolutePath) {
                assertFailsWith<IllegalArgumentException> { openDanmakuFrameTrace("BOTH") }
            }
        } finally {
            file.delete()
        }
    }

    @Test
    fun enabled_exportsAllRowsInOrder_noTailLoss_uniqueFile() {
        val dir = Files.createTempDirectory("yanamix-trace").toFile()
        lateinit var trace: DesktopDanmakuFrameTrace
        withProperty(dir.absolutePath) {
            trace = openDanmakuFrameTrace("BOTH")!! as DesktopDanmakuFrameTrace
            // 记录前先有真实测量/layout 事件累计，验证计数器随记录写入。
            trace.onWidthMeasure(); trace.onWidthMeasure(); trace.onLayoutMiss(); trace.onLayoutClear()
            trace.recordSyntheticTick()
            trace.recordDraw(
                arrivalNanos = 13L, startNanos = 14L, endNanos = 20L, paused = true, motionPosMs = 16.666667,
                playbackSpeed = 1.5f, danmakuSpeed = 2f, visibleCount = 5,
                hostWidth = 1920f, hostHeight = 1080f, canvasWidth = 2560f, canvasHeight = 1440f,
                density = 2f, fontScale = 1.25f, strokeWidth = 3f, displayAreaRatio = 0.8f, globalOffsetMs = -500L,
                repEntryTimeMs = 1234L, repTrack = 5, repXP = 1800.5, repXPhysical = 3601f,
            )
            trace.close()
        }
        // join 导出线程（显式完成信号，不靠对文件出现的轮询时序）：帧 CSV 与 sidecar 由同一后台线程先后写出。
        trace.exportThread!!.join(20_000)
        assertFalse(trace.exportThread!!.isAlive)
        val files = frameCsvFiles(dir)
        assertEquals(1, files.size)
        val csv = files[0]
        assertTrue(
            csv.name.startsWith("danmaku-frame-trace-") && csv.name.endsWith(".csv"),
            "独立 UUID 文件名：${csv.name}",
        )
        assertTrue(dir.listFiles()!!.none { it.name.endsWith(".part") }, "导出后不应残留 .part 临时文件")
        assertTrue(trace.timelineFile.isFile, "同 UUID 的 timeline sidecar 一并导出：${trace.timelineFile.name}")

        val rows = dataRows(csv)
        assertEquals(2, rows.size, "全部记录按序保留、无丢尾")
        val tick = rows[0]
        val draw = rows[1]
        assertEquals("tick", tick[0])
        assertEquals("draw", draw[0])
        assertEquals("BOTH", tick[2])
        assertEquals("2", tick[22]); assertEquals("1", tick[23]); assertEquals("1", tick[24]) // 累计计数器
        assertEquals("16.666667", tick[9]) // motion_pos_ms 精确原值
        assertEquals("1.5", draw[10]); assertEquals("2.0", draw[11]) // 播放倍速 vs 弹幕速度
        assertEquals("5", draw[26]); assertEquals("1800.5", draw[27]) // 匿名代表
        assertEquals("0", tick[29]); assertEquals("0", tick[30]) // anchor_reset_pending=false；首条不扩容
        assertEquals("0", draw[29]); assertEquals("0", draw[30]) // draw 复用最近 tick 的 false；仍不扩容
        assertTrue(csv.name.contains(tick[1]), "文件名含该 session 的 id（tick[1]=${tick[1]}）")
    }

    @Test
    fun twoSessions_distinctFiles_notOverwritten() {
        val dir = Files.createTempDirectory("yanamix-trace-two").toFile()
        val traces = mutableListOf<DesktopDanmakuFrameTrace>()
        withProperty(dir.absolutePath) {
            repeat(2) { i ->
                val trace = openDanmakuFrameTrace("CLOCK")!! as DesktopDanmakuFrameTrace
                trace.recordSyntheticTick(frameTimeNanos = 100L + i, motionPosMs = i.toDouble())
                trace.close()
                traces += trace
            }
        }
        traces.forEach { it.exportThread!!.join(20_000); assertFalse(it.exportThread!!.isAlive) }
        val files = frameCsvFiles(dir)
        assertEquals(2, files.size)
        assertEquals(2, files.map { it.name }.toSet().size, "两份独立 UUID 文件名互不覆盖")
        for (file in files) {
            assertEquals(1, dataRows(file).size)
            assertEquals("CLOCK", dataRows(file)[0][2])
        }
        assertEquals(2, traces.map { it.timelineFile.name }.toSet().size, "两份 sidecar 也各自独立命名")
    }

    @Test
    fun afterClose_lateHooksAndRecords_doNotChangeExportedRows_closeIdempotent() {
        val dir = Files.createTempDirectory("yanamix-trace-closed").toFile()
        withProperty(dir.absolutePath) {
            val trace = openDanmakuFrameTrace("BOTH")!! as DesktopDanmakuFrameTrace
            // close 前：一次真实测量计数 + 一行 tick + 一行 draw。
            trace.onWidthMeasure()
            trace.recordSyntheticTick(frameTimeNanos = 111L)
            trace.recordDraw(
                arrivalNanos = 13L, startNanos = 14L, endNanos = 20L, paused = false, motionPosMs = 16.0,
                playbackSpeed = 1f, danmakuSpeed = 1f, visibleCount = 1,
                hostWidth = 100f, hostHeight = 100f, canvasWidth = 100f, canvasHeight = 100f,
                density = 1f, fontScale = 1f, strokeWidth = 0f, displayAreaRatio = 1f, globalOffsetMs = 0L,
                repEntryTimeMs = 0L, repTrack = -1, repXP = 0.0, repXPhysical = 0f,
            )
            trace.close()
            // 采样生命周期已结束：以下晚到回调在采样范围外，不得改已封存 rows/内容。
            trace.onWidthMeasure(); trace.onLayoutMiss(); trace.onLayoutClear()
            trace.recordSyntheticTick(frameTimeNanos = 999L)
            trace.recordDraw(
                arrivalNanos = 1L, startNanos = 1L, endNanos = 1L, paused = true, motionPosMs = 999.0,
                playbackSpeed = 9f, danmakuSpeed = 9f, visibleCount = 9,
                hostWidth = 9f, hostHeight = 9f, canvasWidth = 9f, canvasHeight = 9f,
                density = 9f, fontScale = 9f, strokeWidth = 9f, displayAreaRatio = 9f, globalOffsetMs = 9L,
                repEntryTimeMs = 9L, repTrack = 9, repXP = 9.0, repXPhysical = 9f,
            )
            trace.close() // 幂等：不重复导出
            val writer = trace.exportThread!!
            writer.join(10_000)
            assertFalse(writer.isAlive, "导出线程应已结束（显式 join 信号）")
        }
        val files = awaitCsvFiles(dir, 1)
        assertEquals(1, files.size, "close 幂等：只导出一份")
        val rows = dataRows(files.single())
        assertEquals(2, rows.size, "close 后晚到的记录不得追加到导出行")
        assertEquals("111", rows[0][4]) // 仍是 close 前的 tick frame_time（晚到的 999 未写入）
        assertEquals("1", rows[0][22]) // 累计计数器只含 close 前的 1 次测量
    }

    @Test
    fun partCollision_isNotOverwritten_exportFailsVisibly_targetUntouched() {
        val dir = Files.createTempDirectory("yanamix-trace-part").toFile()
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
        withProperty(dir.absolutePath) {
            val trace = openDanmakuFrameTrace("BOTH", logger = logger)!! as DesktopDanmakuFrameTrace
            // 预置同名 .part（模拟既有残留）：导出须以 CREATE_NEW **显式失败**，绝不覆盖既有字节。
            val part = File(trace.targetFile.parentFile, trace.targetFile.name + ".part")
            part.writeText("PRESERVED-BYTES")
            trace.recordSyntheticTick()
            trace.close()
            val writer = trace.exportThread!!
            writer.join(10_000)
            assertFalse(writer.isAlive)
            assertEquals("PRESERVED-BYTES", part.readText(), "既有 .part 字节不得被覆盖")
            assertFalse(trace.targetFile.exists(), "导出失败时不得生成目标 CSV")
        }
        val failureLog = logged.firstOrNull { entry ->
            entry.level == DanmakuDiagnosticLogLevel.Error &&
                entry.tag == "DanmakuFrameTrace" &&
                entry.message.contains("Frame trace export failed")
        }
        assertNotNull(failureLog, "失败必须可见（经 DanmakuDiagnosticLogger 记录失败）; logged=$logged")
        assertIs<FileAlreadyExistsException>(failureLog.cause, "冲突失败须附带文件已存在异常; cause=${failureLog.cause}")
        assertTrue(
            logged.none { it.message.contains("Frame trace export complete") },
            "导出失败不得冒充成功; logged=$logged",
        )
    }
}
