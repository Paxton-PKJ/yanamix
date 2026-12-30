package me.paxton.yanamix.feature.player

import kotlin.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.api.TrackChangeOrigin

/**
 * 单个播放会话桥（[PlayerPlaybackEventBridge]）的可靠有序上报队列。
 *
 * 1. **O(1) 因果区间合并 + 积压受控**：使用轻量互斥锁保护的 `ArrayDeque` + `Channel.CONFLATED`
 *    唤醒信号（无 `Channel.UNLIMITED` 无界积压，无不可变 `List` 的 O(N) 反复拷贝，也无固定容量
 *    `DROP_OLDEST` 丢关键事件）。对桥无副作用的高频快照（如 [PlayerEvent.BufferingChanged]）在通过
 *    会话门控后不入待处理队列，因此与 [PlayerEvent.PositionChanged] 交替到达时不会打断位置合并；
 *    同一因果区间内相邻的 `PositionChanged` 与连续的 `StateChanged(to=Playing)` 均原地 O(1) 尾替换，
 *    而关键事件（`Playing`/`Paused`/`Stopped`/`PlaybackCompleted`/`SeekCompleted`/`PauseCheckpoint`/
 *    `TracksChanged(User)`）绝不丢弃并严格按所属会话因果顺序处理。
 * 2. **会话隔离**：换集构造新队列时开启 [awaitingSessionStart]，在新会话的装载/起播边界到达前拒绝
 *    旧会话迟到事件，防止旧集位置、选轨、错误或终态污染新集会话。
 * 3. **已接收关键动作保全与非阻塞释放**：同步记录本会话最新有效位置、起播标记以及尚未落盘的用户选轨
 *    [PlayerEvent.TracksChanged]（`origin == TrackChangeOrigin.User`）。退出或换集调用
 *    [cancelPending] 会非阻塞停止接收新事件并取消在途慢 HTTP 上报（绝不阻塞原生 `release()`），
 *    随后 [close] 等待 worker 退出，先补齐尚未完成的用户选轨持久化，再经
 *    [PlayerPlaybackEventBridge.close] 显式持久化最终有效播放位置；且绝不把本地保存成功当作自动续播许可。
 */
internal class PlayerPlaybackEventQueue(
    val bridge: PlayerPlaybackEventBridge,
    scope: CoroutineScope,
    awaitingSessionStart: Boolean = false,
    private val onEventResult: (bridge: PlayerPlaybackEventBridge, event: PlayerEvent, result: DomainResult<Unit>) -> Unit = { _, _, _ -> },
) {
    private val lock = Any()
    private val pending = ArrayDeque<PlayerEvent>()
    private var awaitingSessionStartState: Boolean = awaitingSessionStart
    private var closed: Boolean = false
    private var playingObserved: Boolean = false
    private var latestPosition: Duration? = null
    private var pendingUserTrackSelection: PlayerEvent.TracksChanged? = null

    private val wakeup = Channel<Unit>(Channel.CONFLATED)
    private val closeMutex = Mutex()
    private var bridgeClosed = false

    private val workerJob: Job = scope.launch {
        while (true) {
            val event = pollNext()
            if (event != null) {
                ensureActive()
                val result = bridge.onEvent(event)
                if (event is PlayerEvent.TracksChanged && event.origin == TrackChangeOrigin.User) {
                    markUserTrackSelectionCompleted(event)
                }
                ensureActive()
                val isClosed = withPlayerEventQueueLock(lock) { closed }
                if (!isClosed) {
                    onEventResult(bridge, event, result)
                }
            } else {
                val signal = wakeup.receiveCatching()
                if (signal.isClosed) break
            }
        }
    }

    /**
     * 非挂起入队。
     *
     * 返回 `true` 表示事件已归属本会话；返回 `false` 表示队列已关闭，或该事件是在换集边界前
     * 到达的旧会话迟到事件而被隔离丢弃。
     */
    fun enqueue(event: PlayerEvent): Boolean {
        val shouldWake = withPlayerEventQueueLock(lock) {
            if (closed) return false
            if (awaitingSessionStartState && !event.startsPlaybackSession()) {
                return false
            }
            awaitingSessionStartState = false
            if (event is PlayerEvent.StateChanged && event.to == PlayerState.Playing) {
                playingObserved = true
            }
            event.observedPosition()?.let { latestPosition = it }
            if (event is PlayerEvent.TracksChanged && event.origin == TrackChangeOrigin.User) {
                pendingUserTrackSelection = event
            }
            if (!event.requiresBridgeDispatch()) {
                return true
            }
            enqueueBridgeEventLocked(event)
            true
        }
        if (shouldWake) {
            wakeup.trySend(Unit)
        }
        return true
    }

    /**
     * 非阻塞停止接收新事件并取消在途慢上报，供退出路径在 `release()` 前立即调用。
     *
     * 已同步记录的 [latestPosition]、[playingObserved] 与尚未落盘的 [pendingUserTrackSelection]
     * 会保留至 [close] 执行，保证退出/换集时不丢失最终有效位置与已接收的用户选轨。
     */
    fun cancelPending() {
        withPlayerEventQueueLock(lock) {
            closed = true
            pending.clear()
        }
        wakeup.close()
        workerJob.cancel()
    }

    /**
     * 幂等关闭：停止并等待 worker 退出（避免与 [PlayerPlaybackEventBridge.onEvent] 并发访问桥状态），
     * 补齐尚未完成的已接收用户选轨持久化，再携带本会话同步记录的最新有效位置与起播状态调用
     * [PlayerPlaybackEventBridge.close]。
     */
    suspend fun close(): DomainResult<Unit> = closeMutex.withLock {
        if (bridgeClosed) return@withLock DomainResult.Success(Unit)
        bridgeClosed = true
        cancelPending()
        if (currentCoroutineContext()[Job] != workerJob) {
            workerJob.join()
        }
        val trackToFlush = withPlayerEventQueueLock(lock) {
            val pendingTrack = pendingUserTrackSelection
            pendingUserTrackSelection = null
            pendingTrack
        }
        if (trackToFlush != null) {
            // 用户选轨写入本地 TrackSelectionRepository；即使此前 HTTP 进度上报停滞被取消，
            // 仍须在此补齐已接收的选轨动作，且不因选轨写失败而跳过下方最终播放位置持久化。
            bridge.onEvent(trackToFlush)
        }
        val (finalPosition, startedObserved) = withPlayerEventQueueLock(lock) { latestPosition to playingObserved }
        bridge.close(
            finalPosition = finalPosition,
            playbackStarted = startedObserved,
        )
    }

    internal fun pendingCountForTest(): Int = withPlayerEventQueueLock(lock) { pending.size }

    private fun pollNext(): PlayerEvent? = withPlayerEventQueueLock(lock) {
        if (closed) return null
        pending.removeFirstOrNull()
    }

    private fun markUserTrackSelectionCompleted(event: PlayerEvent.TracksChanged) {
        withPlayerEventQueueLock(lock) {
            if (pendingUserTrackSelection === event) {
                pendingUserTrackSelection = null
            }
        }
    }

    private fun enqueueBridgeEventLocked(event: PlayerEvent) {
        val tail = pending.lastOrNull()
        when {
            event is PlayerEvent.PositionChanged && tail is PlayerEvent.PositionChanged -> {
                pending[pending.lastIndex] = event
            }
            event is PlayerEvent.StateChanged &&
                event.to == PlayerState.Playing &&
                tail is PlayerEvent.StateChanged &&
                tail.to == PlayerState.Playing -> {
                pending[pending.lastIndex] = event
            }
            else -> pending.addLast(event)
        }
    }

    private fun PlayerEvent.requiresBridgeDispatch(): Boolean = when (this) {
        is PlayerEvent.PositionChanged,
        is PlayerEvent.SeekCompleted,
        is PlayerEvent.PauseCheckpoint,
        PlayerEvent.PlaybackCompleted,
        -> true
        is PlayerEvent.StateChanged -> to == PlayerState.Playing ||
            to == PlayerState.Paused ||
            to == PlayerState.Stopped
        is PlayerEvent.TracksChanged -> origin == TrackChangeOrigin.User
        is PlayerEvent.BufferingChanged,
        is PlayerEvent.SourceChanged,
        is PlayerEvent.SurfaceChanged,
        is PlayerEvent.SpeedChanged,
        PlayerEvent.FirstFrameRendered,
        is PlayerEvent.ErrorOccurred,
        is PlayerEvent.ActionFailed,
        -> false
    }

    private fun PlayerEvent.startsPlaybackSession(): Boolean = when (this) {
        is PlayerEvent.StateChanged -> to == PlayerState.Loading || (
            (to == PlayerState.Ready || to == PlayerState.Playing) &&
                from != PlayerState.Buffering &&
                from != PlayerState.Paused
            )
        else -> false
    }

    private fun PlayerEvent.observedPosition(): Duration? = when (this) {
        is PlayerEvent.PositionChanged -> position.position
        is PlayerEvent.SeekCompleted -> position.position
        is PlayerEvent.PauseCheckpoint -> position.position
        else -> null
    }
}
