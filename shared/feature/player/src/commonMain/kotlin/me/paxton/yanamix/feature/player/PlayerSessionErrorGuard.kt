package me.paxton.yanamix.feature.player

/**
 * 播放页错误恢复边界的**会话代际门控**（与 [PlayerAutoNextController] 同范式，仅模块内可见）。
 *
 * 解决的问题：`MediaPlayer.events` 的采集协程与媒体生命周期协程并发运行。换集、重试或退出期间，
 * 旧会话已经进入事件缓冲区、直到新会话激活后才被读取的 `PlayerEvent.ErrorOccurred` / `StateChanged`、
 * 挂起后迟到的 `bridge.onEvent` 上报失败、被取代的 `prepare` / `load` 异常，或被取代的播放器创建失败，
 * 均可能在新会话已建立后落盘并污染当前活跃会话的 `error` / `switching` 或作废新会话。
 *
 * ## 隔离维度（不依赖时长或猜测播放器状态）
 * 1. **播放器创建代际**（`creationEpoch`）：每次 `createPlayer()` 分配单调代际，仅当前代际允许写创建错误或发布实例。
 * 2. **媒体会话代际 + 阶段 + 底层事件会话身份**（`sessionEpoch` + [SessionPhase] + `backendSessionEpoch`）：
 *    - `Idle` / `Preparing`：尚无已装载会话（首次进入、换集 `stop/prepare` 窗口、已退出、或装载失败后）。
 *      此时收到的 `PlayerEvent.ErrorOccurred` 一律忽略。
 *    - `Loading(epoch, identity)`：`prepare()` 成功、新 `bridge` 已发布、`load()` 在途。若本轮 `load()` 失败，
 *      由 `load()` 返回值或异常路径直接写错误；在途期间来自事件流的 `ErrorOccurred` 忽略，且任何携带
 *      `eventSessionEpoch <= supersededBackendSessionEpoch` 的旧会话事件均被拒绝。
 *    - `Active(epoch, identity, backendSessionEpoch)`：`load()` 成功返回后的活跃会话，绑定后端
 *      `MediaPlayer.currentSessionEpoch`。
 *      - 对 `PlayerEvent.ErrorOccurred`：当后端提供 `backendSessionEpoch` 时，**严格**要求
 *        `event.sessionEpoch == backendSessionEpoch`（与 PR #19 / #22 / #25 的单调 `Long` epoch 对齐）；
 *        即使旧错误在缓冲区滞留、直到新会话激活且新会话随后进入 `Error` 状态才被读取，也能精确区分
 *        产生会话，不再依赖猜测 `activePlayer.state.value`。
 *      - 对其它携带 `sessionEpoch` 的会话事件（如 `StateChanged`）：同样校验 `event.sessionEpoch == backendSessionEpoch`，
 *        防止旧会话迟到的 `StateChanged(→Error/Stopped)` 误作废新会话的自动续播资格或污染新 bridge。
 *      - 兼容尚未透出 `currentSessionEpoch` 的旧/极简后端（两者均为 `null`）时，仅按 `Active` 阶段与
 *        `bridgeIdentity` 判定；生产后端（Android/Desktop MediaMP）只需透出其既有单调 epoch 即可获得完整跨缓冲隔离。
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
        data class Active(
            val epoch: Long,
            val identity: Any,
            val backendSessionEpoch: Long?,
        ) : SessionPhase
    }

    private var creationEpoch: Long = 0L
    private var sessionEpoch: Long = 0L
    private var supersededBackendSessionEpoch: Long? = null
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
     * 若传入 [supersededBackendSessionEpoch]，同步记录为已作废的底层会话代际上界，用于在 `Loading`
     * 阶段过滤缓冲区残留的旧会话事件。
     */
    fun beginMediaSession(supersededBackendSessionEpoch: Long? = null): Long {
        recordSupersededBackendEpoch(supersededBackendSessionEpoch)
        sessionEpoch += 1L
        val epoch = sessionEpoch
        phase = SessionPhase.Preparing(epoch)
        return epoch
    }

    /** 退出、手动换集、点击重试或无活跃播放器时立即作废当前媒体会话。 */
    fun invalidateMediaSession(supersededBackendSessionEpoch: Long? = null) {
        recordSupersededBackendEpoch(supersededBackendSessionEpoch)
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

    /**
     * `load()` 成功返回后激活会话，进入 [SessionPhase.Active]，并绑定本轮 `load()` 对应的底层
     * [backendSessionEpoch]（取自 `MediaPlayer.currentSessionEpoch`）。
     */
    fun markSessionActive(
        epoch: Long,
        identity: Any,
        backendSessionEpoch: Long? = null,
    ): Boolean {
        val current = phase as? SessionPhase.Loading ?: return false
        if (current.epoch != epoch || current.identity !== identity) return false
        phase = SessionPhase.Active(
            epoch = epoch,
            identity = identity,
            backendSessionEpoch = backendSessionEpoch,
        )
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
     * 2. 若底层后端提供会话代际（`backendSessionEpoch != null`），必须与事件携带的 [eventSessionEpoch]
     *    严格一致；不再依赖猜测 `activePlayer.state.value`。
     */
    fun shouldAcceptPlaybackError(
        bridgeIdentity: Any?,
        eventSessionEpoch: Long?,
    ): Boolean {
        val active = phase as? SessionPhase.Active ?: return false
        if (bridgeIdentity == null || active.identity !== bridgeIdentity) return false
        val activeBackendEpoch = active.backendSessionEpoch
        return if (activeBackendEpoch != null) {
            eventSessionEpoch == activeBackendEpoch
        } else {
            eventSessionEpoch == null
        }
    }

    /**
     * 是否接受来自事件流的非 `ErrorOccurred` 会话事件（如 `StateChanged` / `PlaybackCompleted` /
     * `PositionChanged` / `SeekCompleted` / `PauseCheckpoint` / `TracksChanged`）：
     * - [isSessionScoped] 为 `true` 时，对会话归属事件实施严格代际校验：
     *   - `Loading` 阶段若存在已作废的底层代际（`supersededBackendSessionEpoch != null`），
     *     拒绝 `eventSessionEpoch == null` 或 `<= supersededBackendSessionEpoch` 的旧/未打标事件；
     *   - `Active` 阶段当底层提供 `backendSessionEpoch` 时，**严格**要求 `eventSessionEpoch == backendSessionEpoch`
     *     （同步拦截旧代际事件与未打标的 `null` 事件），防止旧会话缓冲的 `PlaybackCompleted` / `StateChanged` /
     *     进度事件在新会话激活后污染新 bridge 或误触发自动续播。
     * - [isSessionScoped] 为 `false` 时（如 `BufferingChanged`、`FirstFrameRendered`、`SurfaceChanged` 等
     *   播放器级事件），在 `Loading` / `Active` 且 `bridgeIdentity` 匹配时放行。
     */
    fun shouldAcceptSessionEvent(
        bridgeIdentity: Any?,
        eventSessionEpoch: Long?,
        isSessionScoped: Boolean = true,
    ): Boolean {
        if (bridgeIdentity == null) return false
        return when (val current = phase) {
            SessionPhase.Idle, is SessionPhase.Preparing -> false
            is SessionPhase.Loading -> {
                if (current.identity !== bridgeIdentity) return false
                if (!isSessionScoped) return true
                val superseded = supersededBackendSessionEpoch
                if (superseded != null) {
                    eventSessionEpoch != null && eventSessionEpoch > superseded
                } else {
                    true
                }
            }
            is SessionPhase.Active -> {
                if (current.identity !== bridgeIdentity) return false
                if (!isSessionScoped) return true
                val activeBackendEpoch = current.backendSessionEpoch
                if (activeBackendEpoch != null) {
                    eventSessionEpoch == activeBackendEpoch
                } else {
                    eventSessionEpoch == null
                }
            }
        }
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

    private fun recordSupersededBackendEpoch(epoch: Long?) {
        if (epoch == null) return
        val previous = supersededBackendSessionEpoch
        if (previous == null || epoch > previous) {
            supersededBackendSessionEpoch = epoch
        }
    }
}
