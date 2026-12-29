package me.paxton.yanamix.danmaku.ui

/**
 * 播放边界**时间线 sidecar** 的记录缓冲（纯 Kotlin，无平台 IO）：以并行 primitive 数组逐条追加低频 marker。
 *
 * 定位与边界：
 * - 每个 marker 记录 [DanmakuFrameTrace] 的**同一调用点**采到的 `mono_before → (JFR marker + Instant.now) →
 *   mono_after` 区间、完整 UTC 纳秒、共同 session UUID、marker 序号、kind 与当时的 tick 序号。`mono_before/after`
 *   是**误差区间**的单调端；`utc_epoch_second/utc_nano` 只是 `Instant.now` 的**旁证**（精度/OS 更新机制未校准），
 *   两时钟的绑定由离线校准把**配对 JFR marker 的 `startTime`**夹进本行的单调区间完成（见 CSV 注释与
 *   `DanmakuTimelineCalibration`）——**不**从本行的 `utc_*` 反推偏移。缺失的位置/倍速用显式**有值位**表达，
 *   不伪成真实 0。
 * - 只随探针开启而存在；**低频**（打开的播放边界，非每帧）——不在帧路径逐帧读 UTC、不逐帧建 JFR Event；
 *   不引入固定周期、条数上限或超时。
 * - 缓冲**不含**弹幕文本 / 媒体 id / 来源 URI / 用户文件名；只有数字、枚举名与共同 UUID。
 * - 内存随样本增长（无逐条落盘）；序列化只在导出期一次，见 [appendCsv]。
 */
internal class DanmakuTimelineBuffer(initialCapacity: Int = 16) {

    private var count = 0
    private var longCols = LongArray(initialCapacity * LONG_COLUMNS)
    private var floatCols = FloatArray(initialCapacity * FLOAT_COLUMNS)

    /** 已缓冲 marker 数。 */
    val rowCount: Int get() = count

    /**
     * 追加一条 marker。[kindOrdinal] 为 [DanmakuPlaybackDiagnosticEvent] 的序号；[utcEpochSecond] / [utcNano]
     * 为该 marker 采样的完整 UTC（`Instant.now` 旁证，不参与偏移推导）。[positionMs] / [speed] 为 null 时对应
     * 有值位写 0（缺失与真实 0 由有值位区分）。
     */
    fun append(
        markerSeq: Long,
        kindOrdinal: Int,
        monoBeforeNs: Long,
        monoAfterNs: Long,
        utcEpochSecond: Long,
        utcNano: Int,
        tickSeq: Long,
        positionMs: Long?,
        speed: Float?,
    ) {
        ensureCapacity(count + 1)
        val li = count * LONG_COLUMNS
        longCols[li + L_MARKER_SEQ] = markerSeq
        longCols[li + L_KIND] = kindOrdinal.toLong()
        longCols[li + L_MONO_BEFORE] = monoBeforeNs
        longCols[li + L_MONO_AFTER] = monoAfterNs
        longCols[li + L_UTC_SECOND] = utcEpochSecond
        longCols[li + L_UTC_NANO] = utcNano.toLong()
        longCols[li + L_TICK_SEQ] = tickSeq
        longCols[li + L_POSITION] = positionMs ?: 0L
        longCols[li + L_POSITION_PRESENT] = if (positionMs != null) 1L else 0L
        longCols[li + L_SPEED_PRESENT] = if (speed != null) 1L else 0L
        floatCols[count * FLOAT_COLUMNS + F_SPEED] = speed ?: 0f
        count++
    }

    private fun ensureCapacity(required: Int) {
        if (required * LONG_COLUMNS <= longCols.size) return
        val currentCapacity = longCols.size / LONG_COLUMNS
        val newCapacity = maxOf(required, currentCapacity * 2, 8)
        longCols = longCols.copyOf(newCapacity * LONG_COLUMNS)
        floatCols = floatCols.copyOf(newCapacity * FLOAT_COLUMNS)
    }

    /** 把 [CSV_COMMENT] + 表头 + 全部 marker 按**入缓冲顺序**写入 [out]（导出期调用一次）。 */
    fun appendCsv(out: Appendable, sessionId: String) {
        out.append(CSV_COMMENT).append('\n')
        out.append(CSV_HEADER).append('\n')
        for (i in 0 until count) {
            val li = i * LONG_COLUMNS
            val fi = i * FLOAT_COLUMNS
            val kindName = DanmakuPlaybackDiagnosticEvent.entries[longCols[li + L_KIND].toInt()].name
            out.append(sessionId).append(',')
            out.append(longCols[li + L_MARKER_SEQ].toString()).append(',')
            out.append(kindName).append(',')
            out.append(longCols[li + L_MONO_BEFORE].toString()).append(',')
            out.append(longCols[li + L_MONO_AFTER].toString()).append(',')
            out.append(longCols[li + L_UTC_SECOND].toString()).append(',')
            out.append(longCols[li + L_UTC_NANO].toString()).append(',')
            out.append(longCols[li + L_TICK_SEQ].toString()).append(',')
            out.append(longCols[li + L_POSITION].toString()).append(',')
            out.append(longCols[li + L_POSITION_PRESENT].toString()).append(',')
            out.append(floatCols[fi + F_SPEED].toString()).append(',')
            out.append(longCols[li + L_SPEED_PRESENT].toString()).append('\n')
        }
    }

    internal companion object {
        const val LONG_COLUMNS = 10
        const val FLOAT_COLUMNS = 1

        private const val L_MARKER_SEQ = 0
        private const val L_KIND = 1
        private const val L_MONO_BEFORE = 2
        private const val L_MONO_AFTER = 3
        private const val L_UTC_SECOND = 4
        private const val L_UTC_NANO = 5
        private const val L_TICK_SEQ = 6
        private const val L_POSITION = 7
        private const val L_POSITION_PRESENT = 8
        private const val L_SPEED_PRESENT = 9

        private const val F_SPEED = 0

        private val CSV_HEADER =
            "session_id,marker_seq,kind,mono_before_ns,mono_after_ns,utc_epoch_second,utc_nano," +
                "tick_seq,position_ms,position_present,speed,speed_present"

        private val CSV_COMMENT = buildString {
            append("# yanamix danmaku timeline sidecar (temporary diagnostic; default-off, written only when the\n")
            append("#   frame probe is enabled by -Pyanamix.experiment.danmakuTraceDir=<dir>).\n")
            append("# one row per LOW-FREQUENCY playback boundary / trace open-close marker, in record order.\n")
            append("# clocks: mono_before_ns/mono_after_ns use the probe's ONE monotonic clock (System.nanoTime on desktop).\n")
            append("#   utc_epoch_second + utc_nano are a COMPLETE wall-clock UTC read via Instant.now at the SAME call point,\n")
            append("#   taken strictly BETWEEN mono_before and mono_after together with the JFR marker commit. They are RAW\n")
            append("#   SIDE EVIDENCE ONLY: Instant.now's precision and OS update behaviour are NOT calibrated, so these\n")
            append("#   numbers do NOT define the clock binding and an analysis MUST NOT derive an offset interval from them.\n")
            append("# clock binding (offline): the analysis matches this row to its JFR marker yanamix.DanmakuTraceMarker by\n")
            append("#   session_id + marker_seq, then binds THAT JFR marker's own startTime to this row's monotonic bracket:\n")
            append("#   for a matched marker j the (jfrUtc - mono) offset lies in\n")
            append("#   [j.startTime - mono_after_ns, j.startTime - mono_before_ns].\n")
            append("#   All such intervals are intersected and an empty intersection is REJECTED (it means the JFR/monotonic\n")
            append("#   clock mapping is not self-consistent -- it is NOT automatically a system UTC jump). This is a\n")
            append("#   per-marker ERROR INTERVAL, not a claim that the two clocks share an origin: a clock jump smaller than\n")
            append("#   an interval can still hide inside it -- never assume the segment between the first and last marker is\n")
            append("#   jump-free.\n")
            append("# join key: session_id (same UUID as the frame CSV file name and the JFR marker payload) + marker_seq.\n")
            append("#   tick_seq joins this row to the frame CSV tick that was current when the marker fired.\n")
            append("# position_ms / speed: a null (missing) value is written as 0 with its *_present flag = 0; a real 0 keeps\n")
            append("#   *_present = 1. Never read a value without checking its present flag.\n")
            append("# correlation: an analysis MUST reject a sample whose JFR recording carries no yanamix.DanmakuTraceMarker\n")
            append("#   with a matching session_id + marker_seq (or a wrong session_id, a reversed / negative / out-of-order\n")
            append("#   mono series, a JFR marker order that disagrees with the sidecar sequence, or offset intervals that\n")
            append("#   fail to intersect). No silent fallback: unmatched markers are surfaced, not guessed. A backwards or\n")
            append("#   coarse-grained utc_* sidecar read is NOT by itself a reason to reject the JFR binding.\n")
            append("# privacy: numeric + finite enum names + a random UUID only -- no danmaku text / media id / source URI /\n")
            append("#   user file names / credentials.")
        }
    }
}
