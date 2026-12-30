package me.paxton.yanamix.videoplayer.backend.mediamp

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import me.paxton.yanamix.videoplayer.api.PlayerEvent

/**
 * 桌面 MediaMP 事件总线：满足统一播放器事件可靠性契约。
 *
 * 1. **非挂起发射**：[emit] 在持有短临界区锁内完成入队并唤醒订阅者，绝不挂起等待慢收集器，
 *    避免在 `commandMutex` / `bufferingMutex` / `stateMutex` 下与事件消费侧形成死锁。
 * 2. **因果区间内高频值合并**：[PlayerEvent.PositionChanged] 与 [PlayerEvent.BufferingChanged] 均属
 *    高频快照；在最近一条关键事件之后的尾部因果区间内各自做原地 O(1) 替换（最多各保留 1 槽），
 *    交替到达时互不打断合并，既不形成随高频采样线性增长的无界队列，也不会挤占重放窗口。
 * 3. **关键事件可靠送达与因果序**：关键事件（`StateChanged`、`PlaybackCompleted`、`ErrorOccurred`、
 *    `SeekCompleted`、`PauseCheckpoint`、`TracksChanged`、`FirstFrameRendered` 等）绝不采用固定容量
 *    `DROP_OLDEST` 丢弃，且关闭前一个高频合并区间，严格保持同一会话内位置/缓冲与关键事件的因果顺序。
 * 4. **会话边界与多订阅隔离**：[beginSession] 清空上一会话的重放缓冲（仅保留播放器级的最新
 *    [PlayerEvent.SurfaceChanged]）；每个收集器拥有独立队列并在锁外调用 `FlowCollector.emit`，
 *    慢收集器或重入命令均不会阻塞发射方及其他收集器。
 */
internal class DesktopMediampEventBus(
    private val replayCapacity: Int = DEFAULT_REPLAY_CAPACITY,
) {
    init {
        require(replayCapacity >= 0) { "replayCapacity must be non-negative: $replayCapacity" }
    }

    private val lock = Any()
    private val replay = ArrayDeque<PlayerEvent>()
    private val subscribers = linkedSetOf<Subscriber>()

    val events: Flow<PlayerEvent> = flow {
        val subscriber = Subscriber()
        synchronized(lock) {
            replay.forEach { subscriber.enqueueLocked(it) }
            subscribers.add(subscriber)
        }
        try {
            while (true) {
                val next = synchronized(lock) { subscriber.pollLocked() }
                if (next != null) {
                    emit(next)
                } else {
                    subscriber.awaitSignal()
                }
            }
        } finally {
            synchronized(lock) {
                subscribers.remove(subscriber)
            }
            subscriber.close()
        }
    }

    fun emit(event: PlayerEvent) {
        synchronized(lock) {
            appendReplayLocked(event)
            for (subscriber in subscribers) {
                subscriber.enqueueLocked(event)
            }
        }
    }

    /**
     * 开启新媒体装载会话：清空上一会话的重放事件，仅保留播放器生命周期级的最新
     * [PlayerEvent.SurfaceChanged]，防止晚挂订阅者收到旧集的 `FirstFrameRendered` / 位置 / 缓冲快照。
     */
    fun beginSession() {
        synchronized(lock) {
            val latestSurface = replay.lastOrNull { it is PlayerEvent.SurfaceChanged }
            replay.clear()
            if (latestSurface != null && replayCapacity > 0) {
                replay.addLast(latestSurface)
            }
        }
    }

    internal fun maxPendingQueueSizeForTest(): Int = synchronized(lock) {
        subscribers.maxOfOrNull { it.sizeLocked() } ?: 0
    }

    internal fun replaySizeForTest(): Int = synchronized(lock) {
        replay.size
    }

    private fun appendReplayLocked(event: PlayerEvent) {
        if (replayCapacity == 0) return
        replay.enqueueCoalesced(event)
        while (replay.size > replayCapacity) {
            replay.removeFirst()
        }
    }

    private class Subscriber {
        private val queue = ArrayDeque<PlayerEvent>()
        private val wakeup = Channel<Unit>(Channel.CONFLATED)

        fun enqueueLocked(event: PlayerEvent) {
            queue.enqueueCoalesced(event)
            wakeup.trySend(Unit)
        }

        fun pollLocked(): PlayerEvent? = queue.removeFirstOrNull()

        fun sizeLocked(): Int = queue.size

        suspend fun awaitSignal() {
            wakeup.receive()
        }

        fun close() {
            wakeup.close()
        }
    }

    companion object {
        const val DEFAULT_REPLAY_CAPACITY = 32

        private fun PlayerEvent.isHighFrequencySnapshot(): Boolean =
            this is PlayerEvent.PositionChanged || this is PlayerEvent.BufferingChanged

        /**
         * 尾部因果区间合并：从队列末尾向前扫描至最近一条关键事件为止（最多 2 步，O(1)），
         * 若同类型高频快照已存在则原地替换，避免 `PositionChanged` 与 `BufferingChanged` 交替时
         * 互相打断合并；关键事件直接追加并自然闭合上一个合并区间。
         */
        private fun ArrayDeque<PlayerEvent>.enqueueCoalesced(event: PlayerEvent) {
            if (event.isHighFrequencySnapshot()) {
                var idx = lastIndex
                while (idx >= 0) {
                    val existing = this[idx]
                    if (!existing.isHighFrequencySnapshot()) break
                    if (existing::class == event::class) {
                        this[idx] = event
                        return
                    }
                    idx--
                }
            }
            addLast(event)
        }
    }
}
