package me.paxton.yanamix.danmaku.ui

import java.io.File
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import jdk.jfr.Enabled
import jdk.jfr.Event
import jdk.jfr.FlightRecorder
import jdk.jfr.Name
import jdk.jfr.Recording
import jdk.jfr.StackTrace
import jdk.jfr.consumer.RecordingFile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import me.paxton.yanamix.danmaku.api.DanmakuDiagnosticLogLevel
import me.paxton.yanamix.danmaku.api.DanmakuDiagnosticLogger

/**
 * 受控 **JFR 录制 + RecordingFile** 往返回归（桌面，**不**启动 GUI / native 媒体、不碰正式 profile）：
 * - 真跑一次 [DesktopDanmakuFrameTrace]：打开/播放事件/关闭各写一条 marker，`close()` 后台导出 sidecar；
 * - 用 `jdk.jfr.Recording` 真录、`RecordingFile` 真读，核对自定义事件 `yanamix.DanmakuTraceMarker` 的
 *   `sessionId` / `markerSeq` / `kind` 与 sidecar 一一对应（不只比对合成字符串）；
 * - 复核 sidecar 的 `marker_seq` 严格递增、`mono_before ≤ mono_after`、完整 UTC（秒+纳秒）与 position/speed
 *   的**有值位**；
 * - `create` 语义拒绝覆盖、关闭后晚到记录不落盘、以及「设置可先于事件类注册生效」的 JFR 行为。
 */
class DanmakuTimelineMarkerTest {

    private val session = "abcdefab-1234-5678-9abc-def012345678"

    private fun tempDir(prefix: String): File = Files.createTempDirectory(prefix).toFile()

    private fun newTrace(
        dir: File,
        sessionId: String = session,
        logger: DanmakuDiagnosticLogger = DanmakuDiagnosticLogger.Noop,
    ): DesktopDanmakuFrameTrace =
        DesktopDanmakuFrameTrace(
            targetFile = File(dir, "danmaku-frame-trace-$sessionId.csv"),
            sessionId = sessionId,
            modeName = "BOTH",
            logger = logger,
        )

    @Test
    fun jfrRecordingAndSidecar_agreeOnSessionSeqKindClocksAndPresentFlags() {
        val dir = tempDir("yanamix-timeline-roundtrip")
        val recording = Recording()
        recording.enable(DANMAKU_TRACE_MARKER_EVENT_NAME)
        recording.start()

        val trace = newTrace(dir)
        trace.recordPlaybackDiagnostic(DanmakuPlaybackDiagnosticEvent.StateLoading, null, null)
        trace.recordPlaybackDiagnostic(DanmakuPlaybackDiagnosticEvent.StatePlaying, null, null)
        trace.recordPlaybackDiagnostic(DanmakuPlaybackDiagnosticEvent.SeekCompleted, 42_000L, null)
        trace.recordPlaybackDiagnostic(DanmakuPlaybackDiagnosticEvent.SpeedChanged, null, 1.5f)
        trace.close()
        trace.exportThread!!.join(20_000)
        assertFalse(trace.exportThread!!.isAlive, "导出线程须结束（显式 join 信号，不靠固定 sleep）")

        recording.stop()
        val jfr = File(dir, "session.jfr")
        recording.dump(jfr.toPath())

        // ---- sidecar ----
        assertTrue(trace.timelineFile.isFile, "sidecar 必须导出：${trace.timelineFile}")
        assertEquals(
            "danmaku-frame-trace-$session.timeline.csv",
            trace.timelineFile.name,
            "sidecar 名须与帧 CSV 同 UUID",
        )
        val rows = DanmakuTimelineCalibration.parseSidecar(trace.timelineFile)
        assertEquals(6, rows.size, "TraceOpened + 4 个播放边界 + TraceClosed")
        assertEquals(
            listOf(
                DanmakuPlaybackDiagnosticEvent.TraceOpened,
                DanmakuPlaybackDiagnosticEvent.StateLoading,
                DanmakuPlaybackDiagnosticEvent.StatePlaying,
                DanmakuPlaybackDiagnosticEvent.SeekCompleted,
                DanmakuPlaybackDiagnosticEvent.SpeedChanged,
                DanmakuPlaybackDiagnosticEvent.TraceClosed,
            ),
            rows.map { it.kind },
        )
        rows.forEachIndexed { i, r ->
            assertEquals(session, r.sessionId)
            assertEquals((i + 1).toLong(), r.markerSeq, "marker_seq 从 1 起严格递增")
            assertTrue(r.monoBeforeNs >= 0 && r.monoAfterNs >= 0, "mono 不得为负")
            assertTrue(r.monoBeforeNs <= r.monoAfterNs, "mono_before <= mono_after")
            assertTrue(r.utcEpochSecond > 1_600_000_000L, "完整 UTC 秒（真实墙钟）：${r.utcEpochSecond}")
            assertTrue(r.utcNano in 0 until 1_000_000_000, "utc_nano 落在 [0,1e9)：${r.utcNano}")
        }
        // 有值位：state 事件不臆造位置/倍速；SeekCompleted 带位置；SpeedChanged 带倍速。
        assertNull(rows[1].positionMs); assertNull(rows[1].speed)
        assertEquals(42_000L, rows[3].positionMs); assertNull(rows[3].speed)
        assertNull(rows[4].positionMs); assertEquals(1.5f, rows[4].speed)

        // ---- JFR ----
        val jfrMarkers = DanmakuTimelineCalibration.readJfrMarkers(jfr).filter { it.sessionId == session }
        assertEquals(6, jfrMarkers.size, "JFR 必须录到全部 6 条 marker（含 TraceOpened/TraceClosed）")
        assertEquals((1L..6L).toList(), jfrMarkers.map { it.markerSeq })
        assertEquals(
            rows.map { it.kind.ordinal },
            jfrMarkers.map { it.kindOrdinal },
            "JFR kind ordinal 必须与 sidecar 的枚举名一致",
        )

        // ---- 校准 ----
        val outcome = DanmakuTimelineCalibration.calibrate(rows, DanmakuTimelineCalibration.readJfrMarkers(jfr))
        val ok = assertIs<CalibrationOutcome.Ok>(outcome)
        assertEquals(session, ok.sessionId)
        assertEquals(6, ok.markerCount)
        assertTrue(ok.offsetHighNs >= ok.offsetLowNs)
        assertTrue(ok.uncertaintyNs >= 0)
        // 两时钟绑定用**配对 JFR marker 自身的 startTime**：首/末 UTC 必须等于对应 JFR marker 的 UTC，
        // 不是 sidecar 的 Instant.now 字段；且 6 条 JFR-stamp↔mono 区间确实交出非空交集（否则上面断言 Ok 即失败）。
        assertEquals(jfrMarkers.first().utcNs, ok.firstUtcNs)
        assertEquals(jfrMarkers.last().utcNs, ok.lastUtcNs)
    }

    @Test
    fun markerEventType_carriesOurFieldsAndIsDisabledByDefault() {
        // 触发注册（构造 trace），再检查 JFR 元数据里确有我们的三个字段、且默认关闭。
        val dir = tempDir("yanamix-timeline-meta")
        val trace = newTrace(dir)
        trace.close()
        trace.exportThread!!.join(20_000)
        val type = FlightRecorder.getFlightRecorder().eventTypes.first { it.name == DANMAKU_TRACE_MARKER_EVENT_NAME }
        val fieldNames = type.fields.map { it.name }
        assertTrue(fieldNames.containsAll(listOf("sessionId", "markerSeq", "kind")), "字段可见：$fieldNames")
        assertFalse(type.isEnabled, "自定义 marker 事件必须默认关闭（只由新 JFC 打开）")
    }

    @Test
    fun afterClose_lateDiagnosticIsIgnoredAndBufferIsFrozen() {
        val dir = tempDir("yanamix-timeline-closed")
        val trace = newTrace(dir)
        trace.recordPlaybackDiagnostic(DanmakuPlaybackDiagnosticEvent.StatePlaying, null, null)
        assertEquals(2, trace.timelineRowCount, "TraceOpened + StatePlaying")
        trace.close()
        trace.exportThread!!.join(20_000)
        val rowsAfterClose = DanmakuTimelineCalibration.parseSidecar(trace.timelineFile).size
        assertEquals(3, rowsAfterClose, "TraceOpened + StatePlaying + TraceClosed")
        assertEquals(3, trace.timelineRowCount)

        // close 之后晚到的播放边界在采样范围外：不得写入已封存缓冲。
        trace.recordPlaybackDiagnostic(DanmakuPlaybackDiagnosticEvent.SeekCompleted, 1L, 1f)
        trace.recordPlaybackDiagnostic(DanmakuPlaybackDiagnosticEvent.TraceClosed, null, null)

        assertEquals(3, trace.timelineRowCount, "关闭后晚到记录不得写缓冲")
        assertEquals(rowsAfterClose, DanmakuTimelineCalibration.parseSidecar(trace.timelineFile).size)
    }

    @Test
    fun existingSidecar_isNeverOverwritten_exportFailsVisibly() {
        val dir = tempDir("yanamix-timeline-nooverwrite")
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
        val trace = newTrace(dir, logger = logger)
        // 预置同名 sidecar（模拟既有一份 capture）：导出必须拒绝覆盖，且失败可见。
        trace.timelineFile.writeText("PRESERVED-SIDECAR-BYTES")

        trace.recordPlaybackDiagnostic(DanmakuPlaybackDiagnosticEvent.StatePlaying, null, null)
        trace.close()
        trace.exportThread!!.join(20_000)
        assertFalse(trace.exportThread!!.isAlive)
        assertEquals("PRESERVED-SIDECAR-BYTES", trace.timelineFile.readText(), "既有字节不得被覆盖")
        val failureLog = logged.firstOrNull { entry ->
            entry.level == DanmakuDiagnosticLogLevel.Error &&
                entry.tag == "DanmakuFrameTrace" &&
                entry.message.contains("Timeline sidecar export failed")
        }
        assertNotNull(failureLog, "sidecar 导出失败必须可见（DanmakuDiagnosticLogger）; logged=$logged")
        assertIs<FileAlreadyExistsException>(failureLog.cause, "冲突失败须附带文件已存在异常; cause=${failureLog.cause}")
        assertTrue(
            logged.none { it.message.contains("Timeline sidecar export complete") },
            "导出失败不得冒充成功; logged=$logged",
        )
        // 帧 CSV 与 sidecar 独立成败：帧 CSV 仍照常写出。
        assertTrue(trace.targetFile.isFile, "帧 CSV 不受 sidecar 冲突影响")
    }

    @Test
    fun withoutAnyJfrRecording_sidecarStillExportsAndCalibrationRejects() {
        val dir = tempDir("yanamix-timeline-nojfr")
        val trace = newTrace(dir)
        trace.recordPlaybackDiagnostic(DanmakuPlaybackDiagnosticEvent.StatePlaying, null, null)
        trace.close()
        trace.exportThread!!.join(20_000)

        val rows = DanmakuTimelineCalibration.parseSidecar(trace.timelineFile)
        assertEquals(3, rows.size, "无 JFR 录制时 sidecar 仍完整导出（事实可导出）")
        val rejected = assertIs<CalibrationOutcome.Rejected>(
            DanmakuTimelineCalibration.calibrate(rows, emptyList()),
        )
        assertTrue(rejected.reason.contains("no $DANMAKU_TRACE_MARKER_EVENT_NAME"), "缺 JFR marker 时必须拒绝关联")
    }

    @Test
    fun eventSetting_takesEffectWhenTheClassIsRegisteredAfterTheRecordingStarts() {
        // 用一个**从不被生产代码注册**的事件类，证明「录制已开始后才注册事件类，settings 仍生效」。
        val recording = Recording()
        recording.enable(LATE_REGISTERED_MARKER_EVENT_NAME)
        recording.start()
        FlightRecorder.register(LateRegisteredMarkerEvent::class.java) // 注册发生在 start() 之后

        val event = LateRegisteredMarkerEvent()
        event.value = 7L
        event.begin()
        event.commit()
        recording.stop()

        val jfr = File.createTempFile("yanamix-late-registered", ".jfr")
        recording.dump(jfr.toPath())
        val events = RecordingFile.readAllEvents(jfr.toPath())
            .filter { it.eventType.name == LATE_REGISTERED_MARKER_EVENT_NAME }
        assertEquals(1, events.size, "注册在 start() 之后，settings 仍须生效")
        assertEquals(7L, events[0].getLong("value"))
    }
}

private const val LATE_REGISTERED_MARKER_EVENT_NAME = "yanamix.test.LateRegisteredMarker"

@Name(LATE_REGISTERED_MARKER_EVENT_NAME)
@Enabled(false)
@StackTrace(false)
internal class LateRegisteredMarkerEvent : Event() {
    @JvmField
    var value: Long = 0L
}
