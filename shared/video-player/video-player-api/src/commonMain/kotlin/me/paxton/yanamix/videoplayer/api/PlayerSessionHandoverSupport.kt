package me.paxton.yanamix.videoplayer.api

/**
 * 跨会话切换 / 退出时向调用方交接旧会话最终播放状态的**可选**后端能力。
 *
 * 为什么采用可选接口（与 [PlayerScreenshotSupport] / [VideoEnhancementSupport] 同一口径）：
 * 并非所有 [MediaPlayer] 实现（如无状态桩或仅桌面旧桩）都维护会话终态快照；调用方可通过
 * `player as? PlayerSessionHandoverSupport` 探测能力并在 `stop()` / `release()` 后非阻塞读取。
 *
 * 与 `PlayerRoute` / `PlayerPlaybackEventBridge`（PR #22）的协作契约：
 * - 后端在 `stop()`、`complete()`、`fail()`、`load()` 替换及 `release()` 内同步冻结即将结束会话的
 *   最终有效位置与终态结果，**绝不**在 `commandMutex` 内等待慢消费者，读取 [lastEndedSessionTerminal]
 *   也不获取 `commandMutex`。
 * - 换集（`stop()` → 关旧 bridge → `prepare()` → `load()`）或退出（`release()` → 关 bridge）时，
 *   调用方可在关闭旧 bridge 前读取 [lastEndedSessionTerminal] 并将其 `finalPosition` 传入
 *   `bridge.close(finalPosition = ...)`：
 *   - 若事件采集器已先消费完 `PositionChanged` + `Stopped`/`Completed`，bridge 的 `terminalReported`
 *     已置位，`close()` 直接幂等返回（恰好处理一次）；
 *   - 若事件采集器因慢 I/O 暂停而未及消费，旧 bridge 仍能拿到精确最终位置并完成唯一一次终态上报；
 *   - 随后新集 `load()` 触发 `beginSession()` 清空所有订阅队列中的旧事件，确保旧事件绝不进入新 bridge。
 */
interface PlayerSessionHandoverSupport {
    /**
     * 返回最近一次已结束（或已被新会话替换）的会话终态快照；若尚无已结束会话则返回 `null`。
     * 严格非挂起、线程安全且不持有播放器命令锁。
     */
    fun lastEndedSessionTerminal(): PlayerSessionTerminalSnapshot?
}

/**
 * 单场已结束播放会话的不可变终态交接快照。
 */
data class PlayerSessionTerminalSnapshot(
    val sessionEpoch: Long,
    val finalPosition: PlayerPosition? = null,
    val terminalState: PlayerState? = null,
    val playbackCompleted: Boolean = false,
    val error: PlayerError? = null,
)
