package me.paxton.yanamix.danmaku.ui

import me.paxton.yanamix.danmaku.api.DanmakuDiagnosticLogger
import me.paxton.yanamix.danmaku.api.error
import me.paxton.yanamix.danmaku.api.info

import java.io.File
import java.lang.management.ManagementFactory
import java.lang.management.ThreadMXBean
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import java.time.Instant
import jdk.jfr.FlightRecorder

/** 桌面原始帧探针的启动属性名（由 app/desktop 的 JavaExec 参数 provider 从同名 Gradle 属性透传）。 */
internal const val DANMAKU_TRACE_DIR_PROPERTY = "yanamix.experiment.danmakuTraceDir"

/**
 * 桌面回调检查点 sidecar 的启动属性名。本项目**不在** app/desktop 的透传清单里（不改 `app/desktop/build.gradle.kts`）：
 * 它由同一会话采样入口 `yanamix-timeline-jfr.init.gradle` 从同名 Gradle 属性映射为应用 JVM 的
 * `-Dyanamix.experiment.danmakuCheckpoints=true`（`capture-calibrated-trace.ps1 -Checkpoints`）。
 */
internal const val DANMAKU_CHECKPOINTS_PROPERTY = "yanamix.experiment.danmakuCheckpoints"

/** checkpoints CSV 的 `cpu_status` 取值（写入 [DanmakuCheckpointBuffer]；见其注释）。 */
internal object CheckpointCpuStatus {
    /** 平台返回了一个真实值（含真实 0）。 */
    const val VALID = 0

    /** 平台返回 -1（不支持/未启用），该行 `cpu_time_ns` 不可用。 */
    const val UNAVAILABLE = 1

    /** 读取抛异常，该行 `cpu_time_ns` 不可用（不吞成 0）。 */
    const val ERROR = 2
}

/**
 * 桌面探针的**单调纳秒时钟** seam（typed SAM，返回 primitive `long`）：热路径直接 `invokeinterface ()J`，
 * **不**经 `Function0<Long>` 的 boxed `Long` / `Long.longValue()`。默认单例 [SystemNanoClock] 直接
 * `System.nanoTime()`；测试注入同一接口的替身来固定时刻，**不**逐帧新建 lambda、**不**装箱。
 *
 * 本 seam 只去除这一条泛型装箱路径；探针整体仍会在缓冲追加/扩容等处分配，**不**据此宣称诊断「零分配/零开销」。
 */
internal fun interface NanoClock {
    fun readNanos(): Long
}

/** [NanoClock] 的默认实现（进程内单例对象）：直接 `System.nanoTime()`，不逐帧重建。 */
internal object SystemNanoClock : NanoClock {
    override fun readNanos(): Long = System.nanoTime()
}

/**
 * 当前线程 CPU 时间采样源（桌面 typed seam，返回 primitive `Long`）：热路径只调这一个方法，**不**逐检查点分配
 * 对象/字符串/lambda。由 [DesktopDanmakuFrameTrace] 在启用检查点时持有一次。
 *
 * 约定：返回值为当前线程**累计** CPU 时间（ns，仅在同一个 thread token 内相邻相减有意义）；平台不支持/未启用返回
 * `-1`；读取失败抛异常（**不**静默返回 0）。
 */
internal interface ThreadCpuTimeSource {
    fun readCpuTimeNs(): Long
}

/**
 * [ThreadCpuTimeSource] 的真实实现：`ThreadMXBean.getCurrentThreadCpuTime()`。
 *
 * 初始化期（[createOrFail]）检查平台 `isCurrentThreadCpuTimeSupported` 与 `isThreadCpuTimeEnabled`——任一不满足即
 * **显式抛错**（**不**静默回退、**不**全局 `setThreadCpuTimeEnabled(true)`）。管理对象只在启用检查点时取一次。
 *
 * **读值语义（勿当精确计时）**：`getCurrentThreadCpuTime()` 返回 API 报告的**当前线程累计 CPU 计数**；其差值只是
 * 累计计数之差，**不是**「该线程精确忙了多久」的测量。本机 JBR 21.0.10 CLI 试探中曾观察到约 15,625,000 ns
 * （≈15.625 ms）的**增量台阶**（`sleep` 期间增量恰 0）——这是**该次 CLI 观察**，**不是**录制会话或未来平台的固定
 * 分辨率、更**不是**误差上界。故单点增量 0 **不**证明线程未跑 CPU；大增量也须结合粒度/读取扰动/区间内其它线程
 * 工作一起读，**不**据此新建固定 15.625 ms 分类/容差/clamp。
 */
internal class JavaThreadCpuTimeSource private constructor(
    private val bean: ThreadMXBean,
) : ThreadCpuTimeSource {

    override fun readCpuTimeNs(): Long = bean.currentThreadCpuTime

    internal companion object {
        fun createOrFail(): JavaThreadCpuTimeSource {
            val bean = ManagementFactory.getThreadMXBean()
            if (!bean.isCurrentThreadCpuTimeSupported) {
                throw IllegalStateException(
                    "$DANMAKU_CHECKPOINTS_PROPERTY=true but this JVM does not support current-thread CPU time " +
                        "(ThreadMXBean.isCurrentThreadCpuTimeSupported=false); the checkpoint sidecar cannot be " +
                        "produced. Omit the property to keep it disabled.",
                )
            }
            if (!bean.isThreadCpuTimeEnabled) {
                throw IllegalStateException(
                    "$DANMAKU_CHECKPOINTS_PROPERTY=true but thread CPU time is disabled on this JVM " +
                        "(ThreadMXBean.isThreadCpuTimeEnabled=false); the probe intentionally does not globally " +
                        "enable it. Omit the property to keep the checkpoint sidecar disabled.",
                )
            }
            return JavaThreadCpuTimeSource(bean)
        }
    }
}

/**
 * 桌面平台探针工厂：读 JVM 系统属性 [DANMAKU_TRACE_DIR_PROPERTY]。
 *
 * - **未设置**（null）→ 返回 null：不创建探针、不新增任何协程/文件/时钟读/IO。若此时
 *   [DANMAKU_CHECKPOINTS_PROPERTY]=true 被显式请求，则**显式抛错**（检查点 sidecar 依赖帧探针，不能「宣称开启却未采」）。
 * - **显式空白**（`""` / 全空白）→ 抛 [IllegalArgumentException]，绝不静默当「未设置」。
 * - **显式目录**：不存在则尝试创建（`mkdirs`）；仍非目录 → 抛 [IllegalArgumentException]，绝不静默回退。
 *
 * [DANMAKU_CHECKPOINTS_PROPERTY] 由 [parseDanmakuCheckpoints] 严格解析（非法值抛错）；为 true 时**才**创建
 * 当前线程 CPU 采样源（见 [JavaThreadCpuTimeSource.createOrFail]）与检查点缓冲；为 false 时**不碰** `ThreadMXBean`、
 * **不**读新时钟、**不**分配检查点缓冲、**不**写额外文件。
 *
 * 每次调用生成一份**独立 UUID** 命名的输出文件，天然不与既有 capture 冲突（写入见 [DesktopDanmakuFrameTrace.export]）：
 * 帧 CSV 为 `danmaku-frame-trace-<UUID>.csv`，时间线 sidecar 为 `danmaku-frame-trace-<UUID>.timeline.csv`，检查点
 * sidecar（仅启用时）为 `danmaku-frame-trace-<UUID>.checkpoints.csv`（三者同 UUID）。
 */
internal actual fun openDanmakuFrameTrace(
    modeName: String,
    logger: DanmakuDiagnosticLogger,
): DanmakuFrameTrace? {
    val raw = System.getProperty(DANMAKU_TRACE_DIR_PROPERTY)
    val checkpointsEnabled = parseDanmakuCheckpoints(System.getProperty(DANMAKU_CHECKPOINTS_PROPERTY))
    if (raw == null) {
        require(!checkpointsEnabled) {
            "$DANMAKU_CHECKPOINTS_PROPERTY=true requires $DANMAKU_TRACE_DIR_PROPERTY to be set; the checkpoint " +
                "sidecar is part of the frame trace probe and cannot be produced without it. " +
                "Omit either property to keep this disabled."
        }
        return null
    }
    val dir = raw.trim()
    require(dir.isNotEmpty()) {
        "$DANMAKU_TRACE_DIR_PROPERTY was set to a blank value; a directory path is required " +
            "(omit the property entirely to keep the probe disabled)."
    }
    val directory = File(dir)
    if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) {
        throw IllegalArgumentException(
            "$DANMAKU_TRACE_DIR_PROPERTY='$raw' is not a directory and could not be created.",
        )
    }
    val sessionId = java.util.UUID.randomUUID().toString()
    // 仅当检查点被显式请求时才取管理对象（不支持/未启用 → 初始化期显式抛错）。
    val cpuTimeSource = if (checkpointsEnabled) JavaThreadCpuTimeSource.createOrFail() else null
    return DesktopDanmakuFrameTrace(
        targetFile = File(directory, "danmaku-frame-trace-$sessionId.csv"),
        sessionId = sessionId,
        modeName = modeName,
        checkpointsOn = checkpointsEnabled,
        cpuTimeSource = cpuTimeSource,
        logger = logger,
    )
}

/**
 * 桌面实现：热路径只读 `System.nanoTime()` + 追加 primitive 缓冲 + 整数计数（**不**逐条分配对象；容量不足时缓冲
 * 扩容会分配/复制数组，见 [DanmakuFrameTraceBuffer]）；所有记录在组合期累积于内存，[close]（退出播放页）时切到
 * **非守护**后台线程一次性导出 CSV 与时间线 sidecar（以及启用时的检查点 sidecar）。
 *
 * **线程与发生顺序**：只有 UI 线程调用记录方法（tick 走 withFrameNanos 协程、draw 走 onDraw、播放边界走
 * [recordPlaybackDiagnostic]、检查点走 [recordCheckpoint]）与 [close]（组合期 onDispose），故计数器与缓冲无并发写；
 * [close] 置 `closed` 后再 `Thread.start()`，`start()` 之前的写入 happens-before 后台线程读取，故后台线程读缓冲安全。
 * [close] 后到达的回调在采样范围外，按 `closed` 直接返回、**不**触碰已封存数据（不截断、不改已有记录）；故后台读到的
 * 内容即导出内容。`closed` 只在 UI 线程读写，无并发可见性问题。
 *
 * **时间线 sidecar**：`mono_before → (JFR marker + Instant.now) → mono_after` 只在**低频播放边界**采，**不**逐帧
 * 读 UTC、**不**逐帧建 JFR Event；未挂到任何 [DanmakuHostState] 的 trace 只会有开/关两条 marker。
 *
 * **回调检查点 sidecar**（仅 [checkpointsEnabled]）：逐检查点采 当前线程 CPU 时间 与单调误差区间（见
 * [DanmakuCheckpointBuffer]）；`String`/lambda 不进入热路径（采样源与方法都为已构造对象）。检查点自身开销（query 与
 * append+可能的扩容）被 `mono_*`/`write_done` 量出并写入 CSV，**不**宣称零开销。
 */
internal class DesktopDanmakuFrameTrace(
    internal val targetFile: File,
    private val sessionId: String,
    private val modeName: String,
    /** 是否启用检查点 sidecar。关闭时**不**创建检查点缓冲、**不**查线程 token；测试可显式传 false 证明「关闭时零 CPU 查询」。 */
    private val checkpointsOn: Boolean = false,
    /** 当前线程 CPU 采样源；仅在 [checkpointsOn] 为 true 时被使用（工厂在关闭时为 null，不碰 `ThreadMXBean`）。 */
    private val cpuTimeSource: ThreadCpuTimeSource? = null,
    /** 单调时钟（与帧 CSV 同源）；默认 [SystemNanoClock]（直接 `System.nanoTime()`），测试可注入同一 [NanoClock] 接口。 */
    private val nanoClock: NanoClock = SystemNanoClock,
    private val logger: DanmakuDiagnosticLogger = DanmakuDiagnosticLogger.Noop,
) : DanmakuFrameTrace {

    /** 同 UUID 的时间线 sidecar（帧 CSV 名去掉 `.csv` 后追加 `.timeline.csv`）。 */
    internal val timelineFile: File =
        File(targetFile.parentFile, targetFile.name.removeSuffix(".csv") + ".timeline.csv")

    /** 同 UUID 的检查点 sidecar（仅启用检查点时导出）。 */
    internal val checkpointsFile: File =
        File(targetFile.parentFile, targetFile.name.removeSuffix(".csv") + ".checkpoints.csv")

    private val buffer = DanmakuFrameTraceBuffer()
    private val unifiedCapture = System.getProperty("yanamix.diagnostics.captureDir") != null
    private val timeline = DanmakuTimelineBuffer()
    // 检查点缓冲与 trace-local 线程 token 表：仅启用检查点时存在（关闭时恒 null，热路径首次判空即返回）。
    private val checkpoints: DanmakuCheckpointBuffer? =
        if (checkpointsOn) DanmakuCheckpointBuffer() else null
    // 同 [Thread] 对象同 token（identity），不按名合并；Int 值落在 Integer 缓存内，查表不新增分配。
    private val threadTokens: java.util.IdentityHashMap<Thread, Int>? =
        if (checkpointsOn) java.util.IdentityHashMap<Thread, Int>() else null
    private var nextThreadToken = 0
    // CPU 采样临时字段：避免每次检查点分配对象，写入后立即被缓冲读取。
    private var cpuScratchNs = 0L
    private var cpuScratchPresent = false
    private var cpuScratchStatus = CheckpointCpuStatus.VALID
    // 统计（导出时打印，供识别不可用/异常与真实 0；非上限、不用于截断）。
    private var checkpointTotal = 0L
    private var cpuZeroCount = 0L
    private var cpuUnavailableCount = 0L
    private var cpuErrorCount = 0L

    private var tickSeq = 0L
    private var markerSeq = 0L
    private var lastFrameTimeNanos = 0L
    // 最近一次 tick 进入前是否在等待 wall 重锚；draw 记录复用该值（见 DanmakuFrameTrace.recordDraw）。
    private var lastAnchorResetPending = false
    private var measureCalls = 0L
    private var layoutMiss = 0L
    private var layoutClear = 0L
    private var closed = false

    init {
        require(!checkpointsOn || cpuTimeSource != null) {
            "checkpointsOn=true requires a cpuTimeSource; the desktop factory always supplies one when enabled."
        }
        ensureMarkerRegistered()
        // 打开边界：每个 trace 一条，先于任何 tick/播放事件。
        emitMarker(DanmakuPlaybackDiagnosticEvent.TraceOpened, positionMs = null, speed = null)
    }

    /** 测试 seam：close 起动的**非守护**后台导出线程（close 前为 null）。离线测试可 join 它取得「导出已完成」的显式信号，不靠固定 sleep。 */
    internal var exportThread: Thread? = null
        private set

    /** 测试 seam：已缓冲的 marker 数（用于断言 close 后晚到记录不写缓冲）。 */
    internal val timelineRowCount: Int get() = timeline.rowCount

    /** 测试 seam：已缓冲的检查点数（关闭时为 0）。 */
    internal val checkpointRowCount: Int get() = checkpoints?.rowCount ?: 0

    override val checkpointsEnabled: Boolean get() = checkpointsOn

    override fun nowNanos(): Long = nanoClock.readNanos()

    override fun onWidthMeasure() {
        if (closed) return
        measureCalls++
    }

    override fun onLayoutMiss() {
        if (closed) return
        layoutMiss++
    }

    override fun onLayoutClear() {
        if (closed) return
        layoutClear++
    }

    /**
     * 记录一条**低频播放边界**：在同一调用点采 `nano_before → (JFR marker.begin/commit) → Instant.now →
     * nano_after`，把单调区间、`Instant.now` 旁证（完整 UTC 纳秒）、共同 UUID 与当时的 tick 序号写进 sidecar。
     * JFR marker 的 `startTime` 与 `nano_before/after` 夹住同一时刻，是离线校准绑定两时钟的**唯一**依据
     * （见 `DanmakuTimelineCalibration`）；`Instant.now` 只作记录旁证，不参与偏移推导。只接受有限枚举，
     * 无媒体/文本/URI/凭据。
     *
     * 关闭后（[closed]）直接返回、**不**触碰已封存缓冲。
     */
    override fun recordPlaybackDiagnostic(
        event: DanmakuPlaybackDiagnosticEvent,
        positionMs: Long?,
        speed: Float?,
    ) {
        if (closed) return
        emitMarker(event, positionMs, speed)
    }

    private fun emitMarker(event: DanmakuPlaybackDiagnosticEvent, positionMs: Long?, speed: Float?) {
        val seq = ++markerSeq
        // JFR 事件对象与字段在**区间之外**准备，避免把分配计入误差区间；区间内只有真正的时钟读与 marker 提交。
        val marker = DanmakuTraceMarkerEvent()
        marker.sessionId = sessionId
        marker.markerSeq = seq
        marker.kind = event.ordinal
        val before = nanoClock.readNanos()
        marker.begin()
        marker.commit()
        val utc = Instant.now()
        val after = nanoClock.readNanos()
        timeline.append(
            markerSeq = seq,
            kindOrdinal = event.ordinal,
            monoBeforeNs = before,
            monoAfterNs = after,
            utcEpochSecond = utc.epochSecond,
            utcNano = utc.nano,
            tickSeq = tickSeq,
            positionMs = positionMs,
            speed = speed,
        )
    }

    override fun recordTick(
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
    ) {
        if (closed) return
        tickSeq++
        lastFrameTimeNanos = frameTimeNanos
        lastAnchorResetPending = anchorResetPending
        recordUnifiedCallback("tick", frameTimeNanos, arrivalNanos, startNanos, endNanos, visibleCount)
        buffer.append(
            eventIsDraw = false,
            tickSequence = tickSeq,
            frameTimeNanos = frameTimeNanos,
            arrivalNanos = arrivalNanos,
            startNanos = startNanos,
            endNanos = endNanos,
            paused = paused,
            motionPosMs = motionPosMs,
            playbackSpeed = playbackSpeed,
            danmakuSpeed = danmakuSpeed,
            visibleCount = visibleCount,
            hostWidth = hostWidth,
            hostHeight = hostHeight,
            canvasWidth = canvasWidth,
            canvasHeight = canvasHeight,
            density = density,
            fontScale = fontScale,
            strokeWidth = strokeWidth,
            displayAreaRatio = displayAreaRatio,
            globalOffsetMs = globalOffsetMs,
            anchorResetPending = anchorResetPending,
            measureCalls = measureCalls,
            layoutMiss = layoutMiss,
            layoutClear = layoutClear,
            repEntryTimeMs = 0L,
            repTrack = -1,
            repXP = 0.0,
            repXPhysical = 0f,
        )
    }

    override fun recordDraw(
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
        repEntryTimeMs: Long,
        repTrack: Int,
        repXP: Double,
        repXPhysical: Float,
    ) {
        if (closed) return
        recordUnifiedCallback("draw", lastFrameTimeNanos, arrivalNanos, startNanos, endNanos, visibleCount)
        buffer.append(
            eventIsDraw = true,
            tickSequence = tickSeq,
            frameTimeNanos = lastFrameTimeNanos,
            arrivalNanos = arrivalNanos,
            startNanos = startNanos,
            endNanos = endNanos,
            paused = paused,
            motionPosMs = motionPosMs,
            playbackSpeed = playbackSpeed,
            danmakuSpeed = danmakuSpeed,
            visibleCount = visibleCount,
            hostWidth = hostWidth,
            hostHeight = hostHeight,
            canvasWidth = canvasWidth,
            canvasHeight = canvasHeight,
            density = density,
            fontScale = fontScale,
            strokeWidth = strokeWidth,
            displayAreaRatio = displayAreaRatio,
            globalOffsetMs = globalOffsetMs,
            // draw 不单独传 anchor_reset_pending：复用最近一次 tick 的同值（见 DanmakuFrameTrace.recordDraw）。
            anchorResetPending = lastAnchorResetPending,
            measureCalls = measureCalls,
            layoutMiss = layoutMiss,
            layoutClear = layoutClear,
            repEntryTimeMs = repEntryTimeMs,
            repTrack = repTrack,
            repXP = repXP,
            repXPhysical = repXPhysical,
        )
    }

    private fun recordUnifiedCallback(kind: String, frame: Long, arrival: Long, start: Long, end: Long, visible: Int) {
        if (!unifiedCapture) return
        DanmakuCallbackEvent().also {
            it.sessionId = sessionId
            it.tickSequence = tickSeq
            it.kind = kind
            it.frameTimeNano = frame
            it.arrivalNano = arrival
            it.startNano = start
            it.endNano = end
            it.visibleCount = visible
            it.commit()
        }
    }

    /**
     * 记录一个回调检查点。检查点关闭（[checkpoints] 为 null）或已 [closed] 时**直接返回**（不读线程 CPU、不读时钟、
     * 不追加、不查线程 token）。
     *
     * 采集在**同一调用点**按序完成：`mono_before → 读当前线程 CPU 时间 → mono_after → append（含可能的扩容）→
     * write_done`。行关联的是**帧 CSV 的行号**（1-based）：Tick/Draw-after 取刚追加行的行号；Draw-before 取**即将追加**
     * 行的行号（当前行数 + 1）。`frame_time_ns` 保留原 Compose 时钟原值（**不**跨减）。
     */
    override fun recordCheckpoint(kind: DanmakuCheckpointKind) {
        val cp = checkpoints ?: return
        if (closed) return
        val frameRow = when (kind) {
            DanmakuCheckpointKind.TickAfterRecord -> buffer.rowCount
            DanmakuCheckpointKind.DrawBeforePrepare -> buffer.rowCount + 1
            DanmakuCheckpointKind.DrawAfterRecord -> buffer.rowCount
        }
        val token = threadTokenFor(Thread.currentThread())
        val monoBefore = nanoClock.readNanos()
        sampleCpu()
        val monoAfter = nanoClock.readNanos()
        val row = cp.append(
            kindOrdinal = kind.ordinal,
            frameRow = frameRow,
            tickSeq = tickSeq,
            frameTimeNanos = lastFrameTimeNanos,
            monoBeforeNs = monoBefore,
            monoAfterNs = monoAfter,
            threadToken = token,
            cpuTimeNs = cpuScratchNs,
            cpuPresent = cpuScratchPresent,
            cpuStatus = cpuScratchStatus,
        )
        // append 之后再采 write_done：量出「追加 + 可能的扩容」这段开销（在 CPU 读取之后）。
        cp.setWriteDone(row, nanoClock.readNanos())
        checkpointTotal++
    }

    /** 同一 [Thread] 对象返回同一 token（identity，不按名合并）；首次出现登记下一个整数。 */
    private fun threadTokenFor(thread: Thread): Int {
        val tokens = threadTokens!!
        val existing: Int? = tokens[thread]
        if (existing != null) return existing
        val token = nextThreadToken++
        tokens[thread] = token
        return token
    }

    /** 读一次当前线程 CPU 时间，写入临时字段；不可用/异常**不**伪成 0（置 present=false 并计数）。 */
    private fun sampleCpu() {
        val source = cpuTimeSource!!
        try {
            val value = source.readCpuTimeNs()
            if (value < 0L) {
                cpuScratchNs = 0L
                cpuScratchPresent = false
                cpuScratchStatus = CheckpointCpuStatus.UNAVAILABLE
                cpuUnavailableCount++
            } else {
                cpuScratchNs = value
                cpuScratchPresent = true
                cpuScratchStatus = CheckpointCpuStatus.VALID
                if (value == 0L) cpuZeroCount++
            }
        } catch (e: Exception) {
            // 只捕获 Exception；不吞成真实 0，标记 ERROR 并计数（导出时报告），让读取失败可见。VM 级 Error 不吞。
            cpuScratchNs = 0L
            cpuScratchPresent = false
            cpuScratchStatus = CheckpointCpuStatus.ERROR
            cpuErrorCount++
        }
    }

    override fun close() {
        if (closed) return
        // 关闭边界：必须在封存前写入缓冲（此后不再接受任何记录）。
        emitMarker(DanmakuPlaybackDiagnosticEvent.TraceClosed, positionMs = null, speed = null)
        closed = true
        val rows = buffer.rowCount
        val markers = timeline.rowCount
        val checkpointRows = checkpoints?.rowCount ?: 0
        // 统计快照：在 start() 之前读，happens-before 后台线程（与缓冲同理）。
        val cpTotal = checkpointTotal
        val cpZero = cpuZeroCount
        val cpUnavailable = cpuUnavailableCount
        val cpError = cpuErrorCount
        // 非守护线程：正常退出（窗口关闭 → main 返回）时 JVM 会等它写完，避免导出被进程退出杀掉。
        // 置 closed 后 UI 回调不再写缓冲；Thread.start() 前的写入 happens-before 该线程的读取，导出快照稳定。
        val worker = Thread(
            { export(rows, markers, checkpointRows, cpTotal, cpZero, cpUnavailable, cpError) },
            "yanamix-danmaku-frame-trace-writer",
        )
        worker.isDaemon = false
        exportThread = worker
        worker.start()
    }

    private fun export(
        frameRows: Int,
        markerRows: Int,
        checkpointRows: Int,
        cpTotal: Long,
        cpZero: Long,
        cpUnavailable: Long,
        cpError: Long,
    ) {
        exportFrameCsv(frameRows)
        exportTimelineCsv(markerRows)
        // 检查点 sidecar 与帧/timeline **独立成败**：它自己的写失败不改变前两者的结果。
        if (checkpoints != null) {
            exportCheckpointsCsv(checkpointRows, cpTotal, cpZero, cpUnavailable, cpError)
        }
    }

    private fun exportFrameCsv(rows: Int) {
        val tmp = File(targetFile.parentFile, targetFile.name + ".part")
        try {
            targetFile.parentFile?.mkdirs()
            // CREATE_NEW：同名 .part 若已存在则**显式失败**，绝不覆盖既有字节（避免污染/静默覆盖残留）。
            Files.newBufferedWriter(
                tmp.toPath(),
                StandardCharsets.UTF_8,
                StandardOpenOption.CREATE_NEW,
                StandardOpenOption.WRITE,
            ).use { writer -> buffer.appendCsv(writer, sessionId, modeName) }
            // 无 REPLACE_EXISTING / 无 ATOMIC_MOVE：目标为独立 UUID 名，若已存在则显式失败而非覆盖。
            Files.move(tmp.toPath(), targetFile.toPath())
            logger.info("DanmakuFrameTrace", "Frame trace export complete: ${targetFile.absolutePath} rows=$rows")
        } catch (e: Exception) {
            // 只捕获 Exception：VM 级 Error（如 OOM）**不**吞掉、**不**伪装 export complete，任其自然抛出。
            logger.error(
                tag = "DanmakuFrameTrace",
                message = "Frame trace export failed for ${targetFile.absolutePath}: $e" +
                    " (existing bytes kept; partial data, if any, at ${tmp.absolutePath})",
                cause = e,
            )
        }
    }

    private fun exportTimelineCsv(markers: Int) {
        val tmp = File(timelineFile.parentFile, timelineFile.name + ".part")
        try {
            timelineFile.parentFile?.mkdirs()
            // 与帧 CSV 同规：CREATE_NEW，绝不覆盖既有字节。
            Files.newBufferedWriter(
                tmp.toPath(),
                StandardCharsets.UTF_8,
                StandardOpenOption.CREATE_NEW,
                StandardOpenOption.WRITE,
            ).use { writer -> timeline.appendCsv(writer, sessionId) }
            Files.move(tmp.toPath(), timelineFile.toPath())
            logger.info(
                tag = "DanmakuFrameTrace",
                message = "Timeline sidecar export complete: ${timelineFile.absolutePath} markers=$markers",
            )
        } catch (e: Exception) {
            logger.error(
                tag = "DanmakuFrameTrace",
                message = "Timeline sidecar export failed for ${timelineFile.absolutePath}: $e" +
                    " (existing bytes kept; partial data, if any, at ${tmp.absolutePath})",
                cause = e,
            )
        }
    }

    private fun exportCheckpointsCsv(
        rows: Int,
        total: Long,
        zero: Long,
        unavailable: Long,
        error: Long,
    ) {
        val cp = checkpoints ?: return
        val tmp = File(checkpointsFile.parentFile, checkpointsFile.name + ".part")
        try {
            checkpointsFile.parentFile?.mkdirs()
            // 与帧/timeline 同规：CREATE_NEW，绝不覆盖既有字节。
            Files.newBufferedWriter(
                tmp.toPath(),
                StandardCharsets.UTF_8,
                StandardOpenOption.CREATE_NEW,
                StandardOpenOption.WRITE,
            ).use { writer -> cp.appendCsv(writer, sessionId) }
            Files.move(tmp.toPath(), checkpointsFile.toPath())
            // 统计告知：真实 0 / 不可用(-1) / 异常 分别报告（不把不可用当 0）。
            logger.info(
                tag = "DanmakuFrameTrace",
                message = "Checkpoint sidecar export complete: ${checkpointsFile.absolutePath} rows=$rows " +
                    "cpu_valid=${total - unavailable - error} cpu_zero=$zero cpu_unavailable=$unavailable cpu_error=$error",
            )
        } catch (e: Exception) {
            logger.error(
                tag = "DanmakuFrameTrace",
                message = "Checkpoint sidecar export failed for ${checkpointsFile.absolutePath}: $e" +
                    " (existing bytes kept; partial data, if any, at ${tmp.absolutePath})",
                cause = e,
            )
        }
    }

    internal companion object {
        // 由 JVM 加载一次 Event 子类并注册到 FlightRecorder：注册后新 JFC 对该事件的 settings 才会作用于本进程。
        // 只在桌面探针首次创建时执行一次；JFR 未开录制时 commit() 自身即 no-op，不影响默认关闭路径。
        private var markerRegistered = false

        private fun ensureMarkerRegistered() {
            if (markerRegistered) return
            FlightRecorder.register(DanmakuTraceMarkerEvent::class.java)
            markerRegistered = true
        }
    }
}
