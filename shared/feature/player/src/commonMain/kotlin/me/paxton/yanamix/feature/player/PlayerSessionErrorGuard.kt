package me.paxton.yanamix.feature.player

import me.paxton.yanamix.videoplayer.api.PlayerState

/**
 * 播放页错误恢复边界的**会话代际门控**（与 [PlayerAutoNextController] 同范式，仅模块内可见）。
 *
 * 解决的问题：`PlayerEvent` 不携带会话标识，且 `MediaPlayer.events`（`SharedFlow`）的采集协程与
 * 媒体生命周期协程并发运行。换集、重试或退出期间，旧会话迟到的 `PlayerEvent.ErrorOccurred`、
 * 挂起后迟到的 `bridge.onEvent` 上报失败、被取代的 `prepare` / `load` 异常，或被取代的播放器创建失败，
 * 均可能在新会话已建立后落盘并覆盖当前活跃会话的 `error` / `switching` 状态。
 *
 * ## 隔离维度
 * 1. **播放器创建代际**（`creationEpoch`）：每次 `createPlayer()` 分配单调代际，仅当前代际允许写创建错误或发布实例。
 * 2. **媒体会话代际 + 阶段**（`sessionEpoch` + [SessionPhase]）：
 *    - `Idle` / `Preparing`：尚无已装载会话（首次进入、换集 `stop/prepare` 窗口、已退出、或装载失败后）。
 *      此时收到的 `PlayerEvent.ErrorOccurred` 一律视为旧会话残留事件而忽略。
 *    - `Loading(epoch, identity)`：`prepare()` 成功、新 `bridge` 已发布、`load()` 在途。若本轮 `load()` 失败，
 *      由 `load()` 返回值或异常路径直接写错误；在途期间来自事件流的 `ErrorOccurred` 忽略，避免旧会话异步错误污染新会话装载。
 *    - `Active(epoch, identity)`：`load()` 成功返回后的活跃会话。仅在此阶段且后端实时状态确为 [PlayerState.Error]
 *      时，才接受 `PlayerEvent.ErrorOccurred`；若后端状态已切回 `Playing` / `Ready` / `Loading` / `Stopped`
 *      （例如旧会话的 `ErrorOccurred` 在 `SharedFlow` 中排队，待新会话已起播后才被采集器消费），则判定为陈旧事件并忽略。
 * 3. **上报结果归属**（[shouldAcceptBridgeFailure]）：`bridge.onEvent` 可能因网络上报挂起；返回
 *    `DomainResult.Failure` 时仅当该 `bridge` 仍是当前会话身份（`===`）才允许写入 route `error`。
 *
 * **线程**：所有读写均在 `PlayerRoute` 的 Compose 组合单线程协程上下文中执行，无需额外锁。
 */
internal class PlayerSessionErrorGuard {
    private sealed interface SessionPhase {
        data object Idle : SessionPhase
        data class Preparing(val epoch: Long) : SessionPhase
        data class Loading(val epoch: Long, val identity: Any) : SessionPhase
        data class Active(val epoch: Long, val identity: Any) : SessionPhase
    }

    private var creationEpoch: Long = 0L
    private var sessionEpoch: Long = 0L
    private var phase: SessionPhase = SessionPhase.Idle

    /** 开始一轮新的播放器实例创建，返回本轮代际令牌。 */
    fun beginPlayerCreation(): Long {
        creationEpoch += 1L
        return creationEpoch
    }

    /** 仅当 [epoch] 仍是当前播放器创建代际时返回 true。 */
    fun isCurrentPlayerCreation(epoch: Long): Boolean = creationEpoch == epoch

    /**
     * 开始一轮新的媒体生命周期（首播 / 换集 / 重试），作废旧会话并返回新会话代际令牌。
     * 进入 [SessionPhase.Preparing]：在 `load()` 成功前拒绝所有事件流 `ErrorOccurred`。
     */
    fun beginMediaSession(): Long {
        sessionEpoch += 1L
        val epoch = sessionEpoch
        phase = SessionPhase.Preparing(epoch)
        return epoch
    }

    /** 退出、手动换集、点击重试或无活跃播放器时立即作废当前媒体会话。 */
    fun invalidateMediaSession() {
        sessionEpoch += 1L
        phase = SessionPhase.Idle
    }

    /** 仅当 [epoch] 仍是当前媒体会话代际时返回 true。 */
    fun isCurrentMediaSession(epoch: Long): Boolean = sessionEpoch == epoch

    /** `prepare()` 成功、准备调用 `load()` 时登记新会话身份，进入 [SessionPhase.Loading]。 */
    fun markSessionLoading(epoch: Long, identity: Any): Boolean {
        if (sessionEpoch != epoch) return false
        phase = SessionPhase.Loading(epoch = epoch, identity = identity)
        return true
    }

    /** `load()` 成功返回后激活会话，进入 [SessionPhase.Active]，允许接收本会话的播放中途错误。 */
    fun markSessionActive(epoch: Long, identity: Any): Boolean {
        val current = phase as? SessionPhase.Loading ?: return false
        if (current.epoch != epoch || current.identity !== identity) return false
        phase = SessionPhase.Active(epoch = epoch, identity = identity)
        return true
    }

    /** 当前会话的 `prepare()` / `load()` 确定性失败后回退到 [SessionPhase.Idle]。 */
    fun markSessionFailed(epoch: Long): Boolean {
        if (sessionEpoch != epoch) return false
        phase = SessionPhase.Idle
        return true
    }

    /**
     * 是否接受来自事件流的 `PlayerEvent.ErrorOccurred`：
     * 1. 当前存在已装载的活跃会话（[SessionPhase.Active]），且 [bridgeIdentity] 与当前会话身份一致；
     * 2. 后端当前状态 [playerState] 确为 [PlayerState.Error]（符合 `PlayerEvent.ErrorOccurred` 契约，
     *    过滤 `SharedFlow` 中排队滞后、而新会话已恢复为 `Playing`/`Ready`/`Loading`/`Stopped` 的旧错误）。
     */
    fun shouldAcceptPlaybackError(
        bridgeIdentity: Any?,
        playerState: PlayerState,
    ): Boolean {
        val active = phase as? SessionPhase.Active ?: return false
        if (bridgeIdentity == null || active.identity !== bridgeIdentity) return false
        return playerState == PlayerState.Error
    }

    /**
     * 是否接受 `bridge.onEvent(...)` 返回的 `DomainResult.Failure`：
     * 仅当该 [bridgeIdentity] 仍是当前会话（`Loading` 或 `Active`）的身份时返回 true，
     * 防止旧会话挂起的网络上报失败在换集后覆盖新会话状态。
     */
    fun shouldAcceptBridgeFailure(bridgeIdentity: Any): Boolean = when (val current = phase) {
        is SessionPhase.Loading -> current.identity === bridgeIdentity
        is SessionPhase.Active -> current.identity === bridgeIdentity
        SessionPhase.Idle, is SessionPhase.Preparing -> false
    }
}
