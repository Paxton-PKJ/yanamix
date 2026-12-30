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
 * 2. **高频位置合并**：相邻的 [PlayerEvent.PositionChanged] 在各订阅者队列与重放窗口中均做
 *    原地尾替换（O(1)），既不创建无界积压（无需 `extraBufferCapacity = Int.MAX_VALUE`），
 *    也不会挤占或淘汰关键事件。
 * 3. **关键事件可靠送达与因果序**：关键事件（`StateChanged`、`PlaybackCompleted`、`ErrorOccurred`、
 *    `SeekCompleted`、`PauseCheckpoint`、`TracksChanged`、`FirstFrameRendered` 等）绝不采用固定容量
 *    `DROP_OLDEST` 丢弃，且仅合并连续的位置更新，严格保持同一会话内位置与关键事件的因果顺序。
 * 4. **多订阅隔离**：每个收集器拥有独立队列，并在锁外调用 `FlowCollector.emit`，慢收集器或重入
 *    命令均不会阻塞发射方及其他收集器。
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

    internal fun maxPendingQueueSizeForTest(): Int = synchronized(lock) {
        subscribers.maxOfOrNull { it.sizeLocked() } ?: 0
    }

    internal fun replaySizeForTest(): Int = synchronized(lock) {
        replay.size
    }

    private fun appendReplayLocked(event: PlayerEvent) {
        if (replayCapacity == 0) return
        if (event is PlayerEvent.PositionChanged && replay.lastOrNull() is PlayerEvent.PositionChanged) {
            replay[replay.lastIndex] = event
            return
        }
        replay.addLast(event)
        while (replay.size > replayCapacity) {
            replay.removeFirst()
        }
    }

    private class Subscriber {
        private val queue = ArrayDeque<PlayerEvent>()
        private val wakeup = Channel<Unit>(Channel.CONFLATED)

        fun enqueueLocked(event: PlayerEvent) {
            if (event is PlayerEvent.PositionChanged && queue.lastOrNull() is PlayerEvent.PositionChanged) {
                queue[queue.lastIndex] = event
            } else {
                queue.addLast(event)
            }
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
    }
}
