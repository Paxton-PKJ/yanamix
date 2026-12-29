package me.paxton.yanamix.danmaku.ui

/**
 * 弹幕帧探针的**同会话回调检查点缓冲**（纯 Kotlin，无平台 IO）：以并行 primitive 数组逐条追加检查点记录。
 * 热路径只做**数字写入 + 整数计数**：不格式化字符串、不写文件、**不逐条**分配记录对象；但**不**是「零分配」——
 * 容量不足时 [ensureCapacity] 会分配并复制数组，该次追加在 `buffer_grew` 列标 1（见 [append]）供采样方区分
 * 「检查点自身扩容尖峰」与产品负载。仅在检查点开启时被使用；序列化成 CSV 见 [appendCsv]（导出期一次）。
 *
 * 记录字段（每行）——**不含**弹幕文本 / 媒体 id / 来源 URI / 用户文件名 / 凭据 / 真实线程名：
 * `checkpoint_seq`（1-based，严格递增）、`kind`（有限枚举名）、`frame_row`（对应帧 CSV 的 1-based 行号）、
 * `tick_seq`、`frame_time_ns`（保留**原 Compose 时钟**原值，**不**跨减）、`mono_before_ns`/`mono_after_ns`
 * （与帧 CSV 同一条单调时钟）、`write_done_ns`、`thread_token`（trace-local 匿名整数，同 [Thread] 对象同 token，
 * 不按名合并、不公开真实身份）、`cpu_time_ns`（当前线程 CPU 时间原值）、`cpu_present`、`cpu_status`、
 * `buffer_grew`。
 *
 * **CPU 采样语义（据实，勿当精确计时）**：
 * - `cpu_time_ns` 由桌面侧 `ThreadMXBean.getCurrentThreadCpuTime()` 读出——是**当前线程**累计 CPU **计数**原值，
 *   **只在同一 `thread_token` 内相邻相减**才有意义；与 `mono_*_ns`/JFR 的 epoch **不可相减**。该差值只是两次
 *   累计计数之差，**不是**「该线程精确忙了多久」的测量。
 * - 该 API 的**读取步长随平台/会话而异**：本机 JBR 21.0.10 的一次 CLI 试探里曾观察到 ≈ **15,625,000 ns
 *   ≈ 15.625 ms** 的增量台阶（`sleep` 期间增量恰 0），但那是**该次 CLI 观察**，**不是**录制会话或未来平台的
 *   固定分辨率、更**不是**误差上界。故**单个检查点的 CPU 增量 0 并不证明该线程没跑 CPU**；大增量也须结合粒度、
 *   读取扰动与该区间内**其它线程**的工作一起读，**不**据此新建固定 15.625 ms 分类/容差/clamp。
 * - `cpu_present=0` 表示该行 CPU 值**不可用**（`cpu_status=1` 平台返回 -1；`cpu_status=2` 读取抛异常）；此时
 *   `cpu_time_ns` 不是真实值，**不得**当 0 参与统计。`cpu_present=1` 且 `cpu_time_ns=0` 是**有效** 0。
 *
 * 内存随样本增长（无逐条落盘）；**无**固定条数/秒上限，**不**截断、**不**丢尾。
 */
internal class DanmakuCheckpointBuffer(initialCapacity: Int = 64) {

    private var count = 0
    private var longCols = LongArray(initialCapacity * LONG_COLUMNS)

    /** 已缓冲检查点数。 */
    val rowCount: Int get() = count

    /**
     * 追加一条检查点。字段顺序与数组布局（[LONG_COLUMNS]）一一对应；`write_done_ns` 先占位，由调用方在**append 之后**
     * 采时钟后用 [setWriteDone] 回填（以量出「追加 + 可能的扩容」这段墙钟开销发生在 CPU 读取之后）。
     *
     * 返回本行的 0-based 行下标（供 [setWriteDone]）。
     */
    fun append(
        kindOrdinal: Int,
        frameRow: Int,
        tickSeq: Long,
        frameTimeNanos: Long,
        monoBeforeNs: Long,
        monoAfterNs: Long,
        threadToken: Int,
        cpuTimeNs: Long,
        cpuPresent: Boolean,
        cpuStatus: Int,
    ): Int {
        val grew = ensureCapacity(count + 1)
        val row = count
        val i = row * LONG_COLUMNS
        longCols[i + C_KIND] = kindOrdinal.toLong()
        longCols[i + C_FRAME_ROW] = frameRow.toLong()
        longCols[i + C_TICK_SEQ] = tickSeq
        longCols[i + C_FRAME_TIME] = frameTimeNanos
        longCols[i + C_MONO_BEFORE] = monoBeforeNs
        longCols[i + C_MONO_AFTER] = monoAfterNs
        longCols[i + C_WRITE_DONE] = 0L // 占位；append 之后回填（见 setWriteDone）。
        longCols[i + C_THREAD_TOKEN] = threadToken.toLong()
        longCols[i + C_CPU_TIME] = cpuTimeNs
        longCols[i + C_CPU_PRESENT] = if (cpuPresent) 1L else 0L
        longCols[i + C_CPU_STATUS] = cpuStatus.toLong()
        longCols[i + C_BUFFER_GREW] = if (grew) 1L else 0L
        count++
        return row
    }

    /** 回填某行的 `write_done_ns`（在 [append] 之后采时钟调用）。 */
    fun setWriteDone(row: Int, writeDoneNs: Long) {
        longCols[row * LONG_COLUMNS + C_WRITE_DONE] = writeDoneNs
    }

    /** 保证容量 ≥ [required] 条记录；**返回本次是否发生了数组分配/复制**（供 `buffer_grew` 列区分探针自身尖峰）。 */
    private fun ensureCapacity(required: Int): Boolean {
        if (required * LONG_COLUMNS <= longCols.size) return false
        val currentCapacity = longCols.size / LONG_COLUMNS
        val newCapacity = maxOf(required, currentCapacity * 2, 16)
        longCols = longCols.copyOf(newCapacity * LONG_COLUMNS)
        return true
    }

    /** 把 [CSV_COMMENT] + 表头 + 全部检查点按**入缓冲顺序**写入 [out]（导出期调用一次）。 */
    fun appendCsv(out: Appendable, sessionId: String) {
        out.append(CSV_COMMENT).append('\n')
        out.append(CSV_HEADER).append('\n')
        for (i in 0 until count) {
            val li = i * LONG_COLUMNS
            val kindName = DanmakuCheckpointKind.entries[longCols[li + C_KIND].toInt()].name
            out.append(sessionId).append(',')
            out.append((i + 1).toString()).append(',') // checkpoint_seq：1-based，严格递增
            out.append(kindName).append(',')
            out.append(longCols[li + C_FRAME_ROW].toString()).append(',')
            out.append(longCols[li + C_TICK_SEQ].toString()).append(',')
            out.append(longCols[li + C_FRAME_TIME].toString()).append(',')
            out.append(longCols[li + C_MONO_BEFORE].toString()).append(',')
            out.append(longCols[li + C_MONO_AFTER].toString()).append(',')
            out.append(longCols[li + C_WRITE_DONE].toString()).append(',')
            out.append(longCols[li + C_THREAD_TOKEN].toString()).append(',')
            out.append(longCols[li + C_CPU_TIME].toString()).append(',')
            out.append(longCols[li + C_CPU_PRESENT].toString()).append(',')
            out.append(longCols[li + C_CPU_STATUS].toString()).append(',')
            out.append(longCols[li + C_BUFFER_GREW].toString()).append('\n')
        }
    }

    internal companion object {
        const val LONG_COLUMNS = 12

        private const val C_KIND = 0
        private const val C_FRAME_ROW = 1
        private const val C_TICK_SEQ = 2
        private const val C_FRAME_TIME = 3
        private const val C_MONO_BEFORE = 4
        private const val C_MONO_AFTER = 5
        private const val C_WRITE_DONE = 6
        private const val C_THREAD_TOKEN = 7
        private const val C_CPU_TIME = 8
        private const val C_CPU_PRESENT = 9
        private const val C_CPU_STATUS = 10
        private const val C_BUFFER_GREW = 11

        private val CSV_HEADER =
            "session_id,checkpoint_seq,kind,frame_row,tick_seq,frame_time_ns,mono_before_ns,mono_after_ns," +
                "write_done_ns,thread_token,cpu_time_ns,cpu_present,cpu_status,buffer_grew"

        private val CSV_COMMENT = buildString {
            append("# yanamix danmaku frame-checkpoint sidecar (temporary diagnostic; default-off, written only when\n")
            append("#   BOTH -Pyanamix.experiment.danmakuTraceDir=<dir> and -Pyanamix.experiment.danmakuCheckpoints=true).\n")
            append("# one row per callback checkpoint, in callback order. Three finite kinds:\n")
            append("#   TickAfterRecord  = just after recordTick (associates the tick row just appended; frame_row = that row).\n")
            append("#   DrawBeforePrepare= in onDraw at the prepare boundary (valid scale, BEFORE the original arrival sample,\n")
            append("#                      setHostSize NOT yet applied); frame_row = the draw row about to be appended.\n")
            append("#   DrawAfterRecord  = just after recordDraw (associates the draw row just appended).\n")
            append("# These are CALLBACK-BODY BOUNDARIES ONLY -- NOT a Compose scene phase, recomposition/layout stage or GPU\n")
            append("#   present. frame_time_ns is the RAW Compose withFrameNanos value and uses a DIFFERENT clock basis than\n")
            append("#   mono_*_ns; never subtract across the two series, and there is no present/frame-rate signal here.\n")
            append("# clocks: mono_before_ns/mono_after_ns/write_done_ns use the probe's ONE monotonic clock (System.nanoTime on\n")
            append("#   desktop), the SAME clock as the frame CSV arrival/start/end columns, so they are mutually comparable.\n")
            append("#   Per checkpoint the window is: mono_before -> (read current-thread CPU time) -> mono_after -> (append +\n")
            append("#   possible array grow) -> write_done. So (mono_after - mono_before) is the CPU QUERY window and\n")
            append("#   (write_done - mono_after) is the APPEND+GROW window (the probe's own record cost, measured, NOT zero).\n")
            append("# cpu_time_ns = ThreadMXBean.getCurrentThreadCpuTime() raw value: an API-reported CUMULATIVE per-thread CPU\n")
            append("#   counter, only meaningful when differenced between two rows that share the SAME thread_token. It MUST NOT be\n")
            append("#   subtracted from mono_*_ns or from a JFR UTC timestamp (different origins). The difference is a counter\n")
            append("#   difference, NOT an exact 'busy window'. A CLI probe on this machine's JBR 21.0.10 once showed ~15.625 ms\n")
            append("#   steps (0 during sleep) -- a ONE-OFF CLI observation, NOT a fixed resolution or error bound for this\n")
            append("#   recording session or any future platform. So a per-row delta of 0 does NOT prove the thread did no CPU\n")
            append("#   work; a large delta must be read together with granularity / read perturbation / other threads' work.\n")
            append("# cpu_present / cpu_status: cpu_present=1 means cpu_time_ns is a REAL value (a real 0 is valid, present stays\n")
            append("#   1). cpu_present=0 means the value is UNAVAILABLE and cpu_time_ns must NOT be read as 0: cpu_status=1\n")
            append("#   (platform returned -1) or cpu_status=2 (the read threw). Never clamp or fabricate a 0.\n")
            append("# buffer_grew: 1 if THIS append reallocated/copied the probe's numeric array (that grow happens AFTER the\n")
            append("#   CPU read, so it inflates write_done - mono_after, not the CPU query window); else 0.\n")
            append("# privacy: numeric + finite enum name + a random UUID only -- no danmaku text / media id / source URI /\n")
            append("#   user file names / credentials, and no real thread name / java id / os id (thread_token is anonymous).\n")
            append("# There is no fixed row/sec cap here: no truncation, no dropped tail.")
        }
    }
}
