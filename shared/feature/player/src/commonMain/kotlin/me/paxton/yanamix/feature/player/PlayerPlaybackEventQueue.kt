package me.paxton.yanamix.feature.player

import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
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

/**
 * 单个播放会话桥（[PlayerPlaybackEventBridge]）的可靠有序上报队列。
 *
 * 1. **高频位置合并 + 关键事件可靠送达 + 因果序**：使用纯多平台无锁状态机维护待处理队列与
 *    `Channel.CONFLATED` 唤醒信号（无 `Channel.UNLIMITED` 无界积压，也无固定容量 `DROP_OLDEST`）。
 *    相邻的 [PlayerEvent.PositionChanged] 原地替换尾部（O(1)），关键事件（`Playing`/`Paused`/
 *    `Stopped`/`PlaybackCompleted`/`SeekCompleted`/`PauseCheckpoint`/`TracksChanged`/`ErrorOccurred` 等）
 *    绝不丢弃，且严格保持同一会话内位置与关键事件的因果顺序。
 * 2. **会话隔离**：换集构造新队列时开启 [awaitingSessionStart]，在新会话的装载/起播边界到达前拒绝
 *    旧会话迟到事件，防止旧集位置或终态污染新集会话。
 * 3. **最终播放位置持久化与非阻塞释放**：同步记录本会话最新播放位置与起播标记；退出或换集调用
 *    [cancelPending] / [close] 会立即取消在途慢请求、等待 worker 退出，再通过
 *    [PlayerPlaybackEventBridge.close] 显式持久化最终播放位置。
 */
@OptIn(ExperimentalAtomicApi::class)
internal class PlayerPlaybackEventQueue(
    val bridge: PlayerPlaybackEventBridge,
    scope: CoroutineScope,
    awaitingSessionStart: Boolean = false,
    private val onEventResult: (bridge: PlayerPlaybackEventBridge, event: PlayerEvent, result: DomainResult<Unit>) -> Unit = { _, _, _ -> },
) {
    private data class QueueState(
        val pending: List<PlayerEvent> = emptyList(),
        val awaitingSessionStart: Boolean = false,
        val closed: Boolean = false,
        val playingObserved: Boolean = false,
        val latestPosition: Duration? = null,
    )

    private val state = AtomicReference(QueueState(awaitingSessionStart = awaitingSessionStart))
    private val wakeup = Channel<Unit>(Channel.CONFLATED)
    private val closeMutex = Mutex()
    private var bridgeClosed = false

    private val workerJob: Job = scope.launch {
        while (true) {
            val event = pollNext()
            if (event != null) {
                ensureActive()
                val result = bridge.onEvent(event)
                ensureActive()
                if (!state.load().closed) {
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
     * 返回 `true` 表示事件已归属并进入本会话队列；返回 `false` 表示队列已关闭，或该事件是在换集边界前
     * 到达的旧会话迟到事件而被隔离丢弃。
     */
    fun enqueue(event: PlayerEvent): Boolean {
        while (true) {
            val current = state.load()
            if (current.closed) return false
            if (current.awaitingSessionStart && !event.startsPlaybackSession()) {
                return false
            }
            val nextPending = if (
                event is PlayerEvent.PositionChanged &&
                current.pending.lastOrNull() is PlayerEvent.PositionChanged
            ) {
                current.pending.dropLast(1) + event
            } else {
                current.pending + event
            }
            val next = current.copy(
                pending = nextPending,
                awaitingSessionStart = false,
                playingObserved = current.playingObserved ||
                    (event is PlayerEvent.StateChanged && event.to == PlayerState.Playing),
                latestPosition = event.observedPosition() ?: current.latestPosition,
            )
            if (state.compareAndSet(current, next)) {
                wakeup.trySend(Unit)
                return true
            }
        }
    }

    /** 非阻塞停止接收新事件、清空排队项并取消在途上报，供退出路径在 release() 前立即调用。 */
    fun cancelPending() {
        while (true) {
            val current = state.load()
            if (current.closed && current.pending.isEmpty()) break
            val next = current.copy(pending = emptyList(), closed = true)
            if (state.compareAndSet(current, next)) break
        }
        wakeup.close()
        workerJob.cancel()
    }

    /**
     * 幂等关闭：停止并等待 worker 退出（避免与 [PlayerPlaybackEventBridge.onEvent] 并发访问桥状态），
     * 然后携带本会话同步记录的最新播放位置与起播状态调用 [PlayerPlaybackEventBridge.close]。
     */
    suspend fun close(): DomainResult<Unit> = closeMutex.withLock {
        if (bridgeClosed) return@withLock DomainResult.Success(Unit)
        bridgeClosed = true
        cancelPending()
        if (currentCoroutineContext()[Job] != workerJob) {
            workerJob.join()
        }
        val snapshot = state.load()
        bridge.close(
            finalPosition = snapshot.latestPosition,
            playbackStarted = snapshot.playingObserved,
        )
    }

    internal fun pendingCountForTest(): Int = state.load().pending.size

    private fun pollNext(): PlayerEvent? {
        while (true) {
            val current = state.load()
            if (current.closed) return null
            val head = current.pending.firstOrNull() ?: return null
            val next = current.copy(pending = current.pending.drop(1))
            if (state.compareAndSet(current, next)) {
                return head
            }
        }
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
