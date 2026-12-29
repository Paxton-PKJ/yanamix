package me.paxton.yanamix.danmaku.ui

/**
 * 播放边界诊断事件的**有限**取值集合（临时诊断，默认关闭；见 [DanmakuFrameTrace] 与
 * `docs/work/72373f00-…-danmaku-frame-pacing/timeline-probe-design.md`）。
 *
 * 定位：
 * - 只描述「哪一类边界到达了」，**不含**任何媒体 id / 弹幕文本 / URI / 凭据 / 任意用户字符串。取值在编译期封闭，
 *   sidecar 里写枚举名，JFR 里写 ordinal（两者按名→ordinal 交叉核对，见 desktop 的校准读取）。
 * - [TraceOpened] / [TraceClosed] 由探针自身在自己的**同一调用点**记录；其余由 feature/player 在既有事件消费者
 *   **旁**记录（不改原处理顺序、暂停/重锚语义）。记录的是**消费端观测时刻**，不是 native 原始发射时刻。
 * - 高频的 `PositionChanged` **不**逐条记录：本枚举只承载低频播放边界，保持帧路径不被日志淹没。
 */
enum class DanmakuPlaybackDiagnosticEvent {
    /** 探针 session 打开（每个 trace 一条）。 */
    TraceOpened,

    /** 探针 session 关闭（每个 trace 一条，导出前写入缓冲）。 */
    TraceClosed,

    // ---- PlayerEvent.StateChanged 的各状态（消费端到达时刻；终态与中间态都在内）----
    StateIdle,
    StateLoading,
    StateReady,
    StateBuffering,
    StatePlaying,
    StatePaused,
    StateStopped,
    StateCompleted,
    StateError,
    StateReleased,

    /** `PlayerEvent.FirstFrameRendered`。 */
    FirstFrameRendered,

    /** `PlayerEvent.BufferingChanged(isBuffering = true)`。 */
    BufferingStarted,

    /** `PlayerEvent.BufferingChanged(isBuffering = false)`。 */
    BufferingEnded,

    /** `PlayerEvent.SeekCompleted`。 */
    SeekCompleted,

    /** `PlayerEvent.SpeedChanged`。 */
    SpeedChanged,
}

/**
 * 低频诊断记录的**接收端**（临时诊断）。由 [DanmakuHost] 在组合期把自己的 trace 挂到 [DanmakuHostState]，
 * 退出时解除并关闭。实现方（桌面 trace）负责在该调用点采单调时钟 / UTC / JFR marker 并写入自己的 sidecar。
 *
 * 线程契约与 [DanmakuHostState.recordPlaybackDiagnostic] 相同：调用发生在 Compose 效果/组合线程（桌面为 UI 线程），
 * 与 trace 的 tick/draw 记录、[close] 同线程，故实现无需自建并发写保护；但**关闭后**的实现必须直接返回、不写。
 */
interface DanmakuTimelineSink {
    /**
     * 记录一条播放边界。[positionMs] / [speed] 为**可空**：为 null 表示该事件未携带该量（缺失**不**伪成真实 0），
     * 有值位单独写入 sidecar。
     */
    fun recordPlaybackDiagnostic(event: DanmakuPlaybackDiagnosticEvent, positionMs: Long?, speed: Float?)
}
