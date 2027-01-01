package me.paxton.yanamix.danmaku.ui

import me.paxton.yanamix.danmaku.api.DanmakuDiagnosticLogger

/**
 * 临时诊断：**原始帧探针**（默认关闭、显式开启），用于采集弹幕 `tick`/`draw` 的**回调耗时时间线**（在回调两端各读
 * 一次挂钟 `System.nanoTime` 夹取，含等待/阻塞，**不是**线程 CPU 时间）。
 *
 * 定位与边界（见 work `docs/work/72373f00-…-danmaku-frame-pacing/frame-diagnostics.md`）：
 * - 只在**桌面**存在，由 JVM 系统属性 `yanamix.experiment.danmakuTraceDir`（经 `app/desktop/build.gradle.kts`
 *   的 JavaExec 参数 provider 从同名 Gradle 属性透传）**显式开启**；未设置属性时 [openDanmakuFrameTrace]
 *   返回 `null`，**不创建**探针、不新增采样协程/文件/时钟读/IO。Android 无入口，恒返回 `null`。
 * - 本探针与 [DanmakuMotionMode]（四档运动模式）**正交**：探针在每个 [DanmakuHost] 实例自带的 trace session
 *   里记录当时生效的模式名。
 * - 它记录的是 `withFrameNanos`→tick 与 Canvas `onDraw` 的**回调耗时（挂钟）时间线**（回调两端
 *   `System.nanoTime` 之差，含等待/阻塞，**不是**线程 CPU 时间），**不是** GPU present、显示器
 *   刷新率或真实渲染帧率；CSV 里没有 present 信号，详见 [DanmakuFrameTraceBuffer] 的注释头。
 * - 开销（据实，**不**宣称「零影响」）：探针**开启**时，tick/draw 的核心 `start`→`end` 时间**包含**探针的整数计数
 *   钩子与（draw 的）代表位置写入；时钟读、state 元数据读取、primitive 缓冲追加与**数组扩容复制**发生在
 *   `recordTick`/`recordDraw` 内（在 `end` 之后），**不计入**当次 tick/draw 的 `start`→`end` 时长，但会增加该回调
 *   之后的负载、影响**下一回调/整帧预算**（扩容点由 CSV 的 `buffer_grew` 列标出，避免把探针自身尖峰直接归因产品）。
 *   **探针关闭**（不传属性）时工厂返回 `null`，热路径上的探针调用被 `null` 短路：不创建采样协程/文件、不读时钟、
 *   不做字符串格式化、不追加/分配；仍有**一次 `null` 检查**。本探针只覆盖**回调耗时时间线**，**不含** GPU present，
 *   **不**据此断言真实帧率或 jank 根因。采样**不设**固定帧/行/秒上限，**不**截断。
 *
 * 探针生命周期 = [DanmakuHost] 的组合期（打开播放页 → 退出播放页）。退出播放页时 [close] 触发**后台**导出，
 * 写完打印一行完整路径/rows/状态；失败写 stderr，不伪装完成、不影响正常播放。
 *
 * **时间线 sidecar（同会话校准）**：除 31 列帧 CSV 外，同一 session UUID 还会导出一份
 * `danmaku-frame-trace-<UUID>.timeline.csv`（[DanmakuTimelineBuffer]）。它只记录**低频播放边界**——trace 打开/关闭
 * 与 [DanmakuTimelineSink.recordPlaybackDiagnostic] 收到的事件——在同一调用点采 `mono_before → JFR marker +
 * Instant.now → mono_after` 的误差区间与完整 UTC 纳秒，供事后把帧 CSV（单调时钟）与 JFR（UTC）按共同 UUID +
 * marker_seq 对齐。它**不**逐帧记录、**不**设固定周期/条数上限/超时，也**不**含弹幕文本或媒体标识。
 *
 * **回调检查点 sidecar（同会话 CPU 佐证，需 `yanamix.experiment.danmakuCheckpoints=true`，默认关闭）**：额外导出
 * `danmaku-frame-trace-<UUID>.checkpoints.csv`（[DanmakuCheckpointBuffer]），逐检查点记录「当前线程累计 CPU 时间」
 * 与 `mono_before → cpu → mono_after → append → write_done` 的单调误差区间，用来事后区分「该回调线程确实在跑 CPU」
 * 与「壁钟间隔大、CPU 增量小」。它**不是** Compose scene phase、**不是** GPU present，也**不**据单次采样断定根因；
 * `getCurrentThreadCpuTime()` 是 API 报告的**累计计数**，其差值**不是**精确的 busy 窗口；单次 CLI 里曾见约 15.625 ms 的
 * 增量台阶，但那是**该次观察**、**不是**录制会话或未来平台的固定分辨率/误差上界，单点增量为 0 **不**证明未跑 CPU。
 * **不**设固定上限、**不**截断。见 [DanmakuCheckpointKind] 与 work `…/frame-checkpoint-probe.md`。
 */
internal interface DanmakuFrameTrace : DanmakuTimelineSink {

    /**
     * 本探针的**单调**纳秒时钟（桌面为 `System.nanoTime`）。同一个 trace 内的 arrival/start/end 都取自它，
     * 相互可比较；但它与 Compose `withFrameNanos` 提供的 `frameTimeNanos` **不是同一时钟基准**，不可跨减。
     */
    fun nowNanos(): Long

    /** 注入的文本测量器被实际调用一次（真实测宽，不含渲染 layout 缓存命中）。 */
    fun onWidthMeasure()

    /** 渲染 layout 缓存发生一次**真实 loader 未命中**（非缓存命中）。 */
    fun onLayoutMiss()

    /** 渲染 layout 缓存因超容量**整体 clear** 一次。 */
    fun onLayoutClear()

    /**
     * 记录一帧的 `tick` 事件（在 [DanmakuHostState.tick] 前后各取一次单调时钟）。
     * tickSequence/累计计数器由本 trace 内部维护（[recordDraw] 引用最近一次 tick 的序号）。
     *
     * [anchorResetPending] = 进入本次 `state.tick` **之前**状态机是否仍在等待 wall 重锚（[DanmakuHostState] 的
     * `needsAnchorReset` 只读快照）。**暂停**时该位只是 pending（`tick` 提前返回、未应用），故它关联「原 `updateSpeed`/
     * 恢复首 tick 保持位置」这一行为线索，但**不能**据此判定重复 `SpeedChanged`/重锚已复现或已应用。见
     * [DanmakuHostState.motionPosMs] 相关注释与 work `frame-diagnostics.md`。
     */
    fun recordTick(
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
    )

    /**
     * 记录一帧的 `draw` 事件（Canvas `onDraw` 内）。`rep*` 为在该帧**原绘制遍历**中就地捕获的**首条正在绘制
     * 的滚动弹幕**的匿名位置（无文本/id/来源）；无滚动条目时 `repTrack = -1`。
     *
     * draw 行不单独传 `anchor_reset_pending`：CSV 里复用**最近一次 tick** 的同值（CSV 列 `anchor_reset_pending`），
     * 便于把同一帧的 tick/draw 按该线索对齐。draw 的耗时含整数计数钩子与代表位置写入（见接口注释「开销」）。
     */
    fun recordDraw(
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
    )

    /**
     * 本探针是否**同时**启用了**回调检查点** sidecar（临时诊断，默认关闭）：只有桌面探针在
     * `yanamix.experiment.danmakuTraceDir` 已设置**且** `yanamix.experiment.danmakuCheckpoints=true` 时为 true。
     * 其他实现（含 Android 无入口与任何替身）默认返回 false。
     *
     * [DanmakuHost] 以**普通布尔条件**（`trace.checkpointsEnabled`）决定是否调用 [recordCheckpoint]——关闭时该分支
     * 不进入，**不**读线程 CPU 时间、**不**读新时钟、**不**分配检查点缓冲。
     */
    val checkpointsEnabled: Boolean get() = false

    /**
     * 记录一个回调体边界检查点（[DanmakuCheckpointKind]）。默认**无操作**——只有启用了检查点的桌面探针覆盖它。
     * 调用时机（由 [DanmakuHost] 在原 tick/draw 逻辑**之外**插入，**不**改任何几何/状态操作顺序）：
     * - [DanmakuCheckpointKind.TickAfterRecord]：`recordTick` 完成之后。
     * - [DanmakuCheckpointKind.DrawBeforePrepare]：`onDraw` 合法缩放判定通过后、原 arrival 采样之前。
     * - [DanmakuCheckpointKind.DrawAfterRecord]：`recordDraw` 完成之后。
     *
     * 实现须在**关闭后**直接返回（不读时钟、不追加），与 [recordTick]/[recordDraw] 的采样生命周期一致。
     */
    fun recordCheckpoint(kind: DanmakuCheckpointKind) {}

    /** 卸载/退出播放页时调用：切到后台线程完整导出并打印结果。幂等。 */
    fun close()
}

/**
 * 打开一个原始帧探针 session（每个 [DanmakuHost] 实例一个）。[modeName] 为当时生效的运动模式名
 * （[DanmakuMotionMode.name]，写进每条记录用于对齐单变量对照）。
 *
 * - 桌面：读 `yanamix.experiment.danmakuTraceDir`；**未设置**返回 `null`（不创建任何东西）；**显式空白/无法
 *   作为目录**抛 [IllegalArgumentException]，绝不静默回退。
 * - Android：恒返回 `null`（无用户入口，不新增 Android 配置）。
 */
internal expect fun openDanmakuFrameTrace(
    modeName: String,
    logger: DanmakuDiagnosticLogger = DanmakuDiagnosticLogger.Noop,
): DanmakuFrameTrace?
