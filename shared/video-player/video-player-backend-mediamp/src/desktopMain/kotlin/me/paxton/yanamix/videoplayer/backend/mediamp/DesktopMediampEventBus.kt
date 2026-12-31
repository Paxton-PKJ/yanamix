package me.paxton.yanamix.videoplayer.backend.mediamp

import kotlin.time.Duration
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.PlayerSessionSnapshot
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.api.TrackChangeOrigin

/**
 * 桌面 MediaMP 事件总线：满足统一播放器事件可靠性契约。
 *
 * 1. **非挂起发射**：[emit] 在持有短临界区锁内完成入队并唤醒订阅者，绝不挂起等待慢收集器，
 *    避免在 `commandMutex` / `bufferingMutex` / `stateMutex` 下与事件消费侧形成死锁。
 * 2. **已订阅消费者可靠投递与新订阅者状态回放分离**：
 *    - `replay`（有界，默认 32）仅服务于晚挂新订阅者的状态追赶；满容淘汰时优先保留播放器级
 *      [PlayerEvent.SurfaceChanged] 与会话级 [PlayerEvent.FirstFrameRendered] 锚点。
 *    - 每个已订阅消费者拥有独立队列，高频快照（[PlayerEvent.PositionChanged]、[PlayerEvent.BufferingChanged]）
 *      在尾部因果区间内原地 O(1) 替换（最多各占 1 槽）；关键事件（`StateChanged`、`PlaybackCompleted`、
 *      `ErrorOccurred`、`SeekCompleted`、`PauseCheckpoint`、`TracksChanged`、`FirstFrameRendered` 等）
 *      绝不采用固定容量 `DROP_OLDEST` 丢弃，严格保持同一会话内因果顺序。
 * 3. **会话归属隔离与旧会话终态交接**：
 *    - 同步维护当前会话的 [PlayerSessionSnapshot]（起播标记、最新有效位置、最新用户选轨、终态事件），
 *      供 `PlayerRoute` 在切集/退出关闭旧会话桥时即使消费者仍暂停也能可靠交接旧集最终状态。
 *    - [beginSession] 封存并返回上一会话快照，递增 `sessionEpoch`，并同时清空 `replay` 与**所有已有
 *      订阅者的队列**（仅保留播放器生命周期级的最新 [PlayerEvent.SurfaceChanged]），确保暂停的旧消费者
 *      在下一集开始后恢复消费时绝不会把上一集的 `Loading`/`Playing`/位置/seek/终态投递给新会话桥。
 * 4. **可观测过载诊断**：当慢消费者导致独立关键事件积压超过可配置水位 [overloadWatermark] 时记录
 *    过载次数并回调诊断钩子，仍保持非挂起且不丢关键事件（在会话切换或退出时随会话生命周期回收）。
 */
internal class DesktopMediampEventBus(
    private val replayCapacity: Int = DEFAULT_REPLAY_CAPACITY,
    private val overloadWatermark: Int = DEFAULT_OVERLOAD_WATERMARK,
    private val onOverload: ((pendingSize: Int) -> Unit)? = null,
) {
    init {
        require(replayCapacity >= 0) { "replayCapacity must be non-negative: $replayCapacity" }
        require(overloadWatermark > 0) { "overloadWatermark must be positive: $overloadWatermark" }
    }

    private val lock = Any()
    private val replay = ArrayDeque<PlayerEvent>()
    private val subscribers = linkedSetOf<Subscriber>()

    private var sessionEpoch: Long = 1L
    private var sessionPlayingObserved: Boolean = false
    private var sessionLatestPosition: Duration? = null
    private var sessionLatestUserTrackSelection: PlayerEvent.TracksChanged? = null
    private var sessionTerminalEvent: PlayerEvent? = null
    private var overloadCount: Int = 0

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
        var overloadSizeToReport: Int? = null
        val subscribersToWake: List<Subscriber>
        synchronized(lock) {
            recordSessionEventLocked(event)
            appendReplayLocked(event)
            if (subscribers.isEmpty()) {
                subscribersToWake = emptyList()
            } else {
                val wakeList = ArrayList<Subscriber>(subscribers.size)
                for (subscriber in subscribers) {
                    subscriber.enqueueLocked(event)
                    wakeList.add(subscriber)
                    val pendingSize = subscriber.sizeLocked()
                    if (pendingSize > overloadWatermark) {
                        if (!subscriber.overloaded) {
                            subscriber.overloaded = true
                            overloadCount++
                            overloadSizeToReport = maxOf(overloadSizeToReport ?: 0, pendingSize)
                        }
                    } else {
                        subscriber.overloaded = false
                    }
                }
                subscribersToWake = wakeList
            }
        }
        overloadSizeToReport?.let { size -> onOverload?.invoke(size) }
        for (subscriber in subscribersToWake) {
            subscriber.signalWakeup()
        }
    }

    /**
     * 非挂起读取当前会话在总线侧已观测到的最终状态快照。
     */
    fun currentSessionSnapshot(): PlayerSessionSnapshot = synchronized(lock) {
        snapshotLocked()
    }

    /**
     * 开启新媒体装载会话：封存并返回上一会话快照，递增 `sessionEpoch`，并同时清空 `replay`
     * 与**所有已有订阅者队列**中的旧会话事件（仅保留播放器生命周期级的最新 [PlayerEvent.SurfaceChanged]），
     * 防止暂停中的长生命周期订阅者在恢复消费后将旧集的 `Loading`/`Playing`/位置/seek/终态泄露给新集。
     */
    fun beginSession(): PlayerSessionSnapshot {
        val outgoing: PlayerSessionSnapshot
        val subscribersToWake: List<Subscriber>
        synchronized(lock) {
            outgoing = snapshotLocked()
            sessionEpoch += 1L
            sessionPlayingObserved = false
            sessionLatestPosition = null
            sessionLatestUserTrackSelection = null
            sessionTerminalEvent = null

            val latestSurface = replay.lastOrNull { it is PlayerEvent.SurfaceChanged }
            replay.clear()
            if (latestSurface != null && replayCapacity > 0) {
                replay.addLast(latestSurface)
            }
            if (subscribers.isEmpty()) {
                subscribersToWake = emptyList()
            } else {
                val wakeList = ArrayList<Subscriber>(subscribers.size)
                for (subscriber in subscribers) {
                    if (subscriber.resetForNewSessionLocked()) {
                        wakeList.add(subscriber)
                    }
                }
                subscribersToWake = wakeList
            }
        }
        for (subscriber in subscribersToWake) {
            subscriber.signalWakeup()
        }
        return outgoing
    }

    internal fun maxPendingQueueSizeForTest(): Int = synchronized(lock) {
        subscribers.maxOfOrNull { it.sizeLocked() } ?: 0
    }

    internal fun replaySizeForTest(): Int = synchronized(lock) {
        replay.size
    }

    internal fun overloadCountForTest(): Int = synchronized(lock) {
        overloadCount
    }

    private fun snapshotLocked(): PlayerSessionSnapshot = PlayerSessionSnapshot(
        sessionEpoch = sessionEpoch,
        playingObserved = sessionPlayingObserved,
        latestPosition = sessionLatestPosition,
        latestUserTrackSelection = sessionLatestUserTrackSelection,
        terminalEvent = sessionTerminalEvent,
    )

    private fun recordSessionEventLocked(event: PlayerEvent) {
        when (event) {
            is PlayerEvent.PositionChanged -> sessionLatestPosition = event.position.position
            is PlayerEvent.SeekCompleted -> sessionLatestPosition = event.position.position
            is PlayerEvent.PauseCheckpoint -> sessionLatestPosition = event.position.position
            is PlayerEvent.StateChanged -> {
                if (event.to == PlayerState.Playing) {
                    sessionPlayingObserved = true
                }
                if (
                    event.to == PlayerState.Stopped ||
                    event.to == PlayerState.Error ||
                    event.to == PlayerState.Released
                ) {
                    sessionTerminalEvent = event
                }
            }
            is PlayerEvent.PlaybackCompleted -> sessionTerminalEvent = event
            is PlayerEvent.ErrorOccurred -> sessionTerminalEvent = event
            is PlayerEvent.TracksChanged -> {
                if (event.origin == TrackChangeOrigin.User) {
                    sessionLatestUserTrackSelection = event
                }
            }
            is PlayerEvent.BufferingChanged,
            is PlayerEvent.SourceChanged,
            is PlayerEvent.SurfaceChanged,
            is PlayerEvent.SpeedChanged,
            is PlayerEvent.FirstFrameRendered,
            is PlayerEvent.ActionFailed,
            -> Unit
        }
    }

    private fun appendReplayLocked(event: PlayerEvent) {
        if (replayCapacity == 0) return
        if (event is PlayerEvent.SurfaceChanged) {
            replay.removeAll { it is PlayerEvent.SurfaceChanged }
            replay.addLast(event)
        } else {
            replay.enqueueCoalesced(event)
        }
        while (replay.size > replayCapacity) {
            // 新订阅者状态回放满容时，优先淘汰最旧的非锚点条目，保全 SurfaceChanged 与 FirstFrameRendered。
            val evictIndex = replay.indexOfFirst { !it.isReplayAnchor() }
            if (evictIndex >= 0) {
                replay.removeAt(evictIndex)
            } else {
                replay.removeFirst()
            }
        }
    }

    private class Subscriber {
        private val queue = ArrayDeque<PlayerEvent>()
        private val wakeup = Channel<Unit>(Channel.CONFLATED)
        var overloaded: Boolean = false

        fun enqueueLocked(event: PlayerEvent) {
            queue.enqueueCoalesced(event)
        }

        fun pollLocked(): PlayerEvent? {
            val next = queue.removeFirstOrNull()
            if (queue.isEmpty()) {
                overloaded = false
            }
            return next
        }

        fun resetForNewSessionLocked(): Boolean {
            val latestSurface = queue.lastOrNull { it is PlayerEvent.SurfaceChanged }
            queue.clear()
            overloaded = false
            return if (latestSurface != null) {
                queue.addLast(latestSurface)
                true
            } else {
                false
            }
        }

        fun signalWakeup() {
            wakeup.trySend(Unit)
        }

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
        // 过载观测水位（可配置、不触发关键事件丢弃）：用于暴露慢消费导致的独立关键事件积压。
        const val DEFAULT_OVERLOAD_WATERMARK = 64

        private fun PlayerEvent.isHighFrequencySnapshot(): Boolean =
            this is PlayerEvent.PositionChanged || this is PlayerEvent.BufferingChanged

        private fun PlayerEvent.isReplayAnchor(): Boolean =
            this is PlayerEvent.SurfaceChanged || this is PlayerEvent.FirstFrameRendered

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
