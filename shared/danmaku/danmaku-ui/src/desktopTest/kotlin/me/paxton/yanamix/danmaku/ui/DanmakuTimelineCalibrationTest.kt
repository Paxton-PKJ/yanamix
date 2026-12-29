package me.paxton.yanamix.danmaku.ui

import java.io.File
import java.nio.file.Files
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * 时间线校准**判读规则**的离线回归（纯数据，**不**启动 GUI / native 媒体、**无**墙钟忙轮询）。
 *
 * 覆盖：sidecar 严格解析（未知枚举名/坏有值位/错表头一律抛错）、必须的开/关边界、负/反向/乱序单调时间、
 * 完整 UTC **数字**旁证（但不以它倒退拒绝关联）、JFR marker 的 UUID 与 marker_seq 身份对齐、kind 交叉核对、
 * JFR 反序拒绝，以及用**配对 JFR marker 自身的 `startTime`** 与单调区间求交（而非固定 ms 容差、也非 sidecar
 * 的 Instant）判定的两时钟绑定。
 */
class DanmakuTimelineCalibrationTest {

    private val baseOffset = 1_700_000_000_000_000_000L // jfrUtc − mono 的参照偏移
    private val session = "11111111-2222-3333-4444-555555555555"

    /**
     * 造一条 sidecar marker。[offset] 只用来把其 `Instant.now` 旁证写成 `monoBefore + offset`；
     * 真正决定校准偏移区间的是配对的 JFR marker 的 `startTime`（见 [jfr]）。
     */
    private fun row(
        seq: Long,
        kind: DanmakuPlaybackDiagnosticEvent,
        monoBefore: Long,
        monoAfter: Long,
        offset: Long = baseOffset,
        sessionId: String = session,
        tickSeq: Long = 0,
        positionMs: Long? = null,
        speed: Float? = null,
    ): TimelineMarkerRow {
        val utcNs = monoBefore + offset
        return TimelineMarkerRow(
            sessionId = sessionId,
            markerSeq = seq,
            kind = kind,
            monoBeforeNs = monoBefore,
            monoAfterNs = monoAfter,
            utcEpochSecond = utcNs / 1_000_000_000L,
            utcNano = (utcNs % 1_000_000_000L).toInt(),
            tickSeq = tickSeq,
            positionMs = positionMs,
            speed = speed,
        )
    }

    /** 与 [row] 配对的 JFR marker：`startTime = monoBefore + jfrOffset`（默认与 [row] 的旁证同源）。 */
    private fun jfr(row: TimelineMarkerRow, jfrOffset: Long = baseOffset): JfrTraceMarkerRow {
        val utcNs = row.monoBeforeNs + jfrOffset
        return JfrTraceMarkerRow(
            sessionId = row.sessionId,
            markerSeq = row.markerSeq,
            kindOrdinal = row.kind.ordinal,
            startTime = Instant.ofEpochSecond(utcNs / 1_000_000_000L, utcNs % 1_000_000_000L),
        )
    }

    private fun okRows() = listOf(
        row(1, DanmakuPlaybackDiagnosticEvent.TraceOpened, 1_000, 1_200),
        row(2, DanmakuPlaybackDiagnosticEvent.StatePlaying, 2_000, 2_300),
        row(3, DanmakuPlaybackDiagnosticEvent.TraceClosed, 3_000, 3_400),
    )

    private fun reject(markers: List<TimelineMarkerRow>, jfrMarkers: List<JfrTraceMarkerRow>) =
        assertIs<CalibrationOutcome.Rejected>(DanmakuTimelineCalibration.calibrate(markers, jfrMarkers)).reason

    @Test
    fun validSample_isAcceptedWithAnExactObservationWindow() {
        val markers = okRows()
        val outcome = DanmakuTimelineCalibration.calibrate(markers, markers.map { jfr(it) })
        val ok = assertIs<CalibrationOutcome.Ok>(outcome)
        assertEquals(session, ok.sessionId)
        assertEquals(1L, ok.firstMarkerSeq)
        assertEquals(3L, ok.lastMarkerSeq)
        assertEquals(3, ok.markerCount)
        // 每条的偏移区间是 [offset − (mono 宽度), offset]；交集下界 = offset − min(宽度) = offset − 200。
        assertEquals(baseOffset - 200, ok.offsetLowNs)
        assertEquals(baseOffset, ok.offsetHighNs)
        assertEquals(200, ok.uncertaintyNs)
        // 首/末 UTC 取**匹配 JFR marker 的 startTime**（jfrUtc = monoBefore + offset），不是 sidecar 的 Instant 字段。
        assertEquals(1_000 + baseOffset, ok.firstUtcNs)
        assertEquals(3_000 + baseOffset, ok.lastUtcNs)
    }

    @Test
    fun sidecarWallClockAnomaly_doesNotBreakTheJfrBinding() {
        // 原观测：sidecar 的 Instant.now 旁证倒退 1ns（真机系统时钟粗粒度/小幅回摆）。
        // 新规则：JFR stamp 与 mono 不变，只有未校准的 Instant 旁证异常 —— 必须**成功关联**，不以它拒绝。
        val first = row(1, DanmakuPlaybackDiagnosticEvent.TraceOpened, 1_000, 1_200)
        val second = row(2, DanmakuPlaybackDiagnosticEvent.TraceClosed, 2_000, 2_300)
            .copy(utcEpochSecond = first.utcEpochSecond, utcNano = first.utcNano - 1)
        assertEquals(first.utcNs - 1, second.utcNs, "原观测保留：sidecar 的 Instant 旁证确实倒退了 1ns")

        val ok = assertIs<CalibrationOutcome.Ok>(
            DanmakuTimelineCalibration.calibrate(listOf(first, second), listOf(jfr(first), jfr(second))),
        )
        assertEquals(first.utcNs - 1, second.utcNs)
        assertEquals(1_000 + baseOffset, ok.firstUtcNs)
        assertEquals(2_000 + baseOffset, ok.lastUtcNs)
    }

    @Test
    fun sidecarWallClockForwardJump_isAlsoAccepted() {
        // 对称观测：只有 sidecar 的 Instant 前跳 5 秒，JFR stamp 不变 —— 仍须成功关联。
        val first = row(1, DanmakuPlaybackDiagnosticEvent.TraceOpened, 1_000, 1_200)
        val second = row(2, DanmakuPlaybackDiagnosticEvent.TraceClosed, 2_000, 2_300)
            .copy(utcEpochSecond = first.utcEpochSecond + 5, utcNano = first.utcNano)
        assertIs<CalibrationOutcome.Ok>(
            DanmakuTimelineCalibration.calibrate(listOf(first, second), listOf(jfr(first), jfr(second))),
        )
    }

    @Test
    fun fewerThanTwoMarkers_isRejected() {
        assertTrue(reject(listOf(okRows()[0]), emptyList()).contains("fewer than two"))
    }

    @Test
    fun missingOpeningBoundary_isRejected() {
        val markers = listOf(
            row(1, DanmakuPlaybackDiagnosticEvent.StatePlaying, 1_000, 1_200),
            row(2, DanmakuPlaybackDiagnosticEvent.TraceClosed, 2_000, 2_300),
        )
        assertTrue(reject(markers, markers.map { jfr(it) }).contains("missing opening boundary"))
    }

    @Test
    fun missingClosingBoundary_isRejected() {
        val markers = listOf(
            row(1, DanmakuPlaybackDiagnosticEvent.TraceOpened, 1_000, 1_200),
            row(2, DanmakuPlaybackDiagnosticEvent.StatePlaying, 2_000, 2_300),
        )
        assertTrue(reject(markers, markers.map { jfr(it) }).contains("missing closing boundary"))
    }

    @Test
    fun negativeMonotonicTime_isRejected() {
        val markers = listOf(
            row(1, DanmakuPlaybackDiagnosticEvent.TraceOpened, -5, 1_200),
            row(2, DanmakuPlaybackDiagnosticEvent.TraceClosed, 2_000, 2_300),
        )
        assertTrue(reject(markers, markers.map { jfr(it) }).contains("negative monotonic time"))
    }

    @Test
    fun reversedMonotonicInterval_isRejected() {
        val markers = listOf(
            row(1, DanmakuPlaybackDiagnosticEvent.TraceOpened, 1_000, 900),
            row(2, DanmakuPlaybackDiagnosticEvent.TraceClosed, 2_000, 2_300),
        )
        assertTrue(reject(markers, markers.map { jfr(it) }).contains("reversed"))
    }

    @Test
    fun nonIncreasingMarkerSeq_isRejected() {
        val markers = listOf(
            row(2, DanmakuPlaybackDiagnosticEvent.TraceOpened, 1_000, 1_200),
            row(2, DanmakuPlaybackDiagnosticEvent.TraceClosed, 2_000, 2_300),
        )
        assertTrue(reject(markers, markers.map { jfr(it) }).contains("not strictly increasing"))
    }

    @Test
    fun monotonicTimeOutOfOrderAcrossMarkers_isRejected() {
        val markers = listOf(
            row(1, DanmakuPlaybackDiagnosticEvent.TraceOpened, 3_000, 3_400),
            row(2, DanmakuPlaybackDiagnosticEvent.TraceClosed, 2_000, 2_300),
        )
        assertTrue(reject(markers, markers.map { jfr(it) }).contains("out of order"))
    }

    @Test
    fun jfrStampInconsistentWithMonotonicBracket_isRejected() {
        // 真正的两时钟不相交：第 3 条的 JFR stamp 前跳 5 秒（而 mono 正常推进），精确区间求交直接判空。
        // 任何固定 ms 容差都量不出来；拒绝信息不擅自判成系统 UTC 跳变。
        val markers = okRows()
        val jfrRows = listOf(
            jfr(markers[0]),
            jfr(markers[1]),
            jfr(markers[2], jfrOffset = baseOffset + 5_000_000_000L),
        )
        val reason = reject(markers, jfrRows)
        assertTrue(reason.contains("do not yield a common"), reason)
        assertTrue(reason.contains("NOT automatically a system UTC jump"), reason)
    }

    @Test
    fun jfrMarkerOrderDisagreesWithSidecarSequence_isRejected() {
        // JFR marker 按**自身 startTime** 排序后与 sidecar 的 marker_seq 顺序不一致 → 拒绝。
        val markers = okRows()
        val jfrRows = listOf(
            jfr(markers[0]),
            jfr(markers[1], jfrOffset = baseOffset - 1_000_000L),
            jfr(markers[2]),
        )
        assertTrue(reject(markers, jfrRows).contains("JFR marker order disagrees"))
    }

    @Test
    fun noJfrMarkerForTheSession_isRejected() {
        val markers = okRows()
        assertTrue(reject(markers, emptyList()).contains("no yanamix.DanmakuTraceMarker"))
        assertTrue(
            reject(markers, markers.map { jfr(it).copy(sessionId = "some-other-uuid") })
                .contains("no yanamix.DanmakuTraceMarker"),
            "缺本 session 的 JFR marker（抓错文件/未启用自定义事件）必须拒绝",
        )
    }

    @Test
    fun missingJfrMarkerForOneSeq_isRejected() {
        val markers = okRows()
        assertTrue(reject(markers, markers.drop(1).map { jfr(it) }).contains("no JFR marker for marker_seq=1"))
    }

    @Test
    fun duplicateJfrMarkerSeq_isRejected() {
        val markers = okRows()
        val dup = markers.map { jfr(it) } + jfr(markers[1])
        assertTrue(reject(markers, dup).contains("duplicate JFR markerSeq"))
    }

    @Test
    fun kindMismatch_isRejected() {
        val markers = okRows()
        val swapped = markers.map { if (it.markerSeq == 2L) jfr(it).copy(kindOrdinal = 0) else jfr(it) }
        assertTrue(reject(markers, swapped).contains("kind mismatch"))
    }

    @Test
    fun mixedSessionIdsInSidecar_areRejected() {
        val markers = listOf(
            row(1, DanmakuPlaybackDiagnosticEvent.TraceOpened, 1_000, 1_200),
            row(2, DanmakuPlaybackDiagnosticEvent.TraceClosed, 2_000, 2_300, sessionId = "other"),
        )
        assertTrue(reject(markers, markers.map { jfr(it) }).contains("mixes session_id"))
    }

    @Test
    fun parseSidecar_roundTripsAWrittenFile_andCarriesPresentFlags() {
        val buffer = DanmakuTimelineBuffer()
        buffer.append(1, DanmakuPlaybackDiagnosticEvent.TraceOpened.ordinal, 10, 20, 1_700_000_000, 1, 0, null, null)
        buffer.append(2, DanmakuPlaybackDiagnosticEvent.SeekCompleted.ordinal, 30, 40, 1_700_000_001, 7, 5, 42_000L, null)
        buffer.append(3, DanmakuPlaybackDiagnosticEvent.SpeedChanged.ordinal, 50, 60, 1_700_000_002, 8, 5, null, 1.5f)
        buffer.append(4, DanmakuPlaybackDiagnosticEvent.TraceClosed.ordinal, 70, 80, 1_700_000_003, 9, 5, null, null)
        val file = Files.createTempFile("yanamix-sidecar", ".timeline.csv").toFile()
        file.writeText(StringBuilder().also { buffer.appendCsv(it, session) }.toString())

        val rows = DanmakuTimelineCalibration.parseSidecar(file)
        assertEquals(4, rows.size)
        assertEquals(session, rows[0].sessionId)
        assertEquals(DanmakuPlaybackDiagnosticEvent.TraceOpened, rows[0].kind)
        assertEquals(null, rows[0].positionMs)
        assertEquals(42_000L, rows[1].positionMs)
        assertEquals(null, rows[1].speed)
        assertEquals(1.5f, rows[2].speed)
        assertEquals(null, rows[2].positionMs)
        assertEquals(1_700_000_003L * 1_000_000_000L + 9, rows[3].utcNs)
    }

    @Test
    fun parseSidecar_rejectsUnknownKind_badPresentFlag_andHeaderMismatch() {
        val good = StringBuilder().also {
            DanmakuTimelineBuffer().apply {
                append(1, DanmakuPlaybackDiagnosticEvent.TraceOpened.ordinal, 10, 20, 1, 1, 0, null, null)
            }.appendCsv(it, session)
        }.toString()

        val unknownKind = Files.createTempFile("yanamix-sidecar-bad", ".csv").toFile()
        unknownKind.writeText(good.replace("TraceOpened", "NotAnEvent"))
        assertFailsWith<IllegalArgumentException> { DanmakuTimelineCalibration.parseSidecar(unknownKind) }

        val badFlag = Files.createTempFile("yanamix-sidecar-flag", ".csv").toFile()
        badFlag.writeText(good.replace(",0,0,0.0,0\n", ",0,2,0.0,0\n"))
        assertFailsWith<IllegalArgumentException> { DanmakuTimelineCalibration.parseSidecar(badFlag) }

        val badHeader = Files.createTempFile("yanamix-sidecar-header", ".csv").toFile()
        badHeader.writeText(good.replace("session_id,marker_seq", "sid,marker_seq"))
        assertFailsWith<IllegalArgumentException> { DanmakuTimelineCalibration.parseSidecar(badHeader) }
    }

    @Test
    fun parseSidecar_rejectsAStaleThirteenColumnHeader() {
        // 旧的 13 列（含 utc_slack_ns）临时版与新 12 列不兼容：header 不同必须显式拒绝，不静默迁移。
        val legacy = Files.createTempFile("yanamix-sidecar-legacy", ".csv").toFile()
        legacy.writeText(
            "# legacy 13-column sidecar\n" +
                "session_id,marker_seq,kind,mono_before_ns,mono_after_ns,utc_epoch_second,utc_nano,utc_slack_ns," +
                "tick_seq,position_ms,position_present,speed,speed_present\n" +
                "$session,1,TraceOpened,10,20,1,1,0,0,0,0,0.0,0\n",
        )
        assertFailsWith<IllegalArgumentException> { DanmakuTimelineCalibration.parseSidecar(legacy) }
    }

    @Test
    fun calibrateFiles_readsBothArtifactsFromDisk() {
        // 仅证明文件读取路径（无 JFR 文件时明确拒绝），不涉及真实录制。
        val sidecar = File.createTempFile("yanamix-sidecar-files", ".timeline.csv")
        val buffer = DanmakuTimelineBuffer()
        buffer.append(1, DanmakuPlaybackDiagnosticEvent.TraceOpened.ordinal, 10, 20, 1_700_000_000, 1, 0, null, null)
        buffer.append(2, DanmakuPlaybackDiagnosticEvent.TraceClosed.ordinal, 30, 40, 1_700_000_001, 2, 0, null, null)
        sidecar.writeText(StringBuilder().also { buffer.appendCsv(it, session) }.toString())
        val emptyJfr = File.createTempFile("yanamix-empty", ".jfr")
        // 非 JFR 字节：要么读取显式抛错，要么被判定 Rejected；绝不静默当成「有 marker」而返回 Ok。
        val result = runCatching { DanmakuTimelineCalibration.calibrateFiles(sidecar, emptyJfr) }
        assertTrue(
            result.isFailure || result.getOrNull() is CalibrationOutcome.Rejected,
            "非 JFR 文件不得被静默当成有效 marker 列表，got ${result.getOrNull()}",
        )
    }
}
