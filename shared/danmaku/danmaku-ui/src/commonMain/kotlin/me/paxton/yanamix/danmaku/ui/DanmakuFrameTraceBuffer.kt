package me.paxton.yanamix.danmaku.ui

/**
 * 原始帧探针的**记录缓冲**（纯 Kotlin，无平台 IO）：以并行 primitive 数组逐条追加 `tick`/`draw` 记录。
 * 热路径只做**数字写入 + 整数计数**：不格式化字符串、不写文件、**不逐条**分配记录对象；但**不**是「零分配」——
 * 容量不足时 [ensureCapacity] 会分配并复制三个数组，该次追加在 `buffer_grew` 列标 1（见 [append]）供采样方
 * 区分「探针自身扩容尖峰」与产品负载。仅在探针开启时被使用；序列化成 CSV 见 [appendCsv]（导出期一次）。
 *
 * 缓冲**不含**任何弹幕文本/id/来源 URI/用户文件名，只有数字与匿名位置（[appendCsv] 的 `rep_*` 列）。
 *
 * 内存随样本增长（无逐帧落盘）：单条记录 = [LONG_COLUMNS]×8 + [DOUBLE_COLUMNS]×8 + [FLOAT_COLUMNS]×4 字节，
 * 短场景（分钟级）用量很小；长时间播放会线性增长，故建议由用户手动结束采样（是建议而非代码阈值）。
 * **无**固定帧/行/秒上限，**不**截断、**不**丢尾。
 */
internal class DanmakuFrameTraceBuffer(initialCapacity: Int = 256) {

    private var count = 0
    private var longCols = LongArray(initialCapacity * LONG_COLUMNS)
    private var doubleCols = DoubleArray(initialCapacity * DOUBLE_COLUMNS)
    private var floatCols = FloatArray(initialCapacity * FLOAT_COLUMNS)

    /** 已缓冲记录数。 */
    val rowCount: Int get() = count

    /**
     * 追加一条记录。字段顺序与数组布局（[LONG_COLUMNS]/[DOUBLE_COLUMNS]/[FLOAT_COLUMNS]）一一对应；
     * `tick` 事件的 `rep*` 传 `0L / -1 / 0.0 / 0f`。
     *
     * `anchorResetPending` 记「进入该 `tick` 前状态机是否仍在等待 wall 重锚」；`draw` 事件传**最近一次 tick** 的
     * 同值。本方法内部按 [ensureCapacity] 的返回值写入 `buffer_grew`（本次追加是否触发数组扩容），调用方无需传。
     */
    fun append(
        eventIsDraw: Boolean,
        tickSequence: Long,
        frameTimeNanos: Long,
        arrivalNanos: Long,
        startNanos: Long,
        endNanos: Long,
        paused: Boolean,
        motionPosMs: Double,
        playbackSpeed: Float,
        danmakuSpeed: Float,
        visibleCount: Int,
        hostWidth: Float,
        hostHeight: Float,
        canvasWidth: Float,
        canvasHeight: Float,
        density: Float,
        fontScale: Float,
        strokeWidth: Float,
        displayAreaRatio: Float,
        globalOffsetMs: Long,
        anchorResetPending: Boolean,
        measureCalls: Long,
        layoutMiss: Long,
        layoutClear: Long,
        repEntryTimeMs: Long,
        repTrack: Int,
        repXP: Double,
        repXPhysical: Float,
    ) {
        val grew = ensureCapacity(count + 1)
        val li = count * LONG_COLUMNS
        longCols[li + L_EVENT] = if (eventIsDraw) 1L else 0L
        longCols[li + L_TICK_SEQ] = tickSequence
        longCols[li + L_FRAME_TIME] = frameTimeNanos
        longCols[li + L_ARRIVAL] = arrivalNanos
        longCols[li + L_START] = startNanos
        longCols[li + L_END] = endNanos
        longCols[li + L_PAUSED] = if (paused) 1L else 0L
        longCols[li + L_VISIBLE] = visibleCount.toLong()
        longCols[li + L_OFFSET] = globalOffsetMs
        longCols[li + L_MEASURE] = measureCalls
        longCols[li + L_MISS] = layoutMiss
        longCols[li + L_CLEAR] = layoutClear
        longCols[li + L_REP_ENTRY] = repEntryTimeMs
        longCols[li + L_REP_TRACK] = repTrack.toLong()
        longCols[li + L_ANCHOR_RESET] = if (anchorResetPending) 1L else 0L
        longCols[li + L_BUFFER_GREW] = if (grew) 1L else 0L

        val di = count * DOUBLE_COLUMNS
        doubleCols[di + D_MOTION_POS] = motionPosMs
        doubleCols[di + D_REP_XP] = repXP

        val fi = count * FLOAT_COLUMNS
        floatCols[fi + F_PLAYBACK_SPEED] = playbackSpeed
        floatCols[fi + F_DANMAKU_SPEED] = danmakuSpeed
        floatCols[fi + F_HOST_W] = hostWidth
        floatCols[fi + F_HOST_H] = hostHeight
        floatCols[fi + F_CANVAS_W] = canvasWidth
        floatCols[fi + F_CANVAS_H] = canvasHeight
        floatCols[fi + F_DENSITY] = density
        floatCols[fi + F_FONT_SCALE] = fontScale
        floatCols[fi + F_STROKE] = strokeWidth
        floatCols[fi + F_DISPLAY_AREA] = displayAreaRatio
        floatCols[fi + F_REP_XPHYS] = repXPhysical

        count++
    }

    /** 保证容量 ≥ [required] 条记录；**返回本次是否发生了数组分配/复制**（供 `buffer_grew` 列区分探针自身尖峰）。 */
    private fun ensureCapacity(required: Int): Boolean {
        if (required * LONG_COLUMNS <= longCols.size) return false
        val currentCapacity = longCols.size / LONG_COLUMNS
        val newCapacity = maxOf(required, currentCapacity * 2, 16)
        longCols = longCols.copyOf(newCapacity * LONG_COLUMNS)
        doubleCols = doubleCols.copyOf(newCapacity * DOUBLE_COLUMNS)
        floatCols = floatCols.copyOf(newCapacity * FLOAT_COLUMNS)
        return true
    }

    /** 把 [CSV_COMMENT] + 表头 + 全部记录按**入缓冲顺序**写入 [out]（导出期调用一次）。 */
    fun appendCsv(out: Appendable, sessionId: String, modeName: String) {
        out.append(CSV_COMMENT).append('\n')
        out.append(CSV_HEADER).append('\n')
        for (i in 0 until count) {
            val li = i * LONG_COLUMNS
            val di = i * DOUBLE_COLUMNS
            val fi = i * FLOAT_COLUMNS
            out.append(if (longCols[li + L_EVENT] == 0L) "tick" else "draw").append(',')
            out.append(sessionId).append(',')
            out.append(modeName).append(',')
            out.append(longCols[li + L_TICK_SEQ].toString()).append(',')
            out.append(longCols[li + L_FRAME_TIME].toString()).append(',')
            out.append(longCols[li + L_ARRIVAL].toString()).append(',')
            out.append(longCols[li + L_START].toString()).append(',')
            out.append(longCols[li + L_END].toString()).append(',')
            out.append(longCols[li + L_PAUSED].toString()).append(',')
            out.append(doubleCols[di + D_MOTION_POS].toString()).append(',')
            out.append(floatCols[fi + F_PLAYBACK_SPEED].toString()).append(',')
            out.append(floatCols[fi + F_DANMAKU_SPEED].toString()).append(',')
            out.append(longCols[li + L_VISIBLE].toString()).append(',')
            out.append(floatCols[fi + F_HOST_W].toString()).append(',')
            out.append(floatCols[fi + F_HOST_H].toString()).append(',')
            out.append(floatCols[fi + F_CANVAS_W].toString()).append(',')
            out.append(floatCols[fi + F_CANVAS_H].toString()).append(',')
            out.append(floatCols[fi + F_DENSITY].toString()).append(',')
            out.append(floatCols[fi + F_FONT_SCALE].toString()).append(',')
            out.append(floatCols[fi + F_STROKE].toString()).append(',')
            out.append(floatCols[fi + F_DISPLAY_AREA].toString()).append(',')
            out.append(longCols[li + L_OFFSET].toString()).append(',')
            out.append(longCols[li + L_MEASURE].toString()).append(',')
            out.append(longCols[li + L_MISS].toString()).append(',')
            out.append(longCols[li + L_CLEAR].toString()).append(',')
            out.append(longCols[li + L_REP_ENTRY].toString()).append(',')
            out.append(longCols[li + L_REP_TRACK].toString()).append(',')
            out.append(doubleCols[di + D_REP_XP].toString()).append(',')
            out.append(floatCols[fi + F_REP_XPHYS].toString()).append(',')
            out.append(longCols[li + L_ANCHOR_RESET].toString()).append(',')
            out.append(longCols[li + L_BUFFER_GREW].toString()).append('\n')
        }
    }

    internal companion object {
        const val LONG_COLUMNS = 16
        const val DOUBLE_COLUMNS = 2
        const val FLOAT_COLUMNS = 11

        private const val L_EVENT = 0
        private const val L_TICK_SEQ = 1
        private const val L_FRAME_TIME = 2
        private const val L_ARRIVAL = 3
        private const val L_START = 4
        private const val L_END = 5
        private const val L_PAUSED = 6
        private const val L_VISIBLE = 7
        private const val L_OFFSET = 8
        private const val L_MEASURE = 9
        private const val L_MISS = 10
        private const val L_CLEAR = 11
        private const val L_REP_ENTRY = 12
        private const val L_REP_TRACK = 13
        private const val L_ANCHOR_RESET = 14
        private const val L_BUFFER_GREW = 15

        private const val D_MOTION_POS = 0
        private const val D_REP_XP = 1

        private const val F_PLAYBACK_SPEED = 0
        private const val F_DANMAKU_SPEED = 1
        private const val F_HOST_W = 2
        private const val F_HOST_H = 3
        private const val F_CANVAS_W = 4
        private const val F_CANVAS_H = 5
        private const val F_DENSITY = 6
        private const val F_FONT_SCALE = 7
        private const val F_STROKE = 8
        private const val F_DISPLAY_AREA = 9
        private const val F_REP_XPHYS = 10

        private val CSV_HEADER =
            "event,session_id,mode,tick_seq,frame_time_ns,arrival_ns,start_ns,end_ns,paused," +
                "motion_pos_ms,playback_speed,danmaku_speed,visible_count,host_w,host_h,canvas_w,canvas_h," +
                "density,font_scale,stroke_width,display_area,global_offset_ms," +
                "measure_calls,layout_miss,layout_clear,rep_entry_ms,rep_track,rep_x_p,rep_x_phys," +
                "anchor_reset_pending,buffer_grew"

        private val CSV_COMMENT = buildString {
            append("# yanamix danmaku frame trace (temporary diagnostic probe; default-off, enabled by ")
            append("-Pyanamix.experiment.danmakuTraceDir=<dir>)\n")
            append("# clocks: arrival_ns/start_ns/end_ns use ONE monotonic clock (probe nowNanos = System.nanoTime on desktop).\n")
            append("#   frame_time_ns is the RAW value supplied by Compose withFrameNanos and uses a DIFFERENT clock basis;\n")
            append("#   never subtract across the two series — compare each series' own deltas only.\n")
            append("# scope: tick/draw CPU + callback timeline ONLY. This is NOT GPU present / display refresh / rendered\n")
            append("#   frame rate; no present signal is captured here. Large frame_time_ns gaps alone do not prove dropped frames.\n")
            append("# columns: one row per tick or draw callback, in callback order. tick rows carry the state snapshot taken\n")
            append("#   around state.tick; draw rows carry the state snapshot taken in onDraw. rep_* is the first rolling danmaku\n")
            append("#   actually drawn that frame (rep_track=-1 when none); tick rows leave rep_* at 0/-1/0/0.\n")
            append("# anchor_reset_pending: on a tick row, whether the state was still waiting for a wall re-anchor just BEFORE\n")
            append("#   this tick ran. While paused this flag is only PENDING (tick returns early and does not apply it), so a\n")
            append("#   paused=1 row with anchor_reset_pending=1 is NOT proof the re-anchor was applied or that a duplicate\n")
            append("#   SpeedChanged/re-anchor already happened. draw rows repeat the most recent tick's value.\n")
            append("# buffer_grew: 1 if THIS append reallocated/copied the probe's numeric arrays, else 0. The append itself runs\n")
            append("#   after start/end (outside the recorded tick/draw duration) and a grow influences the NEXT callback, so a\n")
            append("#   spike on a buffer_grew=1 row is the probe's own reallocation, not automatically a product stall.\n")
            append("#   There is no fixed frame/row/sec cap here: no truncation, no dropped tail.\n")
            append("# privacy: numeric only — no danmaku text/id/source URI/user file names.")
        }
    }
}
