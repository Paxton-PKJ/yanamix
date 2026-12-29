package me.paxton.yanamix.danmaku.ui

/**
 * 弹幕帧探针的**同会话回调检查点**取值集合（临时诊断，默认关闭；见 [DanmakuFrameTrace] 与
 * `docs/work/72373f00-…-danmaku-frame-pacing/frame-checkpoint-probe.md`）。
 *
 * 定位：
 * - 只在**桌面**存在、且**同时**满足「帧探针已开启」（`yanamix.experiment.danmakuTraceDir`）且
 *   `yanamix.experiment.danmakuCheckpoints=true` 时才被采集；两者任一缺失时本集合不进任何路径。
 * - 每个检查点记录一次**当前线程 CPU 时间**采样与 `mono_before → cpu → mono_after → append → write_done` 的
 *   单调误差区间，用来事后区分「该回调线程**确实在跑 CPU**」与「壁钟间隔大、但 CPU 增量小（多为等待/阻塞）」。
 * - 取值在编译期**封闭**（只此三类），CSV 写枚举名；载荷**不含**弹幕文本 / 媒体 id / 来源 URI / 凭据 / 真实线程名。
 * - 本集合**不是** scene phase、**不是** GPU present，也**不**表示任何布局/重组阶段：它只标注**回调体的边界**
 *   （见下方每项的精确位置）。**不**据它单独断定 jank 根因。
 */
internal enum class DanmakuCheckpointKind {
    /**
     * 紧跟在 [DanmakuFrameTrace.recordTick] **完成之后**（原 `withFrameNanos` 回调内）。
     * 关联**刚追加的 tick 帧行**：`frame_row = 该 tick 的 1-based 行号`、`tick_seq = 当前 tick 序号`、
     * `frame_time_ns = 当前 tick 的 `frameTimeNanos``。它同时是「原 recordTick 尾部计量窗口」的下界——
     * `tick.end_ns`（帧 CSV）到本检查点的 `mono_before/mono_after` 覆盖 `recordTick` 的收尾（取 state 快照参数
     * 与缓冲追加），**不**等同于纯 append 的 CPU/耗时。
     */
    TickAfterRecord,

    /**
     * 在 Canvas `onDraw` 内、**合法缩放系数（`s > 0`）判定通过且 [RollingDrawProbe.reset] 之后、紧邻原 `onDraw`
     * 的 arrival 采样之前**。这不是「onDraw 的第一条指令」，而是原 `prepare` 边界（`setHostSize` **尚未**执行）。
     * 关联**即将追加的 draw 帧行**：`frame_row = 当前缓冲行数 + 1`、`tick_seq = 最近一次 tick 序号`。
     * **不**在会因非法缩放提前 `return`（该路径不会追加 draw 行）之处产生孤立点。
     */
    DrawBeforePrepare,

    /**
     * 紧跟在 [DanmakuFrameTrace.recordDraw] **完成之后**。关联**刚追加的 draw 帧行**：
     * `frame_row = 该 draw 的 1-based 行号`。与 [TickAfterRecord] 对称，构成「原 recordDraw 尾部计量窗口」。
     */
    DrawAfterRecord,
}

/**
 * 解析检查点开关的诊断属性值 → 是否启用。
 *
 * 语义与既有 `parseDanmakuMotionMode` 保持一致的严格度：
 * - `null` → `false`（**未设置**属性；保持默认关闭）。
 * - 显式 `true` / `false`（去首尾空白、大小写不敏感）→ 对应布尔值。
 * - **其他任何显式值（含空字符串 / 全空白）→ 抛 [IllegalArgumentException]`，绝不静默回退到「未设置」**：
 *   空/空白是被**显式设置**了属性，属非法实验参数，与写错的 token 同等对待。
 *
 * 属性名 `yanamix.experiment.danmakuCheckpoints` 的读取在平台层（桌面工厂）；本函数只做纯值解析，便于 common 回归。
 */
internal fun parseDanmakuCheckpoints(raw: String?): Boolean {
    if (raw == null) return false
    return when (raw.trim().lowercase()) {
        "true" -> true
        "false" -> false
        else -> throw IllegalArgumentException(
            "Unsupported yanamix.experiment.danmakuCheckpoints='$raw'. " +
                "Valid values: true, false; omit the property to keep the checkpoint sidecar disabled.",
        )
    }
}
