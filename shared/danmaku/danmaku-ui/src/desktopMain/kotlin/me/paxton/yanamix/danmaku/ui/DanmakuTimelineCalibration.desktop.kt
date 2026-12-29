package me.paxton.yanamix.danmaku.ui

import java.io.File
import java.time.Instant
import jdk.jfr.consumer.RecordingFile

/**
 * 时间线 sidecar 的一条 marker（离线读取结果）。`positionMs` / `speed` 为 null 表示 sidecar 的有值位为 0
 * （该事件未携带该量）——**不**伪成真实 0。
 */
internal data class TimelineMarkerRow(
    val sessionId: String,
    val markerSeq: Long,
    val kind: DanmakuPlaybackDiagnosticEvent,
    val monoBeforeNs: Long,
    val monoAfterNs: Long,
    /** `Instant.now` 旁证：完整 UTC 秒（**不**参与偏移推导，见 [utcNs]）。 */
    val utcEpochSecond: Long,
    /** `Instant.now` 旁证：完整 UTC 纳秒段。 */
    val utcNano: Int,
    val tickSeq: Long,
    val positionMs: Long?,
    val speed: Float?,
) {
    /**
     * 完整 UTC 纳秒（epochSecond × 1e9 + nano）——`Instant.now` 的**记录旁证**。其精度 / OS 更新机制未校准，
     * **不**用于推导 `utc − mono` 偏移（偏移只由配对的 JFR marker `startTime` 与 [monoBeforeNs]/[monoAfterNs]
     * 决定）。保留仅为人工核对与原始观测可追溯。
     */
    val utcNs: Long get() = utcEpochSecond * 1_000_000_000L + utcNano
}

/** 从 JFR 录制里读回的一条 `yanamix.DanmakuTraceMarker`。 */
internal data class JfrTraceMarkerRow(
    val sessionId: String,
    val markerSeq: Long,
    val kindOrdinal: Int,
    /** JFR marker **自身**的时间戳（`event.startTime`）——校准绑定两时钟的**唯一**依据。 */
    val startTime: Instant,
) {
    /** JFR marker 自身时间戳的完整纳秒（JFR 的 UTC 原 stamp，**不是** sidecar 的 `Instant.now`）。 */
    val utcNs: Long get() = startTime.epochSecond * 1_000_000_000L + startTime.nano
}

/** [DanmakuTimelineCalibration.calibrate] 的判定结果。拒绝一律给出显式原因，**不**静默兜底。 */
internal sealed interface CalibrationOutcome {
    /**
     * 通过：所有 marker 的 `jfrUtc − mono` 偏移区间（每条由**配对 JFR marker 的 `startTime`** 与本行的单调区间
     * 夹出）**相交**，给出该观察窗口。
     *
     * 窗口只表示「所有采样到的 marker 与同一个偏移自洽」，**不**保证首末 marker 之间绝无时钟跳变
     * （小于区间宽度的跳变可能藏在窗口内）；宽度即区间不确定性。
     */
    data class Ok(
        val sessionId: String,
        val firstMarkerSeq: Long,
        val lastMarkerSeq: Long,
        val markerCount: Int,
        /** `jfrUtc − mono` 偏移下界（ns）。 */
        val offsetLowNs: Long,
        /** `jfrUtc − mono` 偏移上界（ns）。 */
        val offsetHighNs: Long,
        /** 首个匹配 JFR marker 的 `startTime`（ns）。 */
        val firstUtcNs: Long,
        /** 末个匹配 JFR marker 的 `startTime`（ns）。 */
        val lastUtcNs: Long,
    ) : CalibrationOutcome {
        /** 区间不确定性（ns）= 窗口宽度。 */
        val uncertaintyNs: Long get() = offsetHighNs - offsetLowNs
    }

    data class Rejected(val reason: String) : CalibrationOutcome
}

/**
 * 时间线 sidecar ↔ JFR marker 的**离线校准读取**（纯 JDK，不触碰应用 / GUI / native 媒体）。
 *
 * 判读规则（有依据、可枚举；**无**固定毫秒容差、**无**静默兜底、**无**墙钟忙轮询）：
 * 1. sidecar 至少两条 marker（缺边界 → 拒绝）：首条必须是 [DanmakuPlaybackDiagnosticEvent.TraceOpened]，
 *    末条必须是 [DanmakuPlaybackDiagnosticEvent.TraceClosed]。
 * 2. 同一 sidecar 内 session_id 一致；marker_seq 严格递增；mono 区间非负且顺序不重叠（`before ≤ after`，
 *    相邻 `before[i] ≥ after[i-1]`）；`utc_epoch_second ≥ 0`、`utc_nano ∈ [0, 1e9)`（完整数字**仍**校验）。
 *    但 **不**以 sidecar 的 `Instant.now` 小幅倒退 / 粗粒度滞后拒绝关联——它只是旁证，精度与更新机制未校准。
 * 3. JFR 里必须存在本 session 的 marker；每条 sidecar marker 都要有 `marker_seq` 相同的 JFR marker（缺 → 拒绝，
 *    表示事件未录或抓错文件）；重复 seq 视为歧义（拒绝）。
 * 4. kind 交叉核对：sidecar 的枚举名 ordinal 必须等于 JFR 的 `kind`。
 * 5. **两时钟绑定用 JFR marker 自身的 `startTime`**（不是 sidecar 的 `Instant.now`）：对每条匹配 marker 的 JFR
 *    `j` 与本行单调区间 `[mono_before, mono_after]`，限定 `jfrUtc − mono ∈ [j.startTime − mono_after,
 *    j.startTime − mono_before]`；**所有区间求交**。交集为空 → 拒绝（JFR/mono 时钟映射**不自洽**；它可能来自真实
 *    时钟跳变或映射不匹配——**不**擅自判成系统 UTC 跳变）。比区间更小的跳变仍可能藏在区间内，故窗口只作观察口径。
 * 6. JFR marker 按**自身** `startTime` 排序后，其 marker_seq 必须与 sidecar 顺序一致（否则 JFR 反序 / 跳变 → 拒绝）。
 */
internal object DanmakuTimelineCalibration {

    private val EXPECTED_HEADER = listOf(
        "session_id", "marker_seq", "kind", "mono_before_ns", "mono_after_ns",
        "utc_epoch_second", "utc_nano", "tick_seq", "position_ms", "position_present",
        "speed", "speed_present",
    )

    /** 严格解析 sidecar；任何缺失/多余列、未知枚举名或非法数字都显式抛错（**不**跳过）。 */
    fun parseSidecar(file: File): List<TimelineMarkerRow> {
        val lines = file.readLines()
        val dataLines = lines.filter { it.isNotBlank() && !it.startsWith("#") }
        require(dataLines.isNotEmpty()) { "sidecar ${file.name} has no header row" }
        val header = dataLines.first().split(',')
        require(header == EXPECTED_HEADER) {
            "sidecar ${file.name} header mismatch: expected ${EXPECTED_HEADER.joinToString(",")} but got ${header.joinToString(",")}"
        }
        return dataLines.drop(1).mapIndexed { index, line ->
            val cells = line.split(',')
            require(cells.size == EXPECTED_HEADER.size) {
                "sidecar ${file.name} row ${index + 1} has ${cells.size} cells, expected ${EXPECTED_HEADER.size}"
            }
            val kindName = cells[2]
            val kind = DanmakuPlaybackDiagnosticEvent.entries.firstOrNull { it.name == kindName }
                ?: throw IllegalArgumentException(
                    "sidecar ${file.name} row ${index + 1}: '$kindName' is not a DanmakuPlaybackDiagnosticEvent",
                )
            val positionPresent = cells[9].toPresentFlag(file.name, index + 1, "position_present")
            val speedPresent = cells[11].toPresentFlag(file.name, index + 1, "speed_present")
            TimelineMarkerRow(
                sessionId = cells[0].also { require(it.isNotEmpty()) { "sidecar ${file.name} row ${index + 1}: blank session_id" } },
                markerSeq = cells[1].toLongCell(file.name, index + 1, "marker_seq"),
                kind = kind,
                monoBeforeNs = cells[3].toLongCell(file.name, index + 1, "mono_before_ns"),
                monoAfterNs = cells[4].toLongCell(file.name, index + 1, "mono_after_ns"),
                utcEpochSecond = cells[5].toLongCell(file.name, index + 1, "utc_epoch_second"),
                utcNano = cells[6].toIntCell(file.name, index + 1, "utc_nano"),
                tickSeq = cells[7].toLongCell(file.name, index + 1, "tick_seq"),
                positionMs = if (positionPresent) cells[8].toLongCell(file.name, index + 1, "position_ms") else null,
                speed = if (speedPresent) cells[10].toFloatCell(file.name, index + 1, "speed") else null,
            )
        }
    }

    /** 读回 JFR 里所有 `yanamix.DanmakuTraceMarker`（无关事件被忽略）。 */
    fun readJfrMarkers(file: File): List<JfrTraceMarkerRow> {
        val out = ArrayList<JfrTraceMarkerRow>()
        RecordingFile.readAllEvents(file.toPath()).forEach { event ->
            if (event.eventType.name != DANMAKU_TRACE_MARKER_EVENT_NAME) return@forEach
            out += JfrTraceMarkerRow(
                sessionId = event.getString("sessionId"),
                markerSeq = event.getLong("markerSeq"),
                kindOrdinal = event.getInt("kind"),
                startTime = event.startTime,
            )
        }
        return out
    }

    fun calibrateFiles(sidecar: File, jfr: File): CalibrationOutcome =
        calibrate(parseSidecar(sidecar), readJfrMarkers(jfr))

    fun calibrate(markers: List<TimelineMarkerRow>, jfrMarkers: List<JfrTraceMarkerRow>): CalibrationOutcome {
        if (markers.size < 2) {
            return CalibrationOutcome.Rejected(
                "fewer than two sidecar markers (${markers.size}); an observation window needs at least open+close",
            )
        }
        val sessionId = markers.first().sessionId
        markers.firstOrNull { it.sessionId != sessionId }?.let {
            return CalibrationOutcome.Rejected(
                "sidecar mixes session_id '$sessionId' and '${it.sessionId}'",
            )
        }
        if (markers.first().kind != DanmakuPlaybackDiagnosticEvent.TraceOpened) {
            return CalibrationOutcome.Rejected(
                "first marker kind is ${markers.first().kind}, expected TraceOpened (missing opening boundary)",
            )
        }
        if (markers.last().kind != DanmakuPlaybackDiagnosticEvent.TraceClosed) {
            return CalibrationOutcome.Rejected(
                "last marker kind is ${markers.last().kind}, expected TraceClosed (missing closing boundary)",
            )
        }
        // 逐条内部与跨条次序校验：负时间、反向、乱序、非法 UTC 数字一律拒绝。
        // 注意：**不**校验 sidecar 的 `Instant.now` 是否倒退——它只是未校准的记录旁证；两时钟是否自洽由下方用
        // 配对 JFR marker 的 `startTime` 与单调区间求交来判定。
        markers.forEachIndexed { i, m ->
            if (m.monoBeforeNs < 0 || m.monoAfterNs < 0) {
                return CalibrationOutcome.Rejected("marker_seq=${m.markerSeq}: negative monotonic time")
            }
            if (m.monoBeforeNs > m.monoAfterNs) {
                return CalibrationOutcome.Rejected(
                    "marker_seq=${m.markerSeq}: monotonic interval reversed (before=${m.monoBeforeNs} > after=${m.monoAfterNs})",
                )
            }
            if (m.utcEpochSecond < 0 || m.utcNano !in 0 until 1_000_000_000) {
                return CalibrationOutcome.Rejected(
                    "marker_seq=${m.markerSeq}: incomplete/invalid UTC (second=${m.utcEpochSecond}, nano=${m.utcNano})",
                )
            }
            if (i > 0) {
                val prev = markers[i - 1]
                if (m.markerSeq <= prev.markerSeq) {
                    return CalibrationOutcome.Rejected(
                        "marker_seq not strictly increasing (${prev.markerSeq} -> ${m.markerSeq})",
                    )
                }
                if (m.monoBeforeNs < prev.monoAfterNs) {
                    return CalibrationOutcome.Rejected(
                        "monotonic time out of order (marker_seq=${m.markerSeq} before=${m.monoBeforeNs} " +
                            "< previous after=${prev.monoAfterNs})",
                    )
                }
            }
        }
        // JFR 侧：本 session 的 marker 必须存在，且 sidecar 每条都能按 marker_seq 唯一对上。
        val forSession = jfrMarkers.filter { it.sessionId == sessionId }
        if (forSession.isEmpty()) {
            return CalibrationOutcome.Rejected(
                "no $DANMAKU_TRACE_MARKER_EVENT_NAME with session_id=$sessionId in the JFR recording " +
                    "(wrong file, or the custom event was not enabled by the derived JFC)",
            )
        }
        val bySeq = HashMap<Long, JfrTraceMarkerRow>()
        for (j in forSession) {
            if (bySeq.put(j.markerSeq, j) != null) {
                return CalibrationOutcome.Rejected("duplicate JFR markerSeq=${j.markerSeq} for session=$sessionId")
            }
        }
        for (m in markers) {
            val j = bySeq[m.markerSeq]
                ?: return CalibrationOutcome.Rejected(
                    "no JFR marker for marker_seq=${m.markerSeq} (event not recorded, or the recording skipped it)",
                )
            if (j.kindOrdinal != m.kind.ordinal) {
                return CalibrationOutcome.Rejected(
                    "kind mismatch at marker_seq=${m.markerSeq}: sidecar=${m.kind}(${m.kind.ordinal}) " +
                        "JFR ordinal=${j.kindOrdinal}",
                )
            }
        }
        // JFR marker 自身的 UTC 顺序必须与 sidecar 的 marker_seq 顺序一致。
        val byUtc = forSession.sortedBy { it.utcNs }
        for (i in 1 until byUtc.size) {
            if (byUtc[i].markerSeq <= byUtc[i - 1].markerSeq) {
                return CalibrationOutcome.Rejected(
                    "JFR marker order disagrees with the sidecar sequence at markerSeq=${byUtc[i].markerSeq}",
                )
            }
        }
        // 两时钟绑定：用**配对 JFR marker 自身的 `startTime`** 把 `jfrUtc − mono` 夹进一个区间，再对所有 marker 求交。
        // 区间 = [j.startTime − mono_after, j.startTime − mono_before]（mono ∈ [before, after] ⇒ 偏移 ∈ 该区间）。
        // 无固定 ms 容差、无墙钟忙轮询：空交集 → 显式拒绝，且不擅自判成系统 UTC 跳变。
        var low = Long.MIN_VALUE
        var high = Long.MAX_VALUE
        var firstJfr: JfrTraceMarkerRow? = null
        var lastJfr: JfrTraceMarkerRow? = null
        for (m in markers) {
            val j = bySeq.getValue(m.markerSeq)
            if (firstJfr == null) firstJfr = j
            lastJfr = j
            val lowThis = j.utcNs - m.monoAfterNs
            val highThis = j.utcNs - m.monoBeforeNs
            val newLow = maxOf(low, lowThis)
            val newHigh = minOf(high, highThis)
            if (newLow > newHigh) {
                return CalibrationOutcome.Rejected(
                    "JFR marker startTime and the monotonic bracket do not yield a common (jfrUtc - mono) offset " +
                        "at marker_seq=${m.markerSeq}: window [$lowThis, $highThis] vs accumulated [$low, $high] " +
                        "(the JFR/monotonic clock mapping is not self-consistent -- a real clock jump or a " +
                        "mapping mismatch; it is NOT automatically a system UTC jump)",
                )
            }
            low = newLow
            high = newHigh
        }
        return CalibrationOutcome.Ok(
            sessionId = sessionId,
            firstMarkerSeq = markers.first().markerSeq,
            lastMarkerSeq = markers.last().markerSeq,
            markerCount = markers.size,
            offsetLowNs = low,
            offsetHighNs = high,
            firstUtcNs = firstJfr!!.utcNs,
            lastUtcNs = lastJfr!!.utcNs,
        )
    }

    private fun String.toPresentFlag(file: String, row: Int, column: String): Boolean = when (this) {
        "0" -> false
        "1" -> true
        else -> throw IllegalArgumentException("sidecar $file row $row: $column='$this' is not 0 or 1")
    }

    private fun String.toLongCell(file: String, row: Int, column: String): Long =
        toLongOrNull() ?: throw IllegalArgumentException("sidecar $file row $row: $column='$this' is not a Long")

    private fun String.toIntCell(file: String, row: Int, column: String): Int =
        toIntOrNull() ?: throw IllegalArgumentException("sidecar $file row $row: $column='$this' is not an Int")

    private fun String.toFloatCell(file: String, row: Int, column: String): Float =
        toFloatOrNull() ?: throw IllegalArgumentException("sidecar $file row $row: $column='$this' is not a Float")
}
